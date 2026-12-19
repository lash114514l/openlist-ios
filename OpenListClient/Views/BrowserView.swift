import SwiftUI
import UIKit

struct GalleryPresentation: Identifiable {
    let id = UUID()
    let items: [OpenListObject]
    let startIndex: Int
    let directoryPath: String
}

struct VideoPresentation: Identifiable {
    let id = UUID()
    let playlist: [OpenListObject]
    let startIndex: Int
    let directoryPath: String
}

struct BrowserView: View {
    @EnvironmentObject private var appState: AppState
    @Namespace private var filterNamespace

    let server: ServerConfig
    let path: String

    @State private var items: [OpenListObject] = []
    @State private var provider: String = ""
    @State private var isLoading: Bool = false
    @State private var hasLoadedOnce: Bool = false
    @State private var errorMessage: String?
    @State private var showPasswordSheet: Bool = false
    @State private var searchText: String = ""
    @State private var filter: BrowserFilter = .all
    @State private var galleryPresentation: GalleryPresentation?
    @State private var videoPresentation: VideoPresentation?
    @State private var actionAlertMessage: String?
    @State private var isResolvingExternal: Bool = false
    @State private var showAddServer: Bool = false
    @State private var showGlobalSearch: Bool = false
    @State private var serverTotalCount: Int64 = 0

    private var normalizedPath: String { PathUtils.normalizePath(path) }
    private var isRootDirectory: Bool {
        normalizedPath == PathUtils.normalizePath(server.rootPath) || normalizedPath == "/"
    }

    private var displayTitle: String {
        if isRootDirectory {
            return server.displayName
        }
        return (normalizedPath as NSString).lastPathComponent
    }

    private var filteredItems: [OpenListObject] {
        var result = items
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !q.isEmpty {
            result = result.filter { $0.name.lowercased().contains(q) }
        }
        switch filter {
        case .all:
            break
        case .video:
            result = result.filter { $0.isVideo }
        case .image:
            result = result.filter { $0.isImage }
        case .folder:
            result = result.filter { $0.isFolder }
        }
        result.sort { lhs, rhs in
            if lhs.isFolder != rhs.isFolder {
                return lhs.isFolder
            }
            let ordered: Bool
            switch appState.sortField {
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
            return appState.sortAscending ? ordered : !ordered
        }
        return result
    }

    private var videoCount: Int { items.filter(\.isVideo).count }
    private var imageCount: Int { items.filter(\.isImage).count }
    private var folderCount: Int { items.filter(\.isFolder).count }

    private var gridColumns: [GridItem] {
        [GridItem(.adaptive(minimum: 158, maximum: 260), spacing: 14)]
    }

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            contentView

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
        .navigationTitle(displayTitle)
        .navigationBarTitleDisplayMode(isRootDirectory ? .large : .inline)
        .searchable(text: $searchText, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "筛选当前目录")
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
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
                    Button {
                        let folderObj = OpenListObject(
                            name: displayTitle,
                            isDir: true,
                            type: OpenListFileKind.folder.rawValue
                        )
                        let added = appState.toggleFavorite(server: server, path: normalizedPath, object: folderObj)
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
        .refreshable {
            await ThumbnailLoader.shared.resetFailures()
            await loadDirectory(forceRefresh: true)
        }
        .task {
            if !hasLoadedOnce {
                await loadDirectory(forceRefresh: false)
            }
        }
        .sheet(isPresented: $showPasswordSheet) {
            PasswordPromptSheet(
                path: path,
                onSubmit: { pwd in
                    appState.setFolderPassword(pwd, serverID: server.id, path: path)
                    showPasswordSheet = false
                    Task { await loadDirectory(forceRefresh: false) }
                },
                onCancel: {
                    showPasswordSheet = false
                }
            )
            .presentationDetents([.medium])
        }
        .sheet(isPresented: $showAddServer) {
            NavigationStack {
                ServerSetupView(editingServer: nil, isInitialSetup: false)
            }
        }
        .sheet(isPresented: $showGlobalSearch) {
            GlobalSearchView(server: server, startParent: normalizedPath)
        }
        .fullScreenCover(item: $galleryPresentation) { presentation in
            ImageGalleryView(
                server: server,
                directoryPath: presentation.directoryPath,
                images: presentation.items,
                startIndex: presentation.startIndex
            )
        }
        .fullScreenCover(item: $videoPresentation) { presentation in
            VideoPlayerView(
                server: server,
                directoryPath: presentation.directoryPath,
                playlist: presentation.playlist,
                startIndex: presentation.startIndex
            )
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

                    filterChipsBar

                    if filteredItems.isEmpty {
                        EmptyStateView(
                            systemImage: "magnifyingglass",
                            title: "没有匹配项",
                            description: "请尝试调整筛选条件或搜索关键词。"
                        )
                    } else if appState.layoutMode == .grid {
                        LazyVGrid(columns: gridColumns, spacing: 16) {
                            ForEach(filteredItems) { item in
                                gridCell(for: item)
                            }
                        }
                        .padding(.horizontal, 14)
                    } else {
                        LazyVStack(spacing: 0) {
                            ForEach(Array(filteredItems.enumerated()), id: \.element.id) { index, item in
                                listRow(for: item)
                                if index < filteredItems.count - 1 {
                                    Divider().padding(.leading, 80)
                                }
                            }
                        }
                        .specularCard(cornerRadius: 20)
                        .padding(.horizontal, 14)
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
                        .padding(.bottom, 22)
                    }
                }
                .padding(.top, 6)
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
                Text(normalizedPath)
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
                    chipButton(.all, icon: "square.grid.2x2", count: items.count)
                    if videoCount > 0 {
                        chipButton(.video, icon: "play.rectangle.fill", count: videoCount)
                    }
                    if imageCount > 0 {
                        chipButton(.image, icon: "photo.fill", count: imageCount)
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
        let itemPath = PathUtils.join(directory: path, name: item.name)
        let progress = appState.playbackProgress(serverID: server.id, path: itemPath)?.progressRatio ?? 0

        if item.isFolder {
            NavigationLink {
                BrowserView(server: server, path: itemPath)
            } label: {
                gridCardBody(item: item, itemPath: itemPath, progress: 0)
            }
            .buttonStyle(.plain)
        } else {
            Button {
                handleTap(item: item)
            } label: {
                gridCardBody(item: item, itemPath: itemPath, progress: progress)
            }
            .buttonStyle(.plain)
            .contextMenu {
                itemContextMenu(for: item, itemPath: itemPath)
            }
        }
    }

    private func gridCardBody(item: OpenListObject, itemPath: String, progress: Double) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Color.clear
                .aspectRatio(16.0 / 10.0, contentMode: .fit)
                .overlay(
                    FileThumbnailView(
                        server: server,
                        path: itemPath,
                        object: item,
                        cornerRadius: 14,
                        contentMode: .fill,
                        showBadges: true,
                        progressRatio: progress
                    )
                )
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .strokeBorder(
                            LinearGradient(
                                colors: [.white.opacity(0.32), .white.opacity(0.05)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            ),
                            lineWidth: 0.75
                        )
                )

            VStack(alignment: .leading, spacing: 3) {
                Text(item.name)
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.primary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)

                HStack(spacing: 4) {
                    Text(item.isFolder ? "文件夹" : Formatters.byteCount(item.size))
                    Spacer(minLength: 2)
                    if item.modified > Date.distantPast {
                        Text(shortDate(item.modified))
                    }
                }
                .font(.caption2.monospacedDigit())
                .foregroundColor(.secondary)
                .lineLimit(1)
            }
            .padding(.horizontal, 4)
            .padding(.bottom, 4)
        }
        .padding(6)
        .specularCard(cornerRadius: 18)
    }

    @ViewBuilder
    private func listRow(for item: OpenListObject) -> some View {
        let itemPath = PathUtils.join(directory: path, name: item.name)
        let progress = appState.playbackProgress(serverID: server.id, path: itemPath)?.progressRatio ?? 0

        if item.isFolder {
            NavigationLink {
                BrowserView(server: server, path: itemPath)
            } label: {
                listRowBody(item: item, itemPath: itemPath, progress: 0)
            }
            .buttonStyle(.plain)
        } else {
            Button {
                handleTap(item: item)
            } label: {
                listRowBody(item: item, itemPath: itemPath, progress: progress)
            }
            .buttonStyle(.plain)
            .contextMenu {
                itemContextMenu(for: item, itemPath: itemPath)
            }
        }
    }

    private func listRowBody(item: OpenListObject, itemPath: String, progress: Double) -> some View {
        HStack(spacing: 12) {
            FileThumbnailView(
                server: server,
                path: itemPath,
                object: item,
                cornerRadius: 10,
                contentMode: .fill,
                showBadges: false,
                progressRatio: progress
            )
            .frame(width: 58, height: 52)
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
        if item.isVideo {
            Button {
                openVideoInBuiltInPlayer(item)
            } label: {
                Label("内置播放器播放", systemImage: "play.fill")
            }
            Menu("外部播放器打开") {
                ForEach(ExternalPlayerApp.allCases.filter { $0 != .system }) { playerApp in
                    Button(playerApp.displayName) {
                        Task { await openInExternalPlayer(item: item, itemPath: itemPath, app: playerApp) }
                    }
                }
            }
        } else if item.isImage {
            Button {
                openImageInGallery(item)
            } label: {
                Label("查看大图", systemImage: "photo")
            }
        }
        Button {
            _ = appState.toggleFavorite(server: server, path: itemPath, object: item)
        } label: {
            let fav = appState.isFavorite(serverID: server.id, path: itemPath, isFolder: item.isFolder)
            Label(fav ? "取消收藏" : "加入收藏", systemImage: fav ? "star.slash" : "star")
        }
        if item.isVideo || item.isImage {
            Button {
                Task {
                    await ThumbnailLoader.shared.evict(serverID: server.id, path: itemPath, object: item)
                    appState.bumpThumbRefreshVersion()
                }
            } label: {
                Label("重新生成封面", systemImage: "arrow.triangle.2.circlepath")
            }
        }
        Button {
            Task { await copyDirectLink(item: item, itemPath: itemPath) }
        } label: {
            Label("复制直链", systemImage: "doc.on.doc")
        }
    }

    private func handleTap(item: OpenListObject) {
        let itemPath = PathUtils.join(directory: path, name: item.name)
        if item.isImage {
            openImageInGallery(item)
        } else if item.isVideo {
            if appState.preferredPlayer == .system {
                openVideoInBuiltInPlayer(item)
            } else {
                Task { await openInExternalPlayer(item: item, itemPath: itemPath, app: appState.preferredPlayer) }
            }
        } else {
            Task { await copyDirectLink(item: item, itemPath: itemPath) }
        }
    }

    private func openImageInGallery(_ item: OpenListObject) {
        let galleryItems = filteredItems.filter(\.isImage)
        guard let idx = galleryItems.firstIndex(where: { $0.id == item.id }) else { return }
        galleryPresentation = GalleryPresentation(
            items: galleryItems,
            startIndex: idx,
            directoryPath: path
        )
    }

    private func openVideoInBuiltInPlayer(_ item: OpenListObject) {
        let playlist = filteredItems.filter(\.isVideo)
        guard let idx = playlist.firstIndex(where: { $0.id == item.id }) else { return }
        videoPresentation = VideoPresentation(
            playlist: playlist,
            startIndex: idx,
            directoryPath: path
        )
    }

    private func openInExternalPlayer(item: OpenListObject, itemPath: String, app: ExternalPlayerApp) async {
        guard let url = await resolveDirectURL(item: item, itemPath: itemPath) else {
            actionAlertMessage = "无法获取该文件的直链地址。"
            return
        }
        appState.recordHistory(server: server, path: itemPath, object: item)
        _ = ExternalPlayerLauncher.open(app, streamURL: url)
    }

    private func copyDirectLink(item: OpenListObject, itemPath: String) async {
        guard let url = await resolveDirectURL(item: item, itemPath: itemPath) else {
            actionAlertMessage = "无法获取该文件的直链地址。"
            return
        }
        UIPasteboard.general.string = url.absoluteString
        actionAlertMessage = "已复制直链到剪贴板。"
    }

    private func resolveDirectURL(item: OpenListObject, itemPath: String) async -> URL? {
        guard let baseURL = server.baseURL else { return nil }
        isResolvingExternal = true
        defer { isResolvingExternal = false }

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

    private func loadDirectory(forceRefresh: Bool) async {
        guard let api = appState.api(for: server) else {
            errorMessage = "服务器地址无效。"
            return
        }
        isLoading = true
        errorMessage = nil
        defer {
            isLoading = false
            hasLoadedOnce = true
        }

        do {
            let folderPassword = appState.folderPassword(serverID: server.id, path: path)
            let response = try await api.listDirectory(path: path, password: folderPassword, refresh: forceRefresh)
            items = response.content
            serverTotalCount = response.total
            provider = response.provider
        } catch OpenListAPIError.passwordRequired {
            showPasswordSheet = true
            errorMessage = "该目录受密码保护。"
        } catch OpenListAPIError.unauthorized(let msg) {
            if server.authMode == .password,
               let baseURL = server.baseURL,
               let savedPwd = appState.savedPassword(for: server.id) {
                let authAPI = OpenListAPI(baseURL: baseURL, token: nil)
                if let newToken = try? await authAPI.loginHash(username: server.username, password: savedPwd) {
                    appState.updateToken(newToken, for: server.id)
                    let retryAPI = OpenListAPI(baseURL: baseURL, token: newToken)
                    if let resp = try? await retryAPI.listDirectory(
                        path: path,
                        password: appState.folderPassword(serverID: server.id, path: path),
                        refresh: forceRefresh
                    ) {
                        items = resp.content
                        provider = resp.provider
                        return
                    }
                }
            }
            errorMessage = msg.isEmpty ? "登录状态已失效，请在设置中重新验证服务器。" : msg
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func shortDate(_ date: Date) -> String {
        let df = DateFormatter()
        df.dateFormat = "MM-dd"
        return df.string(from: date)
    }
}
