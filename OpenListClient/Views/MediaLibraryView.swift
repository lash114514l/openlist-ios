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

                            if Int64(items.count) < totalCount {
                                Button("加载更多") {
                                    Task { await loadMedia(reset: false) }
                                }
                                .adaptiveGlassButton(prominent: false)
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
                    .overlay(posterImage(url: resolvedCoverURL(for: item)))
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

            if !item.displayYear.isEmpty {
                Text(item.displayYear)
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(.secondary)
            }
        }
    }

    @ViewBuilder
    private func posterImage(url: URL?) -> some View {
        if let url {
            AsyncImage(url: url) { phase in
                switch phase {
                case .success(let image):
                    image.resizable().aspectRatio(contentMode: .fill)
                default:
                    posterPlaceholder
                }
            }
        } else {
            posterPlaceholder
        }
    }

    private var posterPlaceholder: some View {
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
            errorMessage = error.localizedDescription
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
                                .overlay {
                                    if let coverURL {
                                        AsyncImage(url: coverURL) { phase in
                                            switch phase {
                                            case .success(let image):
                                                image.resizable().aspectRatio(contentMode: .fill)
                                            default:
                                                Color.secondary.opacity(0.2)
                                            }
                                        }
                                    } else {
                                        Color.secondary.opacity(0.2)
                                    }
                                }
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
                                        Label(item.mediaType == "image" ? "查看" : "播放", systemImage: "play.fill")
                                            .font(.subheadline.weight(.semibold))
                                    }
                                    .adaptiveGlassButton(prominent: true)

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
        guard let api = appState.api(for: server) else { return }
        do {
            let stream = try await api.mediaStreamURL(itemID: item.id, episode: index)
            let resolvedPath = stream.path.isEmpty ? item.fullPath : stream.path
            let dir = PathUtils.parentDirectory(of: resolvedPath)
            let obj = OpenListObject(
                name: stream.name.isEmpty ? (resolvedPath as NSString).lastPathComponent : stream.name,
                size: item.fileSize,
                isDir: false,
                type: item.mediaType == "image" ? OpenListFileKind.image.rawValue : OpenListFileKind.video.rawValue
            )
            if item.mediaType == "image" {
                galleryPresentation = GalleryPresentation(server: server, items: [obj], startIndex: 0, directoryPath: dir)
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
