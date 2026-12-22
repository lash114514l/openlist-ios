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
        }
    }

    func remove(key: String) {
        entries.removeValue(forKey: key)
    }

    func clearAll() {
        entries.removeAll()
    }
}

/// Actor backing one encrypted file on Google Drive (or any Range-capable upstream returned
/// by OpenList admin `POST /api/fs/link`), with shared HTTP/2 connection pooling, adaptive
/// sequential read-ahead prefetching, transient retry backoff, and a 16 MB decrypted block cache.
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
        let headerNonce: Data
        let directURL: URL
        let headers: [String: String]
        let mimeType: String
    }

    let id: String
    let displayName: String
    let serverBase: URL
    let adminToken: String?
    let remoteEncryptedPath: String
    let engine: RcloneCryptEngine

    private let httpSession: URLSession
    private var metadata: Metadata?
    private var blockCache: [UInt64: Data] = [:]
    private var cacheOrder: [UInt64] = []
    private let maxCachedBlocks = 256 // ~16 MB plaintext cache
    private var lastFetchedEndBlock: UInt64?
    private var sequentialStreak: Int = 0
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
        if let existing = metadata, !forceRefreshLink {
            return existing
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
                headerNonce: existing.headerNonce,
                directURL: directURL,
                headers: headers,
                mimeType: existing.mimeType
            )
            metadata = existing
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
                let (d, resp) = try await Self.fetchBoundedRangeData(session: httpSession, request: req, expectedMaxBytes: initialEnd + 1)
                guard let http = resp as? HTTPURLResponse else {
                    throw OpenListAPIError.httpStatus(-1, "直连响应异常")
                }
                if (http.statusCode == 401 || http.statusCode == 403), !authRetried, !forceRefreshLink {
                    authRetried = true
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

        let encTotal = Self.parseTotalSize(from: http, fallbackCount: Int64(data.count))
        guard let ptTotal = engine.decryptedSize(encryptedSize: encTotal) else {
            throw NSError(domain: "CryptProxy", code: 3, userInfo: [NSLocalizedDescriptionKey: "加密文件大小异常 (\(encTotal))"])
        }

        let nonce = Data(data[8..<32])
        let mime = Self.mimeType(for: displayName)
        let meta = Metadata(
            encryptedSize: encTotal,
            plaintextSize: ptTotal,
            headerNonce: nonce,
            directURL: activeURL,
            headers: activeHeaders,
            mimeType: mime
        )
        metadata = meta

        // Decrypt and cache any initial blocks already returned alongside the 32B header.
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

        AppLogger.shared.info("Crypt", "Ready name=\(displayName) host=\(activeURL.host ?? "?") ptSize=\(ptTotal) prewarmed=\(blockCache.count)")
        return meta
    }

    /// Reads and decrypts plaintext bytes in `[start, endInclusive]` directly from upstream.
    /// Uses adaptive sequential read-ahead (256 KiB -> 1 MiB -> 2 MiB) so streaming callers like
    /// `AetherEngine`'s `AVIO` make 16x-32x fewer HTTPS Range round-trips to Google Drive.
    func readDecryptedRange(start: Int64, endInclusive: Int64) async throws -> Data {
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

        // Fetch any missing contiguous block range in one Range request (with read-ahead for small stream reads).
        var missingStart: UInt64?
        for b in firstBlock...lastBlock {
            if blockCache[b] == nil {
                if missingStart == nil { missingStart = b }
            } else if let ms = missingStart {
                try await fetchAndCacheBlocks(from: ms, to: b - 1)
                missingStart = nil
            }
        }
        if let ms = missingStart {
            var fetchEnd = lastBlock
            if isSmallStreamRead {
                let isSequential = (lastFetchedEndBlock != nil && ms == lastFetchedEndBlock! + 1)
                    || (lastFetchedEndBlock != nil && ms > lastFetchedEndBlock! && ms <= lastFetchedEndBlock! + 2)
                if isSequential {
                    sequentialStreak = min(4, sequentialStreak + 1)
                } else {
                    sequentialStreak = 0
                }
                let aheadBlocks: UInt64
                switch sequentialStreak {
                case 0: aheadBlocks = 4   // 256 KiB on cold/random seek
                case 1: aheadBlocks = 16  // 1 MiB
                default: aheadBlocks = 32 // 2 MiB on sustained sequential playback
                }
                let targetEnd = min(maxFileBlock, ms + aheadBlocks - 1)
                if targetEnd > fetchEnd {
                    // Never overshoot across already-cached blocks.
                    var extended = fetchEnd
                    var probe = fetchEnd + 1
                    while probe <= targetEnd && blockCache[probe] == nil {
                        extended = probe
                        if probe == targetEnd { break }
                        probe += 1
                    }
                    fetchEnd = extended
                }
            }
            try await fetchAndCacheBlocks(from: ms, to: fetchEnd)
        }

        var result = Data()
        result.reserveCapacity(wantedLen)
        for b in firstBlock...lastBlock {
            guard let blockPT = blockCache[b] else {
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

    private func fetchAndCacheBlocks(from startBlock: UInt64, to endBlock: UInt64) async throws {
        var meta = try await ensureMetadata()
        let encStart = Int64(RcloneCryptEngine.fileHeaderSize) + Int64(startBlock) * Int64(RcloneCryptEngine.blockSize)
        let encEndExcl = min(meta.encryptedSize, Int64(RcloneCryptEngine.fileHeaderSize) + Int64(endBlock + 1) * Int64(RcloneCryptEngine.blockSize))
        guard encEndExcl > encStart else {
            throw NSError(domain: "CryptProxy", code: 4, userInfo: [NSLocalizedDescriptionKey: "请求块超出文件范围"])
        }

        var authRetried = false
        var transientAttempt = 0
        var ctData = Data()
        var succeeded = false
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
                    rejectUnrequestedFullBodyAtZero: encStart == 0
                )
                let status = (resp as? HTTPURLResponse)?.statusCode ?? -1
                if (status == 401 || status == 403) && !authRetried {
                    authRetried = true
                    AppLogger.shared.warn("Crypt", "Direct link HTTP \(status); refreshing token via /api/fs/link")
                    meta = try await ensureMetadata(forceRefreshLink: true)
                    continue
                }
                if (status == 429 || status == 500 || status == 502 || status == 503 || status == 504), transientAttempt < 2 {
                    transientAttempt += 1
                    try await Task.sleep(nanoseconds: UInt64(transientAttempt) * 250_000_000)
                    continue
                }
                guard status == 206 || status == 200 else {
                    throw OpenListAPIError.httpStatus(status, "直连拉取密文块失败")
                }
                if status == 200 && encStart > 0 {
                    throw NSError(domain: "CryptProxy", code: 6, userInfo: [NSLocalizedDescriptionKey: "上游未返回 206 Range"])
                }
                ctData = data
                succeeded = true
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
        guard succeeded else {
            throw OpenListAPIError.httpStatus(-1, "直连拉取密文块重试耗尽")
        }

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
            offset += expectedCT
        }
        lastFetchedEndBlock = endBlock
    }

    private static func fetchBoundedRangeData(
        session: URLSession,
        request: URLRequest,
        expectedMaxBytes: Int,
        rejectUnrequestedFullBodyAtZero: Bool = false
    ) async throws -> (Data, URLResponse) {
        let (bytes, resp) = try await session.bytes(for: request)
        guard let http = resp as? HTTPURLResponse else {
            return (Data(), resp)
        }
        guard http.statusCode == 200 || http.statusCode == 206 else {
            // Do not buffer arbitrary error bodies.
            return (Data(), resp)
        }
        let hardLimit = max(expectedMaxBytes, 64 * 1024)
        if http.statusCode == 200 {
            let cl = http.expectedContentLength
            if cl > Int64(hardLimit) && (rejectUnrequestedFullBodyAtZero || expectedMaxBytes <= 512 * 1024) {
                throw NSError(domain: "CryptProxy", code: 6, userInfo: [NSLocalizedDescriptionKey: "上游忽略 Range 返回了完整大文件"])
            }
        }
        var out = Data()
        out.reserveCapacity(min(hardLimit, 2 * 1024 * 1024))
        for try await byte in bytes {
            if Task.isCancelled { throw CancellationError() }
            if out.count >= hardLimit {
                break
            }
            out.append(byte)
        }
        return (out, resp)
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
            blockCache.removeValue(forKey: oldest)
        }
    }

    func invalidate() {
        // Do NOT invalidate the shared pooled HTTP/2 session; just release cached blocks.
        blockCache.removeAll()
        cacheOrder.removeAll()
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

/// Localhost-only (`acceptLocalOnly = true`) HTTP/1.1 Range server built on `Network.framework`
/// that feeds decrypted rclone Crypt byte ranges straight into `AVPlayer` with zero VPS video traffic.
final class CryptLocalProxyServer: @unchecked Sendable {
    static let shared = CryptLocalProxyServer()

    private let queue = DispatchQueue(label: "com.openlistclient.cryptproxy", qos: .userInitiated)
    private let lock = NSLock()
    private var listener: NWListener?
    private var port: UInt16 = 0
    private var isStartingListener: Bool = false
    private var listenerWaiters: [CheckedContinuation<UInt16, Error>] = []
    private var sessions: [String: CryptFileSession] = [:]
    private var sessionOrder: [String] = []
    private let maxSessions = 12
    private let chunkBatchBytes: Int64 = 1024 * 1024 // Stream in 1 MiB decrypted slices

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
        lock.lock()
        sessions[sid] = session
        sessionOrder.append(sid)
        while sessionOrder.count > maxSessions {
            let old = sessionOrder.removeFirst()
            if let oldSess = sessions.removeValue(forKey: old) {
                Task { await oldSess.invalidate() }
            }
        }
        lock.unlock()

        let encodedName = filename.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? "video.mp4"
        guard let localURL = URL(string: "http://127.0.0.1:\(activePort)/crypt/\(sid)/\(encodedName)") else {
            throw NSError(domain: "CryptProxy", code: 12, userInfo: [NSLocalizedDescriptionKey: "本地代理地址无效"])
        }
        AppLogger.shared.info("Crypt", "Loopback URL ready port=\(activePort) name=\(filename)")
        return (localURL, sid)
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
        let end = min(meta.plaintextSize - 1, Int64(maxBytes - 1))
        guard end >= 0 else { return Data() }
        // Fetch remaining cover/image bytes in a single Range request instead of serial 1 MiB RTTs.
        return try await session.readDecryptedRange(start: 0, endInclusive: end)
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
        defer { try? handle.close() }

        var cursor: Int64 = 0
        let total = meta.plaintextSize
        while cursor < total {
            try Task.checkCancellation()
            let batchEnd = min(total - 1, cursor + chunkBatchBytes - 1)
            let chunk = try await session.readDecryptedRange(start: cursor, endInclusive: batchEnd)
            try handle.write(contentsOf: chunk)
            cursor += Int64(chunk.count)
            onProgress(cursor, total)
        }
        return total
    }

    func releaseSession(id: String) {
        lock.lock()
        let removed = sessions.removeValue(forKey: id)
        sessionOrder.removeAll { $0 == id }
        lock.unlock()
        if let removed {
            Task { await removed.invalidate() }
        }
    }

    private func lookupSession(_ id: String) -> CryptFileSession? {
        lock.lock()
        defer { lock.unlock() }
        return sessions[id]
    }

    private func ensureListenerStarted() async throws -> UInt16 {
        lock.lock()
        if listener != nil, port > 0 {
            let p = port
            lock.unlock()
            return p
        }
        lock.unlock()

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
                do {
                    let nwListener = try NWListener(using: params, on: .any)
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
                                self.listener = nil
                                self.port = 0
                                self.lock.unlock()
                                finishAll(.failure(NSError(domain: "CryptProxy", code: 21, userInfo: [NSLocalizedDescriptionKey: "本地代理端口绑定失败"])))
                            }
                        case .failed(let err):
                            self.lock.lock()
                            self.listener = nil
                            self.port = 0
                            self.lock.unlock()
                            finishAll(.failure(err))
                        case .cancelled:
                            self.lock.lock()
                            self.listener = nil
                            self.port = 0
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
        connection.start(queue: queue)
        receiveHTTPRequest(on: connection, buffer: Data())
    }

    private func receiveHTTPRequest(on connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 16384) { [weak self] data, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }
            if error != nil {
                connection.cancel()
                return
            }
            var acc = buffer
            if let data { acc.append(data) }
            if let range = acc.range(of: Data("\r\n\r\n".utf8)) {
                let headerData = acc[..<range.lowerBound]
                let headerText = String(decoding: headerData, as: UTF8.self)
                Task {
                    await self.processRequest(headerText, on: connection)
                }
            } else if isComplete || acc.count > 65536 {
                connection.cancel()
            } else {
                self.receiveHTTPRequest(on: connection, buffer: acc)
            }
        }
    }

    private func processRequest(_ rawHeaders: String, on connection: NWConnection) async {
        let lines = rawHeaders.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else {
            sendSimple(connection, status: "400 Bad Request")
            return
        }
        let parts = requestLine.split(separator: " ")
        guard parts.count >= 2 else {
            sendSimple(connection, status: "400 Bad Request")
            return
        }
        let method = String(parts[0]).uppercased()
        guard method == "GET" || method == "HEAD" else {
            sendSimple(connection, status: "405 Method Not Allowed")
            return
        }
        let pathParts = String(parts[1]).split(separator: "?")[0].split(separator: "/")
        guard pathParts.count >= 2, pathParts[0] == "crypt",
              let session = lookupSession(String(pathParts[1])) else {
            sendSimple(connection, status: "404 Not Found")
            return
        }

        var rangeHeader: String?
        for line in lines.dropFirst() {
            if let colon = line.firstIndex(of: ":") {
                let key = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
                if key == "range" {
                    rangeHeader = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                    break
                }
            }
        }

        do {
            let meta = try await session.ensureMetadata()
            let total = meta.plaintextSize
            let parsedRange = Self.parseRange(rangeHeader, total: total)
            let start = parsedRange?.start ?? 0
            let end = parsedRange?.end ?? max(0, total - 1)
            let contentLength = total == 0 ? 0 : (end - start + 1)
            let isPartial = (parsedRange != nil)

            var responseHead = "HTTP/1.1 \(isPartial ? "206 Partial Content" : "200 OK")\r\n"
            responseHead += "Content-Type: \(meta.mimeType)\r\n"
            responseHead += "Accept-Ranges: bytes\r\n"
            responseHead += "Content-Length: \(contentLength)\r\n"
            if isPartial {
                responseHead += "Content-Range: bytes \(start)-\(end)/\(total)\r\n"
            }
            responseHead += "Connection: close\r\n\r\n"

            guard await sendData(Data(responseHead.utf8), on: connection) else {
                connection.cancel()
                return
            }

            if method == "HEAD" || contentLength == 0 {
                connection.cancel()
                return
            }

            var cursor = start
            while cursor <= end {
                let batchEnd = min(end, cursor + chunkBatchBytes - 1)
                let decrypted = try await session.readDecryptedRange(start: cursor, endInclusive: batchEnd)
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
            AppLogger.shared.error("Crypt", "Proxy request failed: \(error.localizedDescription)")
            sendSimple(connection, status: "502 Bad Gateway")
        }
    }

    private func sendSimple(_ connection: NWConnection, status: String) {
        let resp = "HTTP/1.1 \(status)\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        connection.send(content: Data(resp.utf8), completion: .contentProcessed { _ in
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

    private static func parseRange(_ header: String?, total: Int64) -> (start: Int64, end: Int64)? {
        guard let header, header.lowercased().hasPrefix("bytes="), total > 0 else { return nil }
        let spec = header.dropFirst(6).split(separator: ",")[0].trimmingCharacters(in: .whitespaces)
        let bounds = spec.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
        guard bounds.count == 2 else { return nil }
        if bounds[0].isEmpty, let suffix = Int64(bounds[1]), suffix > 0 {
            let start = max(0, total - suffix)
            return (start, total - 1)
        }
        guard let start = Int64(bounds[0]), start >= 0, start < total else { return nil }
        let end = bounds[1].isEmpty ? (total - 1) : min(total - 1, Int64(bounds[1]) ?? (total - 1))
        guard end >= start else { return nil }
        return (start, end)
    }
}
