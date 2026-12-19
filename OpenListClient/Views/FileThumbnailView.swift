import SwiftUI

struct FileThumbnailView: View {
    @EnvironmentObject private var appState: AppState

    let server: ServerConfig
    let path: String
    let object: OpenListObject
    let cornerRadius: CGFloat
    var contentMode: ContentMode = .fill
    var showBadges: Bool = true
    var progressRatio: Double = 0

    @State private var image: UIImage?
    @State private var isLoading: Bool = false

    private var taskKey: String {
        "\(server.id.uuidString)|\(path)|\(object.thumb)|\(object.size)|\(appState.autoExtractVideoCover)"
    }

    var body: some View {
        ZStack {
            placeholderView

            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: contentMode)
                    .transition(.opacity.animation(.easeInOut(duration: 0.18)))
            }

            if showBadges && object.isVideo {
                videoOverlay
            }
        }
        .clipped()
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .onAppear {
            if image == nil {
                image = ThumbnailLoader.shared.cachedImage(serverID: server.id, path: path, object: object)
            }
        }
        .task(id: taskKey) {
            await loadIfNeeded()
        }
    }

    @ViewBuilder
    private var placeholderView: some View {
        if object.isFolder {
            ZStack {
                LinearGradient(
                    colors: [Color.accentColor.opacity(0.18), Color.accentColor.opacity(0.08)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                Image(systemName: "folder.fill")
                    .font(.system(size: 36))
                    .foregroundColor(.accentColor)
            }
        } else if object.isVideo {
            ZStack {
                LinearGradient(
                    colors: [Color(red: 0.11, green: 0.14, blue: 0.22), Color(red: 0.06, green: 0.08, blue: 0.13)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                if isLoading {
                    ProgressView()
                        .tint(.white.opacity(0.7))
                } else {
                    Image(systemName: "film")
                        .font(.system(size: 28))
                        .foregroundColor(.white.opacity(0.35))
                }
            }
        } else if object.isImage {
            ZStack {
                Color(.secondarySystemBackground)
                if isLoading {
                    ProgressView()
                } else {
                    Image(systemName: "photo")
                        .font(.system(size: 26))
                        .foregroundColor(.secondary.opacity(0.6))
                }
            }
        } else if object.isAudio {
            ZStack {
                Color.purple.opacity(0.12)
                Image(systemName: "music.note")
                    .font(.system(size: 28))
                    .foregroundColor(.purple)
            }
        } else if object.isSubtitle {
            ZStack {
                Color.orange.opacity(0.12)
                Image(systemName: "captions.bubble")
                    .font(.system(size: 28))
                    .foregroundColor(.orange)
            }
        } else {
            ZStack {
                Color(.secondarySystemBackground)
                Image(systemName: "doc")
                    .font(.system(size: 28))
                    .foregroundColor(.secondary)
            }
        }
    }

    private var videoOverlay: some View {
        ZStack {
            // Subtle bottom scrim for badge contrast
            VStack {
                Spacer()
                LinearGradient(
                    colors: [.clear, .black.opacity(0.55)],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 36)
            }

            // Center translucent play button
            Circle()
                .fill(.black.opacity(0.45))
                .frame(width: 38, height: 38)
                .overlay(
                    Image(systemName: "play.fill")
                        .font(.system(size: 15, weight: .bold))
                        .foregroundColor(.white)
                        .offset(x: 1.5)
                )
                .overlay(
                    Circle().strokeBorder(.white.opacity(0.28), lineWidth: 1)
                )

            // Bottom-right extension pill
            VStack {
                Spacer()
                HStack {
                    if progressRatio > 0.01 {
                        Text("\(Int(progressRatio * 100))%")
                            .font(.caption2.bold())
                            .foregroundColor(.white)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 2)
                            .background(.black.opacity(0.6))
                            .clipShape(Capsule())
                    }
                    Spacer()
                    let ext = object.fileExtension.uppercased()
                    if !ext.isEmpty {
                        Text(ext)
                            .font(.caption2.bold())
                            .foregroundColor(.white)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 2)
                            .background(.black.opacity(0.6))
                            .clipShape(Capsule())
                    }
                }
                .padding(6)
            }

            // Watch progress bar
            if progressRatio > 0.01 {
                VStack {
                    Spacer()
                    GeometryReader { geo in
                        ZStack(alignment: .leading) {
                            Rectangle()
                                .fill(.white.opacity(0.3))
                            Rectangle()
                                .fill(Color.accentColor)
                                .frame(width: geo.size.width * min(1, max(0, progressRatio)))
                        }
                    }
                    .frame(height: 3)
                }
            }
        }
    }

    private func loadIfNeeded() async {
        guard object.isImage || object.isVideo else { return }
        if let cached = ThumbnailLoader.shared.cachedImage(serverID: server.id, path: path, object: object) {
            image = cached
            return
        }
        guard let serverBase = server.baseURL else { return }

        isLoading = true
        defer { isLoading = false }

        let loaded = await ThumbnailLoader.shared.loadThumbnail(
            serverID: server.id,
            serverBase: serverBase,
            token: appState.token(for: server),
            path: path,
            folderPassword: appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: path)),
            object: object,
            autoExtractVideoCover: appState.autoExtractVideoCover
        )
        guard !Task.isCancelled else { return }
        if let loaded {
            image = loaded
        }
    }
}
