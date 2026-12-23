package com.openlist.android.core.util

import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListFileKind
import java.net.URI
import java.util.Locale

object PathUtils {
    val videoExtensions: Set<String> = setOf(
        "mp4", "mov", "m4v", "mkv", "avi", "flv", "wmv", "webm",
        "ts", "m2ts", "mts", "rmvb", "mpg", "mpeg", "3gp", "ogv", "m3u8",
    )

    val imageExtensions: Set<String> = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif",
        "bmp", "tiff", "tif", "avif", "ico",
    )

    val audioExtensions: Set<String> = setOf(
        "mp3", "m4a", "flac", "wav", "aac", "ogg", "opus",
        "wma", "aiff", "aif", "alac", "ape", "mka",
    )

    val subtitleExtensions: Set<String> = setOf(
        "srt", "ass", "ssa", "vtt", "sub", "lrc",
    )

    val pdfExtensions: Set<String> = setOf("pdf")

    val officeExtensions: Set<String> = setOf(
        "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "pages", "numbers", "key",
        "rtf", "rtfd", "odt", "ods", "odp",
        "csv", "tsv", "ics", "vcf",
        "usdz", "reality",
    )

    val webExtensions: Set<String> = setOf(
        "html", "htm", "xhtml", "svg", "mht", "mhtml",
    )

    val archiveExtensions: Set<String> = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2",
        "tbz2", "xz", "txz", "iso", "cbz", "cbr",
    )

    val comicArchiveExtensions: Set<String> = setOf("cbz", "cbr")

    val codeExtensions: Set<String> = setOf(
        "json", "jsonl", "xml", "yaml", "yml", "toml", "plist", "sql",
        "swift", "m", "mm", "h", "hpp", "c", "cc", "cpp",
        "py", "rb", "php", "go", "rs", "java", "kt", "kts", "scala",
        "js", "mjs", "cjs", "jsx", "ts", "tsx", "vue", "svelte",
        "css", "scss", "sass", "less",
        "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd",
        "dockerfile", "makefile", "gradle", "cmake", "lua", "r", "dart",
    )

    val textExtensions: Set<String> = setOf(
        "txt", "md", "markdown", "rst", "log", "nfo", "env", "gitignore",
        "srt", "ass", "ssa", "vtt", "sub", "lrc",
        "ini", "conf", "cfg", "properties",
    )

    val textDotfiles: Set<String> = setOf(
        ".gitignore", ".gitattributes", ".env", ".editorconfig", ".dockerignore",
        ".npmrc", ".eslintrc", ".prettierrc", ".babelrc", ".zshrc", ".bashrc", ".profile",
    )

    val exactTextFilenames: Set<String> = setOf(
        "dockerfile", "makefile", "readme", "license",
    )

    val siblingCoverPriority: List<String> = listOf("jpg", "jpeg", "webp", "png")

    private val rfc1918ClassBRegex = Regex("^172\\.(1[6-9]|2\\d|3[0-1])\\.")

    private val hexDigits = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'A', 'B', 'C', 'D', 'E', 'F',
    )

    private val mimeTypeMap: Map<String, String> = mapOf(
        // Video
        "mp4" to "video/mp4",
        "m4v" to "video/x-m4v",
        "mov" to "video/quicktime",
        "mkv" to "video/x-matroska",
        "avi" to "video/x-msvideo",
        "flv" to "video/x-flv",
        "wmv" to "video/x-ms-wmv",
        "webm" to "video/webm",
        "ts" to "video/mp2t",
        "m2ts" to "video/mp2t",
        "mts" to "video/mp2t",
        "rmvb" to "application/vnd.rn-realmedia-vbr",
        "mpg" to "video/mpeg",
        "mpeg" to "video/mpeg",
        "3gp" to "video/3gpp",
        "ogv" to "video/ogg",
        "m3u8" to "application/vnd.apple.mpegurl",
        // Image
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "bmp" to "image/bmp",
        "tiff" to "image/tiff",
        "tif" to "image/tiff",
        "avif" to "image/avif",
        "ico" to "image/x-icon",
        "svg" to "image/svg+xml",
        // Audio
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "flac" to "audio/flac",
        "wav" to "audio/wav",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "opus" to "audio/opus",
        "wma" to "audio/x-ms-wma",
        "aiff" to "audio/aiff",
        "aif" to "audio/aiff",
        "alac" to "audio/mp4",
        "ape" to "audio/x-ape",
        "mka" to "audio/x-matroska",
        // Document / Office
        "pdf" to "application/pdf",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "rtf" to "application/rtf",
        "odt" to "application/vnd.oasis.opendocument.text",
        "ods" to "application/vnd.oasis.opendocument.spreadsheet",
        "odp" to "application/vnd.oasis.opendocument.presentation",
        "csv" to "text/csv",
        "tsv" to "text/tab-separated-values",
        "ics" to "text/calendar",
        "vcf" to "text/vcard",
        // Web
        "html" to "text/html",
        "htm" to "text/html",
        "xhtml" to "application/xhtml+xml",
        "mht" to "multipart/related",
        "mhtml" to "multipart/related",
        // Archive
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "tgz" to "application/gzip",
        "bz2" to "application/x-bzip2",
        "tbz2" to "application/x-bzip2",
        "xz" to "application/x-xz",
        "txz" to "application/x-xz",
        "iso" to "application/x-iso9660-image",
        "cbz" to "application/vnd.comicbook+zip",
        "cbr" to "application/vnd.comicbook-rar",
        // Code / Text / Subtitle
        "txt" to "text/plain",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "json" to "application/json",
        "jsonl" to "application/x-ndjson",
        "xml" to "application/xml",
        "yaml" to "application/x-yaml",
        "yml" to "application/x-yaml",
        "toml" to "application/toml",
        "css" to "text/css",
        "js" to "application/javascript",
        "mjs" to "application/javascript",
        "srt" to "application/x-subrip",
        "vtt" to "text/vtt",
        "ass" to "text/x-ssa",
        "ssa" to "text/x-ssa",
        "lrc" to "text/plain",
        "sub" to "text/plain",
        "log" to "text/plain",
        "ini" to "text/plain",
        "conf" to "text/plain",
        "cfg" to "text/plain",
        "properties" to "text/plain",
    )

    fun normalizePath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        val components = ArrayList<String>()
        for (part in trimmed.split('/')) {
            when {
                part.isEmpty() || part == "." -> continue
                part == ".." -> if (components.isNotEmpty()) components.removeAt(components.lastIndex)
                else -> components.add(part)
            }
        }
        return if (components.isEmpty()) "/" else "/" + components.joinToString("/")
    }

    fun join(base: String, name: String): String {
        val dir = normalizePath(base)
        val cleanName = name.trim('/')
        if (cleanName.isEmpty() || cleanName == ".") return dir
        if (cleanName == "..") return parentPath(dir)
        val joined = if (dir == "/") "/$cleanName" else "$dir/$cleanName"
        return if (cleanName.contains('/')) normalizePath(joined) else joined
    }

    fun parentPath(path: String): String {
        val normalized = normalizePath(path)
        if (normalized == "/") return "/"
        val idx = normalized.lastIndexOf('/')
        if (idx <= 0) return "/"
        return normalized.substring(0, idx)
    }

    fun lastPathComponent(path: String): String {
        val normalized = normalizePath(path)
        if (normalized == "/") return ""
        val idx = normalized.lastIndexOf('/')
        return if (idx >= 0) normalized.substring(idx + 1) else normalized
    }

    fun fileExtension(name: String): String {
        val trimmed = if (name.endsWith("/")) name.trimEnd('/') else name
        val slashIdx = trimmed.lastIndexOf('/')
        val lastComponent = if (slashIdx >= 0) trimmed.substring(slashIdx + 1) else trimmed
        val dotIdx = lastComponent.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx >= lastComponent.lastIndex) return ""
        return lastComponent.substring(dotIdx + 1).lowercase(Locale.ROOT)
    }

    fun fileStem(name: String): String {
        val trimmed = if (name.endsWith("/")) name.trimEnd('/') else name
        val slashIdx = trimmed.lastIndexOf('/')
        val lastComponent = if (slashIdx >= 0) trimmed.substring(slashIdx + 1) else trimmed
        val dotIdx = lastComponent.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx >= lastComponent.lastIndex) return lastComponent
        return lastComponent.substring(0, dotIdx)
    }

    fun detectCategory(name: String, isDir: Boolean, typeHint: Int = 0): FilePreviewCategory {
        if (isDir || typeHint == OpenListFileKind.FOLDER.raw) return FilePreviewCategory.FOLDER
        val ext = fileExtension(name)
        if (typeHint == OpenListFileKind.VIDEO.raw || ext in videoExtensions) return FilePreviewCategory.VIDEO
        if (typeHint == OpenListFileKind.IMAGE.raw || ext in imageExtensions) return FilePreviewCategory.IMAGE
        if (typeHint == OpenListFileKind.AUDIO.raw || ext in audioExtensions) return FilePreviewCategory.AUDIO
        if (ext in pdfExtensions) return FilePreviewCategory.PDF
        if (ext in officeExtensions) return FilePreviewCategory.OFFICE
        if (ext in webExtensions) return FilePreviewCategory.WEB
        if (ext in archiveExtensions) return FilePreviewCategory.ARCHIVE
        if (ext in codeExtensions) return FilePreviewCategory.CODE
        if (ext in textExtensions) return FilePreviewCategory.TEXT
        if (typeHint == OpenListFileKind.TEXT.raw) return FilePreviewCategory.TEXT
        val leaf = name.trimEnd('/').substringAfterLast('/').lowercase(Locale.ROOT)
        if (leaf in exactTextFilenames || leaf in textDotfiles || leaf.startsWith(".env.")) {
            return FilePreviewCategory.TEXT
        }
        return FilePreviewCategory.OTHER
    }

    fun isMarkdown(name: String): Boolean {
        val ext = fileExtension(name)
        return ext == "md" || ext == "markdown"
    }

    fun isJson(name: String): Boolean = fileExtension(name) == "json"

    fun isSubtitle(name: String): Boolean = fileExtension(name) in subtitleExtensions

    fun isComicArchive(name: String): Boolean = fileExtension(name) in comicArchiveExtensions

    fun mimeTypeForName(name: String): String {
        val ext = fileExtension(name)
        if (ext.isNotEmpty()) {
            mimeTypeMap[ext]?.let { return it }
            if (ext in codeExtensions || ext in textExtensions) return "text/plain"
        }
        val leaf = name.trimEnd('/').substringAfterLast('/').lowercase(Locale.ROOT)
        if (leaf in exactTextFilenames || leaf in textDotfiles || leaf.startsWith(".env.")) {
            return "text/plain"
        }
        return "application/octet-stream"
    }

    fun normalizeServerBaseUrl(raw: String): String? {
        var trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.contains("://")) {
            val lower = trimmed.lowercase(Locale.ROOT)
            val hostPort = lower.substringBefore('/')
            val hostOnly = if (hostPort.startsWith("[")) {
                hostPort.substringAfter('[').substringBefore(']')
            } else {
                hostPort.substringBefore(':')
            }
            val explicitPort = if (!hostPort.startsWith("[") && hostPort.contains(':')) {
                hostPort.substringAfterLast(':').toIntOrNull()
            } else if (hostPort.contains("]:")) {
                hostPort.substringAfterLast("]:").toIntOrNull()
            } else {
                null
            }
            val isTailscale = Regex("^100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\.").containsMatchIn(hostOnly)
            val looksLocal = hostOnly == "localhost" ||
                hostOnly.endsWith(".local") ||
                hostOnly.startsWith("127.") ||
                hostOnly.startsWith("192.168.") ||
                hostOnly.startsWith("10.") ||
                rfc1918ClassBRegex.containsMatchIn(hostOnly) ||
                isTailscale ||
                (explicitPort != null && explicitPort != 443)
            trimmed = (if (looksLocal) "http://" else "https://") + trimmed
        }
        trimmed = trimmed.trimEnd('/')
        val uri = parseUriOrNull(trimmed) ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host
        if (host.isNullOrBlank()) return null
        return if (uri.scheme != scheme) {
            scheme + trimmed.substring(uri.scheme.length)
        } else {
            trimmed
        }
    }

    fun apiUrl(baseUrl: String, endpoint: String): String {
        val ep = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
        val normalized = normalizeServerBaseUrl(baseUrl) ?: return baseUrl.trimEnd('/') + ep
        val uri = parseUriOrNull(normalized) ?: return normalized.trimEnd('/') + ep
        val basePath = (uri.rawPath ?: "").trim('/')
        val combinedPath = if (basePath.isEmpty()) ep else "/$basePath$ep"
        return buildOrigin(uri) + combinedPath
    }

    fun encodePathSegments(path: String): String {
        val normalized = normalizePath(path)
        if (normalized == "/") return "/"
        return "/" + normalized.substring(1).split('/').joinToString("/") { segment ->
            percentEncodeRfc3986(segment, allowColon = false)
        }
    }

    fun directFileUrl(
        serverBase: String,
        path: String,
        sign: String = "",
        proxy: Boolean = false,
    ): String {
        val prefix = if (proxy) "/p" else "/d"
        val encodedPath = encodePathSegments(path)
        val normalizedBase = normalizeServerBaseUrl(serverBase)
        val uri = normalizedBase?.let { parseUriOrNull(it) }
        val basePart = if (uri != null) {
            val basePath = (uri.rawPath ?: "").trim('/')
            val fullPath = if (basePath.isEmpty()) "$prefix$encodedPath" else "/$basePath$prefix$encodedPath"
            buildOrigin(uri) + fullPath
        } else {
            serverBase.trimEnd('/') + prefix + encodedPath
        }
        return if (sign.isNotEmpty()) {
            "$basePart?sign=${percentEncodeRfc3986(sign, allowColon = true)}"
        } else {
            basePart
        }
    }

    fun resolveMediaUrl(raw: String, serverBase: String): String? {
        var trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val normalizedBase = normalizeServerBaseUrl(serverBase) ?: return null
        val serverUri = parseUriOrNull(normalizedBase) ?: return null
        val serverScheme = serverUri.scheme?.lowercase(Locale.ROOT) ?: "https"

        if (trimmed.startsWith("//")) {
            trimmed = "$serverScheme:$trimmed"
        }

        val parsed = parseUriOrNull(trimmed)
            ?: parseUriOrNull(percentEncodeFallbackUrl(trimmed))
            ?: return null

        // Relative URL -> resolve against server origin (preserving reverse-proxy sub-path if absent)
        if (parsed.host.isNullOrEmpty()) {
            return rewriteToServerOrigin(parsed, serverUri)
        }

        // OpenList behind reverse proxy without site_url may return loopback host in thumb/raw_url
        val targetHost = parsed.host.lowercase(Locale.ROOT)
        val serverHost = serverUri.host?.lowercase(Locale.ROOT).orEmpty()
        if (isLoopbackHost(targetHost) && !isLoopbackHost(serverHost)) {
            return rewriteToServerOrigin(parsed, serverUri)
        }

        return parsed.toASCIIString()
    }

    fun isLoopbackHost(host: String): Boolean {
        val lower = host.lowercase(Locale.ROOT)
        return lower == "localhost" ||
            lower == "127.0.0.1" ||
            lower.startsWith("127.") ||
            lower == "0.0.0.0" ||
            lower == "::1" ||
            lower == "[::1]"
    }

    fun isSameOrigin(urlA: String, urlB: String): Boolean {
        val a = parseUriOrNull(urlA) ?: parseUriOrNull(percentEncodeFallbackUrl(urlA)) ?: return false
        val b = parseUriOrNull(urlB) ?: parseUriOrNull(percentEncodeFallbackUrl(urlB)) ?: return false
        val sa = a.scheme?.lowercase(Locale.ROOT) ?: return false
        val sb = b.scheme?.lowercase(Locale.ROOT) ?: return false
        val ha = a.host?.lowercase(Locale.ROOT) ?: return false
        val hb = b.host?.lowercase(Locale.ROOT) ?: return false
        if (ha.isEmpty() || hb.isEmpty()) return false
        val pa = if (a.port != -1) a.port else defaultPortForScheme(sa)
        val pb = if (b.port != -1) b.port else defaultPortForScheme(sb)
        return sa == sb && ha == hb && pa == pb
    }

    private fun defaultPortForScheme(scheme: String): Int = when (scheme) {
        "https" -> 443
        "http" -> 80
        else -> -1
    }

    private fun buildOrigin(uri: URI): String {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: "https"
        val authority = uri.rawAuthority ?: uri.host.orEmpty()
        return "$scheme://$authority"
    }

    private fun rewriteToServerOrigin(target: URI, serverUri: URI): String {
        val serverSubPath = (serverUri.rawPath ?: "").trim('/')
        val rawPath = target.rawPath ?: ""
        val resolvedPath = if (serverSubPath.isNotEmpty()) {
            val prefix = "/$serverSubPath"
            if (!rawPath.startsWith("$prefix/") && rawPath != prefix) {
                prefix + if (rawPath.startsWith("/")) rawPath else "/$rawPath"
            } else {
                rawPath
            }
        } else {
            when {
                rawPath.isEmpty() -> ""
                rawPath.startsWith("/") -> rawPath
                else -> "/$rawPath"
            }
        }
        val query = target.rawQuery?.let { "?$it" }.orEmpty()
        val fragment = target.rawFragment?.let { "#$it" }.orEmpty()
        val rewritten = buildOrigin(serverUri) + resolvedPath + query + fragment
        return parseUriOrNull(rewritten)?.toASCIIString() ?: rewritten
    }

    private fun parseUriOrNull(raw: String): URI? = try {
        URI(raw)
    } catch (_: Exception) {
        null
    }

    private fun percentEncodeRfc3986(input: String, allowColon: Boolean): String {
        val bytes = input.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (rawByte in bytes) {
            val b = rawByte.toInt() and 0xFF
            if (isRfc3986Unreserved(b) || (allowColon && b == ':'.code)) {
                out.append(Char(b))
            } else {
                out.append('%')
                out.append(hexDigits[(b ushr 4) and 0x0F])
                out.append(hexDigits[b and 0x0F])
            }
        }
        return out.toString()
    }

    private fun percentEncodeFallbackUrl(input: String): String {
        val bytes = input.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (rawByte in bytes) {
            val b = rawByte.toInt() and 0xFF
            if (isUrlFallbackAllowed(b)) {
                out.append(Char(b))
            } else {
                out.append('%')
                out.append(hexDigits[(b ushr 4) and 0x0F])
                out.append(hexDigits[b and 0x0F])
            }
        }
        return out.toString()
    }

    private fun isRfc3986Unreserved(b: Int): Boolean =
        (b in 'A'.code..'Z'.code) ||
            (b in 'a'.code..'z'.code) ||
            (b in '0'.code..'9'.code) ||
            b == '-'.code ||
            b == '.'.code ||
            b == '_'.code ||
            b == '~'.code

    private fun isUrlFallbackAllowed(b: Int): Boolean {
        if (isRfc3986Unreserved(b)) return true
        return when (Char(b)) {
            ':', '/', '?', '#', '[', ']', '@', '!', '$', '&', '\'', '(', ')', '*', '+', ',', ';', '=', '%' -> true
            else -> false
        }
    }
}
