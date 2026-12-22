import SwiftUI
import UIKit

struct FileDetailFallbackSheet: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let filePath: String
    let object: OpenListObject
    let directURLOverride: URL?
    let localFileURL: URL?

    @State private var showQuickLook: Bool = false
    @State private var showTextPreview: Bool = false
    @State private var showShare: Bool = false
    @State private var resolvedURL: URL?
    @State private var toastMessage: String?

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

                ScrollView {
                    VStack(spacing: 18) {
                        VStack(spacing: 12) {
                            Image(systemName: object.fileExtension == "epub" ? "book.fill" : "doc.fill")
                                .font(.system(size: 46))
                                .foregroundStyle(
                                    LinearGradient(colors: [.accentColor, .cyan], startPoint: .topLeading, endPoint: .bottomTrailing)
                                )
                                .frame(width: 86, height: 86)
                                .adaptiveGlassCircle()

                            Text(object.name)
                                .font(.headline)
                                .multilineTextAlignment(.center)
                                .textSelection(.enabled)

                            HStack(spacing: 10) {
                                let ext = object.fileExtension.uppercased()
                                if !ext.isEmpty {
                                    Text(ext)
                                        .font(.caption2.bold())
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 3)
                                        .adaptiveGlassCapsule(tint: .accentColor.opacity(0.22))
                                }
                                Text(Formatters.byteCount(object.size))
                                    .font(.caption.monospacedDigit())
                                    .foregroundColor(.secondary)
                            }

                            if object.modified > Date.distantPast {
                                Text("修改时间：\(Formatters.date(object.modified))")
                                    .font(.caption2)
                                    .foregroundColor(.secondary)
                            }
                        }
                        .padding(20)
                        .frame(maxWidth: .infinity)
                        .specularCard(cornerRadius: 22)

                        VStack(spacing: 10) {
                            Button {
                                showQuickLook = true
                            } label: {
                                Label("下载并用系统 QuickLook 预览", systemImage: "eye.fill")
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 4)
                            }
                            .adaptiveGlassButton(prominent: true)

                            Button {
                                showTextPreview = true
                            } label: {
                                Label("作为纯文本尝试打开", systemImage: "doc.plaintext")
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 4)
                            }
                            .adaptiveGlassButton(prominent: false)

                            if localFileURL == nil {
                                Button {
                                    Task { await downloadOffline() }
                                } label: {
                                    Label("下载离线缓存", systemImage: "arrow.down.circle")
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 4)
                                }
                                .adaptiveGlassButton(prominent: false)
                            }

                            HStack(spacing: 10) {
                                Button {
                                    Task { await copyLink() }
                                } label: {
                                    Label("复制直链", systemImage: "doc.on.doc")
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 4)
                                }
                                .adaptiveGlassButton(prominent: false)

                                Button {
                                    Task { await openShare() }
                                } label: {
                                    Label("分享 / 其他应用", systemImage: "square.and.arrow.up")
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 4)
                                }
                                .adaptiveGlassButton(prominent: false)
                            }
                        }

                        if object.fileExtension == "epub" || object.fileExtension == "mobi" {
                            Text("提示：电子书可点击「分享 / 其他应用」导入 Apple Books 或其他阅读器。")
                                .font(.caption)
                                .foregroundColor(.secondary)
                                .multilineTextAlignment(.center)
                        }

                        if let toastMessage {
                            Text(toastMessage)
                                .font(.caption.weight(.medium))
                                .foregroundColor(.accentColor)
                        }
                    }
                    .padding(18)
                }
            }
            .navigationTitle("文件详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .fullScreenCover(isPresented: $showQuickLook) {
                QuickLookPreviewSheet(
                    server: server,
                    filePath: filePath,
                    object: object,
                    directURLOverride: directURLOverride,
                    localFileURL: localFileURL
                )
            }
            .fullScreenCover(isPresented: $showTextPreview) {
                TextPreviewView(
                    server: server,
                    filePath: filePath,
                    object: object,
                    directURLOverride: directURLOverride,
                    localFileURL: localFileURL
                )
            }
            .sheet(isPresented: $showShare) {
                if let url = resolvedURL ?? localFileURL {
                    ActivityShareSheet(items: [url])
                }
            }
        }
    }

    private func resolveURL() async -> URL? {
        if let localFileURL { return localFileURL }
        if let directURLOverride { return directURLOverride }
        guard let base = server.baseURL else { return nil }
        if let api = appState.api(for: server) {
            let folderPwd = appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: filePath))
            if let info = try? await api.getFile(path: filePath, password: folderPwd), !info.rawURL.isEmpty {
                return PathUtils.resolveMediaURL(info.rawURL, serverBase: base)
            }
        }
        return PathUtils.directDownloadURL(base: base, path: filePath, sign: object.sign.isEmpty ? nil : object.sign)
    }

    private func copyLink() async {
        guard let url = await resolveURL() else {
            toastMessage = "无法获取直链。"
            return
        }
        UIPasteboard.general.string = url.absoluteString
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        toastMessage = "已复制直链到剪贴板。"
    }

    private func downloadOffline() async {
        if let ctx = appState.cryptContext(for: server, path: filePath) {
            OfflineManager.shared.enqueueCryptDirect(
                server: server,
                path: filePath,
                object: object,
                cryptContext: ctx
            )
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            toastMessage = "已加入直连加密离线队列。"
            return
        }
        guard let url = await resolveURL() else {
            toastMessage = "无法获取下载地址。"
            return
        }
        OfflineManager.shared.enqueue(
            server: server,
            path: filePath,
            object: object,
            remoteURL: url,
            token: appState.token(for: server)
        )
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        toastMessage = "已加入离线下载队列。"
    }

    private func openShare() async {
        resolvedURL = await resolveURL()
        if resolvedURL != nil {
            showShare = true
        } else {
            toastMessage = "无法获取分享链接。"
        }
    }
}
