import Foundation
import AVFoundation
import MediaPlayer

struct AudioTrackItem: Identifiable, Equatable {
    var id: String { "\(serverID.uuidString)|\(path)" }
    let serverID: UUID
    let serverName: String
    let path: String
    let title: String
    let url: URL
    let sameOriginToken: String?
    var cryptContext: CryptDirectContext? = nil

    static func == (lhs: AudioTrackItem, rhs: AudioTrackItem) -> Bool {
        lhs.id == rhs.id && lhs.url == rhs.url && lhs.title == rhs.title
    }
}

@MainActor
final class AudioPlayerManager: ObservableObject {
    static let shared = AudioPlayerManager()

    @Published var queue: [AudioTrackItem] = []
    @Published var currentIndex: Int = 0
    @Published var isPlaying: Bool = false
    @Published var currentTime: Double = 0
    @Published var duration: Double = 0
    @Published var showExpandedSheet: Bool = false
    @Published var errorMessage: String?

    private var player: AVPlayer?
    private var timeObserver: Any?
    private var endObserver: NSObjectProtocol?
    private var interruptionObserver: NSObjectProtocol?
    private var routeChangeObserver: NSObjectProtocol?
    private var statusObservation: NSKeyValueObservation?
    private var timeControlObservation: NSKeyValueObservation?
    private var remoteCommandsConfigured: Bool = false
    private var wasPlayingBeforeInterruption: Bool = false
    private var activeCryptSessionID: String?
    private var cryptResolveTask: Task<Void, Never>?
    private var trackGeneration: Int = 0

    var currentTrack: AudioTrackItem? {
        guard queue.indices.contains(currentIndex) else { return nil }
        return queue[currentIndex]
    }

    private init() {}

    func play(queue: [AudioTrackItem], startIndex: Int) {
        guard !queue.isEmpty else { return }
        self.queue = queue
        self.currentIndex = max(0, min(startIndex, queue.count - 1))
        configureRemoteCommandsIfNeeded()
        setRemoteCommandsEnabled(true)
        startCurrentTrack()
    }

    @MainActor
    func suspendForExternalPlayback() {
        cryptResolveTask?.cancel()
        cryptResolveTask = nil
        trackGeneration += 1
        player?.pause()
        isPlaying = false
        setRemoteCommandsEnabled(false)
    }

    func resume() {
        guard let player else {
            if currentTrack != nil {
                configureRemoteCommandsIfNeeded()
                setRemoteCommandsEnabled(true)
                startCurrentTrack()
            }
            return
        }
        errorMessage = nil
        configureRemoteCommandsIfNeeded()
        setRemoteCommandsEnabled(true)
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
        try? session.setActive(true)
        let current = CMTimeGetSeconds(player.currentTime())
        if duration > 0 && current.isFinite && current >= duration - 0.5 {
            currentTime = 0
            player.seek(to: .zero)
        }
        player.play()
        isPlaying = true
        updateNowPlaying()
    }

    func pause() {
        guard let player else { return }
        player.pause()
        isPlaying = false
        updateNowPlaying()
    }

    func togglePlayPause() {
        if isPlaying {
            pause()
        } else {
            resume()
        }
    }

    func playNext() {
        guard currentIndex < queue.count - 1 else { return }
        currentIndex += 1
        startCurrentTrack()
    }

    func playPrevious() {
        if currentTime > 3 {
            seek(to: 0)
            return
        }
        guard currentIndex > 0 else { return }
        currentIndex -= 1
        startCurrentTrack()
    }

    func seek(to seconds: Double) {
        guard let player else { return }
        let clamped = max(0, duration > 0 ? min(duration, seconds) : seconds)
        currentTime = clamped
        player.seek(to: CMTime(seconds: clamped, preferredTimescale: 600)) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.updateNowPlaying()
            }
        }
        updateNowPlaying()
    }

    func stop() {
        trackGeneration += 1
        cleanupPlayer()
        queue = []
        currentIndex = 0
        isPlaying = false
        currentTime = 0
        duration = 0
        errorMessage = nil
        showExpandedSheet = false
        setRemoteCommandsEnabled(false)
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func startCurrentTrack() {
        guard let track = currentTrack else { return }
        trackGeneration += 1
        let gen = trackGeneration
        cleanupPlayer()
        errorMessage = nil

        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
        try? session.setActive(true)

        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: session,
            queue: .main
        ) { [weak self] notification in
            guard let info = notification.userInfo,
                  let typeRaw = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: typeRaw) else { return }
            let optionsRaw = info[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            let options = AVAudioSession.InterruptionOptions(rawValue: optionsRaw)
            Task { @MainActor [weak self] in
                guard let self else { return }
                switch type {
                case .began:
                    self.wasPlayingBeforeInterruption = self.isPlaying
                    self.pause()
                case .ended:
                    if options.contains(.shouldResume) && self.wasPlayingBeforeInterruption {
                        self.resume()
                    }
                    self.wasPlayingBeforeInterruption = false
                @unknown default:
                    break
                }
            }
        }

        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: session,
            queue: .main
        ) { [weak self] notification in
            guard let info = notification.userInfo,
                  let reasonRaw = info[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  let reason = AVAudioSession.RouteChangeReason(rawValue: reasonRaw),
                  reason == .oldDeviceUnavailable else { return }
            Task { @MainActor [weak self] in
                self?.pause()
            }
        }

        var options: [String: Any] = [:]
        if let token = track.sameOriginToken, !token.isEmpty {
            options["AVURLAssetHTTPHeaderFieldsKey"] = ["Authorization": token]
        }

        // Prefer zero-VPS-traffic direct rclone Crypt decryption when playing audio inside a Crypt drive.
        if let ctx = track.cryptContext, !track.url.isFileURL {
            errorMessage = nil
            currentTime = 0
            duration = 0
            isPlaying = true
            let trackID = track.id
            cryptResolveTask = Task { [weak self] in
                guard let self else { return }
                do {
                    let (localURL, sid) = try await CryptLocalProxyServer.shared.preparePlaybackURL(
                        server: ctx.server,
                        adminToken: ctx.adminToken,
                        virtualPath: track.path,
                        filename: track.title,
                        profile: ctx.profile,
                        password: ctx.password,
                        salt: ctx.salt
                    )
                    guard !Task.isCancelled, self.trackGeneration == gen, self.currentTrack?.id == trackID else {
                        CryptLocalProxyServer.shared.releaseSession(id: sid)
                        return
                    }
                    self.activeCryptSessionID = sid
                    self.mountAndPlayAsset(url: localURL, options: [:], track: track)
                } catch {
                    guard !Task.isCancelled, self.trackGeneration == gen, self.currentTrack?.id == trackID else { return }
                    AppLogger.shared.error("Audio", "Crypt direct audio failed (fail-closed): \(error.localizedDescription)")
                    self.isPlaying = false
                    self.errorMessage = "加密音频解密代理启动失败，已阻止回退远端：\(error.localizedDescription)"
                    self.updateNowPlaying()
                }
            }
            return
        }

        mountAndPlayAsset(url: track.url, options: options, track: track)
    }

    private func mountAndPlayAsset(url: URL, options: [String: Any], track: AudioTrackItem) {
        let asset = AVURLAsset(url: url, options: options.isEmpty ? nil : options)
        let item = AVPlayerItem(asset: asset)
        let newPlayer = AVPlayer(playerItem: item)

        statusObservation = item.observe(\.status, options: [.new]) { [weak self] observedItem, _ in
            Task { @MainActor [weak self] in
                guard let self, self.player?.currentItem === observedItem else { return }
                if observedItem.status == .readyToPlay {
                    let dur = CMTimeGetSeconds(observedItem.duration)
                    if dur.isFinite, dur > 0 {
                        self.duration = dur
                    }
                    self.updateNowPlaying()
                } else if observedItem.status == .failed {
                    self.isPlaying = false
                    self.errorMessage = observedItem.error?.localizedDescription ?? "音频加载失败"
                    let logTitle = track.cryptContext != nil ? "<crypt>" : track.title
                    AppLogger.shared.error("Audio", "Item failed title=\(logTitle) err=\(self.errorMessage ?? "unknown")")
                    self.updateNowPlaying()
                }
            }
        }

        timeControlObservation = newPlayer.observe(\.timeControlStatus, options: [.new]) { [weak self] observedPlayer, _ in
            Task { @MainActor [weak self] in
                guard let self, self.player === observedPlayer else { return }
                switch observedPlayer.timeControlStatus {
                case .playing, .waitingToPlayAtSpecifiedRate:
                    self.isPlaying = true
                case .paused:
                    self.isPlaying = false
                @unknown default:
                    break
                }
                self.updateNowPlaying()
            }
        }

        timeObserver = newPlayer.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 0.5, preferredTimescale: 2),
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, let p = self.player else { return }
                let t = CMTimeGetSeconds(p.currentTime())
                if t.isFinite { self.currentTime = max(0, t) }
                if let dur = p.currentItem.map({ CMTimeGetSeconds($0.duration) }), dur.isFinite, dur > 0 {
                    let durationChanged = abs(dur - self.duration) > 0.5
                    self.duration = dur
                    if durationChanged {
                        self.updateNowPlaying()
                    }
                }
            }
        }

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if self.currentIndex < self.queue.count - 1 {
                    self.playNext()
                } else {
                    self.isPlaying = false
                    self.currentTime = 0
                    self.player?.seek(to: .zero)
                    self.updateNowPlaying()
                }
            }
        }

        if track.cryptContext != nil {
            AppLogger.shared.info("Audio", "Start crypt track url=\(AppLogger.safeURLString(url))")
        } else {
            AppLogger.shared.info("Audio", "Start track title=\(track.title) url=\(AppLogger.safeURLString(track.url))")
        }
        player = newPlayer
        currentTime = 0
        duration = 0
        isPlaying = true
        newPlayer.play()
        updateNowPlaying()
    }

    private func cleanupPlayer() {
        cryptResolveTask?.cancel()
        cryptResolveTask = nil
        if let sid = activeCryptSessionID {
            CryptLocalProxyServer.shared.releaseSession(id: sid)
            activeCryptSessionID = nil
        }
        statusObservation?.invalidate()
        statusObservation = nil
        timeControlObservation?.invalidate()
        timeControlObservation = nil
        if let interruptionObserver {
            NotificationCenter.default.removeObserver(interruptionObserver)
        }
        interruptionObserver = nil
        if let routeChangeObserver {
            NotificationCenter.default.removeObserver(routeChangeObserver)
        }
        routeChangeObserver = nil
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
        }
        endObserver = nil
        if let timeObserver, let player {
            player.removeTimeObserver(timeObserver)
        }
        timeObserver = nil
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        player = nil
    }

    private func configureRemoteCommandsIfNeeded() {
        guard !remoteCommandsConfigured else { return }
        remoteCommandsConfigured = true
        let cc = MPRemoteCommandCenter.shared()
        cc.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.resume() }
            return .success
        }
        cc.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.pause() }
            return .success
        }
        cc.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.togglePlayPause() }
            return .success
        }
        cc.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.playNext() }
            return .success
        }
        cc.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.playPrevious() }
            return .success
        }
        cc.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let pos = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            Task { @MainActor in self?.seek(to: pos.positionTime) }
            return .success
        }
    }

    private func setRemoteCommandsEnabled(_ enabled: Bool) {
        let cc = MPRemoteCommandCenter.shared()
        cc.playCommand.isEnabled = enabled
        cc.pauseCommand.isEnabled = enabled
        cc.togglePlayPauseCommand.isEnabled = enabled
        cc.nextTrackCommand.isEnabled = enabled
        cc.previousTrackCommand.isEnabled = enabled
        cc.changePlaybackPositionCommand.isEnabled = enabled
    }

    func refreshNowPlayingPrivacy() {
        updateNowPlaying()
    }

    private func updateNowPlaying() {
        guard let track = currentTrack else { return }
        let shouldRedact = (track.cryptContext != nil) && AppLockManager.shared.redactEncryptedNowPlaying
        let displayTitle = shouldRedact ? "加密音频" : track.title
        let displayArtist = shouldRedact ? "OpenList 加密盘" : track.serverName
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: displayTitle,
            MPMediaItemPropertyArtist: displayArtist,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: currentTime,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0
        ]
        if duration > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = duration
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }
}
