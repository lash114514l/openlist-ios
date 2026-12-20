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
    @Published var sourceLabel: String = ""
    @Published var remoteShareURL: URL?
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
    private var loadGeneration: Int = 0
    private var lastSavedAt: Date = .distantPast
    private var cancellables: Set<AnyCancellable> = []
    private var pipController: AVPictureInPictureController?
    private let pipDelegate = AetherPiPDelegateProxy()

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
                    self.saveProgress(force: true, markCompleted: true)
                    self.onVideoEnded?()
                case .error(let msg):
                    self.isLoading = false
                    self.isPlaying = false
                    self.errorMessage = msg
                    AppLogger.shared.error("Aether", "Playback error path=\(self.currentPath): \(msg)")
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

        saveProgress(force: true)
        engine.stop()
        releaseCryptSession()

        let itemPath = PathUtils.join(directory: directoryPath, name: object.wireName)
        currentServer = server
        currentPath = itemPath
        currentObject = object
        isLoading = true
        hasFirstFrame = false
        isBuffering = false
        errorMessage = nil
        resumedFromSeconds = nil
        sourceLabel = ""
        remoteShareURL = nil
        subtitleCues = []
        relatedFiles = []
        duration = 0

        let autoResume = appState?.autoResumePlayback ?? true
        let savedPos = (autoResume && !forceRestart) ? (appState?.playbackProgress(serverID: server.id, path: itemPath)?.positionSeconds ?? 0) : 0
        let startPosition: Double? = savedPos >= 5 ? savedPos : nil

        // 1. Offline file takes priority (zero network).
        if let localURL = OfflineManager.shared.localURL(serverID: server.id, path: itemPath) {
            sourceLabel = "离线本地"
            AppLogger.shared.info("Aether", "Start offline playback path=\(itemPath)")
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

        let token = appState?.token(for: server)
        let folderPassword = appState?.folderPassword(serverID: server.id, path: directoryPath) ?? ""
        let api = OpenListAPI(baseURL: baseURL, token: token)

        // Fetch file info (includes rawURL, provider, and sibling related subtitles).
        var info: FsGetResponse?
        do {
            info = try await api.getFile(path: itemPath, password: folderPassword)
        } catch {
            AppLogger.shared.warn("Aether", "getFile failed path=\(itemPath): \(error.localizedDescription)")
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
            let matched = siblings.filter {
                let subBase = ($0.name as NSString).deletingPathExtension.lowercased()
                return subBase == baseName || subBase.hasPrefix(baseName + ".")
            }
            for sub in matched.prefix(4) {
                let subPath = PathUtils.join(directory: directoryPath, name: sub.wireName)
                if let subURL = PathUtils.directDownloadURL(base: baseURL, path: subPath, sign: sub.sign.isEmpty ? nil : sub.sign) {
                    var subHeaders: [String: String]? = nil
                    if let token, !token.isEmpty, PathUtils.isSameOrigin(subURL, baseURL) {
                        subHeaders = ["Authorization": token]
                    }
                    externalSubs.append(ExternalSubtitleTrack(
                        url: subURL,
                        name: sub.name,
                        language: Self.inferSubtitleLanguage(from: sub.name),
                        httpHeaders: subHeaders
                    ))
                }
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

        // 2. Prefer direct zero-loopback rclone Crypt IOReader (zero VPS video traffic!).
        if let ctx = appState?.cryptContext(for: server, path: itemPath),
           let encEngine = await Task.detached(priority: .userInitiated, operation: {
               RcloneCryptEngine.engine(for: ctx.profile, password: ctx.password, salt: ctx.salt)
           }).value,
           let encPath = encEngine.resolveEncryptedRemotePath(forPath: itemPath) {
            do {
                let session = CryptFileSession(
                    id: UUID().uuidString,
                    displayName: enriched.name,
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
                activeCryptSession = session
                sourceLabel = "Crypt IOReader 直连"
                let reader = CryptIOReader(session: session, plaintextSize: meta.plaintextSize)
                let opts = LoadOptions(
                    prepareNativeSubtitles: true,
                    recognizesBitmapSubtitleText: true,
                    preferredAudioLanguages: ["zh", "chi", "zho", "en"],
                    preferredSubtitleLanguages: (appState?.autoLoadSubtitles ?? true) ? ["zh", "chi", "zho", "en"] : [],
                    externalSubtitles: externalSubs
                )
                AppLogger.shared.info("Aether", "Start Crypt IOReader playback path=\(itemPath) ptSize=\(meta.plaintextSize)")
                _ = try await engine.load(source: .custom(reader, formatHint: nil), startPosition: startPosition, options: opts)
                guard gen == loadGeneration, !Task.isCancelled else { return }
                resumedFromSeconds = startPosition
                engine.setRate(playbackRate)
                refreshPiPController()
                return
            } catch is CancellationError {
                return
            } catch {
                releaseCryptSession()
                AppLogger.shared.warn("Aether", "Crypt IOReader failed, falling back to remote URL: \(error.localizedDescription)")
            }
        }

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
        let opts = LoadOptions(
            httpHeaders: headers,
            prepareNativeSubtitles: true,
            recognizesBitmapSubtitleText: true,
            preferredAudioLanguages: ["zh", "chi", "zho", "en"],
            preferredSubtitleLanguages: (appState?.autoLoadSubtitles ?? true) ? ["zh", "chi", "zho", "en"] : [],
            externalSubtitles: externalSubs
        )
        AppLogger.shared.info("Aether", "Start URL playback path=\(itemPath) url=\(AppLogger.safeURLString(url))")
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
            AppLogger.shared.error("Aether", "URL load failed path=\(itemPath): \(error.localizedDescription)")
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
            pipController = nil
            isPiPAvailable = false
            return
        }
        if let sw = engine.softwarePiPSource {
            let ctrl = sw.makePictureInPictureController()
            ctrl?.delegate = pipDelegate
            pipController = ctrl
            isPiPAvailable = (ctrl != nil)
        } else if let layer = engine.nativePlayerLayer {
            let ctrl = AVPictureInPictureController(playerLayer: layer)
            ctrl?.delegate = pipDelegate
            pipController = ctrl
            isPiPAvailable = (ctrl != nil)
        } else {
            pipController = nil
            isPiPAvailable = false
        }
    }

    func saveProgress(force: Bool, markCompleted: Bool = false) {
        guard let appState, let server = currentServer, let obj = currentObject, !currentPath.isEmpty else { return }
        if !force && Date().timeIntervalSince(lastSavedAt) < 4.5 { return }
        lastSavedAt = Date()
        let dur = duration > 0 ? duration : 0
        let pos = markCompleted ? 0 : (engine?.clock.currentTime ?? 0)
        appState.recordHistory(server: server, path: currentPath, object: obj, positionSeconds: pos, durationSeconds: dur)
    }

    func teardown(saveProgress: Bool) {
        if saveProgress {
            self.saveProgress(force: true)
        }
        loadGeneration += 1
        pipController?.stopPictureInPicture()
        pipController = nil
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
        let lower = filename.lowercased()
        if lower.contains("chs") || lower.contains("sc.") || lower.contains(".zh") || lower.contains("chi") || lower.contains("简体") || lower.contains("中") {
            return "zh"
        }
        if lower.contains("cht") || lower.contains("tc.") || lower.contains("繁体") {
            return "zh-Hant"
        }
        if lower.contains(".en") || lower.contains("eng") {
            return "en"
        }
        if lower.contains(".jp") || lower.contains("jpn") {
            return "ja"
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
    let onSwitchToAVPlayer: () -> Void

    @StateObject private var controller = AetherPlayerController()
    @State private var currentIndex: Int = 0
    @State private var showControls: Bool = true
    @State private var hideControlsTask: Task<Void, Never>?
    @State private var isFullscreen: Bool = false
    @State private var videoGravity: VideoGravityMode = .fit
    @State private var showResumePill: Bool = false
    @State private var resumePillTask: Task<Void, Never>?
    @State private var showShareSheet: Bool = false
    @State private var showPlaylistSheet: Bool = false
    @State private var toastMessage: String?

    init(
        server: ServerConfig,
        directoryPath: String,
        playlist: [OpenListObject],
        startIndex: Int,
        onSwitchToAVPlayer: @escaping () -> Void
    ) {
        self.server = server
        self.directoryPath = directoryPath
        self.playlist = playlist
        self.startIndex = startIndex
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
                        .contentShape(Rectangle())
                        .onTapGesture(count: 2) {
                            controller.togglePlayPause()
                            bumpControls()
                        }
                        .onTapGesture(count: 1) {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                showControls.toggle()
                            }
                            if showControls { scheduleHideControls() }
                        }

                    AetherSubtitleOverlay(
                        clock: engine.clock,
                        cues: controller.subtitleCues,
                        fontScale: appState.subtitleFontScale
                    )
                    .allowsHitTesting(false)
                    .ignoresSafeArea()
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
                                Task { await loadCurrent() }
                            }
                            .buttonStyle(.borderedProminent)
                            Button("切回 AVPlayer") {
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
                                onInteract: { scheduleHideControls() }
                            )
                        }
                    }
                    .transition(.opacity)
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
            AppLogger.shared.info("Aether", "Appear dir=\(directoryPath) count=\(playlist.count) startIndex=\(startIndex) name=\(currentObject?.name ?? "nil")")
            OrientationHelper.unlockAll()
            controller.configure(appState: appState)
            controller.onVideoEnded = {
                if appState.autoPlayNext, currentIndex < playlist.count - 1 {
                    switchTo(currentIndex + 1)
                }
            }
            scheduleHideControls()
            Task { await loadCurrent() }
        }
        .onDisappear {
            hideControlsTask?.cancel()
            resumePillTask?.cancel()
            OrientationHelper.request(landscape: false, allowAutoRotateAfter: false)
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
            if let url = controller.remoteShareURL {
                ActivityShareSheet(items: [url])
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
                hideControlsTask?.cancel()
                resumePillTask?.cancel()
                OrientationHelper.request(landscape: false, allowAutoRotateAfter: false)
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

            if let shareURL = controller.remoteShareURL {
                Button {
                    UIPasteboard.general.string = shareURL.absoluteString
                    showToast("已复制直链")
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
                        if let ctx = appState.cryptContext(for: server, path: currentPath) {
                            OfflineManager.shared.enqueueCryptDirect(server: server, path: currentPath, object: obj, cryptContext: ctx)
                            showToast("已加入后台直连解密下载")
                        } else {
                            OfflineManager.shared.enqueue(server: server, path: currentPath, object: obj, remoteURL: shareURL, token: appState.token(for: server))
                            showToast("已加入后台离线下载")
                        }
                    } label: {
                        Label("下载离线缓存", systemImage: "arrow.down.circle")
                    }
                }
                Menu {
                    ForEach(ExternalPlayerApp.allCases.filter { $0 != .system }) { playerApp in
                        Button(playerApp.displayName) {
                            _ = ExternalPlayerLauncher.open(playerApp, streamURL: shareURL)
                        }
                    }
                } label: {
                    Label("用外部播放器打开", systemImage: "arrow.up.forward.app")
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
        currentIndex = index
        bumpControls()
        Task { await loadCurrent() }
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
    let onInteract: () -> Void

    @State private var isScrubbing: Bool = false
    @State private var scrubValue: Double = 0

    private var displayedTime: Double {
        isScrubbing ? scrubValue : clock.currentTime
    }

    var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                Text(Formatters.duration(displayedTime))
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(.white.opacity(0.9))
                    .frame(minWidth: 42, alignment: .leading)

                Slider(
                    value: Binding(
                        get: { controller.duration > 0 ? min(controller.duration, displayedTime) : 0 },
                        set: { newVal in
                            scrubValue = newVal
                            onInteract()
                        }
                    ),
                    in: 0...max(controller.duration, 1),
                    onEditingChanged: { editing in
                        isScrubbing = editing
                        if !editing {
                            controller.seek(to: scrubValue)
                        }
                        onInteract()
                    }
                )
                .tint(.cyan)
                .disabled(controller.duration <= 0)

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
    }
}

private struct AetherSubtitleOverlay: View {
    @ObservedObject var clock: PlaybackClock
    let cues: [SubtitleCue]
    let fontScale: Double

    private var activeCues: [SubtitleCue] {
        guard !cues.isEmpty else { return [] }
        let t = clock.sourceTime
        return cues.filter { t >= $0.startTime && t <= $0.endTime }
    }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                ForEach(activeCues) { cue in
                    switch cue.body {
                    case .text(let str):
                        VStack {
                            Spacer()
                            Text(str)
                                .font(.system(size: 18 * fontScale, weight: .semibold))
                                .foregroundColor(.white)
                                .multilineTextAlignment(.center)
                                .shadow(color: .black.opacity(0.9), radius: 2, x: 0, y: 1)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 5)
                                .background(Color.black.opacity(0.45), in: RoundedRectangle(cornerRadius: 8))
                                .padding(.horizontal, 24)
                                .padding(.bottom, 56)
                        }
                    case .richText(let runs):
                        VStack {
                            Spacer()
                            runsText(runs)
                                .font(.system(size: 18 * fontScale, weight: .semibold))
                                .multilineTextAlignment(.center)
                                .shadow(color: .black.opacity(0.9), radius: 2, x: 0, y: 1)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 5)
                                .background(Color.black.opacity(0.45), in: RoundedRectangle(cornerRadius: 8))
                                .padding(.horizontal, 24)
                                .padding(.bottom, 56)
                        }
                    case .image(let subImg):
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
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func runsText(_ runs: [SubtitleTextRun]) -> Text {
        runs.reduce(Text("")) { acc, run in
            var seg = Text(run.text)
            if let c = run.color {
                seg = seg.foregroundColor(Color(red: Double(c.r) / 255.0, green: Double(c.g) / 255.0, blue: Double(c.b) / 255.0))
            } else {
                seg = seg.foregroundColor(.white)
            }
            if run.isBold { seg = seg.bold() }
            if run.isItalic { seg = seg.italic() }
            if run.isUnderlined { seg = seg.underline() }
            if run.isStruckThrough { seg = seg.strikethrough() }
            return acc + seg
        }
    }
}
