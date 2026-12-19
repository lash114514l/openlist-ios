import SwiftUI
import UIKit
import AVKit
import AVFoundation

@MainActor
private final class VideoPlayerController: ObservableObject {
    @Published var player: AVPlayer?
    @Published var isLoading: Bool = true
    @Published var errorMessage: String?
    @Published var streamURL: URL?
    @Published var provider: String = ""
    @Published var relatedFiles: [OpenListObject] = []
    @Published var resumedFromSeconds: Double?

    private var statusObservation: NSKeyValueObservation?
    private var timeObserver: Any?
    private weak var observedPlayer: AVPlayer?
    private var lastSavedAt: Date = .distantPast
    private var currentPath: String = ""
    private var currentObject: OpenListObject?
    private var currentServer: ServerConfig?
    private weak var appState: AppState?

    func configure(appState: AppState) {
        self.appState = appState
    }

    func load(server: ServerConfig, directoryPath: String, object: OpenListObject, forceRestart: Bool = false) async {
        teardown(saveProgress: true)

        currentServer = server
        currentObject = object
        let itemPath = PathUtils.join(directory: directoryPath, name: object.name)
        currentPath = itemPath

        isLoading = true
        errorMessage = nil
        streamURL = nil
        relatedFiles = []
        resumedFromSeconds = nil

        guard let baseURL = server.baseURL else {
            isLoading = false
            errorMessage = "服务器地址无效。"
            return
        }

        let token = appState?.token(for: server)
        let folderPassword = appState?.folderPassword(serverID: server.id, path: directoryPath) ?? ""

        var resolvedURL: URL?
        if let api = appState?.api(for: server) {
            if let info = try? await api.getFile(path: itemPath, password: folderPassword) {
                provider = info.provider
                relatedFiles = info.related
                if !info.rawURL.isEmpty {
                    resolvedURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
                }
            }
        }
        if resolvedURL == nil {
            resolvedURL = PathUtils.directDownloadURL(base: baseURL, path: itemPath, sign: object.sign.isEmpty ? nil : object.sign)
        }

        guard let url = resolvedURL else {
            isLoading = false
            errorMessage = "无法解析视频播放地址。"
            return
        }

        streamURL = url
        configureAudioSession()

        var assetOptions: [String: Any] = [:]
        if let token, !token.isEmpty, PathUtils.isSameOrigin(url, baseURL) {
            assetOptions["AVURLAssetHTTPHeaderFieldsKey"] = ["Authorization": token]
        }
        let asset = AVURLAsset(url: url, options: assetOptions.isEmpty ? nil : assetOptions)
        let item = AVPlayerItem(asset: asset)
        let newPlayer = AVPlayer(playerItem: item)
        newPlayer.automaticallyWaitsToMinimizeStalling = true

        // Restore saved playback position if enabled
        if !forceRestart,
           appState?.autoResumePlayback == true,
           let saved = appState?.playbackProgress(serverID: server.id, path: itemPath),
           saved.shouldOfferResume {
            let resumeTime = CMTime(seconds: saved.positionSeconds, preferredTimescale: 600)
            resumedFromSeconds = saved.positionSeconds
            newPlayer.seek(
                to: resumeTime,
                toleranceBefore: CMTime(seconds: 2, preferredTimescale: 600),
                toleranceAfter: CMTime(seconds: 2, preferredTimescale: 600)
            ) { _ in }
        }

        statusObservation = item.observe(\.status, options: [.new]) { [weak self] observedItem, _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                switch observedItem.status {
                case .readyToPlay:
                    self.isLoading = false
                    self.errorMessage = nil
                case .failed:
                    self.isLoading = false
                    let underlying = observedItem.error?.localizedDescription ?? "格式不支持或网络异常"
                    self.errorMessage = "内置播放器无法播放此视频（\(underlying)）。若是 MKV/AVI/FLV 等封装，可直接使用 Infuse / VLC / SenPlayer 打开。"
                default:
                    break
                }
            }
        }

        let interval = CMTime(seconds: 4, preferredTimescale: 1)
        timeObserver = newPlayer.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.persistProgressIfNeeded(force: false)
            }
        }
        observedPlayer = newPlayer
        player = newPlayer
        isLoading = false
        appState?.recordHistory(server: server, path: itemPath, object: object)
        newPlayer.play()
    }

    func restartFromBeginning() {
        resumedFromSeconds = nil
        player?.seek(to: .zero)
        player?.play()
    }

    func teardown(saveProgress: Bool) {
        if saveProgress {
            persistProgressIfNeeded(force: true)
        }
        statusObservation?.invalidate()
        statusObservation = nil
        if let timeObserver, let observedPlayer {
            observedPlayer.removeTimeObserver(timeObserver)
        }
        timeObserver = nil
        observedPlayer = nil
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        player = nil
    }

    private func persistProgressIfNeeded(force: Bool) {
        guard let player,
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
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let directoryPath: String
    let playlist: [OpenListObject]
    let startIndex: Int

    @StateObject private var controller = VideoPlayerController()
    @State private var currentIndex: Int = 0
    @State private var showResumePill: Bool = false
    @State private var showShareSheet: Bool = false
    @State private var toastMessage: String?

    init(server: ServerConfig, directoryPath: String, playlist: [OpenListObject], startIndex: Int) {
        self.server = server
        self.directoryPath = directoryPath
        self.playlist = playlist
        self.startIndex = startIndex
        _currentIndex = State(initialValue: max(0, min(startIndex, max(0, playlist.count - 1))))
    }

    private var currentObject: OpenListObject? {
        guard playlist.indices.contains(currentIndex) else { return nil }
        return playlist[currentIndex]
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ZStack {
                    Color.black

                    if let player = controller.player {
                        NativeAVPlayerView(player: player)
                    }

                    if controller.isLoading {
                        VStack(spacing: 10) {
                            ProgressView()
                                .tint(.white)
                            Text("正在缓冲...")
                                .font(.caption)
                                .foregroundColor(.white.opacity(0.8))
                        }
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
                                    showResumePill = false
                                    controller.restartFromBeginning()
                                }
                                .font(.caption.bold())
                                .foregroundColor(.cyan)
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .adaptiveGlassCapsule(tint: .black.opacity(0.35), interactive: true, clear: true)
                            .padding(.bottom, 54)
                        }
                        .transition(.opacity.combined(with: .scale(scale: 0.94)))
                    }
                }
                .aspectRatio(16.0 / 9.0, contentMode: .fit)
                .frame(maxWidth: .infinity)

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        titleAndMetaSection

                        if playlist.count > 1 {
                            episodeNavigationSection
                        }

                        externalPlayerSection

                        if !controller.relatedFiles.isEmpty {
                            relatedFilesSection
                        }
                    }
                    .padding(16)
                }
                .background(AmbientGlassBackground())
                .adaptiveSoftScrollEdge()
            }
            .navigationTitle("视频播放")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") {
                        controller.teardown(saveProgress: true)
                        dismiss()
                    }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Menu {
                        if let url = controller.streamURL {
                            Button {
                                UIPasteboard.general.string = url.absoluteString
                                showToast("已复制直链")
                            } label: {
                                Label("复制播放直链", systemImage: "doc.on.doc")
                            }
                            Button {
                                showShareSheet = true
                            } label: {
                                Label("分享链接", systemImage: "square.and.arrow.up")
                            }
                        }
                        Divider()
                        Button {
                            controller.restartFromBeginning()
                        } label: {
                            Label("从头播放", systemImage: "backward.end.fill")
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
            }
            .overlay(alignment: .bottom) {
                if let toastMessage {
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
        .preferredColorScheme(.dark)
        .onAppear {
            controller.configure(appState: appState)
            Task { await loadCurrentVideo() }
        }
        .onDisappear {
            controller.teardown(saveProgress: true)
        }
        .onChange(of: controller.resumedFromSeconds) { newValue in
            guard newValue != nil else { return }
            withAnimation { showResumePill = true }
            Task {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                withAnimation { showResumePill = false }
            }
        }
        .sheet(isPresented: $showShareSheet) {
            if let url = controller.streamURL {
                ActivityShareSheet(items: [url])
            }
        }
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

    private var episodeNavigationSection: some View {
        AdaptiveGlassContainer(spacing: 12) {
            HStack(spacing: 12) {
                Button {
                    currentIndex = max(0, currentIndex - 1)
                    Task { await loadCurrentVideo() }
                } label: {
                    Label("上一个", systemImage: "backward.fill")
                        .font(.subheadline.weight(.medium))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                }
                .adaptiveGlassButton(prominent: false)
                .disabled(currentIndex <= 0)

                Button {
                    currentIndex = min(playlist.count - 1, currentIndex + 1)
                    Task { await loadCurrentVideo() }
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
            Text("遇到 MKV / AVI / FLV / 杜比视界等 AVPlayer 不支持的格式时，可一键跳转。")
                .font(.caption)
                .foregroundColor(.secondary)

            ScrollView(.horizontal, showsIndicators: false) {
                AdaptiveGlassContainer(spacing: 8) {
                    HStack(spacing: 8) {
                        ForEach(ExternalPlayerApp.allCases.filter { $0 != .system }) { playerApp in
                            Button {
                                guard let url = controller.streamURL else {
                                    showToast("直链尚未就绪")
                                    return
                                }
                                _ = ExternalPlayerLauncher.open(playerApp, streamURL: url)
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
                        if let base = server.baseURL,
                           let url = PathUtils.directDownloadURL(
                            base: base,
                            path: PathUtils.join(directory: directoryPath, name: related.name),
                            sign: related.sign.isEmpty ? nil : related.sign
                           ) {
                            UIPasteboard.general.string = url.absoluteString
                            showToast("已复制关联文件链接")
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
            if let url = controller.streamURL {
                AdaptiveGlassContainer(spacing: 8) {
                    HStack(spacing: 10) {
                        Button("Infuse") {
                            _ = ExternalPlayerLauncher.open(.infuse, streamURL: url)
                        }
                        .adaptiveGlassButton(prominent: true)
                        .controlSize(.small)
                        Button("VLC") {
                            _ = ExternalPlayerLauncher.open(.vlc, streamURL: url)
                        }
                        .adaptiveGlassButton(prominent: true)
                        .controlSize(.small)
                        Button("复制直链") {
                            UIPasteboard.general.string = url.absoluteString
                            showToast("已复制直链")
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

    private func loadCurrentVideo() async {
        guard let obj = currentObject else { return }
        await controller.load(server: server, directoryPath: directoryPath, object: obj)
    }

    private func showToast(_ text: String) {
        withAnimation { toastMessage = text }
        Task {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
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
