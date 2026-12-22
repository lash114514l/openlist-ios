import Foundation

struct LocalSubtitleCue: Identifiable, Equatable {
    let id: Int
    let start: Double
    let end: Double
    let text: String
    let prefixMaxEnd: Double

    init(id: Int, start: Double, end: Double, text: String, prefixMaxEnd: Double? = nil) {
        self.id = id
        self.start = start
        self.end = end
        self.text = text
        self.prefixMaxEnd = prefixMaxEnd ?? end
    }
}

enum SubtitleParser {
    static func parse(data: Data) -> [LocalSubtitleCue] {
        guard let raw = decodeText(data) else { return [] }
        let normalized = raw
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: "\u{FEFF}", with: "")

        let allLines = normalized.components(separatedBy: "\n")
        var rawCues: [(id: Int, start: Double, end: Double, text: String)] = []
        var nextID = 0
        var currentStart: Double?
        var currentEnd: Double?
        var currentTextLines: [String] = []
        var skippingMetadataBlock = false

        func flushCurrentCue() {
            guard let start = currentStart, let end = currentEnd else {
                currentTextLines.removeAll()
                return
            }
            let textLines = currentTextLines
                .map { stripTags($0) }
                .filter { !$0.isEmpty }
            if !textLines.isEmpty {
                rawCues.append((id: nextID, start: start, end: end, text: textLines.joined(separator: "\n")))
                nextID += 1
            }
            currentStart = nil
            currentEnd = nil
            currentTextLines.removeAll()
        }

        for line in allLines {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty {
                skippingMetadataBlock = false
                flushCurrentCue()
                continue
            }
            if skippingMetadataBlock {
                continue
            }
            let upper = trimmed.uppercased()
            if currentStart == nil && (upper.hasPrefix("WEBVTT") || upper.hasPrefix("NOTE") || upper.hasPrefix("STYLE") || upper.hasPrefix("REGION")) {
                skippingMetadataBlock = true
                continue
            }
            if trimmed.contains("-->"), let (start, end) = parseTimeRange(trimmed) {
                // Handle SRT cues missing a blank-line separator by stripping trailing numeric sequence index.
                if currentStart != nil,
                   let last = currentTextLines.last,
                   !last.isEmpty,
                   last.allSatisfy({ $0.isASCII && $0.isNumber }) {
                    currentTextLines.removeLast()
                }
                flushCurrentCue()
                currentStart = start
                currentEnd = end
                continue
            }
            if currentStart != nil {
                currentTextLines.append(trimmed)
            }
        }
        flushCurrentCue()

        let sorted = rawCues.sorted { $0.start < $1.start }
        var runningMaxEnd: Double = -.infinity
        return sorted.map { item in
            runningMaxEnd = max(runningMaxEnd, item.end)
            return LocalSubtitleCue(
                id: item.id,
                start: item.start,
                end: item.end,
                text: item.text,
                prefixMaxEnd: runningMaxEnd
            )
        }
    }

    static func activeCue(in cues: [LocalSubtitleCue], at time: Double) -> String? {
        guard !cues.isEmpty else { return nil }
        // Binary search to first cue whose start > time, then scan backwards using prefixMaxEnd.
        var low = 0
        var high = cues.count
        while low < high {
            let mid = (low + high) / 2
            if cues[mid].start <= time {
                low = mid + 1
            } else {
                high = mid
            }
        }
        guard low > 0 else { return nil }
        var matches: [String] = []
        var idx = low - 1
        while idx >= 0 {
            let cue = cues[idx]
            if cue.prefixMaxEnd < time {
                break
            }
            if cue.start <= time && time <= cue.end {
                matches.append(cue.text)
            }
            idx -= 1
        }
        guard !matches.isEmpty else { return nil }
        return matches.reversed().joined(separator: "\n")
    }

    private static func decodeText(_ data: Data) -> String? {
        TextEncodingDetector.decode(data)?.text
    }

    private static func parseTimeRange(_ line: String) -> (Double, Double)? {
        let timeParts = line.components(separatedBy: "-->")
        guard timeParts.count == 2 else { return nil }
        let startStr = timeParts[0].trimmingCharacters(in: .whitespaces)
        let endPart = timeParts[1]
            .trimmingCharacters(in: .whitespaces)
            .components(separatedBy: .whitespaces)
            .first(where: { !$0.isEmpty }) ?? ""
        guard let start = parseTimestamp(startStr),
              let end = parseTimestamp(endPart),
              end > start else {
            return nil
        }
        return (start, end)
    }

    private static func parseTimestamp(_ raw: String) -> Double? {
        let cleaned = raw.replacingOccurrences(of: ",", with: ".").trimmingCharacters(in: .whitespaces)
        let parts = cleaned.split(separator: ":").map(String.init)
        guard parts.count == 2 || parts.count == 3 else { return nil }
        if parts.count == 3 {
            guard let h = Double(parts[0]), let m = Double(parts[1]), let s = Double(parts[2]) else { return nil }
            return h * 3600 + m * 60 + s
        } else {
            guard let m = Double(parts[0]), let s = Double(parts[1]) else { return nil }
            return m * 60 + s
        }
    }

    private static func stripTags(_ input: String) -> String {
        var result = input.replacingOccurrences(
            of: #"<[^>]+>"#,
            with: "",
            options: .regularExpression
        )
        result = result.replacingOccurrences(
            of: #"\{\\[^}]*\}"#,
            with: "",
            options: .regularExpression
        )
        result = result
            .replacingOccurrences(of: "&nbsp;", with: " ")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&apos;", with: "'")
            .replacingOccurrences(of: "&amp;", with: "&")
        return result.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
