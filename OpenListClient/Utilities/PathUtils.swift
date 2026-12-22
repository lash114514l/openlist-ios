import Foundation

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

    private static let rfc1918ClassBRegex: NSRegularExpression? = try? NSRegularExpression(
        pattern: #"^172\.(1[6-9]|2\d|3[0-1])\."#,
        options: []
    )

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

    static func normalizeServerBaseURL(_ raw: String) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if !trimmed.contains("://") {
            let lower = trimmed.lowercased()
            let matchesClassB: Bool = {
                guard let regex = rfc1918ClassBRegex else { return false }
                let range = NSRange(lower.startIndex..<lower.endIndex, in: lower)
                return regex.firstMatch(in: lower, options: [], range: range) != nil
            }()
            let looksLocal = lower.hasPrefix("localhost")
                || lower.hasPrefix("127.")
                || lower.hasPrefix("192.168.")
                || lower.hasPrefix("10.")
                || matchesClassB
                || lower.contains(":")
            trimmed = (looksLocal ? "http://" : "https://") + trimmed
        }
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              url.host != nil else {
            return nil
        }
        return url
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
