import Foundation
import CryptoKit
import SwiftUI
import UIKit
@preconcurrency import UserNotifications

struct OfflineFileRecord: Identifiable, Codable, Equatable {
    var id: String { "\(serverID.uuidString)|\(path)" }
    let serverID: UUID
    let serverName: String
    let path: String
    let name: String
    let fileExtension: String
    let localFileName: String
    let isVideo: Bool
    let isImage: Bool
    let sizeBytes: Int64
    let downloadedAt: Date
}

struct ActiveDownloadTask: Identifiable {
    let id: String
    let name: String
    let isVideo: Bool
    var progress: Double
    var bytesWritten: Int64
    var totalBytes: Int64
    var errorMessage: String?
    var isPaused: Bool = false
    var speedBytesPerSecond: Double = 0
    var failedMessage: String? = nil

    var etaSeconds: Double? {
        guard !isPaused, failedMessage == nil, speedBytesPerSecond > 1024, totalBytes > bytesWritten else {
            return nil
        }
        return Double(totalBytes - bytesWritten) / speedBytesPerSecond
    }
}

private struct PausedDownloadRecord: Codable, Equatable {
    let meta: PendingDownloadMeta
    let bytesWritten: Int64
    let totalBytes: Int64
    let resumeFileName: String?
    let isLocalDecrypt: Bool
}

private struct PendingDownloadMeta: Codable, Equatable {
    let jobID: String
    let id: String
    let serverID: UUID
    let serverName: String
    let path: String
    let name: String
    let fileExtension: String
    let isVideo: Bool
    let isImage: Bool
    let expectedSize: Int64
    let cryptProfileID: UUID?
    let cryptRetriedAuth: Bool
    let resumeAttempt: Int
}

private struct PendingDecryptMeta: Codable, Equatable {
    let jobID: String
    let id: String
    let serverID: UUID
    let serverName: String
    let path: String
    let name: String
    let fileExtension: String
    let isVideo: Bool
    let isImage: Bool
    let encryptedFileName: String
    let cryptProfileID: UUID
}

private final class AtomicCancelFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false

    func cancel() {
        lock.lock()
        flag = true
        lock.unlock()
    }

    var isCancelled: Bool {
        lock.lock()
        defer { lock.unlock() }
        return flag
    }
}

private final class BackgroundTaskGuard: @unchecked Sendable {
    private let lock = NSLock()
    private var identifier: UIBackgroundTaskIdentifier = .invalid
    private var expired = false

    func start(name: String, onExpire: (() -> Void)? = nil) {
        let id = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            onExpire?()
            guard let self else { return }
            self.lock.lock()
            self.expired = true
            let toEnd = self.identifier
            self.identifier = .invalid
            self.lock.unlock()
            if toEnd != .invalid {
                Self.endOnMain(toEnd)
            }
        }
        lock.lock()
        if expired {
            lock.unlock()
            if id != .invalid {
                Self.endOnMain(id)
            }
            return
        }
        identifier = id
        lock.unlock()
    }

    func end() {
        lock.lock()
        let id = identifier
        identifier = .invalid
        lock.unlock()
        guard id != .invalid else { return }
        Self.endOnMain(id)
    }

    private static func endOnMain(_ id: UIBackgroundTaskIdentifier) {
        if Thread.isMainThread {
            UIApplication.shared.endBackgroundTask(id)
        } else {
            DispatchQueue.main.async {
                UIApplication.shared.endBackgroundTask(id)
            }
        }
    }
}

private final class LockedPathIndex: @unchecked Sendable {
    static let shared = LockedPathIndex()
    private let lock = NSLock()
    private var map: [String: URL] = [:]

    func replace(with newMap: [String: URL]) {
        lock.lock()
        map = newMap
        lock.unlock()
    }

    func url(forKey key: String) -> URL? {
        lock.lock()
        defer { lock.unlock() }
        return map[key]
    }
}

private final class LockedCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var count: Int = 0

    func increment() {
        lock.lock()
        count += 1
        lock.unlock()
    }

    func decrement() -> Int {
        lock.lock()
        count = max(0, count - 1)
        let remaining = count
        lock.unlock()
        return remaining
    }

    var value: Int {
        lock.lock()
        defer { lock.unlock() }
        return count
    }
}

@MainActor
final class OfflineManager: NSObject, ObservableObject, URLSessionDownloadDelegate {
    static let shared = OfflineManager()
    static let backgroundSessionIdentifier = "com.openlistclient.offline.background"

    @Published var files: [OfflineFileRecord] = [] {
        didSet { rebuildLocalPathIndex() }
    }
    @Published var activeDownloads: [ActiveDownloadTask] = []
    @Published var lastErrorMessage: String?

    private let fileManager = FileManager.default
    private let baseDirectory: URL
    private let encTempDirectory: URL
    private let resumeDirectory: URL
    private let indexURL: URL
    private let pendingDownloadsURL: URL
    private let pendingDecryptsURL: URL
    private let pausedDownloadsURL: URL
    private let ioQueue = DispatchQueue(label: "com.openlistclient.offlineio", qos: .utility)
    private let progressThrottle = ProgressThrottle(minInterval: 0.15)
    private var urlSession: URLSession!

    private var pendingDownloads: [String: PendingDownloadMeta] = [:] // jobID -> meta
    private var pendingDecrypts: [String: PendingDecryptMeta] = [:]   // jobID -> meta
    private var pausedDownloads: [String: PausedDownloadRecord] = [:] // recordID -> paused state
    private var taskObjects: [String: URLSessionDownloadTask] = [:]   // recordID -> task
    private var cryptLinkTasks: [String: Task<Void, Never>] = [:]     // recordID -> link fetch task
    private struct PendingAutoResume {
        let task: Task<Void, Never>
        let meta: PendingDownloadMeta
        let resumeData: Data
    }
    private var autoResumeTasks: [String: PendingAutoResume] = [:]    // recordID -> delayed auto-resume
    private let localPathIndexBox = LockedPathIndex.shared
    private var activeDecryptFlags: [String: AtomicCancelFlag] = [:]  // recordID -> cancel flag
    private var activeDecryptTokens: [String: UUID] = [:]             // recordID -> per-attempt token
    private var userCancelledDecryptIDs: Set<String> = []
    private var userPausedDecryptIDs: Set<String> = []
    private var speedSamples: [String: (bytes: Int64, date: Date)] = [:]
    private let bgWorkCounter = LockedCounter()
    private var backgroundEventsFinished: Bool = false
    private var backgroundCompletionHandler: (() -> Void)?

    private static var allowsCellularDownload: Bool {
        UserDefaults.standard.object(forKey: AppStorageKeys.allowsCellularOfflineDownload) as? Bool ?? true
    }

    private static var notifyOnComplete: Bool {
        UserDefaults.standard.object(forKey: AppStorageKeys.notifyDownloadComplete) as? Bool ?? true
    }

    private func requestNotificationPermissionIfNeeded() {
        guard Self.notifyOnComplete else { return }
        let center = UNUserNotificationCenter.current()
        center.getNotificationSettings { settings in
            guard settings.authorizationStatus == .notDetermined else { return }
            center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
        }
    }

    private func postCompletionNotification(name: String, sizeBytes: Int64) {
        guard Self.notifyOnComplete else { return }
        guard UIApplication.shared.applicationState != .active else { return }
        let content = UNMutableNotificationContent()
        content.title = "离线下载完成"
        content.body = "\(name)（\(Formatters.byteCount(sizeBytes))）"
        content.sound = .default
        let req = UNNotificationRequest(identifier: "ol_dl_\(UUID().uuidString)", content: content, trigger: nil)
        UNUserNotificationCenter.current().add(req)
    }

    private override init() {
        let docs = fileManager.urls(for: .documentDirectory, in: .userDomainMask).first!
        baseDirectory = docs.appendingPathComponent("OfflineMedia", isDirectory: true)
        encTempDirectory = baseDirectory.appendingPathComponent(".enc_tmp", isDirectory: true)
        resumeDirectory = baseDirectory.appendingPathComponent(".resume", isDirectory: true)
        indexURL = baseDirectory.appendingPathComponent("index.json")
        pendingDownloadsURL = baseDirectory.appendingPathComponent("pending_downloads.json")
        pendingDecryptsURL = baseDirectory.appendingPathComponent("pending_decrypt.json")
        pausedDownloadsURL = baseDirectory.appendingPathComponent("paused_downloads.json")
        super.init()
        try? fileManager.createDirectory(at: baseDirectory, withIntermediateDirectories: true)
        try? fileManager.createDirectory(at: encTempDirectory, withIntermediateDirectories: true)
        try? fileManager.createDirectory(at: resumeDirectory, withIntermediateDirectories: true)
        for dirURL in [baseDirectory, encTempDirectory, resumeDirectory] {
            var dir = dirURL
            var rv = URLResourceValues()
            rv.isExcludedFromBackup = true
            try? dir.setResourceValues(rv)
            try? FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: dir.path
            )
        }

        let cfg = URLSessionConfiguration.background(withIdentifier: Self.backgroundSessionIdentifier)
        cfg.isDiscretionary = false
        cfg.sessionSendsLaunchEvents = true
        cfg.waitsForConnectivity = true
        cfg.timeoutIntervalForRequest = 60
        cfg.timeoutIntervalForResource = 86400
        urlSession = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)

        loadIndex()
        loadPendingDownloads()
        loadPendingDecrypts()
        loadPausedDownloads()
        reconcileBackgroundTasks()
        resumePendingDecrypts()
    }

    func handleBackgroundEvents(identifier: String, completionHandler: @escaping () -> Void) {
        guard identifier == Self.backgroundSessionIdentifier else {
            completionHandler()
            return
        }
        AppLogger.shared.info("Offline", "Background session events arrived")
        backgroundEventsFinished = false
        backgroundCompletionHandler = completionHandler
    }

    nonisolated private func enterBackgroundWork() {
        bgWorkCounter.increment()
    }

    private func leaveBackgroundWork() {
        let remaining = bgWorkCounter.decrement()
        if remaining == 0 {
            finishBackgroundEventsIfReady()
        }
    }

    private func finishBackgroundEventsIfReady() {
        let remaining = bgWorkCounter.value
        guard backgroundEventsFinished,
              remaining == 0,
              let handler = backgroundCompletionHandler else {
            return
        }
        backgroundCompletionHandler = nil
        backgroundEventsFinished = false
        // Wait for any queued index/metadata JSON writes on ioQueue to flush before notifying iOS.
        ioQueue.async {
            DispatchQueue.main.async {
                handler()
            }
        }
    }

    private func rebuildLocalPathIndex() {
        var map: [String: URL] = [:]
        map.reserveCapacity(files.count)
        for rec in files {
            map[rec.id] = baseDirectory.appendingPathComponent(rec.localFileName)
        }
        localPathIndexBox.replace(with: map)
    }

    /// Thread-safe, zero-FileManager lookup usable off MainActor during fast scrolling.
    nonisolated static func localURLFast(serverID: UUID, path: String) -> URL? {
        let key = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        return LockedPathIndex.shared.url(forKey: key)
    }

    /// Thread-safe, zero-FileManager lookup usable off MainActor during fast scrolling.
    nonisolated func localURLFast(serverID: UUID, path: String) -> URL? {
        Self.localURLFast(serverID: serverID, path: path)
    }

    func localURL(serverID: UUID, path: String) -> URL? {
        let key = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        guard let record = files.first(where: { $0.id == key }) else { return nil }
        let url = baseDirectory.appendingPathComponent(record.localFileName)
        return fileManager.fileExists(atPath: url.path) ? url : nil
    }

    func localURL(for record: OfflineFileRecord) -> URL {
        baseDirectory.appendingPathComponent(record.localFileName)
    }

    func isDownloaded(serverID: UUID, path: String) -> Bool {
        localURL(serverID: serverID, path: path) != nil
    }

    func isDownloading(serverID: UUID, path: String) -> Bool {
        let key = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        return activeDownloads.contains(where: { $0.id == key })
    }

    func enqueue(
        server: ServerConfig,
        path: String,
        object: OpenListObject,
        remoteURL: URL,
        token: String?
    ) {
        let normalized = PathUtils.normalizePath(path)
        let key = "\(server.id.uuidString)|\(normalized)"
        guard !isDownloaded(serverID: server.id, path: normalized),
              !activeDownloads.contains(where: { $0.id == key }) else {
            return
        }

        var request = URLRequest(url: remoteURL)
        request.allowsCellularAccess = Self.allowsCellularDownload
        if let token, !token.isEmpty, let base = server.baseURL, PathUtils.isSameOrigin(remoteURL, base) {
            request.setValue(token, forHTTPHeaderField: "Authorization")
        }
        requestNotificationPermissionIfNeeded()
        let ext = object.fileExtension.isEmpty ? (object.isVideo ? "mp4" : "bin") : object.fileExtension
        let jobID = UUID().uuidString
        let meta = PendingDownloadMeta(
            jobID: jobID,
            id: key,
            serverID: server.id,
            serverName: server.displayName,
            path: normalized,
            name: object.name,
            fileExtension: ext,
            isVideo: object.isVideo,
            isImage: object.isImage,
            expectedSize: object.size,
            cryptProfileID: nil,
            cryptRetriedAuth: false,
            resumeAttempt: 0
        )
        submitBackgroundDownload(request: request, meta: meta)
        AppLogger.shared.info("Offline", "Enqueue BG name=\(object.name) path=\(normalized) url=\(AppLogger.safeURLString(remoteURL))")
    }

    /// Downloads the encrypted file directly from Google Drive (or other Range-capable upstream
    /// returned by `/api/fs/link`) using iOS background `URLSession` (`nsurlsessiond`), so downloads
    /// keep running at full speed when the screen locks or the app goes to background.
    /// After completion, streams disk-to-disk rclone Crypt decryption locally with zero VPS bytes.
    func enqueueCryptDirect(
        server: ServerConfig,
        path: String,
        object: OpenListObject,
        cryptContext: CryptDirectContext
    ) {
        let normalized = PathUtils.normalizePath(path)
        let key = "\(server.id.uuidString)|\(normalized)"
        guard !isDownloaded(serverID: server.id, path: normalized),
              !activeDownloads.contains(where: { $0.id == key }) else {
            return
        }
        let ext = object.fileExtension.isEmpty ? (object.isVideo ? "mp4" : "bin") : object.fileExtension
        requestNotificationPermissionIfNeeded()
        activeDownloads.append(ActiveDownloadTask(
            id: key,
            name: object.name,
            isVideo: object.isVideo,
            progress: 0,
            bytesWritten: 0,
            totalBytes: object.size,
            errorMessage: nil
        ))
        AppLogger.shared.info("Offline", "Enqueue Crypt BG name=\(object.name) path=\(normalized)")

        let serverID = server.id
        let serverName = server.displayName
        let objName = object.name
        let objSize = object.size
        let isVideo = object.isVideo
        let isImage = object.isImage

        let encTempDir = self.encTempDirectory

        // Protect the tiny /api/fs/link handoff if the user locks immediately after tapping Download.
        let bgGuard = BackgroundTaskGuard()
        bgGuard.start(name: "OpenListCryptEnqueue")
        let task = Task { [weak self] in
            defer { bgGuard.end() }
            do {
                guard let baseURL = cryptContext.server.baseURL else {
                    throw OpenListAPIError.invalidServerURL
                }
                let profile = cryptContext.profile
                let password = cryptContext.password
                let salt = cryptContext.salt
                guard let engine = await Task.detached(priority: .userInitiated, operation: {
                    RcloneCryptEngine.engine(for: profile, password: password, salt: salt)
                }).value else {
                    throw NSError(domain: "CryptOffline", code: 1, userInfo: [NSLocalizedDescriptionKey: "密钥派生失败"])
                }
                guard let encPath = engine.resolveEncryptedRemotePath(forPath: normalized) else {
                    throw NSError(domain: "CryptOffline", code: 2, userInfo: [NSLocalizedDescriptionKey: "加密路径映射失败"])
                }
                guard !Task.isCancelled else { return }

                // Instant Stream-to-Offline Ciphertext Promotion: reuse complete cached ciphertext with zero network bytes.
                let fileKey = CiphertextBlockStore.fileKey(serverBase: baseURL, remoteEncryptedPath: encPath)
                if let cachedMeta = await CiphertextBlockStore.shared.loadMeta(for: fileKey) {
                    if cachedMeta.isComplete {
                        let pinned = await CiphertextBlockStore.shared.promoteToPinned(fileKey: fileKey)
                        let ctURL = await CiphertextBlockStore.shared.completeCiphertextFileURL(for: fileKey)
                        if let ctURL {
                            let jobID = UUID().uuidString
                            let encName = "\(jobID).enc"
                            let encDest = encTempDir.appendingPathComponent(encName)
                            let copyError = await Task.detached(priority: .utility) { () -> Error? in
                                let fm = FileManager.default
                                do {
                                    try? fm.removeItem(at: encDest)
                                    try fm.copyItem(at: ctURL, to: encDest)
                                    return nil
                                } catch {
                                    try? fm.removeItem(at: encDest)
                                    return error
                                }
                            }.value
                            if pinned {
                                await CiphertextBlockStore.shared.unpin(fileKey: fileKey)
                            }
                            if copyError == nil {
                                if Task.isCancelled {
                                    Task.detached(priority: .utility) {
                                        try? FileManager.default.removeItem(at: encDest)
                                    }
                                    return
                                }
                                let promoted = await MainActor.run { [weak self] () -> Bool in
                                    guard let self else { return false }
                                    self.cryptLinkTasks.removeValue(forKey: key)
                                    guard self.activeDownloads.contains(where: { $0.id == key }) else {
                                        return false
                                    }
                                    let decryptMeta = PendingDecryptMeta(
                                        jobID: jobID,
                                        id: key,
                                        serverID: serverID,
                                        serverName: serverName,
                                        path: normalized,
                                        name: objName,
                                        fileExtension: ext,
                                        isVideo: isVideo,
                                        isImage: isImage,
                                        encryptedFileName: encName,
                                        cryptProfileID: profile.id
                                    )
                                    self.pendingDecrypts[jobID] = decryptMeta
                                    self.savePendingDecrypts()
                                    AppLogger.shared.info(
                                        "Offline",
                                        "Instant stream-to-offline promotion hit name=\(objName) blocks=\(cachedMeta.presentBlockCount)/\(cachedMeta.totalBlocks)"
                                    )
                                    self.startDecrypt(meta: decryptMeta)
                                    return true
                                }
                                if !promoted {
                                    Task.detached(priority: .utility) {
                                        try? FileManager.default.removeItem(at: encDest)
                                    }
                                }
                                return
                            } else if let copyError {
                                AppLogger.shared.warn(
                                    "Offline",
                                    "Stream-to-offline ciphertext copy failed name=\(objName): \(copyError.localizedDescription); falling back to BG download"
                                )
                            }
                        } else if pinned {
                            await CiphertextBlockStore.shared.unpin(fileKey: fileKey)
                        }
                    } else if cachedMeta.presentBlockCount > 0 {
                        AppLogger.shared.info(
                            "Offline",
                            "Partial ciphertext cache hit name=\(objName) blocks=\(cachedMeta.presentBlockCount)/\(cachedMeta.totalBlocks); proceeding with BG download"
                        )
                    }
                }

                guard !Task.isCancelled else { return }
                let request = try await Self.buildCryptDirectRequest(
                    server: cryptContext.server,
                    adminToken: cryptContext.adminToken,
                    virtualPath: normalized,
                    profile: profile,
                    password: password,
                    salt: salt,
                    precomputedEncPath: encPath
                )
                guard !Task.isCancelled else { return }
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    self.cryptLinkTasks.removeValue(forKey: key)
                    guard self.activeDownloads.contains(where: { $0.id == key }) else { return }
                    let jobID = UUID().uuidString
                    let meta = PendingDownloadMeta(
                        jobID: jobID,
                        id: key,
                        serverID: serverID,
                        serverName: serverName,
                        path: normalized,
                        name: objName,
                        fileExtension: ext,
                        isVideo: isVideo,
                        isImage: isImage,
                        expectedSize: objSize,
                        cryptProfileID: profile.id,
                        cryptRetriedAuth: false,
                        resumeAttempt: 0
                    )
                    self.submitBackgroundDownload(request: request, meta: meta, appendUIEntry: false)
                    AppLogger.shared.info("Offline", "Crypt BG task started name=\(objName)")
                }
            } catch {
                let cancelled = Task.isCancelled || (error is CancellationError)
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    self.cryptLinkTasks.removeValue(forKey: key)
                    self.activeDownloads.removeAll { $0.id == key }
                    if !cancelled {
                        self.lastErrorMessage = "「\(objName)」直连加密下载初始化失败：\(error.localizedDescription)"
                        AppLogger.shared.error("Offline", "Crypt enqueue error name=\(objName): \(error.localizedDescription)")
                    }
                }
            }
        }
        cryptLinkTasks[key] = task
    }

    func pauseDownload(id: String) {
        pauseDownloadInternal(id: id, persist: true)
    }

    private func pauseDownloadInternal(id: String, persist: Bool) {
        if let idx = activeDownloads.firstIndex(where: { $0.id == id }), activeDownloads[idx].isPaused {
            return
        }
        // Pause during delayed auto-resume backoff: cancel backoff timer and preserve resumeData.
        if let pendingAuto = autoResumeTasks.removeValue(forKey: id) {
            pendingAuto.task.cancel()
            let meta = pendingAuto.meta
            let written = activeDownloads.first(where: { $0.id == id })?.bytesWritten ?? 0
            let total = max(activeDownloads.first(where: { $0.id == id })?.totalBytes ?? 0, meta.expectedSize)
            if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
                activeDownloads[idx].isPaused = true
                activeDownloads[idx].errorMessage = "已暂停"
            }
            let fname = "\(meta.jobID).resume"
            let dest = resumeDirectory.appendingPathComponent(fname)
            let dataToWrite = pendingAuto.resumeData
            pausedDownloads[id] = PausedDownloadRecord(
                meta: meta,
                bytesWritten: written,
                totalBytes: total,
                resumeFileName: dataToWrite.isEmpty ? nil : fname,
                isLocalDecrypt: false
            )
            if !dataToWrite.isEmpty {
                ioQueue.async {
                    try? dataToWrite.write(to: dest, options: .atomic)
                }
            }
            if persist { savePausedDownloads() }
            return
        }
        // Pause during local Crypt decryption: keep .enc temp file intact so resume is instant.
        if let flag = activeDecryptFlags[id],
           let decMeta = pendingDecrypts.values.first(where: { $0.id == id }) {
            userPausedDecryptIDs.insert(id)
            flag.cancel()
            let written = activeDownloads.first(where: { $0.id == id })?.bytesWritten ?? 0
            let total = activeDownloads.first(where: { $0.id == id })?.totalBytes ?? 0
            let fakeMeta = PendingDownloadMeta(
                jobID: decMeta.jobID,
                id: decMeta.id,
                serverID: decMeta.serverID,
                serverName: decMeta.serverName,
                path: decMeta.path,
                name: decMeta.name,
                fileExtension: decMeta.fileExtension,
                isVideo: decMeta.isVideo,
                isImage: decMeta.isImage,
                expectedSize: total,
                cryptProfileID: decMeta.cryptProfileID,
                cryptRetriedAuth: false,
                resumeAttempt: 0
            )
            pausedDownloads[id] = PausedDownloadRecord(
                meta: fakeMeta,
                bytesWritten: written,
                totalBytes: total,
                resumeFileName: nil,
                isLocalDecrypt: true
            )
            if persist { savePausedDownloads() }
            if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
                activeDownloads[idx].isPaused = true
                activeDownloads[idx].errorMessage = "已暂停（待继续解密）"
            }
            AppLogger.shared.info("Offline", "Paused local decrypt name=\(decMeta.name)")
            return
        }

        // Pause during Crypt /api/fs/link preparation before the downloadTask exists.
        if let lt = cryptLinkTasks.removeValue(forKey: id) {
            lt.cancel()
            activeDownloads.removeAll { $0.id == id }
            return
        }

        guard let task = taskObjects.removeValue(forKey: id) else { return }
        let jobID = task.taskDescription ?? ""
        guard let meta = pendingDownloads.removeValue(forKey: jobID) else {
            task.cancel()
            activeDownloads.removeAll { $0.id == id }
            return
        }
        if persist { savePendingDownloads() }
        progressThrottle.clear(taskID: task.taskIdentifier)

        let written = activeDownloads.first(where: { $0.id == id })?.bytesWritten ?? task.countOfBytesReceived
        let total = max(
            activeDownloads.first(where: { $0.id == id })?.totalBytes ?? 0,
            task.countOfBytesExpectedToReceive > 0 ? task.countOfBytesExpectedToReceive : meta.expectedSize
        )
        if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
            activeDownloads[idx].isPaused = true
            activeDownloads[idx].errorMessage = "已暂停"
        }

        // Optimistically record paused state so even if the app exits before the callback returns,
        // the task remains visible and resumable on next launch.
        pausedDownloads[id] = PausedDownloadRecord(
            meta: meta,
            bytesWritten: written,
            totalBytes: total,
            resumeFileName: nil,
            isLocalDecrypt: false
        )
        if persist { savePausedDownloads() }

        let resumeDir = self.resumeDirectory
        task.cancel(byProducingResumeData: { [weak self] resumeData in
            var savedName: String? = nil
            var savedURL: URL? = nil
            if let resumeData, !resumeData.isEmpty {
                let fname = "\(meta.jobID).resume"
                let dest = resumeDir.appendingPathComponent(fname)
                do {
                    try resumeData.write(to: dest, options: .atomic)
                    savedName = fname
                    savedURL = dest
                } catch {
                    AppLogger.shared.warn("Offline", "Failed saving resume data: \(error.localizedDescription)")
                }
            }
            Task { @MainActor [weak self] in
                guard let self else { return }
                guard self.pausedDownloads[id]?.meta.jobID == meta.jobID else {
                    if let savedURL {
                        self.ioQueue.async { try? FileManager.default.removeItem(at: savedURL) }
                    }
                    return
                }
                self.pausedDownloads[id] = PausedDownloadRecord(
                    meta: meta,
                    bytesWritten: written,
                    totalBytes: total,
                    resumeFileName: savedName,
                    isLocalDecrypt: false
                )
                self.savePausedDownloads()
                AppLogger.shared.info("Offline", "Paused download name=\(meta.name) written=\(written) hasResume=\(savedName != nil)")
            }
        })
    }

    func resumeDownload(id: String) {
        resumeDownloadInternal(id: id, persist: true)
    }

    private func resumeDownloadInternal(id: String, persist: Bool) {
        guard let record = pausedDownloads.removeValue(forKey: id) else { return }
        if persist { savePausedDownloads() }

        if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
            activeDownloads[idx].isPaused = false
            activeDownloads[idx].failedMessage = nil
            activeDownloads[idx].speedBytesPerSecond = 0
            activeDownloads[idx].errorMessage = record.isLocalDecrypt ? "正在本地解密..." : nil
        }
        speedSamples.removeValue(forKey: id)

        if record.isLocalDecrypt {
            if let decMeta = pendingDecrypts.values.first(where: { $0.id == id }) {
                startDecrypt(meta: decMeta)
            } else {
                activeDownloads.removeAll { $0.id == id }
            }
            return
        }

        // Try byte-exact resume from saved resumeData first.
        if let fname = record.resumeFileName {
            let resumeURL = resumeDirectory.appendingPathComponent(fname)
            if let data = try? Data(contentsOf: resumeURL), !data.isEmpty {
                ioQueue.async { try? FileManager.default.removeItem(at: resumeURL) }
                let newJobID = UUID().uuidString
                let meta = PendingDownloadMeta(
                    jobID: newJobID,
                    id: record.meta.id,
                    serverID: record.meta.serverID,
                    serverName: record.meta.serverName,
                    path: record.meta.path,
                    name: record.meta.name,
                    fileExtension: record.meta.fileExtension,
                    isVideo: record.meta.isVideo,
                    isImage: record.meta.isImage,
                    expectedSize: record.totalBytes > 0 ? record.totalBytes : record.meta.expectedSize,
                    cryptProfileID: record.meta.cryptProfileID,
                    cryptRetriedAuth: false,
                    resumeAttempt: 0
                )
                let task = urlSession.downloadTask(withResumeData: data)
                task.taskDescription = newJobID
                pendingDownloads[newJobID] = meta
                if persist { savePendingDownloads() }
                taskObjects[meta.id] = task
                task.resume()
                AppLogger.shared.info("Offline", "Resumed download from resumeData name=\(meta.name)")
                return
            }
        }

        // Fallback when resumeData is unavailable: re-issue fresh request (direct Crypt link or server URL).
        if record.meta.cryptProfileID != nil {
            retryCryptWithFreshLink(meta: record.meta)
            return
        }
        guard let server = Self.loadSavedServer(id: record.meta.serverID),
              let baseURL = server.baseURL else {
            activeDownloads.removeAll { $0.id == id }
            lastErrorMessage = "「\(record.meta.name)」恢复失败：找不到关联服务器。"
            return
        }
        let token = KeychainStore.get(KeychainStore.tokenKey(serverID: server.id))
        let bgGuard = BackgroundTaskGuard()
        bgGuard.start(name: "OpenListResume")
        let task = Task { [weak self] in
            defer { bgGuard.end() }
            let api = OpenListAPI(baseURL: baseURL, token: token)
            var resolvedURL: URL?
            if let info = try? await api.getFile(path: record.meta.path),
               !info.rawURL.isEmpty {
                resolvedURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
            }
            if resolvedURL == nil {
                resolvedURL = PathUtils.directDownloadURL(base: baseURL, path: record.meta.path, sign: nil)
            }
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self else { return }
                self.cryptLinkTasks.removeValue(forKey: id)
                guard !Task.isCancelled, self.activeDownloads.contains(where: { $0.id == id }) else { return }
                guard let url = resolvedURL else {
                    self.activeDownloads.removeAll { $0.id == id }
                    self.lastErrorMessage = "「\(record.meta.name)」恢复下载失败：无法解析地址。"
                    return
                }
                var req = URLRequest(url: url)
                req.allowsCellularAccess = Self.allowsCellularDownload
                if let token, !token.isEmpty, PathUtils.isSameOrigin(url, baseURL) {
                    req.setValue(token, forHTTPHeaderField: "Authorization")
                }
                let retryMeta = PendingDownloadMeta(
                    jobID: UUID().uuidString,
                    id: record.meta.id,
                    serverID: record.meta.serverID,
                    serverName: record.meta.serverName,
                    path: record.meta.path,
                    name: record.meta.name,
                    fileExtension: record.meta.fileExtension,
                    isVideo: record.meta.isVideo,
                    isImage: record.meta.isImage,
                    expectedSize: record.totalBytes > 0 ? record.totalBytes : record.meta.expectedSize,
                    cryptProfileID: nil,
                    cryptRetriedAuth: false,
                    resumeAttempt: 0
                )
                self.submitBackgroundDownload(request: req, meta: retryMeta, appendUIEntry: false)
                AppLogger.shared.info("Offline", "Resumed download via fresh link name=\(record.meta.name)")
            }
        }
        cryptLinkTasks[id] = task
    }

    func pauseAll() {
        let ids = activeDownloads.filter { !$0.isPaused }.map(\.id)
        guard !ids.isEmpty else { return }
        for id in ids { pauseDownloadInternal(id: id, persist: false) }
        savePendingDownloads()
        savePausedDownloads()
    }

    func resumeAll() {
        let ids = activeDownloads.filter(\.isPaused).map(\.id)
        guard !ids.isEmpty else { return }
        for id in ids { resumeDownloadInternal(id: id, persist: false) }
        savePausedDownloads()
        savePendingDownloads()
    }

    func cancelDownload(id: String) {
        if let pendingAuto = autoResumeTasks.removeValue(forKey: id) {
            pendingAuto.task.cancel()
        }
        if let paused = pausedDownloads.removeValue(forKey: id) {
            savePausedDownloads()
            if let fname = paused.resumeFileName {
                let resumeURL = resumeDirectory.appendingPathComponent(fname)
                ioQueue.async { try? FileManager.default.removeItem(at: resumeURL) }
            }
        }
        userPausedDecryptIDs.remove(id)
        if let lt = cryptLinkTasks.removeValue(forKey: id) {
            lt.cancel()
        }
        if let flag = activeDecryptFlags[id] {
            userCancelledDecryptIDs.insert(id)
            flag.cancel()
        }
        if let task = taskObjects.removeValue(forKey: id) {
            if let jobID = task.taskDescription {
                pendingDownloads.removeValue(forKey: jobID)
                savePendingDownloads()
            }
            progressThrottle.clear(taskID: task.taskIdentifier)
            task.cancel()
        }
        // Clean any persisted pending download/decrypt entries for this id.
        let matchingJobs = pendingDownloads.values.filter { $0.id == id }.map(\.jobID)
        for j in matchingJobs {
            pendingDownloads.removeValue(forKey: j)
        }
        if !matchingJobs.isEmpty { savePendingDownloads() }

        let matchingDecrypts = pendingDecrypts.values.filter { $0.id == id }
        for d in matchingDecrypts {
            pendingDecrypts.removeValue(forKey: d.jobID)
            let encURL = encTempDirectory.appendingPathComponent(d.encryptedFileName)
            ioQueue.async { try? FileManager.default.removeItem(at: encURL) }
        }
        if !matchingDecrypts.isEmpty { savePendingDecrypts() }

        activeDownloads.removeAll { $0.id == id }
    }

    func delete(_ record: OfflineFileRecord) {
        let url = localURL(for: record)
        ioQueue.async {
            try? FileManager.default.removeItem(at: url)
        }
        files.removeAll { $0.id == record.id }
        saveIndex()
    }

    func clearAll() {
        for pendingAuto in autoResumeTasks.values { pendingAuto.task.cancel() }
        autoResumeTasks.removeAll()
        for lt in cryptLinkTasks.values { lt.cancel() }
        cryptLinkTasks.removeAll()
        for (id, flag) in activeDecryptFlags {
            userCancelledDecryptIDs.insert(id)
            flag.cancel()
        }
        for task in taskObjects.values { task.cancel() }
        taskObjects.removeAll()
        pendingDownloads.removeAll()
        savePendingDownloads()
        let encURLs = pendingDecrypts.values.map { encTempDirectory.appendingPathComponent($0.encryptedFileName) }
        pendingDecrypts.removeAll()
        savePendingDecrypts()
        let resumeURLs = pausedDownloads.values.compactMap { rec -> URL? in
            rec.resumeFileName.map { resumeDirectory.appendingPathComponent($0) }
        }
        pausedDownloads.removeAll()
        savePausedDownloads()
        userPausedDecryptIDs.removeAll()
        progressThrottle.clearAll()
        activeDownloads.removeAll()
        let urls = files.map { localURL(for: $0) } + encURLs + resumeURLs
        ioQueue.async {
            for url in urls {
                try? FileManager.default.removeItem(at: url)
            }
        }
        files.removeAll()
        saveIndex()
    }

    func totalDiskBytes() -> Int64 {
        files.reduce(0) { $0 + $1.sizeBytes }
    }

    /// Resumes local decryption of any encrypted files that finished downloading via `nsurlsessiond`
    /// while the app was locked, suspended, or terminated.
    func resumePendingDecrypts() {
        let items = Array(pendingDecrypts.values)
        for meta in items {
            guard activeDecryptFlags[meta.id] == nil,
                  pausedDownloads[meta.id] == nil else { continue }
            if !activeDownloads.contains(where: { $0.id == meta.id }) {
                activeDownloads.append(ActiveDownloadTask(
                    id: meta.id,
                    name: meta.name,
                    isVideo: meta.isVideo,
                    progress: 0.99,
                    bytesWritten: 0,
                    totalBytes: 0,
                    errorMessage: "正在本地解密..."
                ))
            }
            startDecrypt(meta: meta)
        }
    }

    // MARK: - Helpers

    private func submitBackgroundDownload(
        request: URLRequest,
        meta: PendingDownloadMeta,
        appendUIEntry: Bool = true
    ) {
        let task = urlSession.downloadTask(with: request)
        task.taskDescription = meta.jobID
        pendingDownloads[meta.jobID] = meta
        savePendingDownloads()
        taskObjects[meta.id] = task
        if appendUIEntry && !activeDownloads.contains(where: { $0.id == meta.id }) {
            activeDownloads.append(ActiveDownloadTask(
                id: meta.id,
                name: meta.name,
                isVideo: meta.isVideo,
                progress: 0,
                bytesWritten: 0,
                totalBytes: meta.expectedSize,
                errorMessage: nil
            ))
        }
        task.resume()
    }

    private func reconcileBackgroundTasks() {
        urlSession.getAllTasks { [weak self] tasks in
            Task { @MainActor [weak self] in
                guard let self else { return }
                var liveJobs = Set<String>()
                for t in tasks {
                    guard let dl = t as? URLSessionDownloadTask,
                          let jobID = dl.taskDescription,
                          let meta = self.pendingDownloads[jobID] else { continue }
                    liveJobs.insert(jobID)
                    self.taskObjects[meta.id] = dl
                    if !self.activeDownloads.contains(where: { $0.id == meta.id }) {
                        let written = dl.countOfBytesReceived
                        let total = dl.countOfBytesExpectedToReceive > 0 ? dl.countOfBytesExpectedToReceive : meta.expectedSize
                        let prog = total > 0 ? min(1.0, max(0.0, Double(written) / Double(total))) : 0
                        self.activeDownloads.append(ActiveDownloadTask(
                            id: meta.id,
                            name: meta.name,
                            isVideo: meta.isVideo,
                            progress: prog,
                            bytesWritten: written,
                            totalBytes: total,
                            errorMessage: nil
                        ))
                    }
                }
                let candidateStaleJobs = self.pendingDownloads.keys.filter { !liveJobs.contains($0) }
                if !candidateStaleJobs.isEmpty {
                    AppLogger.shared.info("Offline", "Reconciling \(candidateStaleJobs.count) completed/stale pending download entries")
                    // Allow a brief grace window for in-flight background completion delegate callbacks before pruning.
                    let candidates = Set(candidateStaleJobs)
                    Task { @MainActor [weak self] in
                        try? await Task.sleep(nanoseconds: 5_000_000_000)
                        guard let self else { return }
                        self.urlSession.getAllTasks { [weak self] freshTasks in
                            Task { @MainActor [weak self] in
                                guard let self else { return }
                                let currentLive = Set(freshTasks.compactMap { ($0 as? URLSessionDownloadTask)?.taskDescription })
                                var pruned = 0
                                for jobID in candidates {
                                    guard !currentLive.contains(jobID),
                                          let meta = self.pendingDownloads[jobID],
                                          self.pendingDecrypts[jobID] == nil else { continue }
                                    self.pendingDownloads.removeValue(forKey: jobID)
                                    pruned += 1
                                    if self.taskObjects[meta.id]?.taskDescription == jobID {
                                        self.taskObjects.removeValue(forKey: meta.id)
                                    }
                                    if self.pausedDownloads[meta.id] == nil
                                        && self.activeDecryptFlags[meta.id] == nil
                                        && self.cryptLinkTasks[meta.id] == nil
                                        && self.autoResumeTasks[meta.id] == nil {
                                        self.activeDownloads.removeAll { $0.id == meta.id }
                                    }
                                }
                                if pruned > 0 {
                                    self.savePendingDownloads()
                                    AppLogger.shared.info("Offline", "Pruned \(pruned) stale pending download entries")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static func buildCryptDirectRequest(
        server: ServerConfig,
        adminToken: String?,
        virtualPath: String,
        profile: CryptProfile,
        password: String,
        salt: String,
        precomputedEncPath: String? = nil
    ) async throws -> URLRequest {
        guard let baseURL = server.baseURL else { throw OpenListAPIError.invalidServerURL }
        let encPath: String
        if let precomputedEncPath {
            encPath = precomputedEncPath
        } else {
            guard let engine = await Task.detached(priority: .userInitiated, operation: {
                RcloneCryptEngine.engine(for: profile, password: password, salt: salt)
            }).value else {
                throw NSError(domain: "CryptOffline", code: 1, userInfo: [NSLocalizedDescriptionKey: "密钥派生失败"])
            }
            guard let resolved = engine.resolveEncryptedRemotePath(forPath: virtualPath) else {
                throw NSError(domain: "CryptOffline", code: 2, userInfo: [NSLocalizedDescriptionKey: "加密路径映射失败"])
            }
            encPath = resolved
        }
        let api = OpenListAPI(baseURL: baseURL, token: adminToken)
        let link = try await api.fetchDirectLink(path: encPath)
        guard let directURL = URL(string: link.url), !link.url.isEmpty else {
            throw NSError(domain: "CryptOffline", code: 3, userInfo: [NSLocalizedDescriptionKey: "直链为空"])
        }
        let scheme = directURL.scheme?.lowercased()
        guard scheme == "http" || scheme == "https" else {
            throw NSError(domain: "CryptOffline", code: 4, userInfo: [NSLocalizedDescriptionKey: "不支持的直链协议：\(directURL.scheme ?? "unknown")"])
        }
        var request = URLRequest(url: directURL)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.timeoutInterval = 60
        request.allowsCellularAccess = Self.allowsCellularDownload
        for (k, v) in link.flatHeaders {
            request.setValue(v, forHTTPHeaderField: k)
        }
        return request
    }

    private static func loadSavedServer(id: UUID) -> ServerConfig? {
        guard let data = UserDefaults.standard.data(forKey: AppStorageKeys.servers),
              let servers = try? JSONDecoder().decode([ServerConfig].self, from: data) else {
            return nil
        }
        return servers.first(where: { $0.id == id })
    }

    private static func loadSavedCryptProfile(id: UUID) -> CryptProfile? {
        guard let data = UserDefaults.standard.data(forKey: AppStorageKeys.cryptProfiles),
              let profiles = try? JSONDecoder().decode([CryptProfile].self, from: data) else {
            return nil
        }
        return profiles.first(where: { $0.id == id })
    }

    private func retryCryptWithFreshLink(meta: PendingDownloadMeta) {
        guard let profileID = meta.cryptProfileID,
              let server = Self.loadSavedServer(id: meta.serverID),
              let profile = Self.loadSavedCryptProfile(id: profileID) else {
            activeDownloads.removeAll { $0.id == meta.id }
            lastErrorMessage = "「\(meta.name)」直链鉴权已过期，请重新点击下载。"
            return
        }
        let token = KeychainStore.get(KeychainStore.tokenKey(serverID: server.id))
        let pw = KeychainStore.get(KeychainStore.cryptPasswordKey(profileID: profileID)) ?? ""
        let salt = KeychainStore.get(KeychainStore.cryptSaltKey(profileID: profileID)) ?? ""
        let bgGuard = BackgroundTaskGuard()
        bgGuard.start(name: "OpenListCryptRelink")
        let task = Task { [weak self] in
            defer { bgGuard.end() }
            do {
                let req = try await Self.buildCryptDirectRequest(
                    server: server,
                    adminToken: token,
                    virtualPath: meta.path,
                    profile: profile,
                    password: pw,
                    salt: salt
                )
                guard !Task.isCancelled else { return }
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    self.cryptLinkTasks.removeValue(forKey: meta.id)
                    guard !Task.isCancelled, self.activeDownloads.contains(where: { $0.id == meta.id }) else { return }
                    let retryMeta = PendingDownloadMeta(
                        jobID: UUID().uuidString,
                        id: meta.id,
                        serverID: meta.serverID,
                        serverName: meta.serverName,
                        path: meta.path,
                        name: meta.name,
                        fileExtension: meta.fileExtension,
                        isVideo: meta.isVideo,
                        isImage: meta.isImage,
                        expectedSize: meta.expectedSize,
                        cryptProfileID: profileID,
                        cryptRetriedAuth: true,
                        resumeAttempt: 0
                    )
                    self.submitBackgroundDownload(request: req, meta: retryMeta, appendUIEntry: false)
                    AppLogger.shared.info("Offline", "Crypt BG link refreshed & re-enqueued name=\(meta.name)")
                }
            } catch {
                let cancelled = Task.isCancelled || (error is CancellationError)
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    self.cryptLinkTasks.removeValue(forKey: meta.id)
                    guard !cancelled else { return }
                    self.activeDownloads.removeAll { $0.id == meta.id }
                    self.lastErrorMessage = "「\(meta.name)」刷新直链失败：\(error.localizedDescription)"
                    AppLogger.shared.error("Offline", "Crypt relink failed name=\(meta.name): \(error.localizedDescription)")
                }
            }
        }
        cryptLinkTasks[meta.id] = task
    }

    private func startDecrypt(meta: PendingDecryptMeta) {
        guard let profile = Self.loadSavedCryptProfile(id: meta.cryptProfileID) else {
            pendingDecrypts.removeValue(forKey: meta.jobID)
            savePendingDecrypts()
            activeDownloads.removeAll { $0.id == meta.id }
            let encURL = encTempDirectory.appendingPathComponent(meta.encryptedFileName)
            ioQueue.async { try? FileManager.default.removeItem(at: encURL) }
            lastErrorMessage = "「\(meta.name)」找不到对应的加密配置，无法完成解密。"
            return
        }

        let pw = KeychainStore.get(KeychainStore.cryptPasswordKey(profileID: profile.id)) ?? ""
        let salt = KeychainStore.get(KeychainStore.cryptSaltKey(profileID: profile.id)) ?? ""
        let encURL = encTempDirectory.appendingPathComponent(meta.encryptedFileName)
        guard fileManager.fileExists(atPath: encURL.path) else {
            pendingDecrypts.removeValue(forKey: meta.jobID)
            savePendingDecrypts()
            activeDownloads.removeAll { $0.id == meta.id }
            return
        }

        let flag = AtomicCancelFlag()
        let attemptToken = UUID()
        activeDecryptFlags[meta.id] = flag
        activeDecryptTokens[meta.id] = attemptToken
        if let idx = activeDownloads.firstIndex(where: { $0.id == meta.id }) {
            activeDownloads[idx].errorMessage = "正在本地解密..."
        }

        let filename = Self.hashedFilename(id: meta.id, ext: meta.fileExtension)
        let dest = baseDirectory.appendingPathComponent(filename)
        // Per-attempt temp file prevents Pause->Resume races from deleting the new task's output.
        let tempDest = baseDirectory.appendingPathComponent("\(filename).\(attemptToken.uuidString).part")
        let bgGuard = BackgroundTaskGuard()
        bgGuard.start(name: "OpenListCryptDecrypt") {
            flag.cancel()
        }

        let throttle = ProgressThrottle(minInterval: 0.2)
        Task.detached(priority: .utility) { [weak self] in
            defer {
                try? FileManager.default.removeItem(at: tempDest)
                bgGuard.end()
            }
            do {
                guard let engine = RcloneCryptEngine.engine(for: profile, password: pw, salt: salt) else {
                    throw NSError(domain: "CryptDecrypt", code: 10, userInfo: [NSLocalizedDescriptionKey: "密钥派生失败"])
                }
                let ptBytes = try engine.decryptFile(
                    from: encURL,
                    to: tempDest,
                    shouldStop: { flag.isCancelled },
                    onProgress: { written, total in
                        let force = total > 0 && written >= total
                        guard throttle.shouldEmit(taskID: 2, force: force) else { return }
                        Task { @MainActor [weak self] in
                            guard let self,
                                  self.activeDecryptTokens[meta.id] == attemptToken,
                                  let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) else { return }
                            self.activeDownloads[idx].bytesWritten = written
                            if total > 0 {
                                self.activeDownloads[idx].totalBytes = total
                                self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(written) / Double(total)))
                            }
                            self.activeDownloads[idx].errorMessage = "正在本地解密..."
                        }
                    }
                )
                let stillActive = await MainActor.run { [weak self] () -> Bool in
                    guard let self else { return false }
                    return self.activeDecryptTokens[meta.id] == attemptToken
                }
                guard stillActive else { return }

                let moveError: Error? = {
                    let fm = FileManager.default
                    do {
                        try? fm.removeItem(at: dest)
                        try fm.moveItem(at: tempDest, to: dest)
                        return nil
                    } catch {
                        return error
                    }
                }()

                let committed = await MainActor.run { [weak self] () -> Bool in
                    guard let self, self.activeDecryptTokens[meta.id] == attemptToken else { return false }
                    if let moveError {
                        self.lastErrorMessage = "「\(meta.name)」保存解密文件失败：\(moveError.localizedDescription)"
                        return false
                    }
                    self.activeDecryptFlags.removeValue(forKey: meta.id)
                    self.activeDecryptTokens.removeValue(forKey: meta.id)
                    self.userCancelledDecryptIDs.remove(meta.id)
                    self.pendingDecrypts.removeValue(forKey: meta.jobID)
                    self.savePendingDecrypts()
                    self.activeDownloads.removeAll { $0.id == meta.id }
                    let record = OfflineFileRecord(
                        serverID: meta.serverID,
                        serverName: meta.serverName,
                        path: meta.path,
                        name: meta.name,
                        fileExtension: meta.fileExtension,
                        localFileName: filename,
                        isVideo: meta.isVideo,
                        isImage: meta.isImage,
                        sizeBytes: ptBytes,
                        downloadedAt: Date()
                    )
                    self.files.removeAll { $0.id == record.id }
                    self.files.insert(record, at: 0)
                    self.saveIndex()
                    self.speedSamples.removeValue(forKey: meta.id)
                    self.postCompletionNotification(name: meta.name, sizeBytes: ptBytes)
                    AppLogger.shared.info("Offline", "Crypt BG decrypt complete name=\(meta.name) bytes=\(ptBytes)")
                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                    return true
                }
                if committed {
                    try? FileManager.default.removeItem(at: encURL)
                } else if moveError == nil {
                    // Superseded after moving to dest; leave encURL intact for newer attempt.
                }
            } catch is CancellationError {
                let shouldDeleteEnc = await MainActor.run { [weak self] () -> Bool in
                    guard let self else { return false }
                    if self.activeDecryptTokens[meta.id] == attemptToken {
                        self.activeDecryptFlags.removeValue(forKey: meta.id)
                        self.activeDecryptTokens.removeValue(forKey: meta.id)
                    }
                    if self.userCancelledDecryptIDs.remove(meta.id) != nil {
                        self.pendingDecrypts.removeValue(forKey: meta.jobID)
                        self.savePendingDecrypts()
                        return true
                    } else if self.userPausedDecryptIDs.remove(meta.id) != nil {
                        AppLogger.shared.info("Offline", "Crypt decrypt paused by user name=\(meta.name)")
                    } else {
                        // Background time expired — preserve .enc so next foreground finishes immediately.
                        AppLogger.shared.info("Offline", "Crypt decrypt paused (background expired), will resume on foreground name=\(meta.name)")
                    }
                    return false
                }
                if shouldDeleteEnc {
                    try? FileManager.default.removeItem(at: encURL)
                }
            } catch {
                let nsErr = error as NSError
                let isRecoverable = (nsErr.domain == NSCocoaErrorDomain && nsErr.code == NSFileWriteOutOfSpaceError)
                    || (nsErr.domain == NSPOSIXErrorDomain && nsErr.code == Int(ENOSPC))
                let shouldDeleteEnc = await MainActor.run { [weak self] () -> Bool in
                    guard let self, self.activeDecryptTokens[meta.id] == attemptToken else { return false }
                    self.activeDecryptFlags.removeValue(forKey: meta.id)
                    self.activeDecryptTokens.removeValue(forKey: meta.id)
                    self.userCancelledDecryptIDs.remove(meta.id)
                    var deleteEnc = false
                    if isRecoverable {
                        // Preserve .enc and record paused state so the user can retry after freeing space.
                        let written = self.activeDownloads.first(where: { $0.id == meta.id })?.bytesWritten ?? 0
                        let total = self.activeDownloads.first(where: { $0.id == meta.id })?.totalBytes ?? 0
                        let fakeMeta = PendingDownloadMeta(
                            jobID: meta.jobID,
                            id: meta.id,
                            serverID: meta.serverID,
                            serverName: meta.serverName,
                            path: meta.path,
                            name: meta.name,
                            fileExtension: meta.fileExtension,
                            isVideo: meta.isVideo,
                            isImage: meta.isImage,
                            expectedSize: total,
                            cryptProfileID: meta.cryptProfileID,
                            cryptRetriedAuth: false,
                            resumeAttempt: 0
                        )
                        self.pausedDownloads[meta.id] = PausedDownloadRecord(
                            meta: fakeMeta,
                            bytesWritten: written,
                            totalBytes: total,
                            resumeFileName: nil,
                            isLocalDecrypt: true
                        )
                        self.savePausedDownloads()
                        if let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) {
                            self.activeDownloads[idx].isPaused = true
                            self.activeDownloads[idx].failedMessage = "磁盘空间不足，释放空间后可重试"
                        }
                    } else {
                        deleteEnc = true
                        self.pendingDecrypts.removeValue(forKey: meta.jobID)
                        self.savePendingDecrypts()
                        self.activeDownloads.removeAll { $0.id == meta.id }
                    }
                    self.lastErrorMessage = "「\(meta.name)」本地解密失败：\(error.localizedDescription)"
                    AppLogger.shared.error("Offline", "Crypt decrypt error name=\(meta.name): \(error.localizedDescription)")
                    return deleteEnc
                }
                if shouldDeleteEnc {
                    try? FileManager.default.removeItem(at: encURL)
                }
            }
        }
    }

    private func loadIndex() {
        guard let data = try? Data(contentsOf: indexURL),
              let decoded = try? JSONDecoder().decode([OfflineFileRecord].self, from: data) else {
            return
        }
        files = decoded.filter { fileManager.fileExists(atPath: baseDirectory.appendingPathComponent($0.localFileName).path) }
    }

    private func saveIndex() {
        let snapshot = files
        let destination = indexURL
        ioQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                try? data.write(to: destination, options: .atomic)
            }
        }
    }

    private func loadPendingDownloads() {
        guard let data = try? Data(contentsOf: pendingDownloadsURL),
              let decoded = try? JSONDecoder().decode([String: PendingDownloadMeta].self, from: data) else {
            return
        }
        pendingDownloads = decoded
    }

    private func savePendingDownloads() {
        let snapshot = pendingDownloads
        let destination = pendingDownloadsURL
        ioQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                try? data.write(to: destination, options: .atomic)
            }
        }
    }

    private func loadPausedDownloads() {
        guard let data = try? Data(contentsOf: pausedDownloadsURL),
              let decoded = try? JSONDecoder().decode([String: PausedDownloadRecord].self, from: data) else {
            return
        }
        pausedDownloads = decoded
        for record in decoded.values {
            let prog = record.totalBytes > 0 ? min(1.0, max(0.0, Double(record.bytesWritten) / Double(record.totalBytes))) : 0
            activeDownloads.append(ActiveDownloadTask(
                id: record.meta.id,
                name: record.meta.name,
                isVideo: record.meta.isVideo,
                progress: prog,
                bytesWritten: record.bytesWritten,
                totalBytes: record.totalBytes,
                errorMessage: record.isLocalDecrypt ? "已暂停（待继续解密）" : "已暂停",
                isPaused: true
            ))
        }
    }

    private func savePausedDownloads() {
        let snapshot = pausedDownloads
        let destination = pausedDownloadsURL
        ioQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                try? data.write(to: destination, options: .atomic)
            }
        }
    }

    private func loadPendingDecrypts() {
        guard let data = try? Data(contentsOf: pendingDecryptsURL),
              let decoded = try? JSONDecoder().decode([String: PendingDecryptMeta].self, from: data) else {
            return
        }
        pendingDecrypts = decoded.filter {
            fileManager.fileExists(atPath: encTempDirectory.appendingPathComponent($0.value.encryptedFileName).path)
        }
    }

    private func savePendingDecrypts() {
        let snapshot = pendingDecrypts
        let destination = pendingDecryptsURL
        ioQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                try? data.write(to: destination, options: .atomic)
            }
        }
    }

    private static func hashedFilename(id: String, ext: String) -> String {
        let digest = SHA256.hash(data: Data(id.utf8)).map { String(format: "%02x", $0) }.joined()
        return "\(digest).\(ext)"
    }

    // MARK: - URLSessionDownloadDelegate

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        let taskID = downloadTask.taskIdentifier
        let jobID = downloadTask.taskDescription ?? ""
        let force = totalBytesExpectedToWrite > 0 && totalBytesWritten >= totalBytesExpectedToWrite
        guard progressThrottle.shouldEmit(taskID: taskID, force: force) else { return }
        Task { @MainActor [weak self] in
            guard let self,
                  let meta = self.pendingDownloads[jobID],
                  let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) else { return }
            let denom = totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : self.activeDownloads[idx].totalBytes
            let now = Date()
            if let prev = self.speedSamples[meta.id] {
                let dt = now.timeIntervalSince(prev.date)
                let db = totalBytesWritten - prev.bytes
                if dt >= 0.15 && db >= 0 {
                    let instant = Double(db) / dt
                    let existing = self.activeDownloads[idx].speedBytesPerSecond
                    self.activeDownloads[idx].speedBytesPerSecond = existing > 0 ? (existing * 0.65 + instant * 0.35) : instant
                }
            }
            self.speedSamples[meta.id] = (totalBytesWritten, now)
            self.activeDownloads[idx].bytesWritten = totalBytesWritten
            if denom > 0 {
                self.activeDownloads[idx].totalBytes = denom
                self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(totalBytesWritten) / Double(denom)))
            }
        }
    }

    nonisolated private static func isLikelyExpiredDirectLink(response: URLResponse?) -> Bool {
        guard let http = response as? HTTPURLResponse else { return false }
        if http.statusCode == 400 || http.statusCode == 401 || http.statusCode == 403 || http.statusCode == 404 {
            return true
        }
        if http.statusCode == 200 {
            let contentType = (http.value(forHTTPHeaderField: "Content-Type") ?? http.mimeType ?? "").lowercased()
            if contentType.contains("text/html") || contentType.contains("application/json") {
                return true
            }
        }
        return false
    }

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        let taskID = downloadTask.taskIdentifier
        let jobID = downloadTask.taskDescription ?? ""
        progressThrottle.clear(taskID: taskID)

        if let http = downloadTask.response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            let status = http.statusCode
            let likelyExpired = Self.isLikelyExpiredDirectLink(response: http)
            try? FileManager.default.removeItem(at: location)
            enterBackgroundWork()
            Task { @MainActor [weak self] in
                guard let self else { return }
                defer { self.leaveBackgroundWork() }
                guard let meta = self.pendingDownloads.removeValue(forKey: jobID) else { return }
                self.savePendingDownloads()
                self.taskObjects.removeValue(forKey: meta.id)
                if likelyExpired, meta.cryptProfileID != nil, !meta.cryptRetriedAuth {
                    AppLogger.shared.warn("Offline", "Crypt BG HTTP \(status); refreshing link for \(meta.name)")
                    self.retryCryptWithFreshLink(meta: meta)
                    return
                }
                self.activeDownloads.removeAll { $0.id == meta.id }
                self.lastErrorMessage = "「\(meta.name)」下载失败（HTTP \(status)）"
                AppLogger.shared.error("Offline", "HTTP \(status) name=\(meta.name) path=\(meta.path)")
            }
            return
        }

        let responseLooksExpired = Self.isLikelyExpiredDirectLink(response: downloadTask.response)
        let responseContentType = (downloadTask.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Type")
            ?? downloadTask.response?.mimeType
            ?? ""

        let tmpCopy = FileManager.default.temporaryDirectory.appendingPathComponent("ol_dl_\(UUID().uuidString)")
        do {
            try FileManager.default.moveItem(at: location, to: tmpCopy)
        } catch {
            do {
                try FileManager.default.copyItem(at: location, to: tmpCopy)
            } catch {
                enterBackgroundWork()
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    defer { self.leaveBackgroundWork() }
                    guard let meta = self.pendingDownloads.removeValue(forKey: jobID) else { return }
                    self.savePendingDownloads()
                    self.taskObjects.removeValue(forKey: meta.id)
                    self.activeDownloads.removeAll { $0.id == meta.id }
                    self.lastErrorMessage = "「\(meta.name)」保存临时文件失败：\(error.localizedDescription)"
                }
                return
            }
        }

        enterBackgroundWork()
        Task { @MainActor [weak self] in
            guard let self else {
                try? FileManager.default.removeItem(at: tmpCopy)
                return
            }
            defer { self.leaveBackgroundWork() }

            let meta: PendingDownloadMeta
            if let pending = self.pendingDownloads.removeValue(forKey: jobID) {
                self.savePendingDownloads()
                meta = pending
            } else if let pausedEntry = self.pausedDownloads.first(where: { $0.value.meta.jobID == jobID }) {
                // Download finished just as the user tapped Pause: preserve the completed file.
                let pausedRec = pausedEntry.value
                self.pausedDownloads.removeValue(forKey: pausedEntry.key)
                self.savePausedDownloads()
                if let fname = pausedRec.resumeFileName {
                    let resumeURL = self.resumeDirectory.appendingPathComponent(fname)
                    self.ioQueue.async { try? FileManager.default.removeItem(at: resumeURL) }
                }
                meta = pausedRec.meta
            } else {
                self.ioQueue.async { try? FileManager.default.removeItem(at: tmpCopy) }
                return
            }
            self.taskObjects.removeValue(forKey: meta.id)
            if let pendingAuto = self.autoResumeTasks.removeValue(forKey: meta.id) {
                pendingAuto.task.cancel()
            }

            // Guard against cloud drivers returning HTTP 200 with an HTML/JSON error page on expired signed URLs.
            let extLower = meta.fileExtension.lowercased()
            let expectsHTMLOrJSON = (extLower == "html" || extLower == "htm" || extLower == "json")
            if responseLooksExpired, !expectsHTMLOrJSON, meta.cryptProfileID != nil {
                self.ioQueue.async { try? FileManager.default.removeItem(at: tmpCopy) }
                if !meta.cryptRetriedAuth {
                    AppLogger.shared.warn(
                        "Offline",
                        "Crypt BG HTTP 200 unexpected Content-Type (\(responseContentType)); refreshing link for \(meta.name)"
                    )
                    self.retryCryptWithFreshLink(meta: meta)
                    return
                }
                self.activeDownloads.removeAll { $0.id == meta.id }
                self.lastErrorMessage = "「\(meta.name)」直链返回异常内容（\(responseContentType)），请重新点击下载。"
                AppLogger.shared.error(
                    "Offline",
                    "Crypt BG HTTP 200 unexpected Content-Type after retry (\(responseContentType)) name=\(meta.name)"
                )
                return
            }

            // If this was a direct Crypt encrypted download, move to .enc_tmp off MainActor and decrypt locally!
            if let profileID = meta.cryptProfileID {
                let encName = "\(meta.jobID).enc"
                let encDest = self.encTempDirectory.appendingPathComponent(encName)
                let encMoveError = await Task.detached(priority: .utility) { () -> Error? in
                    let fm = FileManager.default
                    do {
                        try? fm.removeItem(at: encDest)
                        try fm.moveItem(at: tmpCopy, to: encDest)
                        return nil
                    } catch {
                        try? fm.removeItem(at: tmpCopy)
                        return error
                    }
                }.value
                if let encMoveError {
                    self.activeDownloads.removeAll { $0.id == meta.id }
                    self.lastErrorMessage = "「\(meta.name)」暂存加密文件失败：\(encMoveError.localizedDescription)"
                    AppLogger.shared.error("Offline", "Move enc temp failed name=\(meta.name): \(encMoveError.localizedDescription)")
                    return
                }
                let decryptMeta = PendingDecryptMeta(
                    jobID: meta.jobID,
                    id: meta.id,
                    serverID: meta.serverID,
                    serverName: meta.serverName,
                    path: meta.path,
                    name: meta.name,
                    fileExtension: meta.fileExtension,
                    isVideo: meta.isVideo,
                    isImage: meta.isImage,
                    encryptedFileName: encName,
                    cryptProfileID: profileID
                )
                self.pendingDecrypts[meta.jobID] = decryptMeta
                self.savePendingDecrypts()
                AppLogger.shared.info("Offline", "Crypt BG download done, starting local decrypt name=\(meta.name)")
                self.startDecrypt(meta: decryptMeta)
                return
            }

            // Normal plaintext download: move directly into OfflineMedia directory.
            self.activeDownloads.removeAll { $0.id == meta.id }
            let filename = Self.hashedFilename(id: meta.id, ext: meta.fileExtension)
            let dest = self.baseDirectory.appendingPathComponent(filename)
            let moveResult = await Task.detached(priority: .utility) { () -> Result<Int64, Error> in
                let fm = FileManager.default
                try? fm.removeItem(at: dest)
                do {
                    try fm.moveItem(at: tmpCopy, to: dest)
                    let attrs = try? fm.attributesOfItem(atPath: dest.path)
                    let size = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
                    return .success(size)
                } catch {
                    try? fm.removeItem(at: tmpCopy)
                    return .failure(error)
                }
            }.value

            switch moveResult {
            case .success(let size):
                let record = OfflineFileRecord(
                    serverID: meta.serverID,
                    serverName: meta.serverName,
                    path: meta.path,
                    name: meta.name,
                    fileExtension: meta.fileExtension,
                    localFileName: filename,
                    isVideo: meta.isVideo,
                    isImage: meta.isImage,
                    sizeBytes: size,
                    downloadedAt: Date()
                )
                self.files.removeAll { $0.id == record.id }
                self.files.insert(record, at: 0)
                self.saveIndex()
                self.speedSamples.removeValue(forKey: meta.id)
                self.postCompletionNotification(name: meta.name, sizeBytes: size)
                AppLogger.shared.info("Offline", "BG download complete name=\(meta.name) bytes=\(size)")
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            case .failure(let error):
                self.lastErrorMessage = "「\(meta.name)」写入离线目录失败：\(error.localizedDescription)"
                AppLogger.shared.error("Offline", "Move failed name=\(meta.name): \(error.localizedDescription)")
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let taskID = task.taskIdentifier
        let jobID = task.taskDescription ?? ""
        progressThrottle.clear(taskID: taskID)
        guard let error else { return }
        let nsErr = error as NSError
        let isCancelled = nsErr.code == NSURLErrorCancelled
        let resumeData = nsErr.userInfo[NSURLSessionDownloadTaskResumeData] as? Data

        enterBackgroundWork()
        Task { @MainActor [weak self] in
            guard let self else { return }
            defer { self.leaveBackgroundWork() }
            guard let meta = self.pendingDownloads.removeValue(forKey: jobID) else { return }
            self.savePendingDownloads()
            self.taskObjects.removeValue(forKey: meta.id)

            if !isCancelled, let resumeData, !resumeData.isEmpty, meta.resumeAttempt < 2 {
                let retryJobID = UUID().uuidString
                let retryMeta = PendingDownloadMeta(
                    jobID: retryJobID,
                    id: meta.id,
                    serverID: meta.serverID,
                    serverName: meta.serverName,
                    path: meta.path,
                    name: meta.name,
                    fileExtension: meta.fileExtension,
                    isVideo: meta.isVideo,
                    isImage: meta.isImage,
                    expectedSize: meta.expectedSize,
                    cryptProfileID: meta.cryptProfileID,
                    cryptRetriedAuth: meta.cryptRetriedAuth,
                    resumeAttempt: meta.resumeAttempt + 1
                )
                if UIApplication.shared.applicationState == .background {
                    let resumed = self.urlSession.downloadTask(withResumeData: resumeData)
                    resumed.taskDescription = retryJobID
                    self.pendingDownloads[retryJobID] = retryMeta
                    self.savePendingDownloads()
                    self.taskObjects[meta.id] = resumed
                    resumed.resume()
                    AppLogger.shared.warn("Offline", "Transient error in BG, auto-resuming (\(retryMeta.resumeAttempt)/2) name=\(meta.name): \(error.localizedDescription)")
                    return
                }
                if let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) {
                    self.activeDownloads[idx].speedBytesPerSecond = 0
                    self.activeDownloads[idx].errorMessage = "网络波动，正在自动重试..."
                }
                let backoffNs = UInt64(meta.resumeAttempt + 1) * 1_500_000_000
                let retryTask = Task { @MainActor [weak self] in
                    try? await Task.sleep(nanoseconds: backoffNs)
                    guard let self, !Task.isCancelled else { return }
                    guard self.autoResumeTasks.removeValue(forKey: meta.id) != nil,
                          self.pausedDownloads[meta.id] == nil,
                          self.activeDownloads.contains(where: { $0.id == meta.id && !$0.isPaused }) else {
                        return
                    }
                    if let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) {
                        self.activeDownloads[idx].errorMessage = nil
                    }
                    let resumed = self.urlSession.downloadTask(withResumeData: resumeData)
                    resumed.taskDescription = retryJobID
                    self.pendingDownloads[retryJobID] = retryMeta
                    self.savePendingDownloads()
                    self.taskObjects[meta.id] = resumed
                    resumed.resume()
                    AppLogger.shared.warn("Offline", "Transient error, auto-resuming (\(retryMeta.resumeAttempt)/2) name=\(meta.name): \(error.localizedDescription)")
                }
                self.autoResumeTasks[meta.id] = PendingAutoResume(task: retryTask, meta: retryMeta, resumeData: resumeData)
                return
            }

            self.speedSamples.removeValue(forKey: meta.id)
            if isCancelled {
                self.activeDownloads.removeAll { $0.id == meta.id }
            } else {
                // Keep failed task visible & resumable/retryable in place, persisting resumeData if available.
                var savedResumeName: String? = nil
                if let resumeData, !resumeData.isEmpty {
                    let fname = "\(meta.jobID).resume"
                    let dest = self.resumeDirectory.appendingPathComponent(fname)
                    let ok = await Task.detached(priority: .utility) { () -> Bool in
                        do {
                            try resumeData.write(to: dest, options: .atomic)
                            return true
                        } catch {
                            return false
                        }
                    }.value
                    if ok {
                        savedResumeName = fname
                    }
                }
                let written = self.activeDownloads.first(where: { $0.id == meta.id })?.bytesWritten ?? 0
                let total = max(self.activeDownloads.first(where: { $0.id == meta.id })?.totalBytes ?? 0, meta.expectedSize)
                self.pausedDownloads[meta.id] = PausedDownloadRecord(
                    meta: meta,
                    bytesWritten: written,
                    totalBytes: total,
                    resumeFileName: savedResumeName,
                    isLocalDecrypt: false
                )
                self.savePausedDownloads()
                if let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) {
                    self.activeDownloads[idx].isPaused = true
                    self.activeDownloads[idx].speedBytesPerSecond = 0
                    self.activeDownloads[idx].failedMessage = error.localizedDescription
                    self.activeDownloads[idx].errorMessage = nil
                }
                self.lastErrorMessage = "「\(meta.name)」下载失败：\(error.localizedDescription)"
                AppLogger.shared.error("Offline", "BG download error name=\(meta.name) hasResume=\(savedResumeName != nil): \(error.localizedDescription)")
            }
        }
    }

    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            AppLogger.shared.info("Offline", "Background URLSession finished delivering events")
            self.backgroundEventsFinished = true
            self.finishBackgroundEventsIfReady()
        }
    }
}
