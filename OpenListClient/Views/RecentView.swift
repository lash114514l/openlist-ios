import SwiftUI

struct RecentView: View {
    @EnvironmentObject private var appState: AppState

    @State private var videoPresentation: VideoPresentation?
    @State private var videoServer: ServerConfig?
    @State private var galleryPresentation: GalleryPresentation?
    @State private var galleryServer: ServerConfig?
    @State private var showClearConfirm: Bool = false

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            if appState.history.isEmpty {
                EmptyStateView(
                    systemImage: "clock",
                    title: "暂无最近记录",
                    description: "观看过的视频和查看过的图片会出现在这里，视频会自动记录续播进度。"
                )
            } else {
                List {
                    ForEach(appState.history) { item in
                        rowButton(for: item)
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
        .navigationTitle("最近")
        .toolbar {
            if !appState.history.isEmpty {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("清空") {
                        showClearConfirm = true
                    }
                }
            }
        }
        .confirmationDialog("确定清空全部最近观看记录？", isPresented: $showClearConfirm, titleVisibility: .visible) {
            Button("清空记录", role: .destructive) {
                appState.clearHistory()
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

    private func rowButton(for item: WatchHistoryItem) -> some View {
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
                if let server = matchedServer {
                    FileThumbnailView(
                        server: server,
                        path: item.path,
                        object: obj,
                        cornerRadius: 8,
                        contentMode: .fill,
                        showBadges: false,
                        progressRatio: item.progressRatio
                    )
                    .frame(width: 80, height: 50)
                } else {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(Color(.secondarySystemBackground))
                        .frame(width: 80, height: 50)
                        .overlay(Image(systemName: item.isVideo ? "film" : "photo").foregroundColor(.secondary))
                }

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
}
