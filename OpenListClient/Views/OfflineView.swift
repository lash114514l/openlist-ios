import SwiftUI
import AVKit
import Photos

struct OfflineLocalVideoSheet: View, Identifiable {
    let id = UUID()
    let url: URL
    let title: String

    var body: some View {
        OfflinePlayerWrapper(url: url, title: title)
    }
}

private struct OfflinePlayerWrapper: View {
    @Environment(\.dismiss) private var dismiss
    let url: URL
    let title: String
    @State private var player: AVPlayer?

    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                if let player {
                    VideoPlayer(player: player)
                        .ignoresSafeArea(edges: .bottom)
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") {
                        player?.pause()
                        dismiss()
                    }
                }
            }
            .onAppear {
                let p = AVPlayer(url: url)
                player = p
                p.play()
            }
            .onDisappear {
                player?.pause()
                player = nil
            }
        }
        .preferredColorScheme(.dark)
    }
}

struct ShareSheetItem: Identifiable {
    let id = UUID()
    let items: [Any]
}

struct OfflineLocalImageSheet: Identifiable {
    let id = UUID()
    let url: URL
    let title: String
}

struct OfflineSectionView: View {
    @EnvironmentObject private var appState: AppState
    @ObservedObject private var offline = OfflineManager.shared
    @State private var playingVideo: OfflineLocalVideoSheet?
    @State private var theaterVideo: VideoPresentation?
    @State private var viewingImage: OfflineLocalImageSheet?
    @State private var genericPreviewPresentation: GenericFilePreviewPresentation?
    @State private var shareItem: ShareSheetItem?
    @State private var alertMessage: String?

    var body: some View {
        Group {
            if offline.activeDownloads.isEmpty && offline.files.isEmpty {
                EmptyStateView(
                    systemImage: "arrow.down.circle",
                    title: "暂无离线缓存",
                    description: "长按视频或图片选择「下载离线缓存」，弱网或无网络时也能直接流畅观看。"
                )
            } else {
                List {
                    if !offline.activeDownloads.isEmpty {
                        Section {
                            ForEach(offline.activeDownloads) { task in
                                HStack(spacing: 12) {
                                    Image(systemName: task.isVideo ? "film" : "photo")
                                        .foregroundColor(task.isPaused ? .orange : .cyan)
                                        .frame(width: 28)
                                    VStack(alignment: .leading, spacing: 5) {
                                        Text(task.name)
                                            .font(.subheadline.weight(.medium))
                                            .lineLimit(1)
                                        ProgressView(value: task.progress)
                                            .tint(task.failedMessage != nil ? .red : (task.isPaused ? .orange : .cyan))
                                        HStack(spacing: 6) {
                                            if let failed = task.failedMessage, !failed.isEmpty {
                                                Text("失败：\(failed)")
                                                    .foregroundColor(.red)
                                                    .lineLimit(1)
                                            } else if let status = task.errorMessage, !status.isEmpty {
                                                Text(status)
                                                    .foregroundColor(task.isPaused ? .orange : .cyan)
                                            } else {
                                                Text(Formatters.byteCount(task.bytesWritten))
                                                if task.totalBytes > 0 {
                                                    Text("/ \(Formatters.byteCount(task.totalBytes))")
                                                }
                                                if task.speedBytesPerSecond > 1024 {
                                                    Text("· \(Formatters.byteCount(Int64(task.speedBytesPerSecond)))/s")
                                                        .foregroundColor(.cyan)
                                                }
                                                if let eta = task.etaSeconds, eta.isFinite, eta < 86400 * 7 {
                                                    Text("· 剩 \(Formatters.duration(eta))")
                                                }
                                            }
                                            Spacer()
                                            Text("\(Int(task.progress * 100))%")
                                        }
                                        .font(.caption2.monospacedDigit())
                                        .foregroundColor(.secondary)
                                        .lineLimit(1)
                                    }
                                    Button {
                                        if task.isPaused {
                                            offline.resumeDownload(id: task.id)
                                        } else {
                                            offline.pauseDownload(id: task.id)
                                        }
                                    } label: {
                                        Image(systemName: task.failedMessage != nil ? "arrow.clockwise.circle.fill" : (task.isPaused ? "play.circle.fill" : "pause.circle.fill"))
                                            .font(.title3)
                                            .foregroundColor(task.failedMessage != nil ? .orange : (task.isPaused ? .green : .cyan))
                                    }
                                    .buttonStyle(.borderless)
                                    Button {
                                        offline.cancelDownload(id: task.id)
                                    } label: {
                                        Image(systemName: "xmark.circle.fill")
                                            .font(.title3)
                                            .foregroundColor(.secondary)
                                    }
                                    .buttonStyle(.borderless)
                                }
                            }
                        } header: {
                            HStack {
                                Text("下载任务（\(offline.activeDownloads.count)）")
                                Spacer()
                                let hasActive = offline.activeDownloads.contains(where: { !$0.isPaused })
                                let hasPaused = offline.activeDownloads.contains(where: \.isPaused)
                                if hasActive {
                                    Button("全部暂停") { offline.pauseAll() }
                                        .font(.caption)
                                }
                                if hasPaused {
                                    Button("全部继续") { offline.resumeAll() }
                                        .font(.caption)
                                }
                            }
                        }
                    }

                    if !offline.files.isEmpty {
                        Section {
                            ForEach(offline.files) { record in
                                let badgeObject = OpenListObject(
                                    name: record.name,
                                    size: record.sizeBytes,
                                    isDir: false,
                                    modified: record.downloadedAt,
                                    type: record.isVideo ? OpenListFileKind.video.rawValue : (record.isImage ? OpenListFileKind.image.rawValue : OpenListFileKind.unknown.rawValue)
                                )
                                Button {
                                    let url = offline.localURL(for: record)
                                    guard FileManager.default.fileExists(atPath: url.path) else {
                                        alertMessage = "本地缓存文件已不存在，请删除后重新下载。"
                                        return
                                    }
                                    let leaf = (record.path as NSString).lastPathComponent
                                    let raw = (!leaf.isEmpty && leaf != record.name) ? leaf : nil
                                    if record.isVideo {
                                        if let server = appState.servers.first(where: { $0.id == record.serverID }) {
                                            let obj = OpenListObject(
                                                name: record.name,
                                                size: record.sizeBytes,
                                                isDir: false,
                                                modified: record.downloadedAt,
                                                type: OpenListFileKind.video.rawValue,
                                                rawName: raw
                                            )
                                            theaterVideo = VideoPresentation(
                                                server: server,
                                                playlist: [obj],
                                                startIndex: 0,
                                                directoryPath: PathUtils.parentDirectory(of: record.path)
                                            )
                                        } else {
                                            playingVideo = OfflineLocalVideoSheet(url: url, title: record.name)
                                        }
                                    } else if record.isImage {
                                        viewingImage = OfflineLocalImageSheet(url: url, title: record.name)
                                    } else if PathUtils.audioExtensions.contains(record.fileExtension.lowercased()) {
                                        AudioPlayerManager.shared.play(queue: [
                                            AudioTrackItem(
                                                serverID: record.serverID,
                                                serverName: record.serverName,
                                                path: record.path,
                                                title: record.name,
                                                url: url,
                                                sameOriginToken: nil
                                            )
                                        ], startIndex: 0)
                                    } else if let server = appState.servers.first(where: { $0.id == record.serverID }) {
                                        let obj = OpenListObject(
                                            name: record.name,
                                            size: record.sizeBytes,
                                            isDir: false,
                                            modified: record.downloadedAt,
                                            rawName: raw
                                        )
                                        genericPreviewPresentation = GenericFilePreviewPresentation(
                                            server: server,
                                            filePath: record.path,
                                            object: obj,
                                            localFileURL: url
                                        )
                                    } else {
                                        shareItem = ShareSheetItem(items: [url])
                                    }
                                } label: {
                                    HStack(spacing: 12) {
                                        FileFormatIconBadge(object: badgeObject, size: 36)
                                        VStack(alignment: .leading, spacing: 3) {
                                            Text(record.name)
                                                .font(.subheadline.weight(.medium))
                                                .foregroundColor(.primary)
                                                .lineLimit(1)
                                            HStack(spacing: 6) {
                                                Text(record.serverName)
                                                Text("·")
                                                Text(Formatters.byteCount(record.sizeBytes))
                                                Text("·")
                                                Text(Formatters.date(record.downloadedAt))
                                            }
                                            .font(.caption2.monospacedDigit())
                                            .foregroundColor(.secondary)
                                            .lineLimit(1)
                                        }
                                        Spacer()
                                        Menu {
                                            if record.isVideo || record.isImage {
                                                Button {
                                                    saveToPhotos(record)
                                                } label: {
                                                    Label("保存到系统相册", systemImage: "square.and.arrow.down")
                                                }
                                            }
                                            Button {
                                                let url = offline.localURL(for: record)
                                                if FileManager.default.fileExists(atPath: url.path) {
                                                    shareItem = ShareSheetItem(items: [url])
                                                } else {
                                                    alertMessage = "本地缓存文件已不存在，请删除后重新下载。"
                                                }
                                            } label: {
                                                Label("系统分享", systemImage: "square.and.arrow.up")
                                            }
                                            Divider()
                                            Button(role: .destructive) {
                                                offline.delete(record)
                                            } label: {
                                                Label("删除离线文件", systemImage: "trash")
                                            }
                                        } label: {
                                            Image(systemName: "ellipsis.circle")
                                                .foregroundColor(.secondary)
                                        }
                                        .buttonStyle(.borderless)
                                    }
                                    .padding(.vertical, 2)
                                }
                                .buttonStyle(.plain)
                            }
                            .onDelete { offsets in
                                let targets = offsets.map { offline.files[$0] }
                                for record in targets {
                                    offline.delete(record)
                                }
                            }
                        } header: {
                            Text("已缓存（共 \(Formatters.byteCount(offline.totalDiskBytes()))）")
                        }
                    }
                }
                .listStyle(.insetGrouped)
                .scrollContentBackground(.hidden)
                .adaptiveSoftScrollEdge()
            }
        }
        .fullScreenCover(item: $playingVideo) { sheet in
            sheet
        }
        .fullScreenCover(item: $theaterVideo) { pres in
            VideoPlayerView(
                server: pres.server,
                directoryPath: pres.directoryPath,
                playlist: pres.playlist,
                startIndex: pres.startIndex
            )
        }
        .fullScreenCover(item: $genericPreviewPresentation) { pres in
            GenericFilePreviewDispatcher(presentation: pres)
        }
        .fullScreenCover(item: $viewingImage) { sheet in
            OfflineImagePreviewModal(url: sheet.url, title: sheet.title) {
                viewingImage = nil
            }
        }
        .sheet(item: $shareItem) { item in
            ActivityShareSheet(items: item.items)
        }
        .alert("提示", isPresented: Binding(
            get: { alertMessage != nil },
            set: { if !$0 { alertMessage = nil } }
        )) {
            Button("确定", role: .cancel) {
                alertMessage = nil
            }
        } message: {
            Text(alertMessage ?? "")
        }
    }

    private func saveToPhotos(_ record: OfflineFileRecord) {
        guard record.isVideo || record.isImage else {
            alertMessage = "该文件格式不支持保存到系统相册，请使用系统分享。"
            return
        }
        let url = offline.localURL(for: record)
        guard FileManager.default.fileExists(atPath: url.path) else {
            alertMessage = "本地缓存文件已不存在，请删除后重新下载。"
            return
        }
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
            guard status == .authorized || status == .limited else {
                DispatchQueue.main.async { alertMessage = "请在系统设置中允许相册写入权限。" }
                return
            }
            PHPhotoLibrary.shared().performChanges({
                if record.isVideo {
                    PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
                } else {
                    PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url)
                }
            }) { ok, err in
                DispatchQueue.main.async {
                    alertMessage = ok ? "已保存到系统相册。" : "保存失败：\(err?.localizedDescription ?? "格式不支持")"
                }
            }
        }
    }
}

private struct OfflineImagePreviewModal: View {
    let url: URL
    let title: String
    let onClose: () -> Void
    @State private var image: UIImage?
    @State private var failed: Bool = false

    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                if let image {
                    ZoomableImageView(image: image, onSingleTap: {})
                        .ignoresSafeArea()
                } else if failed {
                    Text("图片读取失败")
                        .foregroundColor(.white.opacity(0.8))
                } else {
                    ProgressView().tint(.white)
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭", action: onClose)
                }
            }
            .task(id: url) {
                let decoded = await Task.detached(priority: .userInitiated) { () -> UIImage? in
                    guard let data = try? Data(contentsOf: url) else { return nil }
                    return ThumbnailLoader.downsample(data: data, maxPixelSize: 3200) ?? UIImage(data: data)
                }.value
                if let decoded {
                    image = decoded
                } else {
                    failed = true
                }
            }
        }
        .preferredColorScheme(.dark)
    }
}
