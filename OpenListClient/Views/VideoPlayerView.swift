import SwiftUI
import UIKit
import AVKit
import AVFoundation
import Photos

@MainActor
private final class VideoDownloadSaver: NSObject, ObservableObject, URLSessionDownloadDelegate {
    @Published var isDownloading: Bool = false
    @Published var progress: Double = 0
    @Published var hasKnownTotalBytes: Bool = true
    @Published var downloadedBytes: Int64 = 0
    @Published var statusText: String?

    private var session: URLSession?
    private var task: URLSessionDownloadTask?
    private var cryptTask: Task<Void, Never>?
    private var completion: ((Result<Void, Error>) -> Void)?
    private let progressThrottle = ProgressThrottle(minInterval: 0.12)
    private var backgroundTaskID: UIBackgroundTaskIdentifier = .invalid

    func start(
        url: URL,
        serverBase: URL,
        token: String?,
        fileExtension: String,
        completion: @escaping (Result<Void, Error>) -> Void
    ) {
        cancel()
        self.completion = completion
        isDownloading = true
        progress = 0
        hasKnownTotalBytes = true
        downloadedBytes = 0
        statusText = "正在下载视频..."

        let cfg = URLSessionConfiguration.default
        let s = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)
        session = s
        var req = URLRequest(url: url)
        if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
            req.setValue(token, forHTTPHeaderField: "Authorization")
        }
        let t = s.downloadTask(with: req)
        t.taskDescription = fileExtension.isEmpty ? "mp4" : fileExtension
        task = t
        beginBackgroundTask()
        t.resume()
    }

    func startCrypt(
        cryptContext: CryptDirectContext,
        virtualPath: String,
        filename: String,
        fileExtension: String,
        completion: @escaping (Result<Void, Error>) -> Void
    ) {
        cancel()
        self.completion = completion
        isDownloading = true
        progress = 0
        hasKnownTotalBytes = true
        downloadedBytes = 0
        statusText = "正在解密下载视频..."
        beginBackgroundTask()

        let rawExt = fileExtension.isEmpty ? "mp4" : fileExtension
        let safeTempName = PreviewFileCache.sanitizeFilename("video.\(rawExt)")
        let dst: URL
        do {
            dst = try PreviewFileCache.shared.makeEphemeralCryptURL(fileName: safeTempName)
        } catch {
            finish(.failure(error))
            return
        }
        let throttle = progressThrottle

        cryptTask = Task { [weak self] in
            do {
                _ = try await CryptLocalProxyServer.shared.downloadDecryptedToFile(
                    server: cryptContext.server,
                    adminToken: cryptContext.adminToken,
                    virtualPath: virtualPath,
                    filename: filename,
                    destinationURL: dst,
                    profile: cryptContext.profile,
                    password: cryptContext.password,
                    salt: cryptContext.salt,
                    onProgress: { [weak self] written, total in
                        let hasTotal = total > 0
                        let force = hasTotal && written >= total
                        guard throttle.shouldEmit(taskID: -1, force: force) else { return }
                        let ratio = hasTotal ? Double(written) / Double(total) : 0
                        Task { @MainActor [weak self] in
                            guard let self, self.isDownloading else { return }
                            self.downloadedBytes = written
                            self.hasKnownTotalBytes = hasTotal
                            if hasTotal {
                                self.progress = min(1.0, max(0.0, ratio))
                            }
                        }
                    }
                )
                guard !Task.isCancelled else {
                    PreviewFileCache.shared.removeEphemeralFile(at: dst)
                    return
                }
                guard let self, self.isDownloading else {
                    PreviewFileCache.shared.removeEphemeralFile(at: dst)
                    return
                }
                self.saveTempVideoToPhotos(dst, isEphemeralCrypt: true, validateActive: { [weak self] in
                    self?.isDownloading == true
                })
            } catch is CancellationError {
                PreviewFileCache.shared.removeEphemeralFile(at: dst)
            } catch {
                PreviewFileCache.shared.removeEphemeralFile(at: dst)
                guard let self, self.isDownloading else { return }
                self.finish(.failure(error))
            }
        }
    }

    func cancel() {
        task?.cancel()
        task = nil
        cryptTask?.cancel()
        cryptTask = nil
        progressThrottle.clearAll()
        session?.invalidateAndCancel()
        session = nil
        isDownloading = false
        progress = 0
        hasKnownTotalBytes = true
        downloadedBytes = 0
        statusText = nil
        completion = nil
        endBackgroundTask()
    }

    private func beginBackgroundTask() {
        endBackgroundTask()
        backgroundTaskID = UIApplication.shared.beginBackgroundTask(withName: "OpenListSaveVideo") { [weak self] in
            Task { @MainActor [weak self] in
                self?.endBackgroundTask()
            }
        }
    }

    private func endBackgroundTask() {
        guard backgroundTaskID != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTaskID)
        backgroundTaskID = .invalid
    }

    private nonisolated static func removeTempVideoFile(_ dst: URL, isEphemeralCrypt: Bool) {
        if isEphemeralCrypt {
            PreviewFileCache.shared.removeEphemeralFile(at: dst)
        } else {
            try? FileManager.default.removeItem(at: dst)
        }
    }

    private func saveTempVideoToPhotos(_ dst: URL, isEphemeralCrypt: Bool = false, validateActive: @escaping @MainActor () -> Bool) {
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
            guard status == .authorized || status == .limited else {
                Self.removeTempVideoFile(dst, isEphemeralCrypt: isEphemeralCrypt)
                let err = NSError(
                    domain: "OpenListClient",
                    code: 1,
                    userInfo: [NSLocalizedDescriptionKey: "没有相册写入权限，请在系统设置中开启。"]
                )
                Task { @MainActor [weak self] in
                    guard let self, validateActive() else { return }
                    self.finish(.failure(err))
                }
                return
            }

            Task { @MainActor [weak self] in
                guard let self, validateActive() else {
                    Self.removeTempVideoFile(dst, isEphemeralCrypt: isEphemeralCrypt)
                    return
                }
                PHPhotoLibrary.shared().performChanges({
                    PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: dst)
                }) { success, error in
                    Self.removeTempVideoFile(dst, isEphemeralCrypt: isEphemeralCrypt)
                    Task { @MainActor [weak self] in
                        guard let self, validateActive() else { return }
                        if success {
                            self.finish(.success(()))
                        } else {
                            let err = error ?? NSError(
                                domain: "OpenListClient",
                                code: 2,
                                userInfo: [NSLocalizedDescriptionKey: "该视频封装格式可能不被系统相册支持。"]
                            )
                            self.finish(.failure(err))
                        }
                    }
                }
            }
        }
    }

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        let hasTotal = totalBytesExpectedToWrite > 0
        let force = hasTotal && totalBytesWritten >= totalBytesExpectedToWrite
        guard progressThrottle.shouldEmit(taskID: downloadTask.taskIdentifier, force: force) else { return }
        let ratio = hasTotal ? Double(totalBytesWritten) / Double(totalBytesExpectedToWrite) : 0
        Task { @MainActor [weak self] in
            guard let self, self.task === downloadTask else { return }
            self.downloadedBytes = totalBytesWritten
            self.hasKnownTotalBytes = hasTotal
            if hasTotal {
                self.progress = min(1.0, max(0.0, ratio))
            }
        }
    }

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        progressThrottle.clear(taskID: downloadTask.taskIdentifier)
        if let http = downloadTask.response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            let err = OpenListAPIError.httpStatus(http.statusCode, "下载失败")
            Task { @MainActor [weak self] in
                guard let self, self.task === downloadTask else { return }
                self.finish(.failure(err))
            }
            return
        }

        let ext = (downloadTask.taskDescription?.isEmpty == false) ? downloadTask.taskDescription! : "mp4"
        let tempDir = FileManager.default.temporaryDirectory
        let dst = tempDir.appendingPathComponent("openlist_save_\(UUID().uuidString).\(ext)")
        do {
            try FileManager.default.moveItem(at: location, to: dst)
        } catch {
            do {
                try FileManager.default.copyItem(at: location, to: dst)
            } catch {
                Task { @MainActor [weak self] in
                    guard let self, self.task === downloadTask else { return }
                    self.finish(.failure(error))
                }
                return
            }
        }

        Task { @MainActor [weak self] in
            guard let self, self.task === downloadTask else {
                try? FileManager.default.removeItem(at: dst)
                return
            }
            self.saveTempVideoToPhotos(dst, validateActive: { [weak self] in
                self?.task === downloadTask
            })
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        progressThrottle.clear(taskID: task.taskIdentifier)
        if let error {
            let nsErr = error as NSError
            if nsErr.code == NSURLErrorCancelled { return }
            Task { @MainActor [weak self] in
                guard let self, self.task === task else { return }
                self.finish(.failure(error))
            }
        }
    }

    private func finish(_ result: Result<Void, Error>) {
        let cb = completion
        task = nil
        cryptTask = nil
        session?.finishTasksAndInvalidate()
        session = nil
        isDownloading = false
        statusText = nil
        completion = nil
        endBackgroundTask()
        cb?(result)
    }
}

@MainActor
private final class VideoPlayerController: ObservableObject {
    @Published var player: AVPlayer?
    @Published var isLoading: Bool = true
    @Published var isTryingTranscode: Bool = false
    @Published var isUsingTranscode: Bool = false
    @Published var transcodeProfile: String = ""
    @Published var hasTriedTranscodeForCurrentItem: Bool = false
    private var hasRetriedRangeProbe: Bool = false
    @Published var errorMessage: String?
    @Published var streamURL: URL?
    @Published var remoteShareURL: URL?
    @Published var isCryptItem: Bool = false
    @Published var provider: String = ""
    @Published var relatedFiles: [OpenListObject] = []
    @Published var resumedFromSeconds: Double?

    // External subtitle support (.srt / .vtt)
    @Published var subtitleFiles: [OpenListObject] = []
    @Published var selectedSubtitle: OpenListObject?
    @Published var activeSubtitleText: String?
    @Published var subtitleOffsetSeconds: Double = 0 {
        didSet {
            if oldValue != subtitleOffsetSeconds {
                updateSubtitleText()
            }
        }
    }
    @Published var isPlaying: Bool = false
    @Published var currentTimeSeconds: Double = 0
    @Published var durationSeconds: Double = 0
    @Published var bufferedRatio: Double = 0
    @Published var playbackRate: Float = 1.0
    @Published var storyboardFrames: [StoryboardFrame] = []
    @Published var isLoadingStoryboard: Bool = false
    private var subtitleCues: [LocalSubtitleCue] = []
    private var storyboardTask: Task<Void, Never>?
    private var subtitleTask: Task<Void, Never>?
    private var loadGeneration: Int = 0
    private var subtitleGeneration: Int = 0
    private var pendingResumeSeconds: Double?
    private var activeCryptSessionID: String?

    var onVideoEnded: (() -> Void)?

    private var statusObservation: NSKeyValueObservation?
    private var timeControlObservation: NSKeyValueObservation?
    private var timeObserver: Any?
    private var subtitleObserver: Any?
    private var endObserver: NSObjectProtocol?
    private weak var observedPlayer: AVPlayer?
    private var lastSavedAt: Date = .distantPast
    private var currentPath: String = ""
    private var currentDirectory: String = ""
    private var currentObject: OpenListObject?
    private var currentServer: ServerConfig?
    private weak var appState: AppState?

    private var loggedCurrentPath: String {
        isCryptItem ? "<crypt-redacted>" : currentPath
    }

    func configure(appState: AppState) {
        self.appState = appState
    }

    func load(server: ServerConfig, directoryPath: String, object: OpenListObject, forceRestart: Bool = false) async {
        loadGeneration += 1
        subtitleGeneration += 1
        let gen = loadGeneration
        teardownPlayerOnly(saveProgress: true)

        currentServer = server
        currentDirectory = directoryPath
        currentObject = object
        let itemPath = PathUtils.join(directory: directoryPath, name: object.wireName)
        let cryptCtx = appState?.cryptContext(for: server, path: itemPath)
        let loggedPath = (cryptCtx != nil) ? "<crypt-redacted>" : itemPath
        currentPath = itemPath
        isCryptItem = (cryptCtx != nil)

        isLoading = true
        isTryingTranscode = false
        isUsingTranscode = false
        transcodeProfile = ""
        hasTriedTranscodeForCurrentItem = false
        hasRetriedRangeProbe = false
        errorMessage = nil
        streamURL = nil
        remoteShareURL = nil
        relatedFiles = []
        subtitleFiles = []
        selectedSubtitle = nil
        activeSubtitleText = nil
        subtitleCues = []
        subtitleOffsetSeconds = 0
        pendingResumeSeconds = nil
        resumedFromSeconds = nil
        storyboardFrames = []
        isLoadingStoryboard = false
        storyboardTask?.cancel()
        subtitleTask?.cancel()

        guard let baseURL = server.baseURL else {
            isLoading = false
            errorMessage = "服务器地址无效。"
            return
        }

        // Prefer offline cached copy when available for instant zero-data playback
        if let localFileURL = OfflineManager.shared.localURL(serverID: server.id, path: itemPath) {
            provider = "离线缓存"
            streamURL = localFileURL
            AppLogger.shared.info("Video", "Play offline file path=\(loggedPath)")
            startPlayback(url: localFileURL, server: server, itemPath: itemPath, object: object, forceRestart: forceRestart, isTranscode: false)
            return
        }

        // Crypt-first fail-closed path BEFORE any api.getFile call (never leaks VPS URL or falls back to cleartext proxy).
        if let ctx = cryptCtx {
            remoteShareURL = nil
            relatedFiles = []
            subtitleFiles = []
            do {
                let (loopbackURL, sid) = try await CryptLocalProxyServer.shared.preparePlaybackURL(
                    server: ctx.server,
                    adminToken: ctx.adminToken,
                    virtualPath: itemPath,
                    filename: object.name,
                    profile: ctx.profile,
                    password: ctx.password,
                    salt: ctx.salt
                )
                guard gen == loadGeneration, !Task.isCancelled else {
                    CryptLocalProxyServer.shared.releaseSession(id: sid)
                    return
                }
                activeCryptSessionID = sid
                provider = "Crypt 直连本地解密"
                streamURL = loopbackURL
                AppLogger.shared.info("Video", "Start Crypt direct playback path=<crypt-redacted>")
                startPlayback(url: loopbackURL, server: server, itemPath: itemPath, object: object, forceRestart: forceRestart, isTranscode: false)
            } catch is CancellationError {
                return
            } catch {
                guard gen == loadGeneration else { return }
                isLoading = false
                errorMessage = "本地加密解密播放失败（已禁用明文回退）：\(error.localizedDescription)"
                AppLogger.shared.error("Crypt", "Direct decrypt failed (fail-closed) path=<crypt-redacted>: \(error.localizedDescription)")
            }
            return
        }

        let folderPassword = appState?.folderPassword(serverID: server.id, path: directoryPath) ?? ""

        var resolvedURL: URL?
        var fetchedProvider = ""
        var fetchedRelated: [OpenListObject] = []
        var fetchedSubs: [OpenListObject] = []
        var enrichedObject = object
        if let api = appState?.api(for: server),
           let info = try? await api.getFile(path: itemPath, password: folderPassword) {
            guard gen == loadGeneration, !Task.isCancelled else { return }
            fetchedProvider = info.provider
            fetchedRelated = info.related
            fetchedSubs = info.related.filter { file in
                let ext = file.fileExtension
                return ext == "srt" || ext == "vtt"
            }
            if !info.object.thumb.isEmpty || !info.object.sign.isEmpty || info.object.size > 0 {
                enrichedObject = OpenListObject(
                    name: object.name,
                    size: info.object.size > 0 ? info.object.size : object.size,
                    isDir: false,
                    modified: info.object.modified > Date.distantPast ? info.object.modified : object.modified,
                    created: object.created,
                    sign: info.object.sign.isEmpty ? object.sign : info.object.sign,
                    thumb: info.object.thumb.isEmpty ? object.thumb : info.object.thumb,
                    type: object.type,
                    rawName: object.rawName
                )
                currentObject = enrichedObject
            }
            if !info.rawURL.isEmpty {
                resolvedURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
            }
        }
        guard gen == loadGeneration, !Task.isCancelled else { return }

        provider = fetchedProvider
        relatedFiles = fetchedRelated
        subtitleFiles = fetchedSubs

        if resolvedURL == nil {
            resolvedURL = PathUtils.directDownloadURL(base: baseURL, path: itemPath, sign: enrichedObject.sign.isEmpty ? nil : enrichedObject.sign)
        }
        remoteShareURL = resolvedURL

        guard let url = resolvedURL else {
            isLoading = false
            errorMessage = "无法解析视频播放地址。"
            AppLogger.shared.error("Video", "Failed to resolve URL path=\(loggedPath)")
            return
        }

        let probe = await OpenListAPI.warmUpByteRangeIfNeeded(
            url: url,
            serverBase: baseURL,
            token: appState?.token(for: server),
            maxAttempts: 3
        )
        guard gen == loadGeneration, !Task.isCancelled else { return }

        AppLogger.shared.info("Video", "Start playback path=\(loggedPath) provider=\(fetchedProvider) rangeProbe=\(probe.firstStatus.map(String.init) ?? "nil")->\(probe.finalStatus.map(String.init) ?? "nil") url=\(AppLogger.safeURLString(url))")
        streamURL = url
        startPlayback(url: url, server: server, itemPath: itemPath, object: enrichedObject, forceRestart: forceRestart, isTranscode: false)

        if appState?.autoLoadSubtitles == true, let firstSub = subtitleFiles.first {
            subtitleTask = Task { [weak self] in
                await self?.selectSubtitle(firstSub)
            }
        }
    }

    func tryTranscodeFallback() async {
        guard let server = currentServer,
              let object = currentObject,
              let baseURL = server.baseURL,
              let api = appState?.api(for: server),
              !isTryingTranscode else {
            return
        }
        if isCryptItem || appState?.cryptContext(for: server, path: currentPath) != nil {
            isTryingTranscode = false
            isLoading = false
            errorMessage = "加密视频不支持服务端云端转码。"
            return
        }
        let gen = loadGeneration

        hasTriedTranscodeForCurrentItem = true
        isTryingTranscode = true
        errorMessage = nil
        isLoading = true

        do {
            let resp = try await api.requestTranscode(path: currentPath)
            guard gen == loadGeneration, !Task.isCancelled else { return }
            isTryingTranscode = false
            guard resp.transcode,
                  !resp.masterURL.isEmpty,
                  let masterURL = PathUtils.resolveMediaURL(resp.masterURL, serverBase: baseURL) else {
                isLoading = false
                let reason = resp.reason.isEmpty ? "服务端未开启云端转码或该文件不满足转码条件" : resp.reason
                errorMessage = "内置播放器不支持此格式，且服务端转码不可用（\(reason)）。建议使用 Infuse / VLC / SenPlayer 打开。"
                return
            }

            teardownPlayerOnly(saveProgress: false)
            isUsingTranscode = true
            transcodeProfile = resp.profile
            streamURL = masterURL
            startPlayback(
                url: masterURL,
                server: server,
                itemPath: currentPath,
                object: object,
                forceRestart: false,
                isTranscode: true
            )
        } catch OpenListAPIError.httpStatus(404, _) {
            guard gen == loadGeneration, !Task.isCancelled else { return }
            isTryingTranscode = false
            isLoading = false
            errorMessage = "内置播放器不支持或服务端未响应 Byte-Range，且当前服务端未启用转码接口（404）。建议使用 Infuse / VLC / SenPlayer 打开。"
        } catch {
            guard gen == loadGeneration, !Task.isCancelled else { return }
            isTryingTranscode = false
            isLoading = false
            errorMessage = "内置播放器不支持此格式，尝试转码失败（\(error.localizedDescription)）。建议使用 Infuse / VLC / SenPlayer 打开。"
        }
    }

    func selectSubtitle(_ subtitle: OpenListObject?) async {
        subtitleGeneration += 1
        let subGen = subtitleGeneration
        guard let subtitle else {
            selectedSubtitle = nil
            subtitleCues = []
            activeSubtitleText = nil
            return
        }
        guard let server = currentServer else { return }
        let gen = loadGeneration
        let subPath = PathUtils.join(directory: currentDirectory, name: subtitle.wireName)

        if let ctx = appState?.cryptContext(for: server, path: subPath) {
            guard let data = try? await CryptLocalProxyServer.shared.fetchDecryptedData(
                server: ctx.server,
                adminToken: ctx.adminToken,
                virtualPath: subPath,
                filename: subtitle.name,
                profile: ctx.profile,
                password: ctx.password,
                salt: ctx.salt,
                maxBytes: 4 * 1024 * 1024
            ) else { return }
            guard gen == loadGeneration, subGen == subtitleGeneration, !Task.isCancelled else { return }
            let cues = SubtitleParser.parse(data: data)
            if !cues.isEmpty {
                selectedSubtitle = subtitle
                subtitleCues = cues
                updateSubtitleText()
            }
            return
        }

        guard let baseURL = server.baseURL,
              let api = appState?.api(for: server) else {
            return
        }
        let folderPwd = appState?.folderPassword(serverID: server.id, path: currentDirectory) ?? ""
        var subURL: URL?
        if let info = try? await api.getFile(path: subPath, password: folderPwd),
           !info.rawURL.isEmpty {
            subURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
        }
        guard gen == loadGeneration, subGen == subtitleGeneration, !Task.isCancelled else { return }
        if subURL == nil {
            subURL = PathUtils.directDownloadURL(base: baseURL, path: subPath, sign: subtitle.sign.isEmpty ? nil : subtitle.sign)
        }
        guard let url = subURL else { return }
        guard let data = try? await api.downloadData(from: url) else { return }
        guard gen == loadGeneration, subGen == subtitleGeneration, !Task.isCancelled else { return }
        let cues = SubtitleParser.parse(data: data)
        if !cues.isEmpty {
            selectedSubtitle = subtitle
            subtitleCues = cues
            updateSubtitleText()
        }
    }

    func restartFromBeginning() {
        pendingResumeSeconds = nil
        resumedFromSeconds = nil
        seekTo(0)
        player?.defaultRate = playbackRate
        player?.play()
        if playbackRate != 1.0 {
            player?.rate = playbackRate
        }
        isPlaying = true
    }

    func togglePlayPause() {
        guard let player else { return }
        if isPlaying {
            player.pause()
            isPlaying = false
        } else {
            player.defaultRate = playbackRate
            player.play()
            if playbackRate != 1.0 {
                player.rate = playbackRate
            }
            isPlaying = true
        }
    }

    func seekTo(_ seconds: Double) {
        guard let player else { return }
        pendingResumeSeconds = nil
        let clamped = max(0, durationSeconds > 0 ? min(durationSeconds, seconds) : seconds)
        let target = CMTime(seconds: clamped, preferredTimescale: 600)
        currentTimeSeconds = clamped
        player.seek(
            to: target,
            toleranceBefore: CMTime(seconds: 0.5, preferredTimescale: 600),
            toleranceAfter: CMTime(seconds: 0.5, preferredTimescale: 600)
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.updateSubtitleText()
            }
        }
    }

    func setPlaybackRate(_ rate: Float) {
        playbackRate = rate
        player?.defaultRate = rate
        if isPlaying {
            player?.rate = rate
        }
    }

    func teardown(saveProgress: Bool) {
        loadGeneration += 1
        subtitleGeneration += 1
        isCryptItem = false
        teardownPlayerOnly(saveProgress: saveProgress)
        if AudioPlayerManager.shared.currentTrack == nil {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    private func startPlayback(
        url: URL,
        server: ServerConfig,
        itemPath: String,
        object: OpenListObject,
        forceRestart: Bool,
        isTranscode: Bool
    ) {
        AudioPlayerManager.shared.suspendForExternalPlayback()
        configureAudioSession()

        let token = appState?.token(for: server)
        var assetOptions: [String: Any] = [:]
        if !isTranscode, let token, !token.isEmpty, let baseURL = server.baseURL, PathUtils.isSameOrigin(url, baseURL) {
            assetOptions["AVURLAssetHTTPHeaderFieldsKey"] = ["Authorization": token]
        }
        let asset = AVURLAsset(url: url, options: assetOptions.isEmpty ? nil : assetOptions)
        let item = AVPlayerItem(asset: asset)
        let newPlayer = AVPlayer(playerItem: item)
        newPlayer.automaticallyWaitsToMinimizeStalling = true
        newPlayer.defaultRate = playbackRate

        if !forceRestart,
           appState?.autoResumePlayback == true,
           let saved = appState?.playbackProgress(serverID: server.id, path: itemPath),
           saved.shouldOfferResume {
            pendingResumeSeconds = saved.positionSeconds
            resumedFromSeconds = saved.positionSeconds
        } else {
            pendingResumeSeconds = nil
        }

        statusObservation = item.observe(\.status, options: [.new]) { [weak self] observedItem, _ in
            Task { @MainActor [weak self] in
                guard let self, self.player?.currentItem === observedItem else { return }
                switch observedItem.status {
                case .readyToPlay:
                    self.isLoading = false
                    self.errorMessage = nil
                    if let resumeSec = self.pendingResumeSeconds {
                        let dur = CMTimeGetSeconds(observedItem.duration)
                        let clampedResume: Double
                        if dur.isFinite && dur > 5 {
                            clampedResume = min(max(0, resumeSec), max(0, dur - 2))
                        } else {
                            clampedResume = max(0, resumeSec)
                        }
                        let resumeTime = CMTime(seconds: clampedResume, preferredTimescale: 600)
                        self.player?.seek(
                            to: resumeTime,
                            toleranceBefore: CMTime(seconds: 2, preferredTimescale: 600),
                            toleranceAfter: CMTime(seconds: 2, preferredTimescale: 600)
                        ) { [weak self] _ in
                            Task { @MainActor [weak self] in
                                guard let self, self.player?.currentItem === observedItem else { return }
                                self.pendingResumeSeconds = nil
                                self.updateSubtitleText()
                            }
                        }
                    }
                    AppLogger.shared.info("Video", "Item readyToPlay path=\(self.loggedCurrentPath)")
                case .failed:
                    self.isLoading = false
                    self.pendingResumeSeconds = nil
                    let nsErr = observedItem.error as NSError?
                    if let events = observedItem.errorLog()?.events, !events.isEmpty {
                        let summary = events.suffix(3).map { ev in
                            "status=\(ev.errorStatusCode) domain=\(ev.errorDomain) comment=\(ev.errorComment ?? "")"
                        }.joined(separator: " | ")
                        AppLogger.shared.error("Video", "ErrorLog \(summary)")
                    }
                    AppLogger.shared.error("Video", "Item failed path=\(self.loggedCurrentPath) domain=\(nsErr?.domain ?? "nil") code=\(nsErr?.code ?? -1) desc=\(observedItem.error?.localizedDescription ?? "unknown")")
                    // Retry once after warming up Byte-Range if AVPlayer hit -11850 on a cold non-Crypt stream.
                    if !isTranscode,
                       !self.isCryptItem,
                       !self.hasRetriedRangeProbe,
                       url.host != "127.0.0.1",
                       nsErr?.domain == AVFoundationErrorDomain,
                       nsErr?.code == -11850,
                       let baseURL = server.baseURL {
                        self.hasRetriedRangeProbe = true
                        let gen = self.loadGeneration
                        AppLogger.shared.warn("Video", "Retrying playback once after -11850 Range warmup path=\(self.loggedCurrentPath)")
                        self.isLoading = true
                        let probe = await OpenListAPI.warmUpByteRangeIfNeeded(
                            url: url,
                            serverBase: baseURL,
                            token: self.appState?.token(for: server),
                            maxAttempts: 3
                        )
                        guard gen == self.loadGeneration, !Task.isCancelled else { return }
                        AppLogger.shared.info("Video", "Retry warmup result=\(probe.firstStatus.map(String.init) ?? "nil")->\(probe.finalStatus.map(String.init) ?? "nil")")
                        self.teardownPlayerOnly(saveProgress: false)
                        self.startPlayback(
                            url: url,
                            server: server,
                            itemPath: itemPath,
                            object: object,
                            forceRestart: forceRestart,
                            isTranscode: false
                        )
                        return
                    }
                    if !isTranscode,
                       !self.isCryptItem,
                       !self.hasTriedTranscodeForCurrentItem,
                       self.appState?.autoTryTranscode == true {
                        await self.tryTranscodeFallback()
                        return
                    }
                    let underlying = observedItem.error?.localizedDescription ?? "格式不支持或网络异常"
                    self.errorMessage = self.isCryptItem
                        ? "本地加密解密播放失败（\(underlying)）。加密视频可切换为 Aether 引擎或下载离线缓存后播放。"
                        : "内置播放器无法播放此视频（\(underlying)）。若是 MKV/AVI/FLV 等封装，可尝试服务端转码或使用 Infuse / VLC / SenPlayer 打开。"
                default:
                    break
                }
            }
        }

        timeControlObservation = newPlayer.observe(\.timeControlStatus, options: [.new]) { [weak self] observed, _ in
            Task { @MainActor [weak self] in
                guard let self, self.player === observed else { return }
                switch observed.timeControlStatus {
                case .playing, .waitingToPlayAtSpecifiedRate:
                    self.isPlaying = true
                case .paused:
                    self.isPlaying = false
                @unknown default:
                    break
                }
            }
        }

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.pendingResumeSeconds = nil
                self?.persistProgressIfNeeded(force: true)
                self?.onVideoEnded?()
            }
        }

        let saveInterval = CMTime(seconds: 4, preferredTimescale: 1)
        timeObserver = newPlayer.addPeriodicTimeObserver(forInterval: saveInterval, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.persistProgressIfNeeded(force: false)
            }
        }

        let subInterval = CMTime(seconds: 0.25, preferredTimescale: 4)
        subtitleObserver = newPlayer.addPeriodicTimeObserver(forInterval: subInterval, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, let p = self.player else { return }
                let t = CMTimeGetSeconds(p.currentTime())
                if t.isFinite { self.currentTimeSeconds = max(0, t) }
                if let item = p.currentItem {
                    let dur = CMTimeGetSeconds(item.duration)
                    if dur.isFinite && dur > 0 {
                        self.durationSeconds = dur
                        if let range = item.loadedTimeRanges.last?.timeRangeValue {
                            let loaded = CMTimeGetSeconds(CMTimeAdd(range.start, range.duration))
                            if loaded.isFinite {
                                self.bufferedRatio = min(1.0, max(0.0, loaded / dur))
                            }
                        }
                    }
                }
                self.updateSubtitleText()
            }
        }

        observedPlayer = newPlayer
        player = newPlayer
        isLoading = true
        isPlaying = true
        currentTimeSeconds = 0
        durationSeconds = 0
        bufferedRatio = 0
        appState?.recordHistory(server: server, path: itemPath, object: object)
        newPlayer.play()
        if playbackRate != 1.0 {
            newPlayer.rate = playbackRate
        }
        if !isTranscode, url.host != "127.0.0.1", let baseURL = server.baseURL {
            isLoadingStoryboard = true
            let token = appState?.token(for: server)
            let ext = object.fileExtension
            let gen = loadGeneration
            storyboardTask = Task { [weak self] in
                let frames = await ThumbnailLoader.shared.extractStoryboardFrames(
                    url: url,
                    serverBase: baseURL,
                    token: token,
                    fileExtension: ext,
                    count: 5
                )
                guard !Task.isCancelled else { return }
                await MainActor.run { [weak self] in
                    guard let self, gen == self.loadGeneration else { return }
                    self.storyboardFrames = frames
                    self.isLoadingStoryboard = false
                }
            }
        }
    }

    private func teardownPlayerOnly(saveProgress: Bool) {
        storyboardTask?.cancel()
        storyboardTask = nil
        subtitleTask?.cancel()
        subtitleTask = nil
        if saveProgress {
            persistProgressIfNeeded(force: true)
        }
        pendingResumeSeconds = nil
        statusObservation?.invalidate()
        statusObservation = nil
        timeControlObservation?.invalidate()
        timeControlObservation = nil
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
        }
        endObserver = nil
        if let timeObserver, let observedPlayer {
            observedPlayer.removeTimeObserver(timeObserver)
        }
        timeObserver = nil
        if let subtitleObserver, let observedPlayer {
            observedPlayer.removeTimeObserver(subtitleObserver)
        }
        subtitleObserver = nil
        observedPlayer = nil
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        player = nil
        if let sid = activeCryptSessionID {
            CryptLocalProxyServer.shared.releaseSession(id: sid)
            activeCryptSessionID = nil
        }
    }

    private func updateSubtitleText() {
        guard let player, !subtitleCues.isEmpty else {
            if activeSubtitleText != nil { activeSubtitleText = nil }
            return
        }
        let t = CMTimeGetSeconds(player.currentTime()) - subtitleOffsetSeconds
        let next = SubtitleParser.activeCue(in: subtitleCues, at: t)
        if next != activeSubtitleText {
            activeSubtitleText = next
        }
    }

    private func persistProgressIfNeeded(force: Bool) {
        guard pendingResumeSeconds == nil,
              let player,
              let server = currentServer,
              let object = currentObject,
              let appState else { return }
        let now = Date()
        if !force && now.timeIntervalSince(lastSavedAt) < 3.5 { return }
        let current = CMTimeGetSeconds(player.currentTime())
        let duration = player.currentItem.map { CMTimeGetSeconds($0.duration) } ?? 0
        guard current.isFinite && current >= 1 else { return }
        let safeDuration = (duration.isFinite && duration > 0) ? duration : 0
        lastSavedAt = now
        appState.recordHistory(
            server: server,
            path: currentPath,
            object: object,
            positionSeconds: current,
            durationSeconds: safeDuration
        )
    }

    private func configureAudioSession() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .moviePlayback, options: [])
        try? session.setActive(true)
    }
}

struct VideoPlayerView: View {
    @EnvironmentObject private var appState: AppState

    let server: ServerConfig
    let directoryPath: String
    let playlist: [OpenListObject]
    let startIndex: Int

    @State private var overrideUseAether: Bool?
    @State private var activeIndex: Int
    @State private var isFullscreen: Bool = false

    init(server: ServerConfig, directoryPath: String, playlist: [OpenListObject], startIndex: Int) {
        self.server = server
        self.directoryPath = directoryPath
        self.playlist = playlist
        self.startIndex = startIndex
        _activeIndex = State(initialValue: max(0, min(startIndex, max(0, playlist.count - 1))))
    }

    private func shouldUseAether(for index: Int) -> Bool {
        if let overrideUseAether { return overrideUseAether }
        let idx = max(0, min(index, max(0, playlist.count - 1)))
        let ext = playlist.indices.contains(idx) ? playlist[idx].fileExtension : ""
        return appState.builtInPlayerEngine.shouldUseAether(forExtension: ext)
    }

    private var useAether: Bool {
        shouldUseAether(for: activeIndex)
    }

    var body: some View {
        Group {
            if useAether {
                AetherVideoPlayerView(
                    server: server,
                    directoryPath: directoryPath,
                    playlist: playlist,
                    startIndex: activeIndex,
                    isFullscreen: $isFullscreen,
                    onIndexChange: { nextIndex in
                        let willStay = shouldUseAether(for: nextIndex)
                        activeIndex = nextIndex
                        return willStay
                    },
                    onSwitchToAVPlayer: {
                        overrideUseAether = false
                    }
                )
            } else {
                AVVideoPlayerView(
                    server: server,
                    directoryPath: directoryPath,
                    playlist: playlist,
                    startIndex: activeIndex,
                    isFullscreen: $isFullscreen,
                    onIndexChange: { nextIndex in
                        let willStay = !shouldUseAether(for: nextIndex)
                        activeIndex = nextIndex
                        return willStay
                    },
                    onSwitchToAether: {
                        overrideUseAether = true
                    }
                )
            }
        }
        .onAppear {
            OrientationHelper.unlockAll()
        }
        .onDisappear {
            OrientationHelper.request(landscape: false, allowAutoRotateAfter: true)
        }
    }
}

private struct AVVideoPlayerView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let directoryPath: String
    let playlist: [OpenListObject]
    let startIndex: Int
    @Binding var isFullscreen: Bool
    var onIndexChange: ((Int) -> Bool)? = nil
    var onSwitchToAether: (() -> Void)? = nil

    @StateObject private var controller = VideoPlayerController()
    @StateObject private var downloader = VideoDownloadSaver()
    @State private var currentIndex: Int = 0
    @State private var activeLoadTask: Task<Void, Never>?
    @State private var activeTranscodeTask: Task<Void, Never>?
    @State private var showResumePill: Bool = false
    @State private var resumePillTask: Task<Void, Never>?
    @State private var showShareSheet: Bool = false
    @State private var toastMessage: String?
    @State private var videoGravity: VideoGravityMode = .fit
    @State private var useSystemPlayer: Bool = false
    @State private var pipController: AVPictureInPictureController?

    init(
        server: ServerConfig,
        directoryPath: String,
        playlist: [OpenListObject],
        startIndex: Int,
        isFullscreen: Binding<Bool>,
        onIndexChange: ((Int) -> Bool)? = nil,
        onSwitchToAether: (() -> Void)? = nil
    ) {
        self.server = server
        self.directoryPath = directoryPath
        self.playlist = playlist
        self.startIndex = startIndex
        self._isFullscreen = isFullscreen
        self.onIndexChange = onIndexChange
        self.onSwitchToAether = onSwitchToAether
        _currentIndex = State(initialValue: max(0, min(startIndex, max(0, playlist.count - 1))))
    }

    private var currentObject: OpenListObject? {
        guard playlist.indices.contains(currentIndex) else { return nil }
        return playlist[currentIndex]
    }

    private var currentPath: String {
        guard let obj = currentObject else { return directoryPath }
        return PathUtils.join(directory: directoryPath, name: obj.wireName)
    }

    private var isFav: Bool {
        guard let obj = currentObject else { return false }
        return appState.isFavorite(serverID: server.id, path: currentPath, isFolder: obj.isFolder)
    }

    private var isCurrentCrypt: Bool {
        controller.isCryptItem || appState.cryptContext(for: server, path: currentPath) != nil
    }

    private var externalShareableURL: URL? {
        guard !isCurrentCrypt else { return nil }
        guard let url = controller.remoteShareURL ?? controller.streamURL else { return nil }
        if url.isFileURL { return nil }
        if let host = url.host?.lowercased(), host == "127.0.0.1" || host == "localhost" || host == "::1" {
            return nil
        }
        return PathUtils.sanitizedShareURL(url)
    }

    var body: some View {
        GeometryReader { rootGeo in
            ZStack {
                Color.black.ignoresSafeArea()

                VStack(spacing: 0) {
                    if !isFullscreen {
                        portraitHeaderBar
                    }

                    ZStack {
                        Color.black.ignoresSafeArea(edges: isFullscreen ? .all : [])

                        if let player = controller.player {
                            if useSystemPlayer {
                                NativeAVPlayerView(player: player)
                                    .ignoresSafeArea(edges: isFullscreen ? .all : [])
                            } else {
                                TheaterPlayerStage(
                                    player: player,
                                    title: currentObject?.name ?? "",
                                    isPlaying: controller.isPlaying,
                                    currentTime: controller.currentTimeSeconds,
                                    duration: controller.durationSeconds,
                                    bufferedRatio: controller.bufferedRatio,
                                    playbackRate: controller.playbackRate,
                                    subtitleText: controller.activeSubtitleText,
                                    subtitleFontScale: appState.subtitleFontScale,
                                    videoGravity: $videoGravity,
                                    isFullscreen: $isFullscreen,
                                    pipController: $pipController,
                                    onTogglePlay: { controller.togglePlayPause() },
                                    onSeekTo: { controller.seekTo($0) },
                                    onChangeRate: { controller.setPlaybackRate($0) },
                                    onSwitchToSystemPlayer: { useSystemPlayer = true }
                                )
                            }
                        }

                        // External SRT/VTT subtitle overlay (when using stock AVPlayerViewController)
                        if useSystemPlayer, let subText = controller.activeSubtitleText, !subText.isEmpty {
                            VStack {
                                Spacer()
                                Text(subText)
                                    .font(.system(size: 16 * appState.subtitleFontScale, weight: .semibold))
                                    .foregroundColor(.white)
                                    .multilineTextAlignment(.center)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 5)
                                    .background(Color.black.opacity(0.68))
                                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    .padding(.horizontal, 16)
                                    .padding(.bottom, 42)
                            }
                            .allowsHitTesting(false)
                        }

                        if controller.isLoading || controller.isTryingTranscode {
                            VStack(spacing: 10) {
                                ProgressView()
                                    .tint(.white)
                                Text(controller.isTryingTranscode ? "正在请求服务端转码..." : "正在缓冲...")
                                    .font(.caption)
                                    .foregroundColor(.white.opacity(0.85))
                            }
                            .padding(.horizontal, 18)
                            .padding(.vertical, 14)
                            .adaptiveGlassRect(cornerRadius: 16, tint: .black.opacity(0.35), clear: true)
                        }

                        if let errorMessage = controller.errorMessage {
                            playbackErrorOverlay(message: errorMessage)
                        }

                        if showResumePill, let resumed = controller.resumedFromSeconds {
                            VStack {
                                Spacer()
                                HStack(spacing: 10) {
                                    Image(systemName: "clock.arrow.circlepath")
                                        .font(.caption)
                                        .foregroundColor(.white.opacity(0.85))
                                    Text("已续播至 \(Formatters.duration(resumed))")
                                        .font(.caption.weight(.medium).monospacedDigit())
                                        .foregroundColor(.white)
                                    Button("从头播放") {
                                        resumePillTask?.cancel()
                                        showResumePill = false
                                        controller.restartFromBeginning()
                                    }
                                    .font(.caption.bold())
                                    .foregroundColor(.cyan)
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .adaptiveGlassCapsule(tint: .black.opacity(0.35), interactive: true, clear: true)
                                .padding(.bottom, isFullscreen ? 58 : 54)
                            }
                            .transition(.opacity.combined(with: .scale(scale: 0.94)))
                        }
                    }
                    .frame(
                        maxWidth: .infinity,
                        minHeight: isFullscreen ? nil : rootGeo.size.width * 9.0 / 16.0,
                        maxHeight: isFullscreen ? .infinity : rootGeo.size.width * 9.0 / 16.0
                    )

                    if !isFullscreen {
                        ScrollView {
                            VStack(alignment: .leading, spacing: 14) {
                                titleAndMetaSection

                                if downloader.isDownloading {
                                    downloadProgressCard
                                }

                                if playlist.count > 1 {
                                    episodeNavigationSection
                                }

                                if controller.isLoadingStoryboard || !controller.storyboardFrames.isEmpty {
                                    storyboardSection
                                }

                                if !controller.subtitleFiles.isEmpty {
                                    subtitleControlSection
                                }

                                if !isCurrentCrypt {
                                    externalPlayerSection
                                }

                                if !isCurrentCrypt && !controller.relatedFiles.isEmpty {
                                    relatedFilesSection
                                }
                            }
                            .padding(16)
                        }
                        .background(AmbientGlassBackground())
                        .adaptiveSoftScrollEdge()
                    }
                }

                if let toastMessage {
                    VStack {
                        Spacer()
                        Text(toastMessage)
                            .font(.subheadline.weight(.medium))
                            .foregroundColor(.white)
                            .padding(.horizontal, 18)
                            .padding(.vertical, 10)
                            .adaptiveGlassCapsule(tint: .black.opacity(0.35), clear: true)
                            .padding(.bottom, 26)
                            .transition(.opacity.combined(with: .scale(scale: 0.94)))
                    }
                }
            }
            .onChange(of: rootGeo.size) { _, newSize in
                guard UIDevice.current.userInterfaceIdiom == .phone,
                      newSize.width > 0, newSize.height > 0 else { return }
                let isLandscape = newSize.width > newSize.height
                if isLandscape && !isFullscreen {
                    isFullscreen = true
                } else if !isLandscape && isFullscreen {
                    isFullscreen = false
                }
            }
        }
        .statusBarHidden(isFullscreen)
        .persistentSystemOverlays(isFullscreen ? .hidden : .automatic)
        .preferredColorScheme(.dark)
        .onAppear {
            let isCryptAppear = appState.cryptContext(for: server, path: currentPath) != nil
                || appState.cryptContext(for: server, path: directoryPath) != nil
            let loggedDir = isCryptAppear ? "<crypt-redacted>" : directoryPath
            let loggedName = isCryptAppear ? "<crypt-redacted>" : (currentObject?.name ?? "nil")
            AppLogger.shared.info("Video", "VideoPlayerView appear dir=\(loggedDir) count=\(playlist.count) startIndex=\(startIndex) name=\(loggedName)")
            controller.configure(appState: appState)
            controller.onVideoEnded = {
                if appState.autoPlayNext, currentIndex < playlist.count - 1 {
                    switchEpisode(to: currentIndex + 1, saveCurrentProgress: false)
                }
            }
            activeLoadTask?.cancel()
            activeLoadTask = Task { await loadCurrentVideo() }
        }
        .onDisappear {
            activeLoadTask?.cancel()
            activeTranscodeTask?.cancel()
            resumePillTask?.cancel()
            cleanupPiP()
            downloader.cancel()
            controller.teardown(saveProgress: true)
        }
        .onChange(of: controller.resumedFromSeconds) { _, newValue in
            resumePillTask?.cancel()
            guard newValue != nil else {
                showResumePill = false
                return
            }
            withAnimation { showResumePill = true }
            resumePillTask = Task {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    withAnimation { showResumePill = false }
                }
            }
        }
        .sheet(isPresented: $showShareSheet) {
            if !isCurrentCrypt, let url = controller.remoteShareURL ?? controller.streamURL {
                let safeURL = url.isFileURL ? url : PathUtils.sanitizedShareURL(url)
                ActivityShareSheet(items: [safeURL])
            }
        }
    }

    private var portraitHeaderBar: some View {
        HStack(spacing: 12) {
            Button {
                activeLoadTask?.cancel()
                activeTranscodeTask?.cancel()
                resumePillTask?.cancel()
                cleanupPiP()
                downloader.cancel()
                controller.teardown(saveProgress: true)
                dismiss()
            } label: {
                Text("关闭")
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(.white)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .adaptiveGlassCapsule(tint: .white.opacity(0.12), interactive: true, clear: true)
            }
            .buttonStyle(.plain)

            Spacer()

            Text(controller.isUsingTranscode ? "转码播放中" : "视频播放")
                .font(.subheadline.weight(.semibold))
                .foregroundColor(.white)

            Spacer()

            HStack(spacing: 8) {
                Button {
                    guard let obj = currentObject else { return }
                    let added = appState.toggleFavorite(server: server, path: currentPath, object: obj)
                    showToast(added ? "已加入收藏" : "已取消收藏")
                } label: {
                    Image(systemName: isFav ? "star.fill" : "star")
                        .font(.body)
                        .foregroundColor(isFav ? .yellow : .white)
                }

                Menu {
                    if isCurrentCrypt {
                        if let obj = currentObject,
                           OfflineManager.shared.localURL(serverID: server.id, path: currentPath) == nil,
                           let ctx = appState.cryptContext(for: server, path: currentPath) {
                            Button {
                                OfflineManager.shared.enqueueCryptDirect(
                                    server: server,
                                    path: currentPath,
                                    object: obj,
                                    cryptContext: ctx
                                )
                                showToast("已加入直连解密下载队列")
                            } label: {
                                Label("下载离线缓存", systemImage: "arrow.down.circle.fill")
                            }
                            Button {
                                saveVideoToPhotos(url: nil)
                            } label: {
                                Label("保存视频到相册", systemImage: "square.and.arrow.down")
                            }
                            .disabled(downloader.isDownloading)
                        }
                    } else if let shareURL = controller.remoteShareURL ?? controller.streamURL {
                        Button {
                            let hadPassword = !shareURL.isFileURL && PathUtils.containsArchivePassword(shareURL)
                            let safeURL = shareURL.isFileURL ? shareURL : PathUtils.sanitizedShareURL(shareURL)
                            UIPasteboard.general.string = safeURL.absoluteString
                            showToast(hadPassword ? "已复制直链（已移除压缩包密码参数）" : "已复制直链")
                        } label: {
                            Label("复制播放直链", systemImage: "doc.on.doc")
                        }
                        Button {
                            showShareSheet = true
                        } label: {
                            Label("分享链接", systemImage: "square.and.arrow.up")
                        }
                        if !controller.isUsingTranscode, let obj = currentObject, !shareURL.isFileURL {
                            Button {
                                OfflineManager.shared.enqueue(
                                    server: server,
                                    path: currentPath,
                                    object: obj,
                                    remoteURL: shareURL,
                                    token: appState.token(for: server)
                                )
                                showToast("已加入离线下载队列")
                            } label: {
                                Label("下载离线缓存", systemImage: "arrow.down.circle.fill")
                            }
                            Button {
                                saveVideoToPhotos(url: shareURL)
                            } label: {
                                Label("保存视频到相册", systemImage: "square.and.arrow.down")
                            }
                            .disabled(downloader.isDownloading)
                        }
                    }
                    Divider()
                    if let onSwitchToAether {
                        Button {
                            activeLoadTask?.cancel()
                            activeTranscodeTask?.cancel()
                            cleanupPiP()
                            controller.teardown(saveProgress: true)
                            onSwitchToAether()
                        } label: {
                            Label("切换为 AetherEngine 增强引擎", systemImage: "bolt.shield.fill")
                        }
                    }
                    if !isCurrentCrypt {
                        Button {
                            activeTranscodeTask?.cancel()
                            activeTranscodeTask = Task { await controller.tryTranscodeFallback() }
                        } label: {
                            Label("尝试服务端 HLS 转码", systemImage: "wand.and.stars")
                        }
                    }
                    Button {
                        useSystemPlayer.toggle()
                    } label: {
                        Label(
                            useSystemPlayer ? "切换为手势影院播放器" : "切换为系统原生播放器",
                            systemImage: useSystemPlayer ? "hand.draw" : "rectangle.inset.filled"
                        )
                    }
                    Button {
                        controller.restartFromBeginning()
                    } label: {
                        Label("从头播放", systemImage: "backward.end.fill")
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                        .font(.body)
                        .foregroundColor(.white)
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(Color.black)
    }

    private var titleAndMetaSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(currentObject?.name ?? "")
                .font(.headline)
                .textSelection(.enabled)

            HStack(spacing: 10) {
                if let size = currentObject?.size {
                    Label(Formatters.byteCount(size), systemImage: "internaldrive")
                }
                if !controller.provider.isEmpty {
                    Label(controller.provider, systemImage: "server.rack")
                }
                if controller.isUsingTranscode {
                    Text(controller.transcodeProfile.isEmpty ? "HLS 转码" : "HLS · \(controller.transcodeProfile)")
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.accentColor.opacity(0.28))
                        .clipShape(Capsule())
                }
                if playlist.count > 1 {
                    Text("\(currentIndex + 1) / \(playlist.count)")
                        .monospacedDigit()
                }
            }
            .font(.caption)
            .foregroundColor(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .specularCard(cornerRadius: 20)
    }

    private var downloadProgressCard: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(downloader.statusText ?? "正在下载...")
                        .font(.caption.weight(.semibold))
                    Spacer()
                    if downloader.hasKnownTotalBytes {
                        Text("\(Int(downloader.progress * 100))%")
                            .font(.caption2.monospacedDigit())
                            .foregroundColor(.secondary)
                    } else {
                        Text(Formatters.byteCount(downloader.downloadedBytes))
                            .font(.caption2.monospacedDigit())
                            .foregroundColor(.secondary)
                    }
                }
                if downloader.hasKnownTotalBytes {
                    ProgressView(value: downloader.progress)
                        .tint(.accentColor)
                } else {
                    ProgressView()
                        .tint(.accentColor)
                }
            }
            Button("取消") {
                downloader.cancel()
            }
            .font(.caption)
            .adaptiveGlassButton(prominent: false)
        }
        .padding(14)
        .specularCard(cornerRadius: 16)
    }

    private var storyboardSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("关键帧预览（点击跳转）", systemImage: "film.stack")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                if controller.isLoadingStoryboard {
                    ProgressView()
                        .scaleEffect(0.75)
                }
            }
            if !controller.storyboardFrames.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(controller.storyboardFrames) { frame in
                            Button {
                                controller.seekTo(frame.timestamp)
                                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                showToast("已跳转至 \(Formatters.duration(frame.timestamp))")
                            } label: {
                                ZStack(alignment: .bottomTrailing) {
                                    Image(uiImage: frame.image)
                                        .resizable()
                                        .aspectRatio(contentMode: .fill)
                                        .frame(width: 126, height: 74)
                                        .clipped()
                                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    Text(Formatters.duration(frame.timestamp))
                                        .font(.caption2.bold().monospacedDigit())
                                        .foregroundColor(.white)
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 2)
                                        .background(.black.opacity(0.62))
                                        .clipShape(Capsule())
                                        .padding(5)
                                }
                                .overlay(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .strokeBorder(.white.opacity(0.22), lineWidth: 0.6)
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .specularCard(cornerRadius: 20)
    }

    private var subtitleControlSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("外挂字幕（SRT / VTT）", systemImage: "captions.bubble.fill")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                if controller.selectedSubtitle != nil {
                    Text(String(format: "偏移 %+.1fs", controller.subtitleOffsetSeconds))
                        .font(.caption2.monospacedDigit())
                        .foregroundColor(.secondary)
                }
            }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    Button {
                        Task { await controller.selectSubtitle(nil) }
                    } label: {
                        Text("关闭")
                            .font(.caption.weight(controller.selectedSubtitle == nil ? .semibold : .medium))
                            .foregroundColor(controller.selectedSubtitle == nil ? .white : .primary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .adaptiveGlassCapsule(
                                tint: controller.selectedSubtitle == nil ? .accentColor : nil,
                                interactive: true
                            )
                    }
                    .buttonStyle(.plain)

                    ForEach(controller.subtitleFiles) { sub in
                        let selected = controller.selectedSubtitle?.id == sub.id
                        Button {
                            Task { await controller.selectSubtitle(sub) }
                        } label: {
                            Text(sub.name)
                                .font(.caption.weight(selected ? .semibold : .medium))
                                .foregroundColor(selected ? .white : .primary)
                                .lineLimit(1)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 6)
                                .adaptiveGlassCapsule(tint: selected ? .accentColor : nil, interactive: true)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            if controller.selectedSubtitle != nil {
                HStack(spacing: 10) {
                    Button("-0.5s") { controller.subtitleOffsetSeconds -= 0.5 }
                        .adaptiveGlassButton(prominent: false)
                        .controlSize(.mini)
                    Button("重置") { controller.subtitleOffsetSeconds = 0 }
                        .adaptiveGlassButton(prominent: false)
                        .controlSize(.mini)
                    Button("+0.5s") { controller.subtitleOffsetSeconds += 0.5 }
                        .adaptiveGlassButton(prominent: false)
                        .controlSize(.mini)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .specularCard(cornerRadius: 20)
    }

    private var episodeNavigationSection: some View {
        AdaptiveGlassContainer(spacing: 12) {
            HStack(spacing: 12) {
                Button {
                    switchEpisode(to: max(0, currentIndex - 1))
                } label: {
                    Label("上一个", systemImage: "backward.fill")
                        .font(.subheadline.weight(.medium))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                }
                .adaptiveGlassButton(prominent: false)
                .disabled(currentIndex <= 0)

                Button {
                    switchEpisode(to: min(playlist.count - 1, currentIndex + 1))
                } label: {
                    Label("下一个", systemImage: "forward.fill")
                        .font(.subheadline.weight(.medium))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                }
                .adaptiveGlassButton(prominent: false)
                .disabled(currentIndex >= playlist.count - 1)
            }
        }
    }

    private var externalPlayerSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("使用外部播放器打开")
                .font(.subheadline.weight(.semibold))
            Text("遇到 MKV / AVI / FLV / 杜比视界等 AVPlayer 不支持的格式时，可尝试服务端转码或一键跳转。")
                .font(.caption)
                .foregroundColor(.secondary)

            ScrollView(.horizontal, showsIndicators: false) {
                AdaptiveGlassContainer(spacing: 8) {
                    HStack(spacing: 8) {
                        ForEach(ExternalPlayerApp.allCases.filter { $0 != .system }) { playerApp in
                            Button {
                                openInExternalPlayer(playerApp)
                            } label: {
                                Label(playerApp.displayName, systemImage: "play.circle.fill")
                                    .font(.caption.weight(.semibold))
                                    .foregroundColor(.white)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 8)
                                    .adaptiveGlassCapsule(tint: .accentColor.opacity(0.45), interactive: true)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .specularCard(cornerRadius: 20)
    }

    private var relatedFilesSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("同目录关联文件（如外挂字幕）")
                .font(.subheadline.weight(.semibold))
            ForEach(controller.relatedFiles) { related in
                HStack {
                    Image(systemName: related.isSubtitle ? "captions.bubble" : "doc")
                        .foregroundColor(.orange)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(related.name)
                            .font(.caption.weight(.medium))
                            .lineLimit(1)
                        Text(Formatters.byteCount(related.size))
                            .font(.caption2)
                            .foregroundColor(.secondary)
                    }
                    Spacer()
                    Button("复制") {
                        guard !isCurrentCrypt else { return }
                        if let base = server.baseURL,
                           let url = PathUtils.directDownloadURL(
                            base: base,
                            path: PathUtils.join(directory: directoryPath, name: related.wireName),
                            sign: related.sign.isEmpty ? nil : related.sign
                           ) {
                            let hadPassword = PathUtils.containsArchivePassword(url)
                            let safeURL = PathUtils.sanitizedShareURL(url)
                            UIPasteboard.general.string = safeURL.absoluteString
                            showToast(hadPassword ? "已复制关联文件链接（已移除密码参数）" : "已复制关联文件链接")
                        }
                    }
                    .font(.caption)
                    .adaptiveGlassButton(prominent: false)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .specularCard(cornerRadius: 20)
    }

    private func playbackErrorOverlay(message: String) -> some View {
        VStack(spacing: 14) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.title)
                .foregroundColor(.yellow)
            Text(message)
                .font(.caption)
                .foregroundColor(.white)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 20)
            AdaptiveGlassContainer(spacing: 8) {
                HStack(spacing: 8) {
                    if let onSwitchToAether {
                        Button("Aether 引擎") {
                            activeLoadTask?.cancel()
                            activeTranscodeTask?.cancel()
                            cleanupPiP()
                            controller.teardown(saveProgress: true)
                            onSwitchToAether()
                        }
                        .adaptiveGlassButton(prominent: true)
                        .controlSize(.small)
                    }
                    if !isCurrentCrypt && !controller.isUsingTranscode {
                        Button("云端转码") {
                            activeTranscodeTask?.cancel()
                            activeTranscodeTask = Task { await controller.tryTranscodeFallback() }
                        }
                        .adaptiveGlassButton(prominent: onSwitchToAether == nil)
                        .controlSize(.small)
                    }
                    if externalShareableURL != nil {
                        Button("Infuse") {
                            openInExternalPlayer(.infuse)
                        }
                        .adaptiveGlassButton(prominent: false)
                        .controlSize(.small)
                        Button("VLC") {
                            openInExternalPlayer(.vlc)
                        }
                        .adaptiveGlassButton(prominent: false)
                        .controlSize(.small)
                    }
                }
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.black.opacity(0.84))
    }

    private func switchEpisode(to index: Int, saveCurrentProgress: Bool = true) {
        guard playlist.indices.contains(index), index != currentIndex else { return }
        activeLoadTask?.cancel()
        activeTranscodeTask?.cancel()
        currentIndex = index
        let stayInEngine = onIndexChange?(index) ?? true
        if stayInEngine {
            activeLoadTask = Task { await loadCurrentVideo() }
        } else {
            cleanupPiP()
            controller.teardown(saveProgress: saveCurrentProgress)
        }
    }

    private func cleanupPiP() {
        if pipController?.isPictureInPictureActive == true {
            pipController?.stopPictureInPicture()
        }
        pipController = nil
    }

    private func openInExternalPlayer(_ playerApp: ExternalPlayerApp) {
        guard let url = externalShareableURL else {
            if isCurrentCrypt {
                showToast("加密视频暂不支持外部播放器")
            } else if let raw = controller.remoteShareURL ?? controller.streamURL,
                      raw.isFileURL || raw.host?.lowercased() == "127.0.0.1" || raw.host?.lowercased() == "localhost" || raw.host == "::1" {
                showToast("本地或加密代理流暂不支持外部播放器")
            } else {
                showToast("直链尚未就绪")
            }
            return
        }
        if !ExternalPlayerLauncher.open(playerApp, streamURL: url) {
            showToast("未安装 \(playerApp.displayName) 或无法打开")
        }
    }

    private func loadCurrentVideo() async {
        guard let obj = currentObject else { return }
        await controller.load(server: server, directoryPath: directoryPath, object: obj)
    }

    private func saveVideoToPhotos(url: URL?) {
        let ext = currentObject?.fileExtension ?? "mp4"
        if let ctx = appState.cryptContext(for: server, path: currentPath),
           let obj = currentObject {
            downloader.startCrypt(
                cryptContext: ctx,
                virtualPath: currentPath,
                filename: obj.name,
                fileExtension: ext
            ) { result in
                switch result {
                case .success:
                    showToast("视频已保存到相册")
                case .failure(let error):
                    showToast("保存失败：\(error.localizedDescription)")
                }
            }
            return
        }
        guard let url else {
            showToast("直链尚未就绪")
            return
        }
        if url.isFileURL || url.host?.lowercased() == "127.0.0.1" || url.host?.lowercased() == "localhost" || url.host == "::1" {
            showToast("本地代理流暂不支持直接保存到相册")
            return
        }
        guard let baseURL = server.baseURL else { return }
        downloader.start(
            url: url,
            serverBase: baseURL,
            token: appState.token(for: server),
            fileExtension: ext
        ) { result in
            switch result {
            case .success:
                showToast("视频已保存到相册")
            case .failure(let error):
                showToast("保存失败：\(error.localizedDescription)")
            }
        }
    }

    private func showToast(_ text: String) {
        withAnimation { toastMessage = text }
        Task {
            try? await Task.sleep(nanoseconds: 2_200_000_000)
            withAnimation {
                if toastMessage == text { toastMessage = nil }
            }
        }
    }
}

private struct NativeAVPlayerView: UIViewControllerRepresentable {
    let player: AVPlayer

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let vc = AVPlayerViewController()
        vc.player = player
        vc.showsPlaybackControls = true
        vc.allowsPictureInPicturePlayback = true
        vc.canStartPictureInPictureAutomaticallyFromInline = true
        vc.speeds = [
            AVPlaybackSpeed(rate: 0.5, localizedName: "0.5×"),
            AVPlaybackSpeed(rate: 0.75, localizedName: "0.75×"),
            AVPlaybackSpeed(rate: 1.0, localizedName: "1.0×"),
            AVPlaybackSpeed(rate: 1.25, localizedName: "1.25×"),
            AVPlaybackSpeed(rate: 1.5, localizedName: "1.5×"),
            AVPlaybackSpeed(rate: 2.0, localizedName: "2.0×")
        ]
        return vc
    }

    func updateUIViewController(_ uiViewController: AVPlayerViewController, context: Context) {
        if uiViewController.player !== player {
            uiViewController.player = player
        }
    }
}
