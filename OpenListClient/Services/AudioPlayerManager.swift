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

    private var player: AVPlayer?
    private var timeObserver: Any?
    private var endObserver: NSObjectProtocol?
    private var remoteCommandsConfigured: Bool = false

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
        startCurrentTrack()
    }

    func togglePlayPause() {
        guard let player else { return }
        if isPlaying {
            player.pause()
            isPlaying = false
        } else {
            player.play()
            isPlaying = true
        }
        updateNowPlaying()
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
        player.seek(to: CMTime(seconds: clamped, preferredTimescale: 600)) { _ in }
        updateNowPlaying()
    }

    func stop() {
        cleanupPlayer()
        queue = []
        currentIndex = 0
        isPlaying = false
        currentTime = 0
        duration = 0
        showExpandedSheet = false
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }

    private func startCurrentTrack() {
        guard let track = currentTrack else { return }
        cleanupPlayer()

        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
        try? session.setActive(true)

        var options: [String: Any] = [:]
        if let token = track.sameOriginToken, !token.isEmpty {
            options["AVURLAssetHTTPHeaderFieldsKey"] = ["Authorization": token]
        }
        let asset = AVURLAsset(url: track.url, options: options.isEmpty ? nil : options)
        let item = AVPlayerItem(asset: asset)
        let newPlayer = AVPlayer(playerItem: item)

        timeObserver = newPlayer.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 0.5, preferredTimescale: 2),
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, let p = self.player else { return }
                let t = CMTimeGetSeconds(p.currentTime())
                if t.isFinite { self.currentTime = max(0, t) }
                if let dur = p.currentItem.map({ CMTimeGetSeconds($0.duration) }), dur.isFinite, dur > 0 {
                    self.duration = dur
                }
                self.isPlaying = p.rate > 0.01
                self.updateNowPlaying()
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
                    self.updateNowPlaying()
                }
            }
        }

        player = newPlayer
        currentTime = 0
        duration = 0
        isPlaying = true
        newPlayer.play()
        updateNowPlaying()
    }

    private func cleanupPlayer() {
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
            Task { @MainActor in self?.togglePlayPause() }
            return .success
        }
        cc.pauseCommand.addTarget { [weak self] _ in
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

    private func updateNowPlaying() {
        guard let track = currentTrack else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.serverName,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: currentTime,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0
        ]
        if duration > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = duration
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }
}
