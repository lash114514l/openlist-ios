import SwiftUI
import QuickLook

struct QuickLookPreviewSheet: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let filePath: String
    let object: OpenListObject
    let directURLOverride: URL?
    let localFileURL: URL?

    @StateObject private var downloader = PreviewDownloader()
    @State private var localURL: URL?
    @State private var errorMessage: String?
    @State private var showShare: Bool = false
    @State private var loadTask: Task<Void, Never>?
    @State private var isDecryptingCrypt: Bool = false
    @State private var cryptProgress: Double = 0
    @State private var cryptBytesWritten: Int64 = 0
    @State private var cryptTotalBytes: Int64 = 0
    @State private var ephemeralCryptURL: URL?

    init(
        server: ServerConfig,
        filePath: String,
        object: OpenListObject,
        directURLOverride: URL? = nil,
        localFileURL: URL? = nil
    ) {
        self.server = server
        self.filePath = filePath
        self.object = object
        self.directURLOverride = directURLOverride
        self.localFileURL = localFileURL
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                if let localURL {
                    QLPreviewControllerWrapper(url: localURL, title: object.name)
                        .ignoresSafeArea(edges: .bottom)
                } else if downloader.isDownloading || isDecryptingCrypt {
                    let activeProgress = isDecryptingCrypt ? cryptProgress : downloader.progress
                    let activeWritten = isDecryptingCrypt ? cryptBytesWritten : downloader.bytesWritten
                    let activeTotal = isDecryptingCrypt ? cryptTotalBytes : downloader.totalBytes
                    VStack(spacing: 14) {
                        ProgressView(value: activeProgress)
                            .tint(.cyan)
                            .frame(width: 210)
                        Text(isDecryptingCrypt
                             ? "正在解密下载（\(Int(activeProgress * 100))%）"
                             : "正在下载以预览（\(Int(activeProgress * 100))%）")
                            .font(.subheadline.weight(.medium).monospacedDigit())
                        Text("\(Formatters.byteCount(activeWritten)) / \(Formatters.byteCount(max(activeTotal, object.size)))")
                            .font(.caption2.monospacedDigit())
                            .foregroundColor(.secondary)
                        Button("取消") {
                            cancelLoading()
                            dismiss()
                        }
                        .adaptiveGlassButton(prominent: false)
                    }
                    .padding(24)
                    .adaptiveGlassRect(cornerRadius: 22)
                } else if let errorMessage {
                    EmptyStateView(
                        systemImage: "doc.badge.gearshape",
                        title: "无法预览",
                        description: errorMessage,
                        actionTitle: "重试",
                        action: { triggerLoad() }
                    )
                } else {
                    ProgressView("正在准备文件...")
                }
            }
            .navigationTitle(object.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") {
                        cancelLoading()
                        dismiss()
                    }
                }
                if localURL != nil {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button {
                            showShare = true
                        } label: {
                            Image(systemName: "square.and.arrow.up")
                        }
                    }
                }
            }
            .sheet(isPresented: $showShare) {
                if let localURL {
                    ActivityShareSheet(items: [localURL])
                }
            }
            .onAppear {
                triggerLoad()
            }
            .onDisappear {
                cancelLoading()
            }
        }
    }

    private func triggerLoad() {
        loadTask?.cancel()
        loadTask = Task { await startLoading() }
    }

    private func cancelLoading() {
        loadTask?.cancel()
        loadTask = nil
        isDecryptingCrypt = false
        downloader.cancel()
        cleanupEphemeralCryptFile()
    }

    private func cleanupEphemeralCryptFile() {
        if let url = ephemeralCryptURL {
            PreviewFileCache.shared.removeEphemeralFile(at: url)
            ephemeralCryptURL = nil
        }
    }

    private func startLoading() async {
        errorMessage = nil
        if let provided = localFileURL ?? OfflineManager.shared.localURL(serverID: server.id, path: filePath) {
            cleanupEphemeralCryptFile()
            localURL = provided
            return
        }

        let safeFilename = PreviewFileCache.sanitizeFilename(object.name)
        let cacheKey = "\(server.id.uuidString)|\(filePath)|\(object.size)|\(Int(object.modified.timeIntervalSince1970))"

        // Direct rclone Crypt decryption into an ephemeral crypt-tmp file (never persistent PreviewFileCache).
        if directURLOverride == nil, let ctx = appState.cryptContext(for: server, path: filePath) {
            cleanupEphemeralCryptFile()
            isDecryptingCrypt = true
            cryptProgress = 0
            cryptBytesWritten = 0
            cryptTotalBytes = max(0, object.size)
            let throttle = ProgressThrottle(minInterval: 0.12)
            var tempURL: URL?
            do {
                let ephemeralURL = try PreviewFileCache.shared.makeEphemeralCryptURL(fileName: safeFilename)
                tempURL = ephemeralURL
                _ = try await CryptLocalProxyServer.shared.downloadDecryptedToFile(
                    server: ctx.server,
                    adminToken: ctx.adminToken,
                    virtualPath: filePath,
                    filename: safeFilename,
                    destinationURL: ephemeralURL,
                    profile: ctx.profile,
                    password: ctx.password,
                    salt: ctx.salt,
                    onProgress: { written, total in
                        let force = total > 0 && written >= total
                        guard throttle.shouldEmit(taskID: 1, force: force) else { return }
                        Task { @MainActor in
                            cryptBytesWritten = written
                            cryptTotalBytes = total
                            if total > 0 {
                                cryptProgress = min(1.0, max(0.0, Double(written) / Double(total)))
                            }
                        }
                    }
                )
                guard !Task.isCancelled else {
                    PreviewFileCache.shared.removeEphemeralFile(at: ephemeralURL)
                    isDecryptingCrypt = false
                    return
                }
                isDecryptingCrypt = false
                cleanupEphemeralCryptFile()
                ephemeralCryptURL = ephemeralURL
                localURL = ephemeralURL
            } catch is CancellationError {
                PreviewFileCache.shared.removeEphemeralFile(at: tempURL)
                isDecryptingCrypt = false
            } catch {
                PreviewFileCache.shared.removeEphemeralFile(at: tempURL)
                isDecryptingCrypt = false
                if !Task.isCancelled {
                    errorMessage = "解密下载失败：\(error.localizedDescription)"
                }
            }
            return
        }

        guard let baseURL = server.baseURL else {
            errorMessage = "服务器地址无效。"
            return
        }
        var targetURL = directURLOverride
        if targetURL == nil, let api = appState.api(for: server) {
            let folderPwd = appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: filePath))
            if let info = try? await api.getFile(path: filePath, password: folderPwd), !info.rawURL.isEmpty {
                targetURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
            }
            guard !Task.isCancelled else { return }
        }
        if targetURL == nil {
            targetURL = PathUtils.directDownloadURL(base: baseURL, path: filePath, sign: object.sign.isEmpty ? nil : object.sign)
        }
        guard !Task.isCancelled else { return }
        guard let url = targetURL else {
            errorMessage = "无法解析文件地址。"
            return
        }
        downloader.fetch(
            key: cacheKey,
            originalFilename: safeFilename,
            url: url,
            serverBase: baseURL,
            token: appState.token(for: server)
        ) { result in
            switch result {
            case .success(let storedURL):
                localURL = storedURL
            case .failure(let err):
                errorMessage = err.localizedDescription
            }
        }
    }
}

private struct QLPreviewControllerWrapper: UIViewControllerRepresentable {
    let url: URL
    let title: String

    func makeCoordinator() -> Coordinator {
        Coordinator(url: url, title: title)
    }

    func makeUIViewController(context: Context) -> QLPreviewController {
        let controller = QLPreviewController()
        controller.dataSource = context.coordinator
        return controller
    }

    func updateUIViewController(_ uiViewController: QLPreviewController, context: Context) {
        if context.coordinator.url != url {
            context.coordinator.url = url
            context.coordinator.title = title
            uiViewController.reloadData()
        }
    }

    final class Coordinator: NSObject, QLPreviewControllerDataSource {
        var url: URL
        var title: String

        init(url: URL, title: String) {
            self.url = url
            self.title = title
        }

        func numberOfPreviewItems(in controller: QLPreviewController) -> Int { 1 }

        func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> QLPreviewItem {
            PreviewItemWrapper(url: url, title: title)
        }
    }

    final class PreviewItemWrapper: NSObject, QLPreviewItem {
        let previewItemURL: URL?
        let previewItemTitle: String?

        init(url: URL, title: String) {
            self.previewItemURL = url
            self.previewItemTitle = title
        }
    }
}
