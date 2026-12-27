import SwiftUI
import UIKit
import AVKit
import AVFoundation
import Combine
import AetherEngine

private final class AetherPiPDelegateProxy: NSObject, AVPictureInPictureControllerDelegate {
    var onActiveChange: ((Bool) -> Void)?

    func pictureInPictureControllerWillStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        onActiveChange?(true)
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        onActiveChange?(false)
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError error: Error
    ) {
        AppLogger.shared.warn("AetherPiP", "Failed to start PiP: \(error.localizedDescription)")
        onActiveChange?(false)
    }
}

enum AetherAudioPreset: String, CaseIterable, Identifiable {
    case off
    case dialogueBoost
    case nightMode

    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .off: return "原音直出"
        case .dialogueBoost: return "人声增强 (+6dB)"
        case .nightMode: return "夜间模式（压动态）"
        }
    }

    var shaping: AudioShaping {
        switch self {
        case .off: return AudioShaping()
        case .dialogueBoost: return AudioShaping(dialogueGainDB: 6)
        case .nightMode: return AudioShaping(dialogueGainDB: 3, compressor: .night)
        }
    }
}

private enum AetherGestureHUD: Equatable {
    case brightness(Float)
    case volume(Float)
    case seek(target: Double, delta: Double)
    case speedBoost
}

private enum AetherDragAxis {
    case undecided
    case brightness
    case volume
    case seek
}

@MainActor
private final class AetherPlayerController: ObservableObject {
    let engine: AetherEngine?

    @Published var isLoading: Bool = true
    @Published var hasFirstFrame: Bool = false
    @Published var errorMessage: String?
    @Published var isPlaying: Bool = false
    @Published var isBuffering: Bool = false
    @Published var duration: Double = 0
    @Published var playbackRate: Float = 1.0
    @Published var videoFormat: VideoFormat = .sdr
    @Published var videoCodecName: String = ""
    @Published var videoRoute: VideoRoute = .none
    @Published var audioTracks: [TrackInfo] = []
    @Published var activeAudioTrackIndex: Int?
    @Published var subtitleTracks: [TrackInfo] = []
    @Published var activeSubtitleTrackIndex: Int?
    @Published var subtitleCues: [SubtitleCue] = []
    @Published var secondarySubtitleCues: [SubtitleCue] = []
    @Published var activeSecondarySubtitleTrackIndex: Int?
    @Published var subtitleDelaySeconds: Double = 0
    @Published var chapters: [ChapterInfo] = []
    @Published var audioPreset: AetherAudioPreset = .off
    @Published var sourceLabel: String = ""
    @Published var remoteShareURL: URL?
    @Published var isCryptItem: Bool = false
    @Published var resumedFromSeconds: Double?
    @Published var isPiPAvailable: Bool = false
    @Published var isPiPActive: Bool = false
    @Published var relatedFiles: [OpenListObject] = []

    var onVideoEnded: (() -> Void)?

    private weak var appState: AppState?
    private var currentServer: ServerConfig?
    private var currentPath: String = ""
    private var currentObject: OpenListObject?
    private var activeCryptSession: CryptFileSession?
    private var isEndingCurrentItem: Bool = false
    private var loadGeneration: Int = 0
    private var lastSavedAt: Date = .distantPast
    private var cancellables: Set<AnyCancellable> = []
    private var pipController: AVPictureInPictureController?
    private var lastPiPWasSoftware: Bool = false
    private let pipDelegate = AetherPiPDelegateProxy()

    private var loggedCurrentPath: String {
        isCryptItem ? "<crypt-redacted>" : currentPath
    }

    init() {
        do {
            let eng = try AetherEngine()
            eng.nativeAudioSessionActivationEnabled = true
            eng.backgroundPlaybackEnabled = true
            self.engine = eng
            setupBindings(eng)
        } catch {
            self.engine = nil
            self.errorMessage = "AetherEngine 初始化失败：\(error.localizedDescription)"
            AppLogger.shared.error("Aether", "Engine init failed: \(error.localizedDescription)")
        }
    }

    func configure(appState: AppState) {
        self.appState = appState
        pipDelegate.onActiveChange = { [weak self] active in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.isPiPActive = active
                self.engine?.pictureInPictureActive = active
            }
        }
    }

    private func setupBindings(_ eng: AetherEngine) {
        eng.$state
            .receive(on: DispatchQueue.main)
            .sink { [weak self] state in
                guard let self else { return }
                switch state {
                case .idle:
                    self.isPlaying = false
                case .loading:
                    self.isLoading = true
                    self.isPlaying = false
                case .playing:
                    self.isLoading = false
                    self.isPlaying = true
                case .paused:
                    self.isLoading = false
                    self.isPlaying = false
                    self.saveProgress(force: true)
                case .seeking:
                    break
                case .ended:
                    self.isLoading = false
                    self.isPlaying = false
                    self.isEndingCurrentItem = true
                    self.saveProgress(force: true, markCompleted: true)
                    self.onVideoEnded?()
                case .error(let msg):
                    self.isLoading = false
                    self.isPlaying = false
                    self.errorMessage = msg
                    AppLogger.shared.error("Aether", "Playback error path=\(self.loggedCurrentPath): \(msg)")
                }
            }
            .store(in: &cancellables)

        eng.$playbackPhase
            .receive(on: DispatchQueue.main)
            .sink { [weak self] phase in
                guard let self else { return }
                switch phase {
                case .rebuffering, .stalled:
                    self.isBuffering = true
                case .loading:
                    self.isBuffering = !self.hasFirstFrame
                default:
                    self.isBuffering = false
                }
            }
            .store(in: &cancellables)

        eng.$hasFirstFrameReadyForDisplay
            .receive(on: DispatchQueue.main)
            .sink { [weak self] ready in
                guard let self else { return }
                self.hasFirstFrame = ready
                if ready { self.isLoading = false }
            }
            .store(in: &cancellables)

        eng.$duration
            .receive(on: DispatchQueue.main)
            .sink { [weak self] d in
                self?.duration = d.isFinite ? max(0, d) : 0
            }
            .store(in: &cancellables)

        eng.$videoFormat
            .receive(on: DispatchQueue.main)
            .sink { [weak self] fmt in self?.videoFormat = fmt }
            .store(in: &cancellables)

        eng.$sourceVideoCodecName
            .receive(on: DispatchQueue.main)
            .sink { [weak self] name in self?.videoCodecName = name ?? "" }
            .store(in: &cancellables)

        eng.$videoRoute
            .receive(on: DispatchQueue.main)
            .sink { [weak self] route in
                guard let self else { return }
                self.videoRoute = route
                self.refreshPiPController()
            }
            .store(in: &cancellables)

        eng.$softwarePiPSource
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                self?.refreshPiPController()
            }
            .store(in: &cancellables)

        eng.$audioTracks
            .receive(on: DispatchQueue.main)
            .sink { [weak self] tracks in self?.audioTracks = tracks }
            .store(in: &cancellables)

        eng.$activeAudioTrackIndex
            .receive(on: DispatchQueue.main)
            .sink { [weak self] idx in self?.activeAudioTrackIndex = idx }
            .store(in: &cancellables)

        eng.$subtitleTracks
            .receive(on: DispatchQueue.main)
            .sink { [weak self] tracks in self?.subtitleTracks = tracks }
            .store(in: &cancellables)

        eng.$activeSubtitleTrackIndex
            .receive(on: DispatchQueue.main)
            .sink { [weak self] idx in self?.activeSubtitleTrackIndex = idx }
            .store(in: &cancellables)

        eng.$subtitleCues
            .receive(on: DispatchQueue.main)
            .sink { [weak self] cues in self?.subtitleCues = cues }
            .store(in: &cancellables)

        eng.$secondarySubtitleCues
            .receive(on: DispatchQueue.main)
            .sink { [weak self] cues in self?.secondarySubtitleCues = cues }
            .store(in: &cancellables)

        eng.$activeSecondarySubtitleTrackIndex
            .receive(on: DispatchQueue.main)
            .sink { [weak self] idx in self?.activeSecondarySubtitleTrackIndex = idx }
            .store(in: &cancellables)

        eng.$mediaChapters
            .receive(on: DispatchQueue.main)
            .sink { [weak self] chs in self?.chapters = chs }
            .store(in: &cancellables)

        eng.clock.$currentTime
            .throttle(for: .seconds(5), scheduler: DispatchQueue.main, latest: true)
            .sink { [weak self] _ in
                self?.saveProgress(force: false)
            }
            .store(in: &cancellables)
    }

    func load(server: ServerConfig, directoryPath: String, object: OpenListObject, forceRestart: Bool = false) async {
        guard let engine else { return }
        loadGeneration += 1
        let gen = loadGeneration

        if !isEndingCurrentItem {
            saveProgress(force: true)
        }
        isEndingCurrentItem = false
        AudioPlayerManager.shared.suspendForExternalPlayback()
        engine.stop()
        releaseCryptSession()
        if pipController?.isPictureInPictureActive != true {
            pipController = nil
            lastPiPWasSoftware = false
            isPiPAvailable = false
        }

        let itemPath = PathUtils.join(directory: directoryPath, name: object.wireName)
        let cryptCtx = appState?.cryptContext(for: server, path: itemPath)
        let loggedPath = (cryptCtx != nil) ? "<crypt-redacted>" : itemPath
        currentServer = server
        currentPath = itemPath
        currentObject = object
        isCryptItem = (cryptCtx != nil)
        isLoading = true
        hasFirstFrame = false
        isBuffering = false
        errorMessage = nil
        resumedFromSeconds = nil
        sourceLabel = ""
        remoteShareURL = nil
        audioTracks = []
        activeAudioTrackIndex = nil
        subtitleTracks = []
        activeSubtitleTrackIndex = nil
        subtitleCues = []
        secondarySubtitleCues = []
        activeSecondarySubtitleTrackIndex = nil
        subtitleDelaySeconds = 0
        engine.setSoftwareSubtitleDelay(0)
        chapters = []
        relatedFiles = []
        duration = 0

        let autoResume = appState?.autoResumePlayback ?? true
        let savedRecord = (autoResume && !forceRestart) ? appState?.playbackProgress(serverID: server.id, path: itemPath) : nil
        let startPosition: Double? = (savedRecord?.shouldOfferResume == true) ? savedRecord?.positionSeconds : nil

        // 1. Offline file takes priority (zero network).
        if let localURL = OfflineManager.shared.localURL(serverID: server.id, path: itemPath) {
            sourceLabel = "离线本地"
            AppLogger.shared.info("Aether", "Start offline playback path=\(loggedPath)")
            appState?.recordHistory(server: server, path: itemPath, object: object, positionSeconds: startPosition ?? 0, durationSeconds: 0)
            do {
                _ = try await engine.load(
                    url: localURL,
                    startPosition: startPosition,
                    options: LoadOptions(
                        prepareNativeSubtitles: true,
                        recognizesBitmapSubtitleText: true,
                        preferredAudioLanguages: ["zh", "chi", "zho", "en"],
                        preferredSubtitleLanguages: (appState?.autoLoadSubtitles ?? true) ? ["zh", "chi", "zho", "en"] : []
                    )
                )
                guard gen == loadGeneration, !Task.isCancelled else { return }
                resumedFromSeconds = startPosition
                engine.setRate(playbackRate)
                refreshPiPController()
            } catch is CancellationError {
                return
            } catch {
                guard gen == loadGeneration else { return }
                errorMessage = "离线文件播放失败：\(error.localizedDescription)"
                isLoading = false
            }
            return
        }

        guard let baseURL = server.baseURL else {
            isLoading = false
            errorMessage = "服务器地址无效。"
            return
        }

        // 2. Crypt-first fail-closed playback BEFORE any api.getFile / api.listDirectory call.
        if let ctx = cryptCtx {
            remoteShareURL = nil
            relatedFiles = []
            appState?.recordHistory(server: server, path: itemPath, object: object, positionSeconds: startPosition ?? 0, durationSeconds: 0)

            guard let encEngine = await Task.detached(priority: .userInitiated, operation: {
                RcloneCryptEngine.engine(for: ctx.profile, password: ctx.password, salt: ctx.salt)
            }).value else {
                guard gen == loadGeneration, !Task.isCancelled else { return }
                isLoading = false
                errorMessage = "无法初始化本地加密引擎，已中止播放以防止明文回退。"
                AppLogger.shared.error("Aether", "Crypt engine init failed (fail-closed) path=<crypt-redacted>")
                return
            }
            guard gen == loadGeneration, !Task.isCancelled else { return }
            guard let encPath = encEngine.resolveEncryptedRemotePath(forPath: itemPath) else {
                isLoading = false
                errorMessage = "无法解析加密文件路径，已中止播放以防止明文回退。"
                AppLogger.shared.error("Aether", "Crypt path resolution failed (fail-closed) path=<crypt-redacted>")
                return
            }

            do {
                let session = CryptFileSession(
                    id: UUID().uuidString,
                    displayName: object.name,
                    serverBase: baseURL,
                    adminToken: ctx.adminToken,
                    remoteEncryptedPath: encPath,
                    engine: encEngine
                )
                let meta = try await session.ensureMetadata()
                guard gen == loadGeneration, !Task.isCancelled else {
                    await session.invalidate()
                    return
                }
                let primaryStream = try await session.preparePrimaryStream()
                guard gen == loadGeneration, !Task.isCancelled else {
                    await session.invalidate()
                    return
                }
                activeCryptSession = session
                sourceLabel = "Crypt IOReader 直连"
                let reader = CryptIOReader(
                    session: session,
                    plaintextSize: meta.plaintextSize,
                    primaryStream: primaryStream,
                    isPrimary: true
                )
                // Skip remote cleartext sidecar subtitle fetches for Crypt items; embedded tracks stay active.
                // Disable background scrub preview decoding on Crypt streams to avoid competing Range fetches.
                let opts = LoadOptions(
                    boundsResumedHeadFetch: true,
                    prepareNativeSubtitles: true,
                    recognizesBitmapSubtitleText: true,
                    generatesBackgroundScrubPreviews: false,
                    preferredAudioLanguages: ["zh", "chi", "zho", "en"],
                    preferredSubtitleLanguages: (appState?.autoLoadSubtitles ?? true) ? ["zh", "chi", "zho", "en"] : [],
                    externalSubtitles: [],
                    vodSegmentDuration: 2.0,
                    vodStartsPromptly: true
                )
                AppLogger.shared.info("Aether", "Start Crypt IOReader playback path=<crypt-redacted> ptSize=\(meta.plaintextSize)")
                _ = try await engine.load(source: .custom(reader, formatHint: nil), startPosition: startPosition, options: opts)
                guard gen == loadGeneration, !Task.isCancelled else { return }
                resumedFromSeconds = startPosition
                engine.setRate(playbackRate)
                refreshPiPController()
            } catch is CancellationError {
                releaseCryptSession()
                return
            } catch {
                releaseCryptSession()
                guard gen == loadGeneration else { return }
                isLoading = false
                errorMessage = "本地加密解密播放失败（已禁用明文回退）：\(error.localizedDescription)"
                AppLogger.shared.error("Aether", "Crypt IOReader failed (fail-closed) path=<crypt-redacted>: \(error.localizedDescription)")
            }
            return
        }

        let token = appState?.token(for: server)
        let folderPassword = appState?.folderPassword(serverID: server.id, path: directoryPath) ?? ""
        let api = OpenListAPI(baseURL: baseURL, token: token)

        // Fetch file info (includes rawURL, provider, and sibling related subtitles).
        var info: FsGetResponse?
        do {
            info = try await api.getFile(path: itemPath, password: folderPassword)
        } catch {
            AppLogger.shared.warn("Aether", "getFile failed path=\(loggedPath): \(error.localizedDescription)")
        }
        guard gen == loadGeneration, !Task.isCancelled else { return }

        var enriched = object
        if let info, (!info.object.thumb.isEmpty || !info.object.sign.isEmpty || info.object.size > 0) {
            enriched = OpenListObject(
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
            currentObject = enriched
        }

        var externalSubs: [ExternalSubtitleTrack] = []
        let candidateSiblings: [OpenListObject]
        if let related = info?.related, !related.isEmpty {
            candidateSiblings = related
        } else if let dirResp = try? await api.listDirectory(path: directoryPath, password: folderPassword) {
            candidateSiblings = dirResp.content
        } else {
            candidateSiblings = []
        }
        guard gen == loadGeneration, !Task.isCancelled else { return }

        let baseName = (object.name as NSString).deletingPathExtension.lowercased()
        let siblings = candidateSiblings.filter { !$0.isFolder && $0.isSubtitle }
        relatedFiles = siblings
        if appState?.autoLoadSubtitles ?? true {
            let matched = Array(siblings.filter {
                let subBase = ($0.name as NSString).deletingPathExtension.lowercased()
                return subBase == baseName || subBase.hasPrefix(baseName + ".")
            }.prefix(4))
            if !matched.isEmpty {
                let resolvedTracks = await withTaskGroup(of: (Int, ExternalSubtitleTrack?).self) { group in
                    for (idx, sub) in matched.enumerated() {
                        let subPath = PathUtils.join(directory: directoryPath, name: sub.wireName)
                        let subName = sub.name
                        let subSign = sub.sign
                        let lang = Self.inferSubtitleLanguage(from: subName)
                        group.addTask {
                            let subAPI = OpenListAPI(baseURL: baseURL, token: token)
                            var subURL: URL?
                            if let subInfo = try? await subAPI.getFile(path: subPath, password: folderPassword),
                               !subInfo.rawURL.isEmpty {
                                subURL = PathUtils.resolveMediaURL(subInfo.rawURL, serverBase: baseURL)
                            }
                            if subURL == nil {
                                subURL = PathUtils.directDownloadURL(base: baseURL, path: subPath, sign: subSign.isEmpty ? nil : subSign)
                            }
                            guard let subURL else { return (idx, nil) }
                            var subHeaders: [String: String]? = nil
                            if let token, !token.isEmpty, PathUtils.isSameOrigin(subURL, baseURL) {
                                subHeaders = ["Authorization": token]
                            }
                            return (
                                idx,
                                ExternalSubtitleTrack(
                                    url: subURL,
                                    name: subName,
                                    language: lang,
                                    httpHeaders: subHeaders
                                )
                            )
                        }
                    }
                    var ordered: [(Int, ExternalSubtitleTrack)] = []
                    for await (idx, track) in group {
                        if let track { ordered.append((idx, track)) }
                    }
                    return ordered.sorted { $0.0 < $1.0 }.map(\.1)
                }
                guard gen == loadGeneration, !Task.isCancelled else { return }
                externalSubs = resolvedTracks
            }
        }

        var resolvedURL: URL?
        if let info, !info.rawURL.isEmpty {
            resolvedURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
        }
        if resolvedURL == nil {
            resolvedURL = PathUtils.directDownloadURL(base: baseURL, path: itemPath, sign: enriched.sign.isEmpty ? nil : enriched.sign)
        }
        remoteShareURL = resolvedURL

        appState?.recordHistory(server: server, path: itemPath, object: enriched, positionSeconds: startPosition ?? 0, durationSeconds: 0)

        // 3. Standard authenticated HTTP/HTTPS source via AetherEngine.
        guard let url = resolvedURL else {
            isLoading = false
            errorMessage = "无法解析视频播放地址。"
            return
        }
        sourceLabel = info?.provider.isEmpty == false ? info!.provider : "直链播放"
        var headers: [String: String] = [:]
        if let token, !token.isEmpty, PathUtils.isSameOrigin(url, baseURL) {
            headers["Authorization"] = token
        }
        var opts = LoadOptions(
            httpHeaders: headers,
            sourceTailPrefetchBytes: 512 * 1024,
            boundsResumedHeadFetch: true,
            prepareNativeSubtitles: true,
            recognizesBitmapSubtitleText: true,
            generatesBackgroundScrubPreviews: false,
            preferredAudioLanguages: ["zh", "chi", "zho", "en"],
            preferredSubtitleLanguages: (appState?.autoLoadSubtitles ?? true) ? ["zh", "chi", "zho", "en"] : [],
            externalSubtitles: externalSubs,
            vodSegmentDuration: 2.0,
            vodStartsPromptly: true
        )
        opts.sharesSourceBytes = true
        AppLogger.shared.info("Aether", "Start URL playback path=\(loggedPath) url=\(AppLogger.safeURLString(url))")
        do {
            _ = try await engine.load(url: url, startPosition: startPosition, options: opts)
            guard gen == loadGeneration, !Task.isCancelled else { return }
            resumedFromSeconds = startPosition
            engine.setRate(playbackRate)
            refreshPiPController()
        } catch is CancellationError {
            return
        } catch {
            guard gen == loadGeneration else { return }
            isLoading = false
            errorMessage = "播放失败：\(error.localizedDescription)"
            AppLogger.shared.error("Aether", "URL load failed path=\(loggedPath): \(error.localizedDescription)")
        }
    }

    func togglePlayPause() {
        engine?.togglePlayPause()
    }

    func seek(by delta: Double) {
        guard let engine else { return }
        let target = max(0, min(duration > 0 ? duration : .greatestFiniteMagnitude, engine.clock.currentTime + delta))
        Task { await engine.seek(to: target) }
    }

    func seek(to seconds: Double) {
        guard let engine else { return }
        let target = max(0, min(duration > 0 ? duration : seconds, seconds))
        Task { await engine.seek(to: target) }
    }

    func setRate(_ rate: Float) {
        playbackRate = rate
        engine?.setRate(rate)
    }

    func setVideoGravity(_ mode: VideoGravityMode) {
        engine?.videoGravity = (mode == .fill) ? .resizeAspectFill : .resizeAspect
    }

    func selectAudioTrack(_ id: Int) {
        engine?.selectAudioTrack(index: id)
    }

    func selectSubtitleTrack(_ id: Int?) {
        guard let engine else { return }
        if let id {
            engine.selectSubtitleTrack(index: id)
        } else {
            engine.clearSubtitle()
        }
    }

    func selectSecondarySubtitleTrack(_ id: Int?) {
        guard let engine else { return }
        if let id {
            engine.selectSecondarySubtitleTrack(index: id)
        } else {
            engine.clearSecondarySubtitle()
        }
    }

    func setSubtitleDelay(_ seconds: Double) {
        let clamped = max(-5.0, min(5.0, seconds))
        subtitleDelaySeconds = clamped
        engine?.setSoftwareSubtitleDelay(clamped)
    }

    func selectChapter(_ id: Int) {
        engine?.selectChapter(id: id)
    }

    func setAudioPreset(_ preset: AetherAudioPreset) {
        audioPreset = preset
        engine?.setAudioShaping(preset.shaping)
    }

    func fetchScrubThumbnail(at seconds: Double) async -> UIImage? {
        guard let engine, duration > 0 else { return nil }
        let clamped = max(0, min(duration, seconds))
        guard let cg = await engine.vodScrubThumbnail(atSeconds: clamped, maxWidth: 260) else {
            return nil
        }
        return UIImage(cgImage: cg)
    }

    func togglePiP() {
        if pipController == nil {
            refreshPiPController()
        }
        guard let pipController else { return }
        if pipController.isPictureInPictureActive {
            pipController.stopPictureInPicture()
        } else if pipController.isPictureInPicturePossible {
            pipController.startPictureInPicture()
        }
    }

    private func refreshPiPController() {
        guard let engine, AVPictureInPictureController.isPictureInPictureSupported() else {
            if pipController?.isPictureInPictureActive != true {
                pipController = nil
                lastPiPWasSoftware = false
            }
            isPiPAvailable = (pipController != nil)
            return
        }
        if let existing = pipController, existing.isPictureInPictureActive {
            isPiPAvailable = true
            return
        }
        if let sw = engine.softwarePiPSource {
            if pipController != nil && lastPiPWasSoftware {
                isPiPAvailable = true
                return
            }
            let ctrl = sw.makePictureInPictureController()
            ctrl?.delegate = pipDelegate
            ctrl?.canStartPictureInPictureAutomaticallyFromInline = true
            pipController = ctrl
            lastPiPWasSoftware = (ctrl != nil)
            isPiPAvailable = (ctrl != nil)
        } else if let layer = engine.nativePlayerLayer {
            if let existing = pipController, !lastPiPWasSoftware, existing.playerLayer === layer {
                isPiPAvailable = true
                return
            }
            let ctrl = AVPictureInPictureController(playerLayer: layer)
            ctrl?.delegate = pipDelegate
            ctrl?.canStartPictureInPictureAutomaticallyFromInline = true
            pipController = ctrl
            lastPiPWasSoftware = false
            isPiPAvailable = (ctrl != nil)
        } else {
            pipController = nil
            lastPiPWasSoftware = false
            isPiPAvailable = false
        }
    }

    func saveProgress(force: Bool, markCompleted: Bool = false) {
        guard let appState, let server = currentServer, let obj = currentObject, !currentPath.isEmpty else { return }
        let rawPos = engine?.clock.currentTime ?? 0
        if !markCompleted && (!hasFirstFrame || isLoading || isEndingCurrentItem || !rawPos.isFinite || rawPos < 1.0) {
            return
        }
        if !force && Date().timeIntervalSince(lastSavedAt) < 4.5 { return }
        lastSavedAt = Date()
        let dur = duration > 0 ? duration : 0
        let pos = markCompleted ? 0 : rawPos
        appState.recordHistory(server: server, path: currentPath, object: obj, positionSeconds: pos, durationSeconds: dur, resetPosition: markCompleted)
    }

    func teardown(saveProgress: Bool) {
        if saveProgress && !isEndingCurrentItem {
            self.saveProgress(force: true)
        }
        currentObject = nil
        currentPath = ""
        isCryptItem = false
        isEndingCurrentItem = false
        lastPiPWasSoftware = false
        loadGeneration += 1
        pipController?.stopPictureInPicture()
        pipController = nil
        isPiPAvailable = false
        isPiPActive = false
        engine?.pictureInPictureActive = false
        engine?.stop()
        releaseCryptSession()
    }

    private func releaseCryptSession() {
        if let sess = activeCryptSession {
            activeCryptSession = nil
            Task { await sess.invalidate() }
        }
    }

    private static func inferSubtitleLanguage(from filename: String) -> String? {
        let stem = (filename as NSString).deletingPathExtension.lowercased()
        let rawSegments = stem
            .components(separatedBy: CharacterSet(charactersIn: "._[]()&+ \t"))
            .filter { !$0.isEmpty }
        let suffixSegments = Array(rawSegments.suffix(3))
        let atomicTokens = suffixSegments.flatMap { $0.split(separator: "-").map(String.init) }
        let allTokens = Set(suffixSegments + atomicTokens)

        let traditionalExact: Set<String> = ["cht", "tc", "tw", "hk", "big5", "zh-hant", "zh-tw", "zh-hk", "hant"]
        let hasTraditionalToken = !allTokens.isDisjoint(with: traditionalExact)
            || suffixSegments.contains { $0.contains("繁") || $0.contains("正體") || $0.contains("正体") }
        if hasTraditionalToken {
            return "zh-Hant"
        }

        let simplifiedExact: Set<String> = ["chs", "sc", "cn", "gb", "zh", "chi", "zho", "zh-hans", "zh-cn", "hans"]
        let hasSimplifiedToken = !allTokens.isDisjoint(with: simplifiedExact)
            || suffixSegments.contains { $0.contains("简") || $0.contains("簡") || $0.contains("中") }
        if hasSimplifiedToken {
            return "zh"
        }

        let englishExact: Set<String> = ["en", "eng", "en-us", "en-gb", "english"]
        if !allTokens.isDisjoint(with: englishExact) || suffixSegments.contains(where: { $0.contains("英") }) {
            return "en"
        }

        let japaneseExact: Set<String> = ["ja", "jp", "jpn", "japanese"]
        if !allTokens.isDisjoint(with: japaneseExact) || suffixSegments.contains(where: { $0.contains("日") }) {
            return "ja"
        }

        let koreanExact: Set<String> = ["ko", "kr", "kor", "korean"]
        if !allTokens.isDisjoint(with: koreanExact) || suffixSegments.contains(where: { $0.contains("韩") || $0.contains("韓") }) {
            return "ko"
        }

        return nil
    }
}

struct AetherVideoPlayerView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let directoryPath: String
    let playlist: [OpenListObject]
    let startIndex: Int
    @Binding var isFullscreen: Bool
    var onIndexChange: ((Int) -> Bool)? = nil
    let onSwitchToAVPlayer: () -> Void

    @StateObject private var controller = AetherPlayerController()
    @State private var currentIndex: Int = 0
    @State private var activeLoadTask: Task<Void, Never>?
    @State private var showControls: Bool = true
    @State private var hideControlsTask: Task<Void, Never>?
    @State private var videoGravity: VideoGravityMode = .fit
    @State private var showResumePill: Bool = false
    @State private var resumePillTask: Task<Void, Never>?
    @State private var showShareSheet: Bool = false
    @State private var showPlaylistSheet: Bool = false
    @State private var showDiagnostics: Bool = false
    @State private var isLocked: Bool = false
    @State private var dragAxis: AetherDragAxis = .undecided
    @State private var dragStartValue: Double = 0
    @State private var dragSeekTarget: Double = 0
    @GestureState private var isLongPressActive: Bool = false
    @State private var isSpeedBoosting: Bool = false
    @State private var savedRateBeforeBoost: Float = 1.0
    @State private var gestureHUD: AetherGestureHUD?
    @State private var hudDismissTask: Task<Void, Never>?
    @State private var toastMessage: String?

    init(
        server: ServerConfig,
        directoryPath: String,
        playlist: [OpenListObject],
        startIndex: Int,
        isFullscreen: Binding<Bool>,
        onIndexChange: ((Int) -> Bool)? = nil,
        onSwitchToAVPlayer: @escaping () -> Void
    ) {
        self.server = server
        self.directoryPath = directoryPath
        self.playlist = playlist
        self.startIndex = startIndex
        self._isFullscreen = isFullscreen
        self.onIndexChange = onIndexChange
        self.onSwitchToAVPlayer = onSwitchToAVPlayer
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

    private var formatBadgeText: String {
        var parts: [String] = []
        switch controller.videoFormat {
        case .sdr: break
        case .hdr10: parts.append("HDR10")
        case .hdr10Plus: parts.append("HDR10+")
        case .dolbyVision: parts.append("Dolby Vision")
        case .hlg: parts.append("HLG")
        }
        if !controller.videoCodecName.isEmpty {
            parts.append(controller.videoCodecName.uppercased())
        }
        switch controller.videoRoute {
        case .software: parts.append("SW")
        case .loopback, .remoteBypass: parts.append("HW")
        default: break
        }
        return parts.joined(separator: " · ")
    }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.ignoresSafeArea()

                if let engine = controller.engine {
                    AetherPlayerSurface(engine: engine)
                        .ignoresSafeArea()

                    AetherSubtitleOverlay(
                        clock: engine.clock,
                        primaryCues: controller.subtitleCues,
                        secondaryCues: controller.secondarySubtitleCues,
                        fontScale: appState.subtitleFontScale
                    )
                    .allowsHitTesting(false)
                    .ignoresSafeArea()

                    // Unified touch/gesture surface (tap, double-tap L/C/R, brightness/volume/seek drag, long-press 2x).
                    Color.clear
                        .contentShape(Rectangle())
                        .ignoresSafeArea()
                        .gesture(
                            SpatialTapGesture(count: 2)
                                .exclusively(before: SpatialTapGesture(count: 1))
                                .onEnded { value in
                                    switch value {
                                    case .first(let doubleTap):
                                        guard !isLocked else { return }
                                        let w = max(1, geo.size.width)
                                        if doubleTap.location.x < w * 0.32 {
                                            controller.seek(by: -10)
                                            showToast("快退 10 秒")
                                        } else if doubleTap.location.x > w * 0.68 {
                                            controller.seek(by: 10)
                                            showToast("快进 10 秒")
                                        } else {
                                            controller.togglePlayPause()
                                        }
                                        bumpControls()
                                    case .second:
                                        withAnimation(.easeInOut(duration: 0.2)) {
                                            showControls.toggle()
                                        }
                                        if showControls { scheduleHideControls() }
                                    }
                                }
                        )
                        .simultaneousGesture(
                            DragGesture(minimumDistance: 14)
                                .onChanged { value in
                                    guard !isLocked, !isSpeedBoosting else { return }
                                    handleDragChanged(value, size: geo.size, currentTime: engine.clock.currentTime)
                                }
                                .onEnded { _ in
                                    handleDragEnded()
                                }
                        )
                        .simultaneousGesture(
                            LongPressGesture(minimumDuration: 0.45)
                                .sequenced(before: DragGesture(minimumDistance: 0))
                                .updating($isLongPressActive) { value, state, _ in
                                    if case .second(true, _) = value {
                                        state = true
                                    }
                                }
                        )
                        .onChange(of: isLongPressActive) { _, active in
                            if active {
                                guard !isLocked, !isSpeedBoosting, dragAxis == .undecided, controller.isPlaying else { return }
                                savedRateBeforeBoost = controller.playbackRate
                                isSpeedBoosting = true
                                controller.setRate(2.0)
                                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                showHUD(.speedBoost, autoDismiss: false)
                            } else {
                                endSpeedBoost()
                            }
                        }
                }

                if let gestureHUD {
                    gestureHUDView(gestureHUD)
                        .allowsHitTesting(false)
                        .transition(.opacity.combined(with: .scale(scale: 0.94)))
                }

                if showDiagnostics {
                    diagnosticsOverlay
                        .transition(.opacity)
                }

                if controller.isLoading || controller.isBuffering {
                    VStack(spacing: 10) {
                        ProgressView()
                            .tint(.white)
                            .scaleEffect(1.2)
                        Text(controller.isLoading ? "AetherEngine 加载中..." : "缓冲中...")
                            .font(.caption)
                            .foregroundColor(.white.opacity(0.85))
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 12)
                    .adaptiveGlassRect(cornerRadius: 16, tint: .black.opacity(0.35), clear: true)
                    .allowsHitTesting(false)
                }

                if let err = controller.errorMessage {
                    VStack(spacing: 14) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .font(.title)
                            .foregroundColor(.orange)
                        Text(err)
                            .font(.subheadline)
                            .foregroundColor(.white)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 24)
                        HStack(spacing: 12) {
                            Button("重试") {
                                activeLoadTask?.cancel()
                                activeLoadTask = Task { await loadCurrent() }
                            }
                            .buttonStyle(.borderedProminent)
                            Button("切回 AVPlayer") {
                                activeLoadTask?.cancel()
                                endSpeedBoost()
                                controller.teardown(saveProgress: false)
                                onSwitchToAVPlayer()
                            }
                            .buttonStyle(.bordered)
                            .tint(.white)
                        }
                    }
                    .padding(22)
                    .adaptiveGlassRect(cornerRadius: 20, tint: .black.opacity(0.55), clear: true)
                    .padding(.horizontal, 24)
                }

                if showResumePill, let pos = controller.resumedFromSeconds {
                    VStack {
                        Spacer()
                        HStack(spacing: 10) {
                            Text("已续播至 \(Formatters.duration(pos))")
                                .font(.caption.weight(.medium))
                                .foregroundColor(.white)
                            Button("从头播放") {
                                showResumePill = false
                                controller.seek(to: 0)
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundColor(.cyan)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .adaptiveGlassCapsule(tint: .black.opacity(0.45), clear: true)
                        .padding(.bottom, showControls ? 112 : 34)
                    }
                    .transition(.opacity)
                }

                if showControls {
                    if isLocked {
                        VStack {
                            HStack {
                                Button {
                                    isLocked = false
                                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                    showToast("已解锁屏幕手势")
                                    bumpControls()
                                } label: {
                                    Image(systemName: "lock.fill")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundColor(.yellow)
                                        .frame(width: 40, height: 40)
                                        .adaptiveGlassCircle(tint: .black.opacity(0.45), interactive: true, clear: true)
                                }
                                .buttonStyle(.plain)
                                Spacer()
                            }
                            .padding(.leading, 18)
                            .padding(.top, isFullscreen ? 18 : 14)
                            Spacer()
                        }
                        .transition(.opacity)
                    } else {
                        VStack(spacing: 0) {
                            topBar
                            Spacer()
                            if let engine = controller.engine {
                                AetherTransportBar(
                                    clock: engine.clock,
                                    controller: controller,
                                    hasPrev: currentIndex > 0,
                                    hasNext: currentIndex < playlist.count - 1,
                                    isFullscreen: isFullscreen,
                                    onPrev: { switchTo(currentIndex - 1) },
                                    onNext: { switchTo(currentIndex + 1) },
                                    onToggleFullscreen: { toggleFullscreen() },
                                    onLock: {
                                        isLocked = true
                                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                        showToast("已锁定手势防误触")
                                        scheduleHideControls()
                                    },
                                    onInteract: { scheduleHideControls() }
                                )
                            }
                        }
                        .transition(.opacity)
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
                            .adaptiveGlassCapsule(tint: .black.opacity(0.4), clear: true)
                            .padding(.bottom, 118)
                    }
                    .transition(.opacity)
                }
            }
            .onChange(of: geo.size) { _, newSize in
                guard UIDevice.current.userInterfaceIdiom == .phone,
                      newSize.width > 0, newSize.height > 0 else { return }
                isFullscreen = newSize.width > newSize.height
            }
        }
        .statusBarHidden(isFullscreen || !showControls)
        .persistentSystemOverlays((isFullscreen || !showControls) ? .hidden : .automatic)
        .preferredColorScheme(.dark)
        .onAppear {
            let isCryptAppear = appState.cryptContext(for: server, path: currentPath) != nil
                || appState.cryptContext(for: server, path: directoryPath) != nil
            let loggedDir = isCryptAppear ? "<crypt-redacted>" : directoryPath
            let loggedName = isCryptAppear ? "<crypt-redacted>" : (currentObject?.name ?? "nil")
            AppLogger.shared.info("Aether", "Appear dir=\(loggedDir) count=\(playlist.count) startIndex=\(startIndex) name=\(loggedName)")
            if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first,
               let window = scene.windows.first(where: \.isKeyWindow) ?? scene.windows.first {
                SystemVolumeController.shared.attachIfNeeded(to: window)
            }
            controller.configure(appState: appState)
            controller.onVideoEnded = {
                if appState.autoPlayNext, currentIndex < playlist.count - 1 {
                    switchTo(currentIndex + 1)
                }
            }
            UIApplication.shared.isIdleTimerDisabled = controller.isPlaying
            scheduleHideControls()
            activeLoadTask?.cancel()
            activeLoadTask = Task { await loadCurrent() }
        }
        .onChange(of: controller.isPlaying) { _, playing in
            UIApplication.shared.isIdleTimerDisabled = playing
        }
        .onDisappear {
            activeLoadTask?.cancel()
            activeLoadTask = nil
            hideControlsTask?.cancel()
            resumePillTask?.cancel()
            hudDismissTask?.cancel()
            endSpeedBoost()
            UIApplication.shared.isIdleTimerDisabled = false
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
            if !isCurrentCrypt, let url = controller.remoteShareURL {
                let safeURL = url.isFileURL ? url : PathUtils.sanitizedShareURL(url)
                ActivityShareSheet(items: [safeURL])
            }
        }
        .sheet(isPresented: $showPlaylistSheet) {
            NavigationStack {
                List(playlist.indices, id: \.self) { idx in
                    let item = playlist[idx]
                    Button {
                        showPlaylistSheet = false
                        switchTo(idx)
                    } label: {
                        HStack {
                            Image(systemName: idx == currentIndex ? "play.fill" : "film")
                                .foregroundColor(idx == currentIndex ? .cyan : .secondary)
                            Text(item.name)
                                .lineLimit(2)
                                .foregroundColor(.primary)
                            Spacer()
                            if item.size > 0 {
                                Text(Formatters.byteCount(item.size))
                                    .font(.caption2)
                                    .foregroundColor(.secondary)
                            }
                        }
                    }
                }
                .navigationTitle("播放列表（\(playlist.count)）")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("关闭") { showPlaylistSheet = false }
                    }
                }
            }
            .presentationDetents([.medium, .large])
        }
    }

    private var topBar: some View {
        HStack(spacing: 10) {
            Button {
                activeLoadTask?.cancel()
                activeLoadTask = nil
                hideControlsTask?.cancel()
                resumePillTask?.cancel()
                hudDismissTask?.cancel()
                endSpeedBoost()
                UIApplication.shared.isIdleTimerDisabled = false
                controller.teardown(saveProgress: true)
                dismiss()
            } label: {
                Image(systemName: "chevron.down")
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(.white)
                    .frame(width: 34, height: 34)
                    .adaptiveGlassCircle(tint: .white.opacity(0.14), interactive: true, clear: true)
            }
            .buttonStyle(.plain)

            VStack(alignment: .leading, spacing: 2) {
                Text(currentObject?.name ?? "视频播放")
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(.white)
                    .lineLimit(1)
                HStack(spacing: 6) {
                    Text(controller.sourceLabel.isEmpty ? "AetherEngine" : controller.sourceLabel)
                        .font(.caption2)
                        .foregroundColor(.cyan)
                    if !formatBadgeText.isEmpty {
                        Text(formatBadgeText)
                            .font(.caption2.weight(.semibold))
                            .foregroundColor(.yellow)
                    }
                }
            }

            Spacer(minLength: 8)

            if controller.isPiPAvailable {
                Button {
                    controller.togglePiP()
                    bumpControls()
                } label: {
                    Image(systemName: controller.isPiPActive ? "pip.exit" : "pip.enter")
                        .font(.subheadline)
                        .foregroundColor(.white)
                        .frame(width: 34, height: 34)
                        .adaptiveGlassCircle(tint: .white.opacity(0.14), interactive: true, clear: true)
                }
                .buttonStyle(.plain)
            }

            AirPlayButton()
                .frame(width: 34, height: 34)
                .adaptiveGlassCircle(tint: .white.opacity(0.14), interactive: true, clear: true)

            Button {
                videoGravity = (videoGravity == .fit) ? .fill : .fit
                controller.setVideoGravity(videoGravity)
                showToast(videoGravity == .fill ? "画面填充：铺满" : "画面填充：适应")
                bumpControls()
            } label: {
                Image(systemName: videoGravity == .fill ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.white)
                    .frame(width: 34, height: 34)
                    .adaptiveGlassCircle(tint: .white.opacity(0.14), interactive: true, clear: true)
            }
            .buttonStyle(.plain)

            moreMenu
        }
        .padding(.horizontal, 14)
        .padding(.top, isFullscreen ? 12 : 8)
        .padding(.bottom, 18)
        .background(
            LinearGradient(
                colors: [.black.opacity(0.75), .black.opacity(0.0)],
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea(edges: .top)
        )
    }

    private var moreMenu: some View {
        Menu {
            // Audio tracks
            if !controller.audioTracks.isEmpty {
                Menu {
                    ForEach(controller.audioTracks) { track in
                        Button {
                            controller.selectAudioTrack(track.id)
                            showToast("已切换音轨")
                        } label: {
                            HStack {
                                Text(audioTrackLabel(track))
                                if controller.activeAudioTrackIndex == track.id {
                                    Image(systemName: "checkmark")
                                }
                            }
                        }
                    }
                } label: {
                    Label("音轨（\(controller.audioTracks.count)）", systemImage: "waveform")
                }
            }

            // Subtitle tracks
            Menu {
                Button {
                    controller.selectSubtitleTrack(nil)
                    showToast("已关闭字幕")
                } label: {
                    HStack {
                        Text("关闭字幕")
                        if controller.activeSubtitleTrackIndex == nil {
                            Image(systemName: "checkmark")
                        }
                    }
                }
                ForEach(controller.subtitleTracks) { track in
                    Button {
                        controller.selectSubtitleTrack(track.id)
                        showToast("已切换字幕")
                    } label: {
                        HStack {
                            Text(subtitleTrackLabel(track))
                            if controller.activeSubtitleTrackIndex == track.id {
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                }
            } label: {
                Label("字幕（\(controller.subtitleTracks.count)）", systemImage: "captions.bubble")
            }

            // Secondary subtitle tracks (bilingual)
            if !controller.subtitleTracks.isEmpty {
                Menu {
                    Button {
                        controller.selectSecondarySubtitleTrack(nil)
                        showToast("已关闭副字幕")
                    } label: {
                        HStack {
                            Text("关闭副字幕")
                            if controller.activeSecondarySubtitleTrackIndex == nil {
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                    ForEach(controller.subtitleTracks) { track in
                        Button {
                            controller.selectSecondarySubtitleTrack(track.id)
                            showToast("已切换副字幕")
                        } label: {
                            HStack {
                                Text(subtitleTrackLabel(track))
                                if controller.activeSecondarySubtitleTrackIndex == track.id {
                                    Image(systemName: "checkmark")
                                }
                            }
                        }
                    }
                } label: {
                    Label("副字幕（双语）", systemImage: "captions.bubble.fill")
                }
            }

            // Subtitle delay fine-tuning
            Menu {
                ForEach([-2.0, -1.0, -0.5, -0.25, 0.0, 0.25, 0.5, 1.0, 2.0], id: \.self) { offset in
                    Button {
                        controller.setSubtitleDelay(offset)
                        showToast(offset == 0 ? "字幕延迟已重置" : String(format: "字幕延迟 %+.2gs", offset))
                    } label: {
                        HStack {
                            Text(offset == 0 ? "默认 (0s)" : String(format: "%+.2gs", offset))
                            if abs(controller.subtitleDelaySeconds - offset) < 0.01 {
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                }
            } label: {
                Label(String(format: "字幕延迟（%+.2gs）", controller.subtitleDelaySeconds), systemImage: "clock.arrow.2.circlepath")
            }

            // Audio shaping (Dialogue lift / Night mode)
            Menu {
                ForEach(AetherAudioPreset.allCases) { preset in
                    Button {
                        controller.setAudioPreset(preset)
                        showToast("音效：\(preset.displayName)")
                    } label: {
                        HStack {
                            Text(preset.displayName)
                            if controller.audioPreset == preset {
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                }
            } label: {
                Label("音频增强（\(controller.audioPreset.displayName)）", systemImage: "speaker.wave.2.bubble.left")
            }

            // Chapters
            if !controller.chapters.isEmpty {
                Menu {
                    ForEach(controller.chapters) { chapter in
                        Button {
                            controller.selectChapter(chapter.id)
                            showToast("跳转：\(chapter.name.isEmpty ? "章节 \(chapter.id + 1)" : chapter.name)")
                        } label: {
                            Text("\(Formatters.duration(chapter.startSeconds)) · \(chapter.name.isEmpty ? "章节 \(chapter.id + 1)" : chapter.name)")
                        }
                    }
                } label: {
                    Label("章节（\(controller.chapters.count)）", systemImage: "bookmark.fill")
                }
            }

            Button {
                withAnimation(.easeInOut(duration: 0.18)) { showDiagnostics.toggle() }
            } label: {
                Label(showDiagnostics ? "隐藏播放信息" : "显示播放信息", systemImage: "info.circle")
            }

            // Speed menu
            Menu {
                ForEach([Float(0.5), 0.75, 1.0, 1.25, 1.5, 2.0], id: \.self) { rate in
                    Button {
                        controller.setRate(rate)
                        showToast("倍速 \(String(format: "%.2g", rate))×")
                    } label: {
                        HStack {
                            Text("\(String(format: "%.2g", rate))×")
                            if abs(controller.playbackRate - rate) < 0.01 {
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                }
            } label: {
                Label("倍速（\(String(format: "%.2g", controller.playbackRate))×）", systemImage: "speedometer")
            }

            if playlist.count > 1 {
                Button {
                    showPlaylistSheet = true
                } label: {
                    Label("播放列表（\(playlist.count)）", systemImage: "list.bullet")
                }
            }

            Divider()

            Button {
                activeLoadTask?.cancel()
                endSpeedBoost()
                controller.teardown(saveProgress: true)
                onSwitchToAVPlayer()
            } label: {
                Label("切换为系统 AVPlayer", systemImage: "arrow.triangle.2.circlepath")
            }

            if let obj = currentObject {
                Button {
                    let added = appState.toggleFavorite(server: server, path: currentPath, object: obj)
                    showToast(added ? "已加入收藏" : "已取消收藏")
                } label: {
                    Label(isFav ? "取消收藏" : "收藏", systemImage: isFav ? "star.slash" : "star")
                }
            }

            if isCurrentCrypt {
                if let obj = currentObject,
                   OfflineManager.shared.localURL(serverID: server.id, path: currentPath) == nil,
                   let ctx = appState.cryptContext(for: server, path: currentPath) {
                    Button {
                        OfflineManager.shared.enqueueCryptDirect(server: server, path: currentPath, object: obj, cryptContext: ctx)
                        showToast("已加入后台直连解密下载")
                    } label: {
                        Label("下载离线缓存", systemImage: "arrow.down.circle")
                    }
                }
            } else if let shareURL = controller.remoteShareURL {
                Button {
                    let hadPassword = !shareURL.isFileURL && PathUtils.containsArchivePassword(shareURL)
                    let safeURL = shareURL.isFileURL ? shareURL : PathUtils.sanitizedShareURL(shareURL)
                    UIPasteboard.general.string = safeURL.absoluteString
                    showToast(hadPassword ? "已复制直链（已移除压缩包密码参数）" : "已复制直链")
                } label: {
                    Label("复制直链", systemImage: "doc.on.doc")
                }
                Button {
                    showShareSheet = true
                } label: {
                    Label("分享链接", systemImage: "square.and.arrow.up")
                }
                if let obj = currentObject, !shareURL.isFileURL {
                    Button {
                        OfflineManager.shared.enqueue(server: server, path: currentPath, object: obj, remoteURL: shareURL, token: appState.token(for: server))
                        showToast("已加入后台离线下载")
                    } label: {
                        Label("下载离线缓存", systemImage: "arrow.down.circle")
                    }
                }
                if !shareURL.isFileURL, shareURL.host != "127.0.0.1", shareURL.host != "localhost", shareURL.host != "::1" {
                    Menu {
                        ForEach(ExternalPlayerApp.allCases.filter { $0 != .system }) { playerApp in
                            Button(playerApp.displayName) {
                                let safeURL = PathUtils.sanitizedShareURL(shareURL)
                                if !ExternalPlayerLauncher.open(playerApp, streamURL: safeURL) {
                                    showToast("未安装 \(playerApp.displayName) 或无法打开")
                                }
                            }
                        }
                    } label: {
                        Label("用外部播放器打开", systemImage: "arrow.up.forward.app")
                    }
                }
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.subheadline.weight(.semibold))
                .foregroundColor(.white)
                .frame(width: 34, height: 34)
                .adaptiveGlassCircle(tint: .white.opacity(0.14), interactive: true, clear: true)
        }
    }

    private func audioTrackLabel(_ track: TrackInfo) -> String {
        var parts: [String] = []
        if !track.name.isEmpty { parts.append(track.name) }
        if let lang = track.language, !lang.isEmpty { parts.append(lang.uppercased()) }
        if !track.codec.isEmpty { parts.append(track.codec.uppercased()) }
        if track.isAtmos {
            parts.append("Atmos")
        } else if track.channels > 0 {
            parts.append("\(track.channels)ch")
        }
        return parts.isEmpty ? "音轨 #\(track.id)" : parts.joined(separator: " · ")
    }

    private func subtitleTrackLabel(_ track: TrackInfo) -> String {
        var parts: [String] = []
        if !track.name.isEmpty { parts.append(track.name) }
        if let lang = track.language, !lang.isEmpty { parts.append(lang.uppercased()) }
        if track.isExternal { parts.append("外挂") }
        if !track.codec.isEmpty { parts.append(track.codec.uppercased()) }
        return parts.isEmpty ? "字幕 #\(track.id)" : parts.joined(separator: " · ")
    }

    private func switchTo(_ index: Int) {
        guard playlist.indices.contains(index) else { return }
        endSpeedBoost()
        currentIndex = index
        let stayInEngine = onIndexChange?(index) ?? true
        guard stayInEngine else {
            activeLoadTask?.cancel()
            activeLoadTask = nil
            controller.teardown(saveProgress: true)
            return
        }
        bumpControls()
        activeLoadTask?.cancel()
        activeLoadTask = Task { await loadCurrent() }
    }

    private func loadCurrent() async {
        guard let obj = currentObject else { return }
        await controller.load(server: server, directoryPath: directoryPath, object: obj)
    }

    private func toggleFullscreen() {
        let next = !isFullscreen
        isFullscreen = next
        OrientationHelper.request(landscape: next, allowAutoRotateAfter: true)
        bumpControls()
    }

    private func bumpControls() {
        withAnimation(.easeInOut(duration: 0.2)) { showControls = true }
        scheduleHideControls()
    }

    private func scheduleHideControls() {
        hideControlsTask?.cancel()
        hideControlsTask = Task {
            try? await Task.sleep(nanoseconds: 4_500_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                if controller.isPlaying && controller.errorMessage == nil {
                    withAnimation(.easeInOut(duration: 0.25)) {
                        showControls = false
                    }
                }
            }
        }
    }

    private func handleDragChanged(_ value: DragGesture.Value, size: CGSize, currentTime: Double) {
        let dx = value.translation.width
        let dy = value.translation.height
        if dragAxis == .undecided {
            if abs(dx) > abs(dy) {
                guard controller.duration > 0 else { return }
                dragAxis = .seek
                dragStartValue = currentTime
                dragSeekTarget = currentTime
            } else if value.startLocation.x < size.width * 0.5 {
                dragAxis = .brightness
                dragStartValue = Double(ScreenBrightnessHelper.current)
            } else {
                dragAxis = .volume
                dragStartValue = Double(SystemVolumeController.shared.currentVolume)
            }
        }
        switch dragAxis {
        case .brightness:
            let delta = Double(-dy / max(180, size.height * 0.65))
            let next = min(1.0, max(0.0, dragStartValue + delta))
            ScreenBrightnessHelper.set(CGFloat(next))
            showHUD(.brightness(Float(next)), autoDismiss: false)
        case .volume:
            let delta = Double(-dy / max(180, size.height * 0.65))
            let next = min(1.0, max(0.0, dragStartValue + delta))
            SystemVolumeController.shared.currentVolume = Float(next)
            showHUD(.volume(Float(next)), autoDismiss: false)
        case .seek:
            let span = min(180.0, max(60.0, controller.duration * 0.35))
            let delta = Double(dx / max(220, size.width * 0.85)) * span
            let target = max(0, min(controller.duration, dragStartValue + delta))
            dragSeekTarget = target
            showHUD(.seek(target: target, delta: target - dragStartValue), autoDismiss: false)
        case .undecided:
            break
        }
    }

    private func handleDragEnded() {
        let axis = dragAxis
        dragAxis = .undecided
        if axis == .seek {
            controller.seek(to: dragSeekTarget)
        }
        if axis != .undecided {
            scheduleHUDDismiss()
        }
    }

    private func endSpeedBoost() {
        guard isSpeedBoosting else { return }
        isSpeedBoosting = false
        controller.setRate(savedRateBeforeBoost)
        scheduleHUDDismiss(delay: 0.25)
    }

    private func showHUD(_ value: AetherGestureHUD, autoDismiss: Bool) {
        hudDismissTask?.cancel()
        withAnimation(.easeInOut(duration: 0.1)) {
            gestureHUD = value
        }
        if autoDismiss { scheduleHUDDismiss() }
    }

    private func scheduleHUDDismiss(delay: Double = 0.85) {
        hudDismissTask?.cancel()
        hudDismissTask = Task {
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            guard !Task.isCancelled else { return }
            await MainActor.run {
                withAnimation(.easeOut(duration: 0.18)) {
                    gestureHUD = nil
                }
            }
        }
    }

    @ViewBuilder
    private func gestureHUDView(_ hud: AetherGestureHUD) -> some View {
        switch hud {
        case .brightness(let val):
            HStack(spacing: 8) {
                Image(systemName: "sun.max.fill").foregroundColor(.yellow)
                ProgressView(value: Double(val)).frame(width: 90).tint(.yellow)
                Text("\(Int(val * 100))%").font(.caption.monospacedDigit()).foregroundColor(.white)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .adaptiveGlassCapsule(tint: .black.opacity(0.45), clear: true)
        case .volume(let val):
            HStack(spacing: 8) {
                Image(systemName: val <= 0.01 ? "speaker.slash.fill" : "speaker.wave.2.fill").foregroundColor(.cyan)
                ProgressView(value: Double(val)).frame(width: 90).tint(.cyan)
                Text("\(Int(val * 100))%").font(.caption.monospacedDigit()).foregroundColor(.white)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .adaptiveGlassCapsule(tint: .black.opacity(0.45), clear: true)
        case .seek(let target, let delta):
            VStack(spacing: 4) {
                Text(Formatters.duration(target))
                    .font(.headline.monospacedDigit())
                    .foregroundColor(.white)
                Text(String(format: "%+.0f 秒", delta))
                    .font(.caption.weight(.medium))
                    .foregroundColor(.cyan)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 10)
            .adaptiveGlassRect(cornerRadius: 16, tint: .black.opacity(0.5), clear: true)
        case .speedBoost:
            VStack {
                HStack(spacing: 6) {
                    Image(systemName: "forward.fill").foregroundColor(.cyan)
                    Text("2× 倍速播放中").font(.caption.weight(.semibold)).foregroundColor(.white)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 7)
                .adaptiveGlassCapsule(tint: .black.opacity(0.5), clear: true)
                .padding(.top, isFullscreen ? 54 : 62)
                Spacer()
            }
        }
    }

    private var diagnosticsOverlay: some View {
        VStack {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text("播放信息").font(.caption.bold()).foregroundColor(.cyan)
                    Text("来源：\(controller.sourceLabel)").font(.caption2.monospaced()).foregroundColor(.white)
                    Text("路径：\(String(describing: controller.videoRoute)) · 编码：\(controller.videoCodecName.isEmpty ? "-" : controller.videoCodecName)").font(.caption2.monospaced()).foregroundColor(.white)
                    Text("动态范围：\(String(describing: controller.videoFormat)) · 音效：\(controller.audioPreset.displayName)").font(.caption2.monospaced()).foregroundColor(.white)
                    Text(String(format: "倍速：%.2g× · 字幕延迟：%+.2gs · 章节：%d", controller.playbackRate, controller.subtitleDelaySeconds, controller.chapters.count)).font(.caption2.monospaced()).foregroundColor(.white)
                }
                .padding(12)
                .adaptiveGlassRect(cornerRadius: 14, tint: .black.opacity(0.58), clear: true)
                Spacer()
            }
            .padding(.leading, 16)
            .padding(.top, isFullscreen ? 58 : 66)
            Spacer()
        }
        .onTapGesture {
            withAnimation { showDiagnostics = false }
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

private struct AetherTransportBar: View {
    @ObservedObject var clock: PlaybackClock
    @ObservedObject var controller: AetherPlayerController
    let hasPrev: Bool
    let hasNext: Bool
    let isFullscreen: Bool
    let onPrev: () -> Void
    let onNext: () -> Void
    let onToggleFullscreen: () -> Void
    let onLock: () -> Void
    let onInteract: () -> Void

    @State private var isScrubbing: Bool = false
    @State private var hasSliderValueChanged: Bool = false
    @State private var scrubValue: Double = 0
    @State private var scrubPreview: UIImage?
    @State private var scrubTask: Task<Void, Never>?
    @State private var lastPreviewTime: Double = -999

    private var displayedTime: Double {
        isScrubbing ? scrubValue : clock.currentTime
    }

    var body: some View {
        VStack(spacing: 10) {
            if isScrubbing {
                VStack(spacing: 4) {
                    if let scrubPreview {
                        Image(uiImage: scrubPreview)
                            .resizable()
                            .aspectRatio(contentMode: .fit)
                            .frame(maxWidth: 160, maxHeight: 90)
                            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(.white.opacity(0.35), lineWidth: 0.7))
                    }
                    Text(Formatters.duration(scrubValue))
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundColor(.white)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 3)
                        .background(Color.black.opacity(0.6), in: Capsule())
                }
                .transition(.opacity)
            }

            HStack(spacing: 10) {
                Text(Formatters.duration(displayedTime))
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(.white.opacity(0.9))
                    .frame(minWidth: 42, alignment: .leading)

                ZStack {
                    Slider(
                        value: Binding(
                            get: { controller.duration > 0 ? min(controller.duration, displayedTime) : 0 },
                            set: { newVal in
                                scrubValue = newVal
                                hasSliderValueChanged = true
                                if !isScrubbing {
                                    isScrubbing = true
                                }
                                scheduleScrubPreview(at: newVal)
                                onInteract()
                            }
                        ),
                        in: 0...max(controller.duration, 1),
                        onEditingChanged: { editing in
                            if editing {
                                if !isScrubbing && !hasSliderValueChanged {
                                    scrubValue = controller.duration > 0 ? min(controller.duration, clock.currentTime) : 0
                                }
                                isScrubbing = true
                                scheduleScrubPreview(at: scrubValue)
                            } else {
                                let wasScrubbing = isScrubbing || hasSliderValueChanged
                                let target = scrubValue
                                isScrubbing = false
                                hasSliderValueChanged = false
                                scrubTask?.cancel()
                                scrubTask = nil
                                scrubPreview = nil
                                lastPreviewTime = -999
                                if wasScrubbing {
                                    controller.seek(to: target)
                                }
                            }
                            onInteract()
                        }
                    )
                    .tint(.cyan)
                    .disabled(controller.duration <= 0)

                    // Chapter tick marks along slider track.
                    if controller.duration > 0 && !controller.chapters.isEmpty {
                        GeometryReader { g in
                            ForEach(controller.chapters) { ch in
                                let ratio = max(0, min(1, ch.startSeconds / controller.duration))
                                if ratio > 0.01 && ratio < 0.99 {
                                    Capsule()
                                        .fill(Color.yellow.opacity(0.85))
                                        .frame(width: 2, height: 8)
                                        .position(x: g.size.width * ratio, y: g.size.height * 0.5)
                                }
                            }
                        }
                        .allowsHitTesting(false)
                    }
                }
                .frame(height: 28)

                Text(Formatters.duration(controller.duration))
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(.white.opacity(0.75))
                    .frame(minWidth: 42, alignment: .trailing)
            }

            HStack(spacing: 22) {
                Button(action: onPrev) {
                    Image(systemName: "backward.end.fill")
                        .font(.title3)
                        .foregroundColor(hasPrev ? .white : .white.opacity(0.35))
                }
                .disabled(!hasPrev)

                Button {
                    controller.seek(by: -10)
                    onInteract()
                } label: {
                    Image(systemName: "gobackward.10")
                        .font(.title3)
                        .foregroundColor(.white)
                }

                Button {
                    controller.togglePlayPause()
                    onInteract()
                } label: {
                    Image(systemName: controller.isPlaying ? "pause.fill" : "play.fill")
                        .font(.title2.weight(.semibold))
                        .foregroundColor(.white)
                        .frame(width: 48, height: 48)
                        .adaptiveGlassCircle(tint: .white.opacity(0.18), interactive: true, clear: true)
                }
                .buttonStyle(.plain)

                Button {
                    controller.seek(by: 10)
                    onInteract()
                } label: {
                    Image(systemName: "goforward.10")
                        .font(.title3)
                        .foregroundColor(.white)
                }

                Button(action: onNext) {
                    Image(systemName: "forward.end.fill")
                        .font(.title3)
                        .foregroundColor(hasNext ? .white : .white.opacity(0.35))
                }
                .disabled(!hasNext)

                Spacer()

                Button(action: onLock) {
                    Image(systemName: "lock.open")
                        .font(.subheadline)
                        .foregroundColor(.white)
                        .frame(width: 34, height: 34)
                        .adaptiveGlassCircle(tint: .white.opacity(0.14), interactive: true, clear: true)
                }
                .buttonStyle(.plain)

                Button(action: onToggleFullscreen) {
                    Image(systemName: isFullscreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.white)
                        .frame(width: 34, height: 34)
                        .adaptiveGlassCircle(tint: .white.opacity(0.14), interactive: true, clear: true)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 20)
        .padding(.bottom, isFullscreen ? 18 : 26)
        .background(
            LinearGradient(
                colors: [.black.opacity(0.0), .black.opacity(0.8)],
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea(edges: .bottom)
        )
        .onDisappear {
            scrubTask?.cancel()
            scrubTask = nil
        }
    }

    private func scheduleScrubPreview(at target: Double) {
        guard abs(target - lastPreviewTime) >= 1.5 else { return }
        scrubTask?.cancel()
        scrubTask = Task {
            try? await Task.sleep(nanoseconds: 180_000_000)
            guard !Task.isCancelled else { return }
            lastPreviewTime = target
            let img = await controller.fetchScrubThumbnail(at: target)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                if let img { scrubPreview = img }
            }
        }
    }
}

private struct AetherSubtitleOverlay: View {
    @ObservedObject var clock: PlaybackClock
    let primaryCues: [SubtitleCue]
    let secondaryCues: [SubtitleCue]
    let fontScale: Double

    private func active(in list: [SubtitleCue]) -> [SubtitleCue] {
        guard !list.isEmpty else { return [] }
        let t = clock.sourceTime
        return list.filter { t >= $0.startTime && t <= $0.endTime }
    }

    private func isTextCue(_ cue: SubtitleCue) -> Bool {
        switch cue.body {
        case .text, .richText:
            return true
        case .image:
            return false
        }
    }

    var body: some View {
        let primary = active(in: primaryCues)
        let secondary = active(in: secondaryCues)
        if primary.isEmpty && secondary.isEmpty {
            EmptyView()
        } else {
            let primaryImages = primary.filter { !isTextCue($0) }
            let secondaryImages = secondary.filter { !isTextCue($0) }
            let primaryTexts = primary.filter { isTextCue($0) }
            let secondaryTexts = secondary.filter { isTextCue($0) }

            GeometryReader { geo in
                ZStack {
                    ForEach(primaryImages) { cue in
                        imageCueView(cue, geo: geo)
                    }
                    ForEach(secondaryImages) { cue in
                        imageCueView(cue, geo: geo)
                    }
                    if !secondaryTexts.isEmpty || !primaryTexts.isEmpty {
                        VStack(spacing: 6) {
                            Spacer(minLength: 0)
                            ForEach(secondaryTexts) { cue in
                                textCueView(cue, isSecondary: true)
                            }
                            ForEach(primaryTexts) { cue in
                                textCueView(cue, isSecondary: false)
                            }
                        }
                        .padding(.horizontal, 24)
                        .padding(.bottom, 56)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }

    @ViewBuilder
    private func textCueView(_ cue: SubtitleCue, isSecondary: Bool) -> some View {
        let baseSize = (isSecondary ? 14.5 : 18.0) * fontScale
        switch cue.body {
        case .text(let str):
            Text(str)
                .font(.system(size: baseSize, weight: isSecondary ? .medium : .semibold))
                .foregroundColor(isSecondary ? .yellow.opacity(0.95) : .white)
                .multilineTextAlignment(.center)
                .shadow(color: .black.opacity(0.9), radius: 2, x: 0, y: 1)
                .padding(.horizontal, 12)
                .padding(.vertical, 5)
                .background(Color.black.opacity(0.45), in: RoundedRectangle(cornerRadius: 8))
        case .richText(let runs):
            runsText(runs, isSecondary: isSecondary)
                .font(.system(size: baseSize, weight: isSecondary ? .medium : .semibold))
                .multilineTextAlignment(.center)
                .shadow(color: .black.opacity(0.9), radius: 2, x: 0, y: 1)
                .padding(.horizontal, 12)
                .padding(.vertical, 5)
                .background(Color.black.opacity(0.45), in: RoundedRectangle(cornerRadius: 8))
        case .image:
            EmptyView()
        }
    }

    @ViewBuilder
    private func imageCueView(_ cue: SubtitleCue, geo: GeometryProxy) -> some View {
        if case .image(let subImg) = cue.body {
            let pos = subImg.position
            let w = max(1, pos.width * geo.size.width)
            let h = max(1, pos.height * geo.size.height)
            let x = (pos.origin.x + pos.width * 0.5) * geo.size.width
            let y = (pos.origin.y + pos.height * 0.5) * geo.size.height
            Image(decorative: subImg.cgImage, scale: 1.0)
                .resizable()
                .frame(width: w, height: h)
                .position(x: x, y: y)
        }
    }

    private func runsText(_ runs: [SubtitleTextRun], isSecondary: Bool) -> Text {
        runs.reduce(Text("")) { acc, run in
            var seg = Text(run.text)
            if let c = run.color {
                seg = seg.foregroundColor(Color(red: Double(c.r) / 255.0, green: Double(c.g) / 255.0, blue: Double(c.b) / 255.0))
            } else {
                seg = seg.foregroundColor(isSecondary ? .yellow.opacity(0.95) : .white)
            }
            if run.isBold { seg = seg.bold() }
            if run.isItalic { seg = seg.italic() }
            if run.isUnderlined { seg = seg.underline() }
            if run.isStruckThrough { seg = seg.strikethrough() }
            return acc + seg
        }
    }
}
