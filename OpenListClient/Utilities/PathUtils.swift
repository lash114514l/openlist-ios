import Foundation
import Darwin

enum FilePreviewCategory: String {
    case folder
    case video
    case image
    case audio
    case pdf
    case office
    case text
    case code
    case web
    case archive
    case other
}

enum PathUtils {
    static let videoExtensions: Set<String> = [
        "mp4", "mov", "m4v", "mkv", "avi", "flv", "wmv", "webm", "ts", "m2ts", "mts", "rmvb", "mpg", "mpeg", "3gp", "ogv", "m3u8"
    ]

    static let imageExtensions: Set<String> = [
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "tiff", "tif", "avif", "ico"
    ]

    static let audioExtensions: Set<String> = [
        "mp3", "m4a", "flac", "wav", "aac", "ogg", "opus", "wma", "aiff", "aif", "alac", "ape", "mka"
    ]

    static let subtitleExtensions: Set<String> = [
        "srt", "ass", "ssa", "vtt", "sub", "lrc"
    ]

    static let pdfExtensions: Set<String> = ["pdf"]

    static let officeExtensions: Set<String> = [
        "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "pages", "numbers", "key",
        "rtf", "rtfd", "odt", "ods", "odp",
        "csv", "tsv", "ics", "vcf",
        "usdz", "reality"
    ]

    static let textExtensions: Set<String> = [
        "txt", "md", "markdown", "rst", "log", "nfo", "env", "gitignore",
        "srt", "ass", "ssa", "vtt", "sub", "lrc",
        "ini", "conf", "cfg", "properties"
    ]

    static let codeExtensions: Set<String> = [
        "json", "jsonl", "xml", "yaml", "yml", "toml", "plist", "sql",
        "swift", "m", "mm", "h", "hpp", "c", "cc", "cpp",
        "py", "rb", "php", "go", "rs", "java", "kt", "kts", "scala",
        "js", "mjs", "cjs", "jsx", "ts", "tsx", "vue", "svelte",
        "css", "scss", "sass", "less",
        "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd",
        "dockerfile", "makefile", "gradle", "cmake", "lua", "r", "dart"
    ]

    static let webExtensions: Set<String> = [
        "html", "htm", "xhtml", "svg", "mht", "mhtml"
    ]

    static let archiveExtensions: Set<String> = [
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "iso", "cbz", "cbr"
    ]

    static let comicArchiveExtensions: Set<String> = ["cbz", "cbr"]

    private static let textDotfiles: Set<String> = [
        ".gitignore", ".gitattributes", ".env", ".editorconfig", ".dockerignore",
        ".npmrc", ".eslintrc", ".prettierrc", ".babelrc", ".zshrc", ".bashrc", ".profile"
    ]

    private static let slashCharacterSet = CharacterSet(charactersIn: "/")

    private static let pathSegmentAllowed: CharacterSet = {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/?#%[]@!$&'()*+,;=")
        return allowed
    }()

    private static let mediaURLFallbackAllowed: CharacterSet = CharacterSet.urlQueryAllowed
        .union(.urlPathAllowed)
        .union(.urlHostAllowed)
        .union(CharacterSet(charactersIn: ":/?#[]@!$&'()*+,;=%"))

    private static let sensitiveShareQueryNames: Set<String> = ["pass", "archive_pass"]

    static func detectCategory(name: String, isDir: Bool, typeHint: Int = 0) -> FilePreviewCategory {
        if isDir || typeHint == OpenListFileKind.folder.rawValue { return .folder }
        let ext = fileExtension(of: name)
        if typeHint == OpenListFileKind.video.rawValue || videoExtensions.contains(ext) { return .video }
        if typeHint == OpenListFileKind.image.rawValue || imageExtensions.contains(ext) { return .image }
        if typeHint == OpenListFileKind.audio.rawValue || audioExtensions.contains(ext) { return .audio }
        if pdfExtensions.contains(ext) { return .pdf }
        if officeExtensions.contains(ext) { return .office }
        if webExtensions.contains(ext) { return .web }
        if archiveExtensions.contains(ext) { return .archive }
        if codeExtensions.contains(ext) { return .code }
        if textExtensions.contains(ext) { return .text }
        if typeHint == OpenListFileKind.text.rawValue { return .text }
        let lowerName = name.lowercased()
        if lowerName == "dockerfile"
            || lowerName == "makefile"
            || lowerName == "readme"
            || lowerName == "license"
            || textDotfiles.contains(lowerName)
            || lowerName.hasPrefix(".env.") {
            return .text
        }
        return .other
    }

    static func normalizePath(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed != "/" else { return "/" }
        var components: [String] = []
        for part in trimmed.split(separator: "/") {
            if part == "." { continue }
            if part == ".." {
                _ = components.popLast()
            } else {
                components.append(String(part))
            }
        }
        return "/" + components.joined(separator: "/")
    }

    static func join(directory: String, name: String) -> String {
        let dir = normalizePath(directory)
        let cleanName = name.trimmingCharacters(in: slashCharacterSet)
        if cleanName.isEmpty { return dir }
        return dir == "/" ? "/\(cleanName)" : "\(dir)/\(cleanName)"
    }

    static func parentDirectory(of path: String) -> String {
        let normalized = normalizePath(path)
        guard normalized != "/" else { return "/" }
        guard let idx = normalized.lastIndex(of: "/") else { return "/" }
        let parent = String(normalized[..<idx])
        return parent.isEmpty ? "/" : parent
    }

    static func fileExtension(of name: String) -> String {
        let trimmed = name.hasSuffix("/") ? name.trimmingCharacters(in: slashCharacterSet) : name
        let lastComponent: Substring
        if let slash = trimmed.lastIndex(of: "/") {
            lastComponent = trimmed[trimmed.index(after: slash)...]
        } else {
            lastComponent = trimmed[...]
        }
        guard let dot = lastComponent.lastIndex(of: "."),
              dot > lastComponent.startIndex else {
            return ""
        }
        let afterDot = lastComponent.index(after: dot)
        guard afterDot < lastComponent.endIndex else { return "" }
        return lastComponent[afterDot...].lowercased()
    }

    private static func extractHostForClassification(_ rawHostOrAuthority: String) -> String {
        var s = rawHostOrAuthority
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        if s.hasPrefix("[") {
            if let closeIdx = s.firstIndex(of: "]") {
                s = String(s[s.index(after: s.startIndex)..<closeIdx])
            }
        } else if let firstColon = s.firstIndex(of: ":"),
                  firstColon == s.lastIndex(of: ":") {
            // Single colon -> host:port (not a raw IPv6 literal)
            s = String(s[..<firstColon])
        }
        if let zoneIdx = s.firstIndex(of: "%") {
            s = String(s[..<zoneIdx])
        }
        while s.hasSuffix(".") {
            s.removeLast()
        }
        return s
    }

    private static func isPrivateOrLocalIPv4(_ ip: UInt32) -> Bool {
        let o1 = (ip >> 24) & 0xFF
        let o2 = (ip >> 16) & 0xFF
        // 127.0.0.0/8 (IPv4 loopback)
        if o1 == 127 { return true }
        // 10.0.0.0/8 (RFC1918)
        if o1 == 10 { return true }
        // 172.16.0.0/12 (RFC1918)
        if o1 == 172 && (16...31).contains(o2) { return true }
        // 192.168.0.0/16 (RFC1918)
        if o1 == 192 && o2 == 168 { return true }
        // 169.254.0.0/16 (IPv4 link-local)
        if o1 == 169 && o2 == 254 { return true }
        // 100.64.0.0/10 (CGNAT / Tailscale)
        if o1 == 100 && (64...127).contains(o2) { return true }
        return false
    }

    /// Returns true ONLY for localhost, `*.local`, `*.localhost`, single-label hostnames (no `.`),
    /// IPv4 loopback (`127.0.0.0/8`), RFC1918 (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`),
    /// IPv4 link-local (`169.254.0.0/16`), CGNAT/Tailscale (`100.64.0.0/10`),
    /// IPv6 loopback (`::1`), ULA (`fc00::/7`), and link-local (`fe80::/10`).
    static func isLocalOrPrivateHost(_ host: String) -> Bool {
        let normalized = extractHostForClassification(host)
        guard !normalized.isEmpty else { return false }

        if normalized == "localhost"
            || normalized.hasSuffix(".local")
            || normalized.hasSuffix(".localhost") {
            return true
        }

        var addr4 = in_addr()
        if normalized.withCString({ inet_pton(AF_INET, $0, &addr4) }) == 1 {
            let ip = UInt32(bigEndian: addr4.s_addr)
            return isPrivateOrLocalIPv4(ip)
        }

        var addr6 = in6_addr()
        if normalized.withCString({ inet_pton(AF_INET6, $0, &addr6) }) == 1 {
            let bytes = withUnsafeBytes(of: &addr6) { Array($0) }
            guard bytes.count == 16 else { return false }
            // ::1 (IPv6 loopback)
            if bytes[0..<15].allSatisfy({ $0 == 0 }) && bytes[15] == 1 {
                return true
            }
            // fc00::/7 (IPv6 ULA: fc00:: - fdff::)
            if (bytes[0] & 0xFE) == 0xFC {
                return true
            }
            // fe80::/10 (IPv6 link-local: fe80:: - febf::)
            if bytes[0] == 0xFE && (bytes[1] & 0xC0) == 0x80 {
                return true
            }
            // ::ffff:0:0/96 (IPv4-mapped IPv6)
            if bytes[0..<10].allSatisfy({ $0 == 0 }) && bytes[10] == 0xFF && bytes[11] == 0xFF {
                let mappedIPv4 = (UInt32(bytes[12]) << 24)
                    | (UInt32(bytes[13]) << 16)
                    | (UInt32(bytes[14]) << 8)
                    | UInt32(bytes[15])
                return isPrivateOrLocalIPv4(mappedIPv4)
            }
            return false
        }

        // Single-label local hostname (no dot and no colon)
        if !normalized.contains(".") && !normalized.contains(":") {
            return true
        }

        return false
    }

    static func normalizeServerBaseURL(_ raw: String) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if !trimmed.contains("://") {
            let candidateHost: String
            if let parsedHost = URLComponents(string: "https://" + trimmed)?.host, !parsedHost.isEmpty {
                candidateHost = parsedHost
            } else {
                let authorityEnd = trimmed.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) ?? trimmed.endIndex
                var authority = String(trimmed[..<authorityEnd])
                if let atIdx = authority.lastIndex(of: "@") {
                    authority = String(authority[authority.index(after: atIdx)...])
                }
                candidateHost = authority
            }
            let looksLocal = isLocalOrPrivateHost(candidateHost)
            trimmed = (looksLocal ? "http://" : "https://") + trimmed
        }
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              let host = url.host,
              !host.isEmpty else {
            return nil
        }
        return url
    }

    /// Returns true when `url` uses cleartext `http://` against a non-local / public host (IOS-CORE-05).
    static func isCleartextPublicURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "http",
              let host = url.host,
              !host.isEmpty else {
            return false
        }
        return !isLocalOrPrivateHost(host)
    }

    /// Returns true when `urlString` normalizes to cleartext `http://` against a non-local / public host (IOS-CORE-05).
    static func isCleartextPublicURL(_ urlString: String) -> Bool {
        guard let normalized = normalizeServerBaseURL(urlString) else {
            return false
        }
        return isCleartextPublicURL(normalized)
    }

    /// Returns true when `url` contains a query parameter named `pass` or `archive_pass` (case-insensitive, C4).
    static func containsArchivePassword(_ url: URL) -> Bool {
        guard let comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let items = comps.percentEncodedQueryItems else {
            return false
        }
        return items.contains { item in
            let decodedName = (item.name.removingPercentEncoding ?? item.name).lowercased()
            return sensitiveShareQueryNames.contains(decodedName)
        }
    }

    /// Strips sensitive archive password query parameters (`pass`, `archive_pass`, case-insensitive) before
    /// copying or sharing a URL while preserving percent-encoding on remaining query parameters (C4 / IOS-UI-03).
    static func sanitizedShareURL(_ url: URL) -> URL {
        guard var comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let items = comps.percentEncodedQueryItems,
              !items.isEmpty else {
            return url
        }
        let filtered = items.filter { item in
            let decodedName = (item.name.removingPercentEncoding ?? item.name).lowercased()
            return !sensitiveShareQueryNames.contains(decodedName)
        }
        guard filtered.count != items.count else {
            return url
        }
        comps.percentEncodedQueryItems = filtered.isEmpty ? nil : filtered
        return comps.url ?? url
    }

    static func apiURL(base: URL, endpoint: String) -> URL? {
        var comps = URLComponents(url: base, resolvingAgainstBaseURL: false)
        let basePath = comps?.path.trimmingCharacters(in: slashCharacterSet) ?? ""
        let ep = endpoint.hasPrefix("/") ? endpoint : "/\(endpoint)"
        comps?.path = basePath.isEmpty ? ep : "/\(basePath)\(ep)"
        comps?.query = nil
        comps?.fragment = nil
        return comps?.url
    }

    static func encodePathSegments(_ path: String) -> String {
        let normalized = normalizePath(path)
        if normalized == "/" { return "/" }
        let segments = normalized
            .split(separator: "/")
            .map { seg in
                String(seg).addingPercentEncoding(withAllowedCharacters: pathSegmentAllowed) ?? String(seg)
            }
        return "/" + segments.joined(separator: "/")
    }

    static func directDownloadURL(base: URL, path: String, sign: String?, proxy: Bool = false) -> URL? {
        let prefix = proxy ? "/p" : "/d"
        let basePath = base.path.trimmingCharacters(in: slashCharacterSet)
        let encodedPath = encodePathSegments(path)
        let fullPath = basePath.isEmpty ? "\(prefix)\(encodedPath)" : "/\(basePath)\(prefix)\(encodedPath)"
        var comps = URLComponents()
        comps.scheme = base.scheme
        comps.host = base.host
        comps.port = base.port
        comps.percentEncodedPath = fullPath
        if let sign, !sign.isEmpty {
            comps.queryItems = [URLQueryItem(name: "sign", value: sign)]
        }
        return comps.url
    }

    static func resolveMediaURL(_ raw: String, serverBase: URL) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        // Handle protocol-relative URLs (e.g. //cdn.example.com/file.mp4)
        if trimmed.hasPrefix("//") {
            let scheme = serverBase.scheme ?? "https"
            trimmed = "\(scheme):\(trimmed)"
        }

        let parsed: URL?
        if let direct = URL(string: trimmed) {
            parsed = direct
        } else if let encoded = trimmed.addingPercentEncoding(withAllowedCharacters: mediaURLFallbackAllowed) {
            parsed = URL(string: encoded)
        } else {
            parsed = nil
        }

        guard let url = parsed else { return nil }

        // Relative URL -> resolve against server origin (preserving reverse-proxy sub-path if absent)
        if url.host == nil {
            var comps = URLComponents(url: url, resolvingAgainstBaseURL: false) ?? URLComponents()
            comps.scheme = serverBase.scheme
            comps.host = serverBase.host
            comps.port = serverBase.port
            let serverSubPath = serverBase.path.trimmingCharacters(in: slashCharacterSet)
            if !serverSubPath.isEmpty {
                let p = comps.percentEncodedPath
                let prefix = "/\(serverSubPath)"
                if !p.hasPrefix(prefix + "/") && p != prefix {
                    comps.percentEncodedPath = prefix + (p.hasPrefix("/") ? p : "/\(p)")
                }
            }
            return comps.url
        }

        // OpenList behind reverse proxy without site_url may return loopback host in thumb/raw_url
        if let host = url.host?.lowercased(), isLoopbackHost(host), !isLoopbackHost(serverBase.host?.lowercased() ?? "") {
            var comps = URLComponents(url: url, resolvingAgainstBaseURL: false) ?? URLComponents()
            comps.scheme = serverBase.scheme
            comps.host = serverBase.host
            comps.port = serverBase.port
            let serverSubPath = serverBase.path.trimmingCharacters(in: slashCharacterSet)
            if !serverSubPath.isEmpty {
                let p = comps.percentEncodedPath
                let prefix = "/\(serverSubPath)"
                if !p.hasPrefix(prefix + "/") && p != prefix {
                    comps.percentEncodedPath = prefix + (p.hasPrefix("/") ? p : "/\(p)")
                }
            }
            return comps.url
        }

        return url
    }

    static func isLoopbackHost(_ host: String) -> Bool {
        host == "localhost" || host == "127.0.0.1" || host == "0.0.0.0" || host == "::1" || host == "[::1]"
    }

    static func isSameOrigin(_ a: URL, _ b: URL) -> Bool {
        guard let ha = a.host?.lowercased(), let hb = b.host?.lowercased(),
              let sa = a.scheme?.lowercased(), let sb = b.scheme?.lowercased() else {
            return false
        }
        let pa = a.port ?? (sa == "https" ? 443 : 80)
        let pb = b.port ?? (sb == "https" ? 443 : 80)
        return sa == sb && ha == hb && pa == pb
    }
}
