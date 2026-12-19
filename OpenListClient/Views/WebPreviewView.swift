import SwiftUI
import WebKit

struct WebPreviewView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let filePath: String
    let object: OpenListObject
    let directURLOverride: URL?
    let localFileURL: URL?

    @State private var htmlContent: String?
    @State private var baseURLForRelativeAssets: URL?
    @State private var isLoading: Bool = true
    @State private var errorMessage: String?
    @State private var allowJavaScript: Bool = false
    @State private var showSourceSheet: Bool = false
    @State private var showShare: Bool = false
    @State private var shareURL: URL?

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
                Color(.systemBackground).ignoresSafeArea()

                if isLoading {
                    ProgressView("正在加载网页预览...")
                } else if let errorMessage {
                    EmptyStateView(
                        systemImage: "globe",
                        title: "无法预览",
                        description: errorMessage,
                        actionTitle: "重试",
                        action: { Task { await loadWebContent() } }
                    )
                } else if let htmlContent {
                    VStack(spacing: 0) {
                        HStack(spacing: 8) {
                            Image(systemName: allowJavaScript ? "exclamationmark.shield.fill" : "lock.shield.fill")
                                .foregroundColor(allowJavaScript ? .orange : .green)
                                .font(.caption)
                            Text(allowJavaScript ? "已启用 JavaScript（仅对可信文件开启）" : "沙箱安全模式：已禁用 JavaScript")
                                .font(.caption2)
                                .foregroundColor(.secondary)
                            Spacer()
                            Button(allowJavaScript ? "禁用" : "启用") {
                                allowJavaScript.toggle()
                            }
                            .font(.caption2.bold())
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 7)
                        .background(.ultraThinMaterial)

                        SandboxedWebView(
                            content: htmlContent,
                            isSVG: object.fileExtension == "svg",
                            baseURL: baseURLForRelativeAssets,
                            allowJavaScript: allowJavaScript
                        )
                        .id(allowJavaScript)
                        .ignoresSafeArea(edges: .bottom)
                    }
                }
            }
            .navigationTitle(object.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Menu {
                        Button {
                            showSourceSheet = true
                        } label: {
                            Label("查看源码", systemImage: "chevron.left.forwardslash.chevron.right")
                        }
                        if shareURL != nil {
                            Button {
                                showShare = true
                            } label: {
                                Label("分享链接", systemImage: "square.and.arrow.up")
                            }
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
            }
            .sheet(isPresented: $showSourceSheet) {
                TextPreviewView(
                    server: server,
                    filePath: filePath,
                    object: object,
                    directURLOverride: directURLOverride,
                    localFileURL: localFileURL
                )
            }
            .sheet(isPresented: $showShare) {
                if let shareURL {
                    ActivityShareSheet(items: [shareURL])
                }
            }
            .task {
                allowJavaScript = appState.allowWebPreviewJS
                await loadWebContent()
            }
        }
    }

    private func loadWebContent() async {
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }

        if let local = localFileURL ?? OfflineManager.shared.localURL(serverID: server.id, path: filePath) {
            shareURL = local
            if let data = try? Data(contentsOf: local),
               let decoded = TextEncodingDetector.decode(data) {
                htmlContent = decoded.text
            } else {
                errorMessage = "读取本地文件失败。"
            }
            return
        }

        guard let base = server.baseURL, let api = appState.api(for: server) else {
            errorMessage = "服务器地址无效。"
            return
        }

        var targetURL = directURLOverride
        if targetURL == nil {
            let folderPwd = appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: filePath))
            if let info = try? await api.getFile(path: filePath, password: folderPwd), !info.rawURL.isEmpty {
                targetURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: base)
            }
        }
        if targetURL == nil {
            targetURL = PathUtils.directDownloadURL(base: base, path: filePath, sign: object.sign.isEmpty ? nil : object.sign)
        }
        guard let url = targetURL else {
            errorMessage = "无法解析文件地址。"
            return
        }
        shareURL = url
        baseURLForRelativeAssets = nil

        do {
            let data = try await api.downloadData(from: url)
            guard let decoded = TextEncodingDetector.decode(data) else {
                errorMessage = "未能解码该文件内容。"
                return
            }
            htmlContent = decoded.text
        } catch {
            errorMessage = "加载失败：\(error.localizedDescription)"
        }
    }
}

private struct SandboxedWebView: UIViewRepresentable {
    let content: String
    let isSVG: Bool
    let baseURL: URL?
    let allowJavaScript: Bool

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        let prefs = WKWebpagePreferences()
        prefs.allowsContentJavaScript = allowJavaScript
        config.defaultWebpagePreferences = prefs
        config.websiteDataStore = .nonPersistent()

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.isOpaque = false
        webView.backgroundColor = .systemBackground
        return webView
    }

    func updateUIView(_ webView: WKWebView, context: Context) {
        if context.coordinator.lastContent == content
            && context.coordinator.lastIsSVG == isSVG
            && context.coordinator.lastBaseURL == baseURL {
            return
        }
        context.coordinator.lastContent = content
        context.coordinator.lastIsSVG = isSVG
        context.coordinator.lastBaseURL = baseURL

        let html: String
        if isSVG {
            html = """
            <!doctype html>
            <html>
            <head><meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=5.0"></head>
            <body style="margin:0;display:flex;align-items:center;justify-content:center;min-height:100vh;background:transparent;">
            \(content)
            </body>
            </html>
            """
        } else {
            html = content
        }
        webView.loadHTMLString(html, baseURL: baseURL)
    }

    final class Coordinator {
        var lastContent: String?
        var lastIsSVG: Bool?
        var lastBaseURL: URL?
    }
}
