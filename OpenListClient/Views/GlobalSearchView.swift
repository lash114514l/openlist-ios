import SwiftUI

struct GlobalSearchView: View {
    @EnvironmentObject private var appState: AppState
    @ObservedObject private var offlineManager = OfflineManager.shared
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let startParent: String
    var showCloseButton: Bool = true

    @State private var keyword: String = ""
    @State private var scopeFilter: BrowserFilter = .all
    @State private var lastExecutedAPIScope: Int?
    @State private var searchCurrentSubtreeOnly: Bool = false
    @State private var hasInitializedScope: Bool = false
    @State private var results: [SearchResultNode] = []
    @State private var cachedFilteredResults: [SearchResultNode] = []
    @State private var localVaultResultIDs: Set<String> = []
    @State private var debounceTask: Task<Void, Never>?
    @State private var totalCount: Int64 = 0
    @State private var currentPage: Int = 1
    @State private var searchGeneration: Int = 0
    @State private var isSearching: Bool = false
    @State private var hasSearched: Bool = false
    @State private var errorMessage: String?

    @State private var galleryPresentation: GalleryPresentation?
    @State private var videoPresentation: VideoPresentation?
    @State private var genericPreviewPresentation: GenericFilePreviewPresentation?
    @State private var toastMessage: String?

    private let pageSize: Int = 60

    private var filteredResults: [SearchResultNode] { cachedFilteredResults }

    private var canToggleSubtree: Bool {
        PathUtils.normalizePath(startParent) != PathUtils.normalizePath(server.rootPath)
    }

    private var activeParentPath: String {
        (canToggleSubtree && searchCurrentSubtreeOnly)
            ? PathUtils.normalizePath(startParent)
            : PathUtils.normalizePath(server.rootPath)
    }

    private var enabledCryptProfilesForServer: [CryptProfile] {
        appState.cryptProfiles.filter { $0.isEnabled && $0.serverID == server.id }
    }

    private var hasEnabledCryptProfilesOnServer: Bool {
        !enabledCryptProfilesForServer.isEmpty
    }

    private var isSearchingInsideCryptScope: Bool {
        appState.cryptContext(for: server, path: activeParentPath) != nil
    }

    private func apiScope(for filter: BrowserFilter) -> Int {
        switch filter {
        case .folder: return 1
        case .video, .image, .audio, .document, .archive: return 2
        case .all: return 0
        }
    }

    private func recomputeFilteredResults() {
        cachedFilteredResults = results.filter { node in
            let obj = node.toObject()
            switch scopeFilter {
            case .all: return true
            case .video: return obj.isVideo
            case .image: return obj.isImage
            case .audio: return obj.isAudio
            case .document: return obj.isDocumentLike
            case .archive: return obj.isArchive
            case .folder: return obj.isFolder
            }
        }
    }

    private func resetSearchState() {
        debounceTask?.cancel()
        debounceTask = nil
        searchGeneration += 1
        searchCurrentSubtreeOnly = canToggleSubtree && appState.cryptContext(for: server, path: startParent) != nil
        keyword = ""
        results = []
        cachedFilteredResults = []
        localVaultResultIDs = []
        lastExecutedAPIScope = nil
        totalCount = 0
        currentPage = 1
        errorMessage = nil
        hasSearched = false
        isSearching = false
    }

    private var canLoadMore: Bool {
        Int64(results.count) < totalCount
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                VStack(spacing: 0) {
                    searchControls

                    if isSearching && results.isEmpty {
                        Spacer()
                        VStack(spacing: 12) {
                            ProgressView()
                            Text("正在搜索...")
                                .font(.subheadline)
                                .foregroundColor(.secondary)
                        }
                        .padding(.horizontal, 26)
                        .padding(.vertical, 22)
                        .adaptiveGlassRect(cornerRadius: 20)
                        Spacer()
                    } else if let errorMessage, results.isEmpty {
                        EmptyStateView(
                            systemImage: "magnifyingglass",
                            title: "搜索不可用",
                            description: errorMessage,
                            actionTitle: "重试",
                            action: { Task { await runSearch(reset: true) } }
                        )
                    } else if hasSearched && filteredResults.isEmpty {
                        if canLoadMore {
                            EmptyStateView(
                                systemImage: "line.3.horizontal.decrease.circle",
                                title: "当前页没有匹配筛选条件的结果",
                                description: "共找到 \(totalCount) 项，可继续加载下一页或切换筛选分类。",
                                actionTitle: isSearching ? "加载中..." : "加载更多",
                                action: {
                                    guard !isSearching else { return }
                                    Task { await runSearch(reset: false) }
                                }
                            )
                        } else {
                            EmptyStateView(
                                systemImage: isSearchingInsideCryptScope ? "lock.shield" : "doc.text.magnifyingglass",
                                title: "未找到匹配结果",
                                description: isSearchingInsideCryptScope
                                    ? "本机加密索引中未找到匹配项。请先浏览目标加密目录以建立索引，或更换关键词。"
                                    : "请换个关键词，或在 OpenList 后台确认已构建搜索索引。"
                            )
                        }
                    } else if !hasSearched {
                        EmptyStateView(
                            systemImage: isSearchingInsideCryptScope ? "lock.shield.fill" : "sparkle.magnifyingglass",
                            title: isSearchingInsideCryptScope ? "加密盘本地搜索" : "全站文件搜索",
                            description: isSearchingInsideCryptScope
                                ? "仅搜索本机加密索引（已访问过的加密盘目录），不会向服务端发送明文搜索词。"
                                : "调用 OpenList /api/fs/search 接口检索非加密目录；加密盘文件仅在本机加密索引中搜索。"
                        )
                    } else {
                        List {
                            Section {
                                ForEach(filteredResults) { node in
                                    resultRow(for: node)
                                }
                            } header: {
                                Text("找到 \(totalCount) 项，当前展示 \(filteredResults.count) 项")
                            }

                            if canLoadMore {
                                Section {
                                    Button {
                                        Task { await runSearch(reset: false) }
                                    } label: {
                                        HStack {
                                            Spacer()
                                            if isSearching {
                                                ProgressView()
                                            } else {
                                                Text("加载更多")
                                                    .fontWeight(.medium)
                                            }
                                            Spacer()
                                        }
                                    }
                                    .disabled(isSearching)
                                }
                            }
                        }
                        .listStyle(.insetGrouped)
                        .scrollContentBackground(.hidden)
                        .adaptiveSoftScrollEdge()
                    }
                }
            }
            .navigationTitle("全站搜索")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if showCloseButton {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("关闭") { dismiss() }
                    }
                }
            }
            .searchable(
                text: $keyword,
                placement: showCloseButton ? .navigationBarDrawer(displayMode: .always) : .automatic,
                prompt: "输入文件名关键词"
            )
            .onAppear {
                guard !hasInitializedScope else { return }
                hasInitializedScope = true
                if canToggleSubtree && appState.cryptContext(for: server, path: startParent) != nil {
                    searchCurrentSubtreeOnly = true
                }
            }
            .onChange(of: server.id) { _, _ in
                resetSearchState()
            }
            .onDisappear {
                debounceTask?.cancel()
                debounceTask = nil
            }
            .onChange(of: keyword) { _, newValue in
                debounceTask?.cancel()
                let trimmed = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmed.isEmpty else {
                    searchGeneration += 1
                    results = []
                    cachedFilteredResults = []
                    localVaultResultIDs = []
                    lastExecutedAPIScope = nil
                    totalCount = 0
                    errorMessage = nil
                    hasSearched = false
                    isSearching = false
                    return
                }
                debounceTask = Task {
                    try? await Task.sleep(nanoseconds: 320_000_000)
                    guard !Task.isCancelled else { return }
                    await runSearch(reset: true)
                }
            }
            .onChange(of: scopeFilter) { _, _ in recomputeFilteredResults() }
            .onSubmit(of: .search) {
                debounceTask?.cancel()
                Task { await runSearch(reset: true) }
            }
            .fullScreenCover(item: $galleryPresentation) { pres in
                ImageGalleryView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    images: pres.items,
                    startIndex: pres.startIndex
                )
            }
            .fullScreenCover(item: $videoPresentation) { pres in
                VideoPlayerView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    playlist: pres.playlist,
                    startIndex: pres.startIndex
                )
            }
            .fullScreenCover(item: $genericPreviewPresentation) { pres in
                GenericFilePreviewDispatcher(presentation: pres)
            }
            .alert("提示", isPresented: Binding(
                get: { toastMessage != nil },
                set: { if !$0 { toastMessage = nil } }
            )) {
                Button("确定", role: .cancel) { toastMessage = nil }
            } message: {
                Text(toastMessage ?? "")
            }
        }
    }

    private func resolveURL(for node: SearchResultNode) async -> URL? {
        guard let base = server.baseURL else { return nil }
        if let api = appState.api(for: server),
           let info = try? await api.getFile(
            path: node.fullPath,
            password: appState.folderPassword(serverID: server.id, path: node.parent)
           ),
           !info.rawURL.isEmpty,
           let resolved = PathUtils.resolveMediaURL(info.rawURL, serverBase: base) {
            return resolved
        }
        return PathUtils.directDownloadURL(base: base, path: node.fullPath, sign: nil)
    }

    private func copySearchResultLink(node: SearchResultNode, object: OpenListObject) async {
        if appState.cryptContext(for: server, path: node.fullPath) != nil {
            toastMessage = "加密盘文件不支持复制服务端直链。"
            return
        }
        guard let url = await resolveURL(for: node) else {
            toastMessage = "无法获取直链。"
            return
        }
        let safeURL = PathUtils.sanitizedShareURL(url)
        UIPasteboard.general.string = safeURL.absoluteString
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        toastMessage = "已复制直链到剪贴板。"
    }

    private func downloadSearchResultOffline(node: SearchResultNode, object: OpenListObject) async {
        if offlineManager.isDownloaded(serverID: server.id, path: node.fullPath) {
            toastMessage = "该文件已离线缓存。"
            return
        }
        if offlineManager.isDownloading(serverID: server.id, path: node.fullPath) {
            toastMessage = "该文件已在下载队列中。"
            return
        }
        if let ctx = appState.cryptContext(for: server, path: node.fullPath) {
            OfflineManager.shared.enqueueCryptDirect(
                server: server,
                path: node.fullPath,
                object: object,
                cryptContext: ctx
            )
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            toastMessage = "已加入直连加密离线队列。"
            return
        }
        guard let url = await resolveURL(for: node) else {
            toastMessage = "无法获取下载地址。"
            return
        }
        OfflineManager.shared.enqueue(
            server: server,
            path: node.fullPath,
            object: object,
            remoteURL: url,
            token: appState.token(for: server)
        )
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        toastMessage = "已加入离线下载队列。"
    }

    private var searchControls: some View {
        VStack(spacing: 10) {
            ScrollView(.horizontal, showsIndicators: false) {
                AdaptiveGlassContainer(spacing: 8) {
                    HStack(spacing: 8) {
                        ForEach(BrowserFilter.allCases) { f in
                            let selected = scopeFilter == f
                            Button {
                                let filterChanged = (f != scopeFilter)
                                let newScope = apiScope(for: f)
                                let previousScope = lastExecutedAPIScope ?? apiScope(for: scopeFilter)
                                scopeFilter = f
                                recomputeFilteredResults()
                                let needsServerRefetch = (newScope != previousScope)
                                let hasEnabledVault = EncryptedVaultIndex.isIndexingEnabled()
                                    && hasEnabledCryptProfilesOnServer
                                if hasSearched
                                    && (needsServerRefetch || (filterChanged && hasEnabledVault))
                                    && !keyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    Task { await runSearch(reset: true) }
                                }
                            } label: {
                                Text(f.label)
                                    .font(.caption.weight(selected ? .semibold : .medium))
                                    .foregroundColor(selected ? .white : .primary)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 6)
                                    .adaptiveGlassCapsule(tint: selected ? .accentColor : nil, interactive: true)
                            }
                            .buttonStyle(.plain)
                        }

                        if canToggleSubtree {
                            Divider().frame(height: 18)

                            Button {
                                searchCurrentSubtreeOnly.toggle()
                                if hasSearched && !keyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    Task { await runSearch(reset: true) }
                                }
                            } label: {
                                Label(
                                    searchCurrentSubtreeOnly ? "仅当前目录树" : "整个站点",
                                    systemImage: searchCurrentSubtreeOnly ? "folder.fill" : "globe"
                                )
                                .font(.caption.weight(.medium))
                                .foregroundColor(.primary)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 6)
                                .adaptiveGlassCapsule(interactive: true)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 6)
                }
            }

            if isSearchingInsideCryptScope {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "lock.shield.fill")
                        .font(.caption)
                        .foregroundStyle(.green)
                        .padding(.top, 1)
                    Text("当前范围位于加密盘内：仅搜索本机加密索引，不会向服务端 /api/fs/search 发送明文关键词。")
                        .font(.caption2)
                        .foregroundColor(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(Color.green.opacity(0.10), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .padding(.horizontal, 14)
            } else if hasEnabledCryptProfilesOnServer {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "info.circle.fill")
                        .font(.caption)
                        .foregroundStyle(.orange)
                        .padding(.top, 1)
                    Text("隐私提示：全站远程搜索仅检索服务端非加密目录，加密盘文件仅在本机加密索引中搜索（绝不向服务端发送加密盘路径）；但全站搜索关键词仍会发送给服务端用于检索非加密目录。")
                        .font(.caption2)
                        .foregroundColor(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(Color.orange.opacity(0.10), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .padding(.horizontal, 14)
            }
        }
    }

    @ViewBuilder
    private func resultRow(for node: SearchResultNode) -> some View {
        let obj = node.toObject()
        let fullPath = node.fullPath
        if obj.isFolder {
            NavigationLink {
                BrowserView(server: server, path: fullPath)
            } label: {
                rowContent(node: node, object: obj)
            }
        } else {
            let alreadyOffline = offlineManager.isDownloaded(serverID: server.id, path: fullPath)
            let isQueued = offlineManager.isDownloading(serverID: server.id, path: fullPath)
            let isCryptItem = appState.cryptContext(for: server, path: fullPath) != nil
            Button {
                if obj.isVideo {
                    if appState.preferredPlayer == .system || isCryptItem {
                        videoPresentation = VideoPresentation(server: server, playlist: [obj], startIndex: 0, directoryPath: node.parent)
                    } else {
                        Task { await openVideoInExternalPlayer(node: node, object: obj, app: appState.preferredPlayer) }
                    }
                } else if obj.isImage {
                    galleryPresentation = GalleryPresentation(server: server, items: [obj], startIndex: 0, directoryPath: node.parent)
                } else if obj.isAudio {
                    Task { await playAudioResult(node: node, object: obj) }
                } else {
                    genericPreviewPresentation = GenericFilePreviewPresentation(
                        server: server,
                        filePath: fullPath,
                        object: obj
                    )
                }
            } label: {
                rowContent(node: node, object: obj)
            }
            .buttonStyle(.plain)
            .contextMenu {
                Button {
                    let added = appState.toggleFavorite(server: server, path: fullPath, object: obj)
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    toastMessage = added ? "已加入收藏" : "已取消收藏"
                } label: {
                    let fav = appState.isFavorite(serverID: server.id, path: fullPath, isFolder: false)
                    Label(fav ? "取消收藏" : "加入收藏", systemImage: fav ? "star.slash" : "star")
                }
                Button {
                    Task { await downloadSearchResultOffline(node: node, object: obj) }
                } label: {
                    Label(
                        alreadyOffline ? "已离线缓存" : (isQueued ? "正在下载中..." : "下载离线缓存"),
                        systemImage: alreadyOffline ? "checkmark.circle.fill" : "arrow.down.circle"
                    )
                }
                .disabled(alreadyOffline || isQueued)
                if !isCryptItem {
                    Button {
                        Task { await copySearchResultLink(node: node, object: obj) }
                    } label: {
                        Label("复制直链", systemImage: "doc.on.doc")
                    }
                }
            }
        }
    }

    private func openVideoInExternalPlayer(node: SearchResultNode, object: OpenListObject, app: ExternalPlayerApp) async {
        if appState.cryptContext(for: server, path: node.fullPath) != nil {
            toastMessage = "加密盘视频仅支持在内置播放器中本地解密播放。"
            return
        }
        guard let url = await resolveURL(for: node) else {
            toastMessage = "无法获取该视频的直链地址。"
            return
        }
        appState.recordHistory(server: server, path: node.fullPath, object: object)
        if !ExternalPlayerLauncher.open(app, streamURL: url) {
            toastMessage = "未安装 \(app.displayName)，或无法调起外部播放器。"
        }
    }

    private func playAudioResult(node: SearchResultNode, object: OpenListObject) async {
        let fullPath = node.fullPath
        if let local = OfflineManager.shared.localURL(serverID: server.id, path: fullPath) {
            AudioPlayerManager.shared.play(queue: [
                AudioTrackItem(
                    serverID: server.id,
                    serverName: server.displayName,
                    path: fullPath,
                    title: object.name,
                    url: local,
                    sameOriginToken: nil
                )
            ], startIndex: 0)
            return
        }
        guard let base = server.baseURL, let url = await resolveURL(for: node) else {
            toastMessage = "无法解析音频播放地址。"
            return
        }
        let tok = PathUtils.isSameOrigin(url, base) ? appState.token(for: server) : nil
        let cryptCtx = appState.cryptContext(for: server, path: fullPath)
        AudioPlayerManager.shared.play(queue: [
            AudioTrackItem(
                serverID: server.id,
                serverName: server.displayName,
                path: fullPath,
                title: object.name,
                url: url,
                sameOriginToken: tok,
                cryptContext: cryptCtx
            )
        ], startIndex: 0)
    }

    private func rowContent(node: SearchResultNode, object: OpenListObject) -> some View {
        HStack(spacing: 12) {
            FileThumbnailView(
                server: server,
                path: node.fullPath,
                object: object,
                cornerRadius: 8,
                contentMode: .fill,
                showBadges: false
            )
            .frame(width: 48, height: 48)

            VStack(alignment: .leading, spacing: 3) {
                Text(node.name)
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(.primary)
                    .lineLimit(1)
                Text(node.parent)
                    .font(.caption2.monospaced())
                    .foregroundColor(.secondary)
                    .lineLimit(1)
                if !object.isFolder || localVaultResultIDs.contains(node.id) {
                    HStack(spacing: 6) {
                        if !object.isFolder {
                            Text(Formatters.byteCount(node.size))
                                .font(.caption2.monospacedDigit())
                                .foregroundColor(.secondary)
                        }
                        if localVaultResultIDs.contains(node.id) {
                            Label("加密索引", systemImage: "lock.shield.fill")
                                .font(.caption2.weight(.medium))
                                .foregroundStyle(.green)
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(Color.green.opacity(0.14), in: Capsule())
                        }
                    }
                }
            }
            Spacer()
            if object.isVideo {
                Image(systemName: "play.circle.fill")
                    .foregroundColor(.accentColor)
            } else if object.isImage {
                Image(systemName: "photo")
                    .foregroundColor(.secondary)
            }
        }
        .padding(.vertical, 2)
    }

    private func runSearch(reset: Bool) async {
        let trimmed = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        let parentPath = activeParentPath
        let isCryptScope = appState.cryptContext(for: server, path: parentPath) != nil

        if isCryptScope && !reset {
            // Local EncryptedVaultIndex returns the full ranked result set on page 1; never fall through to remote /api/fs/search.
            return
        }

        if !isCryptScope && appState.api(for: server) == nil {
            errorMessage = "服务器地址无效。"
            return
        }

        searchGeneration += 1
        let gen = searchGeneration
        let targetPage = reset ? 1 : currentPage + 1

        if reset {
            currentPage = 1
            results = []
            cachedFilteredResults = []
            localVaultResultIDs = []
            totalCount = 0
            errorMessage = nil
        }

        isSearching = true
        defer {
            if gen == searchGeneration {
                isSearching = false
                hasSearched = true
            }
        }

        let currentScope = apiScope(for: scopeFilter)

        var vaultHits: [SearchResultNode] = []
        if reset {
            let enabledProfiles = enabledCryptProfilesForServer
            if !enabledProfiles.isEmpty && EncryptedVaultIndex.isIndexingEnabled() {
                var creds: [UUID: VaultProfileCredential] = [:]
                for profile in enabledProfiles {
                    creds[profile.id] = VaultProfileCredential(
                        password: appState.cryptPassword(for: profile.id),
                        salt: appState.cryptSalt(for: profile.id)
                    )
                }
                let subtreePrefix: String? = (isCryptScope || (canToggleSubtree && searchCurrentSubtreeOnly)) ? parentPath : nil
                vaultHits = await EncryptedVaultIndex.shared.search(
                    serverID: server.id,
                    profiles: enabledProfiles,
                    credentials: creds,
                    keyword: trimmed,
                    filter: scopeFilter,
                    subtreePrefix: subtreePrefix,
                    limit: 150
                )
                guard gen == searchGeneration else { return }
            }
        }

        if isCryptScope {
            if !EncryptedVaultIndex.isIndexingEnabled() {
                errorMessage = "当前位于加密盘目录，为保护隐私已禁止向服务端发送明文搜索词。请先在「设置 → 加密盘直连本地解密」中启用本地加密索引。"
                return
            }
            var seenIDs: Set<String> = []
            var dedupedVaultHits: [SearchResultNode] = []
            dedupedVaultHits.reserveCapacity(vaultHits.count)
            for node in vaultHits {
                if seenIDs.insert(node.id).inserted {
                    dedupedVaultHits.append(node)
                }
            }
            results = dedupedVaultHits
            localVaultResultIDs = Set(dedupedVaultHits.map(\.id))
            totalCount = Int64(dedupedVaultHits.count)
            currentPage = 1
            lastExecutedAPIScope = currentScope
            errorMessage = nil
            recomputeFilteredResults()
            return
        }

        guard let api = appState.api(for: server) else {
            errorMessage = "服务器地址无效。"
            return
        }
        let folderPassword = appState.folderPassword(serverID: server.id, path: parentPath)

        do {
            let page = try await api.search(
                parent: parentPath,
                keywords: trimmed,
                scope: currentScope,
                page: targetPage,
                perPage: pageSize,
                password: folderPassword
            )
            guard gen == searchGeneration else { return }
            currentPage = targetPage
            lastExecutedAPIScope = currentScope
            if reset {
                var seenIDs: Set<String> = []
                var merged: [SearchResultNode] = []
                merged.reserveCapacity(vaultHits.count + page.content.count)
                for node in vaultHits {
                    if seenIDs.insert(node.id).inserted {
                        merged.append(node)
                    }
                }
                for node in page.content {
                    if seenIDs.insert(node.id).inserted {
                        merged.append(node)
                    }
                }
                results = merged
                localVaultResultIDs = Set(vaultHits.map(\.id))
                totalCount = max(page.total, Int64(merged.count))
            } else {
                var seenIDs = Set(results.map(\.id))
                for node in page.content {
                    if seenIDs.insert(node.id).inserted {
                        results.append(node)
                    }
                }
                totalCount = max(page.total, Int64(results.count))
            }
            recomputeFilteredResults()
        } catch {
            guard gen == searchGeneration else { return }
            if reset && !vaultHits.isEmpty {
                var seenIDs: Set<String> = []
                var dedupedVaultHits: [SearchResultNode] = []
                dedupedVaultHits.reserveCapacity(vaultHits.count)
                for node in vaultHits {
                    if seenIDs.insert(node.id).inserted {
                        dedupedVaultHits.append(node)
                    }
                }
                results = dedupedVaultHits
                localVaultResultIDs = Set(dedupedVaultHits.map(\.id))
                totalCount = Int64(dedupedVaultHits.count)
                lastExecutedAPIScope = currentScope
                errorMessage = nil
                recomputeFilteredResults()
                return
            }
            let desc = error.localizedDescription
            let formatted: String
            if desc.lowercased().contains("index") || desc.contains("500") {
                formatted = "\(desc)\n\n提示：请确认 OpenList 后台「设置 → 索引」已启用并完成索引构建。"
            } else {
                formatted = desc
            }
            if results.isEmpty {
                errorMessage = formatted
            } else {
                toastMessage = "加载更多失败：\(desc)"
            }
        }
    }
}
