import SwiftUI
import PDFKit

struct PDFPreviewView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let filePath: String
    let object: OpenListObject
    let directURLOverride: URL?
    let localFileURL: URL?

    @StateObject private var downloader = PreviewDownloader()
    @StateObject private var pdfViewHolder = PDFViewHolder()
    @State private var localURL: URL?
    @State private var pdfDocument: PDFDocument?
    @State private var errorMessage: String?
    @State private var currentPageIndex: Int = 0
    @State private var totalPages: Int = 0
    @State private var showThumbnails: Bool = false
    @State private var singlePageMode: Bool = false
    @State private var searchText: String = ""
    @State private var searchMatches: [PDFSelection] = []
    @State private var matchCursor: Int = 0
    @State private var currentSelection: PDFSelection?
    @State private var showShare: Bool = false
    @State private var remoteURLForOffline: URL?
    @State private var toastMessage: String?
    @State private var loadTask: Task<Void, Never>?
    @State private var openTask: Task<Void, Never>?
    @State private var searchTask: Task<Void, Never>?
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

                if let doc = pdfDocument {
                    VStack(spacing: 0) {
                        PDFKitContainerView(
                            pdfView: pdfViewHolder.pdfView,
                            document: doc,
                            singlePageMode: singlePageMode,
                            activeSelection: currentSelection,
                            currentPageIndex: $currentPageIndex
                        )
                        .ignoresSafeArea(edges: .bottom)

                        if showThumbnails {
                            PDFThumbnailStripView(targetPDFView: pdfViewHolder.pdfView)
                                .frame(height: 62)
                                .background(.ultraThinMaterial)
                        }
                    }

                    // Floating page indicator & search match navigation
                    VStack {
                        Spacer()
                        HStack(spacing: 10) {
                            Text("\(currentPageIndex + 1) / \(max(1, totalPages))")
                                .font(.caption.bold().monospacedDigit())
                                .foregroundColor(.primary)

                            if !searchMatches.isEmpty {
                                Divider().frame(height: 14)
                                Button {
                                    jumpSearch(delta: -1)
                                } label: {
                                    Image(systemName: "chevron.up")
                                        .font(.caption.bold())
                                }
                                Text("\(matchCursor + 1)/\(searchMatches.count)")
                                    .font(.caption2.monospacedDigit())
                                Button {
                                    jumpSearch(delta: 1)
                                } label: {
                                    Image(systemName: "chevron.down")
                                        .font(.caption.bold())
                                }
                            }
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .adaptiveGlassCapsule(interactive: true)
                        .padding(.bottom, showThumbnails ? 74 : 18)
                    }
                } else if downloader.isDownloading || isDecryptingCrypt {
                    let activeProgress = isDecryptingCrypt ? cryptProgress : downloader.progress
                    let activeWritten = isDecryptingCrypt ? cryptBytesWritten : downloader.bytesWritten
                    let activeTotal = isDecryptingCrypt ? cryptTotalBytes : downloader.totalBytes
                    VStack(spacing: 14) {
                        ProgressView(value: activeProgress)
                            .tint(.cyan)
                            .frame(width: 210)
                        Text(isDecryptingCrypt
                             ? "正在解密下载 PDF（\(Int(activeProgress * 100))%）"
                             : "正在下载 PDF（\(Int(activeProgress * 100))%）")
                            .font(.subheadline.weight(.medium).monospacedDigit())
                        Text("\(Formatters.byteCount(activeWritten)) / \(Formatters.byteCount(max(activeTotal, object.size)))")
                            .font(.caption2.monospacedDigit())
                            .foregroundColor(.secondary)
                        Button("取消") {
                            cancelAllTasks()
                            dismiss()
                        }
                        .adaptiveGlassButton(prominent: false)
                    }
                    .padding(24)
                    .adaptiveGlassRect(cornerRadius: 22)
                } else if let errorMessage {
                    EmptyStateView(
                        systemImage: "doc.text.fill",
                        title: "PDF 加载失败",
                        description: errorMessage,
                        actionTitle: "重试",
                        action: { triggerLoad() }
                    )
                } else {
                    ProgressView("正在打开 PDF...")
                }

                if let toastMessage {
                    VStack {
                        Text(toastMessage)
                            .font(.caption.weight(.medium))
                            .foregroundColor(.white)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .adaptiveGlassCapsule(tint: .black.opacity(0.45), clear: true)
                            .padding(.top, 12)
                        Spacer()
                    }
                }
            }
            .navigationTitle(object.name)
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $searchText, prompt: "在 PDF 中查找")
            .onSubmit(of: .search) {
                runPDFSearch()
            }
            .onChange(of: searchText) { _, newValue in
                if newValue.trimmingCharacters(in: .whitespaces).isEmpty {
                    searchTask?.cancel()
                    searchMatches = []
                    currentSelection = nil
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") {
                        cancelAllTasks()
                        dismiss()
                    }
                }
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    if pdfDocument != nil {
                        Button {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                showThumbnails.toggle()
                            }
                        } label: {
                            Image(systemName: showThumbnails ? "rectangle.grid.1x2.fill" : "rectangle.grid.1x2")
                        }
                    }
                    Menu {
                        Button {
                            singlePageMode.toggle()
                        } label: {
                            Label(singlePageMode ? "切换为连续滚动" : "切换为分页翻阅", systemImage: singlePageMode ? "scroll" : "book")
                        }
                        if let ctx = appState.cryptContext(for: server, path: filePath), directURLOverride == nil {
                            Button {
                                OfflineManager.shared.enqueueCryptDirect(
                                    server: server,
                                    path: filePath,
                                    object: object,
                                    cryptContext: ctx
                                )
                                showToast("已加入直连加密离线队列")
                            } label: {
                                Label("下载离线缓存", systemImage: "arrow.down.circle")
                            }
                        } else if let remote = remoteURLForOffline, !remote.isFileURL {
                            Button {
                                OfflineManager.shared.enqueue(
                                    server: server,
                                    path: filePath,
                                    object: object,
                                    remoteURL: remote,
                                    token: appState.token(for: server)
                                )
                                showToast("已加入离线下载队列")
                            } label: {
                                Label("下载离线缓存", systemImage: "arrow.down.circle")
                            }
                        }
                        if localURL != nil {
                            Button {
                                showShare = true
                            } label: {
                                Label("分享 / 保存到文件", systemImage: "square.and.arrow.up")
                            }
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
            }
            .sheet(isPresented: $showShare) {
                if let url = localURL {
                    ActivityShareSheet(items: [url])
                }
            }
            .onAppear {
                triggerLoad()
            }
            .onDisappear {
                cancelAllTasks()
            }
        }
    }

    private func triggerLoad() {
        loadTask?.cancel()
        loadTask = Task { await startLoading() }
    }

    private func cancelAllTasks() {
        loadTask?.cancel()
        loadTask = nil
        openTask?.cancel()
        openTask = nil
        searchTask?.cancel()
        searchTask = nil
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
        if let providedLocal = localFileURL ?? OfflineManager.shared.localURL(serverID: server.id, path: filePath) {
            cleanupEphemeralCryptFile()
            openLocalPDF(providedLocal)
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
                openLocalPDF(ephemeralURL)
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
            errorMessage = "无法解析 PDF 下载地址。"
            return
        }
        remoteURLForOffline = url
        downloader.fetch(
            key: cacheKey,
            originalFilename: safeFilename,
            url: url,
            serverBase: baseURL,
            token: appState.token(for: server)
        ) { result in
            switch result {
            case .success(let storedURL):
                openLocalPDF(storedURL)
            case .failure(let err):
                errorMessage = err.localizedDescription
            }
        }
    }

    private func openLocalPDF(_ url: URL) {
        openTask?.cancel()
        openTask = Task {
            let doc = await Task.detached(priority: .userInitiated) {
                PDFDocument(url: url)
            }.value
            guard !Task.isCancelled else { return }
            guard let doc else {
                errorMessage = "该 PDF 文件可能已损坏或格式不受支持。"
                return
            }
            if doc.isLocked {
                localURL = url
                pdfDocument = nil
                errorMessage = "该 PDF 文件已受密码保护，暂不支持直接预览，可点击右上角分享或用其他应用打开。"
                return
            }
            localURL = url
            pdfDocument = doc
            totalPages = doc.pageCount
            currentPageIndex = 0
        }
    }

    private func runPDFSearch() {
        searchTask?.cancel()
        guard let doc = pdfDocument else { return }
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else {
            searchMatches = []
            currentSelection = nil
            return
        }
        searchTask = Task {
            let matches = await Task.detached(priority: .userInitiated) {
                doc.findString(q, withOptions: [.caseInsensitive])
            }.value
            guard !Task.isCancelled else { return }
            searchMatches = matches
            matchCursor = 0
            currentSelection = matches.first
            if matches.isEmpty {
                showToast("未找到匹配文本")
            }
        }
    }

    private func jumpSearch(delta: Int) {
        guard !searchMatches.isEmpty else { return }
        matchCursor = (matchCursor + delta + searchMatches.count) % searchMatches.count
        currentSelection = searchMatches[matchCursor]
    }

    private func showToast(_ text: String) {
        withAnimation { toastMessage = text }
        Task {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            withAnimation {
                if toastMessage == text { toastMessage = nil }
            }
        }
    }
}

private final class PDFViewHolder: ObservableObject {
    let pdfView: PDFView = {
        let view = PDFView()
        view.autoScales = true
        view.backgroundColor = .clear
        return view
    }()
}

private struct PDFKitContainerView: UIViewRepresentable {
    let pdfView: PDFView
    let document: PDFDocument
    let singlePageMode: Bool
    let activeSelection: PDFSelection?
    @Binding var currentPageIndex: Int

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    func makeUIView(context: Context) -> PDFView {
        pdfView.displayDirection = singlePageMode ? .horizontal : .vertical
        pdfView.displayMode = singlePageMode ? .singlePage : .singlePageContinuous
        pdfView.usePageViewController(singlePageMode)
        pdfView.document = document
        NotificationCenter.default.addObserver(
            context.coordinator,
            selector: #selector(Coordinator.pageChanged(_:)),
            name: .PDFViewPageChanged,
            object: pdfView
        )
        return pdfView
    }

    func updateUIView(_ view: PDFView, context: Context) {
        if view.document !== document {
            view.document = document
            context.coordinator.lastAppliedSelection = nil
            context.coordinator.lastReportedPageIndex = 0
        }
        let targetMode: PDFDisplayMode = singlePageMode ? .singlePage : .singlePageContinuous
        if view.displayMode != targetMode {
            let targetIndex = currentPageIndex
            view.displayMode = targetMode
            view.displayDirection = singlePageMode ? .horizontal : .vertical
            view.usePageViewController(singlePageMode)
            if let page = view.document?.page(at: targetIndex) {
                context.coordinator.lastReportedPageIndex = targetIndex
                view.go(to: page)
            }
        }
        if context.coordinator.lastAppliedSelection !== activeSelection {
            context.coordinator.lastAppliedSelection = activeSelection
            if let activeSelection {
                view.setCurrentSelection(activeSelection, animate: true)
                view.go(to: activeSelection)
            } else {
                view.clearSelection()
            }
        } else if activeSelection == nil,
                  context.coordinator.lastReportedPageIndex != currentPageIndex,
                  let page = view.document?.page(at: currentPageIndex),
                  view.currentPage !== page {
            context.coordinator.lastReportedPageIndex = currentPageIndex
            view.go(to: page)
        }
    }

    final class Coordinator: NSObject {
        var parent: PDFKitContainerView
        var lastAppliedSelection: PDFSelection?
        var lastReportedPageIndex: Int = 0

        init(_ parent: PDFKitContainerView) {
            self.parent = parent
        }

        @objc func pageChanged(_ notification: Notification) {
            guard let pdfView = notification.object as? PDFView,
                  let page = pdfView.currentPage,
                  let idx = pdfView.document?.index(for: page) else { return }
            DispatchQueue.main.async {
                self.lastReportedPageIndex = idx
                if self.parent.currentPageIndex != idx {
                    self.parent.currentPageIndex = idx
                }
            }
        }

        deinit {
            NotificationCenter.default.removeObserver(self)
        }
    }
}

private struct PDFThumbnailStripView: UIViewRepresentable {
    let targetPDFView: PDFView

    func makeUIView(context: Context) -> PDFThumbnailView {
        let thumb = PDFThumbnailView()
        thumb.layoutMode = .horizontal
        thumb.thumbnailSize = CGSize(width: 36, height: 48)
        thumb.backgroundColor = .clear
        thumb.pdfView = targetPDFView
        return thumb
    }

    func updateUIView(_ uiView: PDFThumbnailView, context: Context) {
        if uiView.pdfView !== targetPDFView {
            uiView.pdfView = targetPDFView
        }
    }
}
