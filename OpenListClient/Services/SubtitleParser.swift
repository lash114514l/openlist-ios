import Foundation

struct LocalSubtitleCue: Identifiable, Equatable {
    let id: Int
    let start: Double
    let end: Double
    let text: String
}

enum SubtitleParser {
    static func parse(data: Data) -> [LocalSubtitleCue] {
        guard let raw = decodeText(data) else { return [] }
        let normalized = raw
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: "\u{FEFF}", with: "")

        let blocks = normalized.components(separatedBy: "\n\n")
        var cues: [LocalSubtitleCue] = []
        var nextID = 0

        for block in blocks {
            let lines = block
                .split(separator: "\n", omittingEmptySubsequences: false)
                .map { String($0).trimmingCharacters(in: .whitespaces) }
                .filter { !$0.isEmpty }
            guard !lines.isEmpty else { continue }
            if lines[0].uppercased().hasPrefix("WEBVTT") || lines[0].uppercased().hasPrefix("NOTE") {
                continue
            }

            guard let timeLineIndex = lines.firstIndex(where: { $0.contains("-->") }) else { continue }
            let timeParts = lines[timeLineIndex].components(separatedBy: "-->")
            guard timeParts.count == 2 else { continue }

            let startStr = timeParts[0].trimmingCharacters(in: .whitespaces)
            let endPart = timeParts[1]
                .trimmingCharacters(in: .whitespaces)
                .split(separator: " ")
                .first
                .map(String.init) ?? ""

            guard let start = parseTimestamp(startStr),
                  let end = parseTimestamp(endPart),
                  end > start else {
                continue
            }

            let textLines = lines[(timeLineIndex + 1)...]
                .map { stripTags($0) }
                .filter { !$0.isEmpty }
            guard !textLines.isEmpty else { continue }

            cues.append(LocalSubtitleCue(
                id: nextID,
                start: start,
                end: end,
                text: textLines.joined(separator: "\n")
            ))
            nextID += 1
        }

        return cues.sorted { $0.start < $1.start }
    }

    static func activeCue(in cues: [LocalSubtitleCue], at time: Double) -> String? {
        guard !cues.isEmpty else { return nil }
        var low = 0
        var high = cues.count - 1
        while low <= high {
            let mid = (low + high) / 2
            let cue = cues[mid]
            if time < cue.start {
                high = mid - 1
            } else if time > cue.end {
                low = mid + 1
            } else {
                return cue.text
            }
        }
        return nil
    }

    private static func decodeText(_ data: Data) -> String? {
        TextEncodingDetector.decode(data)?.text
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
        return result.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
