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
        VStack(spacing: 14) {
            Image(systemName: systemImage)
                .font(.system(size: 46, weight: .light))
                .foregroundColor(.secondary)
            Text(title)
                .font(.headline)
                .foregroundColor(.primary)
            Text(description)
                .font(.subheadline)
                .foregroundColor(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)
            if let actionTitle, let action {
                Button(actionTitle, action: action)
                    .buttonStyle(.borderedProminent)
                    .padding(.top, 4)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(.vertical, 48)
    }
}
