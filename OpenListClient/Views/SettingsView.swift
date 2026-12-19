import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var appState: AppState

    @State private var showAddServer: Bool = false
    @State private var editingServer: ServerConfig?
    @State private var cacheSizeBytes: Int64 = 0
    @State private var showCacheClearedAlert: Bool = false
    @State private var showHistoryClearedAlert: Bool = false

    private var appVersion: String {
        let ver = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "1"
        return "\(ver) (\(build))"
    }

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            Form {
            Section {
                ForEach(appState.servers) { server in
                    HStack {
                        Button {
                            appState.selectServer(server)
                        } label: {
                            HStack(spacing: 10) {
                                Image(systemName: server.id == appState.activeServer?.id ? "checkmark.circle.fill" : "circle")
                                    .foregroundColor(server.id == appState.activeServer?.id ? .accentColor : .secondary)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(server.displayName)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundColor(.primary)
                                    Text(server.baseURLString)
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                        .lineLimit(1)
                                    HStack(spacing: 6) {
                                        Text(server.authMode.displayName)
                                        if let ver = server.serverVersion, !ver.isEmpty {
                                            Text("· \(ver)")
                                        }
                                    }
                                    .font(.caption2)
                                    .foregroundColor(.secondary)
                                }
                            }
                        }
                        .buttonStyle(.plain)

                        Spacer()

                        Button {
                            editingServer = server
                        } label: {
                            Image(systemName: "info.circle")
                                .foregroundColor(.accentColor)
                        }
                        .buttonStyle(.borderless)
                    }
                }
                .onDelete { offsets in
                    for idx in offsets {
                        appState.deleteServer(appState.servers[idx])
                    }
                }

                Button {
                    showAddServer = true
                } label: {
                    Label("添加服务器", systemImage: "plus.circle.fill")
                }
            } header: {
                Text("OpenList 服务器")
            }

            Section {
                Picker("默认播放器", selection: $appState.preferredPlayer) {
                    ForEach(ExternalPlayerApp.allCases) { playerApp in
                        Text(playerApp.displayName).tag(playerApp)
                    }
                }
                Toggle("自动续播上次进度", isOn: $appState.autoResumePlayback)
            } header: {
                Text("播放")
            } footer: {
                Text("内置 AVPlayer 支持 MP4 / MOV / M4V / HLS 硬解、画中画与倍速；MKV / AVI 等格式建议通过 Infuse / VLC / SenPlayer 打开。")
            }

            Section {
                Toggle("无封面时客户端自动抽帧", isOn: $appState.autoExtractVideoCover)

                HStack {
                    Text("封面磁盘缓存")
                    Spacer()
                    Text(Formatters.byteCount(cacheSizeBytes))
                        .foregroundColor(.secondary)
                }

                Button("清除封面缓存", role: .destructive) {
                    DiskImageCache.shared.clearAll()
                    Task {
                        await ThumbnailLoader.shared.resetFailures()
                        try? await Task.sleep(nanoseconds: 250_000_000)
                        cacheSizeBytes = DiskImageCache.shared.diskUsageBytes()
                        showCacheClearedAlert = true
                    }
                }
            } header: {
                Text("视频封面预览")
            } footer: {
                Text("优先加载 OpenList 返回的 thumb 封面（本地存储需开启 thumbnail 并使用 -ffmpeg 镜像）。当服务端未提供封面时，客户端会对 MP4/MOV/M4V 视频异步抽取一帧并缓存到本地磁盘。")
            }

            Section {
                Button("清空最近观看记录", role: .destructive) {
                    appState.clearHistory()
                    showHistoryClearedAlert = true
                }
                .disabled(appState.history.isEmpty)
            } header: {
                Text("历史记录")
            }

            Section {
                HStack {
                    Text("界面风格")
                    Spacer()
                    Text("Liquid Glass (iOS 26+)")
                        .foregroundColor(.secondary)
                }
                HStack {
                    Text("版本")
                    Spacer()
                    Text(appVersion)
                        .foregroundColor(.secondary)
                }
                HStack {
                    Text("最低系统要求")
                    Spacer()
                    Text("iOS 16.0（iOS 26 启用液态玻璃）")
                        .foregroundColor(.secondary)
                }
            } header: {
                Text("关于")
            }
        }
        .scrollContentBackground(.hidden)
        .adaptiveSoftScrollEdge()
        }
        .navigationTitle("设置")
        .onAppear {
            cacheSizeBytes = DiskImageCache.shared.diskUsageBytes()
        }
        .sheet(isPresented: $showAddServer) {
            NavigationStack {
                ServerSetupView(editingServer: nil, isInitialSetup: false)
            }
        }
        .sheet(item: $editingServer) { server in
            NavigationStack {
                ServerSetupView(editingServer: server, isInitialSetup: false)
            }
        }
        .alert("已清除封面缓存", isPresented: $showCacheClearedAlert) {
            Button("确定", role: .cancel) {}
        }
        .alert("已清空最近记录", isPresented: $showHistoryClearedAlert) {
            Button("确定", role: .cancel) {}
        }
    }
}
