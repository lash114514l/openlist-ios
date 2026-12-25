import Foundation
import XCTest

/// End-to-end and unit regression tests for iOS `OfflineManager` pause & resume behavior.
/// Specifically verifies that pausing and resuming never restarts from byte 0 even when
/// the upstream server omits `ETag` / `Last-Modified` and sends `Cache-Control: no-store`.
final class OfflineResumeTests: XCTestCase {
    private static let samplePayload: Data = {
        // Build a 512 KiB uniquely-stamped pattern quickly in Debug (-Onone) builds.
        var block = [UInt8](repeating: 0, count: 4096)
        for i in block.indices {
            block[i] = UInt8((i &* 41 &+ 13) & 0xFF)
        }
        var data = Data(capacity: 512 * 1024)
        for chunkIdx in 0..<128 {
            block[0] = UInt8(chunkIdx & 0xFF)
            block[1] = UInt8((chunkIdx &* 7 &+ 3) & 0xFF)
            block[4095] = UInt8((chunkIdx ^ 0xA5) & 0xFF)
            data.append(contentsOf: block)
        }
        return data
    }()

    private final class RecordedRanges: @unchecked Sendable {
        private let lock = NSLock()
        private var list: [String?] = []

        func append(_ header: String?) {
            lock.lock()
            list.append(header)
            lock.unlock()
        }

        var values: [String?] {
            lock.lock()
            defer { lock.unlock() }
            return list
        }
    }

    func testParseContentRangeValidAndInvalidHeaders() {
        XCTAssertEqual(
            OfflineManager.parseContentRange("bytes 1024-2047/4096"),
            ParsedContentRange(start: 1024, end: 2047, total: 4096)
        )
        XCTAssertEqual(
            OfflineManager.parseContentRange("BYTES 0-0/1"),
            ParsedContentRange(start: 0, end: 0, total: 1)
        )
        XCTAssertEqual(
            OfflineManager.parseContentRange("bytes 500-999/*"),
            ParsedContentRange(start: 500, end: 999, total: nil)
        )
        XCTAssertEqual(
            OfflineManager.parseContentRange("bytes */4096"),
            ParsedContentRange(start: nil, end: nil, total: 4096)
        )
        XCTAssertNil(OfflineManager.parseContentRange("items 0-10/20"))
        XCTAssertNil(OfflineManager.parseContentRange("bytes 200-100/4096"))
        XCTAssertNil(OfflineManager.parseContentRange("bytes -10/4096"))
        XCTAssertNil(OfflineManager.parseContentRange(nil))
    }

    func testRescueResumeTempFileAppendsRangeChunkOntoPartFile() throws {
        let tmpDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("ResumeRescueTest-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }

        let partURL = tmpDir.appendingPathComponent("sample.part")
        let prefix = Data("0123456789ABCDEF".utf8)
        let suffix = Data("GHIJKLMNOPQRSTUV".utf8)
        try prefix.write(to: partURL, options: .atomic)

        let cfTempName = "CFNetworkDownload_\(UUID().uuidString).tmp"
        let cfTempURL = tmpDir.appendingPathComponent(cfTempName)
        try suffix.write(to: cfTempURL, options: .atomic)

        let plistDict: [String: Any] = [
            "NSURLSessionResumeInfoTempFileName": cfTempName,
            "NSURLSessionResumeBytesReceived": suffix.count,
        ]
        let resumeData = try PropertyListSerialization.data(fromPropertyList: plistDict, format: .binary, options: 0)

        let rescued = OfflineManager.rescueResumeTempFile(
            from: resumeData,
            toPartURL: partURL,
            baseOffset: Int64(prefix.count),
            httpStatusCode: 206,
            temporaryDirectory: tmpDir
        )
        XCTAssertEqual(rescued, Int64(prefix.count + suffix.count))
        XCTAssertEqual(try Data(contentsOf: partURL), prefix + suffix)
        XCTAssertFalse(FileManager.default.fileExists(atPath: cfTempURL.path))
    }

    @MainActor
    func testPauseAndResumeWithoutETagOrLastModifiedContinuesViaRangeHeader() async throws {
        let payload = Self.samplePayload
        let recordedRanges = RecordedRanges()

        // Simulate a real OpenList/cloud-drive endpoint: NO ETag, NO Last-Modified, Cache-Control: no-store,
        // streamed in chunks so we can pause cleanly mid-transfer and resume via HTTP Range.
        let server = LoopbackHTTPTestServer { req in
            let rangeHeader = req.headers["range"]
            recordedRanges.append(rangeHeader)

            var start = 0
            var isPartial = false
            if let rangeHeader, rangeHeader.hasPrefix("bytes=") {
                let spec = String(rangeHeader.dropFirst("bytes=".count))
                let parts = spec.split(separator: "-", omittingEmptySubsequences: false)
                if let parsedStart = Int(parts.first ?? "") {
                    start = parsedStart
                    isPartial = true
                }
            }
            if start >= payload.count {
                return LoopbackHTTPTestServer.Response(
                    statusCode: 416,
                    statusText: "Range Not Satisfiable",
                    headers: [
                        "Content-Range": "bytes */\(payload.count)",
                        "Content-Length": "0",
                    ]
                )
            }

            let slice = Data(payload[start..<payload.count])
            let chunkSize = isPartial ? (16 * 1024) : (8 * 1024)
            var chunks: [Data] = []
            var offset = 0
            while offset < slice.count {
                let end = min(offset + chunkSize, slice.count)
                chunks.append(Data(slice[offset..<end]))
                offset = end
            }
            var headers: [String: String] = [
                "Content-Type": "application/octet-stream",
                "Cache-Control": "no-store",
                "Accept-Ranges": "bytes",
                "Content-Length": "\(slice.count)",
            ]
            if isPartial {
                headers["Content-Range"] = "bytes \(start)-\(payload.count - 1)/\(payload.count)"
            }
            return LoopbackHTTPTestServer.Response(
                statusCode: isPartial ? 206 : 200,
                statusText: isPartial ? "Partial Content" : "OK",
                headers: headers,
                bodyChunks: chunks,
                delayBetweenChunksSeconds: isPartial ? 0.0 : 0.10
            )
        }
        try await server.start()
        defer { server.stop() }

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OfflineResumeE2E-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let cfg = URLSessionConfiguration.ephemeral
        cfg.urlCache = nil
        cfg.timeoutIntervalForRequest = 60
        cfg.timeoutIntervalForResource = 120
        let manager = OfflineManager(
            baseDirectory: tempDir,
            foregroundConfiguration: cfg,
            enableBackgroundSession: false,
            updateSharedPathIndex: false
        )
        defer { manager.shutdownForTesting() }

        let serverCfg = ServerConfig(
            id: UUID(),
            name: "LocalTest",
            baseURLString: server.url(for: "/").absoluteString,
            authMode: .guest
        )
        let path = "/movies/sample.bin"
        // Deliberately pass a slightly smaller expectedSize (as happens with rclone Crypt plaintext vs ciphertext size)
        // to ensure Range 206 validation compares against authoritative HTTP total, never OpenList metadata size.
        let obj = OpenListObject(
            name: "sample.bin",
            size: Int64(payload.count - 128),
            isDir: false,
            modified: Date(),
            type: 0
        )
        let id = "\(serverCfg.id.uuidString)|\(path)"

        manager.enqueue(
            server: serverCfg,
            path: path,
            object: obj,
            remoteURL: server.url(for: "/download/sample.bin"),
            token: nil
        )

        // Wait until at least 32 KiB has been streamed to `.part` (and not yet complete).
        let partURL = tempDir.appendingPathComponent(".part").appendingPathComponent(OfflineManager.partFilename(id: id))
        let deadline1 = Date().addingTimeInterval(25.0)
        while Date() < deadline1 {
            if OfflineManager.fileSize(at: partURL) >= 32 * 1024 {
                break
            }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        let sizeBeforePause = OfflineManager.fileSize(at: partURL)
        XCTAssertGreaterThanOrEqual(
            sizeBeforePause,
            32 * 1024,
            "Expected partial bytes on disk before pausing (ranges=\(recordedRanges.values), lastError=\(manager.lastErrorMessage ?? "nil"), active=\(manager.activeDownloads.count))"
        )
        XCTAssertLessThan(sizeBeforePause, Int64(payload.count), "Expected download to still be in progress before pausing")

        // Pause and verify `.part` bytes and UI progress are preserved immediately.
        manager.pauseDownload(id: id)
        let pausedTask = try XCTUnwrap(manager.activeDownloads.first(where: { $0.id == id }))
        XCTAssertTrue(pausedTask.isPaused)
        let pausedBytes = pausedTask.bytesWritten
        XCTAssertGreaterThanOrEqual(pausedBytes, sizeBeforePause)
        XCTAssertEqual(OfflineManager.fileSize(at: partURL), pausedBytes)

        // Resume immediately and wait for completion.
        manager.resumeDownload(id: id)
        let deadline2 = Date().addingTimeInterval(25.0)
        while Date() < deadline2 {
            if manager.isDownloaded(serverID: serverCfg.id, path: path) {
                break
            }
            try await Task.sleep(nanoseconds: 50_000_000)
        }

        // Verify Range header was sent on the second request at exact `pausedBytes`, never restarting from 0.
        let ranges = recordedRanges.values
        XCTAssertEqual(ranges.count, 2, "Expected initial GET + one Range-resumed GET, got \(ranges)")
        XCTAssertNil(ranges.first ?? "unexpected")
        XCTAssertEqual(ranges.last ?? nil, "bytes=\(pausedBytes)-")

        // Verify final downloaded file matches payload byte-for-byte and `.part` is cleaned up.
        let finalURL = try XCTUnwrap(
            manager.localURL(serverID: serverCfg.id, path: path),
            "Expected downloaded file after resume (ranges=\(ranges), lastError=\(manager.lastErrorMessage ?? "nil"), partBytes=\(OfflineManager.fileSize(at: partURL)))"
        )
        XCTAssertEqual(try Data(contentsOf: finalURL), payload)
        XCTAssertFalse(FileManager.default.fileExists(atPath: partURL.path))
    }

    @MainActor
    func testResumeWhenServerIgnoresRangeWith200ProducesUnCorruptedFile() async throws {
        let payload = Data(Self.samplePayload.prefix(256 * 1024))
        let recordedRanges = RecordedRanges()

        let server = LoopbackHTTPTestServer { req in
            let hasRange = req.headers["range"] != nil
            recordedRanges.append(req.headers["range"])
            let chunkSize = hasRange ? (16 * 1024) : (8 * 1024)
            var chunks: [Data] = []
            var offset = 0
            while offset < payload.count {
                let end = min(offset + chunkSize, payload.count)
                chunks.append(Data(payload[offset..<end]))
                offset = end
            }
            // Server deliberately ignores Range and always returns 200 OK with full payload.
            return LoopbackHTTPTestServer.Response(
                statusCode: 200,
                statusText: "OK",
                headers: [
                    "Content-Type": "application/octet-stream",
                    "Content-Length": "\(payload.count)",
                ],
                bodyChunks: chunks,
                delayBetweenChunksSeconds: hasRange ? 0.0 : 0.10
            )
        }
        try await server.start()
        defer { server.stop() }

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OfflineResume200Fallback-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let cfg = URLSessionConfiguration.ephemeral
        cfg.urlCache = nil
        cfg.timeoutIntervalForRequest = 60
        cfg.timeoutIntervalForResource = 120
        let manager = OfflineManager(
            baseDirectory: tempDir,
            foregroundConfiguration: cfg,
            enableBackgroundSession: false,
            updateSharedPathIndex: false
        )
        defer { manager.shutdownForTesting() }

        let serverCfg = ServerConfig(
            id: UUID(),
            name: "NoRangeServer",
            baseURLString: server.url(for: "/").absoluteString,
            authMode: .guest
        )
        let path = "/docs/norange.bin"
        let obj = OpenListObject(name: "norange.bin", size: Int64(payload.count), isDir: false, modified: Date(), type: 0)
        let id = "\(serverCfg.id.uuidString)|\(path)"

        manager.enqueue(server: serverCfg, path: path, object: obj, remoteURL: server.url(for: "/norange"), token: nil)

        let partURL = tempDir.appendingPathComponent(".part").appendingPathComponent(OfflineManager.partFilename(id: id))
        let deadline1 = Date().addingTimeInterval(25.0)
        while Date() < deadline1 {
            if OfflineManager.fileSize(at: partURL) >= 16 * 1024 { break }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        manager.pauseDownload(id: id)
        manager.resumeDownload(id: id)

        let deadline2 = Date().addingTimeInterval(25.0)
        while Date() < deadline2 {
            if manager.isDownloaded(serverID: serverCfg.id, path: path) { break }
            try await Task.sleep(nanoseconds: 50_000_000)
        }

        let finalURL = try XCTUnwrap(
            manager.localURL(serverID: serverCfg.id, path: path),
            "Expected 200 fallback completion (ranges=\(recordedRanges.values), lastError=\(manager.lastErrorMessage ?? "nil"))"
        )
        XCTAssertEqual(try Data(contentsOf: finalURL), payload, "Must truncate .part when server ignores Range with HTTP 200")
        XCTAssertEqual(recordedRanges.values.count, 2)
    }

    @MainActor
    func testResume416WhenPartAlreadyMatchesTotalCompletesImmediately() async throws {
        let payload = Data(Self.samplePayload.prefix(32 * 1024))
        let recordedRanges = RecordedRanges()
        let server = LoopbackHTTPTestServer { req in
            recordedRanges.append(req.headers["range"])
            if req.headers["range"] == "bytes=\(payload.count)-" {
                return LoopbackHTTPTestServer.Response(
                    statusCode: 416,
                    statusText: "Range Not Satisfiable",
                    headers: [
                        "Content-Range": "bytes */\(payload.count)",
                        "Content-Length": "0",
                    ]
                )
            }
            return LoopbackHTTPTestServer.Response(
                statusCode: 500,
                statusText: "Unexpected",
                headers: ["Content-Length": "0"]
            )
        }
        try await server.start()
        defer { server.stop() }

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OfflineResume416-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let serverCfg = ServerConfig(
            id: UUID(),
            name: "Exact416Server",
            baseURLString: server.url(for: "/").absoluteString,
            authMode: .guest
        )
        let path = "/docs/already_complete.bin"
        let id = "\(serverCfg.id.uuidString)|\(path)"

        // Pre-seed a `.part` file containing 100% of bytes prior to enqueue.
        let partDir = tempDir.appendingPathComponent(".part", isDirectory: true)
        try FileManager.default.createDirectory(at: partDir, withIntermediateDirectories: true)
        let partURL = partDir.appendingPathComponent(OfflineManager.partFilename(id: id))
        try payload.write(to: partURL, options: .atomic)

        let cfg = URLSessionConfiguration.ephemeral
        cfg.urlCache = nil
        cfg.timeoutIntervalForRequest = 60
        cfg.timeoutIntervalForResource = 120
        let manager = OfflineManager(
            baseDirectory: tempDir,
            foregroundConfiguration: cfg,
            enableBackgroundSession: false,
            updateSharedPathIndex: false
        )
        defer { manager.shutdownForTesting() }

        let obj = OpenListObject(name: "already_complete.bin", size: Int64(payload.count), isDir: false, modified: Date(), type: 0)
        manager.enqueue(server: serverCfg, path: path, object: obj, remoteURL: server.url(for: "/file"), token: nil)

        let deadline = Date().addingTimeInterval(20.0)
        while Date() < deadline {
            if manager.isDownloaded(serverID: serverCfg.id, path: path) { break }
            try await Task.sleep(nanoseconds: 50_000_000)
        }

        let finalURL = try XCTUnwrap(
            manager.localURL(serverID: serverCfg.id, path: path),
            "Expected immediate 416 completion (ranges=\(recordedRanges.values), lastError=\(manager.lastErrorMessage ?? "nil"), active=\(manager.activeDownloads.count), partBytes=\(OfflineManager.fileSize(at: partURL)))"
        )
        XCTAssertEqual(try Data(contentsOf: finalURL), payload)
    }
}
