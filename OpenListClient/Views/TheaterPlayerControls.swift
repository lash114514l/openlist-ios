import SwiftUI
import UIKit
import AVFoundation
import AVKit
import MediaPlayer

enum VideoGravityMode: String {
    case fit
    case fill

    var avGravity: AVLayerVideoGravity {
        self == .fit ? .resizeAspect : .resizeAspectFill
    }

    var iconName: String {
        self == .fit ? "arrow.up.left.and.arrow.down.right" : "arrow.down.right.and.arrow.up.left"
    }

    var label: String {
        self == .fit ? "适应" : "填充"
    }
}

enum ScreenBrightnessHelper {
    @MainActor
    static var current: CGFloat {
        activeScreen?.brightness ?? 0.5
    }

    @MainActor
    static func set(_ value: CGFloat) {
        activeScreen?.brightness = min(1.0, max(0.0, value))
    }

    @MainActor
    private static var activeScreen: UIScreen? {
        UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first(where: { $0.activationState == .foregroundActive })?.screen
            ?? UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first?.screen
    }
}

/// Hidden MPVolumeView bridge to adjust system volume programmatically via gesture.
final class SystemVolumeController {
    static let shared = SystemVolumeController()
    private let volumeView: MPVolumeView = {
        let v = MPVolumeView(frame: CGRect(x: -1000, y: -1000, width: 1, height: 1))
        v.clipsToBounds = true
        return v
    }()

    func attachIfNeeded(to window: UIWindow?) {
        guard let window, volumeView.superview == nil else { return }
        volumeView.alpha = 0.01
        window.addSubview(volumeView)
    }

    var currentVolume: Float {
        get { AVAudioSession.sharedInstance().outputVolume }
        set {
            let clamped = min(1.0, max(0.0, newValue))
            if let slider = volumeView.subviews.first(where: { $0 is UISlider }) as? UISlider {
                slider.value = clamped
            }
        }
    }
}

struct AirPlayButton: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.tintColor = .white
        view.activeTintColor = .systemCyan
        view.prioritizesVideoDevices = true
        return view
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}

final class PlayerHostUIView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }

    var playerLayer: AVPlayerLayer {
        layer as! AVPlayerLayer
    }
}

struct GesturePlayerLayerView: UIViewRepresentable {
    let player: AVPlayer
    let videoGravity: VideoGravityMode
    @Binding var pipController: AVPictureInPictureController?

    func makeUIView(context: Context) -> PlayerHostUIView {
        let view = PlayerHostUIView()
        view.backgroundColor = .black
        view.playerLayer.player = player
        view.playerLayer.videoGravity = videoGravity.avGravity
        setupPiPIfPossible(for: view.playerLayer)
        return view
    }

    func updateUIView(_ uiView: PlayerHostUIView, context: Context) {
        if uiView.playerLayer.player !== player {
            uiView.playerLayer.player = player
            setupPiPIfPossible(for: uiView.playerLayer)
        }
        if uiView.playerLayer.videoGravity != videoGravity.avGravity {
            uiView.playerLayer.videoGravity = videoGravity.avGravity
        }
    }

    private func setupPiPIfPossible(for layer: AVPlayerLayer) {
        guard AVPictureInPictureController.isPictureInPictureSupported() else { return }
        if pipController?.playerLayer !== layer {
            let pip = AVPictureInPictureController(playerLayer: layer)
            pip?.canStartPictureInPictureAutomaticallyFromInline = true
            DispatchQueue.main.async {
                pipController = pip
            }
        }
    }
}

enum OrientationHelper {
    private static var unlockTask: Task<Void, Never>?

    @MainActor
    static func request(landscape: Bool, allowAutoRotateAfter: Bool = false) {
        unlockTask?.cancel()
        if UIDevice.current.userInterfaceIdiom == .pad {
            unlockAll()
            return
        }
        let mask: UIInterfaceOrientationMask = landscape ? .landscape : .portrait
        AppDelegate.orientationLock = mask

        guard let scene = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive })
            ?? UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else {
            return
        }

        if let rootVC = scene.windows.first(where: \.isKeyWindow)?.rootViewController ?? scene.windows.first?.rootViewController {
            notifyOrientationUpdate(rootVC)
        }

        scene.requestGeometryUpdate(.iOS(interfaceOrientations: mask)) { _ in }

        if allowAutoRotateAfter {
            unlockTask = Task { @MainActor in
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                guard !Task.isCancelled else { return }
                unlockAll()
            }
        }
    }

    @MainActor
    static func unlockAll() {
        unlockTask?.cancel()
        AppDelegate.orientationLock = .allButUpsideDown
        guard let scene = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive })
            ?? UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene })
                .first else {
            return
        }
        if let rootVC = scene.windows.first(where: \.isKeyWindow)?.rootViewController ?? scene.windows.first?.rootViewController {
            notifyOrientationUpdate(rootVC)
        }
    }

    @MainActor
    private static func notifyOrientationUpdate(_ vc: UIViewController) {
        vc.setNeedsUpdateOfSupportedInterfaceOrientations()
        var cursor = vc.presentedViewController
        while let current = cursor {
            current.setNeedsUpdateOfSupportedInterfaceOrientations()
            cursor = current.presentedViewController
        }
    }
}

enum TheaterGestureHUD: Equatable {
    case brightness(Double)
    case volume(Double)
    case seek(target: Double, delta: Double)
    case skip(seconds: Int)
    case speedBoost(Float)
}

/// Interactive theater gesture + HUD overlay supporting brightness, volume, horizontal seek,
/// double-tap skip ±10s, long-press 2.0x speed hold, lock screen, and full custom controls.
struct TheaterPlayerStage: View {
    let player: AVPlayer
    let title: String
    let isPlaying: Bool
    let currentTime: Double
    let duration: Double
    let bufferedRatio: Double
    let playbackRate: Float
    let subtitleText: String?
    let subtitleFontScale: Double
    @Binding var videoGravity: VideoGravityMode
    @Binding var isFullscreen: Bool
    @Binding var pipController: AVPictureInPictureController?
    let onTogglePlay: () -> Void
    let onSeekTo: (Double) -> Void
    let onChangeRate: (Float) -> Void
    let onSwitchToSystemPlayer: () -> Void

    @State private var showControls: Bool = true
    @State private var isLocked: Bool = false
    @State private var autoHideTask: Task<Void, Never>?
    @State private var hud: TheaterGestureHUD?
    @State private var hudDismissTask: Task<Void, Never>?

    // Drag gesture tracking
    @State private var dragMode: DragMode = .undecided
    @State private var dragInitialValue: Double = 0
    @State private var lastSeekTarget: Double?
    @State private var isDraggingSlider: Bool = false
    @State private var sliderTime: Double = 0

    // Long press 2x tracking
    @GestureState private var isLongPressActive: Bool = false
    @State private var isSpeedBoosting: Bool = false
    @State private var rateBeforeBoost: Float = 1.0

    private enum DragMode {
        case undecided
        case brightness
        case volume
        case seek
    }

    private let availableRates: [Float] = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0]

    var body: some View {
        ZStack {
            // Video & gesture surface fills edge-to-edge even behind Dynamic Island / notch
            GeometryReader { geo in
                ZStack {
                    Color.black

                    GesturePlayerLayerView(
                        player: player,
                        videoGravity: videoGravity,
                        pipController: $pipController
                    )

                    // Gesture capture plane
                    Color.clear
                        .contentShape(Rectangle())
                        .gesture(
                            SpatialTapGesture(count: 2)
                                .exclusively(before: SpatialTapGesture(count: 1))
                                .onEnded { value in
                                    switch value {
                                    case .first(let doubleTap):
                                        guard !isLocked else {
                                            revealControlsTemporarily()
                                            return
                                        }
                                        let relX = doubleTap.location.x / max(1, geo.size.width)
                                        if relX < 0.35 {
                                            skip(by: -10)
                                        } else if relX > 0.65 {
                                            skip(by: 10)
                                        } else {
                                            onTogglePlay()
                                            revealControlsTemporarily()
                                        }
                                    case .second:
                                        withAnimation(.easeInOut(duration: 0.2)) {
                                            showControls.toggle()
                                        }
                                        if showControls {
                                            scheduleAutoHide()
                                        }
                                    }
                                }
                        )
                        .simultaneousGesture(
                            DragGesture(minimumDistance: 12)
                                .onChanged { value in
                                    guard !isLocked, !isSpeedBoosting else { return }
                                    handleDragChanged(value, size: geo.size)
                                }
                                .onEnded { _ in
                                    handleDragEnded()
                                }
                        )
                        .simultaneousGesture(
                            LongPressGesture(minimumDuration: 0.35)
                                .sequenced(before: DragGesture(minimumDistance: 0))
                                .updating($isLongPressActive) { value, state, _ in
                                    switch value {
                                    case .second(true, _):
                                        state = true
                                    default:
                                        state = false
                                    }
                                }
                                .onEnded { _ in
                                    endSpeedBoost()
                                }
                        )
                }
            }
            .onChange(of: isLongPressActive) { _, active in
                if active {
                    if !isLocked && isPlaying && dragMode == .undecided {
                        beginSpeedBoost()
                    }
                } else {
                    endSpeedBoost()
                }
            }
            .ignoresSafeArea(edges: isFullscreen ? .all : [])

            // Top/bottom scrims span edge-to-edge in fullscreen without clipping controls
            if showControls && !isLocked {
                VStack {
                    LinearGradient(colors: [.black.opacity(0.68), .clear], startPoint: .top, endPoint: .bottom)
                        .frame(height: isFullscreen ? 86 : 56)
                    Spacer()
                    LinearGradient(colors: [.clear, .black.opacity(0.76)], startPoint: .top, endPoint: .bottom)
                        .frame(height: isFullscreen ? 94 : 62)
                }
                .allowsHitTesting(false)
                .ignoresSafeArea(edges: isFullscreen ? .all : [])
                .transition(.opacity)
            }

            // Subtitle overlay respects safe area so text never clips under Home Indicator
            if let subtitleText, !subtitleText.isEmpty {
                VStack {
                    Spacer()
                    Text(subtitleText)
                        .font(.system(size: 16 * subtitleFontScale, weight: .semibold))
                        .foregroundColor(.white)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 5)
                        .background(Color.black.opacity(0.68))
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .padding(.horizontal, 18)
                        .padding(.bottom, showControls && !isLocked ? 66 : (isFullscreen ? 14 : 18))
                }
                .allowsHitTesting(false)
            }

            // Controls HUD stays cleanly inside safe area (away from notch / Dynamic Island / rounded corners)
            if showControls {
                if isLocked {
                    VStack {
                        Spacer()
                        HStack {
                            Button {
                                isLocked = false
                                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                scheduleAutoHide()
                            } label: {
                                Image(systemName: "lock.fill")
                                    .font(.body.weight(.semibold))
                                    .foregroundColor(.yellow)
                                    .frame(width: 42, height: 42)
                                    .adaptiveGlassCircle(tint: .black.opacity(0.42), interactive: true, clear: true)
                            }
                            .padding(.leading, isFullscreen ? 16 : 14)
                            Spacer()
                        }
                        Spacer()
                    }
                    .transition(.opacity)
                } else {
                    controlsOverlay
                        .transition(.opacity)
                }
            }

            // Transient gesture HUD (brightness / volume / seek / skip / 2x)
            if let hud {
                gestureHUDView(hud)
                    .allowsHitTesting(false)
                    .transition(.opacity.combined(with: .scale(scale: 0.94)))
            }
        }
        .onAppear {
            if let window = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene })
                .flatMap(\.windows)
                .first(where: \.isKeyWindow) {
                SystemVolumeController.shared.attachIfNeeded(to: window)
            }
            scheduleAutoHide()
        }
        .onDisappear {
            autoHideTask?.cancel()
            hudDismissTask?.cancel()
            if isSpeedBoosting {
                endSpeedBoost()
            }
        }
    }

    private var controlsOverlay: some View {
        VStack(spacing: 0) {
            // Top controls bar
            HStack(spacing: 10) {
                if isFullscreen {
                    Button {
                        toggleFullscreen()
                    } label: {
                        Image(systemName: "chevron.down")
                            .font(.subheadline.bold())
                            .foregroundColor(.white)
                            .frame(width: 34, height: 34)
                            .adaptiveGlassCircle(tint: .black.opacity(0.32), interactive: true, clear: true)
                    }
                    Text(title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.white)
                        .lineLimit(1)
                }

                Spacer()

                if AVPictureInPictureController.isPictureInPictureSupported() {
                    Button {
                        guard let pip = pipController else { return }
                        if pip.isPictureInPictureActive {
                            pip.stopPictureInPicture()
                        } else {
                            pip.startPictureInPicture()
                        }
                        scheduleAutoHide()
                    } label: {
                        Image(systemName: "pip.enter")
                            .font(.caption.bold())
                            .foregroundColor(.white)
                            .frame(width: 32, height: 32)
                            .adaptiveGlassCircle(tint: .black.opacity(0.32), interactive: true, clear: true)
                    }
                }

                AirPlayButton()
                    .frame(width: 32, height: 32)
                    .adaptiveGlassCircle(tint: .black.opacity(0.32), interactive: true, clear: true)

                Menu {
                    ForEach(availableRates, id: \.self) { rate in
                        Button {
                            onChangeRate(rate)
                            scheduleAutoHide()
                        } label: {
                            HStack {
                                Text(rateLabel(rate))
                                if abs(playbackRate - rate) < 0.01 {
                                    Image(systemName: "checkmark")
                                }
                            }
                        }
                    }
                    Divider()
                    Button {
                        videoGravity = (videoGravity == .fit) ? .fill : .fit
                        scheduleAutoHide()
                    } label: {
                        Label("画面比例：\(videoGravity == .fit ? "切换为填充" : "切换为适应")", systemImage: videoGravity.iconName)
                    }
                    Button {
                        onSwitchToSystemPlayer()
                    } label: {
                        Label("切换为系统原生播放器", systemImage: "rectangle.inset.filled")
                    }
                } label: {
                    Text(rateLabel(playbackRate))
                        .font(.caption2.bold().monospacedDigit())
                        .foregroundColor(.white)
                        .padding(.horizontal, 9)
                        .frame(height: 30)
                        .adaptiveGlassCapsule(tint: .black.opacity(0.32), interactive: true, clear: true)
                }
            }
            .padding(.horizontal, isFullscreen ? 16 : 12)
            .padding(.top, isFullscreen ? 10 : 10)

            Spacer()

            // Center transport row
            HStack(spacing: 30) {
                Button {
                    skip(by: -10)
                } label: {
                    Image(systemName: "gobackward.10")
                        .font(.title3.weight(.semibold))
                        .foregroundColor(.white)
                        .frame(width: 44, height: 44)
                        .adaptiveGlassCircle(tint: .black.opacity(0.30), interactive: true, clear: true)
                }

                Button {
                    onTogglePlay()
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    scheduleAutoHide()
                } label: {
                    Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                        .font(.title2.bold())
                        .foregroundColor(.white)
                        .offset(x: isPlaying ? 0 : 1.5)
                        .frame(width: 56, height: 56)
                        .adaptiveGlassCircle(tint: .black.opacity(0.34), interactive: true, clear: true)
                }

                Button {
                    skip(by: 10)
                } label: {
                    Image(systemName: "goforward.10")
                        .font(.title3.weight(.semibold))
                        .foregroundColor(.white)
                        .frame(width: 44, height: 44)
                        .adaptiveGlassCircle(tint: .black.opacity(0.30), interactive: true, clear: true)
                }
            }

            Spacer()

            // Bottom scrubber bar
            HStack(spacing: 10) {
                Button {
                    isLocked = true
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    scheduleAutoHide()
                } label: {
                    Image(systemName: "lock.open")
                        .font(.caption.bold())
                        .foregroundColor(.white.opacity(0.9))
                        .frame(width: 28, height: 28)
                }

                Text(Formatters.duration(isDraggingSlider ? sliderTime : currentTime))
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(.white)
                    .frame(minWidth: 42, alignment: .trailing)

                ZStack(alignment: .leading) {
                    GeometryReader { barGeo in
                        Capsule()
                            .fill(.white.opacity(0.24))
                            .frame(height: 3)
                            .frame(maxHeight: .infinity, alignment: .center)
                        Capsule()
                            .fill(.white.opacity(0.45))
                            .frame(width: barGeo.size.width * min(1, max(0, bufferedRatio)), height: 3)
                            .frame(maxHeight: .infinity, alignment: .center)
                    }
                    Slider(
                        value: Binding(
                            get: {
                                guard duration > 0 else { return 0 }
                                return isDraggingSlider ? sliderTime : min(currentTime, duration)
                            },
                            set: { newValue in
                                sliderTime = newValue
                                isDraggingSlider = true
                                autoHideTask?.cancel()
                            }
                        ),
                        in: 0...max(duration, 1),
                        onEditingChanged: { editing in
                            if editing {
                                if !isDraggingSlider {
                                    sliderTime = duration > 0 ? min(currentTime, duration) : 0
                                }
                                isDraggingSlider = true
                                autoHideTask?.cancel()
                            } else {
                                let wasDragging = isDraggingSlider
                                let target = sliderTime
                                isDraggingSlider = false
                                if wasDragging {
                                    onSeekTo(target)
                                }
                                scheduleAutoHide()
                            }
                        }
                    )
                    .disabled(duration <= 0)
                    .tint(.cyan)
                }
                .frame(height: 26)

                Text(Formatters.duration(duration))
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(.white.opacity(0.85))
                    .frame(minWidth: 42, alignment: .leading)

                Button {
                    toggleFullscreen()
                } label: {
                    Image(systemName: isFullscreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                        .font(.caption.bold())
                        .foregroundColor(.white)
                        .frame(width: 30, height: 30)
                }
            }
            .padding(.horizontal, isFullscreen ? 16 : 12)
            .padding(.bottom, isFullscreen ? 6 : 8)
        }
    }

    @ViewBuilder
    private func gestureHUDView(_ currentHUD: TheaterGestureHUD) -> some View {
        switch currentHUD {
        case .brightness(let val):
            verticalMeterHUD(icon: "sun.max.fill", value: val)
        case .volume(let val):
            let icon = val <= 0.01 ? "speaker.slash.fill" : (val < 0.5 ? "speaker.wave.1.fill" : "speaker.wave.3.fill")
            verticalMeterHUD(icon: icon, value: val)
        case .seek(let target, let delta):
            VStack(spacing: 6) {
                Text(Formatters.duration(target))
                    .font(.title3.bold().monospacedDigit())
                    .foregroundColor(.white)
                Text(String(format: "%+.0fs", delta))
                    .font(.caption.weight(.semibold).monospacedDigit())
                    .foregroundColor(delta >= 0 ? .cyan : .orange)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .adaptiveGlassRect(cornerRadius: 18, tint: .black.opacity(0.45), clear: true)
        case .skip(let sec):
            HStack(spacing: 6) {
                Image(systemName: sec > 0 ? "goforward.10" : "gobackward.10")
                    .font(.headline)
                Text(sec > 0 ? "+\(sec)s" : "\(sec)s")
                    .font(.subheadline.bold().monospacedDigit())
            }
            .foregroundColor(.white)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .adaptiveGlassCapsule(tint: .black.opacity(0.45), clear: true)
        case .speedBoost(let rate):
            HStack(spacing: 6) {
                Image(systemName: "forward.fill")
                    .font(.caption.bold())
                    .foregroundColor(.cyan)
                Text("\(rateLabel(rate)) 快进中")
                    .font(.caption.bold())
                    .foregroundColor(.white)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .adaptiveGlassCapsule(tint: .black.opacity(0.45), clear: true)
            .frame(maxHeight: .infinity, alignment: .top)
            .padding(.top, 22)
        }
    }

    private func verticalMeterHUD(icon: String, value: Double) -> some View {
        VStack(spacing: 10) {
            Image(systemName: icon)
                .font(.title3)
                .foregroundColor(.white)
            ProgressView(value: min(1, max(0, value)))
                .tint(.cyan)
                .frame(width: 96)
            Text("\(Int((min(1, max(0, value)) * 100).rounded()))%")
                .font(.caption2.monospacedDigit())
                .foregroundColor(.white.opacity(0.85))
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 14)
        .adaptiveGlassRect(cornerRadius: 18, tint: .black.opacity(0.45), clear: true)
    }

    private func handleDragChanged(_ value: DragGesture.Value, size: CGSize) {
        if dragMode == .undecided {
            let dx = abs(value.translation.width)
            let dy = abs(value.translation.height)
            guard max(dx, dy) > 10 else { return }
            if dx > dy {
                dragMode = .seek
                dragInitialValue = currentTime
            } else if value.startLocation.x < size.width * 0.5 {
                dragMode = .brightness
                dragInitialValue = Double(currentScreenBrightness())
            } else {
                dragMode = .volume
                dragInitialValue = Double(SystemVolumeController.shared.currentVolume)
            }
        }

        switch dragMode {
        case .brightness:
            let delta = Double(-value.translation.height / max(180, size.height * 0.85))
            let target = min(1.0, max(0.0, dragInitialValue + delta))
            setScreenBrightness(CGFloat(target))
            showHUD(.brightness(target), autoDismiss: false)
        case .volume:
            let delta = Double(-value.translation.height / max(180, size.height * 0.85))
            let target = min(1.0, max(0.0, dragInitialValue + delta))
            SystemVolumeController.shared.currentVolume = Float(target)
            showHUD(.volume(target), autoDismiss: false)
        case .seek:
            guard duration > 1 else { return }
            let totalRange = min(duration, 180.0) // Full width scrubs up to 3 min for precision
            let delta = Double(value.translation.width / max(200, size.width)) * totalRange
            let target = min(duration, max(0, dragInitialValue + delta))
            lastSeekTarget = target
            showHUD(.seek(target: target, delta: target - dragInitialValue), autoDismiss: false)
        case .undecided:
            break
        }
    }

    private func handleDragEnded() {
        let endedMode = dragMode
        if endedMode == .seek, let target = lastSeekTarget {
            onSeekTo(target)
        }
        dragMode = .undecided
        lastSeekTarget = nil
        if endedMode != .undecided, let hud {
            showHUD(hud, autoDismiss: true)
        }
    }

    private func skip(by seconds: Int) {
        let target = min(max(duration, 0), max(0, currentTime + Double(seconds)))
        onSeekTo(target)
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        showHUD(.skip(seconds: seconds), autoDismiss: true)
    }

    private func beginSpeedBoost() {
        guard !isSpeedBoosting else { return }
        isSpeedBoosting = true
        rateBeforeBoost = playbackRate
        onChangeRate(2.0)
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        showHUD(.speedBoost(2.0), autoDismiss: false)
    }

    private func endSpeedBoost() {
        guard isSpeedBoosting else { return }
        isSpeedBoosting = false
        onChangeRate(rateBeforeBoost)
        hudDismissTask?.cancel()
        withAnimation(.easeOut(duration: 0.18)) {
            hud = nil
        }
    }

    private func toggleFullscreen() {
        let next = !isFullscreen
        isFullscreen = next
        OrientationHelper.request(landscape: next, allowAutoRotateAfter: true)
        scheduleAutoHide()
    }

    private func revealControlsTemporarily() {
        withAnimation(.easeInOut(duration: 0.2)) {
            showControls = true
        }
        scheduleAutoHide()
    }

    private func scheduleAutoHide() {
        autoHideTask?.cancel()
        guard isPlaying else { return }
        autoHideTask = Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                if isPlaying && !isDraggingSlider && dragMode == .undecided {
                    withAnimation(.easeOut(duration: 0.25)) {
                        showControls = false
                    }
                }
            }
        }
    }

    private func showHUD(_ value: TheaterGestureHUD, autoDismiss: Bool) {
        hudDismissTask?.cancel()
        withAnimation(.easeInOut(duration: 0.12)) {
            hud = value
        }
        if autoDismiss {
            hudDismissTask = Task {
                try? await Task.sleep(nanoseconds: 950_000_000)
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    withAnimation(.easeOut(duration: 0.2)) {
                        hud = nil
                    }
                }
            }
        }
    }

    private func currentScreenBrightness() -> CGFloat {
        ScreenBrightnessHelper.current
    }

    private func setScreenBrightness(_ value: CGFloat) {
        ScreenBrightnessHelper.set(value)
    }

    private func rateLabel(_ rate: Float) -> String {
        if rate == floor(rate) {
            return String(format: "%.0f×", rate)
        }
        return String(format: "%.2g×", rate)
    }
}
