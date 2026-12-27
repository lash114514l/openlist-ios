import Foundation
import XCTest

/// Deterministic loopback HTTP streaming tests for `ProgressiveCryptStream` and `CryptFileSession`
/// verifying single-Range throughput saturation, incremental zero-stop-and-wait decryption,
/// high/low-water backpressure without `URLSessionTask.suspend()`, side-reader isolation,
/// in-window/out-of-window seeks, expired-link recovery, Poly1305 fail-closed rejection,
/// and plaintext RAM scrubbing on close/invalidation.
final class ProgressiveCryptStreamTests: XCTestCase {
    private final class LockedCounter: @unchecked Sendable {
        private let lock = NSLock()
        private var count = 0
        private var paths: [String] = []
        private var ranges: [String] = []

        func record(path: String, range: String?) {
            lock.lock()
            count += 1
            paths.append(path)
            if let range { ranges.append(range) }
            lock.unlock()
        }

        var value: Int { lock.withLock { count } }
        var recordedRanges: [String] { lock.withLock { ranges } }
    }

    private struct EncryptedFixture {
        let engine: RcloneCryptEngine
        let plaintext: Data
        let encrypted: Data
        let header32: Data
        let headerNonce: Data
    }

    override func tearDown() {
        RcloneCryptEngine.clearCache()
        super.tearDown()
    }

    private func makeEphemeralSession() -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 15
        cfg.timeoutIntervalForResource = 60
        cfg.requestCachePolicy = .reloadIgnoringLocalCacheData
        cfg.urlCache = nil
        return URLSession(configuration: cfg)
    }

    private func makeEncryptedFixture(plaintextSize: Int) throws -> EncryptedFixture {
        let profile = CryptProfile(
            id: UUID(),
            serverID: UUID(),
            mountPath: "/vault",
            remotePath: "/gdrive/enc",
            filenameEncryption: "standard",
            directoryNameEncryption: true,
            filenameEncoding: "base32",
            encryptedSuffix: ".bin",
            isEnabled: true
        )
        let engine = try XCTUnwrap(
            RcloneCryptEngine.engine(for: profile, password: "stream-test-password", salt: "stream-test-salt")
        )

        // Deterministic non-repeating plaintext pattern across blocks.
        var ptBytes = [UInt8](repeating: 0, count: plaintextSize)
        var state: UInt64 = 0x9E37_79B9_7F4A_7C15
        for i in 0..<plaintextSize {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            ptBytes[i] = UInt8((state >> 56) & 0xFF)
        }
        let plaintext = Data(ptBytes)

        let headerNonce = Data((0..<24).map { UInt8(($0 * 17 + 5) & 0xFF) })
        var header32 = Data("RCLONE\0\0".utf8)
        header32.append(headerNonce)

        let blockDataSize = RcloneCryptEngine.blockDataSize
        var encrypted = Data()
        encrypted.reserveCapacity(
            RcloneCryptEngine.fileHeaderSize
                + plaintextSize
                + ((plaintextSize + blockDataSize - 1) / blockDataSize) * RcloneCryptEngine.blockHeaderSize
        )
        encrypted.append(header32)

        var offset = 0
        var blockIdx: UInt64 = 0
        while offset < plaintextSize {
            let len = min(blockDataSize, plaintextSize - offset)
            let slice = plaintext[offset..<(offset + len)]
            let ct = try XCTUnwrap(
                engine.encryptBlock(headerNonce: headerNonce, blockIndex: blockIdx, plaintext: Data(slice))
            )
            encrypted.append(ct)
            offset += len
            blockIdx += 1
        }

        XCTAssertEqual(engine.decryptedSize(encryptedSize: Int64(encrypted.count)), Int64(plaintextSize))
        return EncryptedFixture(
            engine: engine,
            plaintext: plaintext,
            encrypted: encrypted,
            header32: header32,
            headerNonce: headerNonce
        )
    }

    private static func parseRange(_ header: String?, total: Int) -> (Int, Int)? {
        guard let header, header.lowercased().hasPrefix("bytes=") else { return nil }
        let spec = header.dropFirst(6).split(separator: ",", maxSplits: 1).first.map(String.init) ?? ""
        let parts = spec.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 2, let start = Int(parts[0]), start >= 0, start < total else { return nil }
        let end = parts[1].isEmpty ? (total - 1) : min(total - 1, Int(parts[1]) ?? (total - 1))
        guard end >= start else { return nil }
        return (start, end)
    }

    private static func makeRangeResponse(
        for payload: Data,
        rangeHeader: String?,
        chunkSize: Int = 65_552,
        delayBetweenChunksSeconds: TimeInterval = 0,
        delayBeforeHeadersSeconds: TimeInterval = 0
    ) -> LoopbackHTTPTestServer.Response {
        guard let (start, end) = parseRange(rangeHeader, total: payload.count) else {
            return LoopbackHTTPTestServer.Response(
                statusCode: 200,
                statusText: "OK",
                headers: [
                    "Content-Type": "application/octet-stream",
                    "Content-Length": "\(payload.count)",
                ],
                body: payload,
                delayBeforeHeadersSeconds: delayBeforeHeadersSeconds
            )
        }
        let slice = Data(payload[start...end])
        var chunks: [Data] = []
        var cursor = 0
        let step = max(1, chunkSize)
        while cursor < slice.count {
            let next = min(slice.count, cursor + step)
            chunks.append(Data(slice[cursor..<next]))
            cursor = next
        }
        return LoopbackHTTPTestServer.Response(
            statusCode: 206,
            statusText: "Partial Content",
            headers: [
                "Content-Type": "application/octet-stream",
                "Content-Range": "bytes \(start)-\(end)/\(payload.count)",
                "Content-Length": "\(slice.count)",
                "Accept-Ranges": "bytes",
            ],
            bodyChunks: chunks,
            delayBeforeHeadersSeconds: delayBeforeHeadersSeconds,
            delayBetweenChunksSeconds: delayBetweenChunksSeconds
        )
    }

    // MARK: - 1. Single-Range Continuous Saturation (Zero 256 KiB Fragmentation)

    func testSingleRangeContinuousStreamingSaturation() async throws {
        // 4 MiB + 12,345 B (65 blocks with non-aligned final block)
        let fixture = try makeEncryptedFixture(plaintextSize: 4 * 1024 * 1024 + 12_345)
        let counter = LockedCounter()
        let encrypted = fixture.encrypted

        let server = LoopbackHTTPTestServer { req in
            counter.record(path: req.path, range: req.headers["range"])
            return Self.makeRangeResponse(for: encrypted, rangeHeader: req.headers["range"], chunkSize: 131_104)
        }
        try await server.start()
        defer { server.stop() }

        let session = makeEphemeralSession()
        defer { session.invalidateAndCancel() }

        let stream = ProgressiveCryptStream(
            urlSession: session,
            engine: fixture.engine,
            encryptedSize: Int64(fixture.encrypted.count),
            plaintextSize: Int64(fixture.plaintext.count),
            headerNonce: fixture.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/video.enc"), headers: [:]),
            policyProvider: { .nominal }
        )
        defer { stream.close() }

        // Read sequentially in 256 KiB slices via blocking `readSync` (matching FFmpeg AVIO).
        var output = Data()
        output.reserveCapacity(fixture.plaintext.count)
        let readStep = 256 * 1024
        var cursor: Int64 = 0
        while cursor < Int64(fixture.plaintext.count) {
            let chunk = try stream.readSync(offset: cursor, maxLength: readStep, allowPartial: false, timeout: 15)
            XCTAssertFalse(chunk.isEmpty)
            output.append(chunk)
            cursor += Int64(chunk.count)
        }

        XCTAssertEqual(output, fixture.plaintext)
        let m = stream.metrics()
        XCTAssertEqual(m.upstreamRangeRequests, 1, "4 MiB sequential playback must issue only 1 continuous Range request")
        XCTAssertEqual(counter.value, 1)
        XCTAssertEqual(m.streamResets, 0)
        XCTAssertEqual(m.blocksDecryptedFromNetwork, 65)
    }

    // MARK: - 2. Incremental Zero-Stop-and-Wait Delivery

    func testIncrementalZeroStopAndWaitDelivery() async throws {
        // 2 MiB (32 blocks) paced at 40 ms per 65,552 B block (~1.24 s full Range duration).
        let fixture = try makeEncryptedFixture(plaintextSize: 2 * 1024 * 1024)
        let encrypted = fixture.encrypted

        let server = LoopbackHTTPTestServer { req in
            return Self.makeRangeResponse(
                for: encrypted,
                rangeHeader: req.headers["range"],
                chunkSize: RcloneCryptEngine.blockSize,
                delayBetweenChunksSeconds: 0.04
            )
        }
        try await server.start()
        defer { server.stop() }

        let session = makeEphemeralSession()
        defer { session.invalidateAndCancel() }

        let stream = ProgressiveCryptStream(
            urlSession: session,
            engine: fixture.engine,
            encryptedSize: Int64(fixture.encrypted.count),
            plaintextSize: Int64(fixture.plaintext.count),
            headerNonce: fixture.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/paced.enc"), headers: [:]),
            policyProvider: { .nominal }
        )
        defer { stream.close() }

        // Block #0 must be decrypted and returned while blocks 1..31 are still streaming in flight.
        let t0 = Date()
        let firstBlock = try stream.readSync(offset: 0, maxLength: 65_536, allowPartial: true, timeout: 10)
        let firstBlockLatency = Date().timeIntervalSince(t0)

        XCTAssertEqual(firstBlock, Data(fixture.plaintext.prefix(65_536)))
        XCTAssertLessThan(
            firstBlockLatency,
            0.70,
            "Block #0 must be delivered incrementally before the 1.24s full Range finishes (got \(firstBlockLatency)s)"
        )

        // Drain the rest of the 2 MiB file over the same single Range request.
        let remainder = try await stream.readExactRangeAsync(
            start: 65_536,
            endInclusive: Int64(fixture.plaintext.count - 1)
        )
        XCTAssertEqual(remainder, Data(fixture.plaintext.dropFirst(65_536)))
        XCTAssertEqual(stream.metrics().upstreamRangeRequests, 1)
    }

    // MARK: - 3. Multi-Window Pipelining & High-Water Backpressure (No task.suspend())

    func testMultiWindowPipeliningAndHighWaterBackpressure() async throws {
        // 3 MiB = 48 blocks with compact test windows to exercise high-water cancel & low-water refill.
        let fixture = try makeEncryptedFixture(plaintextSize: 3 * 1024 * 1024)
        let encrypted = fixture.encrypted
        let smallPolicy = ProgressiveCryptStreamPolicy(
            rangeBlocks: 16,
            highWaterBlocks: 12,
            lowWaterBlocks: 6,
            retainBehindBlocks: 4
        )

        let server = LoopbackHTTPTestServer { req in
            return Self.makeRangeResponse(for: encrypted, rangeHeader: req.headers["range"], chunkSize: 32_768)
        }
        try await server.start()
        defer { server.stop() }

        let session = makeEphemeralSession()
        defer { session.invalidateAndCancel() }

        let stream = ProgressiveCryptStream(
            urlSession: session,
            engine: fixture.engine,
            encryptedSize: Int64(fixture.encrypted.count),
            plaintextSize: Int64(fixture.plaintext.count),
            headerNonce: fixture.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/windowed.enc"), headers: [:]),
            policyProvider: { smallPolicy }
        )
        defer { stream.close() }

        // Read block 0 and pause so background stream hits highWaterBlocks and cancels cleanly.
        let b0 = try await stream.readExactRangeAsync(start: 0, endInclusive: 65_535)
        XCTAssertEqual(b0, Data(fixture.plaintext.prefix(65_536)))

        try await Task.sleep(nanoseconds: 250_000_000)
        let pausedMetrics = stream.metrics()
        XCTAssertLessThanOrEqual(
            pausedMetrics.currentBufferedBlocks,
            smallPolicy.maxTotalBufferedBlocks,
            "High-water backpressure must bound buffered plaintext blocks"
        )

        // Resume and read through EOF across multiple Range windows.
        var assembled = b0
        var offset: Int64 = 65_536
        while offset < Int64(fixture.plaintext.count) {
            let end = min(Int64(fixture.plaintext.count - 1), offset + 131_071)
            let chunk = try await stream.readExactRangeAsync(start: offset, endInclusive: end)
            assembled.append(chunk)
            offset = end + 1
        }

        XCTAssertEqual(assembled, fixture.plaintext)
        let finalMetrics = stream.metrics()
        XCTAssertGreaterThanOrEqual(finalMetrics.upstreamRangeRequests, 3)
        XCTAssertEqual(finalMetrics.streamResets, 0, "Multi-window pipelining must cross boundaries with zero stream resets")
        XCTAssertLessThanOrEqual(finalMetrics.maxBufferedBlocksObserved, smallPolicy.maxTotalBufferedBlocks)
    }

    // MARK: - 4. In-Window Zero-RTT Seek & Out-of-Window Seek Reset

    func testInWindowAndOutOfWindowSeek() async throws {
        let fixture = try makeEncryptedFixture(plaintextSize: 2 * 1024 * 1024) // 32 blocks
        let encrypted = fixture.encrypted

        let server = LoopbackHTTPTestServer { req in
            return Self.makeRangeResponse(for: encrypted, rangeHeader: req.headers["range"])
        }
        try await server.start()
        defer { server.stop() }

        let session = makeEphemeralSession()
        defer { session.invalidateAndCancel() }

        let stream = ProgressiveCryptStream(
            urlSession: session,
            engine: fixture.engine,
            encryptedSize: Int64(fixture.encrypted.count),
            plaintextSize: Int64(fixture.plaintext.count),
            headerNonce: fixture.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/seek.enc"), headers: [:]),
            policyProvider: {
                ProgressiveCryptStreamPolicy(
                    rangeBlocks: 16,
                    highWaterBlocks: 14,
                    lowWaterBlocks: 6,
                    retainBehindBlocks: 6
                )
            }
        )
        defer { stream.close() }

        // Sequential read through block 10
        let first11 = try await stream.readExactRangeAsync(start: 0, endInclusive: Int64(11 * 65_536 - 1))
        XCTAssertEqual(first11, Data(fixture.plaintext.prefix(11 * 65_536)))
        XCTAssertEqual(stream.metrics().streamResets, 0)

        // Small backward seek to block 8 (inside retainBehindBlocks) -> 0 resets, 0 network I/O
        let reqsBeforeBackSeek = stream.metrics().upstreamRangeRequests
        let backSlice = try await stream.readExactRangeAsync(
            start: Int64(8 * 65_536 + 123),
            endInclusive: Int64(9 * 65_536 + 456)
        )
        XCTAssertEqual(
            backSlice,
            Data(fixture.plaintext[(8 * 65_536 + 123)...(9 * 65_536 + 456)])
        )
        XCTAssertEqual(stream.metrics().streamResets, 0)
        XCTAssertEqual(stream.metrics().upstreamRangeRequests, reqsBeforeBackSeek)

        // Out-of-window forward seek to block 28 -> resets stream cleanly and returns exact bytes
        let seekStart = Int64(28 * 65_536 + 77)
        let seekEnd = Int64(fixture.plaintext.count - 1)
        let tailSlice = try await stream.readExactRangeAsync(start: seekStart, endInclusive: seekEnd)
        XCTAssertEqual(tailSlice, Data(fixture.plaintext[Int(seekStart)...Int(seekEnd)]))
        XCTAssertEqual(stream.metrics().streamResets, 1)
    }

    // MARK: - 5. Expired Direct-Link Recovery (401 & 200 text/html)

    func testExpiredDirectLink401And200HTMLRefreshRecovery() async throws {
        let fixture = try makeEncryptedFixture(plaintextSize: 512 * 1024)
        let encrypted = fixture.encrypted

        for mode in ["401", "200html"] {
            let refreshCount = LockedCounter()
            let server = LoopbackHTTPTestServer { req in
                if req.path == "/expired" {
                    if mode == "401" {
                        return LoopbackHTTPTestServer.Response(
                            statusCode: 401,
                            statusText: "Unauthorized",
                            headers: ["Content-Type": "text/plain", "Content-Length": "7"],
                            body: Data("expired".utf8)
                        )
                    } else {
                        let html = Data("<html><body>Sign in</body></html>".utf8)
                        return LoopbackHTTPTestServer.Response(
                            statusCode: 200,
                            statusText: "OK",
                            headers: [
                                "Content-Type": "text/html; charset=utf-8",
                                "Content-Length": "\(html.count)",
                            ],
                            body: html
                        )
                    }
                }
                return Self.makeRangeResponse(for: encrypted, rangeHeader: req.headers["range"])
            }
            try await server.start()
            defer { server.stop() }

            let session = makeEphemeralSession()
            defer { session.invalidateAndCancel() }

            let freshURL = server.url(for: "/fresh")
            let stream = ProgressiveCryptStream(
                urlSession: session,
                engine: fixture.engine,
                encryptedSize: Int64(fixture.encrypted.count),
                plaintextSize: Int64(fixture.plaintext.count),
                headerNonce: fixture.headerNonce,
                initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/expired"), headers: [:]),
                policyProvider: { .nominal },
                refreshSource: {
                    refreshCount.record(path: "/fresh", range: nil)
                    return ProgressiveCryptStreamSource(url: freshURL, headers: ["X-Refreshed": "1"])
                }
            )
            defer { stream.close() }

            let decrypted = try await stream.readExactRangeAsync(
                start: 0,
                endInclusive: Int64(fixture.plaintext.count - 1)
            )
            XCTAssertEqual(decrypted, fixture.plaintext, "Stream must recover cleanly from \(mode)")
            XCTAssertEqual(refreshCount.value, 1, "Refresh callback must run once for \(mode)")
        }
    }

    // MARK: - 6. Fail-Closed Poly1305 Tamper Rejection & Full-200 Rejection

    func testTamperedCiphertextFailsClosedOnPoly1305() async throws {
        let fixture = try makeEncryptedFixture(plaintextSize: 256 * 1024)
        var tampered = fixture.encrypted
        // Flip 1 bit inside ciphertext block #2 payload.
        let tamperOffset = RcloneCryptEngine.fileHeaderSize + 2 * RcloneCryptEngine.blockSize + 32
        tampered[tamperOffset] ^= 0x80

        let server = LoopbackHTTPTestServer { req in
            return Self.makeRangeResponse(for: tampered, rangeHeader: req.headers["range"])
        }
        try await server.start()
        defer { server.stop() }

        let session = makeEphemeralSession()
        defer { session.invalidateAndCancel() }

        let stream = ProgressiveCryptStream(
            urlSession: session,
            engine: fixture.engine,
            encryptedSize: Int64(tampered.count),
            plaintextSize: Int64(fixture.plaintext.count),
            headerNonce: fixture.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/tampered.enc"), headers: [:]),
            policyProvider: { .nominal }
        )
        defer { stream.close() }

        do {
            _ = try await stream.readExactRangeAsync(start: 0, endInclusive: Int64(fixture.plaintext.count - 1))
            XCTFail("Tampered ciphertext must fail closed on Poly1305 authentication")
        } catch {
            let nsErr = error as NSError
            XCTAssertEqual(nsErr.domain, "CryptProxy")
            XCTAssertEqual(nsErr.code, 8)
        }
    }

    func testFull200ResponseRejectedFailClosed() async throws {
        let fixture = try makeEncryptedFixture(plaintextSize: 256 * 1024)
        let encrypted = fixture.encrypted

        let server = LoopbackHTTPTestServer { _ in
            return LoopbackHTTPTestServer.Response(
                statusCode: 200,
                statusText: "OK",
                headers: [
                    "Content-Type": "application/octet-stream",
                    "Content-Length": "\(encrypted.count)",
                ],
                body: encrypted
            )
        }
        try await server.start()
        defer { server.stop() }

        let session = makeEphemeralSession()
        defer { session.invalidateAndCancel() }

        let stream = ProgressiveCryptStream(
            urlSession: session,
            engine: fixture.engine,
            encryptedSize: Int64(encrypted.count),
            plaintextSize: Int64(fixture.plaintext.count),
            headerNonce: fixture.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/full200.enc"), headers: [:]),
            policyProvider: { .nominal }
        )
        defer { stream.close() }

        do {
            _ = try await stream.readExactRangeAsync(start: 0, endInclusive: 65_535)
            XCTFail("Unexpected 200 OK full-file response on Range request must fail closed")
        } catch {
            let nsErr = error as NSError
            XCTAssertEqual(nsErr.domain, "CryptProxy")
            XCTAssertEqual(nsErr.code, 6)
        }
    }

    // MARK: - 7. Close Zeroes Buffered Plaintext & Wakes Blocked Readers

    func testCloseZeroesBufferedPlaintextAndWakesBlockedReaders() async throws {
        let fixture = try makeEncryptedFixture(plaintextSize: 256 * 1024)
        let encrypted = fixture.encrypted

        let server = LoopbackHTTPTestServer { req in
            return Self.makeRangeResponse(
                for: encrypted,
                rangeHeader: req.headers["range"],
                delayBeforeHeadersSeconds: 5.0
            )
        }
        try await server.start()
        defer { server.stop() }

        let session = makeEphemeralSession()
        defer { session.invalidateAndCancel() }

        let stream = ProgressiveCryptStream(
            urlSession: session,
            engine: fixture.engine,
            encryptedSize: Int64(encrypted.count),
            plaintextSize: Int64(fixture.plaintext.count),
            headerNonce: fixture.headerNonce,
            initialSource: ProgressiveCryptStreamSource(url: server.url(for: "/slow.enc"), headers: [:]),
            policyProvider: { .nominal }
        )

        let exp = expectation(description: "Blocked readSync wakes immediately on close")
        let t0 = Date()
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                _ = try stream.readSync(offset: 0, maxLength: 65_536, allowPartial: true, timeout: 10)
                XCTFail("readSync should throw CancellationError after close()")
            } catch is CancellationError {
                exp.fulfill()
            } catch {
                XCTFail("Expected CancellationError, got \(error)")
            }
        }

        try await Task.sleep(nanoseconds: 100_000_000)
        stream.close()
        await fulfillment(of: [exp], timeout: 2.0)

        let elapsed = Date().timeIntervalSince(t0)
        XCTAssertLessThan(elapsed, 1.5)
        XCTAssertEqual(stream.metrics().currentBufferedBlocks, 0)
        XCTAssertFalse(stream.metrics().isUpstreamActive)
    }

    // MARK: - 8. End-to-End CryptFileSession Side-Reader Isolation

    func testCryptFileSessionSideReaderIsolationPreservesPrimaryStream() async throws {
        // 2 MiB (32 blocks) served via mock OpenList `/api/fs/link` + `/encfile`.
        let fixture = try makeEncryptedFixture(plaintextSize: 2 * 1024 * 1024)
        let encrypted = fixture.encrypted
        let encReqCounter = LockedCounter()

        final class LockedPortBox: @unchecked Sendable {
            private let lock = NSLock()
            private var value: UInt16 = 0
            func set(_ p: UInt16) { lock.withLock { value = p } }
            func get() -> UInt16 { lock.withLock { value } }
        }
        let portBox = LockedPortBox()
        let server = LoopbackHTTPTestServer { req in
            if req.path == "/api/fs/link" {
                let port = portBox.get()
                let body = Data("{\"code\":200,\"message\":\"success\",\"data\":{\"url\":\"http://127.0.0.1:\(port)/encfile\",\"header\":{}}}".utf8)
                return LoopbackHTTPTestServer.Response(
                    statusCode: 200,
                    statusText: "OK",
                    headers: [
                        "Content-Type": "application/json",
                        "Content-Length": "\(body.count)",
                    ],
                    body: body
                )
            }
            encReqCounter.record(path: req.path, range: req.headers["range"])
            return Self.makeRangeResponse(for: encrypted, rangeHeader: req.headers["range"])
        }
        try await server.start()
        portBox.set(server.port)
        defer { server.stop() }

        let remotePath = "/gdrive/enc/isolation-\(UUID().uuidString).bin"
        let cryptSession = CryptFileSession(
            id: UUID().uuidString,
            displayName: "isolation.mkv",
            serverBase: server.baseURL,
            adminToken: nil,
            remoteEncryptedPath: remotePath,
            engine: fixture.engine
        )
        let fileKey = cryptSession.fileKey
        defer {
            Task {
                await cryptSession.invalidate()
                await CiphertextBlockStore.shared.purgeFile(fileKey: fileKey)
            }
        }

        _ = try await cryptSession.ensureMetadata()
        let preparedStream = try await cryptSession.preparePrimaryStream()
        let primaryStream = try XCTUnwrap(preparedStream)

        // Read primary blocks 0..7 (first 512 KiB)
        let head = try await cryptSession.readDecryptedRange(start: 0, endInclusive: 512 * 1024 - 1, isPrimary: true)
        XCTAssertEqual(head, Data(fixture.plaintext.prefix(512 * 1024)))
        let resetsBeforeSide = primaryStream.metrics().streamResets
        let primaryReqsBeforeSide = primaryStream.metrics().upstreamRangeRequests

        // Interleave far-away independent side read at EOF (simulating MKV Cues / subtitle probe)
        let tailStart = Int64(fixture.plaintext.count - 65_536)
        let tailEnd = Int64(fixture.plaintext.count - 1)
        let sideTail = try await cryptSession.readDecryptedRange(start: tailStart, endInclusive: tailEnd, isPrimary: false)
        XCTAssertEqual(sideTail, Data(fixture.plaintext[Int(tailStart)...Int(tailEnd)]))

        // Primary stream MUST be completely untouched by the side read!
        XCTAssertEqual(primaryStream.metrics().streamResets, resetsBeforeSide)
        XCTAssertEqual(primaryStream.metrics().upstreamRangeRequests, primaryReqsBeforeSide)

        // Continue primary sequential playback seamlessly to EOF
        let rest = try await cryptSession.readDecryptedRange(
            start: 512 * 1024,
            endInclusive: Int64(fixture.plaintext.count - 1),
            isPrimary: true
        )
        XCTAssertEqual(rest, Data(fixture.plaintext.dropFirst(512 * 1024)))
        XCTAssertEqual(primaryStream.metrics().streamResets, 0)

        await cryptSession.invalidate()
        XCTAssertEqual(primaryStream.metrics().currentBufferedBlocks, 0)
    }
}
