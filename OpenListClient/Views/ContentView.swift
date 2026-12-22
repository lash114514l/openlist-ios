import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var appState: AppState
    @ObservedObject private var audioManager = AudioPlayerManager.shared
    @ObservedObject private var lockManager = AppLockManager.shared
    @Environment(\.scenePhase) private var scenePhase
    @State private var selectedTab: Int = 0

    var body: some View {
        Group {
            if let server = appState.activeServer {
                mainTabView(server: server)
            } else {
                NavigationStack {
                    ServerSetupView(editingServer: nil, isInitialSetup: true)
                }
            }
        }
        .onAppear {
            lockManager.syncLockWindow()
            AppLogger.shared.info("App", "ContentView appear servers=\(appState.servers.count) history=\(appState.history.count) favorites=\(appState.favorites.count)")
        }
        .onChange(of: scenePhase) { _, newPhase in
            if newPhase == .background {
                lockManager.lockIfNeeded()
            } else if newPhase == .active {
                lockManager.syncLockWindow()
            }
        }
        .sheet(isPresented: $audioManager.showExpandedSheet) {
            ExpandedAudioPlayerSheet()
                .presentationDetents([.large])
        }
    }

    @ViewBuilder
    private func mainTabView(server: ServerConfig) -> some View {
        if #available(iOS 26.0, *) {
            TabView(selection: $selectedTab) {
                Tab("浏览", systemImage: "folder.fill", value: 0) {
                    NavigationStack {
                        BrowserView(server: server, path: PathUtils.normalizePath(server.rootPath))
                    }
                    .id(server.id)
                }

                Tab("最近", systemImage: "clock.fill", value: 1) {
                    NavigationStack {
                        RecentView()
                    }
                }

                Tab("设置", systemImage: "gearshape.fill", value: 2) {
                    NavigationStack {
                        SettingsView()
                    }
                }

                Tab(value: 3, role: .search) {
                    GlobalSearchView(server: server, startParent: PathUtils.normalizePath(server.rootPath), showCloseButton: false)
                }
            }
            .adaptiveTabBarMinimize()
            .modifier(OptionalBottomAudioAccessory(show: audioManager.currentTrack != nil))
        } else {
            let baseTabs = TabView(selection: $selectedTab) {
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
            ZStack(alignment: .bottom) {
                baseTabs
                if audioManager.currentTrack != nil {
                    MiniAudioPlayerBar()
                        .adaptiveGlassCapsule(interactive: true)
                        .padding(.horizontal, 14)
                        .padding(.bottom, 58)
                }
            }
        }
    }
}

@available(iOS 26.0, *)
private struct OptionalBottomAudioAccessory: ViewModifier {
    let show: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        if show {
            content.tabViewBottomAccessory {
                MiniAudioPlayerBar()
            }
        } else {
            content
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
