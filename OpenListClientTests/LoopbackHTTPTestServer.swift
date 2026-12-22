import Darwin
import Foundation

/// Minimal localhost-only HTTP/1.1 test server built on POSIX BSD sockets (`127.0.0.1:<ephemeral>`).
/// Avoids iOS Simulator `NWListener` Local Network privacy restrictions in hostless `xctest` bundles
/// while exercising real Apple `CFNetwork` / `URLSession` task delegate state machines.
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

    private let lock = NSLock()
    private let handler: Handler
    private var listenFD: Int32 = -1
    private var stopped = false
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
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else {
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        var yes: Int32 = 1
        _ = setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        _ = setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = in_port_t(0)
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))

        let bindRC = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                Darwin.bind(fd, saPtr, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindRC == 0 else {
            let err = errno
            Darwin.close(fd)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(err))
        }

        var boundAddr = sockaddr_in()
        var boundLen = socklen_t(MemoryLayout<sockaddr_in>.size)
        let nameRC = withUnsafeMutablePointer(to: &boundAddr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                Darwin.getsockname(fd, saPtr, &boundLen)
            }
        }
        guard nameRC == 0 else {
            let err = errno
            Darwin.close(fd)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(err))
        }

        guard Darwin.listen(fd, 64) == 0 else {
            let err = errno
            Darwin.close(fd)
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(err))
        }

        let assignedPort = UInt16(bigEndian: boundAddr.sin_port)
        lock.withLock {
            self.listenFD = fd
            self.stopped = false
        }
        self.port = assignedPort

        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            self?.acceptLoop(listenFD: fd)
        }
    }

    func stop() {
        let fdToClose = lock.withLock { () -> Int32 in
            stopped = true
            let fd = listenFD
            listenFD = -1
            return fd
        }
        if fdToClose >= 0 {
            Darwin.shutdown(fdToClose, SHUT_RDWR)
            Darwin.close(fdToClose)
        }
    }

    private func isStopped() -> Bool {
        lock.withLock { stopped }
    }

    private func acceptLoop(listenFD: Int32) {
        while !isStopped() {
            var pfd = pollfd(fd: listenFD, events: Int16(POLLIN), revents: 0)
            let ready = Darwin.poll(&pfd, 1, 100)
            if ready == 0 {
                continue
            }
            if ready < 0 {
                if errno == EINTR { continue }
                break
            }
            if (pfd.revents & Int16(POLLERR | POLLHUP | POLLNVAL)) != 0 {
                break
            }
            if (pfd.revents & Int16(POLLIN)) == 0 {
                continue
            }

            var clientAddr = sockaddr_in()
            var clientLen = socklen_t(MemoryLayout<sockaddr_in>.size)
            let clientFD = withUnsafeMutablePointer(to: &clientAddr) { ptr in
                ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                    Darwin.accept(listenFD, saPtr, &clientLen)
                }
            }
            if clientFD < 0 {
                if errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK { continue }
                break
            }

            var yes: Int32 = 1
            _ = setsockopt(clientFD, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size))
            var tv = timeval(tv_sec: 10, tv_usec: 0)
            _ = setsockopt(clientFD, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
            _ = setsockopt(clientFD, SOL_SOCKET, SO_SNDTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                self?.handleClient(fd: clientFD)
            }
        }
    }

    private func handleClient(fd: Int32) {
        defer {
            Darwin.shutdown(fd, SHUT_WR)
            Darwin.close(fd)
        }

        var buffer = Data()
        var scratch = [UInt8](repeating: 0, count: 4096)
        let delimiter = Data("\r\n\r\n".utf8)
        while buffer.count < 65536 {
            let n = Darwin.recv(fd, &scratch, scratch.count, 0)
            if n <= 0 {
                return
            }
            buffer.append(contentsOf: scratch[0..<n])
            if buffer.range(of: delimiter) != nil {
                break
            }
        }

        guard let range = buffer.range(of: delimiter) else { return }
        let req = Self.parseRequest(Data(buffer[..<range.lowerBound]))
        let response = handler(req)

        if response.delayBeforeHeadersSeconds > 0 {
            sleepInterruptible(response.delayBeforeHeadersSeconds)
            if isStopped() { return }
        }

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
        guard writeAll(headData, to: fd) else { return }

        for (idx, chunk) in response.bodyChunks.enumerated() {
            if isStopped() { return }
            if idx > 0 && response.delayBetweenChunksSeconds > 0 {
                sleepInterruptible(response.delayBetweenChunksSeconds)
                if isStopped() { return }
            }
            guard writeAll(chunk, to: fd) else { return }
        }
    }

    private func sleepInterruptible(_ seconds: TimeInterval) {
        let deadline = Date().addingTimeInterval(seconds)
        while !isStopped() && Date() < deadline {
            Thread.sleep(forTimeInterval: min(0.05, max(0.005, deadline.timeIntervalSinceNow)))
        }
    }

    private func writeAll(_ data: Data, to fd: Int32) -> Bool {
        data.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return true }
            var sent = 0
            while sent < raw.count {
                let n = Darwin.send(fd, base.advanced(by: sent), raw.count - sent, 0)
                if n <= 0 {
                    if n < 0 && errno == EINTR { continue }
                    return false
                }
                sent += n
            }
            return true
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
}
