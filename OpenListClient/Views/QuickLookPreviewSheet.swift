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
                } else if downloader.isDownloading {
                    VStack(spacing: 14) {
                        ProgressView(value: downloader.progress)
                            .tint(.cyan)
                            .frame(width: 210)
                        Text("正在下载以预览（\(Int(downloader.progress * 100))%）")
                            .font(.subheadline.weight(.medium).monospacedDigit())
                        Text("\(Formatters.byteCount(downloader.bytesWritten)) / \(Formatters.byteCount(max(downloader.totalBytes, object.size)))")
                            .font(.caption2.monospacedDigit())
                            .foregroundColor(.secondary)
                        Button("取消") {
                            downloader.cancel()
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
                        action: { Task { await startLoading() } }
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
                        downloader.cancel()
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
            .task {
                await startLoading()
            }
            .onDisappear {
                downloader.cancel()
            }
        }
    }

    private func startLoading() async {
        errorMessage = nil
        if let provided = localFileURL ?? OfflineManager.shared.localURL(serverID: server.id, path: filePath) {
            localURL = provided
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
        }
        if targetURL == nil {
            targetURL = PathUtils.directDownloadURL(base: baseURL, path: filePath, sign: object.sign.isEmpty ? nil : object.sign)
        }
        guard let url = targetURL else {
            errorMessage = "无法解析文件地址。"
            return
        }
        let cacheKey = "\(server.id.uuidString)|\(filePath)|\(object.size)|\(Int(object.modified.timeIntervalSince1970))"
        downloader.fetch(
            key: cacheKey,
            originalFilename: object.name,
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
