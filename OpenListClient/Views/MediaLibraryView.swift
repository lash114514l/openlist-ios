import SwiftUI

struct MediaLibraryView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig

    @State private var mediaType: String = "video"
    @State private var keyword: String = ""
    @State private var status: MediaLibraryStatus?
    @State private var items: [MediaLibraryItem] = []
    @State private var totalCount: Int64 = 0
    @State private var currentPage: Int = 1
    @State private var loadGeneration: Int = 0
    @State private var isLoading: Bool = false
    @State private var errorMessage: String?
    @State private var paginationError: String?
    @State private var selectedItem: MediaLibraryItem?

    private var posterColumns: [GridItem] {
        [GridItem(.adaptive(minimum: 108, maximum: 150), spacing: 14)]
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                VStack(spacing: 0) {
                    Picker("媒体类型", selection: $mediaType) {
                        Text("视频").tag("video")
                        Text("图片").tag("image")
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 6)
                    .onChange(of: mediaType) { _, _ in
                        Task { await loadMedia(reset: true) }
                    }

                    if isLoading && items.isEmpty {
                        Spacer()
                        ProgressView()
                        Spacer()
                    } else if let errorMessage, items.isEmpty {
                        EmptyStateView(
                            systemImage: "film.stack",
                            title: "媒体库不可用",
                            description: errorMessage,
                            actionTitle: "重试",
                            action: { Task { await loadMedia(reset: true) } }
                        )
                    } else if items.isEmpty {
                        EmptyStateView(
                            systemImage: "sparkles.tv",
                            title: "暂无媒体库条目",
                            description: "请先在 OpenList v4 后台开启媒体库并扫描目录。"
                        )
                    } else {
                        ScrollView {
                            LazyVGrid(columns: posterColumns, spacing: 16) {
                                ForEach(items) { item in
                                    Button {
                                        selectedItem = item
                                    } label: {
                                        posterCard(item)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                            .padding(14)

                            if let paginationError {
                                Label(paginationError, systemImage: "exclamationmark.triangle.fill")
                                    .font(.caption)
                                    .foregroundColor(.red)
                                    .padding(.horizontal, 16)
                                    .padding(.bottom, 8)
                            }

                            if Int64(items.count) < totalCount {
                                Button {
                                    Task { await loadMedia(reset: false) }
                                } label: {
                                    if isLoading {
                                        HStack(spacing: 8) {
                                            ProgressView()
                                            Text("加载中...")
                                        }
                                    } else {
                                        Text("加载更多")
                                    }
                                }
                                .adaptiveGlassButton(prominent: false)
                                .disabled(isLoading)
                                .padding(.bottom, 24)
                            }
                        }
                        .adaptiveSoftScrollEdge()
                    }
                }
            }
            .navigationTitle("媒体库海报墙")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $keyword, prompt: "搜索影片 / 剧集 / 图片")
            .onChange(of: keyword) { oldVal, newVal in
                let oldTrimmed = oldVal.trimmingCharacters(in: .whitespacesAndNewlines)
                let newTrimmed = newVal.trimmingCharacters(in: .whitespacesAndNewlines)
                if !oldTrimmed.isEmpty && newTrimmed.isEmpty {
                    Task { await loadMedia(reset: true) }
                }
            }
            .onSubmit(of: .search) {
                Task { await loadMedia(reset: true) }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .sheet(item: $selectedItem) { item in
                MediaItemDetailSheet(
                    server: server,
                    item: item,
                    coverURL: resolvedCoverURL(for: item)
                )
            }
            .alert("加载失败", isPresented: Binding(
                get: { paginationError != nil },
                set: { if !$0 { paginationError = nil } }
            )) {
                Button("确定", role: .cancel) { paginationError = nil }
            } message: {
                Text(paginationError ?? "")
            }
            .task {
                if let api = appState.api(for: server) {
                    status = try? await api.fetchMediaStatus()
                }
                await loadMedia(reset: true)
            }
        }
    }

    private func posterCard(_ item: MediaLibraryItem) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            ZStack(alignment: .topTrailing) {
                Color.clear
                    .aspectRatio(2.0 / 3.0, contentMode: .fit)
                    .overlay(
                        AuthenticatedPosterImage(
                            server: server,
                            url: resolvedCoverURL(for: item)
                        )
                    )
                    .clipped()
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .strokeBorder(.white.opacity(0.22), lineWidth: 0.6)
                    )

                if item.rating > 0 {
                    Text(String(format: "★ %.1f", item.rating))
                        .font(.caption2.bold().monospacedDigit())
                        .foregroundColor(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 3)
                        .background(.black.opacity(0.62))
                        .clipShape(Capsule())
                        .padding(6)
                }
            }

            Text(item.displayTitle)
                .font(.caption.weight(.semibold))
                .foregroundColor(.primary)
                .lineLimit(1)

            Text(item.displayYear.isEmpty ? " " : item.displayYear)
                .font(.caption2.monospacedDigit())
                .foregroundColor(.secondary)
                .lineLimit(1)
                .opacity(item.displayYear.isEmpty ? 0 : 1)
        }
    }

    private func resolvedCoverURL(for item: MediaLibraryItem) -> URL? {
        guard !item.cover.isEmpty, let base = server.baseURL else { return nil }
        if item.cover.hasPrefix("http://") || item.cover.hasPrefix("https://") {
            if status?.proxyCover == true,
               let api = PathUtils.apiURL(base: base, endpoint: "/api/public/media/proxy"),
               var comps = URLComponents(url: api, resolvingAgainstBaseURL: false) {
                comps.queryItems = [URLQueryItem(name: "url", value: item.cover)]
                return comps.url
            }
            return URL(string: item.cover)
        }
        if let api = PathUtils.apiURL(base: base, endpoint: "/api/public/media/thumb"),
           var comps = URLComponents(url: api, resolvingAgainstBaseURL: false) {
            comps.queryItems = [URLQueryItem(name: "path", value: item.cover)]
            return comps.url
        }
        return nil
    }

    private func loadMedia(reset: Bool) async {
        guard let api = appState.api(for: server) else { return }
        loadGeneration += 1
        let gen = loadGeneration
        let targetPage = reset ? 1 : currentPage + 1
        if reset {
            currentPage = 1
            items = []
            errorMessage = nil
        }
        paginationError = nil
        isLoading = true
        defer {
            if gen == loadGeneration {
                isLoading = false
            }
        }
        do {
            let page = try await api.listMedia(
                mediaType: mediaType,
                page: targetPage,
                pageSize: 40,
                keyword: keyword.trimmingCharacters(in: .whitespacesAndNewlines)
            )
            guard gen == loadGeneration else { return }
            currentPage = targetPage
            if reset {
                items = page.content
            } else {
                items.append(contentsOf: page.content)
            }
            totalCount = page.total
        } catch {
            guard gen == loadGeneration else { return }
            if items.isEmpty {
                errorMessage = error.localizedDescription
            } else {
                paginationError = "加载更多失败：\(error.localizedDescription)"
            }
        }
    }
}

private struct AuthenticatedPosterImage: View {
    @EnvironmentObject private var appState: AppState
    let server: ServerConfig
    let url: URL?

    @State private var image: UIImage?

    private var cacheKey: String? {
        guard let url else { return nil }
        return "media_poster|\(server.id.uuidString)|\(url.absoluteString)"
    }

    var body: some View {
        ZStack {
            LinearGradient(
                colors: [Color(red: 0.10, green: 0.16, blue: 0.30), Color(red: 0.06, green: 0.10, blue: 0.20)],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
            .overlay(
                Image(systemName: "film")
                    .font(.title2)
                    .foregroundColor(.white.opacity(0.3))
            )

            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
            }
        }
        .onAppear {
            if image == nil, let key = cacheKey {
                image = DiskImageCache.shared.memoryImage(forKey: key)
            }
        }
        .task(id: cacheKey) {
            guard let url, let key = cacheKey else {
                image = nil
                return
            }
            if let mem = DiskImageCache.shared.memoryImage(forKey: key) {
                image = mem
                return
            }
            let diskHit = await Task.detached(priority: .utility) {
                DiskImageCache.shared.image(forKey: key)
            }.value
            guard !Task.isCancelled else { return }
            if let diskHit {
                image = diskHit
                return
            }
            guard let api = appState.api(for: server) else { return }
            guard let data = try? await api.downloadData(from: url) else { return }
            guard !Task.isCancelled else { return }
            let decoded = await Task.detached(priority: .utility) {
                ThumbnailLoader.downsample(data: data, maxPixelSize: 640) ?? UIImage(data: data)
            }.value
            guard !Task.isCancelled, let decoded else { return }
            DiskImageCache.shared.store(decoded, forKey: key)
            image = decoded
        }
    }
}

private struct MediaItemDetailSheet: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let item: MediaLibraryItem
    let coverURL: URL?

    @State private var videoPresentation: VideoPresentation?
    @State private var galleryPresentation: GalleryPresentation?
    @State private var isFavoritedOnServer: Bool = false
    @State private var isLoadingEpisode: Bool = false
    @State private var statusMessage: String?

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        HStack(alignment: .top, spacing: 16) {
                            Color.clear
                                .frame(width: 112, height: 168)
                                .overlay(
                                    AuthenticatedPosterImage(server: server, url: coverURL)
                                )
                                .clipped()
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))

                            VStack(alignment: .leading, spacing: 8) {
                                Text(item.displayTitle)
                                    .font(.title3.bold())
                                HStack(spacing: 8) {
                                    if item.rating > 0 {
                                        Label(String(format: "%.1f", item.rating), systemImage: "star.fill")
                                            .font(.caption.bold())
                                            .foregroundColor(.yellow)
                                    }
                                    if !item.displayYear.isEmpty {
                                        Text(item.displayYear)
                                            .font(.caption)
                                            .foregroundColor(.secondary)
                                    }
                                }
                                if !item.genre.isEmpty {
                                    Text(item.genre)
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                }
                                HStack(spacing: 10) {
                                    Button {
                                        Task { await playEpisode(index: item.parsedEpisodes.first?.index ?? 0) }
                                    } label: {
                                        if isLoadingEpisode {
                                            ProgressView()
                                                .padding(.horizontal, 8)
                                        } else {
                                            Label(item.mediaType == "image" ? "查看" : "播放", systemImage: "play.fill")
                                                .font(.subheadline.weight(.semibold))
                                        }
                                    }
                                    .adaptiveGlassButton(prominent: true)
                                    .disabled(isLoadingEpisode)

                                    Button {
                                        Task { await toggleServerFavorite() }
                                    } label: {
                                        Image(systemName: isFavoritedOnServer ? "heart.fill" : "heart")
                                            .foregroundColor(isFavoritedOnServer ? .red : .primary)
                                    }
                                    .adaptiveGlassButton(prominent: false)
                                }
                            }
                        }

                        if !item.plot.isEmpty || !item.description.isEmpty {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("简介")
                                    .font(.subheadline.weight(.semibold))
                                Text(item.plot.isEmpty ? item.description : item.plot)
                                    .font(.subheadline)
                                    .foregroundColor(.secondary)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(14)
                            .specularCard(cornerRadius: 18)
                        }

                        let eps = item.parsedEpisodes
                        if !eps.isEmpty {
                            VStack(alignment: .leading, spacing: 10) {
                                Text("选集（共 \(eps.count) 集）")
                                    .font(.subheadline.weight(.semibold))
                                LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 10)], spacing: 10) {
                                    ForEach(eps) { ep in
                                        Button {
                                            Task { await playEpisode(index: ep.index) }
                                        } label: {
                                            Text(ep.title.isEmpty ? "第 \(ep.index) 集" : ep.title)
                                                .font(.caption.weight(.medium))
                                                .lineLimit(1)
                                                .frame(maxWidth: .infinity)
                                                .padding(.vertical, 8)
                                                .padding(.horizontal, 6)
                                                .adaptiveGlassCapsule(interactive: true)
                                        }
                                        .buttonStyle(.plain)
                                        .disabled(isLoadingEpisode)
                                    }
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(14)
                            .specularCard(cornerRadius: 18)
                        }

                        if let statusMessage {
                            Text(statusMessage)
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .fullScreenCover(item: $videoPresentation) { pres in
                VideoPlayerView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    playlist: pres.playlist,
                    startIndex: pres.startIndex
                )
            }
            .fullScreenCover(item: $galleryPresentation) { pres in
                ImageGalleryView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    images: pres.items,
                    startIndex: pres.startIndex
                )
            }
            .task {
                if let api = appState.api(for: server),
                   let fav = try? await api.fetchMediaFavoriteState(itemID: item.id) {
                    isFavoritedOnServer = fav
                }
            }
        }
    }

    private func playEpisode(index: Int) async {
        guard !isLoadingEpisode else { return }
        guard let api = appState.api(for: server) else { return }
        isLoadingEpisode = true
        statusMessage = nil
        defer { isLoadingEpisode = false }
        do {
            let stream = try await api.mediaStreamURL(itemID: item.id, episode: index)
            let resolvedPath = stream.path.isEmpty ? item.fullPath : stream.path
            let dir = PathUtils.parentDirectory(of: resolvedPath)
            let fileLeaf = (resolvedPath as NSString).lastPathComponent
            let displayName = stream.name.isEmpty ? fileLeaf : stream.name
            let rawName = (!fileLeaf.isEmpty && displayName != fileLeaf) ? fileLeaf : nil
            let obj = OpenListObject(
                name: displayName,
                size: item.fileSize,
                isDir: false,
                type: item.mediaType == "image" ? OpenListFileKind.image.rawValue : OpenListFileKind.video.rawValue,
                rawName: rawName
            )
            if item.mediaType == "image" {
                galleryPresentation = GalleryPresentation(server: server, items: [obj], startIndex: 0, directoryPath: dir)
            } else if appState.preferredPlayer != .system {
                guard let base = server.baseURL else {
                    statusMessage = "服务器地址无效。"
                    return
                }
                var streamURL: URL? = stream.url.isEmpty ? nil : PathUtils.resolveMediaURL(stream.url, serverBase: base)
                if streamURL == nil {
                    let folderPwd = appState.folderPassword(serverID: server.id, path: dir)
                    if let info = try? await api.getFile(path: resolvedPath, password: folderPwd), !info.rawURL.isEmpty {
                        streamURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: base)
                    } else {
                        streamURL = PathUtils.directDownloadURL(base: base, path: resolvedPath, sign: nil)
                    }
                }
                guard let url = streamURL else {
                    statusMessage = "无法解析外部播放器直链。"
                    return
                }
                appState.recordHistory(server: server, path: resolvedPath, object: obj)
                if !ExternalPlayerLauncher.open(appState.preferredPlayer, streamURL: url) {
                    statusMessage = "未安装 \(appState.preferredPlayer.displayName)，或无法调起外部播放器。"
                }
            } else {
                videoPresentation = VideoPresentation(server: server, playlist: [obj], startIndex: 0, directoryPath: dir)
            }
        } catch {
            statusMessage = "获取播放地址失败：\(error.localizedDescription)"
        }
    }

    private func toggleServerFavorite() async {
        guard let api = appState.api(for: server) else { return }
        let target = !isFavoritedOnServer
        do {
            try await api.setMediaFavorite(itemID: item.id, favorite: target)
            isFavoritedOnServer = target
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            statusMessage = target ? "已同步收藏到 OpenList 服务端。" : "已从服务端取消收藏。"
        } catch {
            statusMessage = "同步收藏失败：\(error.localizedDescription)"
        }
    }
}
