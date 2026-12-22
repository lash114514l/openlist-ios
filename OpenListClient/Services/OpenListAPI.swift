import Foundation
import CryptoKit

enum OpenListAPIError: LocalizedError {
    case invalidServerURL
    case network(Error)
    case httpStatus(Int, String)
    case serverError(Int, String)
    case unauthorized(String)
    case twoFactorRequired(String)
    case passwordRequired(String)
    case archivePasswordRequired(String)
    case decoding(Error)

    var errorDescription: String? {
        switch self {
        case .invalidServerURL:
            return "服务器地址无效，请检查 http:// 或 https:// 地址。"
        case .network(let err):
            return "网络请求失败：\(err.localizedDescription)"
        case .httpStatus(let code, let msg):
            return msg.isEmpty ? "HTTP 错误 (\(code))" : "HTTP \(code)：\(msg)"
        case .serverError(let code, let msg):
            return msg.isEmpty ? "服务器返回错误 (\(code))" : "\(msg) (\(code))"
        case .unauthorized(let msg):
            return msg.isEmpty ? "未登录或 Token 已失效，请重新登录。" : msg
        case .twoFactorRequired(let msg):
            return msg.isEmpty ? "需要二步验证码 (2FA)。" : msg
        case .passwordRequired:
            return "该目录受密码保护，请输入访问密码。"
        case .archivePasswordRequired:
            return "该压缩包已加密，请输入解压密码。"
        case .decoding(let err):
            return "响应解析失败：\(err.localizedDescription)"
        }
    }
}

final class OpenListAPI {
    private static let staticHashSalt = "https://github.com/alist-org/alist"

    private static let defaultSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 60
        config.httpMaximumConnectionsPerHost = 10
        config.waitsForConnectivity = true
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        return URLSession(configuration: config)
    }()

    static let uploadSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 60
        config.timeoutIntervalForResource = 3600
        config.httpMaximumConnectionsPerHost = 4
        config.waitsForConnectivity = true
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        return URLSession(configuration: config)
    }()

    /// Warms up servers/drivers (notably OpenList `Crypt` `/p/` proxy) that erroneously respond
    /// with `200 OK` (full body) on the very first cold `Range: bytes=0-1` probe and only return
    /// `206 Partial Content` on subsequent requests — which otherwise causes AVPlayer error -11850.
    /// Using `bytes(for:)` and discarding immediately aborts the 200 body after headers (0 payload wasted).
    static func warmUpByteRangeIfNeeded(
        url: URL,
        serverBase: URL,
        token: String?,
        maxAttempts: Int = 3
    ) async -> (firstStatus: Int?, finalStatus: Int?) {
        guard !url.isFileURL else { return (nil, nil) }
        guard url.pathExtension.lowercased() != "m3u8" else { return (nil, nil) }

        var firstStatus: Int?
        var finalStatus: Int?
        for attempt in 1...max(1, maxAttempts) {
            if Task.isCancelled { break }
            var req = URLRequest(url: url)
            req.httpMethod = "GET"
            req.timeoutInterval = 10
            req.cachePolicy = .reloadIgnoringLocalCacheData
            req.setValue("bytes=0-1", forHTTPHeaderField: "Range")
            if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
                req.setValue(token, forHTTPHeaderField: "Authorization")
            }
            do {
                let (bytes, response) = try await defaultSession.bytes(for: req)
                let code = (response as? HTTPURLResponse)?.statusCode
                if firstStatus == nil { firstStatus = code }
                finalStatus = code
                // Drop `bytes` without iterating so a 200-OK full-file response is cancelled immediately.
                _ = bytes
                if code == 206 {
                    if attempt > 1 {
                        AppLogger.shared.info("RangeProbe", "Recovered to HTTP 206 on attempt #\(attempt) url=\(AppLogger.safeURLString(url))")
                    }
                    break
                }
                if let code, code != 200 {
                    AppLogger.shared.warn("RangeProbe", "Attempt #\(attempt) got HTTP \(code) url=\(AppLogger.safeURLString(url))")
                    break
                }
                AppLogger.shared.warn("RangeProbe", "Attempt #\(attempt) got HTTP \(code ?? -1) for Range:0-1; warming up url=\(AppLogger.safeURLString(url))")
            } catch {
                if (error as NSError).code != NSURLErrorCancelled {
                    AppLogger.shared.warn("RangeProbe", "Attempt #\(attempt) error=\(error.localizedDescription)")
                }
                break
            }
        }
        return (firstStatus, finalStatus)
    }

    let baseURL: URL
    private let token: String?
    private let session: URLSession
    private let transferSession: URLSession

    init(baseURL: URL, token: String? = nil, session: URLSession? = nil) {
        self.baseURL = baseURL
        let trimmedToken = token?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.token = (trimmedToken?.isEmpty == false) ? trimmedToken : nil
        self.session = session ?? Self.defaultSession
        self.transferSession = session ?? Self.uploadSession
    }

    static func staticHash(password: String) -> String {
        let input = "\(password)-\(staticHashSalt)"
        let digest = SHA256.hash(data: Data(input.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    func fetchPublicSettings() async throws -> [String: String] {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/public/settings") else {
            throw OpenListAPIError.invalidServerURL
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<[String: String]> = try await send(request, includeAuth: false)
        return env.data ?? [:]
    }

    func loginHash(username: String, password: String, otpCode: String = "") async throws -> String {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/auth/login/hash") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct LoginBody: Encodable {
            let username: String
            let password: String
            let otp_code: String
        }
        let body = LoginBody(
            username: username,
            password: Self.staticHash(password: password),
            otp_code: otpCode
        )
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(body)
        let env: OpenListEnvelope<LoginTokenData> = try await send(request, includeAuth: false)
        guard let token = env.data?.token, !token.isEmpty else {
            throw OpenListAPIError.serverError(env.code, "登录响应缺少 token")
        }
        return token
    }

    func currentUser() async throws -> CurrentUserData {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/me") else {
            throw OpenListAPIError.invalidServerURL
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<CurrentUserData> = try await send(request, includeAuth: true)
        guard let data = env.data else {
            throw OpenListAPIError.serverError(env.code, "用户信息为空")
        }
        return data
    }

    func listDirectory(path: String, password: String = "", refresh: Bool = false) async throws -> FsListResponse {
        do {
            return try await performListDirectory(path: path, password: password, refresh: refresh)
        } catch OpenListAPIError.serverError(let code, let msg)
            where refresh && code == 403 && msg.lowercased().contains("refresh") {
            return try await performListDirectory(path: path, password: password, refresh: false)
        }
    }

    private func performListDirectory(path: String, password: String, refresh: Bool) async throws -> FsListResponse {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/list") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct ListBody: Encodable {
            let path: String
            let password: String
            let page: Int
            let per_page: Int
            let refresh: Bool
        }
        let body = ListBody(
            path: PathUtils.normalizePath(path),
            password: password,
            page: 1,
            per_page: 0,
            refresh: refresh
        )
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(body)
        do {
            let env: OpenListEnvelope<FsListResponse> = try await send(request, includeAuth: true)
            if let data = env.data {
                return data
            }
            return try JSONDecoder().decode(FsListResponse.self, from: Data("{}".utf8))
        } catch OpenListAPIError.serverError(let code, let msg)
            where code == 403 && msg.lowercased().contains("password") {
            throw OpenListAPIError.passwordRequired(path)
        }
    }

    func getFile(path: String, password: String = "") async throws -> FsGetResponse {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/get") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct GetBody: Encodable {
            let path: String
            let password: String
        }
        let body = GetBody(
            path: PathUtils.normalizePath(path),
            password: password
        )
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(body)
        do {
            let env: OpenListEnvelope<FsGetResponse> = try await send(request, includeAuth: true)
            guard let data = env.data else {
                throw OpenListAPIError.serverError(env.code, "文件信息为空")
            }
            return data
        } catch OpenListAPIError.serverError(let code, let msg)
            where code == 403 && msg.lowercased().contains("password") {
            throw OpenListAPIError.passwordRequired(path)
        }
    }

    func search(
        parent: String = "/",
        keywords: String,
        scope: Int = 0,
        page: Int = 1,
        perPage: Int = 100,
        password: String = ""
    ) async throws -> SearchPageResponse {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/search") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct SearchBody: Encodable {
            let parent: String
            let keywords: String
            let scope: Int
            let page: Int
            let per_page: Int
            let password: String
        }
        let body = SearchBody(
            parent: PathUtils.normalizePath(parent),
            keywords: keywords,
            scope: scope,
            page: max(1, page),
            per_page: max(1, perPage),
            password: password
        )
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(body)
        let env: OpenListEnvelope<SearchPageResponse> = try await send(request, includeAuth: true)
        if let data = env.data {
            return data
        }
        return try JSONDecoder().decode(SearchPageResponse.self, from: Data("{}".utf8))
    }

    func requestTranscode(path: String) async throws -> TranscodePlayResponse {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/transcode/play") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct TranscodeBody: Encodable {
            let path: String
        }
        let body = TranscodeBody(path: PathUtils.normalizePath(path))
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(body)
        let env: OpenListEnvelope<TranscodePlayResponse> = try await send(request, includeAuth: true)
        guard let data = env.data else {
            throw OpenListAPIError.serverError(env.code, "转码响应为空")
        }
        return data
    }

    func downloadData(from url: URL, attachTokenIfSameOrigin: Bool = true) async throws -> Data {
        var request = URLRequest(url: url)
        request.timeoutInterval = 45
        if attachTokenIfSameOrigin, let token, PathUtils.isSameOrigin(url, baseURL) {
            request.setValue(token, forHTTPHeaderField: "Authorization")
        }
        let (data, response) = try await session.data(for: request)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw OpenListAPIError.httpStatus(http.statusCode, "下载失败")
        }
        return data
    }

    func mkdir(path: String) async throws {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/mkdir") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable { let path: String }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(path: PathUtils.normalizePath(path)))
        let _: OpenListEnvelope<EmptyData> = try await send(request, includeAuth: true)
    }

    func rename(path: String, newName: String) async throws {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/rename") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable { let path: String; let name: String }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(path: PathUtils.normalizePath(path), name: newName))
        let _: OpenListEnvelope<EmptyData> = try await send(request, includeAuth: true)
    }

    func remove(dir: String, names: [String]) async throws {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/remove") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable { let dir: String; let names: [String] }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(dir: PathUtils.normalizePath(dir), names: names))
        let _: OpenListEnvelope<EmptyData> = try await send(request, includeAuth: true)
    }

    func move(srcDir: String, dstDir: String, names: [String]) async throws {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/move") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable { let src_dir: String; let dst_dir: String; let names: [String] }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(
            src_dir: PathUtils.normalizePath(srcDir),
            dst_dir: PathUtils.normalizePath(dstDir),
            names: names
        ))
        let _: OpenListEnvelope<EmptyData> = try await send(request, includeAuth: true)
    }

    func listSubdirectories(path: String, password: String = "") async throws -> [String] {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/dirs") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable { let path: String; let password: String }
        struct DirEntry: Decodable { let name: String }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(path: PathUtils.normalizePath(path), password: password))
        let env: OpenListEnvelope<[DirEntry]> = try await send(request, includeAuth: true)
        return (env.data ?? []).map(\.name)
    }

    func uploadFile(data: Data, remotePath: String, overwrite: Bool = true) async throws {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/put") else {
            throw OpenListAPIError.invalidServerURL
        }
        let encodedPath = PathUtils.encodePathSegments(remotePath)
        var request = URLRequest(url: url)
        request.httpMethod = "PUT"
        request.timeoutInterval = 300
        request.setValue(encodedPath, forHTTPHeaderField: "File-Path")
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        request.setValue(overwrite ? "true" : "false", forHTTPHeaderField: "Overwrite")
        request.setValue(String(data.count), forHTTPHeaderField: "Content-Length")
        request.httpBody = data
        let _: OpenListEnvelope<EmptyData> = try await send(request, includeAuth: true)
    }

    func uploadFileFromURL(_ fileURL: URL, remotePath: String, overwrite: Bool = true) async throws {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/put") else {
            throw OpenListAPIError.invalidServerURL
        }
        let encodedPath = PathUtils.encodePathSegments(remotePath)
        let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path)
        let fileSize = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
        var request = URLRequest(url: url)
        request.httpMethod = "PUT"
        request.timeoutInterval = 600
        request.setValue(encodedPath, forHTTPHeaderField: "File-Path")
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        request.setValue(overwrite ? "true" : "false", forHTTPHeaderField: "Overwrite")
        if fileSize > 0 {
            request.setValue(String(fileSize), forHTTPHeaderField: "Content-Length")
        }
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token {
            request.setValue(token, forHTTPHeaderField: "Authorization")
        }
        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await transferSession.upload(for: request, fromFile: fileURL)
        } catch {
            if error is CancellationError || Task.isCancelled || (error as NSError).code == NSURLErrorCancelled {
                throw CancellationError()
            }
            throw OpenListAPIError.network(error)
        }
        let _: OpenListEnvelope<EmptyData> = try parseEnvelope(data: data, response: response)
    }

    func fetchMediaStatus() async throws -> MediaLibraryStatus {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/public/media_status") else {
            throw OpenListAPIError.invalidServerURL
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<MediaLibraryStatus> = try await send(request, includeAuth: false)
        guard let data = env.data else {
            throw OpenListAPIError.serverError(env.code, "媒体库状态为空")
        }
        return data
    }

    func listMedia(mediaType: String = "video", page: Int = 1, pageSize: Int = 40, keyword: String = "") async throws -> MediaListPageResponse {
        guard let base = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/media/list"),
              var comps = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            throw OpenListAPIError.invalidServerURL
        }
        var items = [
            URLQueryItem(name: "media_type", value: mediaType),
            URLQueryItem(name: "page", value: String(max(1, page))),
            URLQueryItem(name: "page_size", value: String(max(1, pageSize)))
        ]
        if !keyword.isEmpty {
            items.append(URLQueryItem(name: "keyword", value: keyword))
        }
        comps.queryItems = items
        guard let url = comps.url else { throw OpenListAPIError.invalidServerURL }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<MediaListPageResponse> = try await send(request, includeAuth: true)
        if let data = env.data { return data }
        return try JSONDecoder().decode(MediaListPageResponse.self, from: Data("{}".utf8))
    }

    func mediaStreamURL(itemID: UInt, episode: Int = 0) async throws -> MediaStreamURLResponse {
        guard let base = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/media/stream_url"),
              var comps = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            throw OpenListAPIError.invalidServerURL
        }
        comps.queryItems = [
            URLQueryItem(name: "id", value: String(itemID)),
            URLQueryItem(name: "episode", value: String(episode))
        ]
        guard let url = comps.url else { throw OpenListAPIError.invalidServerURL }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<MediaStreamURLResponse> = try await send(request, includeAuth: true)
        guard let data = env.data else {
            throw OpenListAPIError.serverError(env.code, "媒体流地址为空")
        }
        return data
    }

    func setMediaFavorite(itemID: UInt, episodeIndex: Int = 0, favorite: Bool) async throws {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/media/favorite") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable { let item_id: UInt; let episode_index: Int; let favorite: Bool }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(item_id: itemID, episode_index: episodeIndex, favorite: favorite))
        let _: OpenListEnvelope<EmptyData> = try await send(request, includeAuth: true)
    }

    func fetchMediaFavoriteState(itemID: UInt, episodeIndex: Int = 0) async throws -> Bool {
        guard let base = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/media/progress"),
              var comps = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            throw OpenListAPIError.invalidServerURL
        }
        comps.queryItems = [
            URLQueryItem(name: "item_id", value: String(itemID)),
            URLQueryItem(name: "episode_index", value: String(episodeIndex))
        ]
        guard let url = comps.url else { throw OpenListAPIError.invalidServerURL }
        struct UserData: Decodable {
            let isFavorite: Bool
            enum CodingKeys: String, CodingKey {
                case isFavorite = "is_favorite"
            }
            init(from decoder: Decoder) throws {
                let c = try decoder.container(keyedBy: CodingKeys.self)
                isFavorite = try c.decodeIfPresent(Bool.self, forKey: .isFavorite) ?? false
            }
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<UserData> = try await send(request, includeAuth: true)
        return env.data?.isFavorite ?? false
    }

    /// Chunked, bounded HTTP download using a per-task `URLSessionDataDelegate` on the shared pooled
    /// `URLSession` so large responses never allocate byte-by-byte or exhaust RAM.
    static func fetchBoundedData(
        session: URLSession,
        request: URLRequest,
        maxBytes: Int,
        acceptStatus: @escaping @Sendable (Int) -> Bool = { (200...299).contains($0) }
    ) async throws -> (data: Data, response: URLResponse, hitLimit: Bool) {
        let limit = max(1, maxBytes)
        let delegate = OpenListBoundedDataDelegate(maxBytes: limit, acceptStatus: acceptStatus)
        let task = session.dataTask(with: request)
        delegate.bind(task: task)
        task.delegate = delegate

        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                delegate.start(continuation: continuation)
            }
        } onCancel: {
            task.cancel()
            delegate.cancel()
        }
    }

    func fetchRangeBytes(from url: URL, maxBytes: Int, attachTokenIfSameOrigin: Bool = true) async throws -> (data: Data, isTruncated: Bool) {
        let limit = max(1, maxBytes)
        var request = URLRequest(url: url)
        request.timeoutInterval = 30
        request.setValue("bytes=0-\(limit - 1)", forHTTPHeaderField: "Range")
        if attachTokenIfSameOrigin, let token, PathUtils.isSameOrigin(url, baseURL) {
            request.setValue(token, forHTTPHeaderField: "Authorization")
        }

        let (buffer, response, hitLimit) = try await Self.fetchBoundedData(
            session: session,
            request: request,
            maxBytes: limit,
            acceptStatus: { (200...299).contains($0) }
        )

        if let http = response as? HTTPURLResponse {
            if http.statusCode == 416 {
                if let cr = http.value(forHTTPHeaderField: "Content-Range")?.trimmingCharacters(in: .whitespaces),
                   cr.hasSuffix("*/0") {
                    return (Data(), false)
                }
                throw OpenListAPIError.httpStatus(http.statusCode, "下载失败")
            }
            if !(200...299).contains(http.statusCode) {
                throw OpenListAPIError.httpStatus(http.statusCode, "下载失败")
            }
        }

        var truncated = hitLimit
        if let http = response as? HTTPURLResponse, http.statusCode == 206 {
            if let cr = http.value(forHTTPHeaderField: "Content-Range"),
               let slash = cr.lastIndex(of: "/"),
               let total = Int64(cr[cr.index(after: slash)...].trimmingCharacters(in: .whitespaces)) {
                truncated = hitLimit || total > Int64(buffer.count)
            } else {
                truncated = true
            }
        }
        return (buffer, truncated)
    }

    func fetchAdminStorages() async throws -> [AdminStorageSummary] {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/admin/storage/list") else {
            throw OpenListAPIError.invalidServerURL
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<AdminStorageListResponse> = try await send(request, includeAuth: true)
        return env.data?.content ?? []
    }

    func fetchDirectLink(path: String) async throws -> DirectLinkResponse {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/link") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable { let path: String }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(path: PathUtils.normalizePath(path)))
        let env: OpenListEnvelope<DirectLinkResponse> = try await send(request, includeAuth: true)
        guard let data = env.data else {
            throw OpenListAPIError.serverError(env.code, "直链响应为空")
        }
        return data
    }

    func fetchArchiveExtensions() async throws -> [String] {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/public/archive_extensions") else {
            throw OpenListAPIError.invalidServerURL
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        let env: OpenListEnvelope<[String]> = try await send(request, includeAuth: false)
        return env.data ?? []
    }

    func fetchArchiveMeta(path: String, folderPassword: String = "", archivePassword: String = "", refresh: Bool = false) async throws -> ArchiveMetaResponse {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/archive/meta") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable {
            let path: String
            let password: String
            let refresh: Bool
            let archive_pass: String
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(
            path: PathUtils.normalizePath(path),
            password: folderPassword,
            refresh: refresh,
            archive_pass: archivePassword
        ))
        do {
            let env: OpenListEnvelope<ArchiveMetaResponse> = try await send(request, includeAuth: true)
            guard let data = env.data else {
                throw OpenListAPIError.serverError(env.code, "压缩包信息为空")
            }
            return data
        } catch OpenListAPIError.serverError(let code, let msg) where code == 202 {
            throw OpenListAPIError.archivePasswordRequired(msg)
        } catch OpenListAPIError.serverError(let code, let msg)
            where code == 403 && msg.lowercased().contains("password") {
            throw OpenListAPIError.passwordRequired(path)
        }
    }

    func fetchArchiveList(
        path: String,
        innerPath: String,
        folderPassword: String = "",
        archivePassword: String = "",
        refresh: Bool = false
    ) async throws -> ArchiveListResponse {
        guard let url = PathUtils.apiURL(base: baseURL, endpoint: "/api/fs/archive/list") else {
            throw OpenListAPIError.invalidServerURL
        }
        struct Body: Encodable {
            let path: String
            let password: String
            let refresh: Bool
            let archive_pass: String
            let inner_path: String
            let page: Int
            let per_page: Int
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Body(
            path: PathUtils.normalizePath(path),
            password: folderPassword,
            refresh: refresh,
            archive_pass: archivePassword,
            inner_path: PathUtils.normalizePath(innerPath),
            page: 1,
            per_page: 0
        ))
        do {
            let env: OpenListEnvelope<ArchiveListResponse> = try await send(request, includeAuth: true)
            if let data = env.data { return data }
            return try JSONDecoder().decode(ArchiveListResponse.self, from: Data("{}".utf8))
        } catch OpenListAPIError.serverError(let code, let msg) where code == 202 {
            throw OpenListAPIError.archivePasswordRequired(msg)
        }
    }

    private func send<T: Decodable>(_ original: URLRequest, includeAuth: Bool) async throws -> OpenListEnvelope<T> {
        var request = original
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if includeAuth, let token {
            // OpenList expects the raw JWT/token in Authorization (NO "Bearer " prefix).
            request.setValue(token, forHTTPHeaderField: "Authorization")
        }

        let method = request.httpMethod ?? "GET"
        let endpoint = request.url?.path ?? ""
        let canRetry = method == "GET"
            || endpoint.hasSuffix("/api/fs/list")
            || endpoint.hasSuffix("/api/fs/get")
            || endpoint.hasSuffix("/api/fs/link")
            || endpoint.hasSuffix("/api/fs/search")
            || endpoint.contains("/api/public/")
        let maxAttempts = canRetry ? 2 : 1
        let start = Date()

        var data = Data()
        var response: URLResponse?
        for attempt in 1...maxAttempts {
            try Task.checkCancellation()
            do {
                let (d, r) = try await session.data(for: request)
                let status = (r as? HTTPURLResponse)?.statusCode ?? 200
                if canRetry && attempt < maxAttempts && (status == 502 || status == 503 || status == 504 || status == 429) {
                    AppLogger.shared.warn("API", "\(method) \(endpoint) HTTP \(status), retrying (\(attempt)/\(maxAttempts - 1))")
                    try Task.checkCancellation()
                    try await Task.sleep(nanoseconds: 250_000_000)
                    continue
                }
                data = d
                response = r
                break
            } catch {
                let nsErr = error as NSError
                if error is CancellationError || Task.isCancelled || (nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorCancelled) {
                    throw CancellationError()
                }
                let isTransient = nsErr.domain == NSURLErrorDomain && (
                    nsErr.code == NSURLErrorTimedOut
                    || nsErr.code == NSURLErrorNetworkConnectionLost
                    || nsErr.code == NSURLErrorCannotConnectToHost
                )
                if canRetry && attempt < maxAttempts && isTransient {
                    AppLogger.shared.warn("API", "\(method) \(endpoint) transient error, retrying: \(error.localizedDescription)")
                    try Task.checkCancellation()
                    try await Task.sleep(nanoseconds: 250_000_000)
                    continue
                }
                let ms = Int(Date().timeIntervalSince(start) * 1000)
                AppLogger.shared.error("API", "\(method) \(endpoint) failed in \(ms)ms: \(error.localizedDescription)")
                throw OpenListAPIError.network(error)
            }
        }
        guard let response else {
            throw OpenListAPIError.network(URLError(.unknown))
        }

        let ms = Int(Date().timeIntervalSince(start) * 1000)
        do {
            let envelope: OpenListEnvelope<T> = try parseEnvelope(data: data, response: response)
            AppLogger.shared.debug("API", "\(method) \(endpoint) -> code=\(envelope.code) (\(ms)ms)")
            return envelope
        } catch {
            let status = (response as? HTTPURLResponse)?.statusCode ?? -1
            AppLogger.shared.warn("API", "\(method) \(endpoint) -> http=\(status) err=\(error.localizedDescription) (\(ms)ms)")
            throw error
        }
    }

    private func parseEnvelope<T: Decodable>(data: Data, response: URLResponse) throws -> OpenListEnvelope<T> {
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            let bodyText = String(data: data.prefix(200), encoding: .utf8) ?? ""
            if http.statusCode == 401 {
                throw OpenListAPIError.unauthorized(bodyText)
            }
            throw OpenListAPIError.httpStatus(http.statusCode, bodyText)
        }

        let envelope: OpenListEnvelope<T>
        do {
            envelope = try JSONDecoder().decode(OpenListEnvelope<T>.self, from: data)
        } catch {
            throw OpenListAPIError.decoding(error)
        }

        if envelope.code == 200 {
            return envelope
        }
        if envelope.code == 401 {
            throw OpenListAPIError.unauthorized(envelope.message)
        }
        if envelope.code == 402 {
            throw OpenListAPIError.twoFactorRequired(envelope.message)
        }
        throw OpenListAPIError.serverError(envelope.code, envelope.message)
    }
}

/// Chunked per-task `URLSessionDataDelegate` used by `OpenListAPI.fetchBoundedData` on the shared
/// pooled `URLSession`. Appends 16–64 KiB `Data` buffers directly without byte-by-byte `AsyncBytes`
/// overhead, stops immediately when `maxBytes` is exceeded or status is rejected, and cancels cleanly
/// on Swift Task cancellation.
private final class OpenListBoundedDataDelegate: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private let maxBytes: Int
    private let acceptStatus: @Sendable (Int) -> Bool

    private weak var boundTask: URLSessionDataTask?
    private var continuation: CheckedContinuation<(data: Data, response: URLResponse, hitLimit: Bool), Error>?
    private var cancelled = false
    private var receivedResponse: URLResponse?
    private var expectedLength: Int64 = -1
    private var buffer = Data()

    init(maxBytes: Int, acceptStatus: @escaping @Sendable (Int) -> Bool) {
        self.maxBytes = max(1, maxBytes)
        self.acceptStatus = acceptStatus
        super.init()
        self.buffer.reserveCapacity(min(self.maxBytes, 512 * 1024))
    }

    func bind(task: URLSessionDataTask) {
        lock.lock()
        boundTask = task
        lock.unlock()
    }

    func start(continuation: CheckedContinuation<(data: Data, response: URLResponse, hitLimit: Bool), Error>) {
        lock.lock()
        if cancelled {
            lock.unlock()
            continuation.resume(throwing: CancellationError())
            return
        }
        self.continuation = continuation
        let task = boundTask
        lock.unlock()
        task?.resume()
    }

    func cancel() {
        lock.lock()
        cancelled = true
        let cont = continuation
        continuation = nil
        lock.unlock()
        cont?.resume(throwing: CancellationError())
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        lock.lock()
        receivedResponse = response
        expectedLength = response.expectedContentLength
        if let http = response as? HTTPURLResponse, !acceptStatus(http.statusCode) {
            let cont = continuation
            continuation = nil
            lock.unlock()
            cont?.resume(returning: (Data(), response, false))
            completionHandler(.cancel)
            return
        }
        if expectedLength > 0 {
            buffer.reserveCapacity(min(Int(min(expectedLength, Int64(maxBytes))), 2 * 1024 * 1024))
        }
        lock.unlock()
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        lock.lock()
        guard continuation != nil else {
            lock.unlock()
            dataTask.cancel()
            return
        }
        let remaining = maxBytes - buffer.count
        if data.count > remaining {
            if remaining > 0 {
                buffer.append(data.prefix(remaining))
            }
            let outData = buffer
            let outResp = receivedResponse ?? dataTask.response
            let cont = continuation
            continuation = nil
            lock.unlock()
            dataTask.cancel()
            if let outResp {
                cont?.resume(returning: (outData, outResp, true))
            } else {
                cont?.resume(throwing: URLError(.badServerResponse))
            }
            return
        }
        buffer.append(data)
        if buffer.count == maxBytes && expectedLength > Int64(maxBytes) {
            let outData = buffer
            let outResp = receivedResponse ?? dataTask.response
            let cont = continuation
            continuation = nil
            lock.unlock()
            dataTask.cancel()
            if let outResp {
                cont?.resume(returning: (outData, outResp, true))
            } else {
                cont?.resume(throwing: URLError(.badServerResponse))
            }
            return
        }
        lock.unlock()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        guard let cont = continuation else {
            lock.unlock()
            return
        }
        continuation = nil
        let wasCancelled = cancelled
        let outData = buffer
        let outResp = receivedResponse ?? task.response
        lock.unlock()

        if let error {
            let nsErr = error as NSError
            if wasCancelled || (nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorCancelled) {
                cont.resume(throwing: CancellationError())
            } else {
                cont.resume(throwing: error)
            }
            return
        }
        if let outResp {
            cont.resume(returning: (outData, outResp, false))
        } else {
            cont.resume(throwing: URLError(.badServerResponse))
        }
    }
}
