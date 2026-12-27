import Foundation

/// Guardrail-aware window sizing for `ProgressiveCryptStream`.
///
/// Uses bounded large-Range continuous `URLSessionDataTask` fetches with clean cancellation at
/// `highWaterBlocks` and proactive background refill at `lowWaterBlocks` — intentionally avoiding
/// `URLSessionDataTask.suspend()` (which is advisory on iOS CFNetwork and can overshoot RAM or
/// starve peer `Network.framework` flows).
struct ProgressiveCryptStreamPolicy: Sendable, Equatable {
    let rangeBlocks: UInt64
    let highWaterBlocks: Int
    let lowWaterBlocks: Int
    let retainBehindBlocks: Int

    var maxTotalBufferedBlocks: Int {
        highWaterBlocks + retainBehindBlocks + 32
    }

    static let nominal = ProgressiveCryptStreamPolicy(
        rangeBlocks: 512,       // 32 MiB upstream Range window (Wi-Fi)
        highWaterBlocks: 384,   // 24 MiB pause threshold
        lowWaterBlocks: 192,    // 12 MiB background refill threshold
        retainBehindBlocks: 32  // 2 MiB behind-cursor tolerance for small backward seeks
    )

    static let cellular = ProgressiveCryptStreamPolicy(
        rangeBlocks: 256,       // 16 MiB upstream Range window
        highWaterBlocks: 192,   // 12 MiB pause threshold
        lowWaterBlocks: 96,     // 6 MiB background refill threshold
        retainBehindBlocks: 24  // 1.5 MiB behind-cursor tolerance
    )

    static let constrained = ProgressiveCryptStreamPolicy(
        rangeBlocks: 64,        // 4 MiB upstream Range window (Low Power / Thermal / Low Data)
        highWaterBlocks: 64,    // 4 MiB pause threshold
        lowWaterBlocks: 32,     // 2 MiB background refill threshold
        retainBehindBlocks: 16  // 1 MiB behind-cursor tolerance
    )

    static func from(_ snapshot: ResourcePolicySnapshot) -> ProgressiveCryptStreamPolicy {
        if snapshot.isLowPowerMode || snapshot.isThermallyThrottled || snapshot.isConstrainedNetwork {
            return .constrained
        }
        if snapshot.isExpensiveNetwork {
            return .cellular
        }
        return .nominal
    }
}

/// Upstream direct-link target for `ProgressiveCryptStream`.
struct ProgressiveCryptStreamSource: Sendable, Equatable {
    let url: URL
    let headers: [String: String]
}

/// Snapshot of runtime streaming telemetry for diagnostics and deterministic unit tests.
struct ProgressiveCryptStreamMetrics: Sendable, Equatable {
    let upstreamRangeRequests: Int
    let blocksDecryptedFromNetwork: Int
    let cacheHitReads: Int
    let streamResets: Int
    let currentBufferedBlocks: Int
    let maxBufferedBlocksObserved: Int
    let isUpstreamActive: Bool
}

/// Continuous pipelined Rclone Crypt streaming & incremental 64 KiB block decryption engine.
///
/// Design invariants:
/// - **Zero stop-and-wait**: decrypts each 65,552 B ciphertext block immediately inside
///   `URLSessionDataDelegate.didReceive(_:data:)` as bytes arrive off the socket and wakes
///   waiting readers on block #0 (~1 RTT) while the rest of the 32 MiB Range saturates TCP CWND.
/// - **Zero actor hop on primary `AVIO` reads**: `readSync(...)` synchronizes on an `NSCondition`
///   directly on FFmpeg's dedicated I/O thread; `readExactRangeAsync(...)` uses non-blocking
///   `CheckedContinuation` waiters so Swift's cooperative pool is never blocked.
/// - **Safe iOS backpressure**: cancels active `URLSessionDataTask` cleanly at `highWaterBlocks`
///   and launches the next continuous Range at `lowWaterBlocks` (never calls `task.suspend()`).
/// - **Wave A/B memory hygiene & fail-closed security**: zeroes every evicted/closed plaintext
///   block via `RcloneCryptEngine.zeroData(&block)`, fails closed on Poly1305 authentication
///   mismatch, rejects non-206 full-file 200 responses, and never mutates `task.delegate` after
///   `task.resume()` or inside `didCompleteWithError`.
final class ProgressiveCryptStream: @unchecked Sendable {
    private static let smallForwardSkipToleranceBlocks: UInt64 = 4
    private static let maxTransientRetries = 3
    private static let asyncReadSubChunkBytes: Int64 = 2 * 1024 * 1024

    private struct AsyncWaiter {
        let id: UUID
        let targetBlock: UInt64
        let continuation: CheckedContinuation<Void, Error>
    }

    /// Per-task `URLSessionDataDelegate` that incrementally frames 65,552 B Rclone Crypt
    /// ciphertext blocks on the URLSession delegate queue and decrypts them outside the stream lock.
    private final class StreamTaskDelegate: NSObject, URLSessionDataDelegate, @unchecked Sendable {
        private weak var stream: ProgressiveCryptStream?
        private let engine: RcloneCryptEngine
        private let headerNonce: Data
        private let generation: UInt64
        private let startBlock: UInt64
        private let endBlock: UInt64
        private let expectedStartEncOffset: Int64
        private let encryptedSize: Int64

        private let stateLock = NSLock()
        private var currentBlock: UInt64
        private var ctAccumulator = Data()
        private var ctReadOffset: Int = 0
        private var accepted206: Bool = false
        private var finishedEarly: Bool = false

        init(
            stream: ProgressiveCryptStream,
            engine: RcloneCryptEngine,
            headerNonce: Data,
            generation: UInt64,
            startBlock: UInt64,
            endBlock: UInt64,
            expectedStartEncOffset: Int64,
            encryptedSize: Int64
        ) {
            self.stream = stream
            self.engine = engine
            self.headerNonce = headerNonce
            self.generation = generation
            self.startBlock = startBlock
            self.endBlock = endBlock
            self.expectedStartEncOffset = expectedStartEncOffset
            self.encryptedSize = encryptedSize
            self.currentBlock = startBlock
            super.init()
            self.ctAccumulator.reserveCapacity(RcloneCryptEngine.blockSize * 4)
        }

        func urlSession(
            _ session: URLSession,
            dataTask: URLSessionDataTask,
            didReceive response: URLResponse,
            completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
        ) {
            guard let stream else {
                completionHandler(.cancel)
                return
            }
            guard stream.isGenerationActive(generation) else {
                completionHandler(.cancel)
                return
            }
            guard let http = response as? HTTPURLResponse else {
                stateLock.withLock { finishedEarly = true }
                stream.handleTransientOrTerminalError(
                    generation: generation,
                    error: OpenListAPIError.httpStatus(-1, "直连响应异常"),
                    retryable: true
                )
                completionHandler(.cancel)
                return
            }

            let status = http.statusCode
            let contentType = http.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
            if Self.shouldRefreshExpiredLink(status: status, contentType: contentType) {
                stateLock.withLock { finishedEarly = true }
                stream.handleExpiredAuth(generation: generation, statusCode: status, contentType: contentType)
                completionHandler(.cancel)
                return
            }

            if status == 429 || status == 500 || status == 502 || status == 503 || status == 504 {
                stateLock.withLock { finishedEarly = true }
                stream.handleTransientOrTerminalError(
                    generation: generation,
                    error: OpenListAPIError.httpStatus(status, "直连服务繁忙 (HTTP \(status))"),
                    retryable: true
                )
                completionHandler(.cancel)
                return
            }

            guard status == 206 else {
                stateLock.withLock { finishedEarly = true }
                let err: Error
                if status == 200 {
                    err = NSError(
                        domain: "CryptProxy",
                        code: 6,
                        userInfo: [NSLocalizedDescriptionKey: "上游未返回 206 Range"]
                    )
                } else {
                    err = OpenListAPIError.httpStatus(status, "直连拉取密文流失败 (HTTP \(status))")
                }
                stream.handleTransientOrTerminalError(generation: generation, error: err, retryable: false)
                completionHandler(.cancel)
                return
            }

            if let cr = http.value(forHTTPHeaderField: "Content-Range") {
                let prefix = "bytes \(expectedStartEncOffset)-"
                if !cr.lowercased().hasPrefix(prefix) {
                    stateLock.withLock { finishedEarly = true }
                    let err = NSError(
                        domain: "CryptProxy",
                        code: 6,
                        userInfo: [NSLocalizedDescriptionKey: "上游 Content-Range 偏移不匹配 (\(cr))"]
                    )
                    stream.handleTransientOrTerminalError(generation: generation, error: err, retryable: false)
                    completionHandler(.cancel)
                    return
                }
            }

            stateLock.withLock { accepted206 = true }
            completionHandler(.allow)
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
            guard !data.isEmpty, let stream else { return }
            guard stream.isGenerationActive(generation) else {
                dataTask.cancel()
                return
            }

            var readySlices: [(UInt64, Data)] = []
            var exceededRange = false

            stateLock.lock()
            if finishedEarly || !accepted206 {
                stateLock.unlock()
                dataTask.cancel()
                return
            }
            ctAccumulator.append(data)

            while currentBlock <= endBlock {
                guard let expectedCT = Self.expectedCiphertextLength(
                    blockIndex: currentBlock,
                    encryptedSize: encryptedSize
                ) else {
                    break
                }
                let available = ctAccumulator.count - ctReadOffset
                if available < expectedCT {
                    break
                }
                let slice = Data(ctAccumulator[ctReadOffset..<(ctReadOffset + expectedCT)])
                ctReadOffset += expectedCT
                readySlices.append((currentBlock, slice))
                currentBlock += 1
            }

            if ctReadOffset == ctAccumulator.count {
                ctAccumulator.removeAll(keepingCapacity: true)
                ctReadOffset = 0
            } else if ctReadOffset >= 262_144 {
                ctAccumulator.removeSubrange(0..<ctReadOffset)
                ctReadOffset = 0
            }

            if currentBlock > endBlock {
                exceededRange = true
            }
            stateLock.unlock()

            // Decrypt outside all locks so the player's read thread never stalls on crypto CPU.
            for (blockIdx, ctSlice) in readySlices {
                guard stream.isGenerationActive(generation) else {
                    dataTask.cancel()
                    return
                }
                guard let pt = engine.decryptBlock(
                    headerNonce: headerNonce,
                    blockIndex: blockIdx,
                    ciphertext: ctSlice
                ) else {
                    stateLock.withLock { finishedEarly = true }
                    stream.handleIntegrityFailure(generation: generation, blockIndex: blockIdx)
                    dataTask.cancel()
                    return
                }

                let shouldCancelForBackpressure = stream.deliverDecryptedBlock(
                    generation: generation,
                    blockIndex: blockIdx,
                    plaintext: pt,
                    ciphertext: ctSlice
                )
                if shouldCancelForBackpressure {
                    dataTask.cancel()
                    return
                }
            }

            if exceededRange && !stream.isGenerationActive(generation) {
                dataTask.cancel()
            }
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
            guard let stream else { return }
            let snapshot = stateLock.withLock { () -> (Bool, UInt64, Bool) in
                let early = finishedEarly
                let nextBlock = currentBlock
                let wasAccepted = accepted206
                ctAccumulator.removeAll(keepingCapacity: false)
                ctReadOffset = 0
                return (early, nextBlock, wasAccepted)
            }
            if snapshot.0 {
                return
            }
            stream.handleTaskCompleted(
                generation: generation,
                nextUndeliveredBlock: snapshot.1,
                expectedEndBlock: endBlock,
                accepted206: snapshot.2,
                error: error
            )
        }

        private static func expectedCiphertextLength(blockIndex: UInt64, encryptedSize: Int64) -> Int? {
            let header = Int64(RcloneCryptEngine.fileHeaderSize)
            let blockSize = Int64(RcloneCryptEngine.blockSize)
            let offset = header + Int64(blockIndex) * blockSize
            guard offset < encryptedSize else { return nil }
            let remaining = encryptedSize - offset
            let len = min(blockSize, remaining)
            guard len > Int64(RcloneCryptEngine.blockHeaderSize) else { return nil }
            return Int(len)
        }

        private static func shouldRefreshExpiredLink(status: Int, contentType: String) -> Bool {
            switch status {
            case 400, 401, 403, 404:
                return true
            case 200:
                return contentType.contains("text/html") || contentType.contains("application/json")
            default:
                return false
            }
        }
    }

    private let urlSession: URLSession
    private let engine: RcloneCryptEngine
    private let encryptedSize: Int64
    let plaintextSize: Int64
    let totalBlocks: UInt64
    private let headerNonce: Data
    private let policyProvider: @Sendable () -> ProgressiveCryptStreamPolicy
    private let refreshSource: (@Sendable () async throws -> ProgressiveCryptStreamSource)?
    private let onVerifiedCiphertextBlock: (@Sendable (UInt64, Data) -> Void)?
    private let onFlushCiphertext: (@Sendable () -> Void)?

    private let condition = NSCondition()
    private var isClosed: Bool = false
    private var currentSource: ProgressiveCryptStreamSource
    private var bufferedBlocks: [UInt64: Data] = [:]
    private var consumerBlock: UInt64 = 0
    private var frontierBlock: UInt64 = 0
    private var activeTask: URLSessionDataTask?
    private var activeGeneration: UInt64 = 0
    private var isRefreshingAuth: Bool = false
    private var terminalError: Error?
    private var authRetriedForFrontier: UInt64?
    private var transientRetriesForFrontier: Int = 0
    private var retryTask: Task<Void, Never>?
    private var refreshTask: Task<Void, Never>?
    private var interruptEpoch: UInt64 = 0
    private var asyncWaiters: [UUID: AsyncWaiter] = [:]

    // Telemetry
    private var upstreamRangeRequests: Int = 0
    private var blocksDecryptedFromNetwork: Int = 0
    private var cacheHitReads: Int = 0
    private var streamResets: Int = 0
    private var maxBufferedBlocksObserved: Int = 0

    init(
        urlSession: URLSession,
        engine: RcloneCryptEngine,
        encryptedSize: Int64,
        plaintextSize: Int64,
        headerNonce: Data,
        initialSource: ProgressiveCryptStreamSource,
        prewarmedBlocks: [UInt64: Data] = [:],
        policyProvider: @escaping @Sendable () -> ProgressiveCryptStreamPolicy = {
            ProgressiveCryptStreamPolicy.from(ResourceGuardrailMonitor.currentPolicy())
        },
        refreshSource: (@Sendable () async throws -> ProgressiveCryptStreamSource)? = nil,
        onVerifiedCiphertextBlock: (@Sendable (UInt64, Data) -> Void)? = nil,
        onFlushCiphertext: (@Sendable () -> Void)? = nil
    ) {
        self.urlSession = urlSession
        self.engine = engine
        self.encryptedSize = encryptedSize
        self.plaintextSize = max(0, plaintextSize)
        let blockData = Int64(RcloneCryptEngine.blockDataSize)
        self.totalBlocks = self.plaintextSize > 0
            ? UInt64((self.plaintextSize + blockData - 1) / blockData)
            : 0
        self.headerNonce = headerNonce
        self.currentSource = initialSource
        self.policyProvider = policyProvider
        self.refreshSource = refreshSource
        self.onVerifiedCiphertextBlock = onVerifiedCiphertextBlock
        self.onFlushCiphertext = onFlushCiphertext

        // Seed contiguous prewarmed blocks starting from 0 so block 0..3 return in 0 ms
        // and the first upstream continuous Range starts cleanly at block 4.
        var contiguousFrontier: UInt64 = 0
        while contiguousFrontier < self.totalBlocks, let blk = prewarmedBlocks[contiguousFrontier] {
            self.bufferedBlocks[contiguousFrontier] = blk
            contiguousFrontier += 1
        }
        self.frontierBlock = contiguousFrontier
        self.maxBufferedBlocksObserved = self.bufferedBlocks.count
    }

    deinit {
        close()
    }

    /// Snapshot of streaming telemetry (safe to call from any thread).
    func metrics() -> ProgressiveCryptStreamMetrics {
        condition.lock()
        defer { condition.unlock() }
        return ProgressiveCryptStreamMetrics(
            upstreamRangeRequests: upstreamRangeRequests,
            blocksDecryptedFromNetwork: blocksDecryptedFromNetwork,
            cacheHitReads: cacheHitReads,
            streamResets: streamResets,
            currentBufferedBlocks: bufferedBlocks.count,
            maxBufferedBlocksObserved: maxBufferedBlocksObserved,
            isUpstreamActive: activeTask != nil || isRefreshingAuth || retryTask != nil
        )
    }

    /// Lock-guarded read-only peek into already-decrypted RAM blocks so independent side readers
    /// (e.g. interleaved MKV subtitle tracks) get 0-ms RAM hits without disturbing the stream.
    func copyCachedBlock(_ blockIndex: UInt64) -> Data? {
        condition.lock()
        defer { condition.unlock() }
        guard !isClosed else { return nil }
        return bufferedBlocks[blockIndex]
    }

    /// Updates the upstream signed URL/headers (e.g. after an out-of-band link refresh).
    func updateSource(_ source: ProgressiveCryptStreamSource) {
        condition.lock()
        if !isClosed {
            currentSource = source
        }
        condition.unlock()
    }

    /// Returns the current interrupt epoch to pair with `readSync(..., interruptEpoch:)` so
    /// `interruptWaiters()` cannot suffer a lost wakeup between caller cancellation check and wait.
    func currentInterruptEpoch() -> UInt64 {
        condition.lock()
        defer { condition.unlock() }
        return interruptEpoch
    }

    /// Wakes all synchronous `readSync` waiters immediately (e.g. on `CryptIOReader.cancel()`),
    /// without discarding buffered blocks or killing an active stream before an imminent seek.
    func interruptWaiters() {
        condition.lock()
        interruptEpoch &+= 1
        condition.broadcast()
        condition.unlock()
    }

    /// Permanently closes the stream, cancels any active upstream task/retries, zeroes all
    /// decrypted plaintext blocks in RAM, and flushes pending ciphertext disk writes.
    func close() {
        var taskToCancel: URLSessionDataTask?
        var retryToCancel: Task<Void, Never>?
        var refreshToCancel: Task<Void, Never>?
        var waitersToFail: [AsyncWaiter] = []
        var blocksToZero: [Data] = []
        var didClose = false

        condition.lock()
        if !isClosed {
            isClosed = true
            didClose = true
            activeGeneration &+= 1
            interruptEpoch &+= 1
            taskToCancel = activeTask
            activeTask = nil
            retryToCancel = retryTask
            retryTask = nil
            refreshToCancel = refreshTask
            refreshTask = nil
            isRefreshingAuth = false
            waitersToFail = Array(asyncWaiters.values)
            asyncWaiters.removeAll()
            blocksToZero = Array(bufferedBlocks.values)
            bufferedBlocks.removeAll(keepingCapacity: false)
            condition.broadcast()
        }
        condition.unlock()

        taskToCancel?.cancel()
        retryToCancel?.cancel()
        refreshToCancel?.cancel()

        for var blk in blocksToZero {
            RcloneCryptEngine.zeroData(&blk)
        }
        for waiter in waitersToFail {
            waiter.continuation.resume(throwing: CancellationError())
        }
        if didClose {
            onFlushCiphertext?()
        }
    }

    /// Blocking zero-actor-hop read designed for dedicated non-cooperative I/O threads
    /// (such as `CryptIOReader.read` invoked by FFmpeg/AetherEngine).
    ///
    /// When `allowPartial == true`, returns immediately as soon as `firstBlock` is decrypted
    /// (including any already-buffered contiguous blocks up to `maxLength`) so cold starts and
    /// seeks deliver block #0 in ~1 RTT without waiting for the rest of the Range window.
    func readSync(
        offset: Int64,
        maxLength: Int,
        allowPartial: Bool = true,
        timeout: TimeInterval = 45,
        interruptEpoch expectedEpoch: UInt64? = nil,
        shouldCancel: () -> Bool = { false }
    ) throws -> Data {
        guard plaintextSize > 0, maxLength > 0, offset < plaintextSize else {
            return Data()
        }
        let safeStart = max(0, offset)
        let safeEnd = min(plaintextSize - 1, safeStart + Int64(maxLength) - 1)
        let blockDataSize = Int64(RcloneCryptEngine.blockDataSize)
        let firstBlock = UInt64(safeStart / blockDataSize)
        let lastBlock = UInt64(safeEnd / blockDataSize)
        let deadline = Date().addingTimeInterval(max(1.0, timeout))

        var taskToCancel: URLSessionDataTask?
        var taskToStart: URLSessionDataTask?
        var retryToCancel: Task<Void, Never>?
        var refreshToCancel: Task<Void, Never>?
        var blocksToZero: [Data] = []
        var shouldFlushDisk = false

        condition.lock()

        if isClosed || shouldCancel() || (expectedEpoch != nil && interruptEpoch != expectedEpoch!) {
            condition.unlock()
            throw CancellationError()
        }

        // Align stream to `firstBlock` (0-ms hit if already buffered; seek reset if out-of-window).
        let prep = prepareStreamLocked(forFirstBlock: firstBlock, startUpstreamIfLowWater: true)
        taskToCancel = prep.taskToCancel
        taskToStart = prep.taskToStart
        retryToCancel = prep.retryToCancel
        refreshToCancel = prep.refreshToCancel
        blocksToZero = prep.blocksToZero
        shouldFlushDisk = prep.shouldFlushDisk

        // Fast path: if `firstBlock` is already buffered (and all blocks up to `lastBlock` if !allowPartial),
        // assemble right now without ever releasing/reacquiring the lock!
        if bufferedBlocks[firstBlock] != nil && (allowPartial || hasAllBlocksLocked(firstBlock...lastBlock)) {
            cacheHitReads += 1
            let assembled = assembleAndConsumeLocked(
                safeStart: safeStart,
                safeEnd: safeEnd,
                firstBlock: firstBlock,
                lastBlock: lastBlock,
                allowPartial: allowPartial
            )
            let refill = maybeStartRefillLocked()
            condition.unlock()

            performSideEffects(
                taskToCancel: taskToCancel,
                retryToCancel: retryToCancel,
                refreshToCancel: refreshToCancel,
                blocksToZero: blocksToZero + assembled.evictedBlocks,
                shouldFlushDisk: shouldFlushDisk,
                tasksToStart: [taskToStart, refill].compactMap { $0 }
            )
            return assembled.data
        }

        condition.unlock()
        performSideEffects(
            taskToCancel: taskToCancel,
            retryToCancel: retryToCancel,
            refreshToCancel: refreshToCancel,
            blocksToZero: blocksToZero,
            shouldFlushDisk: shouldFlushDisk,
            tasksToStart: [taskToStart].compactMap { $0 }
        )

        // Wait until required block(s) arrive from the continuous background stream.
        while true {
            condition.lock()
            if isClosed || shouldCancel() || (expectedEpoch != nil && interruptEpoch != expectedEpoch!) {
                condition.unlock()
                throw CancellationError()
            }

            let ready = allowPartial
                ? (bufferedBlocks[firstBlock] != nil)
                : hasAllBlocksLocked(firstBlock...lastBlock)

            if ready {
                let assembled = assembleAndConsumeLocked(
                    safeStart: safeStart,
                    safeEnd: safeEnd,
                    firstBlock: firstBlock,
                    lastBlock: lastBlock,
                    allowPartial: allowPartial
                )
                let refill = maybeStartRefillLocked()
                condition.unlock()

                performSideEffects(
                    taskToCancel: nil,
                    retryToCancel: nil,
                    refreshToCancel: nil,
                    blocksToZero: assembled.evictedBlocks,
                    shouldFlushDisk: false,
                    tasksToStart: [refill].compactMap { $0 }
                )
                return assembled.data
            }

            if let err = terminalError {
                condition.unlock()
                throw err
            }

            // If upstream stopped (e.g. high-water pause cleared or previous task ended) while we still need blocks,
            // restart immediately.
            let kicked = maybeStartUpstreamForMissingBlockLocked(firstBlock: firstBlock)
            if let kicked {
                condition.unlock()
                kicked.resume()
                continue
            }

            if Date() >= deadline {
                condition.unlock()
                throw URLError(.timedOut)
            }

            _ = condition.wait(until: deadline)
            condition.unlock()
        }
    }

    /// Cooperative non-blocking async read of exact plaintext bytes `[start, endInclusive]`
    /// for `CryptLocalProxyServer` (AVPlayer loopback) and `downloadDecryptedToFile`.
    /// Never blocks Swift concurrency cooperative threads.
    func readExactRangeAsync(start: Int64, endInclusive: Int64) async throws -> Data {
        guard plaintextSize > 0 else { return Data() }
        let safeStart = max(0, min(start, plaintextSize - 1))
        let safeEnd = max(safeStart, min(endInclusive, plaintextSize - 1))
        let totalWanted = Int(safeEnd - safeStart + 1)

        // Process in bounded <= 2 MiB sub-chunks so huge range requests advance `consumerBlock`
        // and never deadlock against `highWaterBlocks`.
        var result = Data()
        result.reserveCapacity(totalWanted)
        var cursor = safeStart
        while cursor <= safeEnd {
            try Task.checkCancellation()
            let subEnd = min(safeEnd, cursor + Self.asyncReadSubChunkBytes - 1)
            let chunk = try await readExactSubChunkAsync(safeStart: cursor, safeEnd: subEnd)
            result.append(chunk)
            cursor = subEnd + 1
        }
        return result
    }

    private func readExactSubChunkAsync(safeStart: Int64, safeEnd: Int64) async throws -> Data {
        let blockDataSize = Int64(RcloneCryptEngine.blockDataSize)
        let firstBlock = UInt64(safeStart / blockDataSize)
        let lastBlock = UInt64(safeEnd / blockDataSize)

        // Prepare stream & check immediate RAM hit.
        let initialPrep: (
            hitData: Data?,
            taskToCancel: URLSessionDataTask?,
            retryToCancel: Task<Void, Never>?,
            refreshToCancel: Task<Void, Never>?,
            blocksToZero: [Data],
            shouldFlushDisk: Bool,
            tasksToStart: [URLSessionDataTask]
        ) = condition.withConditionLock {
            if isClosed {
                return (nil, nil, nil, nil, [], false, [])
            }
            let prep = prepareStreamLocked(forFirstBlock: firstBlock, startUpstreamIfLowWater: true)
            if hasAllBlocksLocked(firstBlock...lastBlock) {
                cacheHitReads += 1
                let assembled = assembleAndConsumeLocked(
                    safeStart: safeStart,
                    safeEnd: safeEnd,
                    firstBlock: firstBlock,
                    lastBlock: lastBlock,
                    allowPartial: false
                )
                let refill = maybeStartRefillLocked()
                return (
                    assembled.data,
                    prep.taskToCancel,
                    prep.retryToCancel,
                    prep.refreshToCancel,
                    prep.blocksToZero + assembled.evictedBlocks,
                    prep.shouldFlushDisk,
                    [prep.taskToStart, refill].compactMap { $0 }
                )
            }
            return (
                nil,
                prep.taskToCancel,
                prep.retryToCancel,
                prep.refreshToCancel,
                prep.blocksToZero,
                prep.shouldFlushDisk,
                [prep.taskToStart].compactMap { $0 }
            )
        }

        performSideEffects(
            taskToCancel: initialPrep.taskToCancel,
            retryToCancel: initialPrep.retryToCancel,
            refreshToCancel: initialPrep.refreshToCancel,
            blocksToZero: initialPrep.blocksToZero,
            shouldFlushDisk: initialPrep.shouldFlushDisk,
            tasksToStart: initialPrep.tasksToStart
        )

        if let hitData = initialPrep.hitData {
            return hitData
        }

        // Wait block-by-block cooperatively until `firstBlock...lastBlock` are all buffered.
        while true {
            try Task.checkCancellation()
            var nextMissing: UInt64?
            var finishedData: Data?
            var evicted: [Data] = []
            var taskToStart: URLSessionDataTask?
            var failureError: Error?

            condition.lock()
            if isClosed {
                failureError = CancellationError()
            } else if hasAllBlocksLocked(firstBlock...lastBlock) {
                let assembled = assembleAndConsumeLocked(
                    safeStart: safeStart,
                    safeEnd: safeEnd,
                    firstBlock: firstBlock,
                    lastBlock: lastBlock,
                    allowPartial: false
                )
                finishedData = assembled.data
                evicted = assembled.evictedBlocks
                taskToStart = maybeStartRefillLocked()
            } else if let err = terminalError {
                failureError = err
            } else {
                for b in firstBlock...lastBlock where bufferedBlocks[b] == nil {
                    nextMissing = b
                    break
                }
                taskToStart = maybeStartUpstreamForMissingBlockLocked(firstBlock: nextMissing ?? firstBlock)
            }
            condition.unlock()

            performSideEffects(
                taskToCancel: nil,
                retryToCancel: nil,
                refreshToCancel: nil,
                blocksToZero: evicted,
                shouldFlushDisk: false,
                tasksToStart: [taskToStart].compactMap { $0 }
            )

            if let failureError {
                throw failureError
            }
            if let finishedData {
                return finishedData
            }
            guard let targetBlock = nextMissing else {
                continue
            }

            try await waitForBlockAsync(targetBlock)
        }
    }

    private func waitForBlockAsync(_ targetBlock: UInt64) async throws {
        let waiterID = UUID()
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                var immediateResult: Result<Void, Error>?
                condition.lock()
                if isClosed || Task.isCancelled {
                    immediateResult = .failure(CancellationError())
                } else if bufferedBlocks[targetBlock] != nil {
                    immediateResult = .success(())
                } else if let err = terminalError {
                    immediateResult = .failure(err)
                } else {
                    asyncWaiters[waiterID] = AsyncWaiter(
                        id: waiterID,
                        targetBlock: targetBlock,
                        continuation: continuation
                    )
                }
                condition.unlock()

                if let immediateResult {
                    continuation.resume(with: immediateResult)
                }
            }
        } onCancel: {
            var cancelledWaiter: AsyncWaiter?
            self.condition.lock()
            cancelledWaiter = self.asyncWaiters.removeValue(forKey: waiterID)
            self.condition.unlock()
            cancelledWaiter?.continuation.resume(throwing: CancellationError())
        }
    }

    // MARK: - Internal Delegate Callbacks

    fileprivate func isGenerationActive(_ generation: UInt64) -> Bool {
        condition.lock()
        defer { condition.unlock() }
        return !isClosed && activeGeneration == generation
    }

    fileprivate func deliverDecryptedBlock(
        generation: UInt64,
        blockIndex: UInt64,
        plaintext: Data,
        ciphertext: Data
    ) -> Bool {
        var shouldCancelForBackpressure = false
        var waitersToResume: [AsyncWaiter] = []
        var discardPlaintext: Data?

        condition.lock()
        if isClosed || activeGeneration != generation {
            discardPlaintext = plaintext
            shouldCancelForBackpressure = true
            condition.unlock()
            if var pt = discardPlaintext {
                RcloneCryptEngine.zeroData(&pt)
            }
            return true
        }

        bufferedBlocks[blockIndex] = plaintext
        if bufferedBlocks.count > maxBufferedBlocksObserved {
            maxBufferedBlocksObserved = bufferedBlocks.count
        }
        blocksDecryptedFromNetwork += 1
        if blockIndex + 1 > frontierBlock {
            frontierBlock = blockIndex + 1
        }
        transientRetriesForFrontier = 0
        if authRetriedForFrontier != nil && authRetriedForFrontier! < frontierBlock {
            authRetriedForFrontier = nil
        }

        // Wake matching async waiters immediately on every decrypted 64 KiB block.
        if !asyncWaiters.isEmpty {
            let readyIDs = asyncWaiters.values
                .filter { $0.targetBlock == blockIndex }
                .map(\.id)
            for id in readyIDs {
                if let w = asyncWaiters.removeValue(forKey: id) {
                    waitersToResume.append(w)
                }
            }
        }
        condition.broadcast()

        // Safe iOS backpressure: cancel cleanly at high-water mark instead of `task.suspend()`.
        let policy = policyProvider()
        let bufferedAhead = frontierBlock > consumerBlock ? Int(frontierBlock - consumerBlock) : 0
        if bufferedAhead >= policy.highWaterBlocks || bufferedBlocks.count >= policy.maxTotalBufferedBlocks {
            activeTask = nil
            activeGeneration &+= 1
            shouldCancelForBackpressure = true
        }
        condition.unlock()

        for waiter in waitersToResume {
            waiter.continuation.resume(returning: ())
        }

        // Forward Poly1305-verified ciphertext to coalesced disk cache batcher outside the lock.
        onVerifiedCiphertextBlock?(blockIndex, ciphertext)
        return shouldCancelForBackpressure
    }

    fileprivate func handleIntegrityFailure(generation: UInt64, blockIndex: UInt64) {
        let err = NSError(
            domain: "CryptProxy",
            code: 8,
            userInfo: [NSLocalizedDescriptionKey: "XSalsa20-Poly1305 解密校验失败（块 #\(blockIndex) 密钥或密文异常）"]
        )
        var waitersToFail: [AsyncWaiter] = []
        condition.lock()
        guard !isClosed && activeGeneration == generation else {
            condition.unlock()
            return
        }
        activeTask = nil
        activeGeneration &+= 1
        terminalError = err
        waitersToFail = Array(asyncWaiters.values)
        asyncWaiters.removeAll()
        condition.broadcast()
        condition.unlock()

        for w in waitersToFail {
            w.continuation.resume(throwing: err)
        }
    }

    fileprivate func handleExpiredAuth(generation: UInt64, statusCode: Int, contentType: String) {
        var waitersToFail: [AsyncWaiter] = []
        var failError: Error?
        var shouldLaunchRefresh = false
        var previousRefresh: Task<Void, Never>?

        condition.lock()
        guard !isClosed && activeGeneration == generation else {
            condition.unlock()
            return
        }
        activeTask = nil
        activeGeneration &+= 1
        let refreshGen = activeGeneration

        if refreshSource == nil || authRetriedForFrontier == frontierBlock {
            let err = OpenListAPIError.httpStatus(
                statusCode,
                "直连认证已失效（HTTP \(statusCode), ct=\(contentType.isEmpty ? "-" : contentType)）"
            )
            terminalError = err
            failError = err
            waitersToFail = Array(asyncWaiters.values)
            asyncWaiters.removeAll()
            condition.broadcast()
        } else {
            authRetriedForFrontier = frontierBlock
            isRefreshingAuth = true
            previousRefresh = refreshTask
            shouldLaunchRefresh = true
            AppLogger.shared.warn(
                "Crypt",
                "Stream HTTP \(statusCode) (ct=\(contentType.isEmpty ? "-" : contentType)); refreshing direct link"
            )
        }
        condition.unlock()

        previousRefresh?.cancel()
        if let failError {
            for w in waitersToFail {
                w.continuation.resume(throwing: failError)
            }
            return
        }

        guard shouldLaunchRefresh, let refreshCallback = refreshSource else { return }
        let task = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self else { return }
            do {
                let freshSource = try await refreshCallback()
                var taskToStart: URLSessionDataTask?
                self.condition.lock()
                if !self.isClosed && self.activeGeneration == refreshGen {
                    self.isRefreshingAuth = false
                    self.refreshTask = nil
                    self.currentSource = freshSource
                    taskToStart = self.startRangeTaskLocked(from: self.frontierBlock)
                }
                self.condition.unlock()
                taskToStart?.resume()
            } catch {
                var waiters: [AsyncWaiter] = []
                self.condition.lock()
                if !self.isClosed && self.activeGeneration == refreshGen {
                    self.isRefreshingAuth = false
                    self.refreshTask = nil
                    if !(error is CancellationError) {
                        self.terminalError = error
                    }
                    waiters = Array(self.asyncWaiters.values)
                    self.asyncWaiters.removeAll()
                    self.condition.broadcast()
                }
                self.condition.unlock()
                for w in waiters {
                    w.continuation.resume(throwing: error)
                }
            }
        }

        condition.lock()
        if !isClosed && activeGeneration == refreshGen {
            refreshTask = task
        } else {
            task.cancel()
        }
        condition.unlock()
    }

    fileprivate func handleTransientOrTerminalError(generation: UInt64, error: Error, retryable: Bool) {
        var waitersToFail: [AsyncWaiter] = []
        var scheduleDelayNs: UInt64?
        var retryGen: UInt64 = 0
        var previousRetry: Task<Void, Never>?

        condition.lock()
        guard !isClosed && activeGeneration == generation else {
            condition.unlock()
            return
        }
        activeTask = nil
        activeGeneration &+= 1
        retryGen = activeGeneration

        if retryable && transientRetriesForFrontier < Self.maxTransientRetries {
            transientRetriesForFrontier += 1
            scheduleDelayNs = UInt64(transientRetriesForFrontier) * 200_000_000
            previousRetry = retryTask
            AppLogger.shared.warn(
                "Crypt",
                "Stream transient error at block #\(frontierBlock), retry \(transientRetriesForFrontier)/\(Self.maxTransientRetries): \(error.localizedDescription)"
            )
        } else {
            terminalError = error
            waitersToFail = Array(asyncWaiters.values)
            asyncWaiters.removeAll()
            condition.broadcast()
        }
        condition.unlock()

        previousRetry?.cancel()

        if let delayNs = scheduleDelayNs {
            scheduleRetry(generation: retryGen, delayNanoseconds: delayNs)
        } else {
            for w in waitersToFail {
                w.continuation.resume(throwing: error)
            }
        }
    }

    fileprivate func handleTaskCompleted(
        generation: UInt64,
        nextUndeliveredBlock: UInt64,
        expectedEndBlock: UInt64,
        accepted206: Bool,
        error: Error?
    ) {
        if let error {
            let nsErr = error as NSError
            if nsErr.code == NSURLErrorCancelled {
                // Only treat as unexpected cancellation if this generation is still active.
                if isGenerationActive(generation) {
                    handleTransientOrTerminalError(generation: generation, error: error, retryable: true)
                }
                return
            }
            handleTransientOrTerminalError(
                generation: generation,
                error: error,
                retryable: Self.isTransientNetworkError(error)
            )
            return
        }

        // Clean HTTP completion without transport error: verify all expected blocks arrived.
        if !accepted206 || nextUndeliveredBlock <= expectedEndBlock {
            let err = NSError(
                domain: "CryptProxy",
                code: 7,
                userInfo: [NSLocalizedDescriptionKey: "密文流提前结束（到达块 #\(nextUndeliveredBlock)，期望至 #\(expectedEndBlock)）"]
            )
            handleTransientOrTerminalError(generation: generation, error: err, retryable: true)
            return
        }

        var nextTaskToStart: URLSessionDataTask?
        var reachedEOF = false

        condition.lock()
        guard !isClosed && activeGeneration == generation else {
            condition.unlock()
            return
        }
        activeTask = nil
        transientRetriesForFrontier = 0

        if frontierBlock >= totalBlocks {
            reachedEOF = true
            condition.broadcast()
        } else {
            let policy = policyProvider()
            let bufferedAhead = frontierBlock > consumerBlock ? Int(frontierBlock - consumerBlock) : 0
            if bufferedAhead < policy.highWaterBlocks && bufferedBlocks.count < policy.maxTotalBufferedBlocks {
                nextTaskToStart = startRangeTaskLocked(from: frontierBlock)
            }
        }
        condition.unlock()

        if reachedEOF {
            onFlushCiphertext?()
        }
        nextTaskToStart?.resume()
    }

    // MARK: - Lock-Held Stream Helpers

    private struct StreamPrepResult {
        var taskToCancel: URLSessionDataTask?
        var taskToStart: URLSessionDataTask?
        var retryToCancel: Task<Void, Never>?
        var refreshToCancel: Task<Void, Never>?
        var blocksToZero: [Data] = []
        var shouldFlushDisk: Bool = false
    }

    private func prepareStreamLocked(
        forFirstBlock firstBlock: UInt64,
        startUpstreamIfLowWater: Bool
    ) -> StreamPrepResult {
        var result = StreamPrepResult()
        consumerBlock = firstBlock

        // Case 1: Block is already buffered in RAM -> 0 ms hit, keep active stream intact.
        if bufferedBlocks[firstBlock] != nil {
            if startUpstreamIfLowWater {
                result.taskToStart = maybeStartRefillLocked()
            }
            return result
        }

        // Case 2: Block is at or slightly ahead of an active/retrying/refreshing frontier ->
        // keep the warm TCP connection instead of tearing it down for a tiny forward skip.
        let isUpstreamLive = (activeTask != nil || isRefreshingAuth || retryTask != nil)
        if isUpstreamLive && firstBlock >= frontierBlock && (firstBlock - frontierBlock) <= Self.smallForwardSkipToleranceBlocks {
            return result
        }

        // Case 3: Idle stream paused cleanly at `frontierBlock` and consumer caught up ->
        // simply resume at `frontierBlock` without counting a reset or scrubbing RAM!
        if !isUpstreamLive && terminalError == nil && firstBlock >= frontierBlock && (firstBlock - frontierBlock) <= Self.smallForwardSkipToleranceBlocks {
            result.taskToStart = startRangeTaskLocked(from: frontierBlock)
            return result
        }

        // Case 4: Out-of-window seek (or recovery after terminal error) -> reset stream cleanly.
        let hadPriorActivity = (activeTask != nil || frontierBlock > 0 || !bufferedBlocks.isEmpty || isRefreshingAuth || retryTask != nil)
        if hadPriorActivity {
            streamResets += 1
        }
        result.taskToCancel = activeTask
        activeTask = nil
        result.retryToCancel = retryTask
        retryTask = nil
        result.refreshToCancel = refreshTask
        refreshTask = nil
        isRefreshingAuth = false
        terminalError = nil
        transientRetriesForFrontier = 0
        authRetriedForFrontier = nil
        activeGeneration &+= 1

        // Scrub and evict out-of-window plaintext blocks.
        if !bufferedBlocks.isEmpty {
            result.blocksToZero = Array(bufferedBlocks.values)
            bufferedBlocks.removeAll(keepingCapacity: true)
            result.shouldFlushDisk = true
        }

        frontierBlock = firstBlock
        result.taskToStart = startRangeTaskLocked(from: firstBlock)
        return result
    }

    private func maybeStartUpstreamForMissingBlockLocked(firstBlock: UInt64) -> URLSessionDataTask? {
        guard !isClosed,
              terminalError == nil,
              activeTask == nil,
              !isRefreshingAuth,
              retryTask == nil,
              frontierBlock < totalBlocks else {
            return nil
        }
        // If `firstBlock` is somehow behind `frontierBlock` and missing (shouldn't happen unless
        // evicted), realign `frontierBlock` to `firstBlock`.
        if firstBlock < frontierBlock && bufferedBlocks[firstBlock] == nil {
            frontierBlock = firstBlock
        }
        return startRangeTaskLocked(from: frontierBlock)
    }

    private func maybeStartRefillLocked() -> URLSessionDataTask? {
        guard !isClosed,
              terminalError == nil,
              activeTask == nil,
              !isRefreshingAuth,
              retryTask == nil,
              frontierBlock < totalBlocks else {
            return nil
        }
        let policy = policyProvider()
        let bufferedAhead = frontierBlock > consumerBlock ? Int(frontierBlock - consumerBlock) : 0
        if bufferedAhead <= policy.lowWaterBlocks && bufferedBlocks.count < policy.maxTotalBufferedBlocks {
            return startRangeTaskLocked(from: frontierBlock)
        }
        return nil
    }

    private func startRangeTaskLocked(from startBlock: UInt64) -> URLSessionDataTask? {
        guard !isClosed, startBlock < totalBlocks else { return nil }
        let policy = policyProvider()
        let rangeBlocks = max(UInt64(1), policy.rangeBlocks)
        let endBlock = min(totalBlocks - 1, startBlock + rangeBlocks - 1)

        let headerSize = Int64(RcloneCryptEngine.fileHeaderSize)
        let blockSize = Int64(RcloneCryptEngine.blockSize)
        let encStart = headerSize + Int64(startBlock) * blockSize
        let encEndExcl = min(encryptedSize, headerSize + Int64(endBlock + 1) * blockSize)
        guard encEndExcl > encStart else { return nil }

        var req = URLRequest(url: currentSource.url)
        req.timeoutInterval = 35
        req.setValue("bytes=\(encStart)-\(encEndExcl - 1)", forHTTPHeaderField: "Range")
        for (k, v) in currentSource.headers {
            req.setValue(v, forHTTPHeaderField: k)
        }

        activeGeneration &+= 1
        let gen = activeGeneration
        let delegate = StreamTaskDelegate(
            stream: self,
            engine: engine,
            headerNonce: headerNonce,
            generation: gen,
            startBlock: startBlock,
            endBlock: endBlock,
            expectedStartEncOffset: encStart,
            encryptedSize: encryptedSize
        )
        let task = urlSession.dataTask(with: req)
        task.delegate = delegate
        activeTask = task
        upstreamRangeRequests += 1
        return task
    }

    private func scheduleRetry(generation retryGen: UInt64, delayNanoseconds: UInt64) {
        let task = Task.detached(priority: .userInitiated) { [weak self] in
            do {
                try await Task.sleep(nanoseconds: delayNanoseconds)
            } catch {
                return
            }
            guard let self else { return }
            var taskToStart: URLSessionDataTask?
            self.condition.lock()
            if !self.isClosed && self.activeGeneration == retryGen && self.activeTask == nil && !self.isRefreshingAuth {
                self.retryTask = nil
                taskToStart = self.startRangeTaskLocked(from: self.frontierBlock)
            }
            self.condition.unlock()
            taskToStart?.resume()
        }

        condition.lock()
        if !isClosed && activeGeneration == retryGen {
            retryTask = task
        } else {
            task.cancel()
        }
        condition.unlock()
    }

    private func hasAllBlocksLocked(_ range: ClosedRange<UInt64>) -> Bool {
        for b in range {
            if bufferedBlocks[b] == nil {
                return false
            }
        }
        return true
    }

    private func assembleAndConsumeLocked(
        safeStart: Int64,
        safeEnd: Int64,
        firstBlock: UInt64,
        lastBlock: UInt64,
        allowPartial: Bool
    ) -> (data: Data, evictedBlocks: [Data]) {
        let blockDataSize = Int64(RcloneCryptEngine.blockDataSize)
        var copiedLastBlock = firstBlock

        if allowPartial {
            var b = firstBlock
            while b < lastBlock && bufferedBlocks[b + 1] != nil {
                b += 1
            }
            copiedLastBlock = b
        } else {
            copiedLastBlock = lastBlock
        }

        let effectiveEnd = min(safeEnd, Int64(copiedLastBlock + 1) * blockDataSize - 1)
        let wantedLen = max(0, Int(effectiveEnd - safeStart + 1))
        var out = Data()
        out.reserveCapacity(wantedLen)

        for b in firstBlock...copiedLastBlock {
            guard let blockPT = bufferedBlocks[b] else { break }
            let blockOrigin = Int64(b) * blockDataSize
            let sliceStart = max(0, Int(safeStart - blockOrigin))
            let sliceEnd = min(blockPT.count, Int(effectiveEnd - blockOrigin + 1))
            if sliceEnd > sliceStart {
                out.append(blockPT[sliceStart..<sliceEnd])
            }
        }

        // Advance consumer cursor to the byte after what was delivered.
        let nextByte = safeStart + Int64(out.count)
        let nextConsumerBlock = nextByte < plaintextSize
            ? UInt64(nextByte / blockDataSize)
            : totalBlocks
        consumerBlock = nextConsumerBlock

        // Evict plaintext blocks behind the retention window and return them for zeroing outside lock.
        let policy = policyProvider()
        let retain = UInt64(max(0, policy.retainBehindBlocks))
        var evicted: [Data] = []
        if firstBlock > retain {
            let minKeep = firstBlock - retain
            let staleKeys = bufferedBlocks.keys.filter { $0 < minKeep }
            if !staleKeys.isEmpty {
                evicted.reserveCapacity(staleKeys.count)
                for k in staleKeys {
                    if let removed = bufferedBlocks.removeValue(forKey: k) {
                        evicted.append(removed)
                    }
                }
            }
        }
        return (out, evicted)
    }

    private func performSideEffects(
        taskToCancel: URLSessionDataTask?,
        retryToCancel: Task<Void, Never>?,
        refreshToCancel: Task<Void, Never>?,
        blocksToZero: [Data],
        shouldFlushDisk: Bool,
        tasksToStart: [URLSessionDataTask]
    ) {
        taskToCancel?.cancel()
        retryToCancel?.cancel()
        refreshToCancel?.cancel()
        for var blk in blocksToZero {
            RcloneCryptEngine.zeroData(&blk)
        }
        if shouldFlushDisk {
            onFlushCiphertext?()
        }
        for t in tasksToStart {
            t.resume()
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
}

private extension NSCondition {
    func withConditionLock<T>(_ body: () throws -> T) rethrows -> T {
        lock()
        defer { unlock() }
        return try body()
    }
}
