import SwiftUI
import LocalAuthentication
import UIKit

struct SettingsView: View {
    @EnvironmentObject private var appState: AppState
    @ObservedObject private var lockManager = AppLockManager.shared
    @ObservedObject private var offlineManager = OfflineManager.shared
    @ObservedObject private var guardrailMonitor = ResourceGuardrailMonitor.shared

    @State private var showAddServer: Bool = false
    @State private var editingServer: ServerConfig?
    @State private var cacheSizeBytes: Int64 = 0
    @State private var previewCacheSizeBytes: Int64 = 0
    @State private var offlineSizeBytes: Int64 = 0
    @State private var cryptBlockCacheBytes: Int64 = 0
    @State private var vaultIndexStats: VaultIndexStats = VaultIndexStats(entryCount: 0, profileCount: 0, diskBytes: 0, lastUpdated: nil)
    @State private var serverLatencies: [UUID: Int?] = [:]
    @State private var isProbingServers: Bool = false
    @State private var cacheAlertTitle: String?
    @State private var showHistoryClearedAlert: Bool = false
    @State private var showClearOfflineConfirm: Bool = false
    @State private var showClearHistoryConfirm: Bool = false
    @State private var showClearFavoritesConfirm: Bool = false
    @State private var pendingDeleteServers: [ServerConfig] = []
    @State private var lockErrorTitle: String = "无法启用应用锁"
    @State private var lockErrorMessage: String?
    @State private var isAuthenticatingAppLockChange: Bool = false

    private var appVersion: String {
        let ver = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "1"
        return "\(ver) (\(build))"
    }

    private var appLockBinding: Binding<Bool> {
        Binding(
            get: { lockManager.isEnabled },
            set: { newValue in
                guard !isAuthenticatingAppLockChange else { return }
                guard newValue != lockManager.isEnabled else { return }
                if newValue {
                    let context = LAContext()
                    var err: NSError?
                    if context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &err) {
                        lockManager.isEnabled = true
                    } else {
                        lockManager.isEnabled = false
                        lockErrorTitle = "无法启用应用锁"
                        lockErrorMessage = err?.localizedDescription ?? "当前设备未启用锁屏密码或生物识别，无法开启应用锁。"
                    }
                } else {
                    authenticateToDisableAppLock()
                }
            }
        )
    }

    private func authenticateToDisableAppLock() {
        guard lockManager.isEnabled, !isAuthenticatingAppLockChange else { return }
        let context = LAContext()
        var err: NSError?
        let policy: LAPolicy = .deviceOwnerAuthentication
        guard context.canEvaluatePolicy(policy, error: &err) else {
            lockErrorTitle = "无法关闭应用锁"
            lockErrorMessage = err?.localizedDescription ?? "当前设备无法验证身份，应用锁将保持开启。"
            return
        }
        isAuthenticatingAppLockChange = true
        context.evaluatePolicy(policy, localizedReason: "验证身份以关闭 OpenList 应用锁") { success, evalError in
            Task { @MainActor in
                isAuthenticatingAppLockChange = false
                if success {
                    lockManager.isEnabled = false
                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                } else {
                    let nsError = evalError as NSError?
                    let isUserCancelled = nsError?.domain == LAErrorDomain && (
                        nsError?.code == LAError.userCancel.rawValue
                        || nsError?.code == LAError.appCancel.rawValue
                        || nsError?.code == LAError.systemCancel.rawValue
                    )
                    if !isUserCancelled {
                        lockErrorTitle = "身份验证失败"
                        lockErrorMessage = evalError?.localizedDescription ?? "未能验证身份，应用锁将保持开启。"
                    }
                }
            }
        }
    }

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            Form {
            Section {
                ForEach(appState.servers) { server in
                    HStack(spacing: 10) {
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
                                Spacer(minLength: 4)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)

                        Button {
                            editingServer = server
                        } label: {
                            Image(systemName: "info.circle")
                                .foregroundColor(.accentColor)
                                .frame(minWidth: 36, minHeight: 36)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("编辑服务器 \(server.displayName)")
                    }
                }
                .onDelete { offsets in
                    pendingDeleteServers = offsets.map { appState.servers[$0] }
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
                .pickerStyle(.navigationLink)
                Picker("内置播放引擎", selection: $appState.builtInPlayerEngine) {
                    ForEach(BuiltInPlayerEngine.allCases) { engine in
                        Text(engine.displayName).tag(engine)
                    }
                }
                .pickerStyle(.navigationLink)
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
                Toggle("应用锁（生物识别 / 密码）", isOn: appLockBinding)
                    .disabled(isAuthenticatingAppLockChange)
                Toggle("切换后台时遮罩加密内容", isOn: $lockManager.protectSwitcherSnapshotInCrypt)
                Toggle("锁屏隐藏加密音频标题", isOn: $lockManager.redactEncryptedNowPlaying)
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
                    showClearOfflineConfirm = true
                }
                .disabled(offlineSizeBytes == 0 && offlineManager.files.isEmpty)
                HStack {
                    Text("密文块缓存")
                    Spacer()
                    Text(Formatters.byteCount(cryptBlockCacheBytes))
                        .foregroundColor(.secondary)
                }
                Button("清除密文块缓存", role: .destructive) {
                    Task {
                        await CiphertextBlockStore.shared.clearEphemeralCache()
                        cryptBlockCacheBytes = await CiphertextBlockStore.shared.ephemeralDiskUsageBytes()
                        cacheAlertTitle = "已清除密文块缓存"
                    }
                }
                .disabled(cryptBlockCacheBytes == 0)
                HStack {
                    Text("加密盘本地索引")
                    Spacer()
                    Text("\(vaultIndexStats.entryCount) 项 · \(Formatters.byteCount(vaultIndexStats.diskBytes))")
                        .foregroundColor(.secondary)
                }
                Button("清空本地加密索引", role: .destructive) {
                    Task {
                        await EncryptedVaultIndex.shared.clearAll()
                        vaultIndexStats = await EncryptedVaultIndex.shared.stats()
                        cacheAlertTitle = "已清空本地加密索引"
                    }
                }
                .disabled(vaultIndexStats.entryCount == 0 && vaultIndexStats.diskBytes == 0)
                Button("清空最近观看记录", role: .destructive) {
                    showClearHistoryConfirm = true
                }
                .disabled(appState.history.isEmpty)
                Button("清空全部收藏", role: .destructive) {
                    showClearFavoritesConfirm = true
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
                HStack {
                    Text("节能与网络策略")
                    Spacer()
                    Text(guardrailMonitor.currentSnapshot.statusSummary)
                        .font(.caption)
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
            offlineSizeBytes = offlineManager.totalDiskBytes()
            Task {
                await refreshDiskUsage()
            }
        }
        .onChange(of: offlineManager.files) { _, _ in
            offlineSizeBytes = offlineManager.totalDiskBytes()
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
        .confirmationDialog(
            "确定删除选中的服务器配置吗？关联的本机密钥与加密盘配置也将一并移除。",
            isPresented: Binding(
                get: { !pendingDeleteServers.isEmpty },
                set: { if !$0 { pendingDeleteServers = [] } }
            ),
            titleVisibility: .visible
        ) {
            Button("删除服务器", role: .destructive) {
                let targets = pendingDeleteServers
                pendingDeleteServers = []
                for server in targets {
                    appState.deleteServer(server)
                }
            }
            Button("取消", role: .cancel) {
                pendingDeleteServers = []
            }
        }
        .confirmationDialog(
            "确定清空全部已下载的离线文件吗？此操作无法撤销。",
            isPresented: $showClearOfflineConfirm,
            titleVisibility: .visible
        ) {
            Button("清空离线文件", role: .destructive) {
                offlineManager.clearAll()
                offlineSizeBytes = 0
                cacheAlertTitle = "已清空全部离线文件"
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog(
            "确定清空全部最近观看记录吗？",
            isPresented: $showClearHistoryConfirm,
            titleVisibility: .visible
        ) {
            Button("清空观看记录", role: .destructive) {
                appState.clearHistory()
                showHistoryClearedAlert = true
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog(
            "确定清空全部收藏项目吗？",
            isPresented: $showClearFavoritesConfirm,
            titleVisibility: .visible
        ) {
            Button("清空全部收藏", role: .destructive) {
                appState.clearFavorites()
                cacheAlertTitle = "已清空全部收藏"
            }
            Button("取消", role: .cancel) {}
        }
        .alert(cacheAlertTitle ?? "已清除缓存", isPresented: Binding(
            get: { cacheAlertTitle != nil },
            set: { if !$0 { cacheAlertTitle = nil } }
        )) {
            Button("确定", role: .cancel) { cacheAlertTitle = nil }
        }
        .alert(lockErrorTitle, isPresented: Binding(
            get: { lockErrorMessage != nil },
            set: { if !$0 { lockErrorMessage = nil } }
        )) {
            Button("确定", role: .cancel) { lockErrorMessage = nil }
        } message: {
            Text(lockErrorMessage ?? "")
        }
        .alert("已清空最近记录", isPresented: $showHistoryClearedAlert) {
            Button("确定", role: .cancel) {}
        }
    }

    @MainActor
    private func refreshDiskUsage() async {
        let (thumbs, previews) = await Task.detached(priority: .utility) {
            (DiskImageCache.shared.diskUsageBytes(), PreviewFileCache.shared.diskUsageBytes())
        }.value
        let cryptBytes = await CiphertextBlockStore.shared.ephemeralDiskUsageBytes()
        let indexStats = await EncryptedVaultIndex.shared.stats()
        cacheSizeBytes = thumbs
        previewCacheSizeBytes = previews
        offlineSizeBytes = offlineManager.totalDiskBytes()
        cryptBlockCacheBytes = cryptBytes
        vaultIndexStats = indexStats
        guardrailMonitor.refreshNow()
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
                    req.cachePolicy = .reloadIgnoringLocalCacheData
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
