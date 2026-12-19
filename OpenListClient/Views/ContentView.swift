import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var appState: AppState
    @State private var selectedTab: Int = 0

    var body: some View {
        Group {
            if let server = appState.activeServer {
                TabView(selection: $selectedTab) {
                    NavigationStack {
                        BrowserView(server: server, path: PathUtils.normalizePath(server.rootPath))
                    }
                    .id(server.id)
                    .tabItem {
                        Label("浏览", systemImage: "folder.fill")
                    }
                    .tag(0)

                    NavigationStack {
                        RecentView()
                    }
                    .tabItem {
                        Label("最近", systemImage: "clock.fill")
                    }
                    .tag(1)

                    NavigationStack {
                        SettingsView()
                    }
                    .tabItem {
                        Label("设置", systemImage: "gearshape.fill")
                    }
                    .tag(2)
                }
                .adaptiveTabBarMinimize()
            } else {
                NavigationStack {
                    ServerSetupView(editingServer: nil, isInitialSetup: true)
                }
            }
        }
    }
}

struct EmptyStateView: View {
    let systemImage: String
    let title: String
    let description: String
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 16) {
            ZStack {
                Image(systemName: systemImage)
                    .font(.system(size: 36, weight: .light))
                    .foregroundStyle(
                        LinearGradient(
                            colors: [.accentColor, Color(red: 0.12, green: 0.76, blue: 0.80)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
            }
            .frame(width: 78, height: 78)
            .adaptiveGlassCircle(interactive: false)

            VStack(spacing: 6) {
                Text(title)
                    .font(.headline)
                    .foregroundColor(.primary)
                Text(description)
                    .font(.subheadline)
                    .foregroundColor(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 12)
            }

            if let actionTitle, let action {
                Button(actionTitle, action: action)
                    .adaptiveGlassButton(prominent: true)
                    .padding(.top, 4)
            }
        }
        .padding(.vertical, 34)
        .padding(.horizontal, 24)
        .specularCard(cornerRadius: 24)
        .padding(.horizontal, 28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
