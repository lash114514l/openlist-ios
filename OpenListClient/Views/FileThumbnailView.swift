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
        "\(server.id.uuidString)|\(path)|\(object.thumb)|\(object.size)|\(appState.autoExtractVideoCover)|\(appState.videoThumbFraction)|\(appState.thumbRefreshVersion)"
    }

    var body: some View {
        ZStack {
            placeholderView

            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: contentMode)
                    .transition(.opacity.animation(.easeInOut(duration: 0.22)))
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
                    colors: [
                        Color(red: 0.16, green: 0.50, blue: 0.98).opacity(0.24),
                        Color(red: 0.12, green: 0.78, blue: 0.80).opacity(0.14)
                    ],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                ZStack {
                    Image(systemName: "folder.fill")
                        .font(.system(size: 38, weight: .medium))
                        .foregroundStyle(
                            LinearGradient(
                                colors: [Color(red: 0.22, green: 0.58, blue: 1.0), Color(red: 0.12, green: 0.76, blue: 0.85)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            )
                        )
                        .shadow(color: Color.accentColor.opacity(0.28), radius: 8, x: 0, y: 4)
                }
            }
        } else if object.isVideo {
            ZStack {
                LinearGradient(
                    colors: [
                        Color(red: 0.08, green: 0.14, blue: 0.26),
                        Color(red: 0.05, green: 0.08, blue: 0.15)
                    ],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                RadialGradient(
                    colors: [Color(red: 0.14, green: 0.55, blue: 0.95).opacity(0.22), .clear],
                    center: .topTrailing,
                    startRadius: 5,
                    endRadius: 120
                )
                if isLoading {
                    ProgressView()
                        .tint(.white.opacity(0.75))
                } else {
                    Image(systemName: "film")
                        .font(.system(size: 28, weight: .light))
                        .foregroundColor(.white.opacity(0.32))
                }
            }
        } else if object.isImage {
            ZStack {
                LinearGradient(
                    colors: [Color(.secondarySystemBackground), Color(.tertiarySystemBackground)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                if isLoading {
                    ProgressView()
                } else {
                    Image(systemName: "photo")
                        .font(.system(size: 26, weight: .light))
                        .foregroundColor(.secondary.opacity(0.55))
                }
            }
        } else if object.isAudio {
            ZStack {
                LinearGradient(
                    colors: [Color.purple.opacity(0.20), Color.indigo.opacity(0.10)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                Image(systemName: "music.note")
                    .font(.system(size: 28, weight: .medium))
                    .foregroundColor(.purple)
            }
        } else if object.isSubtitle {
            ZStack {
                LinearGradient(
                    colors: [Color.orange.opacity(0.20), Color.yellow.opacity(0.10)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                Image(systemName: "captions.bubble")
                    .font(.system(size: 28, weight: .medium))
                    .foregroundColor(.orange)
            }
        } else {
            ZStack {
                Color(.secondarySystemBackground)
                Image(systemName: "doc")
                    .font(.system(size: 28, weight: .light))
                    .foregroundColor(.secondary)
            }
        }
    }

    private var videoOverlay: some View {
        ZStack {
            VStack {
                Spacer()
                LinearGradient(
                    colors: [.clear, .black.opacity(0.58)],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 44)
            }

            // Luminous clear Liquid Glass play orb floating over video cover
            Image(systemName: "play.fill")
                .font(.system(size: 15, weight: .bold))
                .foregroundColor(.white)
                .offset(x: 1.5)
                .frame(width: 42, height: 42)
                .adaptiveGlassCircle(tint: .black.opacity(0.22), interactive: false, clear: true)
                .shadow(color: .black.opacity(0.28), radius: 8, x: 0, y: 3)

            // Bottom glass pills for progress & format badge
            VStack {
                Spacer()
                HStack(spacing: 6) {
                    if progressRatio >= 0.90 {
                        Label("已看", systemImage: "checkmark")
                            .font(.caption2.bold())
                            .foregroundColor(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .adaptiveGlassCapsule(tint: .green.opacity(0.68), interactive: false, clear: true)
                    } else if progressRatio > 0.01 {
                        Text("\(Int(progressRatio * 100))%")
                            .font(.caption2.bold().monospacedDigit())
                            .foregroundColor(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .adaptiveGlassCapsule(tint: .accentColor.opacity(0.65), interactive: false, clear: true)
                    }
                    Spacer()
                    let ext = object.fileExtension.uppercased()
                    if !ext.isEmpty {
                        Text(ext)
                            .font(.caption2.bold())
                            .foregroundColor(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .adaptiveGlassCapsule(tint: .black.opacity(0.35), interactive: false, clear: true)
                    }
                }
                .padding(.horizontal, 8)
                .padding(.bottom, progressRatio > 0.01 ? 9 : 7)
            }

            // Sleek bottom watch progress track
            if progressRatio > 0.01 {
                VStack {
                    Spacer()
                    GeometryReader { geo in
                        ZStack(alignment: .leading) {
                            Capsule()
                                .fill(.white.opacity(0.28))
                            Capsule()
                                .fill(
                                    LinearGradient(
                                        colors: [Color(red: 0.25, green: 0.65, blue: 1.0), Color(red: 0.14, green: 0.86, blue: 0.86)],
                                        startPoint: .leading,
                                        endPoint: .trailing
                                    )
                                )
                                .frame(width: geo.size.width * min(1, max(0, progressRatio)))
                        }
                    }
                    .frame(height: 3.5)
                    .padding(.horizontal, 8)
                    .padding(.bottom, 3)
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
            autoExtractVideoCover: appState.autoExtractVideoCover,
            videoThumbFraction: appState.videoThumbFraction
        )
        guard !Task.isCancelled else { return }
        if let loaded {
            image = loaded
        }
    }
}
