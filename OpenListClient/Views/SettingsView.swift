import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var appState: AppState
    @ObservedObject private var lockManager = AppLockManager.shared

    @State private var showAddServer: Bool = false
    @State private var editingServer: ServerConfig?
    @State private var cacheSizeBytes: Int64 = 0
    @State private var previewCacheSizeBytes: Int64 = 0
    @State private var offlineSizeBytes: Int64 = 0
    @State private var serverLatencies: [UUID: Int?] = [:]
    @State private var isProbingServers: Bool = false
    @State private var cacheAlertTitle: String?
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
                                        if let entry = serverLatencies[server.id] {
                                            if let ms = entry {
                                                Text("· \(ms) ms")
                                                    .foregroundColor(ms < 200 ? .green : (ms < 600 ? .orange : .red))
                                            } else {
                                                Text("· 离线")
                                                    .foregroundColor(.red)
                                            }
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
                    let targets = offsets.map { appState.servers[$0] }
                    for server in targets {
                        appState.deleteServer(server)
                    }
                }

                Button {
                    showAddServer = true
                } label: {
                    Label("添加服务器", systemImage: "plus.circle.fill")
                }

                if !appState.servers.isEmpty {
                    Button {
                        Task { await probeAllServers() }
                    } label: {
                        HStack {
                            Label("检测服务器连通性与延迟", systemImage: "waveform.path.ecg")
                            Spacer()
                            if isProbingServers {
                                ProgressView()
                            }
                        }
                    }
                    .disabled(isProbingServers)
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
                Picker("内置播放引擎", selection: $appState.builtInPlayerEngine) {
                    ForEach(BuiltInPlayerEngine.allCases) { engine in
                        Text(engine.displayName).tag(engine)
                    }
                }
                Toggle("自动续播上次进度", isOn: $appState.autoResumePlayback)
                Toggle("自动连播下一集", isOn: $appState.autoPlayNext)
                Toggle("播放失败时自动尝试服务端转码", isOn: $appState.autoTryTranscode)
                Toggle("自动加载同目录 SRT / VTT 字幕", isOn: $appState.autoLoadSubtitles)
                Picker("字幕字号", selection: $appState.subtitleFontScale) {
                    Text("小").tag(0.85)
                    Text("标准").tag(1.0)
                    Text("大").tag(1.2)
                    Text("超大").tag(1.4)
                }
                Picker("幻灯片切换间隔", selection: $appState.slideshowIntervalSeconds) {
                    Text("3 秒").tag(3.0)
                    Text("4 秒").tag(4.0)
                    Text("6 秒").tag(6.0)
                    Text("8 秒").tag(8.0)
                }
            } header: {
                Text("播放与画廊")
            } footer: {
                Text("AetherEngine 基于 FFmpeg 解复用 + VideoToolbox 硬解 + AVPlayer 呈现，支持 MKV / AVI / FLV / TS / AV1 / HDR10 / HDR10+ / 杜比视界 / Atmos / ASS / PGS 字幕，保留原生画中画与 AirPlay，并可通过 IOReader 直接对接 Crypt 解密流。播放页菜单内可随时一键切换回系统 AVPlayer。")
            }

            Section {
                Toggle("同名图片自动作为视频封面", isOn: $appState.pairSiblingVideoCovers)
                Toggle("无封面时客户端自动抽帧", isOn: $appState.autoExtractVideoCover)

                Picker("本地抽帧位置", selection: $appState.videoThumbFraction) {
                    Text("10% 处").tag(0.1)
                    Text("25% 处").tag(0.25)
                    Text("50% 处").tag(0.5)
                }
                .disabled(!appState.autoExtractVideoCover)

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
                        appState.bumpThumbRefreshVersion()
                        try? await Task.sleep(nanoseconds: 250_000_000)
                        let bytes = await Task.detached(priority: .utility) {
                            DiskImageCache.shared.diskUsageBytes()
                        }.value
                        cacheSizeBytes = bytes
                        cacheAlertTitle = "已清除封面缓存"
                    }
                }
                .disabled(cacheSizeBytes == 0)
            } header: {
                Text("视频封面预览")
            } footer: {
                Text("优先加载 OpenList 返回的 thumb 封面（本地存储需开启 thumbnail 并使用 -ffmpeg 镜像）。当服务端未提供封面时，客户端会对 MP4/MOV/M4V 视频异步抽取一帧并缓存到本地磁盘。")
            }

            Section {
                Picker("文本/代码默认字号", selection: $appState.textPreviewFontSize) {
                    Text("11 pt").tag(11.0)
                    Text("13 pt（标准）").tag(13.0)
                    Text("15 pt").tag(15.0)
                    Text("17 pt").tag(17.0)
                }
                Toggle("文本默认自动换行", isOn: $appState.textPreviewWrapLines)
                Toggle("HTML/SVG 预览默认启用 JS", isOn: $appState.allowWebPreviewJS)

                HStack {
                    Text("文档与预览缓存")
                    Spacer()
                    Text(Formatters.byteCount(previewCacheSizeBytes))
                        .foregroundColor(.secondary)
                }

                Button("清除文档预览缓存", role: .destructive) {
                    PreviewFileCache.shared.clearAll()
                    previewCacheSizeBytes = 0
                    cacheAlertTitle = "已清除文档预览缓存"
                }
                .disabled(previewCacheSizeBytes == 0)
            } header: {
                Text("文件预览")
            } footer: {
                Text("支持 PDF（PDFKit）、Office/iWork/3D USDZ（QuickLook）、TXT/代码/JSON/Plist/Markdown（含 GB18030 与大文件分片）、HTML/SVG（默认禁用 JS 沙箱）及压缩包在线浏览与漫画模式。")
            }

            Section {
                Toggle("面容 ID / 密码应用锁", isOn: $lockManager.isEnabled)
                Toggle("允许蜂窝网络离线下载", isOn: $appState.allowsCellularOfflineDownload)
                Toggle("后台下载完成时通知", isOn: $appState.notifyDownloadComplete)
                NavigationLink {
                    CryptSettingsView()
                } label: {
                    HStack {
                        Label("加密盘直连本地解密", systemImage: "lock.open.fill")
                        Spacer()
                        let count = appState.cryptProfiles.filter(\.isEnabled).count
                        if count > 0 {
                            Text("\(count) 个已启用")
                                .font(.caption)
                                .foregroundColor(.green)
                        }
                    }
                }
                HStack {
                    Text("离线媒体缓存")
                    Spacer()
                    Text(Formatters.byteCount(offlineSizeBytes))
                        .foregroundColor(.secondary)
                }
                Button("清空全部离线文件", role: .destructive) {
                    OfflineManager.shared.clearAll()
                    offlineSizeBytes = 0
                }
                .disabled(offlineSizeBytes == 0)
                Button("清空最近观看记录", role: .destructive) {
                    appState.clearHistory()
                    showHistoryClearedAlert = true
                }
                .disabled(appState.history.isEmpty)
                Button("清空全部收藏", role: .destructive) {
                    appState.clearFavorites()
                }
                .disabled(appState.favorites.isEmpty)
            } header: {
                Text("隐私、离线与数据")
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
                    Text("iOS 17.4（iOS 26 启用液态玻璃）")
                        .foregroundColor(.secondary)
                }
                NavigationLink {
                    LogViewerView()
                } label: {
                    Label("运行日志（诊断排查）", systemImage: "doc.text.magnifyingglass")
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
            offlineSizeBytes = OfflineManager.shared.totalDiskBytes()
            Task {
                await refreshDiskUsage()
            }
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
        .alert(cacheAlertTitle ?? "已清除缓存", isPresented: Binding(
            get: { cacheAlertTitle != nil },
            set: { if !$0 { cacheAlertTitle = nil } }
        )) {
            Button("确定", role: .cancel) { cacheAlertTitle = nil }
        }
        .alert("已清空最近记录", isPresented: $showHistoryClearedAlert) {
            Button("确定", role: .cancel) {}
        }
    }

    private func refreshDiskUsage() async {
        let (thumbs, previews) = await Task.detached(priority: .utility) {
            (DiskImageCache.shared.diskUsageBytes(), PreviewFileCache.shared.diskUsageBytes())
        }.value
        cacheSizeBytes = thumbs
        previewCacheSizeBytes = previews
        offlineSizeBytes = OfflineManager.shared.totalDiskBytes()
    }

    private func probeAllServers() async {
        isProbingServers = true
        defer { isProbingServers = false }
        let servers = appState.servers
        await withTaskGroup(of: (UUID, Int?).self) { group in
            for server in servers {
                group.addTask {
                    guard let base = server.baseURL,
                          let pingURL = PathUtils.apiURL(base: base, endpoint: "/ping") else {
                        return (server.id, nil)
                    }
                    let start = Date()
                    var req = URLRequest(url: pingURL)
                    req.timeoutInterval = 8
                    if let (_, resp) = try? await URLSession.shared.data(for: req),
                       let http = resp as? HTTPURLResponse,
                       (200...299).contains(http.statusCode) {
                        return (server.id, Int(Date().timeIntervalSince(start) * 1000))
                    }
                    return (server.id, nil)
                }
            }
            for await (id, latency) in group {
                serverLatencies[id] = .some(latency)
            }
        }
    }
}
