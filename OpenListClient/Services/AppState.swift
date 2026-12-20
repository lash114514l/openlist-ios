import Foundation
import SwiftUI

struct CryptDirectContext: Sendable {
    let server: ServerConfig
    let adminToken: String?
    let profile: CryptProfile
    let password: String
    let salt: String
}

@MainActor
final class AppState: ObservableObject {
    @Published var servers: [ServerConfig] = []
    @Published var activeServerID: UUID?
    @Published var history: [WatchHistoryItem] = []
    @Published var favorites: [FavoriteItem] = []
    @Published var cryptProfiles: [CryptProfile] = []
    @Published var thumbRefreshVersion: Int = 0

    // Preferences persisted in UserDefaults
    @Published var layoutMode: BrowserLayoutMode {
        didSet { UserDefaults.standard.set(layoutMode.rawValue, forKey: Keys.layoutMode) }
    }
    @Published var sortField: SortField {
        didSet { UserDefaults.standard.set(sortField.rawValue, forKey: Keys.sortField) }
    }
    @Published var sortAscending: Bool {
        didSet { UserDefaults.standard.set(sortAscending, forKey: Keys.sortAscending) }
    }
    @Published var autoExtractVideoCover: Bool {
        didSet { UserDefaults.standard.set(autoExtractVideoCover, forKey: Keys.autoExtractVideoCover) }
    }
    @Published var videoThumbFraction: Double {
        didSet { UserDefaults.standard.set(videoThumbFraction, forKey: Keys.videoThumbFraction) }
    }
    @Published var preferredPlayer: ExternalPlayerApp {
        didSet { UserDefaults.standard.set(preferredPlayer.rawValue, forKey: Keys.preferredPlayer) }
    }
    @Published var builtInPlayerEngine: BuiltInPlayerEngine {
        didSet { UserDefaults.standard.set(builtInPlayerEngine.rawValue, forKey: Keys.builtInPlayerEngine) }
    }
    @Published var autoResumePlayback: Bool {
        didSet { UserDefaults.standard.set(autoResumePlayback, forKey: Keys.autoResumePlayback) }
    }
    @Published var autoPlayNext: Bool {
        didSet { UserDefaults.standard.set(autoPlayNext, forKey: Keys.autoPlayNext) }
    }
    @Published var autoTryTranscode: Bool {
        didSet { UserDefaults.standard.set(autoTryTranscode, forKey: Keys.autoTryTranscode) }
    }
    @Published var autoLoadSubtitles: Bool {
        didSet { UserDefaults.standard.set(autoLoadSubtitles, forKey: Keys.autoLoadSubtitles) }
    }
    @Published var slideshowIntervalSeconds: Double {
        didSet { UserDefaults.standard.set(slideshowIntervalSeconds, forKey: Keys.slideshowIntervalSeconds) }
    }
    @Published var subtitleFontScale: Double {
        didSet { UserDefaults.standard.set(subtitleFontScale, forKey: Keys.subtitleFontScale) }
    }
    @Published var gridColumnCount: Int {
        didSet { UserDefaults.standard.set(gridColumnCount, forKey: Keys.gridColumnCount) }
    }
    @Published var compactMediaWall: Bool {
        didSet { UserDefaults.standard.set(compactMediaWall, forKey: Keys.compactMediaWall) }
    }
    @Published var textPreviewFontSize: Double {
        didSet { UserDefaults.standard.set(textPreviewFontSize, forKey: Keys.textPreviewFontSize) }
    }
    @Published var textPreviewWrapLines: Bool {
        didSet { UserDefaults.standard.set(textPreviewWrapLines, forKey: Keys.textPreviewWrapLines) }
    }
    @Published var allowWebPreviewJS: Bool {
        didSet { UserDefaults.standard.set(allowWebPreviewJS, forKey: Keys.allowWebPreviewJS) }
    }

    // Session-scoped folder passwords: serverID|path -> password
    private var folderPasswords: [String: String] = [:]

    private enum Keys {
        static let servers = "openlist.servers.v1"
        static let activeServerID = "openlist.activeServerID.v1"
        static let history = "openlist.history.v1"
        static let favorites = "openlist.favorites.v1"
        static let cryptProfiles = "openlist.cryptProfiles.v1"
        static let layoutMode = "openlist.layoutMode"
        static let sortField = "openlist.sortField"
        static let sortAscending = "openlist.sortAscending"
        static let autoExtractVideoCover = "openlist.autoExtractVideoCover"
        static let videoThumbFraction = "openlist.videoThumbFraction"
        static let preferredPlayer = "openlist.preferredPlayer"
        static let builtInPlayerEngine = "openlist.builtInPlayerEngine"
        static let autoResumePlayback = "openlist.autoResumePlayback"
        static let autoPlayNext = "openlist.autoPlayNext"
        static let autoTryTranscode = "openlist.autoTryTranscode"
        static let autoLoadSubtitles = "openlist.autoLoadSubtitles"
        static let slideshowIntervalSeconds = "openlist.slideshowIntervalSeconds"
        static let subtitleFontScale = "openlist.subtitleFontScale"
        static let gridColumnCount = "openlist.gridColumnCount"
        static let compactMediaWall = "openlist.compactMediaWall"
        static let textPreviewFontSize = "openlist.textPreviewFontSize"
        static let textPreviewWrapLines = "openlist.textPreviewWrapLines"
        static let allowWebPreviewJS = "openlist.allowWebPreviewJS"
    }

    init() {
        let ud = UserDefaults.standard
        layoutMode = BrowserLayoutMode(rawValue: ud.string(forKey: Keys.layoutMode) ?? "") ?? .grid
        sortField = SortField(rawValue: ud.string(forKey: Keys.sortField) ?? "") ?? .name
        sortAscending = ud.object(forKey: Keys.sortAscending) as? Bool ?? true
        autoExtractVideoCover = ud.object(forKey: Keys.autoExtractVideoCover) as? Bool ?? true
        let savedFraction = ud.double(forKey: Keys.videoThumbFraction)
        videoThumbFraction = savedFraction > 0 ? savedFraction : 0.1
        preferredPlayer = ExternalPlayerApp(rawValue: ud.string(forKey: Keys.preferredPlayer) ?? "") ?? .system
        builtInPlayerEngine = BuiltInPlayerEngine(rawValue: ud.string(forKey: Keys.builtInPlayerEngine) ?? "") ?? .aether
        autoResumePlayback = ud.object(forKey: Keys.autoResumePlayback) as? Bool ?? true
        autoPlayNext = ud.object(forKey: Keys.autoPlayNext) as? Bool ?? true
        autoTryTranscode = ud.object(forKey: Keys.autoTryTranscode) as? Bool ?? true
        autoLoadSubtitles = ud.object(forKey: Keys.autoLoadSubtitles) as? Bool ?? true
        let savedSlide = ud.double(forKey: Keys.slideshowIntervalSeconds)
        slideshowIntervalSeconds = savedSlide >= 2 ? savedSlide : 4.0
        let savedSubScale = ud.double(forKey: Keys.subtitleFontScale)
        subtitleFontScale = savedSubScale >= 0.7 ? savedSubScale : 1.0
        let savedCols = ud.integer(forKey: Keys.gridColumnCount)
        gridColumnCount = (2...4).contains(savedCols) ? savedCols : 2
        compactMediaWall = ud.object(forKey: Keys.compactMediaWall) as? Bool ?? false
        let savedTextSize = ud.double(forKey: Keys.textPreviewFontSize)
        textPreviewFontSize = savedTextSize >= 10 ? savedTextSize : 13.0
        textPreviewWrapLines = ud.object(forKey: Keys.textPreviewWrapLines) as? Bool ?? true
        allowWebPreviewJS = ud.object(forKey: Keys.allowWebPreviewJS) as? Bool ?? false

        if let data = ud.data(forKey: Keys.servers),
           let decoded = try? JSONDecoder().decode([ServerConfig].self, from: data) {
            servers = decoded
        }
        if let rawID = ud.string(forKey: Keys.activeServerID),
           let uuid = UUID(uuidString: rawID),
           servers.contains(where: { $0.id == uuid }) {
            activeServerID = uuid
        } else {
            activeServerID = servers.first?.id
        }
        if let data = ud.data(forKey: Keys.history),
           let decoded = try? JSONDecoder().decode([WatchHistoryItem].self, from: data) {
            history = decoded
        }
        if let data = ud.data(forKey: Keys.favorites),
           let decoded = try? JSONDecoder().decode([FavoriteItem].self, from: data) {
            favorites = decoded
        }
        if let data = ud.data(forKey: Keys.cryptProfiles),
           let decoded = try? JSONDecoder().decode([CryptProfile].self, from: data) {
            cryptProfiles = decoded
        }
    }

    var activeServer: ServerConfig? {
        guard let activeServerID else { return servers.first }
        return servers.first(where: { $0.id == activeServerID }) ?? servers.first
    }

    func token(for server: ServerConfig) -> String? {
        guard server.authMode != .guest else { return nil }
        return KeychainStore.get(KeychainStore.tokenKey(serverID: server.id))
    }

    func api(for server: ServerConfig) -> OpenListAPI? {
        guard let baseURL = server.baseURL else { return nil }
        return OpenListAPI(baseURL: baseURL, token: token(for: server))
    }

    func saveServer(_ config: ServerConfig, token: String?, password: String?) {
        if let idx = servers.firstIndex(where: { $0.id == config.id }) {
            servers[idx] = config
        } else {
            servers.append(config)
        }
        if config.authMode == .guest {
            KeychainStore.delete(KeychainStore.tokenKey(serverID: config.id))
            KeychainStore.delete(KeychainStore.passwordKey(serverID: config.id))
        } else {
            if config.authMode == .token {
                KeychainStore.delete(KeychainStore.passwordKey(serverID: config.id))
            }
            if let token {
                let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmed.isEmpty {
                    KeychainStore.delete(KeychainStore.tokenKey(serverID: config.id))
                } else {
                    KeychainStore.set(trimmed, for: KeychainStore.tokenKey(serverID: config.id))
                }
            }
            if let password, config.authMode == .password {
                if password.isEmpty {
                    KeychainStore.delete(KeychainStore.passwordKey(serverID: config.id))
                } else {
                    KeychainStore.set(password, for: KeychainStore.passwordKey(serverID: config.id))
                }
            }
        }
        activeServerID = config.id
        persistServers()
    }

    func updateToken(_ token: String, for serverID: UUID) {
        KeychainStore.set(token, for: KeychainStore.tokenKey(serverID: serverID))
        objectWillChange.send()
    }

    func deleteServer(_ config: ServerConfig) {
        servers.removeAll { $0.id == config.id }
        KeychainStore.delete(KeychainStore.tokenKey(serverID: config.id))
        KeychainStore.delete(KeychainStore.passwordKey(serverID: config.id))
        let removedProfiles = cryptProfiles.filter { $0.serverID == config.id }
        for p in removedProfiles {
            KeychainStore.delete(KeychainStore.cryptPasswordKey(profileID: p.id))
            KeychainStore.delete(KeychainStore.cryptSaltKey(profileID: p.id))
        }
        cryptProfiles.removeAll { $0.serverID == config.id }
        persistCryptProfiles()
        let prefix = "\(config.id.uuidString)|"
        folderPasswords = folderPasswords.filter { !$0.key.hasPrefix(prefix) }
        if activeServerID == config.id {
            activeServerID = servers.first?.id
        }
        persistServers()
    }

    func selectServer(_ config: ServerConfig) {
        activeServerID = config.id
        UserDefaults.standard.set(config.id.uuidString, forKey: Keys.activeServerID)
    }

    func savedPassword(for serverID: UUID) -> String? {
        KeychainStore.get(KeychainStore.passwordKey(serverID: serverID))
    }

    func folderPassword(serverID: UUID, path: String) -> String {
        let normalized = PathUtils.normalizePath(path)
        if let exact = folderPasswords["\(serverID.uuidString)|\(normalized)"] {
            return exact
        }
        var current = normalized
        while current != "/" {
            current = PathUtils.parentDirectory(of: current)
            if let inherited = folderPasswords["\(serverID.uuidString)|\(current)"] {
                return inherited
            }
        }
        return ""
    }

    func setFolderPassword(_ password: String, serverID: UUID, path: String) {
        let key = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        if password.isEmpty {
            folderPasswords.removeValue(forKey: key)
        } else {
            folderPasswords[key] = password
        }
    }

    func recordHistory(
        server: ServerConfig,
        path: String,
        object: OpenListObject,
        positionSeconds: Double = 0,
        durationSeconds: Double = 0
    ) {
        let normalized = PathUtils.normalizePath(path)
        let id = "\(server.id.uuidString)|\(normalized)"
        let existing = history.first(where: { $0.id == id })
        let updated = WatchHistoryItem(
            serverID: server.id,
            serverName: server.displayName,
            path: normalized,
            name: object.name,
            size: object.size,
            isVideo: object.isVideo,
            thumb: object.thumb.isEmpty ? (existing?.thumb ?? "") : object.thumb,
            sign: object.sign.isEmpty ? (existing?.sign ?? "") : object.sign,
            positionSeconds: positionSeconds > 0 ? positionSeconds : (existing?.positionSeconds ?? 0),
            durationSeconds: durationSeconds > 0 ? durationSeconds : (existing?.durationSeconds ?? 0),
            lastOpenedAt: Date()
        )
        history.removeAll { $0.id == id }
        history.insert(updated, at: 0)
        if history.count > 100 {
            history = Array(history.prefix(100))
        }
        persistHistory()
    }

    func playbackProgress(serverID: UUID, path: String) -> WatchHistoryItem? {
        let id = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        return history.first(where: { $0.id == id })
    }

    func clearHistory() {
        history.removeAll()
        persistHistory()
    }

    func removeHistoryItem(_ item: WatchHistoryItem) {
        history.removeAll { $0.id == item.id }
        persistHistory()
    }

    func isFavorite(serverID: UUID, path: String, isFolder: Bool) -> Bool {
        let normalized = PathUtils.normalizePath(path)
        let id = "\(serverID.uuidString)|\(isFolder ? "D" : "F")|\(normalized)"
        return favorites.contains(where: { $0.id == id })
    }

    @discardableResult
    func toggleFavorite(server: ServerConfig, path: String, object: OpenListObject) -> Bool {
        let normalized = PathUtils.normalizePath(path)
        let id = "\(server.id.uuidString)|\(object.isFolder ? "D" : "F")|\(normalized)"
        if let idx = favorites.firstIndex(where: { $0.id == id }) {
            favorites.remove(at: idx)
            persistFavorites()
            return false
        }
        let item = FavoriteItem(
            serverID: server.id,
            serverName: server.displayName,
            path: normalized,
            name: object.name,
            size: object.size,
            isFolder: object.isFolder,
            isVideo: object.isVideo,
            isImage: object.isImage,
            thumb: object.thumb,
            sign: object.sign,
            addedAt: Date()
        )
        favorites.insert(item, at: 0)
        persistFavorites()
        return true
    }

    func removeFavorite(_ item: FavoriteItem) {
        favorites.removeAll { $0.id == item.id }
        persistFavorites()
    }

    func clearFavorites() {
        favorites.removeAll()
        persistFavorites()
    }

    func saveCryptProfile(_ profile: CryptProfile, password: String?, salt: String?) {
        if let idx = cryptProfiles.firstIndex(where: { $0.id == profile.id }) {
            cryptProfiles[idx] = profile
        } else {
            cryptProfiles.append(profile)
        }
        if let password {
            if password.isEmpty {
                KeychainStore.delete(KeychainStore.cryptPasswordKey(profileID: profile.id))
            } else {
                KeychainStore.set(password, for: KeychainStore.cryptPasswordKey(profileID: profile.id))
            }
        }
        if let salt {
            if salt.isEmpty {
                KeychainStore.delete(KeychainStore.cryptSaltKey(profileID: profile.id))
            } else {
                KeychainStore.set(salt, for: KeychainStore.cryptSaltKey(profileID: profile.id))
            }
        }
        RcloneCryptEngine.clearCache()
        persistCryptProfiles()
    }

    func deleteCryptProfile(_ profile: CryptProfile) {
        cryptProfiles.removeAll { $0.id == profile.id }
        KeychainStore.delete(KeychainStore.cryptPasswordKey(profileID: profile.id))
        KeychainStore.delete(KeychainStore.cryptSaltKey(profileID: profile.id))
        RcloneCryptEngine.clearCache()
        persistCryptProfiles()
    }

    func cryptPassword(for profileID: UUID) -> String {
        KeychainStore.get(KeychainStore.cryptPasswordKey(profileID: profileID)) ?? ""
    }

    func cryptSalt(for profileID: UUID) -> String {
        KeychainStore.get(KeychainStore.cryptSaltKey(profileID: profileID)) ?? ""
    }

    func matchingCryptProfile(serverID: UUID, path: String) -> CryptProfile? {
        cryptProfiles
            .filter { $0.isEnabled && $0.serverID == serverID && $0.relativePath(for: path) != nil }
            .max(by: { $0.normalizedMountPath.count < $1.normalizedMountPath.count })
    }

    func matchingCryptRemoteProfile(serverID: UUID, path: String) -> CryptProfile? {
        cryptProfiles
            .filter { $0.isEnabled && $0.serverID == serverID && $0.remoteRelativePath(for: path) != nil }
            .max(by: { $0.normalizedRemotePath.count < $1.normalizedRemotePath.count })
    }

    func cryptContext(for server: ServerConfig, path: String) -> CryptDirectContext? {
        guard let profile = matchingCryptProfile(serverID: server.id, path: path)
                ?? matchingCryptRemoteProfile(serverID: server.id, path: path) else { return nil }
        let pw = cryptPassword(for: profile.id)
        let salt = cryptSalt(for: profile.id)
        return CryptDirectContext(
            server: server,
            adminToken: token(for: server),
            profile: profile,
            password: pw,
            salt: salt
        )
    }

    func bumpThumbRefreshVersion() {
        thumbRefreshVersion += 1
    }

    private func persistCryptProfiles() {
        if let data = try? JSONEncoder().encode(cryptProfiles) {
            UserDefaults.standard.set(data, forKey: Keys.cryptProfiles)
        }
    }

    private func persistServers() {
        if let data = try? JSONEncoder().encode(servers) {
            UserDefaults.standard.set(data, forKey: Keys.servers)
        }
        if let activeServerID {
            UserDefaults.standard.set(activeServerID.uuidString, forKey: Keys.activeServerID)
        } else {
            UserDefaults.standard.removeObject(forKey: Keys.activeServerID)
        }
    }

    private func persistHistory() {
        if let data = try? JSONEncoder().encode(history) {
            UserDefaults.standard.set(data, forKey: Keys.history)
        }
    }

    private func persistFavorites() {
        if let data = try? JSONEncoder().encode(favorites) {
            UserDefaults.standard.set(data, forKey: Keys.favorites)
        }
    }
}
