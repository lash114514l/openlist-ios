import SwiftUI
import PDFKit

struct FileFormatIconBadge: View {
    let object: OpenListObject
    var size: CGFloat = 36

    private var style: (icon: String, color: Color) {
        if object.isFolder { return ("folder.fill", .accentColor) }
        if object.isVideo { return ("play.rectangle.fill", .blue) }
        if object.isImage { return ("photo.fill", .teal) }
        if object.isAudio { return ("music.note", .purple) }
        if object.isSubtitle { return ("captions.bubble.fill", .orange) }
        let ext = object.fileExtension
        switch object.category {
        case .pdf:
            return ("doc.richtext.fill", .red)
        case .office:
            if ["xls", "xlsx", "ods", "csv", "tsv", "numbers"].contains(ext) {
                return ("tablecells.fill", .green)
            }
            if ["ppt", "pptx", "odp", "key"].contains(ext) {
                return ("play.rectangle.on.rectangle.fill", .orange)
            }
            if ["usdz", "reality"].contains(ext) {
                return ("cube.fill", .purple)
            }
            return ("doc.text.fill", .blue)
        case .code:
            return ("chevron.left.forwardslash.chevron.right", .indigo)
        case .text:
            return (object.isMarkdown ? "text.book.closed.fill" : "doc.plaintext.fill", .teal)
        case .web:
            return ("globe", .cyan)
        case .archive:
            return ("archivebox.fill", .orange)
        default:
            if ext == "epub" || ext == "mobi" {
                return ("book.fill", .brown)
            }
            return ("doc.fill", .secondary)
        }
    }

    var body: some View {
        let info = style
        Image(systemName: info.icon)
            .font(.system(size: size * 0.44, weight: .semibold))
            .foregroundColor(info.color)
            .frame(width: size, height: size)
            .background(info.color.opacity(0.16))
            .clipShape(RoundedRectangle(cornerRadius: size * 0.24, style: .continuous))
    }
}

struct FileThumbnailView: View {
    @EnvironmentObject private var appState: AppState

    let server: ServerConfig
    let path: String
    let object: OpenListObject
    let cornerRadius: CGFloat
    var contentMode: ContentMode = .fill
    var showBadges: Bool = true
    var progressRatio: Double = 0
    var siblingCoverPath: String? = nil
    var siblingCoverObject: OpenListObject? = nil
    var isCompactTile: Bool = false

    @State private var image: UIImage?
    @State private var isLoading: Bool = false

    private var variant: String {
        ThumbnailLoader.thumbnailVariant(
            for: object,
            hasSiblingCover: siblingCoverPath != nil && siblingCoverObject != nil,
            videoThumbFraction: appState.videoThumbFraction
        )
    }

    private var taskKey: String {
        "\(server.id.uuidString)|\(path)|\(object.thumb)|\(object.size)|\(siblingCoverPath ?? "")|\(appState.autoExtractVideoCover)|\(appState.videoThumbFraction)|\(appState.thumbRefreshVersion)"
    }

    var body: some View {
        // Use a layout-neutral Color.clear host so .aspectRatio(.fill) inside the overlay
        // never expands the card/row frame or pushes corner badges outside visible bounds.
        Color.clear
            .overlay(placeholderView)
            .overlay {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .aspectRatio(contentMode: contentMode)
                }
            }
            .clipped()
            .overlay {
                if showBadges && object.isVideo {
                    videoOverlay
                } else if showBadges && !isCompactTile && !object.isFolder && !object.isImage && image == nil {
                    formatCornerPill
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .contentShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .onAppear {
                if image == nil {
                    image = ThumbnailLoader.shared.memoryCachedImage(
                        serverID: server.id,
                        path: path,
                        object: object,
                        variant: variant
                    )
                }
            }
            .task(id: taskKey) {
                await loadIfNeeded()
            }
    }

    private var formatCornerPill: some View {
        let ext = object.fileExtension.uppercased()
        return VStack {
            Spacer()
            if !ext.isEmpty {
                HStack {
                    Spacer()
                    Text(ext)
                        .font(.caption2.bold())
                        .foregroundColor(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(accentColorForFormat.opacity(0.82))
                        .clipShape(Capsule())
                        .padding(7)
                }
            }
        }
    }

    private var accentColorForFormat: Color {
        let ext = object.fileExtension
        switch object.category {
        case .pdf: return .red
        case .office:
            if ["xls", "xlsx", "ods", "csv", "tsv", "numbers"].contains(ext) { return .green }
            if ["ppt", "pptx", "odp", "key"].contains(ext) { return .orange }
            if ["usdz", "reality"].contains(ext) { return .purple }
            return .blue
        case .code: return .indigo
        case .text: return object.isSubtitle ? .orange : .teal
        case .web: return .cyan
        case .archive: return .orange
        case .audio: return .purple
        default: return .gray
        }
    }

    private var symbolForFormat: String {
        let ext = object.fileExtension
        switch object.category {
        case .pdf: return "doc.richtext.fill"
        case .office:
            if ["xls", "xlsx", "ods", "csv", "tsv", "numbers"].contains(ext) { return "tablecells.fill" }
            if ["ppt", "pptx", "odp", "key"].contains(ext) { return "play.rectangle.on.rectangle.fill" }
            if ["usdz", "reality"].contains(ext) { return "cube.fill" }
            return "doc.text.fill"
        case .code: return "chevron.left.forwardslash.chevron.right"
        case .text:
            if object.isSubtitle { return "captions.bubble.fill" }
            return object.isMarkdown ? "text.book.closed.fill" : "doc.plaintext.fill"
        case .web: return "globe"
        case .archive: return "archivebox.fill"
        case .audio: return "music.note"
        default:
            if ext == "epub" || ext == "mobi" { return "book.fill" }
            return "doc.fill"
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
                Image(systemName: "folder.fill")
                    .font(.system(size: 38, weight: .medium))
                    .foregroundStyle(
                        LinearGradient(
                            colors: [Color(red: 0.22, green: 0.58, blue: 1.0), Color(red: 0.12, green: 0.76, blue: 0.85)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
            }
        } else if object.isVideo {
            ZStack {
                LinearGradient(
                    colors: [
                        Color(red: 0.09, green: 0.17, blue: 0.30),
                        Color(red: 0.05, green: 0.08, blue: 0.15)
                    ],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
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
        } else {
            let color = accentColorForFormat
            ZStack {
                LinearGradient(
                    colors: [color.opacity(0.20), color.opacity(0.08)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                Image(systemName: symbolForFormat)
                    .font(.system(size: 28, weight: .medium))
                    .foregroundColor(color)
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

            Image(systemName: "play.fill")
                .font(.system(size: isCompactTile ? 11 : 15, weight: .bold))
                .foregroundColor(.white)
                .offset(x: isCompactTile ? 1 : 1.5)
                .frame(width: isCompactTile ? 26 : 40, height: isCompactTile ? 26 : 40)
                .background(Color.black.opacity(0.42), in: Circle())
                .overlay(Circle().strokeBorder(Color.white.opacity(0.26), lineWidth: 0.6))

            VStack {
                Spacer()
                HStack(spacing: 6) {
                    if progressRatio >= 0.90 {
                        Label("已看", systemImage: "checkmark")
                            .font(.caption2.bold())
                            .foregroundColor(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(Color.green.opacity(0.82), in: Capsule())
                    } else if progressRatio > 0.01 {
                        Text("\(Int(progressRatio * 100))%")
                            .font(.caption2.bold().monospacedDigit())
                            .foregroundColor(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(Color.accentColor.opacity(0.84), in: Capsule())
                    }
                    Spacer()
                    let ext = object.fileExtension.uppercased()
                    if !isCompactTile && !ext.isEmpty {
                        Text(ext)
                            .font(.caption2.bold())
                            .foregroundColor(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(Color.black.opacity(0.54), in: Capsule())
                    }
                }
                .padding(.horizontal, 8)
                .padding(.bottom, progressRatio > 0.01 ? 9 : 7)
            }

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
        let currentVariant = variant
        image = ThumbnailLoader.shared.memoryCachedImage(
            serverID: server.id,
            path: path,
            object: object,
            variant: currentVariant
        )
        if image != nil { return }

        // Render cached PDF page 1 preview instantly if available locally
        if object.isPDF {
            let cacheKey = "\(server.id.uuidString)|\(path)|\(object.size)|\(Int(object.modified.timeIntervalSince1970))"
            let local = OfflineManager.shared.localURL(serverID: server.id, path: path)
                ?? PreviewFileCache.shared.cachedFileURL(key: cacheKey, originalFilename: object.name)
            if let local {
                let thumb = await Task.detached(priority: .utility) { () -> UIImage? in
                    guard let doc = PDFDocument(url: local), let page = doc.page(at: 0) else { return nil }
                    return page.thumbnail(of: CGSize(width: 320, height: 220), for: .mediaBox)
                }.value
                guard !Task.isCancelled else { return }
                if let thumb {
                    image = thumb
                    return
                }
            }
        }

        guard object.isImage || object.isVideo || !object.thumb.isEmpty else { return }
        let diskHit = await Task.detached(priority: .utility) { [serverID = server.id, path, object, currentVariant] in
            ThumbnailLoader.shared.cachedImage(serverID: serverID, path: path, object: object, variant: currentVariant)
        }.value
        guard !Task.isCancelled else { return }
        if let diskHit {
            image = diskHit
            return
        }
        guard let serverBase = server.baseURL else { return }

        isLoading = true
        defer { isLoading = false }

        let siblingPair: (path: String, object: OpenListObject)? = {
            guard let sp = siblingCoverPath, let so = siblingCoverObject else { return nil }
            return (sp, so)
        }()
        let loaded = await ThumbnailLoader.shared.loadThumbnail(
            serverID: server.id,
            serverBase: serverBase,
            token: appState.token(for: server),
            path: path,
            folderPassword: appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: path)),
            object: object,
            autoExtractVideoCover: appState.autoExtractVideoCover,
            videoThumbFraction: appState.videoThumbFraction,
            cryptContext: appState.cryptContext(for: server, path: path),
            siblingCover: siblingPair
        )
        guard !Task.isCancelled else { return }
        if let loaded {
            image = loaded
        }
    }
}
