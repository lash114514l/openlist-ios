import Foundation
import LocalAuthentication
import SwiftUI

@MainActor
final class AppLockManager: ObservableObject {
    static let shared = AppLockManager()

    @Published var isEnabled: Bool {
        didSet {
            UserDefaults.standard.set(isEnabled, forKey: "openlist.appLockEnabled")
            if !isEnabled {
                isLocked = false
            }
        }
    }
    @Published var isLocked: Bool = false
    @Published var authError: String?

    private init() {
        let enabled = UserDefaults.standard.bool(forKey: "openlist.appLockEnabled")
        isEnabled = enabled
        isLocked = enabled
    }

    func lockIfNeeded() {
        if isEnabled {
            isLocked = true
            authError = nil
        }
    }

    func authenticate() {
        guard isEnabled else {
            isLocked = false
            return
        }
        let context = LAContext()
        var error: NSError?
        let policy: LAPolicy = context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error)
            ? .deviceOwnerAuthentication
            : .deviceOwnerAuthenticationWithBiometrics

        guard context.canEvaluatePolicy(policy, error: &error) else {
            authError = error?.localizedDescription ?? "此设备未设置锁屏密码或生物识别。"
            isLocked = false
            return
        }

        context.evaluatePolicy(policy, localizedReason: "解锁 OpenList 客户端以访问您的媒体库") { success, evalError in
            Task { @MainActor [weak self] in
                if success {
                    self?.isLocked = false
                    self?.authError = nil
                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                } else {
                    self?.authError = evalError?.localizedDescription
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
                    lockManager.authenticate()
                } label: {
                    Label("使用面容 / 密码解锁", systemImage: "faceid")
                        .fontWeight(.semibold)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                }
                .adaptiveGlassButton(prominent: true)
            }
            .padding(32)
            .specularCard(cornerRadius: 28)
            .padding(.horizontal, 28)
        }
        .onAppear {
            lockManager.authenticate()
        }
    }
}
