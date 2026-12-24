import SwiftUI
import UIKit
import Photos
import PhotosUI
import UniformTypeIdentifiers

struct GalleryPresentation: Identifiable {
    let id = UUID()
    let server: ServerConfig
    let items: [OpenListObject]
    let startIndex: Int
    let directoryPath: String
}

struct VideoPresentation: Identifiable {
    let id = UUID()
    let server: ServerConfig
    let playlist: [OpenListObject]
    let startIndex: Int
    let directoryPath: String
}

struct BrowserView: View {
    @EnvironmentObject private var appState: AppState
    @ObservedObject private var offlineManager = OfflineManager.shared
    @Namespace private var filterNamespace

    let server: ServerConfig
    let path: String

    @State private var items: [OpenListObject] = []
    @State private var cachedFilteredItems: [OpenListObject] = []
    @State private var siblingCoverMap: [String: OpenListObject] = [:]
    @State private var hiddenSidecarCount: Int = 0
    @State private var videoCount: Int = 0
    @State private var imageCount: Int = 0
    @State private var audioCount: Int = 0
    @State private var documentCount: Int = 0
    @State private var archiveCount: Int = 0
    @State private var folderCount: Int = 0
    @State private var decryptedTitle: String?
    @State private var decryptedBreadcrumb: String?
    @State private var provider: String = ""
    @State private var headerMarkdown: String = ""
    @State private var readmeMarkdown: String = ""
    @State private var canWrite: Bool = false
    @State private var isLoading: Bool = false
    @State private var loadGeneration: Int = 0
    @State private var loadedDirectoryKey: String = ""
    @State private var hasLoadedOnce: Bool = false
    @State private var errorMessage: String?
    @State private var showPasswordSheet: Bool = false
    @State private var searchText: String = ""
    @State private var filter: BrowserFilter = .all
    @State private var galleryPresentation: GalleryPresentation?
    @State private var videoPresentation: VideoPresentation?
    @State private var genericPreviewPresentation: GenericFilePreviewPresentation?
    @State private var actionAlertMessage: String?
    @State private var resolvingCount: Int = 0
    @State private var pendingAudioTask: Task<Void, Never>?
    @State private var showAddServer: Bool = false
    @State private var showGlobalSearch: Bool = false
    @State private var serverTotalCount: Int64 = 0
    @State private var isSelectionMode: Bool = false
    @State private var selectedIDs: Set<String> = []
    @State private var isBatchBusy: Bool = false
    @GestureState private var pinchScale: CGFloat = 1.0
    @State private var pinchScaleAccumulator: CGFloat = 1.0
    @State private var showNewFolderAlert: Bool = false
    @State private var newFolderName: String = ""
    @State private var renameTarget: OpenListObject?
    @State private var renameText: String = ""
    @State private var deleteTargets: [OpenListObject] = []
    @State private var showDeleteConfirm: Bool = false
    @State private var moveTargets: [OpenListObject] = []
    @State private var showMoveSheet: Bool = false
    @State private var showUploadPicker: Bool = false
    @State private var uploadItems: [PhotosPickerItem] = []
    @State private var uploadStatusText: String?
    @State private var showMediaLibrary: Bool = false
    @State private var encryptedViewToken = UUID()
    @State private var isViewVisible: Bool = false

    private var isResolvingExternal: Bool { resolvingCount > 0 }
    private var normalizedPath: String { PathUtils.normalizePath(path) }
    private var directoryTaskID: String {
        "\(server.id.uuidString)|\(server.baseURLString)|\(normalizedPath)"
    }
    private var isRootDirectory: Bool {
        normalizedPath == PathUtils.normalizePath(server.rootPath) || normalizedPath == "/"
    }

    private var displayTitle: String {
        if isRootDirectory {
            return server.displayName
        }
        return decryptedTitle ?? (normalizedPath as NSString).lastPathComponent
    }

    private var filteredItems: [OpenListObject] { cachedFilteredItems }

    private var selectedObjects: [OpenListObject] {
        cachedFilteredItems.filter { selectedIDs.contains($0.id) }
    }

    private func recomputeFilteredItems() {
        var vc = 0, ic = 0, ac = 0, dc = 0, arc = 0, fc = 0
        var imagesByStem: [String: OpenListObject] = [:]
        let extRank: (String) -> Int = { ext in
            switch ext {
            case "jpg": return 4
            case "jpeg": return 3
            case "webp": return 2
            case "png": return 1
            default: return 0
            }
        }
        for obj in items {
            if obj.isVideo { vc += 1 }
            if obj.isImage {
                ic += 1
                let ext = obj.fileExtension
                if extRank(ext) > 0 {
                    let stem = ((obj.name as NSString).deletingPathExtension).lowercased()
                    if !stem.isEmpty {
                        if let existing = imagesByStem[stem], extRank(existing.fileExtension) >= extRank(ext) {
                            continue
                        }
                        imagesByStem[stem] = obj
                    }
                }
            }
            if obj.isAudio { ac += 1 }
            if obj.isDocumentLike { dc += 1 }
            if obj.isArchive { arc += 1 }
            if obj.isFolder { fc += 1 }
        }
        var coverMap: [String: OpenListObject] = [:]
        var hiddenIDs: Set<String> = []
        if appState.pairSiblingVideoCovers {
            for obj in items where obj.isVideo {
                let stem = ((obj.name as NSString).deletingPathExtension).lowercased()
                if let img = imagesByStem[stem] {
                    coverMap[obj.id] = img
                    hiddenIDs.insert(img.id)
                }
            }
        }
        siblingCoverMap = coverMap
        hiddenSidecarCount = hiddenIDs.count
        videoCount = vc
        imageCount = ic
        audioCount = ac
        documentCount = dc
        archiveCount = arc
        folderCount = fc

        var result = items
        if appState.pairSiblingVideoCovers && !hiddenIDs.isEmpty && filter != .image {
            result = result.filter { !hiddenIDs.contains($0.id) }
        }
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !q.isEmpty {
            result = result.filter { $0.name.lowercased().contains(q) }
        }
        switch filter {
        case .all: break
        case .video: result = result.filter(\.isVideo)
        case .image: result = result.filter(\.isImage)
        case .audio: result = result.filter(\.isAudio)
        case .document: result = result.filter(\.isDocumentLike)
        case .archive: result = result.filter(\.isArchive)
        case .folder: result = result.filter(\.isFolder)
        }
        let sortField = appState.sortField
        let ascending = appState.sortAscending
        result.sort { lhs, rhs in
            if lhs.isFolder != rhs.isFolder {
                return lhs.isFolder
            }
            let ordered: Bool
            switch sortField {
            case .name:
                ordered = lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
            case .modified:
                if lhs.modified == rhs.modified {
                    ordered = lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
                } else {
                    ordered = lhs.modified < rhs.modified
                }
            case .size:
                if lhs.size == rhs.size {
                    ordered = lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
                } else {
                    ordered = lhs.size < rhs.size
                }
            }
            return ascending ? ordered : !ordered
        }
        cachedFilteredItems = result
        if !selectedIDs.isEmpty {
            let visibleIDs = Set(result.map(\.id))
            selectedIDs = selectedIDs.intersection(visibleIDs)
        }
    }

    private var gridColumns: [GridItem] {
        let count = max(2, min(4, appState.gridColumnCount))
        let spacing: CGFloat = appState.compactMediaWall ? 4 : (count >= 4 ? 8 : 12)
        return Array(repeating: GridItem(.flexible(), spacing: spacing), count: count)
    }

    var body: some View {
        let withNav = mainZStack
            .navigationTitle(displayTitle)
            .navigationBarTitleDisplayMode(isRootDirectory ? .large : .inline)
            .searchable(text: $searchText, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "筛选当前目录")
            .toolbar { browserToolbar }
        let withLifecycle = applyLifecycle(to: withNav)
        let withSheets = applySheets(to: withLifecycle)
        let withAlerts = applyAlerts(to: withSheets)
        return applyPresentations(to: withAlerts)
    }

    private var mainZStack: some View {
        ZStack {
            AmbientGlassBackground()

            contentView

            if isSelectionMode || uploadStatusText != nil {
                VStack {
                    Spacer()
                    VStack(spacing: 8) {
                        if let uploadStatusText {
                            HStack(spacing: 10) {
                                ProgressView()
                                Text(uploadStatusText)
                                    .font(.subheadline.weight(.medium))
                            }
                            .padding(.horizontal, 18)
                            .padding(.vertical, 12)
                            .adaptiveGlassCapsule()
                        }

                        if isSelectionMode {
                            BatchSelectionBar(
                                selectedCount: selectedObjects.count,
                                fileCount: selectedObjects.filter { !$0.isFolder }.count,
                                imageCount: selectedObjects.filter(\.isImage).count,
                                canWrite: canWrite,
                                isBusy: isBatchBusy,
                                onFavorite: batchFavoriteSelected,
                                onCopyLinks: { Task { await batchCopySelectedLinks() } },
                                onSaveImages: { Task { await batchSaveSelectedImages() } },
                                onMove: {
                                    moveTargets = selectedObjects
                                    showMoveSheet = true
                                },
                                onDelete: {
                                    deleteTargets = selectedObjects
                                    showDeleteConfirm = true
                                }
                            )
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                        }
                    }
                    .padding(.bottom, 10)
                }
            }

            if isResolvingExternal {
                Color.black.opacity(0.22)
                    .ignoresSafeArea()
                VStack(spacing: 12) {
                    ProgressView()
                    Text("正在获取直链...")
                        .font(.subheadline.weight(.medium))
                }
                .padding(.horizontal, 26)
                .padding(.vertical, 22)
                .adaptiveGlassRect(cornerRadius: 22)
            }
        }
    }

    @ToolbarContentBuilder
    private var browserToolbar: some ToolbarContent {
            if isSelectionMode {
                ToolbarItem(placement: .navigationBarLeading) {
                    let allSelected = !filteredItems.isEmpty && selectedObjects.count == filteredItems.count
                    Button(allSelected ? "全不选" : "全选") {
                        if allSelected {
                            selectedIDs.removeAll()
                        } else {
                            selectedIDs = Set(filteredItems.map(\.id))
                        }
                        UISelectionFeedbackGenerator().selectionChanged()
                    }
                    .disabled(filteredItems.isEmpty)
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("完成") {
                        withAnimation(.easeInOut(duration: 0.2)) {
                            isSelectionMode = false
                            selectedIDs.removeAll()
                        }
                    }
                    .fontWeight(.semibold)
                }
            } else {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                if server.allowMediaLibrary {
                    Button {
                        showMediaLibrary = true
                    } label: {
                        Image(systemName: "film.stack")
                    }
                }

                Button {
                    showGlobalSearch = true
                } label: {
                    Image(systemName: "sparkle.magnifyingglass")
                }

                Button {
                    withAnimation(.spring(response: 0.32, dampingFraction: 0.82)) {
                        appState.layoutMode = (appState.layoutMode == .grid) ? .list : .grid
                    }
                } label: {
                    Image(systemName: appState.layoutMode == .grid ? "list.bullet" : "square.grid.2x2")
                }

                Menu {
                    if canWrite {
                        if let rawCryptProfile = appState.matchingCryptRemoteProfile(serverID: server.id, path: path) {
                            Button {
                                actionAlertMessage = "当前位于原始加密远端目录，直接新建/上传/重命名会写入未加密的明文名称。请切换到对应的 Crypt 挂载点（\(rawCryptProfile.normalizedMountPath)）再执行写操作。"
                            } label: {
                                Label("写操作已保护（前往 \(rawCryptProfile.normalizedMountPath)）", systemImage: "lock.shield")
                            }
                            Divider()
                        } else {
                            Button {
                                newFolderName = ""
                                showNewFolderAlert = true
                            } label: {
                                Label("新建文件夹", systemImage: "folder.badge.plus")
                            }
                            Button {
                                showUploadPicker = true
                            } label: {
                                Label("从相册上传", systemImage: "arrow.up.circle")
                            }
                            Divider()
                        }
                    }
                    if server.allowMediaLibrary {
                        Button {
                            showMediaLibrary = true
                        } label: {
                            Label("媒体库海报墙", systemImage: "film.stack")
                        }
                    }
                    Button {
                        withAnimation(.easeInOut(duration: 0.2)) {
                            appState.pairSiblingVideoCovers.toggle()
                        }
                        UISelectionFeedbackGenerator().selectionChanged()
                    } label: {
                        Label(
                            appState.pairSiblingVideoCovers ? "显示同名封面图片" : "合并同名视频封面",
                            systemImage: "photo.on.rectangle.angled"
                        )
                    }
                    Button {
                        withAnimation(.easeInOut(duration: 0.2)) {
                            isSelectionMode = true
                            selectedIDs.removeAll()
                        }
                    } label: {
                        Label("多选批量操作", systemImage: "checkmark.circle")
                    }
                    if appState.layoutMode == .grid {
                        Menu("网格密度（\(appState.gridColumnCount) 列）") {
                            ForEach([2, 3, 4], id: \.self) { cols in
                                Button {
                                    withAnimation(.spring(response: 0.3, dampingFraction: 0.8)) {
                                        appState.gridColumnCount = cols
                                    }
                                    UISelectionFeedbackGenerator().selectionChanged()
                                } label: {
                                    HStack {
                                        Text("\(cols) 列")
                                        if appState.gridColumnCount == cols {
                                            Image(systemName: "checkmark")
                                        }
                                    }
                                }
                            }
                            Divider()
                            Button {
                                withAnimation(.spring(response: 0.3, dampingFraction: 0.8)) {
                                    appState.compactMediaWall.toggle()
                                }
                            } label: {
                                Label(
                                    appState.compactMediaWall ? "关闭纯图墙模式" : "纯图墙紧凑模式",
                                    systemImage: appState.compactMediaWall ? "rectangle.grid.2x2" : "square.grid.3x3.fill"
                                )
                            }
                        }
                    }
                    Button {
                        let folderObj = OpenListObject(
                            name: displayTitle,
                            isDir: true,
                            type: OpenListFileKind.folder.rawValue
                        )
                        let added = appState.toggleFavorite(server: server, path: normalizedPath, object: folderObj)
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        actionAlertMessage = added ? "已收藏当前目录。" : "已取消收藏当前目录。"
                    } label: {
                        let fav = appState.isFavorite(serverID: server.id, path: normalizedPath, isFolder: true)
                        Label(fav ? "取消收藏此目录" : "收藏此目录", systemImage: fav ? "star.slash" : "star")
                    }
                    Divider()
                    Picker("排序字段", selection: $appState.sortField) {
                        ForEach(SortField.allCases) { field in
                            Text(field.label).tag(field)
                        }
                    }
                    Divider()
                    Button {
                        appState.sortAscending.toggle()
                    } label: {
                        Label(
                            appState.sortAscending ? "切换为降序" : "切换为升序",
                            systemImage: appState.sortAscending ? "arrow.down" : "arrow.up"
                        )
                    }
                    Divider()
                    Button {
                        Task {
                            await ThumbnailLoader.shared.resetFailures()
                            await loadDirectory(forceRefresh: true)
                        }
                    } label: {
                        Label("刷新目录与封面", systemImage: "arrow.clockwise")
                    }
                    if appState.servers.count > 1 || isRootDirectory {
                        Divider()
                        Menu("切换服务器") {
                            ForEach(appState.servers) { s in
                                Button {
                                    appState.selectServer(s)
                                } label: {
                                    HStack {
                                        Text(s.displayName)
                                        if s.id == server.id {
                                            Image(systemName: "checkmark")
                                        }
                                    }
                                }
                            }
                            Button {
                                showAddServer = true
                            } label: {
                                Label("添加服务器...", systemImage: "plus")
                            }
                        }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
            }
        }
    }

    private func applyLifecycle<V: View>(to view: V) -> some View {
        view
            .refreshable {
                await ThumbnailLoader.shared.resetFailures()
                await loadDirectory(forceRefresh: true)
            }
            .task(id: directoryTaskID) {
                if loadedDirectoryKey != directoryTaskID {
                    loadedDirectoryKey = directoryTaskID
                    items = []
                    cachedFilteredItems = []
                    siblingCoverMap = [:]
                    hiddenSidecarCount = 0
                    decryptedTitle = nil
                    decryptedBreadcrumb = nil
                    errorMessage = nil
                    hasLoadedOnce = false
                    isSelectionMode = false
                    selectedIDs.removeAll()
                    await loadDirectory(forceRefresh: false)
                } else if !hasLoadedOnce {
                    await loadDirectory(forceRefresh: false)
                }
            }
            .onAppear {
                isViewVisible = true
                syncEncryptedViewPresence(isVisible: true)
            }
            .onChange(of: path) { _, _ in
                syncEncryptedViewPresence(isVisible: isViewVisible)
            }
            .onChange(of: server.id) { _, _ in
                syncEncryptedViewPresence(isVisible: isViewVisible)
            }
            .onDisappear {
                isViewVisible = false
                pendingAudioTask?.cancel()
                pendingAudioTask = nil
                syncEncryptedViewPresence(isVisible: false)
            }
            .onChange(of: searchText) { _, _ in recomputeFilteredItems() }
            .onChange(of: filter) { _, _ in recomputeFilteredItems() }
            .onChange(of: appState.sortField) { _, _ in recomputeFilteredItems() }
            .onChange(of: appState.sortAscending) { _, _ in recomputeFilteredItems() }
            .onChange(of: appState.pairSiblingVideoCovers) { _, _ in recomputeFilteredItems() }
            .onChange(of: appState.cryptProfiles) { oldProfiles, newProfiles in
                let oldForServer = oldProfiles.filter { $0.serverID == server.id }
                let newForServer = newProfiles.filter { $0.serverID == server.id }
                guard oldForServer != newForServer else { return }
                syncEncryptedViewPresence(isVisible: isViewVisible)
                Task {
                    await loadDirectory(forceRefresh: false)
                }
            }
    }

    private func syncEncryptedViewPresence(isVisible: Bool) {
        let isEncrypted = isVisible && (appState.cryptContext(for: server, path: normalizedPath) != nil)
        AppLockManager.shared.setEncryptedContentActive(isEncrypted, token: encryptedViewToken)
    }

    private func applySheets<V: View>(to view: V) -> some View {
        let excludedMovePaths = Set(
            moveTargets.filter(\.isFolder).map { PathUtils.join(directory: normalizedPath, name: $0.wireName) }
        )
        let srcCryptID = appState.matchingCryptRemoteProfile(serverID: server.id, path: normalizedPath)?.id
        return view
            .sheet(isPresented: $showPasswordSheet) {
                PasswordPromptSheet(
                    path: path,
                    onSubmit: { pwd in
                        try await verifyAndLoadDirectory(withPassword: pwd)
                    },
                    onCancel: {
                        showPasswordSheet = false
                    }
                )
                .presentationDetents([.medium, .large])
            }
            .sheet(isPresented: $showAddServer) {
                NavigationStack {
                    ServerSetupView(editingServer: nil, isInitialSetup: false)
                }
            }
            .sheet(isPresented: $showGlobalSearch) {
                GlobalSearchView(server: server, startParent: normalizedPath)
            }
            .sheet(isPresented: $showMediaLibrary) {
                MediaLibraryView(server: server)
            }
            .sheet(isPresented: $showMoveSheet, onDismiss: { moveTargets = [] }) {
                DirectoryPickerSheet(
                    server: server,
                    initialPath: normalizedPath,
                    excludedPaths: excludedMovePaths,
                    sourceCryptRemoteID: srcCryptID
                ) { dstDir in
                    let targets = moveTargets
                    moveTargets = []
                    Task { await performMove(items: targets, to: dstDir) }
                }
            }
            .photosPicker(
                isPresented: $showUploadPicker,
                selection: $uploadItems,
                maxSelectionCount: 10,
                matching: .any(of: [.images, .videos])
            )
            .onChange(of: uploadItems) { _, newItems in
                guard !newItems.isEmpty else { return }
                let batch = newItems
                uploadItems = []
                Task { await performUploads(batch) }
            }
    }

    private func applyAlerts<V: View>(to view: V) -> some View {
        let sidecarCount = exclusiveSidecars(for: deleteTargets).count
        let deleteTitle: String = sidecarCount > 0
            ? "确定从服务器永久删除选中的 \(deleteTargets.count) 项？（另有 \(sidecarCount) 张独占同名封面图片）"
            : "确定从服务器永久删除选中的 \(deleteTargets.count) 项？"
        return view
            .alert("新建文件夹", isPresented: $showNewFolderAlert) {
                TextField("文件夹名称", text: $newFolderName)
                Button("取消", role: .cancel) {}
                Button("创建") {
                    let name = newFolderName.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !name.isEmpty else { return }
                    Task { await performCreateFolder(name: name) }
                }
            }
            .alert("重命名", isPresented: Binding(
                get: { renameTarget != nil },
                set: { if !$0 { renameTarget = nil } }
            )) {
                TextField("新名称", text: $renameText)
                Button("取消", role: .cancel) { renameTarget = nil }
                Button("确定") {
                    guard let target = renameTarget else { return }
                    let trimmed = renameText.trimmingCharacters(in: .whitespacesAndNewlines)
                    renameTarget = nil
                    guard !trimmed.isEmpty, trimmed != target.name else { return }
                    Task { await performRename(item: target, newName: trimmed) }
                }
            }
            .confirmationDialog(
                deleteTitle,
                isPresented: $showDeleteConfirm,
                titleVisibility: .visible
            ) {
                if sidecarCount > 0 {
                    Button("连同封面一起删除（共 \(deleteTargets.count + sidecarCount) 项）", role: .destructive) {
                        let targets = deleteTargets
                        deleteTargets = []
                        Task { await performDelete(items: targets, includeSidecars: true) }
                    }
                    Button("仅删除选中视频", role: .destructive) {
                        let targets = deleteTargets
                        deleteTargets = []
                        Task { await performDelete(items: targets, includeSidecars: false) }
                    }
                } else {
                    Button("删除", role: .destructive) {
                        let targets = deleteTargets
                        deleteTargets = []
                        Task { await performDelete(items: targets, includeSidecars: false) }
                    }
                }
                Button("取消", role: .cancel) { deleteTargets = [] }
            }
            .alert("提示", isPresented: Binding(
                get: { actionAlertMessage != nil },
                set: { if !$0 { actionAlertMessage = nil } }
            )) {
                Button("确定", role: .cancel) { actionAlertMessage = nil }
            } message: {
                Text(actionAlertMessage ?? "")
            }
    }

    private func applyPresentations<V: View>(to view: V) -> some View {
        view
            .fullScreenCover(item: $galleryPresentation) { presentation in
                ImageGalleryView(
                    server: presentation.server,
                    directoryPath: presentation.directoryPath,
                    images: presentation.items,
                    startIndex: presentation.startIndex
                )
            }
            .fullScreenCover(item: $videoPresentation) { presentation in
                VideoPlayerView(
                    server: presentation.server,
                    directoryPath: presentation.directoryPath,
                    playlist: presentation.playlist,
                    startIndex: presentation.startIndex
                )
            }
            .fullScreenCover(item: $genericPreviewPresentation) { presentation in
                GenericFilePreviewDispatcher(presentation: presentation)
            }
    }

    @ViewBuilder
    private var contentView: some View {
        if isLoading && items.isEmpty {
            VStack(spacing: 14) {
                ProgressView()
                Text("正在加载目录...")
                    .font(.subheadline)
                    .foregroundColor(.secondary)
            }
            .padding(.horizontal, 28)
            .padding(.vertical, 24)
            .adaptiveGlassRect(cornerRadius: 22)
        } else if let errorMessage, items.isEmpty {
            EmptyStateView(
                systemImage: "exclamationmark.triangle",
                title: "加载失败",
                description: errorMessage,
                actionTitle: "重试",
                action: {
                    Task { await loadDirectory(forceRefresh: false) }
                }
            )
        } else if items.isEmpty {
            EmptyStateView(
                systemImage: "folder",
                title: "目录为空",
                description: "该路径下暂无文件或文件夹。",
                actionTitle: "刷新",
                action: {
                    Task { await loadDirectory(forceRefresh: true) }
                }
            )
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if !isRootDirectory {
                        pathBreadcrumbBar
                    }

                    if !headerMarkdown.isEmpty {
                        DirectoryMarkdownCard(
                            title: "目录公告",
                            icon: "megaphone.fill",
                            markdown: headerMarkdown,
                            defaultExpanded: true
                        )
                    }

                    filterChipsBar

                    if filteredItems.isEmpty {
                        EmptyStateView(
                            systemImage: "magnifyingglass",
                            title: "没有匹配项",
                            description: "请尝试调整筛选条件或搜索关键词。"
                        )
                    } else if appState.layoutMode == .grid {
                        let gridSpacing: CGFloat = appState.compactMediaWall ? 4 : (appState.gridColumnCount >= 4 ? 8 : 14)
                        LazyVGrid(columns: gridColumns, spacing: gridSpacing) {
                            ForEach(filteredItems) { item in
                                gridCell(for: item)
                            }
                        }
                        .padding(.horizontal, appState.compactMediaWall ? 4 : 14)
                        .simultaneousGesture(
                            MagnifyGesture(minimumScaleDelta: 0.08)
                                .updating($pinchScale) { value, state, _ in
                                    state = value.magnification
                                }
                                .onChanged { value in
                                    let mag = value.magnification
                                    let ratio = mag / max(0.01, pinchScaleAccumulator)
                                    if ratio > 1.28 && appState.gridColumnCount > 2 {
                                        withAnimation(.spring(response: 0.28, dampingFraction: 0.8)) {
                                            appState.gridColumnCount -= 1
                                        }
                                        UISelectionFeedbackGenerator().selectionChanged()
                                        pinchScaleAccumulator = mag
                                    } else if ratio < 0.78 && appState.gridColumnCount < 4 {
                                        withAnimation(.spring(response: 0.28, dampingFraction: 0.8)) {
                                            appState.gridColumnCount += 1
                                        }
                                        UISelectionFeedbackGenerator().selectionChanged()
                                        pinchScaleAccumulator = mag
                                    }
                                }
                                .onEnded { _ in
                                    pinchScaleAccumulator = 1.0
                                }
                        )
                    } else {
                        let lastID = cachedFilteredItems.last?.id
                        LazyVStack(spacing: 0) {
                            ForEach(cachedFilteredItems) { item in
                                listRow(for: item)
                                if item.id != lastID {
                                    Divider().padding(.leading, 80)
                                }
                            }
                        }
                        .specularCard(cornerRadius: 20)
                        .padding(.horizontal, 14)
                    }

                    if !readmeMarkdown.isEmpty {
                        DirectoryMarkdownCard(
                            title: "目录说明 (README)",
                            icon: "doc.text.fill",
                            markdown: readmeMarkdown,
                            defaultExpanded: false
                        )
                        .padding(.top, 6)
                    }

                    if !provider.isEmpty {
                        HStack(spacing: 6) {
                            Image(systemName: "externaldrive.connected.to.line.below")
                            if serverTotalCount > Int64(items.count) {
                                Text("\(provider) · 已显示 \(items.count) / \(serverTotalCount) 项")
                            } else {
                                Text("\(provider) · 共 \(items.count) 项")
                            }
                        }
                        .font(.caption2.weight(.medium))
                        .foregroundColor(.secondary)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .adaptiveGlassCapsule()
                        .frame(maxWidth: .infinity, alignment: .center)
                        .padding(.top, 10)
                    }
                }
                .padding(.top, 6)
                .padding(.bottom, isSelectionMode ? 88 : 22)
            }
            .adaptiveSoftScrollEdge()
        }
    }

    private var pathBreadcrumbBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                Image(systemName: "folder")
                    .font(.caption2)
                    .foregroundColor(.accentColor)
                Text(decryptedBreadcrumb ?? normalizedPath)
                    .font(.caption2.monospaced())
                    .foregroundColor(.secondary)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .adaptiveGlassCapsule()
            .padding(.horizontal, 14)
        }
    }

    private var filterChipsBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            AdaptiveGlassContainer(spacing: 8) {
                HStack(spacing: 8) {
                    chipButton(.all, icon: "square.grid.2x2", count: max(0, items.count - hiddenSidecarCount))
                    if videoCount > 0 {
                        chipButton(.video, icon: "play.rectangle.fill", count: videoCount)
                    }
                    if imageCount > 0 {
                        chipButton(.image, icon: "photo.fill", count: imageCount)
                    }
                    if audioCount > 0 {
                        chipButton(.audio, icon: "music.note", count: audioCount)
                    }
                    if documentCount > 0 {
                        chipButton(.document, icon: "doc.text.fill", count: documentCount)
                    }
                    if archiveCount > 0 {
                        chipButton(.archive, icon: "archivebox.fill", count: archiveCount)
                    }
                    if folderCount > 0 {
                        chipButton(.folder, icon: "folder.fill", count: folderCount)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 2)
            }
        }
    }

    private func chipButton(_ target: BrowserFilter, icon: String, count: Int) -> some View {
        let selected = (filter == target)
        return Button {
            withAnimation(.spring(response: 0.34, dampingFraction: 0.78)) {
                filter = target
            }
        } label: {
            HStack(spacing: 5) {
                Image(systemName: icon)
                    .font(.caption2)
                Text(target.label)
                    .font(.caption.weight(selected ? .semibold : .medium))
                Text("\(count)")
                    .font(.caption2.monospacedDigit())
                    .opacity(selected ? 0.88 : 0.6)
            }
            .foregroundColor(selected ? .white : .primary)
            .padding(.horizontal, 13)
            .padding(.vertical, 8)
            .adaptiveGlassCapsule(
                tint: selected ? .accentColor : nil,
                interactive: true
            )
            .adaptiveGlassEffectID(target.rawValue, in: filterNamespace)
        }
        .buttonStyle(.plain)
    }

    @ViewBuilder
    private func gridCell(for item: OpenListObject) -> some View {
        let itemPath = PathUtils.join(directory: path, name: item.wireName)
        let progress = appState.playbackProgress(serverID: server.id, path: itemPath)?.progressRatio ?? 0
        let isSelected = selectedIDs.contains(item.id)

        if isSelectionMode {
            Button {
                toggleSelection(for: item)
            } label: {
                gridCardBody(item: item, itemPath: itemPath, progress: progress, isSelected: isSelected)
            }
            .buttonStyle(.plain)
        } else if item.isFolder {
            NavigationLink {
                BrowserView(server: server, path: itemPath)
            } label: {
                gridCardBody(item: item, itemPath: itemPath, progress: 0, isSelected: false)
            }
            .buttonStyle(.plain)
            .contextMenu {
                itemContextMenu(for: item, itemPath: itemPath)
            }
        } else {
            Button {
                handleTap(item: item)
            } label: {
                gridCardBody(item: item, itemPath: itemPath, progress: progress, isSelected: false)
            }
            .buttonStyle(.plain)
            .contextMenu {
                itemContextMenu(for: item, itemPath: itemPath)
            }
        }
    }

    private func gridCardBody(item: OpenListObject, itemPath: String, progress: Double, isSelected: Bool) -> some View {
        let isFav = appState.isFavorite(serverID: server.id, path: itemPath, isFolder: item.isFolder)
        let aspect: CGFloat = appState.compactMediaWall ? 1.0 : (16.0 / 10.0)
        let thumbRadius: CGFloat = appState.compactMediaWall ? 6 : 14
        let sibling = item.isVideo ? siblingCoverMap[item.id] : nil
        let siblingPath = sibling.map { PathUtils.join(directory: path, name: $0.wireName) }

        return VStack(alignment: .leading, spacing: appState.compactMediaWall ? 0 : 8) {
            ZStack(alignment: .topTrailing) {
                Color.clear
                    .aspectRatio(aspect, contentMode: .fit)
                    .overlay(
                        FileThumbnailView(
                            server: server,
                            path: itemPath,
                            object: item,
                            cornerRadius: thumbRadius,
                            contentMode: .fill,
                            showBadges: !appState.compactMediaWall || item.isVideo,
                            progressRatio: progress,
                            siblingCoverPath: siblingPath,
                            siblingCoverObject: sibling,
                            isCompactTile: appState.gridColumnCount >= 4 || appState.compactMediaWall
                        )
                    )
                    .clipShape(RoundedRectangle(cornerRadius: thumbRadius, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: thumbRadius, style: .continuous)
                            .strokeBorder(
                                isSelected ? AnyShapeStyle(Color.cyan) : AnyShapeStyle(
                                    LinearGradient(
                                        colors: [.white.opacity(0.32), .white.opacity(0.05)],
                                        startPoint: .topLeading,
                                        endPoint: .bottomTrailing
                                    )
                                ),
                                lineWidth: isSelected ? 2.5 : 0.75
                            )
                    )

                if isSelectionMode {
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .font(.title3)
                        .foregroundStyle(isSelected ? Color.white : Color.white.opacity(0.85), Color.accentColor)
                        .padding(6)
                } else {
                    HStack(spacing: 4) {
                        if offlineManager.isDownloaded(serverID: server.id, path: itemPath) {
                            Image(systemName: "arrow.down.circle.fill")
                                .font(.caption2)
                                .foregroundColor(.cyan)
                                .padding(4)
                                .background(.black.opacity(0.5))
                                .clipShape(Circle())
                        } else if offlineManager.isDownloading(serverID: server.id, path: itemPath) {
                            ProgressView()
                                .scaleEffect(0.55)
                                .tint(.cyan)
                                .frame(width: 18, height: 18)
                                .background(.black.opacity(0.5))
                                .clipShape(Circle())
                        }
                        if isFav {
                            Image(systemName: "star.fill")
                                .font(.caption2)
                                .foregroundColor(.yellow)
                                .padding(5)
                                .background(.black.opacity(0.45))
                                .clipShape(Circle())
                        }
                    }
                    .padding(6)
                }
            }

            if !appState.compactMediaWall {
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.name)
                        .font(.caption.weight(.semibold))
                        .foregroundColor(.primary)
                        .lineLimit(2, reservesSpace: true)
                        .multilineTextAlignment(.leading)

                    if appState.gridColumnCount <= 3 {
                        HStack(spacing: 4) {
                            Text(item.isFolder ? "文件夹" : Formatters.byteCount(item.size))
                            Spacer(minLength: 2)
                            if item.modified > Date.distantPast && appState.gridColumnCount == 2 {
                                Text(Formatters.shortDate(item.modified))
                            }
                        }
                        .font(.caption2.monospacedDigit())
                        .foregroundColor(.secondary)
                        .lineLimit(1)
                    }
                }
                .padding(.horizontal, 4)
                .padding(.bottom, 4)
            }
        }
        .padding(appState.compactMediaWall ? 0 : 6)
        .modifier(OptionalSpecularCard(enabled: !appState.compactMediaWall, cornerRadius: 18))
    }

    @ViewBuilder
    private func listRow(for item: OpenListObject) -> some View {
        let itemPath = PathUtils.join(directory: path, name: item.wireName)
        let progress = appState.playbackProgress(serverID: server.id, path: itemPath)?.progressRatio ?? 0
        let isSelected = selectedIDs.contains(item.id)

        if isSelectionMode {
            Button {
                toggleSelection(for: item)
            } label: {
                listRowBody(item: item, itemPath: itemPath, progress: progress, isSelected: isSelected)
            }
            .buttonStyle(.plain)
        } else if item.isFolder {
            NavigationLink {
                BrowserView(server: server, path: itemPath)
            } label: {
                listRowBody(item: item, itemPath: itemPath, progress: 0, isSelected: false)
            }
            .buttonStyle(.plain)
            .contextMenu {
                itemContextMenu(for: item, itemPath: itemPath)
            }
        } else {
            Button {
                handleTap(item: item)
            } label: {
                listRowBody(item: item, itemPath: itemPath, progress: progress, isSelected: false)
            }
            .buttonStyle(.plain)
            .contextMenu {
                itemContextMenu(for: item, itemPath: itemPath)
            }
        }
    }

    private func listRowBody(item: OpenListObject, itemPath: String, progress: Double, isSelected: Bool) -> some View {
        let sibling = item.isVideo ? siblingCoverMap[item.id] : nil
        let siblingPath = sibling.map { PathUtils.join(directory: path, name: $0.wireName) }
        return HStack(spacing: 12) {
            if isSelectionMode {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundColor(isSelected ? .accentColor : .secondary)
            }
            FileThumbnailView(
                server: server,
                path: itemPath,
                object: item,
                cornerRadius: 10,
                contentMode: .fill,
                showBadges: false,
                progressRatio: progress,
                siblingCoverPath: siblingPath,
                siblingCoverObject: sibling
            )
            .frame(width: 80, height: 48)
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(.white.opacity(0.20), lineWidth: 0.5)
            )

            VStack(alignment: .leading, spacing: 4) {
                Text(item.name)
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(.primary)
                    .lineLimit(2)

                HStack(spacing: 8) {
                    Text(item.isFolder ? "文件夹" : Formatters.byteCount(item.size))
                    if item.modified > Date.distantPast {
                        Text(Formatters.date(item.modified))
                    }
                }
                .font(.caption.monospacedDigit())
                .foregroundColor(.secondary)

                if progress > 0.01 {
                    ProgressView(value: progress)
                        .tint(.accentColor)
                }
            }

            Spacer(minLength: 4)

            if item.isFolder {
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.secondary.opacity(0.6))
            } else if item.isVideo {
                Image(systemName: "play.fill")
                    .font(.caption.bold())
                    .foregroundColor(.accentColor)
                    .offset(x: 1)
                    .frame(width: 30, height: 30)
                    .adaptiveGlassCircle(tint: .accentColor.opacity(0.14))
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private func itemContextMenu(for item: OpenListObject, itemPath: String) -> some View {
        let isCryptItem = appState.cryptContext(for: server, path: itemPath) != nil
        if item.isVideo {
            Button {
                openVideoInBuiltInPlayer(item)
            } label: {
                Label("内置播放器播放", systemImage: "play.fill")
            }
            if !isCryptItem {
                Menu("外部播放器打开") {
                    ForEach(ExternalPlayerApp.allCases.filter { $0 != .system }) { playerApp in
                        Button(playerApp.displayName) {
                            Task { await openInExternalPlayer(item: item, itemPath: itemPath, app: playerApp) }
                        }
                    }
                }
            }
        } else if item.isImage {
            Button {
                openImageInGallery(item)
            } label: {
                Label("查看大图", systemImage: "photo")
            }
        } else if !item.isFolder && !item.isAudio {
            Button {
                genericPreviewPresentation = GenericFilePreviewPresentation(
                    server: server,
                    filePath: itemPath,
                    object: item
                )
            } label: {
                Label(item.isArchive ? "在线浏览压缩包" : "预览文件", systemImage: item.isArchive ? "archivebox" : "eye")
            }
        }
        Button {
            _ = appState.toggleFavorite(server: server, path: itemPath, object: item)
        } label: {
            let fav = appState.isFavorite(serverID: server.id, path: itemPath, isFolder: item.isFolder)
            Label(fav ? "取消收藏" : "加入收藏", systemImage: fav ? "star.slash" : "star")
        }
        if !item.isFolder {
            let alreadyOffline = offlineManager.isDownloaded(serverID: server.id, path: itemPath)
            let isQueued = offlineManager.isDownloading(serverID: server.id, path: itemPath)
            Button {
                Task { await enqueueOfflineDownload(item: item, itemPath: itemPath) }
            } label: {
                Label(
                    alreadyOffline ? "已离线缓存" : (isQueued ? "正在下载中..." : "下载离线缓存"),
                    systemImage: alreadyOffline ? "checkmark.circle.fill" : "arrow.down.circle"
                )
            }
            .disabled(alreadyOffline || isQueued)
        }
        if item.isVideo || item.isImage {
            Button {
                Task {
                    let sibling = siblingCoverMap[item.id]
                    let variant = ThumbnailLoader.thumbnailVariant(
                        for: item,
                        hasSiblingCover: sibling != nil,
                        videoThumbFraction: appState.videoThumbFraction
                    )
                    await ThumbnailLoader.shared.evict(serverID: server.id, path: itemPath, object: item, variant: variant)
                    if let sibling {
                        let siblingPath = PathUtils.join(directory: path, name: sibling.wireName)
                        let siblingVariant = ThumbnailLoader.thumbnailVariant(
                            for: sibling,
                            hasSiblingCover: false,
                            videoThumbFraction: appState.videoThumbFraction
                        )
                        await ThumbnailLoader.shared.evict(serverID: server.id, path: siblingPath, object: sibling, variant: siblingVariant)
                    }
                    appState.bumpThumbRefreshVersion()
                }
            } label: {
                Label("重新生成封面", systemImage: "arrow.triangle.2.circlepath")
            }
        }
        if !isCryptItem {
            Button {
                Task { await copyDirectLink(item: item, itemPath: itemPath) }
            } label: {
                Label("复制直链", systemImage: "doc.on.doc")
            }
        }
        if canWrite {
            Divider()
            if appState.matchingCryptRemoteProfile(serverID: server.id, path: path) == nil {
                Button {
                    renameText = item.name
                    renameTarget = item
                } label: {
                    Label("重命名", systemImage: "pencil")
                }
            }
            Button {
                moveTargets = [item]
                showMoveSheet = true
            } label: {
                Label("移动到...", systemImage: "folder")
            }
            Button(role: .destructive) {
                deleteTargets = [item]
                showDeleteConfirm = true
            } label: {
                Label("删除", systemImage: "trash")
            }
        }
    }

    private func handleTap(item: OpenListObject) {
        let itemPath = PathUtils.join(directory: path, name: item.wireName)
        if item.isImage {
            openImageInGallery(item)
        } else if item.isVideo {
            if appState.preferredPlayer == .system || appState.cryptContext(for: server, path: itemPath) != nil {
                openVideoInBuiltInPlayer(item)
            } else {
                Task { await openInExternalPlayer(item: item, itemPath: itemPath, app: appState.preferredPlayer) }
            }
        } else if item.isAudio {
            pendingAudioTask?.cancel()
            pendingAudioTask = Task {
                await openAudioInMiniPlayer(item)
            }
        } else {
            genericPreviewPresentation = GenericFilePreviewPresentation(
                server: server,
                filePath: itemPath,
                object: item
            )
        }
    }

    private func openAudioInMiniPlayer(_ target: OpenListObject) async {
        guard let baseURL = server.baseURL else { return }
        let allAudios = filteredItems.filter(\.isAudio)
        guard let targetIdx = allAudios.firstIndex(where: { $0.id == target.id }) else { return }
        // Limit upfront resolution window so huge music folders start promptly.
        let lower = max(0, targetIdx - 20)
        let upper = min(allAudios.count, targetIdx + 21)
        let windowAudios = Array(allAudios[lower..<upper])
        let targetPath = PathUtils.join(directory: path, name: target.wireName)
        let token = appState.token(for: server)
        let folderPassword = appState.folderPassword(serverID: server.id, path: path)
        let serverID = server.id
        let serverDisplayName = server.displayName
        let dirPath = path
        let dirCryptContext = appState.cryptContext(for: server, path: path)

        resolvingCount += 1
        defer { resolvingCount = max(0, resolvingCount - 1) }

        let semaphore = AsyncSemaphore(value: 5)
        let resolvedPairs = await withTaskGroup(of: (Int, AudioTrackItem?).self) { group in
            for (idx, obj) in windowAudios.enumerated() {
                group.addTask {
                    guard !Task.isCancelled else { return (idx, nil) }
                    return await semaphore.withPermit {
                        guard !Task.isCancelled else { return (idx, nil) }
                        let p = PathUtils.join(directory: dirPath, name: obj.wireName)
                        var resolvedURL: URL?
                        if let local = await OfflineManager.shared.localURL(serverID: serverID, path: p) {
                            resolvedURL = local
                        } else {
                            let api = OpenListAPI(baseURL: baseURL, token: token)
                            if let info = try? await api.getFile(path: p, password: folderPassword),
                               !info.rawURL.isEmpty,
                               let resolved = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL) {
                                resolvedURL = resolved
                            } else {
                                resolvedURL = PathUtils.directDownloadURL(base: baseURL, path: p, sign: obj.sign.isEmpty ? nil : obj.sign)
                            }
                        }
                        guard !Task.isCancelled, let url = resolvedURL else { return (idx, nil) }
                        let authToken = (!url.isFileURL && PathUtils.isSameOrigin(url, baseURL)) ? token : nil
                        let item = AudioTrackItem(
                            serverID: serverID,
                            serverName: serverDisplayName,
                            path: p,
                            title: obj.name,
                            url: url,
                            sameOriginToken: authToken,
                            cryptContext: dirCryptContext
                        )
                        return (idx, item)
                    }
                }
            }
            var list: [(Int, AudioTrackItem?)] = []
            for await pair in group {
                list.append(pair)
            }
            return list
        }

        guard !Task.isCancelled else { return }
        let tracks = resolvedPairs
            .sorted { $0.0 < $1.0 }
            .compactMap { $0.1 }
        guard !tracks.isEmpty else {
            actionAlertMessage = "无法解析音频播放地址。"
            return
        }
        let adjustedStart = tracks.firstIndex(where: { $0.path == targetPath }) ?? 0
        AudioPlayerManager.shared.play(queue: tracks, startIndex: adjustedStart)
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
    }

    private func openImageInGallery(_ item: OpenListObject) {
        let galleryItems = filteredItems.filter(\.isImage)
        guard let idx = galleryItems.firstIndex(where: { $0.id == item.id }) else { return }
        galleryPresentation = GalleryPresentation(
            server: server,
            items: galleryItems,
            startIndex: idx,
            directoryPath: path
        )
    }

    private func openVideoInBuiltInPlayer(_ item: OpenListObject) {
        let playlist = filteredItems.filter(\.isVideo)
        guard let idx = playlist.firstIndex(where: { $0.id == item.id }) else { return }
        videoPresentation = VideoPresentation(
            server: server,
            playlist: playlist,
            startIndex: idx,
            directoryPath: path
        )
    }

    private func enqueueOfflineDownload(item: OpenListObject, itemPath: String) async {
        if let ctx = appState.cryptContext(for: server, path: itemPath) {
            OfflineManager.shared.enqueueCryptDirect(
                server: server,
                path: itemPath,
                object: item,
                cryptContext: ctx
            )
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            actionAlertMessage = "已加入直连本地解密下载队列，可在「最近与收藏 → 离线」查看进度。"
            return
        }
        guard let url = await resolveDirectURL(item: item, itemPath: itemPath) else {
            actionAlertMessage = "无法获取下载地址。"
            return
        }
        OfflineManager.shared.enqueue(
            server: server,
            path: itemPath,
            object: item,
            remoteURL: url,
            token: appState.token(for: server)
        )
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        actionAlertMessage = "已加入离线下载队列，可在「最近与收藏 → 离线」查看进度。"
    }

    private func openInExternalPlayer(item: OpenListObject, itemPath: String, app: ExternalPlayerApp) async {
        if appState.cryptContext(for: server, path: itemPath) != nil {
            actionAlertMessage = "加密盘视频仅支持在内置播放器中本地解密播放。"
            return
        }
        guard let url = await resolveDirectURL(item: item, itemPath: itemPath) else {
            actionAlertMessage = "无法获取该文件的直链地址。"
            return
        }
        appState.recordHistory(server: server, path: itemPath, object: item)
        if !ExternalPlayerLauncher.open(app, streamURL: url) {
            actionAlertMessage = "未能打开 \(app.displayName)，请确认已安装该播放器。"
        }
    }

    private func copyDirectLink(item: OpenListObject, itemPath: String) async {
        if appState.cryptContext(for: server, path: itemPath) != nil {
            actionAlertMessage = "加密盘文件不支持复制服务端直链。"
            return
        }
        guard let url = await resolveDirectURL(item: item, itemPath: itemPath) else {
            actionAlertMessage = "无法获取该文件的直链地址。"
            return
        }
        let safeURL = PathUtils.sanitizedShareURL(url)
        UIPasteboard.general.string = safeURL.absoluteString
        actionAlertMessage = "已复制直链到剪贴板。"
    }

    private func resolveDirectURL(item: OpenListObject, itemPath: String) async -> URL? {
        guard let baseURL = server.baseURL else { return nil }
        resolvingCount += 1
        defer { resolvingCount = max(0, resolvingCount - 1) }

        if let api = appState.api(for: server),
           let info = try? await api.getFile(
            path: itemPath,
            password: appState.folderPassword(serverID: server.id, path: path)
           ),
           !info.rawURL.isEmpty,
           let resolved = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL) {
            return resolved
        }
        return PathUtils.directDownloadURL(base: baseURL, path: itemPath, sign: item.sign.isEmpty ? nil : item.sign)
    }

    private func decryptRawItemsIfNeeded(_ raw: [OpenListObject]) async -> [OpenListObject] {
        guard let profile = appState.matchingCryptRemoteProfile(serverID: server.id, path: path) else {
            decryptedTitle = nil
            decryptedBreadcrumb = nil
            return raw
        }
        let pw = appState.cryptPassword(for: profile.id)
        let salt = appState.cryptSalt(for: profile.id)
        let currentPath = normalizedPath
        let result = await Task.detached(priority: .userInitiated) { () -> ([OpenListObject], String?, String?) in
            guard let engine = RcloneCryptEngine.engine(for: profile, password: pw, salt: salt) else {
                return (raw, nil, nil)
            }
            let decryptedItems = raw.map { obj in
                let dec = engine.decryptedObjectName(for: obj.name, isDir: obj.isDir)
                return obj.withDecryptedName(dec)
            }
            let title = engine.decryptedLastComponent(forRemotePath: currentPath, isDir: true)
            var crumb: String? = nil
            if let rel = profile.remoteRelativePath(for: currentPath), !rel.isEmpty {
                let decParts = rel.split(separator: "/").map { engine.decryptedObjectName(for: String($0), isDir: true) }
                crumb = PathUtils.join(directory: profile.normalizedRemotePath, name: decParts.joined(separator: "/")) + "（端侧解密）"
            }
            return (decryptedItems, title, crumb)
        }.value
        decryptedTitle = result.1
        decryptedBreadcrumb = result.2
        return result.0
    }

    private func indexLoadedDirectoryIfEncrypted(_ decryptedObjects: [OpenListObject]) {
        guard EncryptedVaultIndex.isIndexingEnabled() else { return }
        let dirPath = normalizedPath
        guard let ctx = appState.cryptContext(for: server, path: dirPath) else { return }
        let serverID = server.id
        let profile = ctx.profile
        let password = ctx.password
        let salt = ctx.salt
        Task(priority: .utility) {
            await EncryptedVaultIndex.shared.indexDirectory(
                serverID: serverID,
                profile: profile,
                password: password,
                salt: salt,
                directoryPath: dirPath,
                objects: decryptedObjects
            )
        }
    }

    private func loadDirectory(forceRefresh: Bool) async {
        guard let api = appState.api(for: server) else {
            errorMessage = "服务器地址无效。"
            return
        }
        loadGeneration += 1
        let gen = loadGeneration
        isLoading = true
        if items.isEmpty { errorMessage = nil }
        defer {
            if gen == loadGeneration {
                isLoading = false
                hasLoadedOnce = true
            }
        }

        do {
            let folderPassword = appState.folderPassword(serverID: server.id, path: path)
            let response = try await api.listDirectory(path: path, password: folderPassword, refresh: forceRefresh)
            guard gen == loadGeneration else { return }
            items = await decryptRawItemsIfNeeded(response.content)
            guard gen == loadGeneration else { return }
            recomputeFilteredItems()
            serverTotalCount = response.total
            headerMarkdown = response.header.trimmingCharacters(in: .whitespacesAndNewlines)
            readmeMarkdown = response.readme.trimmingCharacters(in: .whitespacesAndNewlines)
            canWrite = response.write
            provider = response.provider
            errorMessage = nil
            indexLoadedDirectoryIfEncrypted(items)
        } catch OpenListAPIError.passwordRequired {
            guard gen == loadGeneration else { return }
            showPasswordSheet = true
            errorMessage = "该目录受密码保护。"
        } catch OpenListAPIError.unauthorized(let msg) {
            guard gen == loadGeneration else { return }
            if server.authMode == .password,
               let baseURL = server.baseURL,
               let savedPwd = appState.savedPassword(for: server.id) {
                let authAPI = OpenListAPI(baseURL: baseURL, token: nil)
                if let newToken = try? await authAPI.loginHash(username: server.username, password: savedPwd) {
                    guard gen == loadGeneration else { return }
                    appState.updateToken(newToken, for: server.id)
                    let retryAPI = OpenListAPI(baseURL: baseURL, token: newToken)
                    if let resp = try? await retryAPI.listDirectory(
                        path: path,
                        password: appState.folderPassword(serverID: server.id, path: path),
                        refresh: forceRefresh
                    ) {
                        guard gen == loadGeneration else { return }
                        items = await decryptRawItemsIfNeeded(resp.content)
                        guard gen == loadGeneration else { return }
                        recomputeFilteredItems()
                        serverTotalCount = resp.total
                        headerMarkdown = resp.header.trimmingCharacters(in: .whitespacesAndNewlines)
                        readmeMarkdown = resp.readme.trimmingCharacters(in: .whitespacesAndNewlines)
                        canWrite = resp.write
                        provider = resp.provider
                        errorMessage = nil
                        indexLoadedDirectoryIfEncrypted(items)
                        return
                    }
                }
            }
            let message = msg.isEmpty ? "登录状态已失效，请在设置中重新验证服务器。" : msg
            if items.isEmpty { errorMessage = message } else { actionAlertMessage = message }
        } catch {
            guard gen == loadGeneration else { return }
            if items.isEmpty {
                errorMessage = error.localizedDescription
            } else {
                actionAlertMessage = "刷新失败：\(error.localizedDescription)"
            }
        }
    }

    private func verifyAndLoadDirectory(withPassword pwd: String) async throws {
        guard let api = appState.api(for: server) else {
            throw NSError(domain: "BrowserView", code: -1, userInfo: [NSLocalizedDescriptionKey: "服务器地址无效。"])
        }
        let previousPassword = appState.folderPassword(serverID: server.id, path: path)
        loadGeneration += 1
        let gen = loadGeneration
        do {
            let response = try await api.listDirectory(path: path, password: pwd, refresh: false)
            guard gen == loadGeneration else { return }
            appState.setFolderPassword(pwd, serverID: server.id, path: path)
            items = await decryptRawItemsIfNeeded(response.content)
            guard gen == loadGeneration else { return }
            recomputeFilteredItems()
            serverTotalCount = response.total
            headerMarkdown = response.header.trimmingCharacters(in: .whitespacesAndNewlines)
            readmeMarkdown = response.readme.trimmingCharacters(in: .whitespacesAndNewlines)
            canWrite = response.write
            provider = response.provider
            errorMessage = nil
            hasLoadedOnce = true
            showPasswordSheet = false
            indexLoadedDirectoryIfEncrypted(items)
        } catch OpenListAPIError.passwordRequired(let missingPath) {
            appState.setFolderPassword(previousPassword, serverID: server.id, path: path)
            throw OpenListAPIError.passwordRequired(missingPath)
        } catch {
            appState.setFolderPassword(previousPassword, serverID: server.id, path: path)
            throw error
        }
    }

    private func toggleSelection(for item: OpenListObject) {
        if selectedIDs.contains(item.id) {
            selectedIDs.remove(item.id)
        } else {
            selectedIDs.insert(item.id)
        }
        UISelectionFeedbackGenerator().selectionChanged()
    }

    private func batchFavoriteSelected() {
        var addedCount = 0
        for item in selectedObjects {
            let itemPath = PathUtils.join(directory: path, name: item.wireName)
            if !appState.isFavorite(serverID: server.id, path: itemPath, isFolder: item.isFolder) {
                appState.toggleFavorite(server: server, path: itemPath, object: item)
                addedCount += 1
            }
        }
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        actionAlertMessage = "已将 \(addedCount) 个项目加入收藏。"
    }

    private func batchCopySelectedLinks() async {
        isBatchBusy = true
        defer { isBatchBusy = false }
        var lines: [String] = []
        var skippedCryptCount = 0
        for item in selectedObjects where !item.isFolder {
            let itemPath = PathUtils.join(directory: path, name: item.wireName)
            if appState.cryptContext(for: server, path: itemPath) != nil {
                skippedCryptCount += 1
                continue
            }
            if let url = await resolveDirectURLQuietly(item: item, itemPath: itemPath) {
                lines.append(PathUtils.sanitizedShareURL(url).absoluteString)
            }
        }
        if lines.isEmpty {
            actionAlertMessage = skippedCryptCount > 0
                ? "加密盘文件不支持复制服务端直链。"
                : "没有可复制的文件直链。"
        } else {
            UIPasteboard.general.string = lines.joined(separator: "\n")
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            if skippedCryptCount > 0 {
                actionAlertMessage = "已复制 \(lines.count) 条直链到剪贴板（已跳过 \(skippedCryptCount) 个加密盘文件）。"
            } else {
                actionAlertMessage = "已复制 \(lines.count) 条直链到剪贴板。"
            }
        }
    }

    private func batchSaveSelectedImages() async {
        let images = selectedObjects.filter(\.isImage)
        guard let baseURL = server.baseURL, !images.isEmpty else { return }
        let authStatus = await withCheckedContinuation { continuation in
            PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
                continuation.resume(returning: status)
            }
        }
        guard authStatus == .authorized || authStatus == .limited else {
            actionAlertMessage = "没有相册写入权限，请在系统设置中允许访问。"
            return
        }
        isBatchBusy = true
        defer { isBatchBusy = false }
        let token = appState.token(for: server)
        let pwd = appState.folderPassword(serverID: server.id, path: path)
        var saved = 0
        var failed = 0
        for item in images {
            let itemPath = PathUtils.join(directory: path, name: item.wireName)
            guard let img = await ThumbnailLoader.shared.fetchFullImage(
                serverBase: baseURL,
                token: token,
                path: itemPath,
                folderPassword: pwd,
                sign: item.sign,
                cryptContext: appState.cryptContext(for: server, path: itemPath)
            ) else {
                failed += 1
                continue
            }
            let ok = await withCheckedContinuation { continuation in
                PHPhotoLibrary.shared().performChanges({
                    PHAssetChangeRequest.creationRequestForAsset(from: img)
                }) { success, _ in
                    continuation.resume(returning: success)
                }
            }
            if ok {
                saved += 1
            } else {
                failed += 1
            }
        }
        if saved > 0 {
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        } else {
            UINotificationFeedbackGenerator().notificationOccurred(.error)
        }
        if failed > 0 {
            actionAlertMessage = "已保存 \(saved) 张图片到系统相册，失败 \(failed) 张。"
        } else {
            actionAlertMessage = "已保存 \(saved) 张图片到系统相册。"
        }
    }

    private func resolveDirectURLQuietly(item: OpenListObject, itemPath: String) async -> URL? {
        guard let baseURL = server.baseURL else { return nil }
        if let api = appState.api(for: server),
           let info = try? await api.getFile(
            path: itemPath,
            password: appState.folderPassword(serverID: server.id, path: path)
           ),
           !info.rawURL.isEmpty,
           let resolved = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL) {
            return resolved
        }
        return PathUtils.directDownloadURL(base: baseURL, path: itemPath, sign: item.sign.isEmpty ? nil : item.sign)
    }

    private func isValidEntryName(_ name: String) -> Bool {
        guard !name.isEmpty, name != ".", name != ".." else { return false }
        return !name.contains("/") && !name.contains("\\") && !name.contains("\0")
    }

    private func performCreateFolder(name: String) async {
        if let rawCryptProfile = appState.matchingCryptRemoteProfile(serverID: server.id, path: path) {
            actionAlertMessage = "原始加密远端目录禁止直接新建文件夹，请前往 \(rawCryptProfile.normalizedMountPath) 操作。"
            return
        }
        guard isValidEntryName(name) else {
            actionAlertMessage = "文件夹名称无效，不能为 \".\"、\"..\" 或包含 / \\ 字符。"
            return
        }
        guard let api = appState.api(for: server) else { return }
        do {
            try await api.mkdir(path: PathUtils.join(directory: normalizedPath, name: name))
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            await loadDirectory(forceRefresh: true)
        } catch {
            actionAlertMessage = "创建失败：\(error.localizedDescription)"
        }
    }

    private func performRename(item: OpenListObject, newName: String) async {
        if let rawCryptProfile = appState.matchingCryptRemoteProfile(serverID: server.id, path: path) {
            actionAlertMessage = "原始加密远端目录禁止直接重命名，请前往 \(rawCryptProfile.normalizedMountPath) 操作。"
            return
        }
        guard isValidEntryName(newName) else {
            actionAlertMessage = "名称无效，不能为 \".\"、\"..\" 或包含 / \\ 字符。"
            return
        }
        guard let api = appState.api(for: server) else { return }
        do {
            try await api.rename(path: PathUtils.join(directory: normalizedPath, name: item.wireName), newName: newName)
            if item.isVideo, let sibling = exclusiveSidecars(for: [item]).first {
                let newStem = (newName as NSString).deletingPathExtension
                let ext = sibling.fileExtension
                if !newStem.isEmpty && !ext.isEmpty {
                    try? await api.rename(
                        path: PathUtils.join(directory: normalizedPath, name: sibling.wireName),
                        newName: "\(newStem).\(ext)"
                    )
                }
            }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            await loadDirectory(forceRefresh: true)
        } catch {
            actionAlertMessage = "重命名失败：\(error.localizedDescription)"
        }
    }

    private func exclusiveSidecars(for targets: [OpenListObject]) -> [OpenListObject] {
        let targetIDs = Set(targets.map(\.id))
        var sharedCoverIDs: Set<String> = []
        for (videoID, cover) in siblingCoverMap where !targetIDs.contains(videoID) {
            sharedCoverIDs.insert(cover.id)
        }
        var result: [OpenListObject] = []
        var seen: Set<String> = []
        for target in targets where target.isVideo {
            guard let sibling = siblingCoverMap[target.id] else { continue }
            guard !targetIDs.contains(sibling.id), !sharedCoverIDs.contains(sibling.id) else { continue }
            if seen.insert(sibling.id).inserted {
                result.append(sibling)
            }
        }
        return result
    }

    private func expandedNamesWithSidecars(for targets: [OpenListObject], includeSidecars: Bool = true) -> [String] {
        var names: [String] = []
        var seen: Set<String> = []
        for target in targets {
            if seen.insert(target.wireName).inserted {
                names.append(target.wireName)
            }
        }
        if includeSidecars {
            for sibling in exclusiveSidecars(for: targets) {
                if seen.insert(sibling.wireName).inserted {
                    names.append(sibling.wireName)
                }
            }
        }
        return names
    }

    private func performDelete(items targets: [OpenListObject], includeSidecars: Bool) async {
        guard let api = appState.api(for: server), !targets.isEmpty else { return }
        isBatchBusy = true
        defer { isBatchBusy = false }
        do {
            try await api.remove(dir: normalizedPath, names: expandedNamesWithSidecars(for: targets, includeSidecars: includeSidecars))
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            isSelectionMode = false
            selectedIDs.removeAll()
            await loadDirectory(forceRefresh: true)
        } catch {
            actionAlertMessage = "删除失败：\(error.localizedDescription)"
        }
    }

    private func performMove(items targets: [OpenListObject], to dstDir: String) async {
        guard let api = appState.api(for: server), !targets.isEmpty else { return }
        let normalizedDst = PathUtils.normalizePath(dstDir)
        guard normalizedDst != normalizedPath else { return }
        let srcRemote = appState.matchingCryptRemoteProfile(serverID: server.id, path: normalizedPath)
        let dstRemote = appState.matchingCryptRemoteProfile(serverID: server.id, path: normalizedDst)
        if srcRemote?.id != dstRemote?.id {
            actionAlertMessage = "不能在原始加密远端目录与明文目录（或不同加密盘）之间直接移动，请改用对应 Crypt 挂载点操作。"
            return
        }
        isBatchBusy = true
        defer { isBatchBusy = false }
        do {
            try await api.move(srcDir: normalizedPath, dstDir: normalizedDst, names: expandedNamesWithSidecars(for: targets, includeSidecars: true))
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            isSelectionMode = false
            selectedIDs.removeAll()
            await loadDirectory(forceRefresh: true)
        } catch {
            actionAlertMessage = "移动失败：\(error.localizedDescription)"
        }
    }

    private func performUploads(_ pickerItems: [PhotosPickerItem]) async {
        if let rawCryptProfile = appState.matchingCryptRemoteProfile(serverID: server.id, path: path) {
            actionAlertMessage = "原始加密远端目录禁止直接上传，请前往 \(rawCryptProfile.normalizedMountPath) 操作。"
            return
        }
        guard let api = appState.api(for: server) else { return }
        var succeeded = 0
        var lastError: String?
        for (idx, item) in pickerItems.enumerated() {
            uploadStatusText = "正在上传 \(idx + 1) / \(pickerItems.count)..."
            let stamp = Int(Date().timeIntervalSince1970)
            do {
                if let file = try await item.loadTransferable(type: TempPickedMediaFile.self) {
                    defer { try? FileManager.default.removeItem(at: file.url) }
                    let rawFileExt = file.url.pathExtension.lowercased()
                    let ext: String = {
                        if !rawFileExt.isEmpty && rawFileExt != "bin" { return rawFileExt }
                        return item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"
                    }()
                    let remoteName = "ios_\(stamp)_\(idx + 1).\(ext)"
                    let remotePath = PathUtils.join(directory: normalizedPath, name: remoteName)
                    try await api.uploadFileFromURL(file.url, remotePath: remotePath, overwrite: true)
                    succeeded += 1
                } else if let data = try await item.loadTransferable(type: Data.self) {
                    let ext = item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"
                    let remoteName = "ios_\(stamp)_\(idx + 1).\(ext)"
                    let remotePath = PathUtils.join(directory: normalizedPath, name: remoteName)
                    try await api.uploadFile(data: data, remotePath: remotePath, overwrite: true)
                    succeeded += 1
                }
            } catch {
                lastError = error.localizedDescription
            }
        }
        uploadStatusText = nil
        if succeeded > 0 {
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            await loadDirectory(forceRefresh: true)
            if let lastError {
                actionAlertMessage = "成功上传 \(succeeded) 个文件，部分失败：\(lastError)"
            } else {
                actionAlertMessage = "成功上传 \(succeeded) 个文件。"
            }
        } else if let lastError {
            UINotificationFeedbackGenerator().notificationOccurred(.error)
            actionAlertMessage = "上传失败：\(lastError)"
        }
    }
}

private struct TempPickedMediaFile: Transferable {
    let url: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(contentType: .data) { file in
            SentTransferredFile(file.url)
        } importing: { received in
            let ext = received.file.pathExtension.isEmpty ? "bin" : received.file.pathExtension
            let dest = FileManager.default.temporaryDirectory
                .appendingPathComponent("openlist_upload_\(UUID().uuidString).\(ext)")
            try? FileManager.default.removeItem(at: dest)
            try FileManager.default.copyItem(at: received.file, to: dest)
            return Self(url: dest)
        }
    }
}

private struct OptionalSpecularCard: ViewModifier {
    let enabled: Bool
    let cornerRadius: CGFloat

    @ViewBuilder
    func body(content: Content) -> some View {
        if enabled {
            content.specularCard(cornerRadius: cornerRadius)
        } else {
            content
        }
    }
}
