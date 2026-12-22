import Foundation
import Network

/// Minimal localhost-only HTTP/1.1 test server built on `Network.framework` (`127.0.0.1:<ephemeral>`).
/// Exercises real Apple `CFNetwork` / `URLSession` task state machines instead of `URLProtocol` mocks.
final class LoopbackHTTPTestServer: @unchecked Sendable {
    struct Request {
        let method: String
        let path: String
        let headers: [String: String]
    }

    struct Response {
        let statusCode: Int
        let statusText: String
        let headers: [String: String]
        let bodyChunks: [Data]
        let delayBeforeHeadersSeconds: TimeInterval
        let delayBetweenChunksSeconds: TimeInterval

        init(
            statusCode: Int = 200,
            statusText: String = "OK",
            headers: [String: String] = [:],
            body: Data = Data(),
            delayBeforeHeadersSeconds: TimeInterval = 0
        ) {
            self.statusCode = statusCode
            self.statusText = statusText
            self.headers = headers
            self.bodyChunks = body.isEmpty ? [] : [body]
            self.delayBeforeHeadersSeconds = delayBeforeHeadersSeconds
            self.delayBetweenChunksSeconds = 0
        }

        init(
            statusCode: Int = 200,
            statusText: String = "OK",
            headers: [String: String] = [:],
            bodyChunks: [Data],
            delayBeforeHeadersSeconds: TimeInterval = 0,
            delayBetweenChunksSeconds: TimeInterval = 0
        ) {
            self.statusCode = statusCode
            self.statusText = statusText
            self.headers = headers
            self.bodyChunks = bodyChunks
            self.delayBeforeHeadersSeconds = delayBeforeHeadersSeconds
            self.delayBetweenChunksSeconds = delayBetweenChunksSeconds
        }
    }

    typealias Handler = @Sendable (Request) -> Response

    private let queue = DispatchQueue(label: "com.openlistclient.tests.loopback", qos: .userInitiated)
    private let lock = NSLock()
    private let handler: Handler
    private var listener: NWListener?
    private var activeConnections: [UUID: NWConnection] = [:]
    private(set) var port: UInt16 = 0

    init(handler: @escaping Handler) {
        self.handler = handler
    }

    deinit {
        stop()
    }

    var baseURL: URL {
        URL(string: "http://127.0.0.1:\(port)")!
    }

    func url(for path: String) -> URL {
        let normalized = path.hasPrefix("/") ? path : "/" + path
        return URL(string: "http://127.0.0.1:\(port)\(normalized)")!
    }

    func start() async throws {
        let params = NWParameters.tcp
        params.acceptLocalOnly = true
        let nwListener = try NWListener(using: params, on: .any)
        setListener(nwListener)

        let boundPort: UInt16 = try await withCheckedThrowingContinuation { continuation in
            let resumedLock = NSLock()
            var didResume = false
            func finish(_ result: Result<UInt16, Error>) {
                let shouldResume = resumedLock.withLock { () -> Bool in
                    guard !didResume else { return false }
                    didResume = true
                    return true
                }
                if shouldResume {
                    continuation.resume(with: result)
                }
            }

            nwListener.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    if let assigned = nwListener.port?.rawValue, assigned > 0 {
                        finish(.success(assigned))
                    } else {
                        finish(.failure(URLError(.cannotOpenFile)))
                    }
                case .failed(let err):
                    finish(.failure(err))
                case .cancelled:
                    finish(.failure(CancellationError()))
                default:
                    break
                }
            }

            nwListener.newConnectionHandler = { [weak self] conn in
                self?.handleNewConnection(conn)
            }
            nwListener.start(queue: queue)
        }
        port = boundPort
    }

    func stop() {
        let (listenerToCancel, connsToCancel) = lock.withLock { () -> (NWListener?, [NWConnection]) in
            let l = listener
            listener = nil
            let c = Array(activeConnections.values)
            activeConnections.removeAll()
            return (l, c)
        }
        listenerToCancel?.cancel()
        for conn in connsToCancel {
            conn.cancel()
        }
    }

    private func setListener(_ newListener: NWListener) {
        lock.withLock {
            listener = newListener
        }
    }

    private func handleNewConnection(_ conn: NWConnection) {
        let id = UUID()
        lock.withLock {
            activeConnections[id] = conn
        }
        conn.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled:
                self?.removeConnection(id)
            default:
                break
            }
        }
        conn.start(queue: queue)
        receiveRequest(on: conn, id: id, accumulated: Data())
    }

    private func removeConnection(_ id: UUID) {
        lock.withLock {
            _ = activeConnections.removeValue(forKey: id)
        }
    }

    private func receiveRequest(on conn: NWConnection, id: UUID, accumulated: Data) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 16384) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if error != nil {
                conn.cancel()
                self.removeConnection(id)
                return
            }
            var buffer = accumulated
            if let data, !data.isEmpty {
                buffer.append(data)
            }
            let delimiter = Data("\r\n\r\n".utf8)
            if let range = buffer.range(of: delimiter) {
                let headerData = buffer[..<range.lowerBound]
                let req = Self.parseRequest(headerData)
                let response = self.handler(req)
                self.sendResponse(response, on: conn, id: id)
                return
            }
            if isComplete || buffer.count > 65536 {
                conn.cancel()
                self.removeConnection(id)
                return
            }
            self.receiveRequest(on: conn, id: id, accumulated: buffer)
        }
    }

    private static func parseRequest(_ data: Data) -> Request {
        let text = String(decoding: data, as: UTF8.self)
        let lines = text.components(separatedBy: "\r\n")
        let requestLine = lines.first?.split(separator: " ", omittingEmptySubsequences: true) ?? []
        let method = requestLine.count > 0 ? String(requestLine[0]) : "GET"
        let path = requestLine.count > 1 ? String(requestLine[1]) : "/"
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            if let colon = line.firstIndex(of: ":") {
                let key = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
                let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                headers[key] = value
            }
        }
        return Request(method: method, path: path, headers: headers)
    }

    private func sendResponse(_ response: Response, on conn: NWConnection, id: UUID) {
        let emit: () -> Void = { [weak self] in
            guard let self else { return }
            var headerLines = ["HTTP/1.1 \(response.statusCode) \(response.statusText)"]
            var hasConnection = false
            for (k, v) in response.headers {
                if k.lowercased() == "connection" { hasConnection = true }
                headerLines.append("\(k): \(v)")
            }
            if !hasConnection {
                headerLines.append("Connection: close")
            }
            headerLines.append("")
            headerLines.append("")
            let headData = Data(headerLines.joined(separator: "\r\n").utf8)

            conn.send(content: headData, completion: .contentProcessed { [weak self] err in
                guard let self else { return }
                if err != nil {
                    conn.cancel()
                    self.removeConnection(id)
                    return
                }
                self.sendChunks(
                    response.bodyChunks,
                    index: 0,
                    delay: response.delayBetweenChunksSeconds,
                    on: conn,
                    id: id
                )
            })
        }

        if response.delayBeforeHeadersSeconds > 0 {
            queue.asyncAfter(deadline: .now() + response.delayBeforeHeadersSeconds, execute: emit)
        } else {
            emit()
        }
    }

    private func sendChunks(
        _ chunks: [Data],
        index: Int,
        delay: TimeInterval,
        on conn: NWConnection,
        id: UUID
    ) {
        guard index < chunks.count else {
            conn.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { [weak self] _ in
                conn.cancel()
                self?.removeConnection(id)
            })
            return
        }

        let sendOne: () -> Void = { [weak self] in
            guard let self else { return }
            conn.send(content: chunks[index], completion: .contentProcessed { [weak self] err in
                guard let self else { return }
                if err != nil {
                    conn.cancel()
                    self.removeConnection(id)
                    return
                }
                self.sendChunks(chunks, index: index + 1, delay: delay, on: conn, id: id)
            })
        }

        if delay > 0 && index > 0 {
            queue.asyncAfter(deadline: .now() + delay, execute: sendOne)
        } else {
            sendOne()
        }
    }
}
