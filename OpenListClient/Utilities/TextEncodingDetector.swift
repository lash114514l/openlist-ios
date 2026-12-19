import Foundation

enum TextEncodingDetector {
    static func decode(_ data: Data) -> (text: String, encodingName: String)? {
        // UTF-8 BOM
        if data.starts(with: [0xEF, 0xBB, 0xBF]),
           let s = String(data: data.dropFirst(3), encoding: .utf8) {
            return (s, "UTF-8 BOM")
        }
        // UTF-16 BOM
        if data.starts(with: [0xFF, 0xFE]) || data.starts(with: [0xFE, 0xFF]),
           let s = String(data: data, encoding: .utf16) {
            return (s, "UTF-16")
        }
        if let s = String(data: data, encoding: .utf8) {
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
        if let s = String(data: data, encoding: .utf16) {
            return (s, "UTF-16")
        }
        if let s = String(data: data, encoding: .isoLatin1) {
            return (s, "ISO-8859-1")
        }
        return nil
    }
}
