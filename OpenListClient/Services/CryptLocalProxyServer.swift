import Foundation
import Network
import UniformTypeIdentifiers

/// Short-lived cache for `/api/fs/link` responses so thumbnail/gallery/video transitions avoid
/// redundant VPS calls while automatically refreshing on 401/403 or after 10 minutes.
actor DirectLinkCache {
    static let shared = DirectLinkCache()

    private struct Entry {
        let response: DirectLinkResponse
        let expiresAt: Date
    }

    private var entries: [String: Entry] = [:]
    private let ttl: TimeInterval = 600

    func get(key: String) -> DirectLinkResponse? {
        guard let entry = entries[key] else { return nil }
        if Date() >= entry.expiresAt {
            entries.removeValue(forKey: key)
            return nil
        }
        return entry.response
    }

    func set(_ response: DirectLinkResponse, forKey key: String) {
        entries[key] = Entry(response: response, expiresAt: Date().addingTimeInterval(ttl))
        if entries.count > 256 {
            let now = Date()
            entries = entries.filter { $0.value.expiresAt > now }
            if entries.count > 256 {
                let overflow = entries.count - 256
                let oldestKeys = entries
                    .sorted { $0.value.expiresAt < $1.value.expiresAt }
                    .prefix(overflow)
                    .map(\.key)
                for k in oldestKeys {
                    entries.removeValue(forKey: k)
                }
            }
        }
    }

    func remove(key: String) {
        entries.removeValue(forKey: key)
    }

    func clearAll() {
        entries.removeAll()
    }
}

/// Chunked per-task `URLSessionDataDelegate` that streams 16–64 KiB `Data` buffers directly from
/// a shared pooled `URLSession` without byte-by-byte `AsyncBytes` overhead, rejecting unexpected
/// full-file `200 OK` responses on headers and cancelling cleanly on Swift Task cancellation.
private final class BoundedRangeFetchDelegate: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private let hardLimit: Int
    private let rejectFull200: Bool
    private let rejectLarge200: Bool

    private weak var boundTask: URLSessionDataTask?
    private var continuation: CheckedContinuation<(Data, URLResponse), Error>?
    private var cancelled = false
    private var receivedResponse: URLResponse?
    private var buffer = Data()

    init(hardLimit: Int, rejectFull200: Bool, rejectLarge200: Bool) {
        self.hardLimit = max(1, hardLimit)
        self.rejectFull200 = rejectFull200
        self.rejectLarge200 = rejectLarge200
        super.init()
        self.buffer.reserveCapacity(min(self.hardLimit, 2 * 1024 * 1024))
    }

    func bind(task: URLSessionDataTask) {
        lock.lock()
        boundTask = task
        lock.unlock()
    }

    func start(continuation: CheckedContinuation<(Data, URLResponse), Error>) {
        lock.lock()
        if cancelled {
            lock.unlock()
            continuation.resume(throwing: CancellationError())
            return
        }
        self.continuation = continuation
        let task = boundTask
        lock.unlock()
        task?.resume()
    }

    func cancel() {
        lock.lock()
        cancelled = true
        let cont = continuation
        continuation = nil
        let task = boundTask
        lock.unlock()
        task?.cancel()
        cont?.resume(throwing: CancellationError())
    }

    private func finish(_ result: Result<(Data, URLResponse), Error>) {
        lock.lock()
        guard let cont = continuation else {
            lock.unlock()
            return
        }
        continuation = nil
        lock.unlock()
        cont.resume(with: result)
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        lock.lock()
        if cancelled || continuation == nil {
            lock.unlock()
            completionHandler(.cancel)
            return
        }
        receivedResponse = response
        lock.unlock()

        guard let http = response as? HTTPURLResponse else {
            finish(.success((Data(), response)))
            completionHandler(.cancel)
            return
        }
        guard http.statusCode == 200 || http.statusCode == 206 else {
            // Do not buffer arbitrary error bodies.
            finish(.success((Data(), response)))
            completionHandler(.cancel)
            return
        }
        if http.statusCode == 200 {
            let contentType = http.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
            if contentType.contains("text/html") || contentType.contains("application/json") {
                // Cloud error/login pages masquerading as 200 OK: return headers cleanly without
                // buffering the body so callers can detect expired signed URLs and refresh /api/fs/link.
                finish(.success((Data(), response)))
                completionHandler(.cancel)
                return
            }
            if rejectFull200 {
                finish(.failure(NSError(
                    domain: "CryptProxy",
                    code: 6,
                    userInfo: [NSLocalizedDescriptionKey: "上游未返回 206 Range"]
                )))
                completionHandler(.cancel)
                return
            }
            let cl = http.expectedContentLength
            if rejectLarge200 && cl > Int64(hardLimit) {
                finish(.failure(NSError(
                    domain: "CryptProxy",
                    code: 6,
                    userInfo: [NSLocalizedDescriptionKey: "上游忽略 Range 返回了完整大文件"]
                )))
                completionHandler(.cancel)
                return
            }
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !data.isEmpty else { return }
        var finishedPayload: (Data, URLResponse)?
        lock.lock()
        if cancelled || continuation == nil {
            lock.unlock()
            dataTask.cancel()
            return
        }
        let remaining = hardLimit - buffer.count
        if remaining > 0 {
            if data.count <= remaining {
                buffer.append(data)
            } else {
                buffer.append(data.prefix(remaining))
            }
        }
        if buffer.count >= hardLimit, let resp = receivedResponse {
            finishedPayload = (buffer, resp)
            buffer = Data()
        }
        lock.unlock()

        if let payload = finishedPayload {
            finish(.success(payload))
            dataTask.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let isCancelled = cancelled
        let resp = receivedResponse
        let data = buffer
        buffer = Data()
        receivedResponse = nil
        boundTask = nil
        lock.unlock()

        if let error {
            if isCancelled || (error as NSError).code == NSURLErrorCancelled {
                finish(.failure(CancellationError()))
            } else {
                finish(.failure(error))
            }
            return
        }
        if let resp {
            finish(.success((data, resp)))
        } else {
            finish(.failure(URLError(.badServerResponse)))
        }
    }
}

/// Actor backing one encrypted file on Google Drive (or any Range-capable upstream returned
/// by OpenList admin `POST /api/fs/link`), with shared HTTP/2 connection pooling, adaptive
/// sequential read-ahead prefetching, transient retry backoff, and a 16 MB decrypted block cache.
/// Thread-safe snapshot of a file's disk-cached ciphertext block bitmask so cold sequential
/// streaming can skip `CiphertextBlockStore` actor hops completely when no requested blocks exist on disk.
private final class LockedDiskBitmaskBox: @unchecked Sendable {
    private let lock = NSLock()
    private var initialized = false
    private var bitmask: BlockBitmask?

    func setSnapshot(_ mask: BlockBitmask?) {
        lock.lock()
        initialized = true
        bitmask = mask
        lock.unlock()
    }

    func markPresent(_ indices: [UInt64]) {
        guard !indices.isEmpty else { return }
        lock.lock()
        if var mask = bitmask {
            for idx in indices {
                mask.markPresent(idx)
            }
            bitmask = mask
        }
        lock.unlock()
    }

    var isCompleteOnDisk: Bool {
        lock.lock()
        defer { lock.unlock() }
        return initialized && (bitmask?.isComplete == true)
    }

    /// Returns the subset of `indices` that are known (or possibly, if uninitialized) present on disk.
    func candidatesPresentOnDisk(from indices: [UInt64]) -> [UInt64] {
        lock.lock()
        defer { lock.unlock() }
        guard initialized else { return indices }
        guard let mask = bitmask, mask.presentCount > 0 else { return [] }
        return indices.filter { mask.contains($0) }
    }
}

/// Coalesces Poly1305-verified ciphertext blocks from continuous streaming into 64-block (~4 MiB)
/// background disk writes so `CiphertextBlockStore` actor contention never stalls playback.
private final class CiphertextWriteBatcher: @unchecked Sendable {
    private static let batchBlockThreshold = 64 // ~4 MiB per coalesced disk write

    private let lock = NSLock()
    private let fileKey: String
    private let encryptedSize: Int64
    private let header32: Data
    private let plaintextSize: Int64
    private let bitmaskBox: LockedDiskBitmaskBox
    private var pendingBlocks: [UInt64: Data] = [:]

    init(
        fileKey: String,
        encryptedSize: Int64,
        header32: Data,
        plaintextSize: Int64,
        bitmaskBox: LockedDiskBitmaskBox
    ) {
        self.fileKey = fileKey
        self.encryptedSize = encryptedSize
        self.header32 = header32
        self.plaintextSize = plaintextSize
        self.bitmaskBox = bitmaskBox
    }

    func enqueue(blockIndex: UInt64, ciphertext: Data) {
        var batchToWrite: [UInt64: Data]?
        lock.lock()
        pendingBlocks[blockIndex] = ciphertext
        if pendingBlocks.count >= Self.batchBlockThreshold {
            batchToWrite = pendingBlocks
            pendingBlocks = [:]
            pendingBlocks.reserveCapacity(Self.batchBlockThreshold)
        }
        lock.unlock()

        if let batch = batchToWrite {
            dispatchWrite(batch, persistMetaImmediately: false)
        }
    }

    func flush(persistMetaImmediately: Bool = true) {
        var batchToWrite: [UInt64: Data] = [:]
        lock.lock()
        if !pendingBlocks.isEmpty {
            batchToWrite = pendingBlocks
            pendingBlocks = [:]
        }
        lock.unlock()

        if !batchToWrite.isEmpty {
            dispatchWrite(batchToWrite, persistMetaImmediately: persistMetaImmediately)
        } else if persistMetaImmediately {
            let fk = fileKey
            Task.detached(priority: .utility) {
                await CiphertextBlockStore.shared.flushMeta(for: fk)
            }
        }
    }

    private func dispatchWrite(_ batch: [UInt64: Data], persistMetaImmediately: Bool) {
        let fk = fileKey
        let encSize = encryptedSize
        let hdr = header32
        let ptSize = plaintextSize
        let box = bitmaskBox
        let writtenIndices = Array(batch.keys)
        Task.detached(priority: .utility) {
            await CiphertextBlockStore.shared.writeCiphertextBlocks(
                fileKey: fk,
                blocks: batch,
                encryptedSize: encSize,
                header32: hdr,
                plaintextSize: ptSize,
                persistMetaImmediately: persistMetaImmediately
            )
            box.markPresent(writtenIndices)
        }
    }
}

actor CryptFileSession {
    /// Shared HTTP/2 + TLS 1.3 connection pool across all encrypted files & thumbnails.
    static let sharedUpstreamSession: URLSession = {
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 300
        cfg.httpMaximumConnectionsPerHost = 12
        cfg.waitsForConnectivity = true
        cfg.requestCachePolicy = .reloadIgnoringLocalCacheData
        cfg.urlCache = nil
        return URLSession(configuration: cfg)
    }()

    struct Metadata: Sendable {
        let encryptedSize: Int64
        let plaintextSize: Int64
        let header32: Data
        let headerNonce: Data
        let directURL: URL
        let headers: [String: String]
        let mimeType: String

        init(
            encryptedSize: Int64,
            plaintextSize: Int64,
            header32: Data? = nil,
            headerNonce: Data,
            directURL: URL,
            headers: [String: String],
            mimeType: String
        ) {
            self.encryptedSize = encryptedSize
            self.plaintextSize = plaintextSize
            if let header32, header32.count == RcloneCryptEngine.fileHeaderSize {
                self.header32 = Data(header32)
            } else {
                var reconstructed = Data("RCLONE\0\0".utf8)
                reconstructed.append(headerNonce)
                self.header32 = reconstructed
            }
            self.headerNonce = headerNonce
            self.directURL = directURL
            self.headers = headers
            self.mimeType = mimeType
        }
    }

    let id: String
    let displayName: String
    let serverBase: URL
    let adminToken: String?
    let remoteEncryptedPath: String
    let engine: RcloneCryptEngine

    nonisolated var fileKey: String {
        CiphertextBlockStore.fileKey(serverBase: serverBase, remoteEncryptedPath: remoteEncryptedPath)
    }

    private let httpSession: URLSession
    private var metadata: Metadata?
    private var blockCache: [UInt64: Data] = [:]
    private var cacheOrder: [UInt64] = []
    private let maxCachedBlocks = 256 // ~16 MB plaintext cache
    private let maxBlocksPerFetch: UInt64 = 64 // 4 MiB per Range fetch
    private var lastFetchedEndBlock: UInt64?
    private var sequentialStreak: Int = 0
    private var tailPrefetchTask: Task<Void, Never>?
    private var primaryStream: ProgressiveCryptStream?
    private var ciphertextBatcher: CiphertextWriteBatcher?
    private let diskBitmaskBox = LockedDiskBitmaskBox()
    private var linkCacheKey: String { "\(serverBase.absoluteString)|\(remoteEncryptedPath)" }

    init(
        id: String,
        displayName: String,
        serverBase: URL,
        adminToken: String?,
        remoteEncryptedPath: String,
        engine: RcloneCryptEngine
    ) {
        self.id = id
        self.displayName = displayName
        self.serverBase = serverBase
        self.adminToken = adminToken
        self.remoteEncryptedPath = remoteEncryptedPath
        self.engine = engine
        self.httpSession = Self.sharedUpstreamSession
    }

    func ensureMetadata(forceRefreshLink: Bool = false) async throws -> Metadata {
        try await ensureMetadataInternal(forceRefreshLink: forceRefreshLink, allowTailPrefetch: true)
    }

    fileprivate func ensureMetadataInternal(
        forceRefreshLink: Bool,
        allowTailPrefetch: Bool
    ) async throws -> Metadata {
        if let existing = metadata, !forceRefreshLink {
            return existing
        }

        // Instant zero-RTT offline/cached startup when CiphertextBlockStore holds verified metadata
        // for a complete cached file (or partial metadata while offline).
        if !forceRefreshLink && metadata == nil {
            if let cachedMeta = await CiphertextBlockStore.shared.loadMeta(for: fileKey) {
                if let existing = metadata {
                    return existing
                }
                let cachedHeader32 = Data(cachedMeta.header32)
                if cachedHeader32.count == RcloneCryptEngine.fileHeaderSize,
                   engine.checkMagic(cachedHeader32),
                   let verifiedPT = engine.decryptedSize(encryptedSize: cachedMeta.encryptedSize),
                   verifiedPT == cachedMeta.plaintextSize {
                    diskBitmaskBox.setSnapshot(cachedMeta.bitmask)
                    if cachedMeta.isComplete || ResourceGuardrailMonitor.currentPolicy().isOffline {
                        let nonce = Data(cachedHeader32[8..<RcloneCryptEngine.fileHeaderSize])
                        let mime = Self.mimeType(for: displayName)
                        let offlineMeta = Metadata(
                            encryptedSize: cachedMeta.encryptedSize,
                            plaintextSize: cachedMeta.plaintextSize,
                            header32: cachedHeader32,
                            headerNonce: nonce,
                            directURL: serverBase,
                            headers: [:],
                            mimeType: mime
                        )
                        metadata = offlineMeta
                        AppLogger.shared.info("Crypt", "Ready (disk cache hit) name=\(displayName) ptSize=\(cachedMeta.plaintextSize) complete=\(cachedMeta.isComplete)")
                        return offlineMeta
                    }
                }
            } else {
                diskBitmaskBox.setSnapshot(nil)
            }
        }

        let link: DirectLinkResponse
        if !forceRefreshLink, let cached = await DirectLinkCache.shared.get(key: linkCacheKey) {
            link = cached
        } else {
            if forceRefreshLink {
                await DirectLinkCache.shared.remove(key: linkCacheKey)
            }
            let api = OpenListAPI(baseURL: serverBase, token: adminToken)
            let fetched = try await api.fetchDirectLink(path: remoteEncryptedPath)
            await DirectLinkCache.shared.set(fetched, forKey: linkCacheKey)
            link = fetched
        }
        guard let directURL = URL(string: link.url), !link.url.isEmpty else {
            throw NSError(domain: "CryptProxy", code: 1, userInfo: [NSLocalizedDescriptionKey: "直链为空"])
        }
        let headers = link.flatHeaders

        if var existing = metadata, forceRefreshLink {
            existing = Metadata(
                encryptedSize: existing.encryptedSize,
                plaintextSize: existing.plaintextSize,
                header32: existing.header32,
                headerNonce: existing.headerNonce,
                directURL: directURL,
                headers: headers,
                mimeType: existing.mimeType
            )
            metadata = existing
            primaryStream?.updateSource(ProgressiveCryptStreamSource(url: directURL, headers: headers))
            return existing
        }

        // Single-RTT warmup: fetch 32B header + up to 4 initial encrypted blocks (256 KiB)
        // so opening a video decrypts block 0..3 immediately with zero extra Google Drive round-trip.
        let initialEnd = RcloneCryptEngine.fileHeaderSize + 4 * RcloneCryptEngine.blockSize - 1
        var data = Data()
        var httpResp: HTTPURLResponse?
        var authRetried = false
        var transientAttempt = 0
        var activeURL = directURL
        var activeHeaders = headers

        while true {
            try Task.checkCancellation()
            var req = URLRequest(url: activeURL)
            req.timeoutInterval = 20
            req.setValue("bytes=0-\(initialEnd)", forHTTPHeaderField: "Range")
            for (k, v) in activeHeaders { req.setValue(v, forHTTPHeaderField: k) }

            do {
                let (d, resp) = try await Self.fetchBoundedRangeData(
                    session: httpSession,
                    request: req,
                    expectedMaxBytes: initialEnd + 1,
                    rejectFull200: false
                )
                guard let http = resp as? HTTPURLResponse else {
                    throw OpenListAPIError.httpStatus(-1, "直连响应异常")
                }
                if Self.shouldRefreshExpiredDirectLink(http: http), !authRetried, !forceRefreshLink {
                    authRetried = true
                    AppLogger.shared.warn("Crypt", "Direct link HTTP \(http.statusCode) (ct=\(http.value(forHTTPHeaderField: "Content-Type") ?? "-")); refreshing token via /api/fs/link")
                    await DirectLinkCache.shared.remove(key: linkCacheKey)
                    let api = OpenListAPI(baseURL: serverBase, token: adminToken)
                    let fresh = try await api.fetchDirectLink(path: remoteEncryptedPath)
                    await DirectLinkCache.shared.set(fresh, forKey: linkCacheKey)
                    if let u = URL(string: fresh.url), !fresh.url.isEmpty {
                        activeURL = u
                        activeHeaders = fresh.flatHeaders
                        continue
                    }
                }
                if (http.statusCode == 429 || http.statusCode == 500 || http.statusCode == 502 || http.statusCode == 503 || http.statusCode == 504), transientAttempt < 2 {
                    transientAttempt += 1
                    try await Task.sleep(nanoseconds: UInt64(transientAttempt) * 200_000_000)
                    continue
                }
                if http.statusCode == 200 && Self.shouldRefreshExpiredDirectLink(http: http) {
                    throw OpenListAPIError.httpStatus(http.statusCode, "直连返回错误页面，加密文件头无效")
                }
                guard (200...299).contains(http.statusCode) else {
                    throw OpenListAPIError.httpStatus(http.statusCode, "直连加密文件头失败")
                }
                data = d
                httpResp = http
                break
            } catch {
                if error is CancellationError || Task.isCancelled { throw error }
                if transientAttempt < 2, Self.isTransientNetworkError(error) {
                    transientAttempt += 1
                    try await Task.sleep(nanoseconds: UInt64(transientAttempt) * 200_000_000)
                    continue
                }
                throw error
            }
        }
        guard let http = httpResp else {
            throw OpenListAPIError.httpStatus(-1, "直连加密文件头失败")
        }
        guard data.count >= RcloneCryptEngine.fileHeaderSize, engine.checkMagic(data) else {
            throw NSError(domain: "CryptProxy", code: 2, userInfo: [NSLocalizedDescriptionKey: "不是有效的 RCLONE 加密文件头"])
        }

        // Reject chunked 200 OK responses lacking both Content-Range and Content-Length when
        // truncated at initialEnd + 1, because the true total encrypted size cannot be inferred.
        let hasContentRange = http.value(forHTTPHeaderField: "Content-Range") != nil
        let hasContentLength = http.value(forHTTPHeaderField: "Content-Length").flatMap(Int64.init) != nil
        if http.statusCode == 200 && !hasContentRange && !hasContentLength && data.count >= initialEnd + 1 {
            throw NSError(
                domain: "CryptProxy",
                code: 6,
                userInfo: [NSLocalizedDescriptionKey: "上游返回无长度 chunked 200 响应，无法确定加密文件大小"]
            )
        }

        let encTotal = Self.parseTotalSize(from: http, fallbackCount: Int64(data.count))
        guard let ptTotal = engine.decryptedSize(encryptedSize: encTotal) else {
            throw NSError(domain: "CryptProxy", code: 3, userInfo: [NSLocalizedDescriptionKey: "加密文件大小异常 (\(encTotal))"])
        }

        let header32 = Data(data.prefix(RcloneCryptEngine.fileHeaderSize))
        let nonce = Data(header32[8..<RcloneCryptEngine.fileHeaderSize])
        let mime = Self.mimeType(for: displayName)
        let meta = Metadata(
            encryptedSize: encTotal,
            plaintextSize: ptTotal,
            header32: header32,
            headerNonce: nonce,
            directURL: activeURL,
            headers: activeHeaders,
            mimeType: mime
        )
        metadata = meta

        // Decrypt and cache any initial blocks already returned alongside the 32B header,
        // collecting Poly1305-verified ciphertext blocks for persistent disk caching.
        var initialVerifiedCT: [UInt64: Data] = [:]
        if data.count > RcloneCryptEngine.fileHeaderSize {
            var offset = RcloneCryptEngine.fileHeaderSize
            var blockIdx: UInt64 = 0
            while offset < data.count {
                let remaining = data.count - offset
                let ctLen = min(RcloneCryptEngine.blockSize, remaining)
                guard ctLen > RcloneCryptEngine.blockHeaderSize else { break }
                // Only cache full blocks or the true final block of the file.
                let isLastFileBlock = Int64(offset + ctLen) >= encTotal
                if ctLen == RcloneCryptEngine.blockSize || isLastFileBlock {
                    let slice = data[offset..<(offset + ctLen)]
                    if let pt = engine.decryptBlock(headerNonce: nonce, blockIndex: blockIdx, ciphertext: slice) {
                        storeBlock(pt, for: blockIdx)
                        initialVerifiedCT[blockIdx] = Data(slice)
                        lastFetchedEndBlock = blockIdx
                    } else {
                        break
                    }
                    offset += ctLen
                    blockIdx += 1
                } else {
                    break
                }
            }
        }

        // Ensure diskBitmaskBox holds an accurate totalBlocks bitmask for cold files.
        let totalFileBlocksForMask = ptTotal > 0
            ? UInt64((ptTotal + Int64(RcloneCryptEngine.blockDataSize) - 1) / Int64(RcloneCryptEngine.blockDataSize))
            : 0
        if !diskBitmaskBox.isCompleteOnDisk {
            if diskBitmaskBox.candidatesPresentOnDisk(from: [0]).isEmpty {
                diskBitmaskBox.setSnapshot(BlockBitmask(totalBlocks: totalFileBlocksForMask))
            }
        }

        // Persist header + initial verified ciphertext blocks asynchronously in a detached task.
        let fk = fileKey
        let ctBlocksToPersist = initialVerifiedCT
        let maskBox = diskBitmaskBox
        Task.detached(priority: .utility) {
            if ctBlocksToPersist.isEmpty {
                await CiphertextBlockStore.shared.saveHeader(
                    fileKey: fk,
                    header32: header32,
                    encryptedSize: encTotal,
                    plaintextSize: ptTotal
                )
            } else {
                await CiphertextBlockStore.shared.writeCiphertextBlocks(
                    fileKey: fk,
                    blocks: ctBlocksToPersist,
                    encryptedSize: encTotal,
                    header32: header32,
                    plaintextSize: ptTotal
                )
                maskBox.markPresent(Array(ctBlocksToPersist.keys))
            }
        }

        // MP4/MKV Tail-moov automatic prefetch so AVPlayer / AetherEngine finds non-fast-start
        // container indices instantaneously when guardrails allow opportunistic prefetch.
        if allowTailPrefetch,
           let block0 = blockCache[0],
           ptTotal > Int64(RcloneCryptEngine.blockDataSize) {
            let hint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
                headBytes: block0,
                fileExtension: PathUtils.fileExtension(of: displayName),
                totalPlaintextSize: ptTotal
            )
            if !hint.isFastStart,
               hint.tailPrefetchBytes > 0,
               ResourceGuardrailMonitor.currentPolicy().allowOpportunisticPrefetch {
                let maxTailBytes: Int64 = 2 * 1024 * 1024
                let clampedTail = min(hint.tailPrefetchBytes, maxTailBytes)
                let tailStart = max(0, ptTotal - clampedTail)
                let tailEnd = ptTotal - 1
                if tailEnd >= tailStart {
                    tailPrefetchTask?.cancel()
                    tailPrefetchTask = Task(priority: .low) { [weak self] in
                        guard let self else { return }
                        do {
                            _ = try await self.readDecryptedRangeInternal(
                                start: tailStart,
                                endInclusive: tailEnd,
                                updateSequentialCursor: false
                            )
                            AppLogger.shared.info("Crypt", "Tail-moov prefetched (\(hint.containerKind)) bytes=\(tailEnd - tailStart + 1) name=\(self.displayName)")
                        } catch {
                            // Opportunistic tail prefetch failure is non-fatal.
                        }
                    }
                }
            }
        }

        AppLogger.shared.info("Crypt", "Ready name=\(displayName) host=\(activeURL.host ?? "?") ptSize=\(ptTotal) prewarmed=\(blockCache.count)")
        return meta
    }

    /// Creates (or returns) the continuous pipelined `ProgressiveCryptStream` backing primary
    /// sequential playback for this session.
    ///
    /// Returns `nil` when the file is empty, already 100% cached on disk in `CiphertextBlockStore`,
    /// or the device is offline — in which case reads serve instantaneously from local storage.
    func preparePrimaryStream() async throws -> ProgressiveCryptStream? {
        if let existing = primaryStream {
            return existing
        }
        var meta = try await ensureMetadata()
        guard meta.plaintextSize > 0 else { return nil }
        if diskBitmaskBox.isCompleteOnDisk || ResourceGuardrailMonitor.currentPolicy().isOffline {
            return nil
        }
        if meta.directURL == serverBase {
            meta = try await ensureMetadata(forceRefreshLink: true)
        }
        if let existing = primaryStream {
            return existing
        }

        let batcher = CiphertextWriteBatcher(
            fileKey: fileKey,
            encryptedSize: meta.encryptedSize,
            header32: meta.header32,
            plaintextSize: meta.plaintextSize,
            bitmaskBox: diskBitmaskBox
        )
        ciphertextBatcher = batcher

        let stream = ProgressiveCryptStream(
            urlSession: httpSession,
            engine: engine,
            encryptedSize: meta.encryptedSize,
            plaintextSize: meta.plaintextSize,
            headerNonce: meta.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: meta.directURL, headers: meta.headers),
            prewarmedBlocks: blockCache,
            refreshSource: { [weak self] in
                guard let self else { throw CancellationError() }
                let refreshed = try await self.ensureMetadata(forceRefreshLink: true)
                return ProgressiveCryptStreamSource(url: refreshed.directURL, headers: refreshed.headers)
            },
            onVerifiedCiphertextBlock: { blockIdx, ctData in
                batcher.enqueue(blockIndex: blockIdx, ciphertext: ctData)
            },
            onFlushCiphertext: {
                batcher.flush(persistMetaImmediately: true)
            }
        )
        primaryStream = stream
        return stream
    }

    /// Reads and decrypts plaintext bytes in `[start, endInclusive]`.
    ///
    /// - When `isPrimary == true`, uses the continuous pipelined `ProgressiveCryptStream` (unless
    ///   the file is already completely cached on disk / offline).
    /// - When `isPrimary == false` (independent subtitle/scrub side readers or thumbnail peeks),
    ///   peeks the primary stream's decrypted RAM first and isolates any cache miss to bounded
    ///   <= 256 KiB fetches without disrupting or evicting the primary playback stream.
    func readDecryptedRange(start: Int64, endInclusive: Int64, isPrimary: Bool = true) async throws -> Data {
        if isPrimary, let stream = try await preparePrimaryStream() {
            return try await stream.readExactRangeAsync(start: start, endInclusive: endInclusive)
        }
        return try await readDecryptedRangeInternal(
            start: start,
            endInclusive: endInclusive,
            updateSequentialCursor: isPrimary,
            capSideReadBlocks: !isPrimary
        )
    }

    private func readDecryptedRangeInternal(
        start: Int64,
        endInclusive: Int64,
        updateSequentialCursor: Bool,
        capSideReadBlocks: Bool = false
    ) async throws -> Data {
        let meta = try await ensureMetadata()
        guard meta.plaintextSize > 0 else { return Data() }
        let safeStart = max(0, min(start, meta.plaintextSize - 1))
        let safeEnd = max(safeStart, min(endInclusive, meta.plaintextSize - 1))
        let wantedLen = Int(safeEnd - safeStart + 1)

        let firstBlock = UInt64(safeStart / Int64(RcloneCryptEngine.blockDataSize))
        let lastBlock = UInt64(safeEnd / Int64(RcloneCryptEngine.blockDataSize))
        let totalFileBlocks = UInt64((meta.plaintextSize + Int64(RcloneCryptEngine.blockDataSize) - 1) / Int64(RcloneCryptEngine.blockDataSize))
        let maxFileBlock = totalFileBlocks > 0 ? totalFileBlocks - 1 : 0
        let isSmallStreamRead = (lastBlock - firstBlock + 1) <= 4

        // 1. Snapshot already-cached RAM blocks before any `await` so evictions cannot drop them.
        var collected: [UInt64: Data] = [:]
        collected.reserveCapacity(Int(lastBlock - firstBlock + 1))
        var missingFromRAM: [UInt64] = []

        for b in firstBlock...lastBlock {
            if let cached = blockCache[b] {
                collected[b] = cached
            } else if let streamCached = primaryStream?.copyCachedBlock(b) {
                collected[b] = streamCached
            } else {
                missingFromRAM.append(b)
            }
        }

        // 2. Check persistent CiphertextBlockStore ONLY for blocks present in `diskBitmaskBox`
        //    (zero actor hop on cold playback).
        if !missingFromRAM.isEmpty {
            let diskCandidates = diskBitmaskBox.candidatesPresentOnDisk(from: missingFromRAM)
            if !diskCandidates.isEmpty {
                let diskBlocks = await CiphertextBlockStore.shared.readCiphertextBlocks(
                    fileKey: fileKey,
                    indices: diskCandidates
                )
                for b in diskCandidates {
                    if collected[b] != nil { continue }
                    if let cached = blockCache[b] {
                        collected[b] = cached
                        continue
                    }
                    if let ct = diskBlocks[b],
                       let pt = engine.decryptBlock(headerNonce: meta.headerNonce, blockIndex: b, ciphertext: ct) {
                        collected[b] = pt
                        storeBlock(pt, for: b)
                    }
                    // Corrupted disk blocks failing Poly1305 remain uncollected and fall through to network re-fetch.
                }
            }
        }

        // 3. Build contiguous network fetch ranges ONLY for blocks missing from both RAM and disk.
        var missingRanges: [(UInt64, UInt64)] = []
        var missingStart: UInt64?

        for b in firstBlock...lastBlock {
            if collected[b] != nil {
                if let ms = missingStart {
                    missingRanges.append((ms, b - 1))
                    missingStart = nil
                }
            } else if missingStart == nil {
                missingStart = b
            }
        }
        if let ms = missingStart {
            missingRanges.append((ms, lastBlock))
        }

        for (rangeIdx, range) in missingRanges.enumerated() {
            let isLastMissingRange = (rangeIdx == missingRanges.count - 1)
            var cursorBlock = range.0
            while cursorBlock <= range.1 {
                // Re-check blockCache after prior suspension points in case a concurrent caller populated it.
                if let cached = blockCache[cursorBlock] {
                    collected[cursorBlock] = cached
                    cursorBlock += 1
                    continue
                }
                let subStart = cursorBlock
                let perFetchLimit: UInt64 = capSideReadBlocks ? min(maxBlocksPerFetch, 4) : maxBlocksPerFetch
                var subEnd = min(range.1, subStart + perFetchLimit - 1)
                var probe = subStart + 1
                while probe <= subEnd {
                    if let cached = blockCache[probe] {
                        collected[probe] = cached
                        subEnd = probe - 1
                        break
                    }
                    probe += 1
                }

                var fetchEnd = subEnd
                if updateSequentialCursor && isSmallStreamRead && isLastMissingRange && subEnd == range.1 {
                    let isSequential: Bool
                    if let lastEnd = lastFetchedEndBlock {
                        let gap = subStart > lastEnd ? subStart - lastEnd : 0
                        isSequential = (gap == 1 || gap == 2)
                    } else {
                        isSequential = false
                    }
                    if isSequential {
                        sequentialStreak = min(4, sequentialStreak + 1)
                    } else {
                        sequentialStreak = 0
                    }
                    // Guardrail-aware adaptive read-ahead.
                    let policy = ResourceGuardrailMonitor.currentPolicy()
                    if policy.allowOpportunisticPrefetch && policy.recommendedReadAheadBlocks > 0 {
                        let baseAheadBlocks: UInt64
                        switch sequentialStreak {
                        case 0: baseAheadBlocks = 4   // 256 KiB on cold/random seek
                        case 1: baseAheadBlocks = 16  // 1 MiB
                        default: baseAheadBlocks = 32 // 2 MiB on sustained sequential playback
                        }
                        let aheadBlocks = min(baseAheadBlocks, policy.recommendedReadAheadBlocks)
                        if aheadBlocks > 0 {
                            let targetEnd = min(maxFileBlock, subStart + aheadBlocks - 1)
                            if targetEnd > fetchEnd {
                                var extended = fetchEnd
                                var extProbe = fetchEnd + 1
                                while extProbe <= targetEnd && blockCache[extProbe] == nil {
                                    extended = extProbe
                                    if extProbe == targetEnd { break }
                                    extProbe += 1
                                }
                                fetchEnd = extended
                            }
                        }
                    }
                }

                let fetched = try await fetchAndCacheBlocks(
                    from: subStart,
                    to: fetchEnd,
                    updateSequentialCursor: updateSequentialCursor
                )
                for b in subStart...subEnd {
                    if let blockData = fetched[b] {
                        collected[b] = blockData
                    }
                }
                cursorBlock = subEnd + 1
            }
        }

        var result = Data()
        result.reserveCapacity(wantedLen)
        for b in firstBlock...lastBlock {
            guard let blockPT = collected[b] else {
                throw NSError(domain: "CryptProxy", code: 5, userInfo: [NSLocalizedDescriptionKey: "解密块缺失 #\(b)"])
            }
            let blockOrigin = Int64(b) * Int64(RcloneCryptEngine.blockDataSize)
            let sliceStart = max(0, Int(safeStart - blockOrigin))
            let sliceEnd = min(blockPT.count, Int(safeEnd - blockOrigin + 1))
            if sliceEnd > sliceStart {
                result.append(blockPT[sliceStart..<sliceEnd])
            }
        }
        return result
    }

    private func fetchAndCacheBlocks(
        from startBlock: UInt64,
        to endBlock: UInt64,
        updateSequentialCursor: Bool = true
    ) async throws -> [UInt64: Data] {
        var meta = try await ensureMetadata()
        // If metadata was loaded from offline disk cache without resolving a live direct link,
        // resolve it lazily now that a network block fetch is actually required.
        if meta.directURL == serverBase {
            meta = try await ensureMetadata(forceRefreshLink: true)
        }
        let encStart = Int64(RcloneCryptEngine.fileHeaderSize) + Int64(startBlock) * Int64(RcloneCryptEngine.blockSize)
        let encEndExcl = min(meta.encryptedSize, Int64(RcloneCryptEngine.fileHeaderSize) + Int64(endBlock + 1) * Int64(RcloneCryptEngine.blockSize))
        guard encEndExcl > encStart else {
            throw NSError(domain: "CryptProxy", code: 4, userInfo: [NSLocalizedDescriptionKey: "请求块超出文件范围"])
        }

        var authRetried = false
        var transientAttempt = 0
        var ctData = Data()
        let expectedBytes = Int(encEndExcl - encStart)
        while true {
            try Task.checkCancellation()
            var req = URLRequest(url: meta.directURL)
            req.timeoutInterval = 35
            req.setValue("bytes=\(encStart)-\(encEndExcl - 1)", forHTTPHeaderField: "Range")
            for (k, v) in meta.headers { req.setValue(v, forHTTPHeaderField: k) }

            do {
                let (data, resp) = try await Self.fetchBoundedRangeData(
                    session: httpSession,
                    request: req,
                    expectedMaxBytes: expectedBytes,
                    rejectFull200: true
                )
                guard let http = resp as? HTTPURLResponse else {
                    throw OpenListAPIError.httpStatus(-1, "直连响应异常")
                }
                let status = http.statusCode
                if Self.shouldRefreshExpiredDirectLink(http: http) && !authRetried {
                    authRetried = true
                    AppLogger.shared.warn("Crypt", "Direct link HTTP \(status) (ct=\(http.value(forHTTPHeaderField: "Content-Type") ?? "-")); refreshing token via /api/fs/link")
                    meta = try await ensureMetadata(forceRefreshLink: true)
                    continue
                }
                if (status == 429 || status == 500 || status == 502 || status == 503 || status == 504), transientAttempt < 2 {
                    transientAttempt += 1
                    try await Task.sleep(nanoseconds: UInt64(transientAttempt) * 250_000_000)
                    continue
                }
                guard status == 206 else {
                    if status == 200 {
                        throw NSError(domain: "CryptProxy", code: 6, userInfo: [NSLocalizedDescriptionKey: "上游未返回 206 Range"])
                    }
                    throw OpenListAPIError.httpStatus(status, "直连拉取密文块失败")
                }
                if data.count != expectedBytes {
                    if transientAttempt < 2 {
                        transientAttempt += 1
                        AppLogger.shared.warn("Crypt", "Short range read (\(data.count)/\(expectedBytes)), retry \(transientAttempt)/2")
                        try await Task.sleep(nanoseconds: UInt64(transientAttempt) * 250_000_000)
                        continue
                    }
                    throw NSError(
                        domain: "CryptProxy",
                        code: 7,
                        userInfo: [NSLocalizedDescriptionKey: "密文块长度不足 (\(data.count)/\(expectedBytes))"]
                    )
                }
                ctData = data
                break
            } catch {
                if error is CancellationError || Task.isCancelled { throw error }
                if transientAttempt < 2, Self.isTransientNetworkError(error) {
                    transientAttempt += 1
                    AppLogger.shared.warn("Crypt", "Transient block error, retry \(transientAttempt)/2: \(error.localizedDescription)")
                    try await Task.sleep(nanoseconds: UInt64(transientAttempt) * 250_000_000)
                    continue
                }
                throw error
            }
        }

        var decryptedBlocks: [UInt64: Data] = [:]
        decryptedBlocks.reserveCapacity(Int(endBlock - startBlock + 1))
        var verifiedCiphertextBlocks: [UInt64: Data] = [:]
        verifiedCiphertextBlocks.reserveCapacity(Int(endBlock - startBlock + 1))
        var offset = 0
        for b in startBlock...endBlock {
            let expectedCT = min(RcloneCryptEngine.blockSize, ctData.count - offset)
            guard expectedCT > RcloneCryptEngine.blockHeaderSize else {
                throw NSError(domain: "CryptProxy", code: 7, userInfo: [NSLocalizedDescriptionKey: "密文块长度不足"])
            }
            let slice = ctData[offset..<(offset + expectedCT)]
            guard let pt = engine.decryptBlock(headerNonce: meta.headerNonce, blockIndex: b, ciphertext: slice) else {
                throw NSError(domain: "CryptProxy", code: 8, userInfo: [NSLocalizedDescriptionKey: "XSalsa20-Poly1305 解密校验失败（密钥或密文异常）"])
            }
            storeBlock(pt, for: b)
            decryptedBlocks[b] = pt
            verifiedCiphertextBlocks[b] = Data(slice)
            offset += expectedCT
        }
        if updateSequentialCursor {
            lastFetchedEndBlock = endBlock
        }
        if !verifiedCiphertextBlocks.isEmpty {
            let fk = fileKey
            let blocksToPersist = verifiedCiphertextBlocks
            let encSize = meta.encryptedSize
            let header32 = meta.header32
            let ptSize = meta.plaintextSize
            let maskBox = diskBitmaskBox
            Task.detached(priority: .utility) {
                await CiphertextBlockStore.shared.writeCiphertextBlocks(
                    fileKey: fk,
                    blocks: blocksToPersist,
                    encryptedSize: encSize,
                    header32: header32,
                    plaintextSize: ptSize
                )
                maskBox.markPresent(Array(blocksToPersist.keys))
            }
        }
        return decryptedBlocks
    }

    private static func shouldRefreshExpiredDirectLink(http: HTTPURLResponse) -> Bool {
        switch http.statusCode {
        case 400, 401, 403, 404:
            return true
        case 200:
            let contentType = http.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
            return contentType.contains("text/html") || contentType.contains("application/json")
        default:
            return false
        }
    }

    static func fetchBoundedRangeData(
        session: URLSession,
        request: URLRequest,
        expectedMaxBytes: Int,
        rejectFull200: Bool = false
    ) async throws -> (Data, URLResponse) {
        let hardLimit = max(expectedMaxBytes, 64 * 1024)
        let delegate = BoundedRangeFetchDelegate(
            hardLimit: hardLimit,
            rejectFull200: rejectFull200,
            rejectLarge200: expectedMaxBytes <= 512 * 1024
        )
        let task = session.dataTask(with: request)
        delegate.bind(task: task)
        task.delegate = delegate

        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                delegate.start(continuation: continuation)
            }
        } onCancel: {
            task.cancel()
            delegate.cancel()
        }
    }

    private static func isTransientNetworkError(_ error: Error) -> Bool {
        let nsErr = error as NSError
        return nsErr.domain == NSURLErrorDomain && (
            nsErr.code == NSURLErrorNetworkConnectionLost
            || nsErr.code == NSURLErrorTimedOut
            || nsErr.code == NSURLErrorCannotConnectToHost
            || nsErr.code == NSURLErrorDNSLookupFailed
        )
    }

    private func storeBlock(_ data: Data, for index: UInt64) {
        if blockCache[index] == nil {
            cacheOrder.append(index)
        }
        blockCache[index] = data
        while cacheOrder.count > maxCachedBlocks {
            let oldest = cacheOrder.removeFirst()
            if var evicted = blockCache.removeValue(forKey: oldest) {
                RcloneCryptEngine.zeroData(&evicted)
            }
        }
    }

    func invalidate() {
        // Do NOT invalidate the shared pooled HTTP/2 session; close streaming pipeline, flush disk writes, and scrub RAM.
        tailPrefetchTask?.cancel()
        tailPrefetchTask = nil
        primaryStream?.close()
        primaryStream = nil
        ciphertextBatcher?.flush(persistMetaImmediately: true)
        ciphertextBatcher = nil
        for key in Array(blockCache.keys) {
            if var block = blockCache.removeValue(forKey: key) {
                RcloneCryptEngine.zeroData(&block)
            }
        }
        blockCache.removeAll(keepingCapacity: false)
        cacheOrder.removeAll(keepingCapacity: false)
        lastFetchedEndBlock = nil
        sequentialStreak = 0
    }

    private static func parseTotalSize(from http: HTTPURLResponse, fallbackCount: Int64) -> Int64 {
        if let cr = http.value(forHTTPHeaderField: "Content-Range"),
           let slash = cr.lastIndex(of: "/"),
           let total = Int64(cr[cr.index(after: slash)...].trimmingCharacters(in: .whitespaces)) {
            return total
        }
        if let cl = http.value(forHTTPHeaderField: "Content-Length"), let len = Int64(cl) {
            return len
        }
        return fallbackCount
    }

    static func mimeType(for filename: String) -> String {
        let ext = PathUtils.fileExtension(of: filename)
        switch ext {
        case "mp4", "m4v": return "video/mp4"
        case "mov": return "video/quicktime"
        case "mkv": return "video/x-matroska"
        case "webm": return "video/webm"
        case "mp3": return "audio/mpeg"
        case "m4a": return "audio/mp4"
        case "flac": return "audio/flac"
        case "jpg", "jpeg": return "image/jpeg"
        case "png": return "image/png"
        case "gif": return "image/gif"
        case "webp": return "image/webp"
        case "heic": return "image/heic"
        case "pdf": return "application/pdf"
        default:
            if let ut = UTType(filenameExtension: ext), let mime = ut.preferredMIMEType {
                return mime
            }
            return "application/octet-stream"
        }
    }
}

/// Strictly loopback-only (`127.0.0.1`) HTTP/1.1 Range server built on `Network.framework`
/// that feeds decrypted rclone Crypt byte ranges straight into `AVPlayer` with zero VPS video traffic.
final class CryptLocalProxyServer: @unchecked Sendable {
    static let shared = CryptLocalProxyServer()

    private struct ActiveConnectionEntry {
        let connection: NWConnection
        var sessionID: String?
        var task: Task<Void, Never>?
    }

    private enum ParsedRange {
        case none
        case satisfiable(start: Int64, end: Int64)
        case unsatisfiable
    }

    private let queue = DispatchQueue(label: "com.openlistclient.cryptproxy", qos: .userInitiated)
    private let lock = NSLock()
    private var listener: NWListener?
    private var port: UInt16 = 0
    private var isStartingListener: Bool = false
    private var listenerWaiters: [CheckedContinuation<UInt16, Error>] = []
    private var sessions: [String: CryptFileSession] = [:]
    private var sessionOrder: [String] = []
    private var activeConnections: [UUID: ActiveConnectionEntry] = [:]
    private let maxSessions = 12
    private let chunkBatchBytes: Int64 = 2 * 1024 * 1024 // Stream in 2 MiB decrypted slices

    private init() {}

    /// Creates a Crypt session for a file, verifies header/keys immediately via Google Drive Range,
    /// and returns a local `http://127.0.0.1:<port>/crypt/<id>/<name>` URL ready for `AVPlayer`.
    func preparePlaybackURL(
        server: ServerConfig,
        adminToken: String?,
        virtualPath: String,
        filename: String,
        profile: CryptProfile,
        password: String,
        salt: String
    ) async throws -> (localURL: URL, sessionID: String) {
        guard let baseURL = server.baseURL else {
            throw OpenListAPIError.invalidServerURL
        }
        guard let engine = await Task.detached(priority: .userInitiated, operation: {
            RcloneCryptEngine.engine(for: profile, password: password, salt: salt)
        }).value else {
            throw NSError(domain: "CryptProxy", code: 10, userInfo: [NSLocalizedDescriptionKey: "密钥派生失败"])
        }
        guard let encPath = engine.resolveEncryptedRemotePath(forPath: virtualPath) else {
            throw NSError(domain: "CryptProxy", code: 11, userInfo: [NSLocalizedDescriptionKey: "加密路径映射失败"])
        }

        let sid = UUID().uuidString
        let session = CryptFileSession(
            id: sid,
            displayName: filename,
            serverBase: baseURL,
            adminToken: adminToken,
            remoteEncryptedPath: encPath,
            engine: engine
        )
        // Warm header + verify direct Google Drive connectivity & RCLONE magic before handing URL to AVPlayer.
        _ = try await session.ensureMetadata()

        let activePort = try await ensureListenerStarted()
        var evictedSessions: [CryptFileSession] = []
        var evictedConnections: [ActiveConnectionEntry] = []
        lock.withLock {
            sessions[sid] = session
            sessionOrder.append(sid)
            while sessionOrder.count > maxSessions {
                let old = sessionOrder.removeFirst()
                if let oldSess = sessions.removeValue(forKey: old) {
                    evictedSessions.append(oldSess)
                }
                for (cid, entry) in activeConnections where entry.sessionID == old {
                    evictedConnections.append(entry)
                    activeConnections.removeValue(forKey: cid)
                }
            }
        }

        for entry in evictedConnections {
            entry.task?.cancel()
            entry.connection.cancel()
        }
        for oldSess in evictedSessions {
            Task { await oldSess.invalidate() }
        }

        let encodedName = filename.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? "video.mp4"
        guard let localURL = URL(string: "http://127.0.0.1:\(activePort)/crypt/\(sid)/\(encodedName)") else {
            throw NSError(domain: "CryptProxy", code: 12, userInfo: [NSLocalizedDescriptionKey: "本地代理地址无效"])
        }
        AppLogger.shared.info("Crypt", "Loopback URL ready port=\(activePort) name=\(filename)")
        return (localURL, sid)
    }

    /// Fetches up to `maxBytes` decrypted head bytes (default 256 KiB = blocks 0..3) in a single RTT
    /// while persisting verified ciphertext to `CiphertextBlockStore`, then releases session RAM cache.
    func fetchDecryptedHeadBytes(
        server: ServerConfig,
        adminToken: String?,
        virtualPath: String,
        filename: String,
        profile: CryptProfile,
        password: String,
        salt: String,
        maxBytes: Int = 256 * 1024
    ) async throws -> (data: Data, plaintextSize: Int64, fileKey: String) {
        guard let baseURL = server.baseURL else { throw OpenListAPIError.invalidServerURL }
        guard let engine = await Task.detached(priority: .userInitiated, operation: {
            RcloneCryptEngine.engine(for: profile, password: password, salt: salt)
        }).value,
              let encPath = engine.resolveEncryptedRemotePath(forPath: virtualPath) else {
            throw NSError(domain: "CryptProxy", code: 10, userInfo: [NSLocalizedDescriptionKey: "Crypt 初始化失败"])
        }
        let session = CryptFileSession(
            id: UUID().uuidString,
            displayName: filename,
            serverBase: baseURL,
            adminToken: adminToken,
            remoteEncryptedPath: encPath,
            engine: engine
        )
        let fileKey = session.fileKey
        do {
            let meta = try await session.ensureMetadataInternal(forceRefreshLink: false, allowTailPrefetch: false)
            let end = min(meta.plaintextSize - 1, Int64(max(1, maxBytes) - 1))
            let data: Data
            if end >= 0 {
                data = try await session.readDecryptedRange(start: 0, endInclusive: end, isPrimary: false)
            } else {
                data = Data()
            }
            await session.invalidate()
            return (data, meta.plaintextSize, fileKey)
        } catch {
            await session.invalidate()
            throw error
        }
    }

    func fetchDecryptedData(
        server: ServerConfig,
        adminToken: String?,
        virtualPath: String,
        filename: String,
        profile: CryptProfile,
        password: String,
        salt: String,
        maxBytes: Int = 20 * 1024 * 1024
    ) async throws -> Data {
        guard let baseURL = server.baseURL else { throw OpenListAPIError.invalidServerURL }
        guard let engine = await Task.detached(priority: .userInitiated, operation: {
            RcloneCryptEngine.engine(for: profile, password: password, salt: salt)
        }).value,
              let encPath = engine.resolveEncryptedRemotePath(forPath: virtualPath) else {
            throw NSError(domain: "CryptProxy", code: 10, userInfo: [NSLocalizedDescriptionKey: "Crypt 初始化失败"])
        }
        let session = CryptFileSession(
            id: UUID().uuidString,
            displayName: filename,
            serverBase: baseURL,
            adminToken: adminToken,
            remoteEncryptedPath: encPath,
            engine: engine
        )
        defer { Task { await session.invalidate() } }
        let meta = try await session.ensureMetadata()
        let end = min(meta.plaintextSize - 1, Int64(max(1, maxBytes) - 1))
        guard end >= 0 else { return Data() }

        // Read in bounded 4 MiB chunks so large images don't churn the 16 MiB block cache.
        let chunkSize: Int64 = 4 * 1024 * 1024
        var result = Data()
        result.reserveCapacity(Int(end + 1))
        var cursor: Int64 = 0
        while cursor <= end {
            try Task.checkCancellation()
            let sliceEnd = min(end, cursor + chunkSize - 1)
            let chunk = try await session.readDecryptedRange(start: cursor, endInclusive: sliceEnd)
            guard !chunk.isEmpty else {
                throw NSError(domain: "CryptProxy", code: 7, userInfo: [NSLocalizedDescriptionKey: "解密数据读取提前结束"])
            }
            result.append(chunk)
            cursor += Int64(chunk.count)
        }
        return result
    }

    func downloadDecryptedToFile(
        server: ServerConfig,
        adminToken: String?,
        virtualPath: String,
        filename: String,
        destinationURL: URL,
        profile: CryptProfile,
        password: String,
        salt: String,
        onProgress: @escaping @Sendable (Int64, Int64) -> Void
    ) async throws -> Int64 {
        guard let baseURL = server.baseURL else { throw OpenListAPIError.invalidServerURL }
        guard let engine = await Task.detached(priority: .userInitiated, operation: {
            RcloneCryptEngine.engine(for: profile, password: password, salt: salt)
        }).value,
              let encPath = engine.resolveEncryptedRemotePath(forPath: virtualPath) else {
            throw NSError(domain: "CryptProxy", code: 10, userInfo: [NSLocalizedDescriptionKey: "Crypt 初始化失败"])
        }
        let session = CryptFileSession(
            id: UUID().uuidString,
            displayName: filename,
            serverBase: baseURL,
            adminToken: adminToken,
            remoteEncryptedPath: encPath,
            engine: engine
        )
        defer { Task { await session.invalidate() } }
        let meta = try await session.ensureMetadata()
        let fm = FileManager.default
        try? fm.removeItem(at: destinationURL)
        fm.createFile(atPath: destinationURL.path, contents: nil)
        let handle = try FileHandle(forWritingTo: destinationURL)
        var completed = false
        defer {
            try? handle.close()
            if !completed {
                try? fm.removeItem(at: destinationURL)
            }
        }

        var cursor: Int64 = 0
        let total = meta.plaintextSize
        while cursor < total {
            try Task.checkCancellation()
            let batchEnd = min(total - 1, cursor + chunkBatchBytes - 1)
            let chunk = try await session.readDecryptedRange(start: cursor, endInclusive: batchEnd)
            guard !chunk.isEmpty else {
                throw NSError(domain: "CryptProxy", code: 7, userInfo: [NSLocalizedDescriptionKey: "解密下载提前结束"])
            }
            try handle.write(contentsOf: chunk)
            cursor += Int64(chunk.count)
            onProgress(cursor, total)
        }
        completed = true
        return total
    }

    func releaseSession(id: String) {
        var matchingEntries: [ActiveConnectionEntry] = []
        lock.lock()
        let removed = sessions.removeValue(forKey: id)
        sessionOrder.removeAll { $0 == id }
        for (cid, entry) in activeConnections where entry.sessionID == id {
            matchingEntries.append(entry)
            activeConnections.removeValue(forKey: cid)
        }
        lock.unlock()

        for entry in matchingEntries {
            entry.task?.cancel()
            entry.connection.cancel()
        }
        if let removed {
            Task { await removed.invalidate() }
        }
    }

    private func drainActiveSessionsAndConnections() -> [CryptFileSession] {
        let activeSessions: [CryptFileSession]
        let connections: [ActiveConnectionEntry]
        lock.lock()
        activeSessions = Array(sessions.values)
        sessions.removeAll(keepingCapacity: false)
        sessionOrder.removeAll(keepingCapacity: false)
        connections = Array(activeConnections.values)
        activeConnections.removeAll(keepingCapacity: false)
        lock.unlock()

        for entry in connections {
            entry.task?.cancel()
            entry.connection.cancel()
        }
        return activeSessions
    }

    /// Synchronously invalidates all active proxy sessions and connections on AppLock,
    /// immediately preventing further localhost reads and scheduling async decrypted RAM scrubbing.
    func scrubForAppLock() {
        let drained = drainActiveSessionsAndConnections()
        RcloneCryptEngine.clearCache()
        Task.detached(priority: .userInitiated) {
            for session in drained {
                await session.invalidate()
            }
            await DirectLinkCache.shared.clearAll()
        }
    }

    /// Cancels all active proxy connections and awaits full invalidation of all sessions
    /// (zeroing decrypted RAM block caches) and direct-link caches.
    func invalidateAllSessions() async {
        let drained = drainActiveSessionsAndConnections()
        RcloneCryptEngine.clearCache()
        for session in drained {
            await session.invalidate()
        }
        await DirectLinkCache.shared.clearAll()
    }

    private func lookupSession(_ id: String) -> CryptFileSession? {
        lock.lock()
        defer { lock.unlock() }
        return sessions[id]
    }

    private func removeTrackedConnection(_ connID: UUID) {
        lock.lock()
        let entry = activeConnections.removeValue(forKey: connID)
        lock.unlock()
        entry?.task?.cancel()
    }

    private func ensureListenerStarted() async throws -> UInt16 {
        if let p = lock.withLock({ (listener != nil && port > 0) ? port : nil }) {
            return p
        }

        return try await withCheckedThrowingContinuation { continuation in
            queue.async { [weak self] in
                guard let self else {
                    continuation.resume(throwing: NSError(domain: "CryptProxy", code: 20, userInfo: nil))
                    return
                }
                self.lock.lock()
                if self.listener != nil, self.port > 0 {
                    let existing = self.port
                    self.lock.unlock()
                    continuation.resume(returning: existing)
                    return
                }
                self.listenerWaiters.append(continuation)
                if self.isStartingListener {
                    self.lock.unlock()
                    return
                }
                self.isStartingListener = true
                self.lock.unlock()

                let finishAll: (Result<UInt16, Error>) -> Void = { [weak self] result in
                    guard let self else { return }
                    self.lock.lock()
                    self.isStartingListener = false
                    let waiters = self.listenerWaiters
                    self.listenerWaiters.removeAll()
                    self.lock.unlock()
                    for w in waiters {
                        switch result {
                        case .success(let p): w.resume(returning: p)
                        case .failure(let e): w.resume(throwing: e)
                        }
                    }
                }

                let params = NWParameters.tcp
                params.acceptLocalOnly = true
                params.allowLocalEndpointReuse = true
                params.requiredLocalEndpoint = NWEndpoint.hostPort(host: .ipv4(.loopback), port: .any)
                do {
                    let nwListener = try NWListener(using: params)
                    self.lock.lock()
                    self.listener = nwListener
                    self.lock.unlock()

                    nwListener.stateUpdateHandler = { [weak self] state in
                        guard let self else { return }
                        switch state {
                        case .ready:
                            let boundPort = nwListener.port?.rawValue ?? 0
                            if boundPort > 0 {
                                self.lock.lock()
                                self.port = boundPort
                                self.lock.unlock()
                                finishAll(.success(boundPort))
                            } else {
                                self.lock.lock()
                                if self.listener === nwListener {
                                    self.listener = nil
                                    self.port = 0
                                }
                                self.lock.unlock()
                                nwListener.cancel()
                                finishAll(.failure(NSError(domain: "CryptProxy", code: 21, userInfo: [NSLocalizedDescriptionKey: "本地代理端口绑定失败"])))
                            }
                        case .waiting(let err):
                            AppLogger.shared.warn("Crypt", "Local proxy listener waiting: \(err.localizedDescription); resetting listener")
                            self.lock.lock()
                            if self.listener === nwListener {
                                self.listener = nil
                                self.port = 0
                            }
                            self.lock.unlock()
                            nwListener.cancel()
                            finishAll(.failure(err))
                        case .failed(let err):
                            self.lock.lock()
                            if self.listener === nwListener {
                                self.listener = nil
                                self.port = 0
                            }
                            self.lock.unlock()
                            nwListener.cancel()
                            finishAll(.failure(err))
                        case .cancelled:
                            self.lock.lock()
                            if self.listener === nwListener {
                                self.listener = nil
                                self.port = 0
                            }
                            self.lock.unlock()
                            finishAll(.failure(CancellationError()))
                        default:
                            break
                        }
                    }
                    nwListener.newConnectionHandler = { [weak self] conn in
                        self?.handleConnection(conn)
                    }
                    nwListener.start(queue: self.queue)
                } catch {
                    self.lock.lock()
                    self.listener = nil
                    self.port = 0
                    self.lock.unlock()
                    finishAll(.failure(error))
                }
            }
        }
    }

    private func handleConnection(_ connection: NWConnection) {
        let connID = UUID()
        lock.lock()
        activeConnections[connID] = ActiveConnectionEntry(connection: connection, sessionID: nil, task: nil)
        lock.unlock()

        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled:
                self?.removeTrackedConnection(connID)
            default:
                break
            }
        }
        connection.start(queue: queue)
        receiveHTTPRequest(on: connection, connID: connID, buffer: Data())
    }

    private func receiveHTTPRequest(on connection: NWConnection, connID: UUID, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 16384) { [weak self] data, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }
            if error != nil {
                self.removeTrackedConnection(connID)
                connection.cancel()
                return
            }
            var acc = buffer
            if let data { acc.append(data) }
            if let range = acc.range(of: Data("\r\n\r\n".utf8)) {
                let headerData = acc[..<range.lowerBound]
                let headerText = String(decoding: headerData, as: UTF8.self)
                let task = Task { [weak self] in
                    guard let self else { return }
                    await self.processRequest(headerText, on: connection, connID: connID)
                }
                self.lock.lock()
                if self.activeConnections[connID] != nil {
                    self.activeConnections[connID]?.task = task
                } else {
                    task.cancel()
                }
                self.lock.unlock()
            } else if isComplete || acc.count > 65536 {
                self.removeTrackedConnection(connID)
                connection.cancel()
            } else {
                self.receiveHTTPRequest(on: connection, connID: connID, buffer: acc)
            }
        }
    }

    enum ProxyRequestHeadResult: Equatable {
        case valid(method: String, target: String, rangeHeader: String?)
        case rejected(status: String, reason: String)
    }

    static func parseAndValidateRequestHead(_ rawHeaders: String, expectedPort: UInt16) -> ProxyRequestHeadResult {
        let lines = rawHeaders.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else {
            return .rejected(status: "400 Bad Request", reason: "empty request line")
        }
        let parts = requestLine.split(separator: " ")
        guard parts.count >= 2 else {
            return .rejected(status: "400 Bad Request", reason: "malformed request line")
        }
        let method = String(parts[0]).uppercased()
        guard method == "GET" || method == "HEAD" else {
            return .rejected(status: "405 Method Not Allowed", reason: "disallowed method \(method)")
        }

        var hostHeaders: [String] = []
        var rangeHeader: String?
        for line in lines.dropFirst() {
            if let colon = line.firstIndex(of: ":") {
                let key = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
                let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                if key == "host" {
                    hostHeaders.append(value)
                } else if key == "range", rangeHeader == nil {
                    rangeHeader = value
                }
            }
        }

        if hostHeaders.count > 1 {
            return .rejected(status: "403 Forbidden", reason: "duplicate Host headers")
        }
        if let hostHeader = hostHeaders.first,
           !Self.isAllowedLoopbackHost(hostHeader, expectedPort: expectedPort) {
            return .rejected(status: "403 Forbidden", reason: "disallowed Host header: \(hostHeader)")
        }

        return .valid(method: method, target: String(parts[1]), rangeHeader: rangeHeader)
    }

    static func makeSimpleHTTPResponse(status: String) -> String {
        "HTTP/1.1 \(status)\r\nCache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    }

    private func processRequest(_ rawHeaders: String, on connection: NWConnection, connID: UUID) async {
        defer { removeTrackedConnection(connID) }

        let activePort = lock.withLock { self.port }
        let method: String
        let rawTarget: String
        let rangeHeader: String?
        switch Self.parseAndValidateRequestHead(rawHeaders, expectedPort: activePort) {
        case .valid(let parsedMethod, let parsedTarget, let parsedRange):
            method = parsedMethod
            rawTarget = parsedTarget
            rangeHeader = parsedRange
        case .rejected(let status, let reason):
            if status.hasPrefix("403") {
                AppLogger.shared.warn("Crypt", "Rejected proxy request: \(reason)")
            }
            sendSimple(connection, status: status)
            return
        }

        let pathOnly = rawTarget.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let pathParts = pathOnly.split(separator: "/")
        guard pathParts.count >= 2, pathParts[0] == "crypt" else {
            sendSimple(connection, status: "404 Not Found")
            return
        }
        let sessionID = String(pathParts[1])
        guard let session = lookupSession(sessionID) else {
            sendSimple(connection, status: "404 Not Found")
            return
        }

        lock.withLock {
            if activeConnections[connID] != nil {
                activeConnections[connID]?.sessionID = sessionID
            }
        }

        var headersSent = false
        do {
            try Task.checkCancellation()
            let meta = try await session.ensureMetadata()
            let total = meta.plaintextSize
            let parsedRange = Self.parseRange(rangeHeader, total: total)

            let start: Int64
            let end: Int64
            let isPartial: Bool
            switch parsedRange {
            case .none:
                start = 0
                end = max(0, total - 1)
                isPartial = false
            case .satisfiable(let s, let e):
                start = s
                end = e
                isPartial = true
            case .unsatisfiable:
                sendRangeNotSatisfiable(connection, total: total)
                return
            }

            let contentLength = total == 0 ? 0 : (end - start + 1)

            var responseHead = "HTTP/1.1 \(isPartial ? "206 Partial Content" : "200 OK")\r\n"
            responseHead += "Content-Type: \(meta.mimeType)\r\n"
            responseHead += "Accept-Ranges: bytes\r\n"
            responseHead += "Cache-Control: no-store\r\n"
            responseHead += "Content-Length: \(contentLength)\r\n"
            if isPartial {
                responseHead += "Content-Range: bytes \(start)-\(end)/\(total)\r\n"
            }
            responseHead += "Connection: close\r\n\r\n"

            headersSent = true
            guard await sendData(Data(responseHead.utf8), on: connection) else {
                connection.cancel()
                return
            }

            if method == "HEAD" || contentLength == 0 {
                connection.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
                    connection.cancel()
                })
                return
            }

            let usePrimaryStream = contentLength > 2
            var cursor = start
            while cursor <= end {
                try Task.checkCancellation()
                let batchEnd = min(end, cursor + chunkBatchBytes - 1)
                let decrypted = try await session.readDecryptedRange(
                    start: cursor,
                    endInclusive: batchEnd,
                    isPrimary: usePrimaryStream
                )
                if !(await sendData(decrypted, on: connection)) {
                    connection.cancel()
                    return
                }
                cursor = batchEnd + 1
            }
            connection.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
                connection.cancel()
            })
        } catch {
            if !(error is CancellationError || Task.isCancelled) {
                AppLogger.shared.error("Crypt", "Proxy request failed: \(error.localizedDescription)")
            }
            if headersSent || error is CancellationError || Task.isCancelled {
                connection.cancel()
            } else {
                sendSimple(connection, status: "502 Bad Gateway")
            }
        }
    }

    static func isAllowedLoopbackHost(_ rawHost: String, expectedPort: UInt16) -> Bool {
        let trimmed = rawHost.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !trimmed.isEmpty else { return false }

        let components = trimmed.split(separator: ":", omittingEmptySubsequences: false)
        guard components.count == 1 || components.count == 2 else { return false }

        let hostPart = String(components[0])
        guard hostPart == "127.0.0.1" || hostPart == "localhost" else { return false }

        if components.count == 2 {
            guard let parsedPort = UInt16(components[1]), parsedPort > 0 else { return false }
            if expectedPort > 0, parsedPort != expectedPort {
                return false
            }
        }
        return true
    }

    private func sendSimple(_ connection: NWConnection, status: String) {
        let resp = Self.makeSimpleHTTPResponse(status: status)
        connection.send(content: Data(resp.utf8), contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private func sendRangeNotSatisfiable(_ connection: NWConnection, total: Int64) {
        let resp = "HTTP/1.1 416 Range Not Satisfiable\r\nCache-Control: no-store\r\nContent-Range: bytes */\((max(0, total)))\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        connection.send(content: Data(resp.utf8), contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private func sendData(_ data: Data, on connection: NWConnection) async -> Bool {
        await withCheckedContinuation { continuation in
            connection.send(content: data, completion: .contentProcessed { error in
                continuation.resume(returning: error == nil)
            })
        }
    }

    private static func parseRange(_ header: String?, total: Int64) -> ParsedRange {
        guard let rawHeader = header?.trimmingCharacters(in: .whitespaces), !rawHeader.isEmpty else {
            return .none
        }
        guard rawHeader.lowercased().hasPrefix("bytes=") else {
            return .none
        }
        guard total > 0 else { return .unsatisfiable }
        let afterPrefix = rawHeader.dropFirst(6)
        guard let firstSpec = afterPrefix.split(separator: ",", maxSplits: 1, omittingEmptySubsequences: false).first else {
            return .unsatisfiable
        }
        let spec = firstSpec.trimmingCharacters(in: .whitespaces)
        let bounds = spec.split(separator: "-", omittingEmptySubsequences: false).map {
            $0.trimmingCharacters(in: .whitespaces)
        }
        guard bounds.count == 2 else { return .unsatisfiable }
        if bounds[0].isEmpty {
            guard let suffix = Int64(bounds[1]), suffix > 0 else { return .unsatisfiable }
            let start = max(0, total - suffix)
            return .satisfiable(start: start, end: total - 1)
        }
        guard let start = Int64(bounds[0]), start >= 0, start < total else { return .unsatisfiable }
        if bounds[1].isEmpty {
            return .satisfiable(start: start, end: total - 1)
        }
        guard let reqEnd = Int64(bounds[1]), reqEnd >= start else { return .unsatisfiable }
        return .satisfiable(start: start, end: min(total - 1, reqEnd))
    }
}
