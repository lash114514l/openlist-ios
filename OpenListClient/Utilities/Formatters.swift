import Foundation

enum Formatters {
    private static let formatterLock = NSLock()

    private static let sharedByteCountFormatter: ByteCountFormatter = {
        let formatter = ByteCountFormatter()
        formatter.allowedUnits = [.useBytes, .useKB, .useMB, .useGB, .useTB]
        formatter.countStyle = .file
        return formatter
    }()

    static func byteCount(_ bytes: Int64) -> String {
        guard bytes > 0 else { return "0 B" }
        formatterLock.lock()
        defer { formatterLock.unlock() }
        return sharedByteCountFormatter.string(fromByteCount: bytes)
    }

    static func duration(_ seconds: Double) -> String {
        guard seconds.isFinite && seconds >= 0 && seconds < Double(Int.max) else { return "00:00" }
        let total = Int(seconds.rounded(.down))
        let h = total / 3600
        let m = (total % 3600) / 60
        let s = total % 60
        if h > 0 {
            return String(format: "%d:%02d:%02d", h, m, s)
        }
        return String(format: "%02d:%02d", m, s)
    }

    private static let displayDateFormatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "zh_CN")
        df.dateFormat = "yyyy-MM-dd HH:mm"
        return df
    }()

    private static let shortDateFormatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "zh_CN")
        df.dateFormat = "MM-dd"
        return df
    }()

    static func date(_ date: Date) -> String {
        guard date > Date.distantPast else { return "—" }
        formatterLock.lock()
        defer { formatterLock.unlock() }
        return displayDateFormatter.string(from: date)
    }

    static func shortDate(_ date: Date) -> String {
        guard date > Date.distantPast else { return "" }
        formatterLock.lock()
        defer { formatterLock.unlock() }
        return shortDateFormatter.string(from: date)
    }

    private static let isoWithFractional: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    private static let isoStandard: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func parseOpenListDate(_ raw: String) -> Date {
        guard !raw.isEmpty else { return .distantPast }
        formatterLock.lock()
        defer { formatterLock.unlock() }
        if let d = isoWithFractional.date(from: raw) { return d }
        if let d = isoStandard.date(from: raw) { return d }
        // Handle Go timestamps with >3 fractional digits (nanoseconds)
        if let dot = raw.firstIndex(of: ".") {
            let suffix = raw[raw.index(after: dot)...]
            let tzIndex = suffix.firstIndex(where: { $0 == "Z" || $0 == "+" || $0 == "-" })
            if let tzIndex {
                let frac = suffix[..<tzIndex]
                if frac.count > 3 {
                    let trimmed = String(raw[..<dot]) + "." + frac.prefix(3) + suffix[tzIndex...]
                    if let d = isoWithFractional.date(from: trimmed) { return d }
                }
            }
        }
        return .distantPast
    }
}
