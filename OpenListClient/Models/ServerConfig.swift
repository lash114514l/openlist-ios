import Foundation

enum AuthMode: String, Codable, CaseIterable, Identifiable {
    case guest
    case password
    case token

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .guest: return "游客模式"
        case .password: return "账号密码"
        case .token: return "Token 直连"
        }
    }
}

struct ServerConfig: Identifiable, Codable, Equatable, Hashable {
    var id: UUID = UUID()
    var name: String
    var baseURLString: String
    var authMode: AuthMode
    var username: String = ""
    var rootPath: String = "/"
    var siteTitle: String?
    var serverVersion: String?
    var allowMediaLibrary: Bool = false

    var baseURL: URL? {
        PathUtils.normalizeServerBaseURL(baseURLString)
    }

    var displayName: String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { return trimmed }
        if let siteTitle, !siteTitle.isEmpty { return siteTitle }
        return baseURL?.host ?? baseURLString
    }
}
