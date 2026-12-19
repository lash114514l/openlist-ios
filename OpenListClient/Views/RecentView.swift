import SwiftUI

private enum RecentTabSegment: String, CaseIterable, Identifiable {
    case history
    case favorites
    case offline

    var id: String { rawValue }
    var label: String {
        switch self {
        case .history: return "历史"
        case .favorites: return "收藏"
        case .offline: return "离线"
        }
    }
}

struct RecentView: View {
    @EnvironmentObject private var appState: AppState

    @State private var segment: RecentTabSegment = .history
    @State private var videoPresentation: VideoPresentation?
    @State private var videoServer: ServerConfig?
    @State private var galleryPresentation: GalleryPresentation?
    @State private var galleryServer: ServerConfig?
    @State private var showClearConfirm: Bool = false

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            VStack(spacing: 0) {
                Picker("视图", selection: $segment) {
                    ForEach(RecentTabSegment.allCases) { tab in
                        Text(tab.label).tag(tab)
                    }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 6)

                if segment == .history {
                    historySection
                } else if segment == .favorites {
                    favoritesSection
                } else {
                    OfflineSectionView()
                }
            }
        }
        .navigationTitle("最近与收藏")
        .toolbar {
            if segment == .history && !appState.history.isEmpty {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("清空") {
                        showClearConfirm = true
                    }
                }
            } else if segment == .favorites && !appState.favorites.isEmpty {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("清空") {
                        showClearConfirm = true
                    }
                }
            } else if segment == .offline && !OfflineManager.shared.files.isEmpty {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("清空") {
                        showClearConfirm = true
                    }
                }
            }
        }
        .confirmationDialog(
            segment == .history ? "确定清空全部最近观看记录？" : (segment == .favorites ? "确定清空全部收藏？" : "确定清空全部离线缓存文件？"),
            isPresented: $showClearConfirm,
            titleVisibility: .visible
        ) {
            Button(segment == .history ? "清空记录" : (segment == .favorites ? "清空收藏" : "清空离线文件"), role: .destructive) {
                if segment == .history {
                    appState.clearHistory()
                } else if segment == .favorites {
                    appState.clearFavorites()
                } else {
                    OfflineManager.shared.clearAll()
                }
            }
            Button("取消", role: .cancel) {}
        }
        .fullScreenCover(item: $videoPresentation) { pres in
            if let server = videoServer {
                VideoPlayerView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    playlist: pres.playlist,
                    startIndex: pres.startIndex
                )
            }
        }
        .fullScreenCover(item: $galleryPresentation) { pres in
            if let server = galleryServer {
                ImageGalleryView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    images: pres.items,
                    startIndex: pres.startIndex
                )
            }
        }
    }

    @ViewBuilder
    private var historySection: some View {
        if appState.history.isEmpty {
            EmptyStateView(
                systemImage: "clock",
                title: "暂无最近记录",
                description: "观看过的视频和查看过的图片会出现在这里，视频会自动记录续播进度。"
            )
        } else {
            List {
                ForEach(appState.history) { item in
                    historyRow(for: item)
                }
                .onDelete { offsets in
                    for idx in offsets {
                        appState.removeHistoryItem(appState.history[idx])
                    }
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .adaptiveSoftScrollEdge()
        }
    }

    @ViewBuilder
    private var favoritesSection: some View {
        if appState.favorites.isEmpty {
            EmptyStateView(
                systemImage: "star",
                title: "暂无收藏",
                description: "长按文件或在目录菜单、播放器、画廊中点击星标即可收藏视频、图片或常用目录。"
            )
        } else {
            List {
                ForEach(appState.favorites) { item in
                    favoriteRow(for: item)
                }
                .onDelete { offsets in
                    for idx in offsets {
                        appState.removeFavorite(appState.favorites[idx])
                    }
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .adaptiveSoftScrollEdge()
        }
    }

    private func historyRow(for item: WatchHistoryItem) -> some View {
        let matchedServer = appState.servers.first(where: { $0.id == item.serverID })
        let obj = item.toObject()
        return Button {
            guard let server = matchedServer else { return }
            let dir = PathUtils.parentDirectory(of: item.path)
            if item.isVideo {
                videoServer = server
                videoPresentation = VideoPresentation(playlist: [obj], startIndex: 0, directoryPath: dir)
            } else {
                galleryServer = server
                galleryPresentation = GalleryPresentation(items: [obj], startIndex: 0, directoryPath: dir)
            }
        } label: {
            HStack(spacing: 12) {
                thumbnailCell(server: matchedServer, path: item.path, object: obj, progressRatio: item.progressRatio)

                VStack(alignment: .leading, spacing: 4) {
                    Text(item.name)
                        .font(.subheadline.weight(.medium))
                        .foregroundColor(.primary)
                        .lineLimit(1)

                    HStack(spacing: 6) {
                        Text(item.serverName)
                            .lineLimit(1)
                        Text("·")
                        Text(Formatters.date(item.lastOpenedAt))
                    }
                    .font(.caption2)
                    .foregroundColor(.secondary)

                    if item.isVideo && item.positionSeconds >= 5 {
                        HStack(spacing: 6) {
                            ProgressView(value: item.progressRatio)
                                .tint(.accentColor)
                            if item.durationSeconds > 0 {
                                Text("\(Formatters.duration(item.positionSeconds)) / \(Formatters.duration(item.durationSeconds))")
                                    .font(.caption2.monospacedDigit())
                                    .foregroundColor(.secondary)
                            } else {
                                Text(Formatters.duration(item.positionSeconds))
                                    .font(.caption2.monospacedDigit())
                                    .foregroundColor(.secondary)
                            }
                        }
                    }
                }
            }
            .padding(.vertical, 2)
        }
        .buttonStyle(.plain)
        .disabled(matchedServer == nil)
    }

    @ViewBuilder
    private func favoriteRow(for item: FavoriteItem) -> some View {
        let matchedServer = appState.servers.first(where: { $0.id == item.serverID })
        let obj = item.toObject()

        if item.isFolder, let server = matchedServer {
            NavigationLink {
                BrowserView(server: server, path: item.path)
            } label: {
                favoriteRowContent(item: item, matchedServer: matchedServer, obj: obj)
            }
        } else {
            Button {
                guard let server = matchedServer else { return }
                let dir = PathUtils.parentDirectory(of: item.path)
                if item.isVideo {
                    videoServer = server
                    videoPresentation = VideoPresentation(playlist: [obj], startIndex: 0, directoryPath: dir)
                } else if item.isImage {
                    galleryServer = server
                    galleryPresentation = GalleryPresentation(items: [obj], startIndex: 0, directoryPath: dir)
                }
            } label: {
                favoriteRowContent(item: item, matchedServer: matchedServer, obj: obj)
            }
            .buttonStyle(.plain)
            .disabled(matchedServer == nil)
        }
    }

    private func favoriteRowContent(item: FavoriteItem, matchedServer: ServerConfig?, obj: OpenListObject) -> some View {
        HStack(spacing: 12) {
            thumbnailCell(server: matchedServer, path: item.path, object: obj, progressRatio: 0)

            VStack(alignment: .leading, spacing: 4) {
                Text(item.name)
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(.primary)
                    .lineLimit(1)
                Text(item.path)
                    .font(.caption2.monospaced())
                    .foregroundColor(.secondary)
                    .lineLimit(1)
                HStack(spacing: 6) {
                    Text(item.serverName)
                    if !item.isFolder {
                        Text("·")
                        Text(Formatters.byteCount(item.size))
                    }
                }
                .font(.caption2)
                .foregroundColor(.secondary)
            }
            Spacer()
            Image(systemName: "star.fill")
                .font(.caption)
                .foregroundColor(.yellow)
        }
        .padding(.vertical, 2)
    }

    @ViewBuilder
    private func thumbnailCell(server: ServerConfig?, path: String, object: OpenListObject, progressRatio: Double) -> some View {
        if let server {
            FileThumbnailView(
                server: server,
                path: path,
                object: object,
                cornerRadius: 8,
                contentMode: .fill,
                showBadges: false,
                progressRatio: progressRatio
            )
            .frame(width: 78, height: 48)
        } else {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(Color(.secondarySystemBackground))
                .frame(width: 78, height: 48)
                .overlay(
                    Image(systemName: object.isFolder ? "folder" : (object.isVideo ? "film" : "photo"))
                        .foregroundColor(.secondary)
                )
        }
    }
}
