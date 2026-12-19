import Foundation

enum PathUtils {
    static let videoExtensions: Set<String> = [
        "mp4", "mov", "m4v", "mkv", "avi", "flv", "wmv", "webm", "ts", "m2ts", "mts", "rmvb", "mpg", "mpeg", "3gp", "ogv", "m3u8"
    ]

    static let imageExtensions: Set<String> = [
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "tiff", "tif", "avif", "ico"
    ]

    static let subtitleExtensions: Set<String> = [
        "srt", "ass", "ssa", "vtt", "sub", "lrc"
    ]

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
        let cleanName = name.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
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
        (name as NSString).pathExtension.lowercased()
    }

    static func normalizeServerBaseURL(_ raw: String) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if !trimmed.contains("://") {
            let lower = trimmed.lowercased()
            let looksLocal = lower.hasPrefix("localhost")
                || lower.hasPrefix("127.")
                || lower.hasPrefix("192.168.")
                || lower.hasPrefix("10.")
                || lower.range(of: #"^172\.(1[6-9]|2\d|3[0-1])\."#, options: .regularExpression) != nil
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
        let basePath = comps?.path.trimmingCharacters(in: CharacterSet(charactersIn: "/")) ?? ""
        let ep = endpoint.hasPrefix("/") ? endpoint : "/\(endpoint)"
        comps?.path = basePath.isEmpty ? ep : "/\(basePath)\(ep)"
        comps?.query = nil
        comps?.fragment = nil
        return comps?.url
    }

    static func encodePathSegments(_ path: String) -> String {
        let normalized = normalizePath(path)
        if normalized == "/" { return "/" }
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/?#%[]@!$&'()*+,;=")
        let segments = normalized
            .split(separator: "/")
            .map { seg in
                String(seg).addingPercentEncoding(withAllowedCharacters: allowed) ?? String(seg)
            }
        return "/" + segments.joined(separator: "/")
    }

    static func directDownloadURL(base: URL, path: String, sign: String?, proxy: Bool = false) -> URL? {
        let prefix = proxy ? "/p" : "/d"
        let basePath = base.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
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
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        let parsed: URL?
        if let direct = URL(string: trimmed) {
            parsed = direct
        } else if let encoded = trimmed.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed.union(.urlPathAllowed).union(.urlHostAllowed).union(CharacterSet(charactersIn: ":/?#[]@!$&'()*+,;=%"))) {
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
            let serverSubPath = serverBase.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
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
            let serverSubPath = serverBase.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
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
        host == "localhost" || host == "127.0.0.1" || host == "0.0.0.0" || host == "::1"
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
