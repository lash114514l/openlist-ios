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

    var id: String { "\(isDir ? "D" : "F")|\(name)" }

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
        type: Int = 0
    ) {
        self.name = name
        self.size = size
        self.isDir = isDir
        self.modified = modified
        self.created = created
        self.sign = sign
        self.thumb = thumb
        self.type = type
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

    var isFolder: Bool {
        isDir || type == OpenListFileKind.folder.rawValue
    }

    var isVideo: Bool {
        guard !isFolder else { return false }
        if type == OpenListFileKind.video.rawValue { return true }
        return PathUtils.videoExtensions.contains(fileExtension)
    }

    var isImage: Bool {
        guard !isFolder else { return false }
        if type == OpenListFileKind.image.rawValue { return true }
        return PathUtils.imageExtensions.contains(fileExtension)
    }

    var isAudio: Bool {
        guard !isFolder else { return false }
        return type == OpenListFileKind.audio.rawValue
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
