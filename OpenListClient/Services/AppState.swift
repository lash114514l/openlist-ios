import Foundation
import SwiftUI
import UIKit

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
    @Published var pairSiblingVideoCovers: Bool {
        didSet { UserDefaults.standard.set(pairSiblingVideoCovers, forKey: Keys.pairSiblingVideoCovers) }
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
    @Published var allowsCellularOfflineDownload: Bool {
        didSet { UserDefaults.standard.set(allowsCellularOfflineDownload, forKey: Keys.allowsCellularOfflineDownload) }
    }
    @Published var notifyDownloadComplete: Bool {
        didSet { UserDefaults.standard.set(notifyDownloadComplete, forKey: Keys.notifyDownloadComplete) }
    }

    // Session-scoped folder passwords: serverID|path -> password
    private var folderPasswords: [String: String] = [:]
    // In-memory Keychain caches so 120Hz scrolling never issues blocking XPC calls per cell.
    private var tokenCache: [UUID: String] = [:]
    private var tokenCacheLoaded: Set<UUID> = []
    private var cryptPasswordCache: [UUID: String] = [:]
    private var cryptSaltCache: [UUID: String] = [:]
    // O(1) lookup structures decoupled from @Published notifications.
    private var favoriteIDSet: Set<String> = []
    private var latestHistoryByID: [String: WatchHistoryItem] = [:]
    private let persistQueue = DispatchQueue(label: "com.openlistclient.appstate.persist", qos: .utility)
    private var historyPersistWorkItem: DispatchWorkItem?
    private var pendingHistorySnapshot: [WatchHistoryItem]?
    private let lifecycleObserverBag = LifecycleObserverBag()

    private typealias Keys = AppStorageKeys

    init() {
        let ud = UserDefaults.standard
        layoutMode = BrowserLayoutMode(rawValue: ud.string(forKey: Keys.layoutMode) ?? "") ?? .grid
        sortField = SortField(rawValue: ud.string(forKey: Keys.sortField) ?? "") ?? .name
        sortAscending = ud.object(forKey: Keys.sortAscending) as? Bool ?? true
        autoExtractVideoCover = ud.object(forKey: Keys.autoExtractVideoCover) as? Bool ?? true
        pairSiblingVideoCovers = ud.object(forKey: Keys.pairSiblingVideoCovers) as? Bool ?? true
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
        allowsCellularOfflineDownload = ud.object(forKey: Keys.allowsCellularOfflineDownload) as? Bool ?? true
        notifyDownloadComplete = ud.object(forKey: Keys.notifyDownloadComplete) as? Bool ?? true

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
            latestHistoryByID = Dictionary(decoded.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        }
        if let data = ud.data(forKey: Keys.favorites),
           let decoded = try? JSONDecoder().decode([FavoriteItem].self, from: data) {
            favorites = decoded
            favoriteIDSet = Set(decoded.map(\.id))
        }
        if let data = ud.data(forKey: Keys.cryptProfiles),
           let decoded = try? JSONDecoder().decode([CryptProfile].self, from: data) {
            cryptProfiles = decoded
        }

        let nc = NotificationCenter.default
        let names: [Notification.Name] = [
            UIApplication.willResignActiveNotification,
            UIApplication.didEnterBackgroundNotification
        ]
        lifecycleObserverBag.store(names.map { name in
            nc.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in
                    self?.flushPendingHistory()
                }
            }
        })

        let scrubObserverID = AppLockManager.shared.addLockScrubObserver { [weak self] in
            self?.clearInMemoryCredentialCaches()
        }
        lifecycleObserverBag.addCleanup {
            Task { @MainActor in
                AppLockManager.shared.removeLockScrubObserver(scrubObserverID)
            }
        }
    }

    /// Scrubs all in-memory credential caches (auth tokens, Crypt passwords/salts, folder passwords) on AppLock lock.
    /// Persisted Keychain credentials reload lazily on demand after unlock.
    func clearInMemoryCredentialCaches() {
        tokenCache.removeAll()
        tokenCacheLoaded.removeAll()
        cryptPasswordCache.removeAll()
        cryptSaltCache.removeAll()
        folderPasswords.removeAll()
    }

    var activeServer: ServerConfig? {
        guard let activeServerID else { return servers.first }
        return servers.first(where: { $0.id == activeServerID }) ?? servers.first
    }

    func token(for server: ServerConfig) -> String? {
        guard server.authMode != .guest else { return nil }
        if tokenCacheLoaded.contains(server.id) {
            return tokenCache[server.id]
        }
        switch KeychainStore.getResult(KeychainStore.tokenKey(serverID: server.id)) {
        case .found(let fetched):
            tokenCacheLoaded.insert(server.id)
            tokenCache[server.id] = fetched
            return fetched
        case .notFound:
            tokenCacheLoaded.insert(server.id)
            tokenCache.removeValue(forKey: server.id)
            return nil
        case .error:
            // Do not cache transient Keychain errors (e.g. device locked) so subsequent reads retry.
            return nil
        }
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
            tokenCache.removeValue(forKey: config.id)
            tokenCacheLoaded.insert(config.id)
        } else {
            if config.authMode == .token {
                KeychainStore.delete(KeychainStore.passwordKey(serverID: config.id))
            }
            if let token {
                let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmed.isEmpty {
                    KeychainStore.delete(KeychainStore.tokenKey(serverID: config.id))
                    tokenCache.removeValue(forKey: config.id)
                } else {
                    KeychainStore.set(trimmed, for: KeychainStore.tokenKey(serverID: config.id))
                    tokenCache[config.id] = trimmed
                }
                tokenCacheLoaded.insert(config.id)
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
        Task {
            await DirectLinkCache.shared.clearAll()
            await ThumbnailLoader.shared.resetFailures()
        }
    }

    func updateToken(_ token: String, for serverID: UUID) {
        KeychainStore.set(token, for: KeychainStore.tokenKey(serverID: serverID))
        tokenCache[serverID] = token
        tokenCacheLoaded.insert(serverID)
        objectWillChange.send()
        Task {
            await DirectLinkCache.shared.clearAll()
            await ThumbnailLoader.shared.resetFailures()
        }
    }

    func deleteServer(_ config: ServerConfig) {
        if AudioPlayerManager.shared.currentTrack?.serverID == config.id
            || AudioPlayerManager.shared.queue.contains(where: { $0.serverID == config.id }) {
            AudioPlayerManager.shared.stop()
        }

        servers.removeAll { $0.id == config.id }
        KeychainStore.delete(KeychainStore.tokenKey(serverID: config.id))
        KeychainStore.delete(KeychainStore.passwordKey(serverID: config.id))
        tokenCache.removeValue(forKey: config.id)
        tokenCacheLoaded.remove(config.id)
        let removedProfiles = cryptProfiles.filter { $0.serverID == config.id }
        for p in removedProfiles {
            KeychainStore.delete(KeychainStore.cryptPasswordKey(profileID: p.id))
            KeychainStore.delete(KeychainStore.cryptSaltKey(profileID: p.id))
            cryptPasswordCache.removeValue(forKey: p.id)
            cryptSaltCache.removeValue(forKey: p.id)
        }
        cryptProfiles.removeAll { $0.serverID == config.id }
        if !removedProfiles.isEmpty {
            RcloneCryptEngine.clearCache()
            let removedIDs = removedProfiles.map(\.id)
            Task(priority: .utility) {
                for pid in removedIDs {
                    await EncryptedVaultIndex.shared.clearProfile(profileID: pid)
                }
            }
        }
        persistCryptProfiles()

        // Prune history and favorites belonging to the deleted server.
        historyPersistWorkItem?.cancel()
        historyPersistWorkItem = nil
        pendingHistorySnapshot = nil
        history.removeAll { $0.serverID == config.id }
        latestHistoryByID = latestHistoryByID.filter { $0.value.serverID != config.id }
        persistHistory()

        favorites.removeAll { $0.serverID == config.id }
        favoriteIDSet = Set(favorites.map(\.id))
        persistFavorites()

        let prefix = "\(config.id.uuidString)|"
        folderPasswords = folderPasswords.filter { !$0.key.hasPrefix(prefix) }
        if activeServerID == config.id {
            activeServerID = servers.first?.id
        }
        persistServers()
        Task {
            await DirectLinkCache.shared.clearAll()
            await ThumbnailLoader.shared.resetFailures()
        }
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
        durationSeconds: Double = 0,
        resetPosition: Bool = false
    ) {
        let normalized = PathUtils.normalizePath(path)
        let id = "\(server.id.uuidString)|\(normalized)"
        let existing = latestHistoryByID[id] ?? history.first(where: { $0.id == id })
        let nextPos: Double = resetPosition ? 0 : (positionSeconds > 0 ? positionSeconds : (existing?.positionSeconds ?? 0))
        let nextDur = durationSeconds > 0 ? durationSeconds : (existing?.durationSeconds ?? 0)
        let updated = WatchHistoryItem(
            serverID: server.id,
            serverName: server.displayName,
            path: normalized,
            name: object.name,
            size: object.size,
            isVideo: object.isVideo,
            thumb: object.thumb.isEmpty ? (existing?.thumb ?? "") : object.thumb,
            sign: object.sign.isEmpty ? (existing?.sign ?? "") : object.sign,
            positionSeconds: nextPos,
            durationSeconds: nextDur,
            lastOpenedAt: Date()
        )
        latestHistoryByID[id] = updated
        // Avoid broadcasting full AppState objectWillChange for tiny periodic ticks on the head item.
        if !resetPosition,
           let head = history.first, head.id == id,
           let dur = (nextDur > 0 ? nextDur : nil),
           abs(nextPos - head.positionSeconds) < max(2.0, dur * 0.015),
           abs(nextDur - head.durationSeconds) < 1.0,
           head.name == updated.name {
            pendingHistorySnapshot = [updated] + history.dropFirst()
            scheduleDebouncedHistoryPersist()
            return
        }
        history.removeAll { $0.id == id }
        history.insert(updated, at: 0)
        if history.count > 100 {
            let trimmed = Array(history.prefix(100))
            history = trimmed
            let retainedIDs = Set(trimmed.map(\.id))
            latestHistoryByID = latestHistoryByID.filter { retainedIDs.contains($0.key) }
        }
        pendingHistorySnapshot = history
        scheduleDebouncedHistoryPersist()
    }

    private func scheduleDebouncedHistoryPersist() {
        historyPersistWorkItem?.cancel()
        let work = DispatchWorkItem { [weak self] in
            Task { @MainActor [weak self] in
                self?.persistHistory()
            }
        }
        historyPersistWorkItem = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2, execute: work)
    }

    func flushPendingHistory() {
        historyPersistWorkItem?.cancel()
        historyPersistWorkItem = nil
        guard pendingHistorySnapshot != nil else { return }
        persistHistory()
    }

    private func persistHistory() {
        let snapshot = pendingHistorySnapshot ?? history
        pendingHistorySnapshot = nil
        persistQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                UserDefaults.standard.set(data, forKey: Keys.history)
            }
        }
    }

    func playbackProgress(serverID: UUID, path: String) -> WatchHistoryItem? {
        let id = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        return latestHistoryByID[id] ?? history.first(where: { $0.id == id })
    }

    func clearHistory() {
        historyPersistWorkItem?.cancel()
        historyPersistWorkItem = nil
        pendingHistorySnapshot = nil
        history.removeAll()
        latestHistoryByID.removeAll()
        persistHistory()
    }

    func removeHistoryItem(_ item: WatchHistoryItem) {
        historyPersistWorkItem?.cancel()
        historyPersistWorkItem = nil
        pendingHistorySnapshot = nil
        history.removeAll { $0.id == item.id }
        latestHistoryByID.removeValue(forKey: item.id)
        persistHistory()
    }

    func isFavorite(serverID: UUID, path: String, isFolder: Bool) -> Bool {
        let normalized = PathUtils.normalizePath(path)
        let id = "\(serverID.uuidString)|\(isFolder ? "D" : "F")|\(normalized)"
        return favoriteIDSet.contains(id)
    }

    @discardableResult
    func toggleFavorite(server: ServerConfig, path: String, object: OpenListObject) -> Bool {
        let normalized = PathUtils.normalizePath(path)
        let id = "\(server.id.uuidString)|\(object.isFolder ? "D" : "F")|\(normalized)"
        if let idx = favorites.firstIndex(where: { $0.id == id }) {
            favorites.remove(at: idx)
            favoriteIDSet.remove(id)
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
        favoriteIDSet.insert(id)
        persistFavorites()
        return true
    }

    func removeFavorite(_ item: FavoriteItem) {
        favorites.removeAll { $0.id == item.id }
        favoriteIDSet.remove(item.id)
        persistFavorites()
    }

    func clearFavorites() {
        favorites.removeAll()
        favoriteIDSet.removeAll()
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
                cryptPasswordCache[profile.id] = ""
            } else {
                KeychainStore.set(password, for: KeychainStore.cryptPasswordKey(profileID: profile.id))
                cryptPasswordCache[profile.id] = password
            }
        }
        if let salt {
            if salt.isEmpty {
                KeychainStore.delete(KeychainStore.cryptSaltKey(profileID: profile.id))
                cryptSaltCache[profile.id] = ""
            } else {
                KeychainStore.set(salt, for: KeychainStore.cryptSaltKey(profileID: profile.id))
                cryptSaltCache[profile.id] = salt
            }
        }
        RcloneCryptEngine.clearCache()
        persistCryptProfiles()
        Task { await DirectLinkCache.shared.clearAll() }
    }

    func deleteCryptProfile(_ profile: CryptProfile) {
        cryptProfiles.removeAll { $0.id == profile.id }
        KeychainStore.delete(KeychainStore.cryptPasswordKey(profileID: profile.id))
        KeychainStore.delete(KeychainStore.cryptSaltKey(profileID: profile.id))
        cryptPasswordCache.removeValue(forKey: profile.id)
        cryptSaltCache.removeValue(forKey: profile.id)
        RcloneCryptEngine.clearCache()
        persistCryptProfiles()
        Task {
            await DirectLinkCache.shared.clearAll()
            await EncryptedVaultIndex.shared.clearProfile(profileID: profile.id)
        }
    }

    func cryptPassword(for profileID: UUID) -> String {
        if let cached = cryptPasswordCache[profileID] { return cached }
        switch KeychainStore.getResult(KeychainStore.cryptPasswordKey(profileID: profileID)) {
        case .found(let fetched):
            cryptPasswordCache[profileID] = fetched
            return fetched
        case .notFound:
            cryptPasswordCache[profileID] = ""
            return ""
        case .error:
            return ""
        }
    }

    func cryptSalt(for profileID: UUID) -> String {
        if let cached = cryptSaltCache[profileID] { return cached }
        switch KeychainStore.getResult(KeychainStore.cryptSaltKey(profileID: profileID)) {
        case .found(let fetched):
            cryptSaltCache[profileID] = fetched
            return fetched
        case .notFound:
            cryptSaltCache[profileID] = ""
            return ""
        case .error:
            return ""
        }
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
        let mountMatch = matchingCryptProfile(serverID: server.id, path: path)
        let remoteMatch = matchingCryptRemoteProfile(serverID: server.id, path: path)
        let profile: CryptProfile?
        switch (mountMatch, remoteMatch) {
        case let (m?, r?):
            profile = m.normalizedMountPath.count >= r.normalizedRemotePath.count ? m : r
        case let (m?, nil):
            profile = m
        case let (nil, r?):
            profile = r
        case (nil, nil):
            profile = nil
        }
        guard let profile else { return nil }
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
        let snapshot = cryptProfiles
        persistQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                UserDefaults.standard.set(data, forKey: Keys.cryptProfiles)
            }
        }
    }

    private func persistServers() {
        let snapshot = servers
        let activeID = activeServerID
        persistQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                UserDefaults.standard.set(data, forKey: Keys.servers)
            }
            if let activeID {
                UserDefaults.standard.set(activeID.uuidString, forKey: Keys.activeServerID)
            } else {
                UserDefaults.standard.removeObject(forKey: Keys.activeServerID)
            }
        }
    }

    private func persistFavorites() {
        let snapshot = favorites
        persistQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                UserDefaults.standard.set(data, forKey: Keys.favorites)
            }
        }
    }
}

private final class LifecycleObserverBag: @unchecked Sendable {
    private let lock = NSLock()
    private var observers: [NSObjectProtocol] = []
    private var cleanupHandlers: [@Sendable () -> Void] = []

    func store(_ items: [NSObjectProtocol]) {
        lock.lock()
        observers.append(contentsOf: items)
        lock.unlock()
    }

    func addCleanup(_ handler: @escaping @Sendable () -> Void) {
        lock.lock()
        cleanupHandlers.append(handler)
        lock.unlock()
    }

    deinit {
        lock.lock()
        let toRemove = observers
        let handlers = cleanupHandlers
        observers.removeAll()
        cleanupHandlers.removeAll()
        lock.unlock()
        for observer in toRemove {
            NotificationCenter.default.removeObserver(observer)
        }
        for handler in handlers {
            handler()
        }
    }
}
