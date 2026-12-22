import Foundation
import XCTest

/// Regression suite covering real `CFNetwork` / `URLSession` task delegate lifecycles for
/// `CryptFileSession.fetchBoundedRangeData` (`BoundedRangeFetchDelegate`) and
/// `OpenListAPI.fetchBoundedData` (`OpenListBoundedDataDelegate`).
///
/// Specifically guards against the v1.9.0 SIGABRT crash (`-[NSURLSessionTask setDelegate:]`
/// throwing `NSInvalidArgumentException` when mutating `task.delegate` after resume/completion)
/// as well as continuation double-resume and unbounded download OOMs.
final class URLSessionBoundedFetchTests: XCTestCase {
    private var server: LoopbackHTTPTestServer!
    private var session: URLSession!
    private static let samplePayload: Data = {
        var bytes = [UInt8](repeating: 0, count: 128 * 1024)
        for i in bytes.indices {
            bytes[i] = UInt8((i &* 31 &+ 17) & 0xFF)
        }
        return Data(bytes)
    }()

    override func setUp() async throws {
        try await super.setUp()
        let payload = Self.samplePayload
        server = LoopbackHTTPTestServer { req in
            switch req.path {
            case "/range-ok":
                if let rangeHeader = req.headers["range"],
                   rangeHeader.hasPrefix("bytes=") {
                    let spec = String(rangeHeader.dropFirst("bytes=".count))
                    let parts = spec.split(separator: "-", omittingEmptySubsequences: false)
                    let start = Int(parts.first ?? "0") ?? 0
                    let endReq = (parts.count > 1 && !parts[1].isEmpty) ? (Int(parts[1]) ?? (payload.count - 1)) : (payload.count - 1)
                    let clampedStart = max(0, min(start, payload.count - 1))
                    let clampedEnd = max(clampedStart, min(endReq, payload.count - 1))
                    let slice = Data(payload[clampedStart...clampedEnd])
                    return LoopbackHTTPTestServer.Response(
                        statusCode: 206,
                        statusText: "Partial Content",
                        headers: [
                            "Content-Type": "application/octet-stream",
                            "Content-Range": "bytes \(clampedStart)-\(clampedEnd)/\(payload.count)",
                            "Content-Length": "\(slice.count)",
                        ],
                        body: slice
                    )
                }
                return LoopbackHTTPTestServer.Response(
                    statusCode: 200,
                    statusText: "OK",
                    headers: [
                        "Content-Type": "application/octet-stream",
                        "Content-Length": "\(payload.count)",
                    ],
                    body: payload
                )

            case "/full-200":
                let slice = Data(payload.prefix(32 * 1024))
                return LoopbackHTTPTestServer.Response(
                    statusCode: 200,
                    statusText: "OK",
                    headers: [
                        "Content-Type": "application/octet-stream",
                        "Content-Length": "\(slice.count)",
                    ],
                    body: slice
                )

            case "/oversized-200":
                let chunk = Data(repeating: 0xAB, count: 16 * 1024)
                return LoopbackHTTPTestServer.Response(
                    statusCode: 200,
                    statusText: "OK",
                    headers: [
                        "Content-Type": "application/octet-stream",
                        "Content-Length": "\(10 * 1024 * 1024)",
                    ],
                    bodyChunks: Array(repeating: chunk, count: 16),
                    delayBetweenChunksSeconds: 0.01
                )

            case "/html-200":
                let html = Data("<html><body>Expired signed URL</body></html>".utf8)
                return LoopbackHTTPTestServer.Response(
                    statusCode: 200,
                    statusText: "OK",
                    headers: [
                        "Content-Type": "text/html; charset=utf-8",
                        "Content-Length": "\(html.count)",
                    ],
                    body: html
                )

            case "/unbounded-stream":
                let chunk = Data(repeating: 0x5A, count: 16 * 1024)
                return LoopbackHTTPTestServer.Response(
                    statusCode: 200,
                    statusText: "OK",
                    headers: [
                        "Content-Type": "application/octet-stream",
                    ],
                    bodyChunks: Array(repeating: chunk, count: 16),
                    delayBetweenChunksSeconds: 0.005
                )

            case "/status-404":
                let body = Data("Not Found".utf8)
                return LoopbackHTTPTestServer.Response(
                    statusCode: 404,
                    statusText: "Not Found",
                    headers: [
                        "Content-Type": "text/plain",
                        "Content-Length": "\(body.count)",
                    ],
                    body: body
                )

            case "/slow":
                let body = Data("slow".utf8)
                return LoopbackHTTPTestServer.Response(
                    statusCode: 200,
                    statusText: "OK",
                    headers: [
                        "Content-Type": "application/octet-stream",
                        "Content-Length": "\(body.count)",
                    ],
                    body: body,
                    delayBeforeHeadersSeconds: 5.0
                )

            default:
                return LoopbackHTTPTestServer.Response(statusCode: 404, statusText: "Not Found")
            }
        }
        try await server.start()

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 10
        cfg.timeoutIntervalForResource = 15
        cfg.httpMaximumConnectionsPerHost = 12
        cfg.urlCache = nil
        session = URLSession(configuration: cfg)
    }

    override func tearDown() async throws {
        session?.invalidateAndCancel()
        session = nil
        server?.stop()
        server = nil
        try await super.tearDown()
    }

    func testBoundedRangeFetch206SequentialAndConcurrentCompletesCleanly() async throws {
        // Sequential requests verifying exact 206 byte ranges and clean delegate teardown.
        for i in 0..<8 {
            let start = i * 4096
            let end = start + 8191
            var req = URLRequest(url: server.url(for: "/range-ok"))
            req.setValue("bytes=\(start)-\(end)", forHTTPHeaderField: "Range")

            let (data, resp) = try await CryptFileSession.fetchBoundedRangeData(
                session: session,
                request: req,
                expectedMaxBytes: 64 * 1024,
                rejectFull200: true
            )
            let http = try XCTUnwrap(resp as? HTTPURLResponse)
            XCTAssertEqual(http.statusCode, 206)
            XCTAssertEqual(data, Data(Self.samplePayload[start...end]))
        }

        // Concurrent burst mirroring subdirectory thumbnail peeking (12 parallel range tasks).
        let activeSession = session!
        let endpoint = server.url(for: "/range-ok")
        let expected = Self.samplePayload

        try await withThrowingTaskGroup(of: Void.self) { group in
            for idx in 0..<12 {
                group.addTask {
                    let start = (idx * 2048) % (expected.count - 4096)
                    let end = start + 4095
                    var req = URLRequest(url: endpoint)
                    req.setValue("bytes=\(start)-\(end)", forHTTPHeaderField: "Range")
                    let (data, resp) = try await CryptFileSession.fetchBoundedRangeData(
                        session: activeSession,
                        request: req,
                        expectedMaxBytes: 64 * 1024,
                        rejectFull200: true
                    )
                    let http = try XCTUnwrap(resp as? HTTPURLResponse)
                    XCTAssertEqual(http.statusCode, 206)
                    XCTAssertEqual(data, Data(expected[start...end]))
                }
            }
            try await group.waitForAll()
        }
    }

    func testBoundedRangeFetchRejectsFull200WhenStrict() async {
        let req = URLRequest(url: server.url(for: "/full-200"))
        do {
            _ = try await CryptFileSession.fetchBoundedRangeData(
                session: session,
                request: req,
                expectedMaxBytes: 64 * 1024,
                rejectFull200: true
            )
            XCTFail("Expected CryptProxy error when upstream ignores Range with 200 OK")
        } catch {
            let nsErr = error as NSError
            XCTAssertEqual(nsErr.domain, "CryptProxy")
            XCTAssertEqual(nsErr.code, 6)
        }
    }

    func testBoundedRangeFetchRejectsOversized200OnHeaders() async {
        let req = URLRequest(url: server.url(for: "/oversized-200"))
        do {
            _ = try await CryptFileSession.fetchBoundedRangeData(
                session: session,
                request: req,
                expectedMaxBytes: 128 * 1024,
                rejectFull200: false
            )
            XCTFail("Expected CryptProxy error when 200 Content-Length exceeds hardLimit")
        } catch {
            let nsErr = error as NSError
            XCTAssertEqual(nsErr.domain, "CryptProxy")
            XCTAssertEqual(nsErr.code, 6)
        }
    }

    func testBoundedRangeFetchReturnsEmptyBodyOnHTML200ErrorPage() async throws {
        let req = URLRequest(url: server.url(for: "/html-200"))
        let (data, resp) = try await CryptFileSession.fetchBoundedRangeData(
            session: session,
            request: req,
            expectedMaxBytes: 64 * 1024,
            rejectFull200: false
        )
        let http = try XCTUnwrap(resp as? HTTPURLResponse)
        XCTAssertEqual(http.statusCode, 200)
        XCTAssertTrue(data.isEmpty, "HTML error pages on 200 OK must not be buffered")
    }

    func testBoundedRangeFetchCapsUnboundedStreamAtHardLimit() async throws {
        let req = URLRequest(url: server.url(for: "/unbounded-stream"))
        let (data, resp) = try await CryptFileSession.fetchBoundedRangeData(
            session: session,
            request: req,
            expectedMaxBytes: 64 * 1024,
            rejectFull200: false
        )
        let http = try XCTUnwrap(resp as? HTTPURLResponse)
        XCTAssertEqual(http.statusCode, 200)
        XCTAssertEqual(data.count, 64 * 1024)
    }

    func testBoundedRangeFetchReturnsEmptyBodyOnNon2xx() async throws {
        let req = URLRequest(url: server.url(for: "/status-404"))
        let (data, resp) = try await CryptFileSession.fetchBoundedRangeData(
            session: session,
            request: req,
            expectedMaxBytes: 64 * 1024,
            rejectFull200: false
        )
        let http = try XCTUnwrap(resp as? HTTPURLResponse)
        XCTAssertEqual(http.statusCode, 404)
        XCTAssertTrue(data.isEmpty)
    }

    func testBoundedRangeFetchMidFlightAndPreCancellation() async {
        let activeSession = session!
        let slowURL = server.url(for: "/slow")

        // Mid-flight cancellation
        let task = Task {
            let req = URLRequest(url: slowURL)
            return try await CryptFileSession.fetchBoundedRangeData(
                session: activeSession,
                request: req,
                expectedMaxBytes: 64 * 1024,
                rejectFull200: false
            )
        }
        try? await Task.sleep(nanoseconds: 120_000_000)
        task.cancel()

        do {
            _ = try await task.value
            XCTFail("Expected CancellationError on mid-flight task cancel")
        } catch is CancellationError {
            // Expected
        } catch {
            XCTFail("Unexpected error type on cancel: \(error)")
        }

        // Pre-cancelled Task
        let preCancelled = Task {
            try? await Task.sleep(nanoseconds: 50_000_000)
            let req = URLRequest(url: slowURL)
            return try await CryptFileSession.fetchBoundedRangeData(
                session: activeSession,
                request: req,
                expectedMaxBytes: 64 * 1024,
                rejectFull200: false
            )
        }
        preCancelled.cancel()

        do {
            _ = try await preCancelled.value
            XCTFail("Expected CancellationError on pre-cancelled task")
        } catch is CancellationError {
            // Expected
        } catch {
            XCTFail("Unexpected error type on pre-cancel: \(error)")
        }
    }

    func testOpenListAPIFetchBoundedDataCapsAndCancelsCleanly() async throws {
        // 1. Normal bounded fetch under limit
        let fullReq = URLRequest(url: server.url(for: "/full-200"))
        let (fullData, fullResp, fullHitLimit) = try await OpenListAPI.fetchBoundedData(
            session: session,
            request: fullReq,
            maxBytes: 64 * 1024
        )
        XCTAssertEqual((fullResp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertEqual(fullData.count, 32 * 1024)
        XCTAssertFalse(fullHitLimit)

        // 2. Truncated stream hitting exact byte cap
        let streamReq = URLRequest(url: server.url(for: "/unbounded-stream"))
        let (cappedData, cappedResp, cappedHitLimit) = try await OpenListAPI.fetchBoundedData(
            session: session,
            request: streamReq,
            maxBytes: 32 * 1024
        )
        XCTAssertEqual((cappedResp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertEqual(cappedData.count, 32 * 1024)
        XCTAssertTrue(cappedHitLimit)

        // 3. Rejected HTTP status returns empty data without buffering
        let errReq = URLRequest(url: server.url(for: "/status-404"))
        let (errData, errResp, errHitLimit) = try await OpenListAPI.fetchBoundedData(
            session: session,
            request: errReq,
            maxBytes: 32 * 1024
        )
        XCTAssertEqual((errResp as? HTTPURLResponse)?.statusCode, 404)
        XCTAssertTrue(errData.isEmpty)
        XCTAssertFalse(errHitLimit)

        // 4. Mid-flight cancellation
        let activeSession = session!
        let slowURL = server.url(for: "/slow")
        let slowTask = Task {
            try await OpenListAPI.fetchBoundedData(
                session: activeSession,
                request: URLRequest(url: slowURL),
                maxBytes: 32 * 1024
            )
        }
        try? await Task.sleep(nanoseconds: 120_000_000)
        slowTask.cancel()
        do {
            _ = try await slowTask.value
            XCTFail("Expected CancellationError")
        } catch is CancellationError {
            // Expected
        }
    }
}
