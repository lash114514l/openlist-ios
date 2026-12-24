import SwiftUI
import UIKit

struct ArchiveBrowserView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let archivePath: String
    let object: OpenListObject

    @State private var archivePassword: String = ""
    @State private var pendingPasswordInput: String = ""
    @State private var showPasswordSheet: Bool = false
    @State private var archiveBaseRawURL: String = ""
    @State private var archiveSign: String = ""
    @State private var archiveComment: String = ""
    @State private var isEncrypted: Bool = false

    @State private var currentInnerPath: String = "/"
    @State private var rootNodes: [ArchiveContentNode] = []
    @State private var entries: [OpenListObject] = []
    @State private var isLoading: Bool = true
    @State private var isLoadingInnerList: Bool = false
    @State private var innerListGeneration: Int = 0
    @State private var errorMessage: String?

    @State private var previewPresentation: GenericFilePreviewPresentation?
    @State private var nestedArchiveFallback: GenericFilePreviewPresentation?
    @State private var comicReaderPresentation: ComicArchivePresentation?
    @State private var toastMessage: String?

    private var imageEntries: [OpenListObject] {
        entries.filter(\.isImage).sorted {
            $0.name.localizedStandardCompare($1.name) == .orderedAscending
        }
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                if isLoading {
                    VStack(spacing: 12) {
                        ProgressView()
                        Text("正在读取压缩包目录...")
                            .font(.subheadline)
                            .foregroundColor(.secondary)
                    }
                    .padding(.horizontal, 26)
                    .padding(.vertical, 22)
                    .adaptiveGlassRect(cornerRadius: 20)
                } else if let errorMessage {
                    EmptyStateView(
                        systemImage: "archivebox",
                        title: "无法在线浏览压缩包",
                        description: "\(errorMessage)\n\n若服务端未启用压缩包读取权限或格式暂不支持，可下载后用外部解压应用打开。",
                        actionTitle: "重试",
                        action: { Task { await loadArchiveMeta() } }
                    )
                } else {
                    List {
                        Section {
                            HStack(spacing: 8) {
                                Image(systemName: "archivebox.fill")
                                    .foregroundColor(.orange)
                                Text(currentInnerPath)
                                    .font(.caption.monospaced())
                                    .foregroundColor(.secondary)
                                Spacer()
                                if currentInnerPath != "/" {
                                    Button("返回上级") {
                                        currentInnerPath = PathUtils.parentDirectory(of: currentInnerPath)
                                        loadCurrentInnerFolder()
                                    }
                                    .font(.caption.bold())
                                }
                            }
                            if !archiveComment.isEmpty && currentInnerPath == "/" {
                                Text(archiveComment)
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                            if !imageEntries.isEmpty {
                                Button {
                                    openComicReader(startIndex: 0)
                                } label: {
                                    Label("漫画模式阅读（共 \(imageEntries.count) 张图片）", systemImage: "book.fill")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundColor(.accentColor)
                                }
                            }
                        }

                        Section("压缩包内容（\(entries.count) 项）") {
                            if isLoadingInnerList {
                                HStack {
                                    Spacer()
                                    ProgressView()
                                    Spacer()
                                }
                            } else if entries.isEmpty {
                                Text("当前目录为空")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            } else {
                                ForEach(entries) { entry in
                                    Button {
                                        handleEntryTap(entry)
                                    } label: {
                                        HStack(spacing: 12) {
                                            FileFormatIconBadge(object: entry, size: 36)
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text(entry.name)
                                                    .font(.subheadline.weight(.medium))
                                                    .foregroundColor(.primary)
                                                    .lineLimit(1)
                                                Text(entry.isFolder ? "文件夹" : Formatters.byteCount(entry.size))
                                                    .font(.caption2.monospacedDigit())
                                                    .foregroundColor(.secondary)
                                            }
                                            Spacer()
                                            Image(systemName: entry.isFolder ? "chevron.right" : "eye")
                                                .font(.caption)
                                                .foregroundColor(.secondary)
                                        }
                                        .padding(.vertical, 2)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }
                    .listStyle(.insetGrouped)
                    .scrollContentBackground(.hidden)
                    .adaptiveSoftScrollEdge()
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
                        if isEncrypted || !archivePassword.isEmpty {
                            Button {
                                pendingPasswordInput = archivePassword
                                showPasswordSheet = true
                            } label: {
                                Label("输入 / 修改解压密码", systemImage: "key.fill")
                            }
                        }
                        Button {
                            Task { await loadArchiveMeta(refresh: true) }
                        } label: {
                            Label("刷新压缩包目录", systemImage: "arrow.clockwise")
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
            }
            .sheet(isPresented: $showPasswordSheet) {
                NavigationStack {
                    Form {
                        Section("加密压缩包") {
                            SecureField("请输入解压密码", text: $pendingPasswordInput)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                        }
                    }
                    .navigationTitle("解压密码")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("取消") { showPasswordSheet = false }
                        }
                        ToolbarItem(placement: .confirmationAction) {
                            Button("确定") {
                                archivePassword = pendingPasswordInput
                                showPasswordSheet = false
                                Task { await loadArchiveMeta() }
                            }
                        }
                    }
                }
                .presentationDetents([.medium])
            }
            .fullScreenCover(item: $previewPresentation) { pres in
                GenericFilePreviewDispatcher(presentation: pres)
            }
            .sheet(item: $nestedArchiveFallback) { pres in
                FileDetailFallbackSheet(
                    server: pres.server,
                    filePath: pres.filePath,
                    object: pres.object,
                    directURLOverride: pres.directURLOverride,
                    localFileURL: pres.localFileURL
                )
            }
            .fullScreenCover(item: $comicReaderPresentation) { comic in
                ArchiveComicReaderView(
                    server: server,
                    title: object.name,
                    pages: comic.pages,
                    startIndex: comic.startIndex
                )
            }
            .alert("提示", isPresented: Binding(
                get: { toastMessage != nil },
                set: { if !$0 { toastMessage = nil } }
            )) {
                Button("确定", role: .cancel) { toastMessage = nil }
            } message: {
                Text(toastMessage ?? "")
            }
            .task {
                await loadArchiveMeta()
            }
        }
    }

    private func loadArchiveMeta(refresh: Bool = false) async {
        guard let api = appState.api(for: server) else {
            errorMessage = "服务器地址无效。"
            isLoading = false
            return
        }
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }

        do {
            let folderPwd = appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: archivePath))
            let meta = try await api.fetchArchiveMeta(
                path: archivePath,
                folderPassword: folderPwd,
                archivePassword: archivePassword,
                refresh: refresh
            )
            archiveComment = meta.comment
            isEncrypted = meta.encrypted
            archiveBaseRawURL = meta.rawURL
            archiveSign = meta.sign
            rootNodes = meta.content
            currentInnerPath = "/"
            loadCurrentInnerFolder()

            // Auto-enter comic reader for .cbz/.cbr if root is all images
            if PathUtils.comicArchiveExtensions.contains(object.fileExtension),
               !entries.isEmpty,
               entries.allSatisfy(\.isImage) {
                openComicReader(startIndex: 0)
            }
        } catch OpenListAPIError.archivePasswordRequired {
            isEncrypted = true
            pendingPasswordInput = archivePassword
            showPasswordSheet = true
            errorMessage = "该压缩包已加密，请输入解压密码。"
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func loadCurrentInnerFolder() {
        innerListGeneration += 1
        let gen = innerListGeneration
        isLoadingInnerList = false
        let normalized = PathUtils.normalizePath(currentInnerPath)
        if normalized == "/" {
            entries = sortArchiveObjects(rootNodes.map(\.object))
            return
        }
        let segments = normalized.split(separator: "/").map(String.init)
        var cursor = rootNodes
        for seg in segments {
            guard let found = cursor.first(where: { $0.object.isFolder && $0.object.name == seg }) else {
                entries = []
                Task { await fetchInnerListViaAPI(innerPath: normalized, generation: gen) }
                return
            }
            cursor = found.children
        }
        if cursor.isEmpty {
            entries = []
            Task { await fetchInnerListViaAPI(innerPath: normalized, generation: gen) }
        } else {
            entries = sortArchiveObjects(cursor.map(\.object))
        }
    }

    private func fetchInnerListViaAPI(innerPath: String, generation: Int) async {
        guard let api = appState.api(for: server) else { return }
        isLoadingInnerList = true
        defer {
            if generation == innerListGeneration {
                isLoadingInnerList = false
            }
        }
        let folderPwd = appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: archivePath))
        do {
            let res = try await api.fetchArchiveList(
                path: archivePath,
                innerPath: innerPath,
                folderPassword: folderPwd,
                archivePassword: archivePassword
            )
            guard generation == innerListGeneration, PathUtils.normalizePath(currentInnerPath) == innerPath else { return }
            entries = sortArchiveObjects(res.content)
        } catch OpenListAPIError.archivePasswordRequired {
            guard generation == innerListGeneration else { return }
            showPasswordSheet = true
        } catch {
            guard generation == innerListGeneration else { return }
            toastMessage = "读取子目录失败：\(error.localizedDescription)"
        }
    }

    private func sortArchiveObjects(_ list: [OpenListObject]) -> [OpenListObject] {
        list.sorted { lhs, rhs in
            if lhs.isFolder != rhs.isFolder { return lhs.isFolder }
            return lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
        }
    }

    /// Builds the internal `/ae` extraction URL (retaining `pass` strictly for OpenList backend fetch).
    /// All user-facing copy/share targets must strip password query parameters via `PathUtils.sanitizedShareURL(_:)`.
    private func extractURL(forInnerPath innerPath: String) -> URL? {
        guard let base = server.baseURL else { return nil }
        let baseRaw = archiveBaseRawURL.isEmpty
            ? "\(base.absoluteString)/ae\(PathUtils.encodePathSegments(archivePath))"
            : archiveBaseRawURL
        guard let resolvedBase = PathUtils.resolveMediaURL(baseRaw, serverBase: base),
              var comps = URLComponents(url: resolvedBase, resolvingAgainstBaseURL: false) else {
            return nil
        }
        var items = comps.queryItems ?? []
        items.removeAll { item in
            let lower = item.name.lowercased()
            return lower == "inner"
                || lower == "pass"
                || lower == "archive_pass"
                || (lower == "sign" && !archiveSign.isEmpty)
        }
        items.append(URLQueryItem(name: "inner", value: PathUtils.normalizePath(innerPath)))
        if !archivePassword.isEmpty {
            items.append(URLQueryItem(name: "pass", value: archivePassword))
        }
        if !archiveSign.isEmpty {
            items.append(URLQueryItem(name: "sign", value: archiveSign))
        }
        comps.queryItems = items
        return comps.url
    }

    private func handleEntryTap(_ entry: OpenListObject) {
        let innerPath = PathUtils.join(directory: currentInnerPath, name: entry.name)
        if entry.isFolder {
            currentInnerPath = innerPath
            loadCurrentInnerFolder()
            return
        }
        if entry.isImage, let idx = imageEntries.firstIndex(where: { $0.id == entry.id }) {
            openComicReader(startIndex: idx)
            return
        }
        guard let url = extractURL(forInnerPath: innerPath) else {
            toastMessage = "无法生成包内文件提取链接。"
            return
        }
        let syntheticPath = "\(archivePath)!\(innerPath)"
        let pres = GenericFilePreviewPresentation(
            server: server,
            filePath: syntheticPath,
            object: entry,
            directURLOverride: url
        )
        if entry.isArchive || entry.category == .archive {
            nestedArchiveFallback = pres
        } else {
            previewPresentation = pres
        }
    }

    private func openComicReader(startIndex: Int) {
        let pages: [ComicPageItem] = imageEntries.compactMap { img in
            let inner = PathUtils.join(directory: currentInnerPath, name: img.name)
            guard let url = extractURL(forInnerPath: inner) else { return nil }
            return ComicPageItem(name: img.name, url: url)
        }
        guard !pages.isEmpty else { return }
        comicReaderPresentation = ComicArchivePresentation(
            pages: pages,
            startIndex: max(0, min(startIndex, pages.count - 1))
        )
    }
}

private struct ComicPageItem: Identifiable {
    let id = UUID()
    let name: String
    let url: URL
}

private struct ComicArchivePresentation: Identifiable {
    let id = UUID()
    let pages: [ComicPageItem]
    let startIndex: Int
}

private enum ComicPageImageCache {
    static let shared: NSCache<NSURL, UIImage> = {
        let cache = NSCache<NSURL, UIImage>()
        cache.countLimit = 12
        cache.totalCostLimit = 64 * 1024 * 1024
        return cache
    }()

    static func cost(for image: UIImage) -> Int {
        let w = Int(image.size.width * image.scale)
        let h = Int(image.size.height * image.scale)
        return max(1, w * h * 4)
    }
}

/// Lightweight comic / image-archive reader reusing native UIScrollView zoom.
private struct ArchiveComicReaderView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let title: String
    let pages: [ComicPageItem]
    let startIndex: Int

    @State private var currentIndex: Int = 0
    @State private var showHUD: Bool = true
    @State private var verticalMode: Bool = false

    init(server: ServerConfig, title: String, pages: [ComicPageItem], startIndex: Int) {
        self.server = server
        self.title = title
        self.pages = pages
        self.startIndex = startIndex
        _currentIndex = State(initialValue: startIndex)
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            if verticalMode {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 4) {
                            ForEach(Array(pages.enumerated()), id: \.offset) { idx, page in
                                ComicPageLoaderView(server: server, url: page.url) {
                                    withAnimation { showHUD.toggle() }
                                }
                                .id(idx)
                                .onAppear { currentIndex = idx }
                            }
                        }
                    }
                    .ignoresSafeArea()
                    .onAppear {
                        let target = max(0, min(currentIndex, max(0, pages.count - 1)))
                        DispatchQueue.main.async {
                            proxy.scrollTo(target, anchor: .top)
                        }
                    }
                }
            } else {
                TabView(selection: $currentIndex) {
                    ForEach(Array(pages.enumerated()), id: \.offset) { idx, page in
                        ComicPageLoaderView(server: server, url: page.url, zoomable: true) {
                            withAnimation { showHUD.toggle() }
                        }
                        .tag(idx)
                    }
                }
                .tabViewStyle(.page(indexDisplayMode: .never))
                .ignoresSafeArea()
            }

            if showHUD {
                VStack {
                    HStack(spacing: 10) {
                        Button { dismiss() } label: {
                            Image(systemName: "xmark")
                                .font(.headline)
                                .foregroundColor(.white)
                                .frame(width: 40, height: 40)
                                .adaptiveGlassCircle(tint: .black.opacity(0.32), interactive: true, clear: true)
                        }
                        Text("\(title) · \(currentIndex + 1)/\(pages.count)")
                            .font(.caption.weight(.semibold).monospacedDigit())
                            .foregroundColor(.white)
                            .lineLimit(1)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .adaptiveGlassCapsule(tint: .black.opacity(0.32), clear: true)
                        Spacer()
                        Button {
                            withAnimation { verticalMode.toggle() }
                        } label: {
                            Image(systemName: verticalMode ? "book" : "scroll")
                                .font(.body)
                                .foregroundColor(.white)
                                .frame(width: 40, height: 40)
                                .adaptiveGlassCircle(tint: .black.opacity(0.32), interactive: true, clear: true)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.top, 10)
                    Spacer()
                }
            }
        }
        .preferredColorScheme(.dark)
        .statusBarHidden(!showHUD)
    }
}

private struct ComicPageLoaderView: View {
    @EnvironmentObject private var appState: AppState
    let server: ServerConfig
    let url: URL
    var zoomable: Bool = false
    let onTap: () -> Void

    @State private var image: UIImage?
    @State private var failed: Bool = false
    @State private var reloadToken: Int = 0

    private var sanitizedCacheURL: URL {
        PathUtils.sanitizedShareURL(url)
    }

    var body: some View {
        ZStack {
            if let image {
                if zoomable {
                    ZoomableImageView(image: image, imageIdentity: sanitizedCacheURL.absoluteString, onSingleTap: onTap)
                        .ignoresSafeArea()
                } else {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFit()
                        .onTapGesture(perform: onTap)
                }
            } else if failed {
                VStack(spacing: 10) {
                    Image(systemName: "exclamationmark.triangle")
                        .foregroundColor(.yellow)
                    Text("页面加载失败")
                        .font(.caption)
                        .foregroundColor(.white.opacity(0.75))
                    Button("重试") {
                        failed = false
                        reloadToken += 1
                    }
                    .font(.caption.weight(.semibold))
                    .adaptiveGlassButton(prominent: false)
                }
                .frame(minHeight: 220)
            } else {
                ProgressView()
                    .tint(.white)
                    .frame(minHeight: 220)
            }
        }
        .task(id: "\(sanitizedCacheURL.absoluteString)#\(reloadToken)") {
            let cacheKeyURL = sanitizedCacheURL as NSURL
            if let cached = ComicPageImageCache.shared.object(forKey: cacheKeyURL) {
                image = cached
                failed = false
                return
            }
            guard image == nil, let api = appState.api(for: server) else { return }
            failed = false
            do {
                let data = try await api.downloadData(from: url)
                guard !Task.isCancelled else { return }
                let decoded = await Task.detached(priority: .utility) {
                    ThumbnailLoader.downsample(data: data, maxPixelSize: 2200)
                }.value
                guard !Task.isCancelled else { return }
                if let decoded {
                    ComicPageImageCache.shared.setObject(
                        decoded,
                        forKey: cacheKeyURL,
                        cost: ComicPageImageCache.cost(for: decoded)
                    )
                    image = decoded
                } else {
                    failed = true
                }
            } catch {
                if !Task.isCancelled {
                    failed = true
                }
            }
        }
        .onDisappear {
            image = nil
        }
    }
}
