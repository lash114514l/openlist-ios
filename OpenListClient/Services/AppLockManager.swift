import Foundation
import LocalAuthentication
import SwiftUI
import UIKit

@MainActor
final class AppLockManager: ObservableObject {
    static let shared = AppLockManager()

    @Published var isEnabled: Bool {
        didSet {
            UserDefaults.standard.set(isEnabled, forKey: AppStorageKeys.appLockEnabled)
            if !isEnabled {
                isLocked = false
                isPrivacyShieldActive = false
            }
        }
    }
    @Published var isLocked: Bool = false {
        didSet {
            syncLockWindow()
            if isLocked && !oldValue {
                performLockScrub()
            }
        }
    }
    @Published var isPrivacyShieldActive: Bool = false {
        didSet {
            syncLockWindow()
        }
    }
    @Published var authError: String?
    @Published var redactEncryptedNowPlaying: Bool {
        didSet {
            UserDefaults.standard.set(redactEncryptedNowPlaying, forKey: AppStorageKeys.redactEncryptedNowPlaying)
            AudioPlayerManager.shared.refreshNowPlayingPrivacy()
        }
    }
    @Published var protectSwitcherSnapshotInCrypt: Bool {
        didSet {
            UserDefaults.standard.set(protectSwitcherSnapshotInCrypt, forKey: AppStorageKeys.protectSwitcherSnapshotInCrypt)
        }
    }
    private var activeEncryptedViewTokens: Set<UUID> = []

    /// Optional callback invoked on `@MainActor` during every AppLock lock scrub pass.
    var onLockScrub: (() -> Void)?
    private var lockScrubObservers: [UUID: () -> Void] = [:]

    var isViewingEncryptedContent: Bool {
        !activeEncryptedViewTokens.isEmpty
    }

    func setEncryptedContentActive(_ active: Bool, token: UUID) {
        if active {
            activeEncryptedViewTokens.insert(token)
        } else {
            activeEncryptedViewTokens.remove(token)
        }
    }

    @discardableResult
    func addLockScrubObserver(_ observer: @escaping () -> Void) -> UUID {
        let id = UUID()
        lockScrubObservers[id] = observer
        return id
    }

    func removeLockScrubObserver(_ id: UUID) {
        lockScrubObservers.removeValue(forKey: id)
    }

    /// Executes full Zero-VPS memory & ephemeral temp scrub on AppLock lock transition (IOS-CORE-04).
    func performLockScrub() {
        RcloneCryptEngine.clearCache()
        CryptLocalProxyServer.shared.scrubForAppLock()
        DiskImageCache.shared.clearMemoryCache()
        PreviewFileCache.shared.purgeCryptTempFiles()
        onLockScrub?()
        for observer in lockScrubObservers.values {
            observer()
        }
        Task {
            await EncryptedVaultIndex.shared.lockMemoryCache()
        }
    }

    private var lockWindow: UIWindow?
    private var isAuthenticating: Bool = false

    var biometryPrompt: (title: String, icon: String) {
        let context = LAContext()
        var err: NSError?
        _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &err)
        switch context.biometryType {
        case .faceID:
            return ("使用面容 ID / 密码解锁", "faceid")
        case .touchID:
            return ("使用触控 ID / 密码解锁", "touchid")
        case .opticID:
            return ("使用视控 ID / 密码解锁", "opticid")
        case .none:
            return ("使用设备密码解锁", "lock.open.fill")
        @unknown default:
            return ("使用设备密码解锁", "lock.open.fill")
        }
    }

    private init() {
        let enabled = UserDefaults.standard.bool(forKey: AppStorageKeys.appLockEnabled)
        isEnabled = enabled
        isLocked = enabled
        redactEncryptedNowPlaying = UserDefaults.standard.object(forKey: AppStorageKeys.redactEncryptedNowPlaying) as? Bool ?? true
        protectSwitcherSnapshotInCrypt = UserDefaults.standard.object(forKey: AppStorageKeys.protectSwitcherSnapshotInCrypt) as? Bool ?? true
    }

    func handleScenePhase(_ phase: ScenePhase) {
        switch phase {
        case .background:
            if isEnabled {
                lockIfNeeded()
                isPrivacyShieldActive = false
            } else if protectSwitcherSnapshotInCrypt && isViewingEncryptedContent {
                isPrivacyShieldActive = true
            } else {
                isPrivacyShieldActive = false
            }
        case .inactive:
            if (isEnabled && !isLocked) || (protectSwitcherSnapshotInCrypt && isViewingEncryptedContent) {
                isPrivacyShieldActive = true
            }
        case .active:
            isPrivacyShieldActive = false
            syncLockWindow()
            if isEnabled && isLocked && !isAuthenticating {
                authenticate()
            }
        @unknown default:
            break
        }
    }

    func lockIfNeeded() {
        if isEnabled {
            let wasLocked = isLocked
            isLocked = true
            authError = nil
            syncLockWindow()
            if wasLocked {
                performLockScrub()
            }
        }
    }

    /// Presents the lock/privacy overlay in a dedicated top-level UIWindow so it always covers
    /// SwiftUI sheets and fullScreenCovers (video player, image gallery, PDF viewer, etc.).
    func syncLockWindow() {
        let shouldShowOverlay = isLocked || isPrivacyShieldActive
        if shouldShowOverlay {
            if let existing = lockWindow {
                existing.isHidden = false
                if isLocked {
                    existing.makeKeyAndVisible()
                }
                return
            }
            let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            let activeScene = scenes.first {
                $0.activationState == .foregroundActive || $0.activationState == .foregroundInactive
            }
            guard let scene = activeScene ?? scenes.first else {
                return
            }
            let window = UIWindow(windowScene: scene)
            window.windowLevel = UIWindow.Level.alert + 1
            let host = UIHostingController(rootView: AppLockOverlayView(lockManager: self))
            host.view.backgroundColor = .clear
            window.rootViewController = host
            if isLocked {
                window.makeKeyAndVisible()
            } else {
                window.isHidden = false
            }
            lockWindow = window
        } else if let existing = lockWindow {
            let scene = existing.windowScene
            existing.isHidden = true
            existing.rootViewController = nil
            lockWindow = nil
            if let mainWindow = scene?.windows.first(where: { $0 !== existing && !$0.isHidden }) {
                mainWindow.makeKey()
            }
        }
    }

    func authenticate(userInitiated: Bool = false) {
        guard isEnabled else {
            isLocked = false
            return
        }
        guard userInitiated || UIApplication.shared.applicationState == .active else {
            return
        }
        guard !isAuthenticating else { return }
        isAuthenticating = true

        let context = LAContext()
        var error: NSError?
        let policy: LAPolicy = .deviceOwnerAuthentication

        guard context.canEvaluatePolicy(policy, error: &error) else {
            isAuthenticating = false
            if let nsError = error,
               nsError.domain == LAErrorDomain,
               nsError.code == LAError.passcodeNotSet.rawValue {
                authError = "此设备未设置锁屏密码或生物识别。"
                isLocked = false
            } else {
                // Fail closed on all other policy evaluation errors
                authError = error?.localizedDescription ?? "无法验证身份，请稍后重试。"
            }
            return
        }

        context.evaluatePolicy(policy, localizedReason: "解锁 OpenList 客户端以访问您的媒体库") { success, evalError in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.isAuthenticating = false
                if success {
                    self.isLocked = false
                    self.isPrivacyShieldActive = false
                    self.authError = nil
                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                } else {
                    self.authError = evalError?.localizedDescription
                }
            }
        }
    }
}

struct AppLockOverlayView: View {
    @ObservedObject var lockManager: AppLockManager

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            if lockManager.isLocked {
                let prompt = lockManager.biometryPrompt
                VStack(spacing: 20) {
                    Image(systemName: "lock.shield.fill")
                        .font(.system(size: 52))
                        .foregroundStyle(
                            LinearGradient(
                                colors: [.accentColor, .cyan],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            )
                        )
                        .frame(width: 96, height: 96)
                        .adaptiveGlassCircle()

                    Text("OpenList 已锁定")
                        .font(.title3.bold())

                    if let authError = lockManager.authError {
                        Text(authError)
                            .font(.caption)
                            .foregroundColor(.secondary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 24)
                    }

                    Button {
                        lockManager.authenticate(userInitiated: true)
                    } label: {
                        Label(prompt.title, systemImage: prompt.icon)
                            .fontWeight(.semibold)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                    }
                    .adaptiveGlassButton(prominent: true)
                }
                .padding(32)
                .specularCard(cornerRadius: 28)
                .padding(.horizontal, 28)
            } else {
                Image(systemName: "lock.shield.fill")
                    .font(.system(size: 48))
                    .foregroundStyle(
                        LinearGradient(
                            colors: [.accentColor, .cyan],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
                    .frame(width: 92, height: 92)
                    .adaptiveGlassCircle()
            }
        }
        .onAppear {
            if lockManager.isLocked && UIApplication.shared.applicationState == .active {
                lockManager.authenticate()
            }
        }
    }
}
