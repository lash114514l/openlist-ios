import Foundation

struct OpenListEnvelope<T: Decodable>: Decodable {
    let code: Int
    let message: String
    let data: T?
}

enum OpenListFileKind: Int, Codable, Hashable {
    case unknown = 0
    case folder = 1
    case video = 2
    case audio = 3
    case text = 4
    case image = 5
}

struct OpenListObject: Decodable, Identifiable, Hashable {
    let name: String
    let size: Int64
    let isDir: Bool
    let modified: Date
    let created: Date
    let sign: String
    let thumb: String
    let type: Int
    /// Original server-side name when `name` was decrypted on-device for a raw rclone Crypt remote path.
    var rawName: String? = nil

    var wireName: String { rawName ?? name }
    var id: String { "\(isDir ? "D" : "F")|\(rawName ?? name)" }

    func withDecryptedName(_ displayName: String) -> OpenListObject {
        guard displayName != name else { return self }
        return OpenListObject(
            name: displayName,
            size: size,
            isDir: isDir,
            modified: modified,
            created: created,
            sign: sign,
            thumb: thumb,
            type: type,
            rawName: rawName ?? name
        )
    }

    enum CodingKeys: String, CodingKey {
        case name
        case size
        case isDir = "is_dir"
        case modified
        case created
        case sign
        case thumb
        case type
    }

    init(
        name: String,
        size: Int64 = 0,
        isDir: Bool = false,
        modified: Date = .distantPast,
        created: Date = .distantPast,
        sign: String = "",
        thumb: String = "",
        type: Int = 0,
        rawName: String? = nil
    ) {
        self.name = name
        self.size = size
        self.isDir = isDir
        self.modified = modified
        self.created = created
        self.sign = sign
        self.thumb = thumb
        self.type = type
        self.rawName = rawName
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        name = try container.decodeIfPresent(String.self, forKey: .name) ?? ""
        size = try container.decodeIfPresent(Int64.self, forKey: .size) ?? 0
        isDir = try container.decodeIfPresent(Bool.self, forKey: .isDir) ?? false
        if let modStr = try container.decodeIfPresent(String.self, forKey: .modified) {
            modified = Formatters.parseOpenListDate(modStr)
        } else {
            modified = .distantPast
        }
        if let crtStr = try container.decodeIfPresent(String.self, forKey: .created) {
            created = Formatters.parseOpenListDate(crtStr)
        } else {
            created = .distantPast
        }
        sign = try container.decodeIfPresent(String.self, forKey: .sign) ?? ""
        thumb = try container.decodeIfPresent(String.self, forKey: .thumb) ?? ""
        type = try container.decodeIfPresent(Int.self, forKey: .type) ?? 0
    }

    var fileExtension: String {
        PathUtils.fileExtension(of: name)
    }

    var category: FilePreviewCategory {
        PathUtils.detectCategory(name: name, isDir: isDir, typeHint: type)
    }

    var isFolder: Bool {
        category == .folder
    }

    var isVideo: Bool {
        category == .video
    }

    var isImage: Bool {
        category == .image
    }

    var isAudio: Bool {
        category == .audio
    }

    var isPDF: Bool {
        category == .pdf
    }

    var isOffice: Bool {
        category == .office
    }

    var isTextLike: Bool {
        category == .text || category == .code
    }

    var isCode: Bool {
        category == .code
    }

    var isWeb: Bool {
        category == .web
    }

    var isArchive: Bool {
        category == .archive
    }

    var isMarkdown: Bool {
        let ext = fileExtension
        return ext == "md" || ext == "markdown"
    }

    var isJSON: Bool {
        fileExtension == "json"
    }

    var isPlist: Bool {
        fileExtension == "plist"
    }

    var isDocumentLike: Bool {
        isPDF || isOffice || isTextLike || isWeb
    }

    var isSubtitle: Bool {
        guard !isFolder else { return false }
        return PathUtils.subtitleExtensions.contains(fileExtension)
    }
}

struct FsListResponse: Decodable {
    let content: [OpenListObject]
    let total: Int64
    let readme: String
    let header: String
    let write: Bool
    let provider: String

    enum CodingKeys: String, CodingKey {
        case content, total, readme, header, write, provider
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        content = try c.decodeIfPresent([OpenListObject].self, forKey: .content) ?? []
        total = try c.decodeIfPresent(Int64.self, forKey: .total) ?? Int64(content.count)
        readme = try c.decodeIfPresent(String.self, forKey: .readme) ?? ""
        header = try c.decodeIfPresent(String.self, forKey: .header) ?? ""
        write = try c.decodeIfPresent(Bool.self, forKey: .write) ?? false
        provider = try c.decodeIfPresent(String.self, forKey: .provider) ?? ""
    }
}

struct FsGetResponse: Decodable {
    let object: OpenListObject
    let rawURL: String
    let readme: String
    let header: String
    let provider: String
    let related: [OpenListObject]

    enum CodingKeys: String, CodingKey {
        case rawURL = "raw_url"
        case readme, header, provider, related
    }

    init(from decoder: Decoder) throws {
        object = try OpenListObject(from: decoder)
        let c = try decoder.container(keyedBy: CodingKeys.self)
        rawURL = try c.decodeIfPresent(String.self, forKey: .rawURL) ?? ""
        readme = try c.decodeIfPresent(String.self, forKey: .readme) ?? ""
        header = try c.decodeIfPresent(String.self, forKey: .header) ?? ""
        provider = try c.decodeIfPresent(String.self, forKey: .provider) ?? ""
        related = try c.decodeIfPresent([OpenListObject].self, forKey: .related) ?? []
    }
}

struct LoginTokenData: Decodable {
    let token: String
}

struct CurrentUserData: Decodable {
    let id: Int?
    let username: String?
    let basePath: String?
    let role: Int?

    enum CodingKeys: String, CodingKey {
        case id, username, role
        case basePath = "base_path"
    }
}

struct EmptyData: Decodable {}

struct SearchResultNode: Decodable, Identifiable, Hashable {
    let parent: String
    let name: String
    let isDir: Bool
    let size: Int64
    let type: Int

    var fullPath: String {
        PathUtils.join(directory: parent, name: name)
    }

    var id: String { "\(isDir ? "D" : "F")|\(fullPath)" }

    enum CodingKeys: String, CodingKey {
        case parent, name, size, type
        case isDir = "is_dir"
    }

    init(parent: String, name: String, isDir: Bool, size: Int64, type: Int) {
        self.parent = parent
        self.name = name
        self.isDir = isDir
        self.size = size
        self.type = type
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        parent = try c.decodeIfPresent(String.self, forKey: .parent) ?? "/"
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        isDir = try c.decodeIfPresent(Bool.self, forKey: .isDir) ?? false
        size = try c.decodeIfPresent(Int64.self, forKey: .size) ?? 0
        type = try c.decodeIfPresent(Int.self, forKey: .type) ?? 0
    }

    func toObject() -> OpenListObject {
        OpenListObject(
            name: name,
            size: size,
            isDir: isDir,
            modified: .distantPast,
            created: .distantPast,
            sign: "",
            thumb: "",
            type: type
        )
    }
}

struct SearchPageResponse: Decodable {
    let content: [SearchResultNode]
    let total: Int64

    enum CodingKeys: String, CodingKey {
        case content, total
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        content = try c.decodeIfPresent([SearchResultNode].self, forKey: .content) ?? []
        total = try c.decodeIfPresent(Int64.self, forKey: .total) ?? Int64(content.count)
    }
}

struct TranscodePlayResponse: Decodable {
    let transcode: Bool
    let jobID: String
    let masterURL: String
    let profile: String
    let reason: String

    enum CodingKeys: String, CodingKey {
        case transcode, profile, reason
        case jobID = "job_id"
        case masterURL = "master_url"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        transcode = try c.decodeIfPresent(Bool.self, forKey: .transcode) ?? false
        jobID = try c.decodeIfPresent(String.self, forKey: .jobID) ?? ""
        masterURL = try c.decodeIfPresent(String.self, forKey: .masterURL) ?? ""
        profile = try c.decodeIfPresent(String.self, forKey: .profile) ?? ""
        reason = try c.decodeIfPresent(String.self, forKey: .reason) ?? ""
    }
}

struct MediaLibraryStatus: Decodable {
    let enabled: Bool
    let types: [String]
    let thumbPath: String
    let proxyCover: Bool

    enum CodingKeys: String, CodingKey {
        case enabled, types
        case thumbPath = "thumb_path"
        case proxyCover = "proxy_cover"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? false
        types = try c.decodeIfPresent([String].self, forKey: .types) ?? []
        thumbPath = try c.decodeIfPresent(String.self, forKey: .thumbPath) ?? "/imgs"
        proxyCover = try c.decodeIfPresent(Bool.self, forKey: .proxyCover) ?? false
    }
}

struct MediaEpisodeInfo: Decodable, Identifiable, Hashable {
    var id: String { "\(season ?? 1)-\(index)-\(fileName)" }
    let fileName: String
    let index: Int
    let title: String
    let season: Int?

    enum CodingKeys: String, CodingKey {
        case index, title, season
        case fileName = "file_name"
    }
}

struct MediaLibraryItem: Decodable, Identifiable, Hashable {
    let id: UInt
    let mediaType: String
    let fileName: String
    let fileSize: Int64
    let scrapedName: String
    let description: String
    let cover: String
    let releaseDate: String
    let rating: Double
    let genre: String
    let plot: String
    let videoType: String
    let isFolder: Bool
    let folderPath: String
    let episodesRaw: String
    let parsedEpisodes: [MediaEpisodeInfo]

    enum CodingKeys: String, CodingKey {
        case id, description, cover, rating, genre, plot
        case mediaType = "media_type"
        case fileName = "file_name"
        case fileSize = "file_size"
        case scrapedName = "scraped_name"
        case releaseDate = "release_date"
        case videoType = "video_type"
        case isFolder = "is_folder"
        case folderPath = "folder_path"
        case episodesRaw = "episodes"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(UInt.self, forKey: .id) ?? 0
        mediaType = try c.decodeIfPresent(String.self, forKey: .mediaType) ?? "video"
        fileName = try c.decodeIfPresent(String.self, forKey: .fileName) ?? ""
        fileSize = try c.decodeIfPresent(Int64.self, forKey: .fileSize) ?? 0
        scrapedName = try c.decodeIfPresent(String.self, forKey: .scrapedName) ?? ""
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        cover = try c.decodeIfPresent(String.self, forKey: .cover) ?? ""
        releaseDate = try c.decodeIfPresent(String.self, forKey: .releaseDate) ?? ""
        rating = try c.decodeIfPresent(Double.self, forKey: .rating) ?? 0
        genre = try c.decodeIfPresent(String.self, forKey: .genre) ?? ""
        plot = try c.decodeIfPresent(String.self, forKey: .plot) ?? ""
        videoType = try c.decodeIfPresent(String.self, forKey: .videoType) ?? ""
        isFolder = try c.decodeIfPresent(Bool.self, forKey: .isFolder) ?? false
        folderPath = try c.decodeIfPresent(String.self, forKey: .folderPath) ?? "/"
        let rawEpisodes = try c.decodeIfPresent(String.self, forKey: .episodesRaw) ?? ""
        episodesRaw = rawEpisodes
        if !rawEpisodes.isEmpty, let data = rawEpisodes.data(using: .utf8) {
            parsedEpisodes = (try? JSONDecoder().decode([MediaEpisodeInfo].self, from: data)) ?? []
        } else {
            parsedEpisodes = []
        }
    }

    var displayTitle: String {
        scrapedName.isEmpty ? fileName : scrapedName
    }

    var displayYear: String {
        String(releaseDate.prefix(4))
    }

    var fullPath: String {
        PathUtils.join(directory: folderPath, name: fileName)
    }
}

struct MediaListPageResponse: Decodable {
    let content: [MediaLibraryItem]
    let total: Int64

    enum CodingKeys: String, CodingKey {
        case content, total
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        content = try c.decodeIfPresent([MediaLibraryItem].self, forKey: .content) ?? []
        total = try c.decodeIfPresent(Int64.self, forKey: .total) ?? Int64(content.count)
    }
}

struct MediaStreamURLResponse: Decodable {
    let url: String
    let path: String
    let name: String
    let proxied: String

    enum CodingKeys: String, CodingKey {
        case url, path, name, proxied
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        url = try c.decodeIfPresent(String.self, forKey: .url) ?? ""
        path = try c.decodeIfPresent(String.self, forKey: .path) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        proxied = try c.decodeIfPresent(String.self, forKey: .proxied) ?? ""
    }
}

struct ArchiveContentNode: Decodable, Identifiable, Hashable {
    let object: OpenListObject
    let children: [ArchiveContentNode]

    var id: String { object.id }

    enum CodingKeys: String, CodingKey {
        case children
    }

    init(from decoder: Decoder) throws {
        object = try OpenListObject(from: decoder)
        let c = try decoder.container(keyedBy: CodingKeys.self)
        children = try c.decodeIfPresent([ArchiveContentNode].self, forKey: .children) ?? []
    }
}

struct ArchiveMetaResponse: Decodable {
    let comment: String
    let encrypted: Bool
    let content: [ArchiveContentNode]
    let rawURL: String
    let sign: String

    enum CodingKeys: String, CodingKey {
        case comment, encrypted, content, sign
        case rawURL = "raw_url"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        comment = try c.decodeIfPresent(String.self, forKey: .comment) ?? ""
        encrypted = try c.decodeIfPresent(Bool.self, forKey: .encrypted) ?? false
        content = try c.decodeIfPresent([ArchiveContentNode].self, forKey: .content) ?? []
        rawURL = try c.decodeIfPresent(String.self, forKey: .rawURL) ?? ""
        sign = try c.decodeIfPresent(String.self, forKey: .sign) ?? ""
    }
}

struct ArchiveListResponse: Decodable {
    let content: [OpenListObject]
    let total: Int64

    enum CodingKeys: String, CodingKey {
        case content, total
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        content = try c.decodeIfPresent([OpenListObject].self, forKey: .content) ?? []
        total = try c.decodeIfPresent(Int64.self, forKey: .total) ?? Int64(content.count)
    }
}
