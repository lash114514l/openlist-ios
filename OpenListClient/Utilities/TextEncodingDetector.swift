import Foundation

enum TextEncodingDetector {
    static func decode(_ data: Data, isTruncated: Bool = false) -> (text: String, encodingName: String)? {
        // UTF-32 BOM must be checked before UTF-16 BOM (UTF-32 LE starts with FF FE 00 00).
        if data.starts(with: [0xFF, 0xFE, 0x00, 0x00]) {
            let payload = isTruncated ? trimTrailingIncompleteUTF32(Data(data.dropFirst(4))) : Data(data.dropFirst(4))
            if let s = String(data: payload, encoding: .utf32LittleEndian) {
                return (s, "UTF-32 LE")
            }
        }
        if data.starts(with: [0x00, 0x00, 0xFE, 0xFF]) {
            let payload = isTruncated ? trimTrailingIncompleteUTF32(Data(data.dropFirst(4))) : Data(data.dropFirst(4))
            if let s = String(data: payload, encoding: .utf32BigEndian) {
                return (s, "UTF-32 BE")
            }
        }
        // UTF-8 BOM
        if data.starts(with: [0xEF, 0xBB, 0xBF]) {
            let rawPayload = Data(data.dropFirst(3))
            let payload = isTruncated ? trimTrailingIncompleteUTF8(rawPayload) : rawPayload
            if let s = String(data: payload, encoding: .utf8) {
                return (s, "UTF-8 BOM")
            }
        }
        // UTF-16 BOM
        if data.starts(with: [0xFF, 0xFE]) {
            let rawPayload = Data(data.dropFirst(2))
            let payload = isTruncated ? trimTrailingIncompleteUTF16(rawPayload, littleEndian: true) : rawPayload
            if let s = String(data: payload, encoding: .utf16LittleEndian) {
                return (s, "UTF-16 LE")
            }
        }
        if data.starts(with: [0xFE, 0xFF]) {
            let rawPayload = Data(data.dropFirst(2))
            let payload = isTruncated ? trimTrailingIncompleteUTF16(rawPayload, littleEndian: false) : rawPayload
            if let s = String(data: payload, encoding: .utf16BigEndian) {
                return (s, "UTF-16 BE")
            }
        }

        // Reject binary payloads before heuristic decoding or ISO-8859-1 fallback.
        if looksBinary(data) {
            return nil
        }

        let utf8Candidate = isTruncated ? trimTrailingIncompleteUTF8(data) : data
        if let s = String(data: utf8Candidate, encoding: .utf8) {
            return (s, "UTF-8")
        }

        let gb18030 = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)
            )
        )
        if let s = String(data: data, encoding: gb18030) {
            return (s, "GB18030")
        }
        if isTruncated {
            let maxTrim = min(3, data.count)
            for trim in 1...max(1, maxTrim) where trim <= data.count {
                if let s = String(data: data.dropLast(trim), encoding: gb18030) {
                    return (s, "GB18030")
                }
            }
        }

        if let s = String(data: data, encoding: .isoLatin1) {
            return (s, "ISO-8859-1")
        }
        return nil
    }

    private static func looksBinary(_ data: Data) -> Bool {
        let sampleCount = min(data.count, 8192)
        guard sampleCount > 0 else { return false }
        var suspiciousControls = 0
        for i in 0..<sampleCount {
            let b = data[data.startIndex.advanced(by: i)]
            if b == 0x00 {
                return true
            }
            if b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C && b != 0x0B && b != 0x1B {
                suspiciousControls += 1
            }
        }
        return Double(suspiciousControls) / Double(sampleCount) > 0.05
    }

    private static func trimTrailingIncompleteUTF8(_ data: Data) -> Data {
        guard !data.isEmpty else { return data }
        let count = data.count
        var contCount = 0
        while contCount < min(3, count) {
            let b = data[data.startIndex.advanced(by: count - 1 - contCount)]
            if (b & 0xC0) == 0x80 {
                contCount += 1
            } else {
                break
            }
        }
        let leadIndex = count - 1 - contCount
        guard leadIndex >= 0 else {
            return data.dropLast(contCount)
        }
        let lead = data[data.startIndex.advanced(by: leadIndex)]
        let expectedLength: Int
        if lead < 0x80 {
            expectedLength = 1
        } else if (lead & 0xE0) == 0xC0 {
            expectedLength = 2
        } else if (lead & 0xF0) == 0xE0 {
            expectedLength = 3
        } else if (lead & 0xF8) == 0xF0 {
            expectedLength = 4
        } else {
            return contCount > 0 ? Data(data.dropLast(contCount)) : data
        }
        let actualLength = contCount + 1
        if actualLength < expectedLength {
            return Data(data.dropLast(actualLength))
        }
        return data
    }

    private static func trimTrailingIncompleteUTF16(_ data: Data, littleEndian: Bool) -> Data {
        var trimmed = data
        if trimmed.count % 2 == 1 {
            trimmed = Data(trimmed.dropLast(1))
        }
        if trimmed.count >= 2 {
            let b0 = trimmed[trimmed.startIndex.advanced(by: trimmed.count - 2)]
            let b1 = trimmed[trimmed.startIndex.advanced(by: trimmed.count - 1)]
            let unit: UInt16 = littleEndian ? (UInt16(b0) | (UInt16(b1) << 8)) : ((UInt16(b0) << 8) | UInt16(b1))
            if (0xD800...0xDBFF).contains(unit) {
                trimmed = Data(trimmed.dropLast(2))
            }
        }
        return trimmed
    }

    private static func trimTrailingIncompleteUTF32(_ data: Data) -> Data {
        let remainder = data.count % 4
        return remainder == 0 ? data : Data(data.dropLast(remainder))
    }
}
