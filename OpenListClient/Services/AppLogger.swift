import Foundation
import OSLog

enum AppLogLevel: String, CaseIterable, Identifiable, Codable {
    case debug = "DEBUG"
    case info = "INFO"
    case warn = "WARN"
    case error = "ERROR"

    var id: String { rawValue }
}

struct AppLogEntry: Identifiable, Codable, Equatable {
    let id: UUID
    let timestamp: Date
    let level: AppLogLevel
    let category: String
    let message: String

    var formattedLine: String {
        "[\(AppLogger.formatTimestamp(timestamp))] [\(level.rawValue)] [\(category)] \(message)"
    }
}

/// Thread-safe, zero-dependency structured logger writing to OSLog, an in-memory ring buffer,
/// and a rolling file in Caches/OpenListLogs/app.log so real-device issues can be inspected in-app.
final class AppLogger: @unchecked Sendable {
    static let shared = AppLogger()

    static let didUpdateNotification = Notification.Name("com.openlistclient.applogger.updated")

    private let lock = NSLock()
    private let ioQueue = DispatchQueue(label: "com.openlistclient.logger", qos: .utility)
    private let subsystem = "com.openlistclient.app"
    private let maxEntries = 500
    private let maxFileBytes: UInt64 = 512 * 1024
    private var entries: [AppLogEntry] = []
    private var osLoggers: [String: Logger] = [:]
    private var updateNotificationScheduled = false
    private let logFileURL: URL

    private static let formatterLock = NSLock()
    private static let timestampFormatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.dateFormat = "HH:mm:ss.SSS"
        return df
    }()

    private static let sensitiveQueryKeys: Set<String> = [
        "sign", "pass", "password", "token", "authorization",
        "access_token", "x-amz-signature", "x-amz-security-token",
        "x-oss-signature", "sig", "signature", "apikey", "api_key",
        "auth_key", "secret", "pwd"
    ]

    private init() {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first!
        let dir = caches.appendingPathComponent("OpenListLogs", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        logFileURL = dir.appendingPathComponent("app.log")
    }

    static func formatTimestamp(_ date: Date) -> String {
        formatterLock.lock()
        defer { formatterLock.unlock() }
        return timestampFormatter.string(from: date)
    }

    /// Strips sensitive credentials (HTTP basic password & query secrets) before logging URLs.
    static func safeURLString(_ url: URL) -> String {
        guard var comps = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            return url.host ?? url.lastPathComponent
        }
        if comps.password != nil {
            comps.password = "***"
        }
        if let items = comps.queryItems, !items.isEmpty {
            comps.queryItems = items.map { item in
                let lower = item.name.lowercased()
                if sensitiveQueryKeys.contains(lower) {
                    return URLQueryItem(name: item.name, value: "***")
                }
                return item
            }
        }
        return comps.string ?? (url.host ?? url.lastPathComponent)
    }

    func debug(_ category: String, _ message: String) {
        record(level: .debug, category: category, message: message)
    }

    func info(_ category: String, _ message: String) {
        record(level: .info, category: category, message: message)
    }

    func warn(_ category: String, _ message: String) {
        record(level: .warn, category: category, message: message)
    }

    func error(_ category: String, _ message: String) {
        record(level: .error, category: category, message: message)
    }

    func snapshot() -> [AppLogEntry] {
        lock.lock()
        defer { lock.unlock() }
        return entries
    }

    func exportText() -> String {
        let list = snapshot()
        let header = "OpenList iOS Logs (\(list.count) entries)\n"
        return header + list.map(\.formattedLine).joined(separator: "\n")
    }

    func fileURLForShare() -> URL? {
        let fm = FileManager.default
        return fm.fileExists(atPath: logFileURL.path) ? logFileURL : nil
    }

    func clear() {
        lock.lock()
        entries.removeAll()
        updateNotificationScheduled = false
        lock.unlock()
        ioQueue.async { [logFileURL] in
            try? FileManager.default.removeItem(at: logFileURL)
        }
        DispatchQueue.main.async {
            NotificationCenter.default.post(name: Self.didUpdateNotification, object: nil)
        }
    }

    private func record(level: AppLogLevel, category: String, message: String) {
        let entry = AppLogEntry(id: UUID(), timestamp: Date(), level: level, category: category, message: message)
        let osLog: Logger
        let shouldScheduleNotification: Bool
        lock.lock()
        entries.append(entry)
        if entries.count > maxEntries {
            entries.removeFirst(entries.count - maxEntries)
        }
        if let cached = osLoggers[category] {
            osLog = cached
        } else {
            let created = Logger(subsystem: subsystem, category: category)
            osLoggers[category] = created
            osLog = created
        }
        if !updateNotificationScheduled {
            updateNotificationScheduled = true
            shouldScheduleNotification = true
        } else {
            shouldScheduleNotification = false
        }
        lock.unlock()

        switch level {
        case .debug: osLog.debug("\(message, privacy: .public)")
        case .info: osLog.info("\(message, privacy: .public)")
        case .warn: osLog.warning("\(message, privacy: .public)")
        case .error: osLog.error("\(message, privacy: .public)")
        }

        let line = entry.formattedLine + "\n"
        ioQueue.async { [logFileURL, maxFileBytes] in
            let fm = FileManager.default
            if !fm.fileExists(atPath: logFileURL.path) {
                try? Data(line.utf8).write(to: logFileURL, options: .atomic)
                return
            }
            if let attrs = try? fm.attributesOfItem(atPath: logFileURL.path),
               let size = attrs[.size] as? UInt64,
               size > maxFileBytes,
               let existing = try? Data(contentsOf: logFileURL) {
                let tail = existing.suffix(Int(maxFileBytes / 2))
                var combined = Data(tail)
                combined.append(Data(line.utf8))
                try? combined.write(to: logFileURL, options: .atomic)
                return
            }
            if let handle = try? FileHandle(forWritingTo: logFileURL) {
                defer { try? handle.close() }
                _ = try? handle.seekToEnd()
                try? handle.write(contentsOf: Data(line.utf8))
            }
        }

        if shouldScheduleNotification {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self] in
                guard let self else { return }
                self.lock.lock()
                self.updateNotificationScheduled = false
                self.lock.unlock()
                NotificationCenter.default.post(name: Self.didUpdateNotification, object: nil)
            }
        }
    }
}
