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
    let partFileName: String?

    init(
        meta: PendingDownloadMeta,
        bytesWritten: Int64,
        totalBytes: Int64,
        resumeFileName: String?,
        isLocalDecrypt: Bool,
        partFileName: String? = nil
    ) {
        self.meta = meta
        self.bytesWritten = bytesWritten
        self.totalBytes = totalBytes
        self.resumeFileName = resumeFileName
        self.isLocalDecrypt = isLocalDecrypt
        self.partFileName = partFileName
    }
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
    let rangeBaseOffset: Int64?
    let partFileName: String?

    init(
        jobID: String,
        id: String,
        serverID: UUID,
        serverName: String,
        path: String,
        name: String,
        fileExtension: String,
        isVideo: Bool,
        isImage: Bool,
        expectedSize: Int64,
        cryptProfileID: UUID?,
        cryptRetriedAuth: Bool,
        resumeAttempt: Int,
        rangeBaseOffset: Int64? = nil,
        partFileName: String? = nil
    ) {
        self.jobID = jobID
        self.id = id
        self.serverID = serverID
        self.serverName = serverName
        self.path = path
        self.name = name
        self.fileExtension = fileExtension
        self.isVideo = isVideo
        self.isImage = isImage
        self.expectedSize = expectedSize
        self.cryptProfileID = cryptProfileID
        self.cryptRetriedAuth = cryptRetriedAuth
        self.resumeAttempt = resumeAttempt
        self.rangeBaseOffset = rangeBaseOffset
        self.partFileName = partFileName
    }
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

struct ParsedContentRange: Equatable, Sendable {
    let start: Int64?
    let end: Int64?
    let total: Int64?
}

private enum StreamStopReason: Sendable {
    case none
    case pausedByUser
    case cancelledByUser
    case handedOffToBackground
    case alreadyComplete
    case rangeRejected
    case expiredLink(Int, String)
    case httpError(Int)
    case ioError(String)
}

private final class StreamTaskState: @unchecked Sendable {
    private let lock = NSLock()
    let meta: PendingDownloadMeta
    let partURL: URL
    let requestedOffset: Int64
    let knownServerTotalBytes: Int64

    private var fileHandle: FileHandle?
    private var bytesWritten: Int64
    private var expectedTotalBytes: Int64
    private var authoritativeTotalBytes: Int64 = 0
    private var stopReason: StreamStopReason = .none
    private var responseAccepted = false

    init(
        meta: PendingDownloadMeta,
        partURL: URL,
        requestedOffset: Int64,
        knownServerTotalBytes: Int64
    ) {
        self.meta = meta
        self.partURL = partURL
        self.requestedOffset = requestedOffset
        self.knownServerTotalBytes = knownServerTotalBytes
        self.bytesWritten = requestedOffset
        self.expectedTotalBytes = max(knownServerTotalBytes, meta.expectedSize)
        self.authoritativeTotalBytes = max(0, knownServerTotalBytes)
    }

    func prepareForResponse(
        appendAt offset: Int64?,
        expectedTotal: Int64,
        authoritativeTotal: Int64
    ) throws -> (written: Int64, total: Int64) {
        lock.lock()
        defer { lock.unlock() }
        guard case .none = stopReason else {
            return (bytesWritten, expectedTotalBytes)
        }
        try? fileHandle?.close()
        fileHandle = nil

        let fm = FileManager.default
        if !fm.fileExists(atPath: partURL.path) {
            fm.createFile(atPath: partURL.path, contents: nil)
        }
        let handle = try FileHandle(forUpdating: partURL)
        if let appendOffset = offset, appendOffset > 0 {
            try handle.truncate(atOffset: UInt64(appendOffset))
            try handle.seek(toOffset: UInt64(appendOffset))
            bytesWritten = appendOffset
        } else {
            try handle.truncate(atOffset: 0)
            try handle.seek(toOffset: 0)
            bytesWritten = 0
        }
        fileHandle = handle
        if expectedTotal > 0 {
            expectedTotalBytes = expectedTotal
        }
        authoritativeTotalBytes = authoritativeTotal > 0 ? authoritativeTotal : 0
        responseAccepted = true
        return (bytesWritten, expectedTotalBytes)
    }

    func appendData(_ data: Data) -> (written: Int64, total: Int64, failedMessage: String?)? {
        lock.lock()
        defer { lock.unlock() }
        guard case .none = stopReason, let handle = fileHandle else {
            return nil
        }
        do {
            try handle.write(contentsOf: data)
            bytesWritten += Int64(data.count)
            return (bytesWritten, expectedTotalBytes, nil)
        } catch {
            stopReason = .ioError(error.localizedDescription)
            try? handle.close()
            fileHandle = nil
            return (bytesWritten, expectedTotalBytes, error.localizedDescription)
        }
    }

    func markStopAndClose(_ reason: StreamStopReason) -> (written: Int64, total: Int64) {
        lock.lock()
        defer { lock.unlock() }
        if case .none = stopReason {
            stopReason = reason
        }
        if let handle = fileHandle {
            try? handle.synchronize()
            try? handle.close()
            fileHandle = nil
        }
        return (bytesWritten, expectedTotalBytes)
    }

    func closeAndSnapshot() -> (
        reason: StreamStopReason,
        written: Int64,
        total: Int64,
        authoritativeTotal: Int64,
        responseAccepted: Bool
    ) {
        lock.lock()
        defer { lock.unlock() }
        if let handle = fileHandle {
            try? handle.synchronize()
            try? handle.close()
            fileHandle = nil
        }
        return (stopReason, bytesWritten, expectedTotalBytes, authoritativeTotalBytes, responseAccepted)
    }

    var isStopped: Bool {
        lock.lock()
        defer { lock.unlock() }
        if case .none = stopReason { return false }
        return true
    }
}

private final class StreamStateRegistry: @unchecked Sendable {
    private let lock = NSLock()
    private var states: [Int: StreamTaskState] = [:]

    func set(_ state: StreamTaskState, forTaskID taskID: Int) {
        lock.lock()
        states[taskID] = state
        lock.unlock()
    }

    func get(forTaskID taskID: Int) -> StreamTaskState? {
        lock.lock()
        defer { lock.unlock() }
        return states[taskID]
    }

    func remove(forTaskID taskID: Int) -> StreamTaskState? {
        lock.lock()
        defer { lock.unlock() }
        return states.removeValue(forKey: taskID)
    }

    func removeAll() -> [StreamTaskState] {
        lock.lock()
        let values = Array(states.values)
        states.removeAll()
        lock.unlock()
        return values
    }
}

private final class StreamSessionDelegateProxy: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    weak var owner: OfflineManager?

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let owner else {
            completionHandler(.cancel)
            return
        }
        owner.handleStreamResponse(session: session, dataTask: dataTask, response: response, completionHandler: completionHandler)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        owner?.handleStreamData(session: session, dataTask: dataTask, data: data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        owner?.handleStreamComplete(session: session, task: task, error: error)
    }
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
    private let partDirectory: URL
    private let indexURL: URL
    private let pendingDownloadsURL: URL
    private let pendingDecryptsURL: URL
    private let pausedDownloadsURL: URL
    private let ioQueue = DispatchQueue(label: "com.openlistclient.offlineio", qos: .userInitiated)
    private let progressThrottle = ProgressThrottle(minInterval: 0.15)
    private let enableBackgroundSession: Bool
    private let updateSharedPathIndex: Bool
    private var urlSession: URLSession?
    private var streamSession: URLSession!
    private let streamDelegateProxy = StreamSessionDelegateProxy()
    private let streamStates = StreamStateRegistry()
    private var backgroundObserver: NSObjectProtocol?

    private var pendingDownloads: [String: PendingDownloadMeta] = [:] // jobID -> meta
    private var pendingDecrypts: [String: PendingDecryptMeta] = [:]   // jobID -> meta
    private var pausedDownloads: [String: PausedDownloadRecord] = [:] // recordID -> paused state
    private var taskObjects: [String: URLSessionDownloadTask] = [:]   // recordID -> background download task
    private var streamTaskObjects: [String: URLSessionDataTask] = [:] // recordID -> foreground stream task
    private var activeRequests: [String: URLRequest] = [:]            // recordID -> in-memory request (never persisted)
    private var knownServerTotals: [String: Int64] = [:]              // recordID -> authoritative server total bytes
    private var pausingIDs: Set<String> = []                          // recordID -> awaiting async BG pause callback
    private var pendingResumeAfterPauseIDs: Set<String> = []          // recordID -> resume tapped during BG pause
    private var cryptLinkTasks: [String: Task<Void, Never>] = [:]     // recordID -> link fetch task
    private var cryptLinkMetas: [String: PendingDownloadMeta] = [:]   // recordID -> metadata for active link refresh
    private struct PendingAutoResume {
        let task: Task<Void, Never>
        let meta: PendingDownloadMeta
        let resumeData: Data?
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
        guard enableBackgroundSession, Self.notifyOnComplete else { return }
        let center = UNUserNotificationCenter.current()
        center.getNotificationSettings { settings in
            guard settings.authorizationStatus == .notDetermined else { return }
            center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
        }
    }

    private func postCompletionNotification(name: String, sizeBytes: Int64) {
        guard enableBackgroundSession, Self.notifyOnComplete else { return }
        guard UIApplication.shared.applicationState != .active else { return }
        let content = UNMutableNotificationContent()
        content.title = "离线下载完成"
        content.body = "\(name)（\(Formatters.byteCount(sizeBytes))）"
        content.sound = .default
        let req = UNNotificationRequest(identifier: "ol_dl_\(UUID().uuidString)", content: content, trigger: nil)
        UNUserNotificationCenter.current().add(req)
    }

    private override convenience init() {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        let defaultBase = docs.appendingPathComponent("OfflineMedia", isDirectory: true)
        let streamCfg = URLSessionConfiguration.default
        streamCfg.urlCache = nil
        streamCfg.requestCachePolicy = .reloadIgnoringLocalCacheData
        streamCfg.waitsForConnectivity = true
        streamCfg.timeoutIntervalForRequest = 60
        streamCfg.timeoutIntervalForResource = 86400
        self.init(
            baseDirectory: defaultBase,
            foregroundConfiguration: streamCfg,
            enableBackgroundSession: true,
            updateSharedPathIndex: true
        )
    }

    /// Designated initializer supporting isolated unit-test instances without touching
    /// the app's background `URLSession` identifier or shared Documents directory.
    init(
        baseDirectory: URL,
        foregroundConfiguration: URLSessionConfiguration,
        enableBackgroundSession: Bool = false,
        updateSharedPathIndex: Bool = false
    ) {
        self.baseDirectory = baseDirectory
        self.encTempDirectory = baseDirectory.appendingPathComponent(".enc_tmp", isDirectory: true)
        self.resumeDirectory = baseDirectory.appendingPathComponent(".resume", isDirectory: true)
        self.partDirectory = baseDirectory.appendingPathComponent(".part", isDirectory: true)
        self.indexURL = baseDirectory.appendingPathComponent("index.json")
        self.pendingDownloadsURL = baseDirectory.appendingPathComponent("pending_downloads.json")
        self.pendingDecryptsURL = baseDirectory.appendingPathComponent("pending_decrypt.json")
        self.pausedDownloadsURL = baseDirectory.appendingPathComponent("paused_downloads.json")
        self.enableBackgroundSession = enableBackgroundSession
        self.updateSharedPathIndex = updateSharedPathIndex
        super.init()
        self.streamDelegateProxy.owner = self

        for dirURL in [baseDirectory, encTempDirectory, resumeDirectory, partDirectory] {
            try? fileManager.createDirectory(at: dirURL, withIntermediateDirectories: true)
            var dir = dirURL
            var rv = URLResourceValues()
            rv.isExcludedFromBackup = true
            try? dir.setResourceValues(rv)
            try? FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: dir.path
            )
        }

        self.streamSession = URLSession(
            configuration: foregroundConfiguration,
            delegate: streamDelegateProxy,
            delegateQueue: nil
        )

        if enableBackgroundSession {
            let cfg = URLSessionConfiguration.background(withIdentifier: Self.backgroundSessionIdentifier)
            cfg.isDiscretionary = false
            cfg.sessionSendsLaunchEvents = true
            cfg.waitsForConnectivity = true
            cfg.timeoutIntervalForRequest = 60
            cfg.timeoutIntervalForResource = 86400
            self.urlSession = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)

            backgroundObserver = NotificationCenter.default.addObserver(
                forName: UIApplication.didEnterBackgroundNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                Task { @MainActor [weak self] in
                    self?.handoffActiveStreamDownloadsToBackground()
                }
            }
        }

        loadIndex()
        loadPendingDownloads()
        loadPendingDecrypts()
        loadPausedDownloads()
        if enableBackgroundSession {
            reconcileBackgroundTasks()
        } else {
            recoverOrphanedPartDownloads()
        }
        resumePendingDecrypts()
    }

    func shutdownForTesting() {
        if let obs = backgroundObserver {
            NotificationCenter.default.removeObserver(obs)
            backgroundObserver = nil
        }
        for state in streamStates.removeAll() {
            _ = state.markStopAndClose(.cancelledByUser)
        }
        streamTaskObjects.values.forEach { $0.cancel() }
        streamTaskObjects.removeAll()
        streamSession.invalidateAndCancel()
        urlSession?.invalidateAndCancel()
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
        guard updateSharedPathIndex else { return }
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
        let partName = Self.partFilename(id: key)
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
            resumeAttempt: 0,
            rangeBaseOffset: 0,
            partFileName: partName
        )
        submitDownload(request: request, meta: meta)
        AppLogger.shared.info("Offline", "Enqueue name=\(object.name) path=\(normalized) url=\(AppLogger.safeURLString(remoteURL))")
    }

    /// Downloads the encrypted file directly from Google Drive (or other Range-capable upstream
    /// returned by `/api/fs/link`) into a durable `.part` ciphertext file while active in foreground
    /// (guaranteeing byte-exact HTTP `Range` pause/resume on any server), and hands off seamlessly to
    /// iOS background `URLSession` (`nsurlsessiond`) with `Range: bytes=<offset>-` when entering
    /// background. After completion, streams disk-to-disk rclone Crypt decryption locally with zero VPS bytes.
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
        AppLogger.shared.info("Offline", "Enqueue Crypt name=\(object.name) path=\(normalized)")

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
                                    "Stream-to-offline ciphertext copy failed name=\(objName): \(copyError.localizedDescription); falling back to direct download"
                                )
                            }
                        } else if pinned {
                            await CiphertextBlockStore.shared.unpin(fileKey: fileKey)
                        }
                    } else if cachedMeta.presentBlockCount > 0 {
                        AppLogger.shared.info(
                            "Offline",
                            "Partial ciphertext cache hit name=\(objName) blocks=\(cachedMeta.presentBlockCount)/\(cachedMeta.totalBlocks); proceeding with direct download"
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
                    let partName = Self.partFilename(id: key)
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
                        resumeAttempt: 0,
                        rangeBaseOffset: 0,
                        partFileName: partName
                    )
                    self.submitDownload(request: request, meta: meta, appendUIEntry: false)
                    AppLogger.shared.info("Offline", "Crypt direct download started name=\(objName)")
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
        if pausingIDs.contains(id) {
            pendingResumeAfterPauseIDs.remove(id)
            return
        }
        if let idx = activeDownloads.firstIndex(where: { $0.id == id }), activeDownloads[idx].isPaused {
            return
        }

        // 1. Pause during delayed auto-resume backoff: cancel backoff timer and preserve .part / resumeData synchronously.
        if let pendingAuto = autoResumeTasks.removeValue(forKey: id) {
            pendingAuto.task.cancel()
            let meta = pendingAuto.meta
            let partName = meta.partFileName ?? Self.partFilename(id: id)
            let partURL = partDirectory.appendingPathComponent(partName)
            let partSize = Self.fileSize(at: partURL)
            let written = max(partSize, activeDownloads.first(where: { $0.id == id })?.bytesWritten ?? 0)
            let total = max(activeDownloads.first(where: { $0.id == id })?.totalBytes ?? 0, meta.expectedSize)
            if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
                activeDownloads[idx].isPaused = true
                activeDownloads[idx].bytesWritten = written
                activeDownloads[idx].speedBytesPerSecond = 0
                activeDownloads[idx].errorMessage = "已暂停"
            }
            var savedResumeName: String? = nil
            if partSize == 0, let dataToWrite = pendingAuto.resumeData, !dataToWrite.isEmpty {
                let fname = "\(meta.jobID).resume"
                let dest = resumeDirectory.appendingPathComponent(fname)
                if (try? dataToWrite.write(to: dest, options: .atomic)) != nil {
                    savedResumeName = fname
                }
            }
            pausedDownloads[id] = PausedDownloadRecord(
                meta: meta,
                bytesWritten: written,
                totalBytes: total,
                resumeFileName: savedResumeName,
                isLocalDecrypt: false,
                partFileName: partSize > 0 ? partName : nil
            )
            if persist { savePausedDownloads() }
            return
        }

        // 2. Pause during local Crypt decryption: keep .enc temp file intact so resume is instant.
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

        // 3. Pause during foreground streaming download: flush & close .part synchronously — ZERO bytes lost!
        if let dataTask = streamTaskObjects.removeValue(forKey: id) {
            progressThrottle.clear(taskID: dataTask.taskIdentifier)
            let state = streamStates.get(forTaskID: dataTask.taskIdentifier)
            let jobID = dataTask.taskDescription ?? state?.meta.jobID ?? ""
            let snapshot = state?.markStopAndClose(.pausedByUser)
            dataTask.cancel()

            let meta = pendingDownloads.removeValue(forKey: jobID) ?? state?.meta
            if persist { savePendingDownloads() }
            guard let meta else {
                activeDownloads.removeAll { $0.id == id }
                return
            }

            let partName = meta.partFileName ?? Self.partFilename(id: id)
            let partURL = partDirectory.appendingPathComponent(partName)
            let actualPartSize = Self.fileSize(at: partURL)
            let written = actualPartSize > 0 ? actualPartSize : (snapshot?.written ?? 0)
            let total = max(
                snapshot?.total ?? 0,
                max(activeDownloads.first(where: { $0.id == id })?.totalBytes ?? 0, meta.expectedSize)
            )
            if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
                activeDownloads[idx].isPaused = true
                activeDownloads[idx].bytesWritten = written
                activeDownloads[idx].speedBytesPerSecond = 0
                if total > 0 {
                    activeDownloads[idx].totalBytes = total
                    activeDownloads[idx].progress = min(1.0, max(0.0, Double(written) / Double(total)))
                }
                activeDownloads[idx].errorMessage = "已暂停"
            }
            speedSamples.removeValue(forKey: id)
            pausedDownloads[id] = PausedDownloadRecord(
                meta: meta,
                bytesWritten: written,
                totalBytes: total,
                resumeFileName: nil,
                isLocalDecrypt: false,
                partFileName: written > 0 ? partName : nil
            )
            if persist { savePausedDownloads() }
            AppLogger.shared.info("Offline", "Paused stream download name=\(meta.name) partBytes=\(written)/\(total)")
            return
        }

        // 4. Pause during Crypt /api/fs/link or fresh-link preparation before the network task exists.
        if let lt = cryptLinkTasks.removeValue(forKey: id) {
            lt.cancel()
            let linkMeta = cryptLinkMetas.removeValue(forKey: id)
            let partName = linkMeta?.partFileName ?? Self.partFilename(id: id)
            let partURL = partDirectory.appendingPathComponent(partName)
            let partSize = Self.fileSize(at: partURL)
            if let linkMeta, (partSize > 0 || activeDownloads.contains(where: { $0.id == id })) {
                let total = max(activeDownloads.first(where: { $0.id == id })?.totalBytes ?? 0, linkMeta.expectedSize)
                pausedDownloads[id] = PausedDownloadRecord(
                    meta: linkMeta,
                    bytesWritten: partSize,
                    totalBytes: total,
                    resumeFileName: nil,
                    isLocalDecrypt: false,
                    partFileName: partSize > 0 ? partName : nil
                )
                if persist { savePausedDownloads() }
                if let existingIdx = activeDownloads.firstIndex(where: { $0.id == id }) {
                    activeDownloads[existingIdx].isPaused = true
                    activeDownloads[existingIdx].bytesWritten = partSize
                    activeDownloads[existingIdx].speedBytesPerSecond = 0
                    activeDownloads[existingIdx].errorMessage = "已暂停"
                }
            } else {
                activeDownloads.removeAll { $0.id == id }
            }
            return
        }

        // 5. Pause active background URLSessionDownloadTask (e.g. after returning from background):
        // Gate rapid Resume taps via `pausingIDs` until `cancel(byProducingResumeData:)` finishes rescuing bytes into `.part`.
        guard let task = taskObjects.removeValue(forKey: id) else { return }
        let jobID = task.taskDescription ?? ""
        guard let meta = pendingDownloads.removeValue(forKey: jobID) else {
            task.cancel()
            activeDownloads.removeAll { $0.id == id }
            return
        }
        if persist { savePendingDownloads() }
        progressThrottle.clear(taskID: task.taskIdentifier)

        let baseOffset = meta.rangeBaseOffset ?? 0
        let partName = meta.partFileName ?? Self.partFilename(id: id)
        let partURL = partDirectory.appendingPathComponent(partName)
        let bgHTTPStatus = (task.response as? HTTPURLResponse)?.statusCode
        let written = max(
            Self.fileSize(at: partURL),
            activeDownloads.first(where: { $0.id == id })?.bytesWritten ?? (baseOffset + task.countOfBytesReceived)
        )
        let total = max(
            activeDownloads.first(where: { $0.id == id })?.totalBytes ?? 0,
            task.countOfBytesExpectedToReceive > 0 ? (baseOffset + task.countOfBytesExpectedToReceive) : meta.expectedSize
        )
        if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
            activeDownloads[idx].isPaused = true
            activeDownloads[idx].speedBytesPerSecond = 0
            activeDownloads[idx].errorMessage = "正在暂停..."
        }

        pausingIDs.insert(id)
        pausedDownloads[id] = PausedDownloadRecord(
            meta: meta,
            bytesWritten: written,
            totalBytes: total,
            resumeFileName: nil,
            isLocalDecrypt: false,
            partFileName: Self.fileSize(at: partURL) > 0 ? partName : nil
        )
        if persist { savePausedDownloads() }

        let resumeDir = self.resumeDirectory
        task.cancel(byProducingResumeData: { [weak self] resumeData in
            var rescuedPartBytes: Int64 = Self.fileSize(at: partURL)
            var savedResumeName: String? = nil
            var savedResumeURL: URL? = nil

            if let resumeData, !resumeData.isEmpty {
                if let merged = Self.rescueResumeTempFile(
                    from: resumeData,
                    toPartURL: partURL,
                    baseOffset: baseOffset,
                    httpStatusCode: bgHTTPStatus
                ), merged > 0 {
                    rescuedPartBytes = merged
                } else if rescuedPartBytes == 0 {
                    let fname = "\(meta.jobID).resume"
                    let dest = resumeDir.appendingPathComponent(fname)
                    do {
                        try resumeData.write(to: dest, options: .atomic)
                        savedResumeName = fname
                        savedResumeURL = dest
                    } catch {
                        AppLogger.shared.warn("Offline", "Failed saving resume data: \(error.localizedDescription)")
                    }
                }
            }

            Task { @MainActor [weak self] in
                guard let self else { return }
                self.pausingIDs.remove(id)
                let wantsImmediateResume = self.pendingResumeAfterPauseIDs.remove(id) != nil

                guard self.pausedDownloads[id]?.meta.jobID == meta.jobID else {
                    if let savedResumeURL {
                        self.ioQueue.async { try? FileManager.default.removeItem(at: savedResumeURL) }
                    }
                    return
                }

                let finalWritten = max(rescuedPartBytes, written)
                let finalPartName = rescuedPartBytes > 0 ? partName : nil
                self.pausedDownloads[id] = PausedDownloadRecord(
                    meta: meta,
                    bytesWritten: finalWritten,
                    totalBytes: total,
                    resumeFileName: savedResumeName,
                    isLocalDecrypt: false,
                    partFileName: finalPartName
                )
                self.savePausedDownloads()
                if let idx = self.activeDownloads.firstIndex(where: { $0.id == id }) {
                    self.activeDownloads[idx].bytesWritten = finalWritten
                    if total > 0 {
                        self.activeDownloads[idx].totalBytes = total
                        self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(finalWritten) / Double(total)))
                    }
                    self.activeDownloads[idx].errorMessage = "已暂停"
                }
                AppLogger.shared.info(
                    "Offline",
                    "Paused BG download name=\(meta.name) rescuedPartBytes=\(rescuedPartBytes) hasResumePlist=\(savedResumeName != nil)"
                )

                if wantsImmediateResume {
                    self.resumeDownloadInternal(id: id, persist: true)
                }
            }
        })
    }

    func resumeDownload(id: String) {
        resumeDownloadInternal(id: id, persist: true)
    }

    private func resumeDownloadInternal(id: String, persist: Bool) {
        // If user tapped Resume while an async background cancel(byProducingResumeData:) is still in flight,
        // wait for the rescue callback to finish so we NEVER race into a byte-0 restart.
        if pausingIDs.contains(id) {
            pendingResumeAfterPauseIDs.insert(id)
            if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
                activeDownloads[idx].errorMessage = "正在恢复..."
            }
            return
        }

        guard let record = pausedDownloads.removeValue(forKey: id) else { return }
        if persist { savePausedDownloads() }

        let partName = record.partFileName ?? record.meta.partFileName ?? Self.partFilename(id: id)
        let partURL = partDirectory.appendingPathComponent(partName)
        var partSize = Self.fileSize(at: partURL)

        // Upgrade bridge: if a legacy v1.9.4 paused record has a `.resume` plist but no `.part` yet,
        // rescue its temp file into our durable `.part` file before resuming.
        if partSize == 0, let fname = record.resumeFileName {
            let resumeURL = resumeDirectory.appendingPathComponent(fname)
            if let data = try? Data(contentsOf: resumeURL), !data.isEmpty {
                if let rescued = Self.rescueResumeTempFile(
                    from: data,
                    toPartURL: partURL,
                    baseOffset: record.meta.rangeBaseOffset ?? 0,
                    httpStatusCode: nil
                ), rescued > 0 {
                    partSize = rescued
                    ioQueue.async { try? FileManager.default.removeItem(at: resumeURL) }
                }
            }
        }

        if let idx = activeDownloads.firstIndex(where: { $0.id == id }) {
            activeDownloads[idx].isPaused = false
            activeDownloads[idx].failedMessage = nil
            activeDownloads[idx].speedBytesPerSecond = 0
            activeDownloads[idx].errorMessage = record.isLocalDecrypt ? "正在本地解密..." : nil
            if !record.isLocalDecrypt && partSize > 0 {
                activeDownloads[idx].bytesWritten = partSize
                let denom = max(activeDownloads[idx].totalBytes, record.totalBytes)
                if denom > 0 {
                    activeDownloads[idx].totalBytes = denom
                    activeDownloads[idx].progress = min(1.0, max(0.0, Double(partSize) / Double(denom)))
                }
            }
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

        let effectiveExpected = record.totalBytes > 0 ? record.totalBytes : record.meta.expectedSize

        // Fast path: if we still have the in-memory request from this session, resume immediately via
        // Range: bytes=<partSize>- on the foreground streaming engine (0 extra API calls; auto-refreshes on 401/403).
        if let cachedReq = activeRequests[id] {
            let meta = PendingDownloadMeta(
                jobID: UUID().uuidString,
                id: record.meta.id,
                serverID: record.meta.serverID,
                serverName: record.meta.serverName,
                path: record.meta.path,
                name: record.meta.name,
                fileExtension: record.meta.fileExtension,
                isVideo: record.meta.isVideo,
                isImage: record.meta.isImage,
                expectedSize: effectiveExpected,
                cryptProfileID: record.meta.cryptProfileID,
                cryptRetriedAuth: false,
                resumeAttempt: 0,
                rangeBaseOffset: partSize,
                partFileName: partName
            )
            submitDownload(request: cachedReq, meta: meta, appendUIEntry: false)
            AppLogger.shared.info("Offline", "Resumed download via Range offset=\(partSize) name=\(meta.name)")
            return
        }

        // Legacy fallback when no `.part` bytes exist and no cached request exists, but a `.resume` plist is still on disk.
        if partSize == 0, let fname = record.resumeFileName, let bgSession = urlSession {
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
                    expectedSize: effectiveExpected,
                    cryptProfileID: record.meta.cryptProfileID,
                    cryptRetriedAuth: false,
                    resumeAttempt: 0,
                    rangeBaseOffset: 0,
                    partFileName: partName
                )
                let task = bgSession.downloadTask(withResumeData: data)
                task.taskDescription = newJobID
                pendingDownloads[newJobID] = meta
                if persist { savePendingDownloads() }
                taskObjects[meta.id] = task
                task.resume()
                AppLogger.shared.info("Offline", "Resumed legacy download from resumeData name=\(meta.name)")
                return
            }
        }

        // Fresh link + Range resume (e.g. app was terminated while paused — `.part` still holds all downloaded bytes!).
        let resumeMeta = PendingDownloadMeta(
            jobID: record.meta.jobID,
            id: record.meta.id,
            serverID: record.meta.serverID,
            serverName: record.meta.serverName,
            path: record.meta.path,
            name: record.meta.name,
            fileExtension: record.meta.fileExtension,
            isVideo: record.meta.isVideo,
            isImage: record.meta.isImage,
            expectedSize: effectiveExpected,
            cryptProfileID: record.meta.cryptProfileID,
            cryptRetriedAuth: false,
            resumeAttempt: 0,
            rangeBaseOffset: partSize,
            partFileName: partName
        )
        if record.meta.cryptProfileID != nil {
            retryCryptWithFreshLink(meta: resumeMeta, markRetriedAuth: false)
            return
        }
        refreshPlaintextLinkAndStart(meta: resumeMeta, markRetriedAuth: false)
    }

    private func refreshPlaintextLinkAndStart(meta: PendingDownloadMeta, markRetriedAuth: Bool) {
        guard let server = Self.loadSavedServer(id: meta.serverID),
              let baseURL = server.baseURL else {
            activeDownloads.removeAll { $0.id == meta.id }
            lastErrorMessage = "「\(meta.name)」恢复失败：找不到关联服务器。"
            return
        }
        let id = meta.id
        let token = KeychainStore.get(KeychainStore.tokenKey(serverID: server.id))
        let bgGuard = BackgroundTaskGuard()
        bgGuard.start(name: "OpenListResume")
        let task = Task { [weak self] in
            defer { bgGuard.end() }
            let api = OpenListAPI(baseURL: baseURL, token: token)
            var resolvedURL: URL?
            if let info = try? await api.getFile(path: meta.path),
               !info.rawURL.isEmpty {
                resolvedURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
            }
            if resolvedURL == nil {
                resolvedURL = PathUtils.directDownloadURL(base: baseURL, path: meta.path, sign: nil)
            }
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self else { return }
                self.cryptLinkTasks.removeValue(forKey: id)
                self.cryptLinkMetas.removeValue(forKey: id)
                guard !Task.isCancelled, self.activeDownloads.contains(where: { $0.id == id && !$0.isPaused }) else { return }
                guard let url = resolvedURL else {
                    self.activeDownloads.removeAll { $0.id == id }
                    self.lastErrorMessage = "「\(meta.name)」恢复下载失败：无法解析地址。"
                    return
                }
                var req = URLRequest(url: url)
                req.allowsCellularAccess = Self.allowsCellularDownload
                if let token, !token.isEmpty, PathUtils.isSameOrigin(url, baseURL) {
                    req.setValue(token, forHTTPHeaderField: "Authorization")
                }
                let partName = meta.partFileName ?? Self.partFilename(id: id)
                let offset = Self.fileSize(at: self.partDirectory.appendingPathComponent(partName))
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
                    cryptProfileID: nil,
                    cryptRetriedAuth: markRetriedAuth,
                    resumeAttempt: 0,
                    rangeBaseOffset: offset,
                    partFileName: partName
                )
                self.submitDownload(request: req, meta: retryMeta, appendUIEntry: false)
                AppLogger.shared.info("Offline", "Resumed download via fresh link offset=\(offset) name=\(meta.name)")
            }
        }
        cryptLinkTasks[id] = task
        cryptLinkMetas[id] = meta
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
        pausingIDs.remove(id)
        pendingResumeAfterPauseIDs.remove(id)
        activeRequests.removeValue(forKey: id)
        knownServerTotals.removeValue(forKey: id)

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
        cryptLinkMetas.removeValue(forKey: id)
        if let lt = cryptLinkTasks.removeValue(forKey: id) {
            lt.cancel()
        }
        if let flag = activeDecryptFlags[id] {
            userCancelledDecryptIDs.insert(id)
            flag.cancel()
        }
        if let dataTask = streamTaskObjects.removeValue(forKey: id) {
            if let state = streamStates.get(forTaskID: dataTask.taskIdentifier) {
                _ = state.markStopAndClose(.cancelledByUser)
            }
            if let jobID = dataTask.taskDescription {
                pendingDownloads.removeValue(forKey: jobID)
                savePendingDownloads()
            }
            progressThrottle.clear(taskID: dataTask.taskIdentifier)
            dataTask.cancel()
        }
        if let task = taskObjects.removeValue(forKey: id) {
            if let jobID = task.taskDescription {
                pendingDownloads.removeValue(forKey: jobID)
                savePendingDownloads()
            }
            progressThrottle.clear(taskID: task.taskIdentifier)
            task.cancel()
        }

        // Remove durable `.part` file for this download.
        let partURL = partDirectory.appendingPathComponent(Self.partFilename(id: id))
        ioQueue.async { try? FileManager.default.removeItem(at: partURL) }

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

        speedSamples.removeValue(forKey: id)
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
        pausingIDs.removeAll()
        pendingResumeAfterPauseIDs.removeAll()
        activeRequests.removeAll()
        knownServerTotals.removeAll()

        for pendingAuto in autoResumeTasks.values { pendingAuto.task.cancel() }
        autoResumeTasks.removeAll()
        for lt in cryptLinkTasks.values { lt.cancel() }
        cryptLinkTasks.removeAll()
        cryptLinkMetas.removeAll()
        for (id, flag) in activeDecryptFlags {
            userCancelledDecryptIDs.insert(id)
            flag.cancel()
        }
        for state in streamStates.removeAll() {
            _ = state.markStopAndClose(.cancelledByUser)
        }
        for dataTask in streamTaskObjects.values { dataTask.cancel() }
        streamTaskObjects.removeAll()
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
        speedSamples.removeAll()
        activeDownloads.removeAll()
        let partDir = self.partDirectory
        let urls = files.map { localURL(for: $0) } + encURLs + resumeURLs
        ioQueue.async {
            for url in urls {
                try? FileManager.default.removeItem(at: url)
            }
            if let partItems = try? FileManager.default.contentsOfDirectory(at: partDir, includingPropertiesForKeys: nil) {
                for item in partItems {
                    try? FileManager.default.removeItem(at: item)
                }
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

    // MARK: - Download Submission & Background Handoff

    /// Starts a download using the foreground `.part` + HTTP `Range` stream engine when active
    /// (guaranteeing instant, server-agnostic pause/resume), or directly via the background
    /// `URLSession` if the app is already running in `.background`.
    private func submitDownload(
        request: URLRequest,
        meta: PendingDownloadMeta,
        appendUIEntry: Bool = true
    ) {
        var cleanReq = request
        cleanReq.setValue(nil, forHTTPHeaderField: "Range")
        cleanReq.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        activeRequests[meta.id] = cleanReq

        let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
        let partURL = partDirectory.appendingPathComponent(partName)
        let existingOffset = Self.fileSize(at: partURL)

        let shouldUseBackground = enableBackgroundSession && UIApplication.shared.applicationState == .background
        if shouldUseBackground, urlSession != nil {
            var bgReq = cleanReq
            if existingOffset > 0 {
                bgReq.setValue("bytes=\(existingOffset)-", forHTTPHeaderField: "Range")
            }
            let bgMeta = PendingDownloadMeta(
                jobID: meta.jobID,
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
                resumeAttempt: meta.resumeAttempt,
                rangeBaseOffset: existingOffset,
                partFileName: partName
            )
            submitBackgroundDownload(request: bgReq, meta: bgMeta, appendUIEntry: appendUIEntry)
            return
        }

        var streamReq = cleanReq
        if existingOffset > 0 {
            streamReq.setValue("bytes=\(existingOffset)-", forHTTPHeaderField: "Range")
        }
        let effectiveMeta = PendingDownloadMeta(
            jobID: meta.jobID,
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
            resumeAttempt: meta.resumeAttempt,
            rangeBaseOffset: existingOffset,
            partFileName: partName
        )

        let task = streamSession.dataTask(with: streamReq)
        task.taskDescription = effectiveMeta.jobID
        let state = StreamTaskState(
            meta: effectiveMeta,
            partURL: partURL,
            requestedOffset: existingOffset,
            knownServerTotalBytes: knownServerTotals[effectiveMeta.id] ?? 0
        )
        streamStates.set(state, forTaskID: task.taskIdentifier)
        pendingDownloads[effectiveMeta.jobID] = effectiveMeta
        savePendingDownloads()
        streamTaskObjects[effectiveMeta.id] = task

        if appendUIEntry && !activeDownloads.contains(where: { $0.id == effectiveMeta.id }) {
            let denom = max(effectiveMeta.expectedSize, knownServerTotals[effectiveMeta.id] ?? 0)
            let prog = denom > 0 ? min(1.0, max(0.0, Double(existingOffset) / Double(denom))) : 0
            activeDownloads.append(ActiveDownloadTask(
                id: effectiveMeta.id,
                name: effectiveMeta.name,
                isVideo: effectiveMeta.isVideo,
                progress: prog,
                bytesWritten: existingOffset,
                totalBytes: denom,
                errorMessage: nil
            ))
        }
        task.resume()
    }

    private func submitBackgroundDownload(
        request: URLRequest,
        meta: PendingDownloadMeta,
        appendUIEntry: Bool = true
    ) {
        guard let bgSession = urlSession else {
            submitDownload(request: request, meta: meta, appendUIEntry: appendUIEntry)
            return
        }
        let task = bgSession.downloadTask(with: request)
        task.taskDescription = meta.jobID
        pendingDownloads[meta.jobID] = meta
        savePendingDownloads()
        taskObjects[meta.id] = task
        if appendUIEntry && !activeDownloads.contains(where: { $0.id == meta.id }) {
            let offset = meta.rangeBaseOffset ?? 0
            let prog = meta.expectedSize > 0 ? min(1.0, max(0.0, Double(offset) / Double(meta.expectedSize))) : 0
            activeDownloads.append(ActiveDownloadTask(
                id: meta.id,
                name: meta.name,
                isVideo: meta.isVideo,
                progress: prog,
                bytesWritten: offset,
                totalBytes: meta.expectedSize,
                errorMessage: nil
            ))
        }
        task.resume()
    }

    /// Seamlessly transfers any active foreground `.part` streaming downloads to `nsurlsessiond`
    /// with `Range: bytes=<offset>-` when the app enters background / screen locks.
    func handoffActiveStreamDownloadsToBackground() {
        guard enableBackgroundSession, urlSession != nil else { return }
        let entries = Array(streamTaskObjects)
        guard !entries.isEmpty else { return }

        let bgGuard = BackgroundTaskGuard()
        bgGuard.start(name: "OpenListBackgroundHandoff")
        defer { bgGuard.end() }

        for (id, dataTask) in entries {
            guard activeDownloads.contains(where: { $0.id == id && !$0.isPaused }) else { continue }
            guard let state = streamStates.get(forTaskID: dataTask.taskIdentifier) else { continue }
            guard let baseReq = activeRequests[id] else { continue }

            let jobID = dataTask.taskDescription ?? state.meta.jobID
            let snapshot = state.markStopAndClose(.handedOffToBackground)
            dataTask.cancel()
            streamTaskObjects.removeValue(forKey: id)
            progressThrottle.clear(taskID: dataTask.taskIdentifier)
            let oldMeta = pendingDownloads.removeValue(forKey: jobID) ?? state.meta

            let offset = Self.fileSize(at: state.partURL)
            var bgReq = baseReq
            if offset > 0 {
                bgReq.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range")
            } else {
                bgReq.setValue(nil, forHTTPHeaderField: "Range")
            }

            let newJobID = UUID().uuidString
            let bgMeta = PendingDownloadMeta(
                jobID: newJobID,
                id: oldMeta.id,
                serverID: oldMeta.serverID,
                serverName: oldMeta.serverName,
                path: oldMeta.path,
                name: oldMeta.name,
                fileExtension: oldMeta.fileExtension,
                isVideo: oldMeta.isVideo,
                isImage: oldMeta.isImage,
                expectedSize: max(snapshot.total, oldMeta.expectedSize),
                cryptProfileID: oldMeta.cryptProfileID,
                cryptRetriedAuth: oldMeta.cryptRetriedAuth,
                resumeAttempt: oldMeta.resumeAttempt,
                rangeBaseOffset: offset,
                partFileName: state.partURL.lastPathComponent
            )
            submitBackgroundDownload(request: bgReq, meta: bgMeta, appendUIEntry: false)
            AppLogger.shared.info(
                "Offline",
                "Handed off download to BG session name=\(bgMeta.name) offset=\(offset)"
            )
        }
    }

    private func recoverOrphanedPartDownloads() {
        var converted = 0
        for (jobID, meta) in Array(pendingDownloads) {
            pendingDownloads.removeValue(forKey: jobID)
            guard pausedDownloads[meta.id] == nil else { continue }
            let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
            let partSize = Self.fileSize(at: partDirectory.appendingPathComponent(partName))
            guard partSize > 0 else { continue }
            let total = max(meta.expectedSize, partSize)
            let rec = PausedDownloadRecord(
                meta: meta,
                bytesWritten: partSize,
                totalBytes: total,
                resumeFileName: nil,
                isLocalDecrypt: false,
                partFileName: partName
            )
            pausedDownloads[meta.id] = rec
            if !activeDownloads.contains(where: { $0.id == meta.id }) {
                let prog = total > 0 ? min(1.0, max(0.0, Double(partSize) / Double(total))) : 0
                activeDownloads.append(ActiveDownloadTask(
                    id: meta.id,
                    name: meta.name,
                    isVideo: meta.isVideo,
                    progress: prog,
                    bytesWritten: partSize,
                    totalBytes: total,
                    errorMessage: "已暂停",
                    isPaused: true
                ))
            }
            converted += 1
        }
        if converted > 0 {
            savePendingDownloads()
            savePausedDownloads()
        }
    }

    private func reconcileBackgroundTasks() {
        guard let bgSession = urlSession else { return }
        bgSession.getAllTasks { [weak self] tasks in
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
                        let baseOffset = meta.rangeBaseOffset ?? 0
                        let written = baseOffset + dl.countOfBytesReceived
                        let total = dl.countOfBytesExpectedToReceive > 0
                            ? (baseOffset + dl.countOfBytesExpectedToReceive)
                            : meta.expectedSize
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
                        guard let self, let bgSession = self.urlSession else { return }
                        bgSession.getAllTasks { [weak self] freshTasks in
                            Task { @MainActor [weak self] in
                                guard let self else { return }
                                let currentLive = Set(freshTasks.compactMap { ($0 as? URLSessionDownloadTask)?.taskDescription })
                                var pruned = 0
                                var recovered = 0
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
                                        && self.streamTaskObjects[meta.id] == nil
                                        && self.autoResumeTasks[meta.id] == nil {
                                        // If a durable `.part` file exists (e.g. app was force-quit mid-download),
                                        // preserve it as a paused task so the user can resume without losing bytes.
                                        let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
                                        let partSize = Self.fileSize(at: self.partDirectory.appendingPathComponent(partName))
                                        if partSize > 0 {
                                            let total = max(meta.expectedSize, partSize)
                                            self.pausedDownloads[meta.id] = PausedDownloadRecord(
                                                meta: meta,
                                                bytesWritten: partSize,
                                                totalBytes: total,
                                                resumeFileName: nil,
                                                isLocalDecrypt: false,
                                                partFileName: partName
                                            )
                                            let prog = total > 0 ? min(1.0, max(0.0, Double(partSize) / Double(total))) : 0
                                            if let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) {
                                                self.activeDownloads[idx].isPaused = true
                                                self.activeDownloads[idx].bytesWritten = partSize
                                                self.activeDownloads[idx].totalBytes = total
                                                self.activeDownloads[idx].progress = prog
                                                self.activeDownloads[idx].errorMessage = "已暂停"
                                            } else {
                                                self.activeDownloads.append(ActiveDownloadTask(
                                                    id: meta.id,
                                                    name: meta.name,
                                                    isVideo: meta.isVideo,
                                                    progress: prog,
                                                    bytesWritten: partSize,
                                                    totalBytes: total,
                                                    errorMessage: "已暂停",
                                                    isPaused: true
                                                ))
                                            }
                                            recovered += 1
                                        } else {
                                            self.activeDownloads.removeAll { $0.id == meta.id }
                                        }
                                    }
                                }
                                if pruned > 0 {
                                    self.savePendingDownloads()
                                    if recovered > 0 {
                                        self.savePausedDownloads()
                                    }
                                    AppLogger.shared.info("Offline", "Reconciled \(pruned) pending entries (recovered \(recovered) partial downloads)")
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

    private func retryCryptWithFreshLink(meta: PendingDownloadMeta, markRetriedAuth: Bool = true) {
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
                    self.cryptLinkMetas.removeValue(forKey: meta.id)
                    guard !Task.isCancelled, self.activeDownloads.contains(where: { $0.id == meta.id && !$0.isPaused }) else { return }
                    let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
                    let offset = Self.fileSize(at: self.partDirectory.appendingPathComponent(partName))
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
                        cryptRetriedAuth: markRetriedAuth,
                        resumeAttempt: 0,
                        rangeBaseOffset: offset,
                        partFileName: partName
                    )
                    self.submitDownload(request: req, meta: retryMeta, appendUIEntry: false)
                    AppLogger.shared.info("Offline", "Crypt link refreshed & resumed offset=\(offset) name=\(meta.name)")
                }
            } catch {
                let cancelled = Task.isCancelled || (error is CancellationError)
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    self.cryptLinkTasks.removeValue(forKey: meta.id)
                    self.cryptLinkMetas.removeValue(forKey: meta.id)
                    guard !cancelled else { return }
                    let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
                    let partSize = Self.fileSize(at: self.partDirectory.appendingPathComponent(partName))
                    if partSize > 0 {
                        self.markPausedWithFailure(meta: meta, partName: partName, written: partSize, message: "刷新直链失败：\(error.localizedDescription)")
                    } else {
                        self.activeDownloads.removeAll { $0.id == meta.id }
                    }
                    self.lastErrorMessage = "「\(meta.name)」刷新直链失败：\(error.localizedDescription)"
                    AppLogger.shared.error("Offline", "Crypt relink failed name=\(meta.name): \(error.localizedDescription)")
                }
            }
        }
        cryptLinkTasks[meta.id] = task
        cryptLinkMetas[meta.id] = meta
    }

    private func markPausedWithFailure(
        meta: PendingDownloadMeta,
        partName: String,
        written: Int64,
        message: String,
        resumeFileName: String? = nil
    ) {
        let total = max(
            activeDownloads.first(where: { $0.id == meta.id })?.totalBytes ?? 0,
            max(meta.expectedSize, written)
        )
        pausedDownloads[meta.id] = PausedDownloadRecord(
            meta: meta,
            bytesWritten: written,
            totalBytes: total,
            resumeFileName: resumeFileName,
            isLocalDecrypt: false,
            partFileName: written > 0 ? partName : nil
        )
        savePausedDownloads()
        if let idx = activeDownloads.firstIndex(where: { $0.id == meta.id }) {
            activeDownloads[idx].isPaused = true
            activeDownloads[idx].bytesWritten = written
            if total > 0 {
                activeDownloads[idx].totalBytes = total
                activeDownloads[idx].progress = min(1.0, max(0.0, Double(written) / Double(total)))
            }
            activeDownloads[idx].speedBytesPerSecond = 0
            activeDownloads[idx].failedMessage = message
            activeDownloads[idx].errorMessage = nil
        }
    }

    private func finalizeCompletedFile(sourceURL: URL, meta: PendingDownloadMeta) async {
        activeRequests.removeValue(forKey: meta.id)
        knownServerTotals.removeValue(forKey: meta.id)

        // If this was a direct Crypt encrypted download, move to .enc_tmp off MainActor and decrypt locally!
        if let profileID = meta.cryptProfileID {
            let encName = "\(meta.jobID).enc"
            let encDest = encTempDirectory.appendingPathComponent(encName)
            let encMoveError = await Task.detached(priority: .userInitiated) { () -> Error? in
                let fm = FileManager.default
                do {
                    try? fm.removeItem(at: encDest)
                    try fm.moveItem(at: sourceURL, to: encDest)
                    return nil
                } catch {
                    try? fm.removeItem(at: sourceURL)
                    return error
                }
            }.value
            if let encMoveError {
                activeDownloads.removeAll { $0.id == meta.id }
                lastErrorMessage = "「\(meta.name)」暂存加密文件失败：\(encMoveError.localizedDescription)"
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
            pendingDecrypts[meta.jobID] = decryptMeta
            savePendingDecrypts()
            AppLogger.shared.info("Offline", "Crypt download done, starting local decrypt name=\(meta.name)")
            startDecrypt(meta: decryptMeta)
            return
        }

        // Normal plaintext download: move directly into OfflineMedia directory.
        activeDownloads.removeAll { $0.id == meta.id }
        let filename = Self.hashedFilename(id: meta.id, ext: meta.fileExtension)
        let dest = baseDirectory.appendingPathComponent(filename)
        let moveResult = await Task.detached(priority: .userInitiated) { () -> Result<Int64, Error> in
            let fm = FileManager.default
            try? fm.removeItem(at: dest)
            do {
                try fm.moveItem(at: sourceURL, to: dest)
                let attrs = try? fm.attributesOfItem(atPath: dest.path)
                let size = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
                return .success(size)
            } catch {
                try? fm.removeItem(at: sourceURL)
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
            files.removeAll { $0.id == record.id }
            files.insert(record, at: 0)
            saveIndex()
            speedSamples.removeValue(forKey: meta.id)
            postCompletionNotification(name: meta.name, sizeBytes: size)
            AppLogger.shared.info("Offline", "Download complete name=\(meta.name) bytes=\(size)")
            if enableBackgroundSession {
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            }
        case .failure(let error):
            lastErrorMessage = "「\(meta.name)」写入离线目录失败：\(error.localizedDescription)"
            AppLogger.shared.error("Offline", "Move failed name=\(meta.name): \(error.localizedDescription)")
        }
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
                    if self.enableBackgroundSession {
                        UINotificationFeedbackGenerator().notificationOccurred(.success)
                    }
                    return true
                }
                if committed {
                    try? FileManager.default.removeItem(at: encURL)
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
            let partName = record.partFileName ?? record.meta.partFileName ?? Self.partFilename(id: record.meta.id)
            let diskBytes = record.isLocalDecrypt ? 0 : Self.fileSize(at: partDirectory.appendingPathComponent(partName))
            let written = diskBytes > 0 ? diskBytes : record.bytesWritten
            let total = max(record.totalBytes, written)
            let prog = total > 0 ? min(1.0, max(0.0, Double(written) / Double(total))) : 0
            activeDownloads.append(ActiveDownloadTask(
                id: record.meta.id,
                name: record.meta.name,
                isVideo: record.meta.isVideo,
                progress: prog,
                bytesWritten: written,
                totalBytes: total,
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

    nonisolated static func hashedFilename(id: String, ext: String) -> String {
        let digest = SHA256.hash(data: Data(id.utf8)).map { String(format: "%02x", $0) }.joined()
        return "\(digest).\(ext)"
    }

    nonisolated static func partFilename(id: String) -> String {
        let digest = SHA256.hash(data: Data(id.utf8)).map { String(format: "%02x", $0) }.joined()
        return "\(digest).part"
    }

    nonisolated static func fileSize(at url: URL) -> Int64 {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let num = attrs[.size] as? NSNumber else {
            return 0
        }
        return max(0, num.int64Value)
    }

    /// Parses RFC 9110 `Content-Range` headers such as:
    /// - `bytes 1024-2047/4096`
    /// - `bytes 1024-2047/*`
    /// - `bytes */4096`
    nonisolated static func parseContentRange(_ header: String?) -> ParsedContentRange? {
        guard let raw = header?.trimmingCharacters(in: .whitespacesAndNewlines),
              !raw.isEmpty else {
            return nil
        }
        let lower = raw.lowercased()
        guard lower.hasPrefix("bytes ") else { return nil }
        let spec = String(raw.dropFirst(6)).trimmingCharacters(in: .whitespaces)
        let slashParts = spec.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false)
        guard slashParts.count == 2 else { return nil }

        let rangePart = slashParts[0].trimmingCharacters(in: .whitespaces)
        let totalPart = slashParts[1].trimmingCharacters(in: .whitespaces)
        let total: Int64? = (totalPart == "*") ? nil : Int64(totalPart)
        if totalPart != "*", (total == nil || (total ?? -1) < 0) {
            return nil
        }

        if rangePart == "*" {
            return ParsedContentRange(start: nil, end: nil, total: total)
        }
        let dashParts = rangePart.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        guard dashParts.count == 2,
              let start = Int64(dashParts[0].trimmingCharacters(in: .whitespaces)),
              let end = Int64(dashParts[1].trimmingCharacters(in: .whitespaces)),
              start >= 0,
              end >= start else {
            return nil
        }
        return ParsedContentRange(start: start, end: end, total: total)
    }

    /// Extracts the ephemeral CFNetwork temporary file URL from a `URLSession` `resumeData` plist.
    nonisolated static func extractResumeTempFileURL(
        from resumeData: Data,
        temporaryDirectory: URL = FileManager.default.temporaryDirectory
    ) -> URL? {
        guard let plist = try? PropertyListSerialization.propertyList(
            from: resumeData,
            options: [],
            format: nil
        ) as? [String: Any] else {
            return nil
        }
        if let tempName = plist["NSURLSessionResumeInfoTempFileName"] as? String, !tempName.isEmpty {
            let safeLeaf = (tempName as NSString).lastPathComponent
            guard !safeLeaf.isEmpty, safeLeaf != ".", safeLeaf != ".." else { return nil }
            let candidate = temporaryDirectory.appendingPathComponent(safeLeaf)
            if FileManager.default.fileExists(atPath: candidate.path) {
                return candidate
            }
        }
        if let localPath = plist["NSURLSessionResumeInfoLocalPath"] as? String, !localPath.isEmpty {
            let candidate = URL(fileURLWithPath: localPath)
            if FileManager.default.fileExists(atPath: candidate.path) {
                return candidate
            }
        }
        return nil
    }

    /// Streams `sourceURL` onto the end of `destinationURL` after truncating `destinationURL` to `baseOffset`.
    /// Returns the combined file size on success.
    nonisolated static func appendChunkFile(
        from sourceURL: URL,
        to destinationURL: URL,
        baseOffset: Int64
    ) throws -> Int64 {
        let fm = FileManager.default
        guard baseOffset >= 0 else {
            throw NSError(domain: "OfflineMerge", code: 1, userInfo: [NSLocalizedDescriptionKey: "无效续传偏移量"])
        }
        if baseOffset == 0 {
            try? fm.removeItem(at: destinationURL)
            do {
                try fm.moveItem(at: sourceURL, to: destinationURL)
            } catch {
                try fm.copyItem(at: sourceURL, to: destinationURL)
                try? fm.removeItem(at: sourceURL)
            }
            return fileSize(at: destinationURL)
        }

        let currentDestSize = fileSize(at: destinationURL)
        guard currentDestSize >= baseOffset else {
            throw NSError(
                domain: "OfflineMerge",
                code: 2,
                userInfo: [NSLocalizedDescriptionKey: "局部缓存文件长度不足 (\(currentDestSize) < \(baseOffset))"]
            )
        }

        let reader = try FileHandle(forReadingFrom: sourceURL)
        defer { try? reader.close() }
        let writer = try FileHandle(forUpdating: destinationURL)
        defer { try? writer.close() }

        try writer.truncate(atOffset: UInt64(baseOffset))
        try writer.seek(toOffset: UInt64(baseOffset))

        let chunkSize = 512 * 1024
        var totalWritten = baseOffset
        while true {
            var eof = false
            try autoreleasepool {
                guard let chunk = try reader.read(upToCount: chunkSize), !chunk.isEmpty else {
                    eof = true
                    return
                }
                try writer.write(contentsOf: chunk)
                totalWritten += Int64(chunk.count)
            }
            if eof { break }
        }
        try writer.synchronize()
        try? fm.removeItem(at: sourceURL)
        return totalWritten
    }

    /// Rescues CFNetwork's ephemeral temp file referenced by `resumeData` into our durable `.part` file.
    nonisolated static func rescueResumeTempFile(
        from resumeData: Data,
        toPartURL partURL: URL,
        baseOffset: Int64,
        httpStatusCode: Int?,
        temporaryDirectory: URL = FileManager.default.temporaryDirectory
    ) -> Int64? {
        guard let tempURL = extractResumeTempFileURL(
            from: resumeData,
            temporaryDirectory: temporaryDirectory
        ) else {
            return nil
        }
        let deltaSize = fileSize(at: tempURL)
        guard deltaSize > 0 else {
            try? FileManager.default.removeItem(at: tempURL)
            return nil
        }

        let existingPartSize = fileSize(at: partURL)
        if baseOffset > 0 && httpStatusCode == 206 && existingPartSize >= baseOffset {
            return try? appendChunkFile(from: tempURL, to: partURL, baseOffset: baseOffset)
        }
        if baseOffset == 0 || (httpStatusCode == 200 && deltaSize > existingPartSize) {
            return try? appendChunkFile(from: tempURL, to: partURL, baseOffset: 0)
        }
        // When status code is unavailable (e.g. legacy upgrade), only replace if we have no `.part` yet.
        if existingPartSize == 0 {
            return try? appendChunkFile(from: tempURL, to: partURL, baseOffset: 0)
        }
        return nil
    }

    // MARK: - Foreground Durable `.part` + HTTP Range Engine Callbacks (via StreamSessionDelegateProxy)

    nonisolated fileprivate func handleStreamResponse(
        session: URLSession,
        dataTask: URLSessionDataTask,
        response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let state = streamStates.get(forTaskID: dataTask.taskIdentifier) else {
            completionHandler(.cancel)
            return
        }
        guard !state.isStopped else {
            completionHandler(.cancel)
            return
        }

        guard let http = response as? HTTPURLResponse else {
            let authExpected = response.expectedContentLength > 0 ? response.expectedContentLength : 0
            let expected = authExpected > 0 ? authExpected : state.meta.expectedSize
            do {
                _ = try state.prepareForResponse(
                    appendAt: nil,
                    expectedTotal: expected,
                    authoritativeTotal: authExpected
                )
                completionHandler(.allow)
            } catch {
                _ = state.markStopAndClose(.ioError(error.localizedDescription))
                completionHandler(.cancel)
            }
            return
        }

        let status = http.statusCode
        let contentType = (http.value(forHTTPHeaderField: "Content-Type") ?? http.mimeType ?? "").lowercased()
        let parsedRange = Self.parseContentRange(http.value(forHTTPHeaderField: "Content-Range"))
        AppLogger.shared.info("Offline", "Stream response status=\(status) offset=\(state.requestedOffset) name=\(state.meta.name)")

        // 1. Handle HTTP 416 Range Not Satisfiable
        if status == 416 && state.requestedOffset > 0 {
            if let total = parsedRange?.total, total == state.requestedOffset {
                _ = state.markStopAndClose(.alreadyComplete)
            } else {
                _ = state.markStopAndClose(.rangeRejected)
            }
            completionHandler(.cancel)
            return
        }

        // 2. Handle expired/auth errors (preserve `.part` intact so link refresh resumes from exact offset!)
        if status == 400 || status == 401 || status == 403 || status == 404 {
            _ = state.markStopAndClose(.expiredLink(status, contentType))
            completionHandler(.cancel)
            return
        }

        // 3. Reject other non-2xx responses
        guard (200...299).contains(status) else {
            _ = state.markStopAndClose(.httpError(status))
            completionHandler(.cancel)
            return
        }

        // 4. Guard against cloud drivers returning HTTP 200 HTML/JSON error pages for Crypt signed links
        let extLower = state.meta.fileExtension.lowercased()
        let expectsHTMLOrJSON = (extLower == "html" || extLower == "htm" || extLower == "json")
        if status == 200,
           state.meta.cryptProfileID != nil,
           !expectsHTMLOrJSON,
           (contentType.contains("text/html") || contentType.contains("application/json")) {
            _ = state.markStopAndClose(.expiredLink(200, contentType))
            completionHandler(.cancel)
            return
        }

        // 5. Handle HTTP 206 Partial Content vs HTTP 200 Full Response
        if status == 206 && state.requestedOffset > 0 {
            guard let parsedRange, parsedRange.start == state.requestedOffset else {
                _ = state.markStopAndClose(.rangeRejected)
                completionHandler(.cancel)
                return
            }
            if state.knownServerTotalBytes > 0,
               let remoteTotal = parsedRange.total,
               remoteTotal > 0,
               remoteTotal != state.knownServerTotalBytes {
                _ = state.markStopAndClose(.rangeRejected)
                completionHandler(.cancel)
                return
            }
            let authoritativeTotal: Int64
            if let t = parsedRange.total, t > 0 {
                authoritativeTotal = t
            } else if http.expectedContentLength > 0 {
                authoritativeTotal = state.requestedOffset + http.expectedContentLength
            } else {
                authoritativeTotal = 0
            }
            let total = authoritativeTotal > 0 ? authoritativeTotal : state.meta.expectedSize
            do {
                let (written, resolvedTotal) = try state.prepareForResponse(
                    appendAt: state.requestedOffset,
                    expectedTotal: total,
                    authoritativeTotal: authoritativeTotal
                )
                let metaID = state.meta.id
                let jobID = state.meta.jobID
                Task { @MainActor [weak self] in
                    guard let self, self.pendingDownloads[jobID] != nil else { return }
                    if authoritativeTotal > 0 {
                        self.knownServerTotals[metaID] = authoritativeTotal
                    }
                    self.speedSamples[metaID] = (written, Date())
                    if let idx = self.activeDownloads.firstIndex(where: { $0.id == metaID }) {
                        self.activeDownloads[idx].bytesWritten = written
                        if resolvedTotal > 0 {
                            self.activeDownloads[idx].totalBytes = resolvedTotal
                            self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(written) / Double(resolvedTotal)))
                        }
                    }
                }
                completionHandler(.allow)
            } catch {
                _ = state.markStopAndClose(.ioError(error.localizedDescription))
                completionHandler(.cancel)
            }
            return
        }

        // HTTP 200 (either fresh download OR server ignored Range) or 206 starting at 0
        if status == 206 && state.requestedOffset == 0 {
            if let start = parsedRange?.start, start != 0 {
                _ = state.markStopAndClose(.rangeRejected)
                completionHandler(.cancel)
                return
            }
        }
        let authoritativeTotal: Int64
        if let t = parsedRange?.total, t > 0 {
            authoritativeTotal = t
        } else if http.expectedContentLength > 0 {
            authoritativeTotal = http.expectedContentLength
        } else {
            authoritativeTotal = 0
        }
        let total = authoritativeTotal > 0 ? authoritativeTotal : state.meta.expectedSize
        if state.requestedOffset > 0 {
            AppLogger.shared.warn(
                "Offline",
                "Server returned HTTP \(status) ignoring Range bytes=\(state.requestedOffset)- for name=\(state.meta.name); writing from byte 0"
            )
        }
        do {
            let (written, resolvedTotal) = try state.prepareForResponse(
                appendAt: nil,
                expectedTotal: total,
                authoritativeTotal: authoritativeTotal
            )
            let metaID = state.meta.id
            let jobID = state.meta.jobID
            Task { @MainActor [weak self] in
                guard let self, self.pendingDownloads[jobID] != nil else { return }
                if authoritativeTotal > 0 {
                    self.knownServerTotals[metaID] = authoritativeTotal
                }
                self.speedSamples[metaID] = (written, Date())
                if let idx = self.activeDownloads.firstIndex(where: { $0.id == metaID }) {
                    self.activeDownloads[idx].bytesWritten = written
                    if resolvedTotal > 0 {
                        self.activeDownloads[idx].totalBytes = resolvedTotal
                        self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(written) / Double(resolvedTotal)))
                    }
                }
            }
            completionHandler(.allow)
        } catch {
            _ = state.markStopAndClose(.ioError(error.localizedDescription))
            completionHandler(.cancel)
        }
    }

    nonisolated fileprivate func handleStreamData(
        session: URLSession,
        dataTask: URLSessionDataTask,
        data: Data
    ) {
        guard let state = streamStates.get(forTaskID: dataTask.taskIdentifier) else { return }
        guard let result = state.appendData(data) else { return }
        if result.failedMessage != nil {
            dataTask.cancel()
            return
        }
        let taskID = dataTask.taskIdentifier
        let jobID = state.meta.jobID
        let written = result.written
        let total = result.total
        let force = total > 0 && written >= total
        guard progressThrottle.shouldEmit(taskID: taskID, force: force) else { return }
        Task { @MainActor [weak self] in
            guard let self,
                  let meta = self.pendingDownloads[jobID],
                  let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id && !$0.isPaused }) else { return }
            let denom = total > 0 ? total : self.activeDownloads[idx].totalBytes
            let now = Date()
            if let prev = self.speedSamples[meta.id] {
                let dt = now.timeIntervalSince(prev.date)
                let db = written - prev.bytes
                if dt >= 0.15 && db >= 0 {
                    let instant = Double(db) / dt
                    let existing = self.activeDownloads[idx].speedBytesPerSecond
                    self.activeDownloads[idx].speedBytesPerSecond = existing > 0 ? (existing * 0.65 + instant * 0.35) : instant
                }
            }
            self.speedSamples[meta.id] = (written, now)
            self.activeDownloads[idx].bytesWritten = written
            if denom > 0 {
                self.activeDownloads[idx].totalBytes = denom
                self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(written) / Double(denom)))
            }
        }
    }

    // MARK: - URLSessionDownloadDelegate (Background `nsurlsessiond` Session)

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didResumeAtOffset fileOffset: Int64,
        expectedTotalBytes: Int64
    ) {
        let jobID = downloadTask.taskDescription ?? ""
        Task { @MainActor [weak self] in
            guard let self,
                  let meta = self.pendingDownloads[jobID],
                  let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) else { return }
            let baseOffset = meta.rangeBaseOffset ?? 0
            let effectiveWritten = baseOffset + fileOffset
            let denom = expectedTotalBytes > 0 ? (baseOffset + expectedTotalBytes) : self.activeDownloads[idx].totalBytes
            self.speedSamples[meta.id] = (effectiveWritten, Date())
            self.activeDownloads[idx].bytesWritten = effectiveWritten
            if denom > 0 {
                self.activeDownloads[idx].totalBytes = denom
                self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(effectiveWritten) / Double(denom)))
            }
            AppLogger.shared.info("Offline", "BG task resumed at offset=\(effectiveWritten) name=\(meta.name)")
        }
    }

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        let taskID = downloadTask.taskIdentifier
        let jobID = downloadTask.taskDescription ?? ""
        let httpStatus = (downloadTask.response as? HTTPURLResponse)?.statusCode
        let contentRange = (downloadTask.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Range")
        let rangeTotal = Self.parseContentRange(contentRange)?.total
        let force = totalBytesExpectedToWrite > 0 && totalBytesWritten >= totalBytesExpectedToWrite
        guard progressThrottle.shouldEmit(taskID: taskID, force: force) else { return }
        Task { @MainActor [weak self] in
            guard let self,
                  let meta = self.pendingDownloads[jobID],
                  let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) else { return }
            let baseOffset = (httpStatus == 206) ? (meta.rangeBaseOffset ?? 0) : 0
            let effectiveWritten = baseOffset + totalBytesWritten
            let denom: Int64
            if let rangeTotal, rangeTotal > 0 {
                denom = rangeTotal
            } else if totalBytesExpectedToWrite > 0 {
                denom = baseOffset + totalBytesExpectedToWrite
            } else {
                denom = self.activeDownloads[idx].totalBytes
            }
            let now = Date()
            if let prev = self.speedSamples[meta.id] {
                let dt = now.timeIntervalSince(prev.date)
                let db = effectiveWritten - prev.bytes
                if dt >= 0.15 && db >= 0 {
                    let instant = Double(db) / dt
                    let existing = self.activeDownloads[idx].speedBytesPerSecond
                    self.activeDownloads[idx].speedBytesPerSecond = existing > 0 ? (existing * 0.65 + instant * 0.35) : instant
                }
            }
            self.speedSamples[meta.id] = (effectiveWritten, now)
            self.activeDownloads[idx].bytesWritten = effectiveWritten
            if denom > 0 {
                self.activeDownloads[idx].totalBytes = denom
                self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(effectiveWritten) / Double(denom)))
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
            let parsedRange = Self.parseContentRange(http.value(forHTTPHeaderField: "Content-Range"))
            try? FileManager.default.removeItem(at: location)
            enterBackgroundWork()
            Task { @MainActor [weak self] in
                guard let self else { return }
                defer { self.leaveBackgroundWork() }
                guard let meta = self.pendingDownloads.removeValue(forKey: jobID) else { return }
                self.savePendingDownloads()
                self.taskObjects.removeValue(forKey: meta.id)

                let baseOffset = meta.rangeBaseOffset ?? 0
                let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
                let partURL = self.partDirectory.appendingPathComponent(partName)

                // Handle HTTP 416 on background Range request
                if status == 416 && baseOffset > 0 {
                    if let total = parsedRange?.total, total == baseOffset, Self.fileSize(at: partURL) == baseOffset {
                        await self.finalizeCompletedFile(sourceURL: partURL, meta: meta)
                        return
                    }
                    try? FileManager.default.removeItem(at: partURL)
                    if meta.resumeAttempt < 1 {
                        let resetMeta = PendingDownloadMeta(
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
                            cryptProfileID: meta.cryptProfileID,
                            cryptRetriedAuth: meta.cryptRetriedAuth,
                            resumeAttempt: meta.resumeAttempt + 1,
                            rangeBaseOffset: 0,
                            partFileName: partName
                        )
                        if let cachedReq = self.activeRequests[meta.id] {
                            self.submitDownload(request: cachedReq, meta: resetMeta, appendUIEntry: false)
                            return
                        } else if meta.cryptProfileID != nil {
                            self.retryCryptWithFreshLink(meta: resetMeta, markRetriedAuth: false)
                            return
                        } else {
                            self.refreshPlaintextLinkAndStart(meta: resetMeta, markRetriedAuth: false)
                            return
                        }
                    }
                }

                if likelyExpired, !meta.cryptRetriedAuth {
                    AppLogger.shared.warn("Offline", "BG HTTP \(status); refreshing link while keeping .part for \(meta.name)")
                    if meta.cryptProfileID != nil {
                        self.retryCryptWithFreshLink(meta: meta, markRetriedAuth: true)
                    } else {
                        self.refreshPlaintextLinkAndStart(meta: meta, markRetriedAuth: true)
                    }
                    return
                }

                let partSize = Self.fileSize(at: partURL)
                if partSize > 0 {
                    self.markPausedWithFailure(meta: meta, partName: partName, written: partSize, message: "HTTP \(status)")
                } else {
                    self.activeDownloads.removeAll { $0.id == meta.id }
                }
                self.lastErrorMessage = "「\(meta.name)」下载失败（HTTP \(status)）"
                AppLogger.shared.error("Offline", "HTTP \(status) name=\(meta.name) path=\(meta.path)")
            }
            return
        }

        let httpResponse = downloadTask.response as? HTTPURLResponse
        let statusCode = httpResponse?.statusCode ?? 200
        let parsedRange = Self.parseContentRange(httpResponse?.value(forHTTPHeaderField: "Content-Range"))
        let responseLooksExpired = Self.isLikelyExpiredDirectLink(response: downloadTask.response)
        let responseContentType = httpResponse?.value(forHTTPHeaderField: "Content-Type")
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
                self.pausingIDs.remove(pausedEntry.key)
                self.pendingResumeAfterPauseIDs.remove(pausedEntry.key)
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
                    self.retryCryptWithFreshLink(meta: meta, markRetriedAuth: true)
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

            // Stitch Range continuation onto durable `.part` if this background task resumed at `rangeBaseOffset > 0`.
            let baseOffset = meta.rangeBaseOffset ?? 0
            let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
            let partURL = self.partDirectory.appendingPathComponent(partName)
            let finalSourceURL: URL

            if baseOffset > 0 && statusCode == 206 {
                guard let parsedRange, parsedRange.start == baseOffset else {
                    self.ioQueue.async {
                        try? FileManager.default.removeItem(at: tmpCopy)
                        try? FileManager.default.removeItem(at: partURL)
                    }
                    self.activeDownloads.removeAll { $0.id == meta.id }
                    self.lastErrorMessage = "「\(meta.name)」断点续传校验不一致，请重新下载。"
                    return
                }
                let mergeResult = await Task.detached(priority: .userInitiated) { () -> Result<Int64, Error> in
                    do {
                        let size = try Self.appendChunkFile(from: tmpCopy, to: partURL, baseOffset: baseOffset)
                        return .success(size)
                    } catch {
                        try? FileManager.default.removeItem(at: tmpCopy)
                        return .failure(error)
                    }
                }.value
                switch mergeResult {
                case .success:
                    finalSourceURL = partURL
                case .failure(let err):
                    self.markPausedWithFailure(
                        meta: meta,
                        partName: partName,
                        written: Self.fileSize(at: partURL),
                        message: "合并分片失败：\(err.localizedDescription)"
                    )
                    self.lastErrorMessage = "「\(meta.name)」合并续传分片失败：\(err.localizedDescription)"
                    return
                }
            } else {
                // Full HTTP 200 (or baseOffset == 0): tmpCopy is the complete file; clean any stale `.part`.
                self.ioQueue.async { try? FileManager.default.removeItem(at: partURL) }
                finalSourceURL = tmpCopy
            }

            await self.finalizeCompletedFile(sourceURL: finalSourceURL, meta: meta)
        }
    }

    nonisolated fileprivate func handleStreamComplete(
        session: URLSession,
        task: URLSessionTask,
        error: Error?
    ) {
        let taskID = task.taskIdentifier
        progressThrottle.clear(taskID: taskID)

        guard let state = streamStates.remove(forTaskID: taskID) else { return }
        let snap = state.closeAndSnapshot()
        let meta = state.meta
        let partURL = state.partURL
        let nsErr = error as NSError?
        let isCancelled = nsErr?.code == NSURLErrorCancelled

        Task { @MainActor [weak self] in
            guard let self else { return }
            if self.streamTaskObjects[meta.id]?.taskIdentifier == taskID {
                self.streamTaskObjects.removeValue(forKey: meta.id)
            }

            switch snap.reason {
            case .pausedByUser, .cancelledByUser, .handedOffToBackground:
                // Handled synchronously at the call site; never touch state or delete `.part`.
                return

            case .alreadyComplete:
                self.pendingDownloads.removeValue(forKey: meta.jobID)
                self.savePendingDownloads()
                await self.finalizeCompletedFile(sourceURL: partURL, meta: meta)
                return

            case .rangeRejected:
                self.pendingDownloads.removeValue(forKey: meta.jobID)
                self.savePendingDownloads()
                self.knownServerTotals.removeValue(forKey: meta.id)
                try? FileManager.default.removeItem(at: partURL)
                if meta.resumeAttempt < 1,
                   self.activeDownloads.contains(where: { $0.id == meta.id && !$0.isPaused }) {
                    let resetMeta = PendingDownloadMeta(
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
                        cryptProfileID: meta.cryptProfileID,
                        cryptRetriedAuth: meta.cryptRetriedAuth,
                        resumeAttempt: meta.resumeAttempt + 1,
                        rangeBaseOffset: 0,
                        partFileName: partURL.lastPathComponent
                    )
                    if let cachedReq = self.activeRequests[meta.id] {
                        self.submitDownload(request: cachedReq, meta: resetMeta, appendUIEntry: false)
                        return
                    } else if meta.cryptProfileID != nil {
                        self.retryCryptWithFreshLink(meta: resetMeta, markRetriedAuth: false)
                        return
                    } else {
                        self.refreshPlaintextLinkAndStart(meta: resetMeta, markRetriedAuth: false)
                        return
                    }
                }
                self.markPausedWithFailure(meta: meta, partName: partURL.lastPathComponent, written: 0, message: "服务器不支持该续传范围，请重试")
                return

            case .expiredLink(let status, let contentType):
                self.pendingDownloads.removeValue(forKey: meta.jobID)
                self.savePendingDownloads()
                if !meta.cryptRetriedAuth,
                   self.activeDownloads.contains(where: { $0.id == meta.id && !$0.isPaused }) {
                    AppLogger.shared.warn(
                        "Offline",
                        "Stream HTTP \(status) (\(contentType)); refreshing link while keeping .part (\(Self.fileSize(at: partURL))B) for \(meta.name)"
                    )
                    if meta.cryptProfileID != nil {
                        self.retryCryptWithFreshLink(meta: meta, markRetriedAuth: true)
                    } else {
                        self.refreshPlaintextLinkAndStart(meta: meta, markRetriedAuth: true)
                    }
                    return
                }
                let diskBytes = Self.fileSize(at: partURL)
                self.markPausedWithFailure(
                    meta: meta,
                    partName: partURL.lastPathComponent,
                    written: diskBytes,
                    message: status == 200 ? "直链返回异常内容（\(contentType)）" : "直链已失效（HTTP \(status)）"
                )
                self.lastErrorMessage = "「\(meta.name)」下载失败（HTTP \(status)）"
                return

            case .httpError(let status):
                self.pendingDownloads.removeValue(forKey: meta.jobID)
                self.savePendingDownloads()
                let diskBytes = Self.fileSize(at: partURL)
                self.markPausedWithFailure(meta: meta, partName: partURL.lastPathComponent, written: diskBytes, message: "HTTP \(status)")
                self.lastErrorMessage = "「\(meta.name)」下载失败（HTTP \(status)）"
                return

            case .ioError(let message):
                self.pendingDownloads.removeValue(forKey: meta.jobID)
                self.savePendingDownloads()
                let diskBytes = Self.fileSize(at: partURL)
                self.markPausedWithFailure(meta: meta, partName: partURL.lastPathComponent, written: diskBytes, message: message)
                self.lastErrorMessage = "「\(meta.name)」写入失败：\(message)"
                return

            case .none:
                guard self.pendingDownloads.removeValue(forKey: meta.jobID) != nil else { return }
                self.savePendingDownloads()

                if let error {
                    self.speedSamples.removeValue(forKey: meta.id)
                    if isCancelled {
                        return
                    }
                    let diskBytes = Self.fileSize(at: partURL)
                    if meta.resumeAttempt < 2,
                       self.activeDownloads.contains(where: { $0.id == meta.id && !$0.isPaused }) {
                        self.scheduleStreamAutoResume(meta: meta, partURL: partURL, written: diskBytes, errorDescription: error.localizedDescription)
                        return
                    }
                    self.markPausedWithFailure(meta: meta, partName: partURL.lastPathComponent, written: diskBytes, message: error.localizedDescription)
                    self.lastErrorMessage = "「\(meta.name)」下载失败：\(error.localizedDescription)"
                    AppLogger.shared.error("Offline", "Stream download error name=\(meta.name) partBytes=\(diskBytes): \(error.localizedDescription)")
                    return
                }

                // Completed without error — verify file integrity if server gave an authoritative HTTP length
                let diskBytes = Self.fileSize(at: partURL)
                if snap.responseAccepted && snap.authoritativeTotal > 0 && diskBytes < snap.authoritativeTotal {
                    if meta.resumeAttempt < 2,
                       self.activeDownloads.contains(where: { $0.id == meta.id && !$0.isPaused }) {
                        self.scheduleStreamAutoResume(
                            meta: meta,
                            partURL: partURL,
                            written: diskBytes,
                            errorDescription: "连接提前断开 (\(diskBytes)/\(snap.authoritativeTotal))"
                        )
                        return
                    }
                    self.markPausedWithFailure(
                        meta: meta,
                        partName: partURL.lastPathComponent,
                        written: diskBytes,
                        message: "下载不完整（\(diskBytes)/\(snap.authoritativeTotal)）"
                    )
                    return
                }
                await self.finalizeCompletedFile(sourceURL: partURL, meta: meta)
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let taskID = task.taskIdentifier
        progressThrottle.clear(taskID: taskID)

        // Background URLSessionDownloadTask completion with error
        let jobID = task.taskDescription ?? ""
        guard let error else { return }
        let nsErr = error as NSError
        let isCancelled = nsErr.code == NSURLErrorCancelled
        let resumeData = nsErr.userInfo[NSURLSessionDownloadTaskResumeData] as? Data
        let bgStatus = (task.response as? HTTPURLResponse)?.statusCode

        enterBackgroundWork()
        Task { @MainActor [weak self] in
            guard let self else { return }
            defer { self.leaveBackgroundWork() }
            guard let meta = self.pendingDownloads.removeValue(forKey: jobID) else { return }
            self.savePendingDownloads()
            self.taskObjects.removeValue(forKey: meta.id)

            let baseOffset = meta.rangeBaseOffset ?? 0
            let partName = meta.partFileName ?? Self.partFilename(id: meta.id)
            let partURL = self.partDirectory.appendingPathComponent(partName)

            // Rescue any partial bytes produced by nsurlsessiond into our durable `.part` file.
            var rescuedPartBytes = Self.fileSize(at: partURL)
            if let resumeData, !resumeData.isEmpty {
                let rescued = await Task.detached(priority: .userInitiated) { () -> Int64? in
                    Self.rescueResumeTempFile(
                        from: resumeData,
                        toPartURL: partURL,
                        baseOffset: baseOffset,
                        httpStatusCode: bgStatus
                    )
                }.value
                if let rescued, rescued > 0 {
                    rescuedPartBytes = rescued
                }
            }

            if !isCancelled, (rescuedPartBytes > 0 || (resumeData != nil && !(resumeData?.isEmpty ?? true))), meta.resumeAttempt < 2 {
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
                    resumeAttempt: meta.resumeAttempt + 1,
                    rangeBaseOffset: rescuedPartBytes,
                    partFileName: partName
                )
                if UIApplication.shared.applicationState == .background {
                    if let cachedReq = self.activeRequests[meta.id], rescuedPartBytes > 0 {
                        var bgReq = cachedReq
                        bgReq.setValue("bytes=\(rescuedPartBytes)-", forHTTPHeaderField: "Range")
                        self.submitBackgroundDownload(request: bgReq, meta: retryMeta, appendUIEntry: false)
                        AppLogger.shared.warn("Offline", "Transient error in BG, Range auto-resuming (\(retryMeta.resumeAttempt)/2) offset=\(rescuedPartBytes) name=\(meta.name)")
                        return
                    } else if let resumeData, !resumeData.isEmpty, let bgSession = self.urlSession {
                        let resumed = bgSession.downloadTask(withResumeData: resumeData)
                        resumed.taskDescription = retryJobID
                        self.pendingDownloads[retryJobID] = retryMeta
                        self.savePendingDownloads()
                        self.taskObjects[meta.id] = resumed
                        resumed.resume()
                        AppLogger.shared.warn("Offline", "Transient error in BG, auto-resuming (\(retryMeta.resumeAttempt)/2) name=\(meta.name): \(error.localizedDescription)")
                        return
                    }
                }
                self.scheduleStreamAutoResume(
                    meta: meta,
                    partURL: partURL,
                    written: rescuedPartBytes,
                    errorDescription: error.localizedDescription,
                    legacyResumeData: rescuedPartBytes == 0 ? resumeData : nil
                )
                return
            }

            self.speedSamples.removeValue(forKey: meta.id)
            if isCancelled {
                self.activeDownloads.removeAll { $0.id == meta.id }
            } else {
                var savedResumeName: String? = nil
                if rescuedPartBytes == 0, let resumeData, !resumeData.isEmpty {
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
                    if ok { savedResumeName = fname }
                }
                let written = max(rescuedPartBytes, self.activeDownloads.first(where: { $0.id == meta.id })?.bytesWritten ?? 0)
                self.markPausedWithFailure(
                    meta: meta,
                    partName: partName,
                    written: written,
                    message: error.localizedDescription,
                    resumeFileName: savedResumeName
                )
                self.lastErrorMessage = "「\(meta.name)」下载失败：\(error.localizedDescription)"
                AppLogger.shared.error("Offline", "BG download error name=\(meta.name) partBytes=\(rescuedPartBytes) hasResume=\(savedResumeName != nil): \(error.localizedDescription)")
            }
        }
    }

    private func scheduleStreamAutoResume(
        meta: PendingDownloadMeta,
        partURL: URL,
        written: Int64,
        errorDescription: String,
        legacyResumeData: Data? = nil
    ) {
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
            cryptProfileID: meta.cryptProfileID,
            cryptRetriedAuth: meta.cryptRetriedAuth,
            resumeAttempt: meta.resumeAttempt + 1,
            rangeBaseOffset: written,
            partFileName: partURL.lastPathComponent
        )
        if let idx = activeDownloads.firstIndex(where: { $0.id == meta.id }) {
            activeDownloads[idx].speedBytesPerSecond = 0
            activeDownloads[idx].bytesWritten = max(written, activeDownloads[idx].bytesWritten)
            activeDownloads[idx].errorMessage = "网络波动，正在自动续传..."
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
            if let cachedReq = self.activeRequests[meta.id] {
                self.submitDownload(request: cachedReq, meta: retryMeta, appendUIEntry: false)
                AppLogger.shared.warn("Offline", "Transient error, Range auto-resuming (\(retryMeta.resumeAttempt)/2) offset=\(written) name=\(meta.name): \(errorDescription)")
            } else if let legacyResumeData, !legacyResumeData.isEmpty, let bgSession = self.urlSession {
                let resumed = bgSession.downloadTask(withResumeData: legacyResumeData)
                resumed.taskDescription = retryMeta.jobID
                self.pendingDownloads[retryMeta.jobID] = retryMeta
                self.savePendingDownloads()
                self.taskObjects[meta.id] = resumed
                resumed.resume()
            } else if meta.cryptProfileID != nil {
                self.retryCryptWithFreshLink(meta: retryMeta, markRetriedAuth: false)
            } else {
                self.refreshPlaintextLinkAndStart(meta: retryMeta, markRetriedAuth: false)
            }
        }
        autoResumeTasks[meta.id] = PendingAutoResume(task: retryTask, meta: retryMeta, resumeData: legacyResumeData)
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
