import SwiftUI
import UIKit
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
    @State private var activeLoadTask: Task<Void, Never>?

    private let maxWebPreviewBytes: Int = 10 * 1024 * 1024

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
                        action: { startLoad() }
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
                    Button("关闭") {
                        activeLoadTask?.cancel()
                        dismiss()
                    }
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
            .onAppear {
                allowJavaScript = appState.allowWebPreviewJS
                startLoad()
            }
            .onDisappear {
                activeLoadTask?.cancel()
                activeLoadTask = nil
            }
        }
    }

    private func startLoad() {
        activeLoadTask?.cancel()
        activeLoadTask = Task { await loadWebContent() }
    }

    private func loadWebContent() async {
        isLoading = true
        errorMessage = nil
        defer {
            if !Task.isCancelled {
                isLoading = false
            }
        }

        let maxBytes = maxWebPreviewBytes

        if let local = localFileURL ?? OfflineManager.shared.localURL(serverID: server.id, path: filePath) {
            shareURL = local
            let localResult = await Task.detached(priority: .userInitiated) { () -> Result<String, Error> in
                do {
                    let attrs = try FileManager.default.attributesOfItem(atPath: local.path)
                    let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
                    if size > Int64(maxBytes) {
                        return .failure(NSError(
                            domain: "WebPreview",
                            code: 1,
                            userInfo: [NSLocalizedDescriptionKey: "文件超过 10 MB 上限，无法直接渲染网页预览，请点击右上角查看源码。"]
                        ))
                    }
                    let data = try Data(contentsOf: local)
                    guard let decoded = TextEncodingDetector.decode(data) else {
                        return .failure(NSError(
                            domain: "WebPreview",
                            code: 2,
                            userInfo: [NSLocalizedDescriptionKey: "未能解码该文件内容。"]
                        ))
                    }
                    return .success(decoded.text)
                } catch {
                    return .failure(error)
                }
            }.value
            guard !Task.isCancelled else { return }
            switch localResult {
            case .success(let text):
                htmlContent = text
            case .failure(let err):
                errorMessage = "读取本地文件失败：\(err.localizedDescription)"
            }
            return
        }

        if object.size > Int64(maxBytes) {
            errorMessage = "文件超过 10 MB 上限，无法直接渲染网页预览，请点击右上角查看源码。"
            return
        }

        // Direct rclone Crypt decryption when inside a Crypt drive.
        if directURLOverride == nil, let ctx = appState.cryptContext(for: server, path: filePath) {
            shareURL = nil
            baseURLForRelativeAssets = nil
            do {
                let data = try await CryptLocalProxyServer.shared.fetchDecryptedData(
                    server: ctx.server,
                    adminToken: ctx.adminToken,
                    virtualPath: filePath,
                    filename: object.name,
                    profile: ctx.profile,
                    password: ctx.password,
                    salt: ctx.salt,
                    maxBytes: maxBytes + 1
                )
                guard !Task.isCancelled else { return }
                if data.count > maxBytes {
                    errorMessage = "文件超过 10 MB 上限，无法直接渲染网页预览，请点击右上角查看源码。"
                    return
                }
                let decoded = await Task.detached(priority: .userInitiated) {
                    TextEncodingDetector.decode(data)
                }.value
                guard !Task.isCancelled else { return }
                guard let decoded else {
                    errorMessage = "未能解码该文件内容。"
                    return
                }
                htmlContent = decoded.text
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                errorMessage = "加载失败：\(error.localizedDescription)"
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
            guard !Task.isCancelled else { return }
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
            let result = try await api.fetchRangeBytes(from: url, maxBytes: maxBytes)
            guard !Task.isCancelled else { return }
            if result.isTruncated {
                errorMessage = "文件超过 10 MB 上限，无法直接渲染网页预览，请点击右上角查看源码。"
                return
            }
            let data = result.data
            let decoded = await Task.detached(priority: .userInitiated) {
                TextEncodingDetector.decode(data)
            }.value
            guard !Task.isCancelled else { return }
            guard let decoded else {
                errorMessage = "未能解码该文件内容。"
                return
            }
            htmlContent = decoded.text
        } catch is CancellationError {
            return
        } catch {
            guard !Task.isCancelled else { return }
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
        webView.navigationDelegate = context.coordinator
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

    final class Coordinator: NSObject, WKNavigationDelegate {
        var lastContent: String?
        var lastIsSVG: Bool?
        var lastBaseURL: URL?

        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
        ) {
            guard let url = navigationAction.request.url else {
                decisionHandler(.allow)
                return
            }
            let scheme = url.scheme?.lowercased() ?? ""
            if scheme == "about" || scheme == "data" {
                decisionHandler(.allow)
                return
            }
            if navigationAction.navigationType == .linkActivated,
               (scheme == "http" || scheme == "https" || scheme == "mailto") {
                DispatchQueue.main.async {
                    UIApplication.shared.open(url, options: [:], completionHandler: nil)
                }
            }
            decisionHandler(.cancel)
        }
    }
}
