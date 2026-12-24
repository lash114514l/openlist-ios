import SwiftUI
import UIKit
import MapKit

struct ImageGalleryView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase

    let server: ServerConfig
    let directoryPath: String
    let images: [OpenListObject]
    let startIndex: Int

    private struct VerticalDismissDragState {
        var isActive: Bool = false
        var offsetY: CGFloat = 0
    }

    @State private var currentIndex: Int = 0
    @State private var showHUD: Bool = true
    @State private var showFilmstrip: Bool = true
    @State private var showInfoSheet: Bool = false
    @State private var shareImage: UIImage?
    @State private var shareURL: URL?
    @State private var showShareSheet: Bool = false
    @State private var toastMessage: String?
    @State private var currentImageCache: [String: UIImage] = [:]
    @State private var exifCache: [String: PhotoEXIFInfo] = [:]
    @StateObject private var photoSaver = PhotoSaver()
    @State private var isSlideshowPlaying: Bool = false
    @State private var slideshowTask: Task<Void, Never>?
    @State private var prefetchTasks: [String: Task<Void, Never>] = [:]
    @State private var currentPageZoomed: Bool = false
    @GestureState private var verticalDismissDrag = VerticalDismissDragState()

    init(server: ServerConfig, directoryPath: String, images: [OpenListObject], startIndex: Int) {
        self.server = server
        self.directoryPath = directoryPath
        self.images = images
        self.startIndex = startIndex
        _currentIndex = State(initialValue: max(0, min(startIndex, max(0, images.count - 1))))
    }

    private var currentObject: OpenListObject? {
        guard images.indices.contains(currentIndex) else { return nil }
        return images[currentIndex]
    }

    private var currentPath: String {
        guard let obj = currentObject else { return directoryPath }
        return PathUtils.join(directory: directoryPath, name: obj.wireName)
    }

    private var isCurrentCrypt: Bool {
        isCryptPath(currentPath)
    }

    private func isCryptPath(_ path: String) -> Bool {
        appState.cryptContext(for: server, path: path) != nil
    }

    private var dragOffsetY: CGFloat {
        currentPageZoomed ? 0 : verticalDismissDrag.offsetY
    }

    private var dismissProgress: CGFloat {
        min(1.0, max(0.0, abs(dragOffsetY) / 260.0))
    }

    var body: some View {
        ZStack {
            Color.black
                .opacity(Double(1.0 - dismissProgress * 0.65))
                .animation(verticalDismissDrag.isActive ? nil : .spring(response: 0.28, dampingFraction: 0.82), value: dragOffsetY)
                .ignoresSafeArea()

            TabView(selection: $currentIndex) {
                ForEach(Array(images.enumerated()), id: \.offset) { index, item in
                    let itemPath = PathUtils.join(directory: directoryPath, name: item.wireName)
                    GalleryImagePage(
                        server: server,
                        path: itemPath,
                        object: item,
                        prefetchedImage: currentImageCache[itemPath],
                        onSingleTap: {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                showHUD.toggle()
                            }
                        },
                        onImageLoaded: { img, exif in
                            if shouldCacheInMemory(img) {
                                currentImageCache[itemPath] = img
                            }
                            if let exif {
                                exifCache[itemPath] = exif
                            }
                        },
                        onZoomChanged: { zoomed in
                            if index == currentIndex {
                                currentPageZoomed = zoomed
                            }
                        }
                    )
                    .tag(index)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .offset(y: dragOffsetY)
            .scaleEffect(1.0 - dismissProgress * 0.14)
            .animation(verticalDismissDrag.isActive ? nil : .spring(response: 0.28, dampingFraction: 0.82), value: dragOffsetY)
            .ignoresSafeArea()
            .simultaneousGesture(
                DragGesture(minimumDistance: 24)
                    .updating($verticalDismissDrag) { value, state, _ in
                        guard !currentPageZoomed else { return }
                        let dy = value.translation.height
                        let dx = abs(value.translation.width)
                        if !state.isActive {
                            guard dy > 16 && dy > dx * 1.4 else { return }
                            state.isActive = true
                        }
                        state.offsetY = max(0, dy)
                    }
                    .onEnded { value in
                        guard !currentPageZoomed else { return }
                        let dy = value.translation.height
                        let dx = abs(value.translation.width)
                        guard dy > 60 && dy > dx * 1.2 else { return }
                        if dy > 120 || value.predictedEndTranslation.height > 260 {
                            stopSlideshow()
                            cancelPrefetchTasks()
                            dismiss()
                        }
                    }
            )

            if showHUD && dragOffsetY < 10 {
                VStack(spacing: 0) {
                    topBar
                    Spacer()
                    VStack(spacing: 10) {
                        if showFilmstrip && images.count > 1 {
                            filmstripBar
                        }
                        bottomBar
                    }
                }
                .transition(.opacity)
            }

            if let toastMessage {
                VStack {
                    Spacer()
                    Text(toastMessage)
                        .font(.subheadline.weight(.medium))
                        .foregroundColor(.white)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 10)
                        .adaptiveGlassCapsule(tint: .black.opacity(0.35), clear: true)
                        .padding(.bottom, showFilmstrip && images.count > 1 ? 156 : 96)
                }
                .transition(.opacity.combined(with: .scale(scale: 0.94)))
            }
        }
        .preferredColorScheme(.dark)
        .statusBarHidden(!showHUD)
        .onAppear {
            let isCrypt = isCryptPath(currentPath) || isCryptPath(directoryPath)
            let loggedDir = isCrypt ? "<crypt-redacted>" : directoryPath
            let loggedName = isCrypt ? "<crypt-redacted>" : (currentObject?.name ?? "nil")
            AppLogger.shared.info("Gallery", "ImageGalleryView appear dir=\(loggedDir) count=\(images.count) startIndex=\(startIndex) name=\(loggedName)")
            recordCurrentImage()
            prefetchAdjacentImages()
        }
        .onDisappear {
            stopSlideshow()
            cancelPrefetchTasks()
        }
        .onChange(of: scenePhase) { _, newPhase in
            if newPhase == .background && isSlideshowPlaying {
                stopSlideshow()
            }
        }
        .onChange(of: currentIndex) { _, _ in
            currentPageZoomed = false
            pruneMemoryCaches()
            recordCurrentImage()
            prefetchAdjacentImages()
        }
        .sheet(isPresented: $showInfoSheet) {
            if let obj = currentObject {
                imageInfoSheet(
                    object: obj,
                    path: currentPath,
                    loadedImage: currentImageCache[currentPath],
                    exif: exifCache[currentPath]
                )
                .presentationDetents([.medium, .large])
            }
        }
        .sheet(isPresented: $showShareSheet) {
            let items: [Any] = {
                if let shareImage { return [shareImage] }
                if let shareURL { return [shareURL] }
                return []
            }()
            ActivityShareSheet(items: items)
        }
    }

    private var topBar: some View {
        AdaptiveGlassContainer(spacing: 10) {
            HStack(spacing: 10) {
                Button {
                    stopSlideshow()
                    dismiss()
                } label: {
                    Image(systemName: "xmark")
                        .font(.headline)
                        .foregroundColor(.white)
                        .frame(width: 40, height: 40)
                        .adaptiveGlassCircle(tint: .black.opacity(0.24), interactive: true, clear: true)
                }
                .buttonStyle(.plain)

                VStack(alignment: .leading, spacing: 1) {
                    Text(currentObject?.name ?? "")
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.white)
                        .lineLimit(1)
                    Text("\(currentIndex + 1) / \(images.count)")
                        .font(.caption2.monospacedDigit())
                        .foregroundColor(.white.opacity(0.82))
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 7)
                .adaptiveGlassCapsule(tint: .black.opacity(0.24), clear: true)

                Spacer(minLength: 4)

                HStack(spacing: 2) {
                    Button {
                        guard let obj = currentObject else { return }
                        let added = appState.toggleFavorite(server: server, path: currentPath, object: obj)
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        showToast(added ? "已加入收藏" : "已取消收藏")
                    } label: {
                        let fav = currentObject.map { appState.isFavorite(serverID: server.id, path: currentPath, isFolder: $0.isFolder) } ?? false
                        Image(systemName: fav ? "star.fill" : "star")
                            .font(.body.weight(.medium))
                            .foregroundColor(fav ? .yellow : .white)
                            .frame(width: 36, height: 38)
                    }

                    Button {
                        showInfoSheet = true
                    } label: {
                        Image(systemName: "info.circle")
                            .font(.body.weight(.medium))
                            .foregroundColor(.white)
                            .frame(width: 36, height: 38)
                    }

                    Button {
                        saveCurrentImageToPhotos()
                    } label: {
                        Image(systemName: "square.and.arrow.down")
                            .font(.body.weight(.medium))
                            .foregroundColor(.white)
                            .frame(width: 36, height: 38)
                    }

                    Button {
                        shareCurrentImage()
                    } label: {
                        Image(systemName: "square.and.arrow.up")
                            .font(.body.weight(.medium))
                            .foregroundColor(.white)
                            .frame(width: 36, height: 38)
                    }
                }
                .padding(.horizontal, 4)
                .adaptiveGlassCapsule(tint: .black.opacity(0.24), interactive: true, clear: true)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
        }
    }

    private var filmstripBar: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 6) {
                    ForEach(Array(images.enumerated()), id: \.offset) { idx, item in
                        let p = PathUtils.join(directory: directoryPath, name: item.wireName)
                        let active = (idx == currentIndex)
                        Button {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                currentIndex = idx
                            }
                            UISelectionFeedbackGenerator().selectionChanged()
                        } label: {
                            FileThumbnailView(
                                server: server,
                                path: p,
                                object: item,
                                cornerRadius: 6,
                                contentMode: .fill,
                                showBadges: false
                            )
                            .frame(width: active ? 46 : 36, height: 42)
                            .overlay(
                                RoundedRectangle(cornerRadius: 6, style: .continuous)
                                    .strokeBorder(active ? Color.cyan : Color.white.opacity(0.22), lineWidth: active ? 2 : 0.5)
                            )
                            .opacity(active ? 1.0 : 0.65)
                        }
                        .buttonStyle(.plain)
                        .id(idx)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
            }
            .adaptiveGlassRect(cornerRadius: 16, tint: .black.opacity(0.24), clear: true)
            .padding(.horizontal, 14)
            .onAppear {
                proxy.scrollTo(currentIndex, anchor: .center)
            }
            .onChange(of: currentIndex) { _, newIdx in
                withAnimation(.easeInOut(duration: 0.22)) {
                    proxy.scrollTo(newIdx, anchor: .center)
                }
            }
        }
    }

    private var bottomBar: some View {
        AdaptiveGlassContainer(spacing: 12) {
            HStack(spacing: 12) {
                Button {
                    withAnimation {
                        currentIndex = max(0, currentIndex - 1)
                    }
                } label: {
                    Image(systemName: "chevron.left")
                        .font(.headline)
                        .foregroundColor(.white.opacity(currentIndex > 0 ? 1 : 0.35))
                        .frame(width: 44, height: 44)
                        .adaptiveGlassCircle(tint: .black.opacity(0.24), interactive: true, clear: true)
                }
                .buttonStyle(.plain)
                .disabled(currentIndex <= 0)

                Spacer()

                if let obj = currentObject {
                    HStack(spacing: 12) {
                        if images.count > 1 {
                            Button {
                                toggleSlideshow()
                            } label: {
                                Image(systemName: isSlideshowPlaying ? "pause.fill" : "play.fill")
                                    .font(.caption.bold())
                                    .foregroundColor(isSlideshowPlaying ? .cyan : .white)
                                    .frame(width: 28, height: 28)
                            }
                            Button {
                                withAnimation(.easeInOut(duration: 0.2)) {
                                    showFilmstrip.toggle()
                                }
                            } label: {
                                Image(systemName: "rectangle.grid.1x2")
                                    .font(.caption.bold())
                                    .foregroundColor(showFilmstrip ? .cyan : .white.opacity(0.8))
                                    .frame(width: 28, height: 28)
                            }
                        }

                        VStack(spacing: 2) {
                            Text(Formatters.byteCount(obj.size))
                                .font(.caption.weight(.semibold).monospacedDigit())
                                .foregroundColor(.white)
                            if let exif = exifCache[currentPath], let w = exif.pixelWidth, let h = exif.pixelHeight {
                                Text("\(w) × \(h)")
                                    .font(.caption2.monospacedDigit())
                                    .foregroundColor(.white.opacity(0.8))
                            } else if let img = currentImageCache[currentPath] {
                                let w = Int(img.size.width * img.scale)
                                let h = Int(img.size.height * img.scale)
                                Text("\(w) × \(h)")
                                    .font(.caption2.monospacedDigit())
                                    .foregroundColor(.white.opacity(0.8))
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .adaptiveGlassCapsule(tint: .black.opacity(0.24), interactive: true, clear: true)
                }

                Spacer()

                Button {
                    withAnimation {
                        currentIndex = min(images.count - 1, currentIndex + 1)
                    }
                } label: {
                    Image(systemName: "chevron.right")
                        .font(.headline)
                        .foregroundColor(.white.opacity(currentIndex < images.count - 1 ? 1 : 0.35))
                        .frame(width: 44, height: 44)
                        .adaptiveGlassCircle(tint: .black.opacity(0.24), interactive: true, clear: true)
                }
                .buttonStyle(.plain)
                .disabled(currentIndex >= images.count - 1)
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 12)
        }
    }

    private func imageInfoSheet(
        object: OpenListObject,
        path: String,
        loadedImage: UIImage?,
        exif: PhotoEXIFInfo?
    ) -> some View {
        NavigationStack {
            List {
                Section("文件信息") {
                    infoRow("文件名", object.name)
                    infoRow("路径", path)
                    infoRow("大小", Formatters.byteCount(object.size))
                    if let w = exif?.pixelWidth, let h = exif?.pixelHeight {
                        infoRow("分辨率", "\(w) × \(h) px")
                    } else if let loadedImage {
                        let w = Int(loadedImage.size.width * loadedImage.scale)
                        let h = Int(loadedImage.size.height * loadedImage.scale)
                        infoRow("分辨率", "\(w) × \(h) px")
                    }
                    if let cm = exif?.colorModel {
                        infoRow("色彩空间", cm)
                    }
                    infoRow("修改时间", Formatters.date(object.modified))
                }

                if let exif, exif.hasCameraDetails || exif.dateTimeOriginal != nil {
                    Section("拍摄参数（EXIF）") {
                        if let cam = exif.cameraModel { infoRow("相机", cam) }
                        if let lens = exif.lensModel { infoRow("镜头", lens) }
                        let params = [exif.focalLength, exif.aperture, exif.shutterSpeed, exif.iso].compactMap { $0 }
                        if !params.isEmpty {
                            infoRow("参数", params.joined(separator: " · "))
                        }
                        if let dt = exif.dateTimeOriginal { infoRow("拍摄时间", dt) }
                    }
                }

                if let coord = exif?.coordinate {
                    Section("拍摄位置") {
                        let region = MKCoordinateRegion(
                            center: coord,
                            span: MKCoordinateSpan(latitudeDelta: 0.015, longitudeDelta: 0.015)
                        )
                        Map(initialPosition: .region(region)) {
                            Marker("", coordinate: coord)
                                .tint(.cyan)
                        }
                        .frame(height: 170)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        infoRow("经纬度", String(format: "%.5f, %.5f", coord.latitude, coord.longitude))
                    }
                }

                if !isCryptPath(path) {
                    Section {
                        Button {
                            Task {
                                guard !isCryptPath(path), let base = server.baseURL else { return }
                                var direct: URL?
                                if let api = appState.api(for: server),
                                   let res = try? await api.getFile(
                                    path: path,
                                    password: appState.folderPassword(serverID: server.id, path: directoryPath)
                                   ),
                                   !res.rawURL.isEmpty {
                                    direct = PathUtils.resolveMediaURL(res.rawURL, serverBase: base)
                                }
                                if direct == nil {
                                    direct = PathUtils.directDownloadURL(base: base, path: path, sign: object.sign.isEmpty ? nil : object.sign)
                                }
                                if let direct {
                                    let hadPassword = PathUtils.containsArchivePassword(direct)
                                    let safeURL = PathUtils.sanitizedShareURL(direct)
                                    UIPasteboard.general.string = safeURL.absoluteString
                                    showToast(hadPassword ? "已复制图片直链（已移除密码参数）" : "已复制图片直链")
                                }
                            }
                        } label: {
                            Label("复制图片直链", systemImage: "doc.on.doc")
                        }
                    }
                }
            }
            .navigationTitle("图片信息")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { showInfoSheet = false }
                }
            }
        }
    }

    private func infoRow(_ label: String, _ value: String) -> some View {
        HStack {
            Text(label)
                .foregroundColor(.secondary)
            Spacer()
            Text(value)
                .multilineTextAlignment(.trailing)
                .textSelection(.enabled)
        }
        .font(.subheadline)
    }

    private func recordCurrentImage() {
        guard let obj = currentObject else { return }
        appState.recordHistory(server: server, path: currentPath, object: obj)
    }

    private func shouldCacheInMemory(_ image: UIImage) -> Bool {
        (image.images?.count ?? 0) <= 1
    }

    private func pruneMemoryCaches() {
        guard !images.isEmpty else {
            currentImageCache.removeAll()
            exifCache.removeAll()
            return
        }
        let keepIndices = (max(0, currentIndex - 1)...min(images.count - 1, currentIndex + 1))
        var keepPaths = Set<String>()
        for idx in keepIndices where images.indices.contains(idx) {
            keepPaths.insert(PathUtils.join(directory: directoryPath, name: images[idx].wireName))
        }
        currentImageCache = currentImageCache.filter { keepPaths.contains($0.key) }
        exifCache = exifCache.filter { keepPaths.contains($0.key) }
    }

    private func prefetchAdjacentImages() {
        guard let base = server.baseURL else { return }
        let token = appState.token(for: server)
        let pwd = appState.folderPassword(serverID: server.id, path: directoryPath)
        let neighbors = [currentIndex - 1, currentIndex + 1].filter { images.indices.contains($0) }
        let keepPaths = Set(neighbors.map { PathUtils.join(directory: directoryPath, name: images[$0].wireName) })
        for (existingPath, task) in prefetchTasks where !keepPaths.contains(existingPath) {
            task.cancel()
            prefetchTasks.removeValue(forKey: existingPath)
        }
        for idx in neighbors {
            let item = images[idx]
            let p = PathUtils.join(directory: directoryPath, name: item.wireName)
            guard currentImageCache[p] == nil, prefetchTasks[p] == nil else { continue }
            let cryptCtx = appState.cryptContext(for: server, path: p)
            prefetchTasks[p] = Task(priority: .utility) {
                let payload = await ThumbnailLoader.shared.fetchFullImagePayload(
                    serverBase: base,
                    token: token,
                    path: p,
                    folderPassword: pwd,
                    sign: item.sign,
                    cryptContext: cryptCtx
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    prefetchTasks.removeValue(forKey: p)
                    if let payload {
                        if shouldCacheInMemory(payload.image) {
                            currentImageCache[p] = payload.image
                        }
                        exifCache[p] = payload.exif
                    }
                }
            }
        }
    }

    private func cancelPrefetchTasks() {
        for task in prefetchTasks.values {
            task.cancel()
        }
        prefetchTasks.removeAll()
    }

    private func toggleSlideshow() {
        if isSlideshowPlaying {
            stopSlideshow()
            showToast("已暂停幻灯片")
        } else {
            guard images.count > 1 else { return }
            isSlideshowPlaying = true
            UIApplication.shared.isIdleTimerDisabled = true
            showToast("已开始幻灯片（每 \(Int(appState.slideshowIntervalSeconds)) 秒）")
            slideshowTask = Task {
                while !Task.isCancelled {
                    let nanos = UInt64(max(2.0, appState.slideshowIntervalSeconds) * 1_000_000_000)
                    try? await Task.sleep(nanoseconds: nanos)
                    guard !Task.isCancelled else { break }
                    await MainActor.run {
                        withAnimation(.easeInOut(duration: 0.35)) {
                            currentIndex = (currentIndex + 1) % images.count
                        }
                    }
                }
            }
        }
    }

    private func stopSlideshow() {
        let wasPlaying = isSlideshowPlaying
        slideshowTask?.cancel()
        slideshowTask = nil
        isSlideshowPlaying = false
        if wasPlaying {
            UIApplication.shared.isIdleTimerDisabled = false
        }
    }

    private func saveCurrentImageToPhotos() {
        guard let image = currentImageCache[currentPath] else {
            showToast("图片尚未加载完成")
            return
        }
        photoSaver.save(image) { error in
            if let error {
                UINotificationFeedbackGenerator().notificationOccurred(.error)
                showToast("保存失败：\(error.localizedDescription)")
            } else {
                UINotificationFeedbackGenerator().notificationOccurred(.success)
                showToast("已保存到相册")
            }
        }
    }

    private func shareCurrentImage() {
        if let image = currentImageCache[currentPath] {
            shareImage = image
            shareURL = nil
            showShareSheet = true
            return
        }
        if isCurrentCrypt {
            showToast("加密图片尚未解密完成，请稍后再试")
            return
        }
        guard let base = server.baseURL, let obj = currentObject else { return }
        shareImage = nil
        if let rawURL = PathUtils.directDownloadURL(base: base, path: currentPath, sign: obj.sign.isEmpty ? nil : obj.sign) {
            shareURL = PathUtils.sanitizedShareURL(rawURL)
            showShareSheet = true
        }
    }

    private func showToast(_ text: String) {
        withAnimation {
            toastMessage = text
        }
        Task {
            try? await Task.sleep(nanoseconds: 2_200_000_000)
            withAnimation {
                if toastMessage == text {
                    toastMessage = nil
                }
            }
        }
    }
}

private struct GalleryImagePage: View {
    @EnvironmentObject private var appState: AppState

    let server: ServerConfig
    let path: String
    let object: OpenListObject
    let prefetchedImage: UIImage?
    let onSingleTap: () -> Void
    let onImageLoaded: (UIImage, PhotoEXIFInfo?) -> Void
    var onZoomChanged: ((Bool) -> Void)? = nil

    @State private var fullImage: UIImage?
    @State private var previewImage: UIImage?
    @State private var isLoading: Bool = true
    @State private var failed: Bool = false

    var body: some View {
        ZStack {
            if let displayed = fullImage ?? prefetchedImage ?? previewImage {
                ZoomableImageView(
                    image: displayed,
                    imageIdentity: path,
                    onSingleTap: onSingleTap,
                    onZoomChanged: onZoomChanged
                )
                .ignoresSafeArea()
            } else if failed {
                VStack(spacing: 12) {
                    Image(systemName: "exclamationmark.triangle")
                        .font(.system(size: 40))
                        .foregroundColor(.white.opacity(0.6))
                    Text("图片加载失败")
                        .foregroundColor(.white.opacity(0.8))
                    Button("重试") {
                        Task { await loadFull() }
                    }
                    .adaptiveGlassButton(prominent: false)
                }
            } else {
                ProgressView()
                    .tint(.white)
            }

            if isLoading && fullImage == nil && previewImage != nil {
                VStack {
                    Spacer()
                    ProgressView()
                        .tint(.white)
                        .padding(10)
                        .adaptiveGlassCircle(tint: .black.opacity(0.3), clear: true)
                        .padding(.bottom, 120)
                }
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            if fullImage == nil && previewImage == nil {
                onSingleTap()
            }
        }
        .onDisappear {
            fullImage = nil
        }
        .task(id: path) {
            if let prefetchedImage {
                fullImage = prefetchedImage
                isLoading = false
                failed = false
                return
            }
            previewImage = ThumbnailLoader.shared.memoryCachedImage(serverID: server.id, path: path, object: object)
            if previewImage == nil {
                let diskPreview = await Task.detached(priority: .utility) { [serverID = server.id, path, object] in
                    ThumbnailLoader.shared.cachedImage(serverID: serverID, path: path, object: object)
                }.value
                if !Task.isCancelled {
                    previewImage = diskPreview
                }
            }
            await loadFull()
        }
    }

    private func loadFull() async {
        guard let base = server.baseURL else {
            failed = true
            isLoading = false
            return
        }
        isLoading = true
        failed = false
        let cryptContext = appState.cryptContext(for: server, path: path)
        let payload = await ThumbnailLoader.shared.fetchFullImagePayload(
            serverBase: base,
            token: appState.token(for: server),
            path: path,
            folderPassword: appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: path)),
            sign: object.sign,
            cryptContext: cryptContext
        )
        guard !Task.isCancelled else { return }
        isLoading = false
        if let payload {
            fullImage = payload.image
            onImageLoaded(payload.image, payload.exif)
        } else if previewImage == nil {
            failed = true
            let loggedPath = cryptContext != nil ? "<crypt-redacted>" : path
            AppLogger.shared.warn("Gallery", "Full image load failed path=\(loggedPath)")
        }
    }
}

final class ImageHostScrollView: UIScrollView {
    let imageView = UIImageView()
    private var lastBoundsSize: CGSize = .zero

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        showsVerticalScrollIndicator = false
        showsHorizontalScrollIndicator = false
        bouncesZoom = true
        alwaysBounceVertical = false
        alwaysBounceHorizontal = false
        minimumZoomScale = 1.0
        maximumZoomScale = 5.0
        contentInsetAdjustmentBehavior = .never

        imageView.contentMode = .scaleAspectFit
        imageView.isUserInteractionEnabled = true
        addSubview(imageView)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0, bounds.height > 0 else { return }
        let sizeChanged = abs(bounds.width - lastBoundsSize.width) > 0.5 || abs(bounds.height - lastBoundsSize.height) > 0.5
        if sizeChanged {
            lastBoundsSize = bounds.size
            updateImageLayout(resetZoom: true)
        } else if zoomScale <= minimumZoomScale + 0.01 {
            updateImageLayout(resetZoom: false)
        } else {
            centerImageView()
        }
    }

    func updateImageLayout(resetZoom: Bool) {
        guard bounds.width > 0, bounds.height > 0 else { return }
        if resetZoom && zoomScale != minimumZoomScale {
            zoomScale = minimumZoomScale
            isScrollEnabled = false
        }
        let fittedSize = fittedImageSize(for: bounds.size)
        if zoomScale <= minimumZoomScale + 0.01 {
            imageView.transform = .identity
            imageView.frame = CGRect(origin: .zero, size: fittedSize)
            contentSize = fittedSize
            isScrollEnabled = false
            centerImageView()
            contentOffset = CGPoint(x: -contentInset.left, y: -contentInset.top)
        } else {
            centerImageView()
        }
    }

    func centerImageView() {
        let horizontalInset = max(0, (bounds.width - imageView.frame.width) * 0.5)
        let verticalInset = max(0, (bounds.height - imageView.frame.height) * 0.5)
        let newInset = UIEdgeInsets(
            top: verticalInset,
            left: horizontalInset,
            bottom: verticalInset,
            right: horizontalInset
        )
        if contentInset != newInset {
            contentInset = newInset
        }
    }

    private func fittedImageSize(for containerSize: CGSize) -> CGSize {
        guard let img = imageView.image, img.size.width > 0, img.size.height > 0 else {
            return containerSize
        }
        let imageAspect = img.size.width / img.size.height
        let containerAspect = containerSize.width / containerSize.height
        if imageAspect > containerAspect {
            let width = containerSize.width
            return CGSize(width: width, height: width / imageAspect)
        } else {
            let height = containerSize.height
            return CGSize(width: height * imageAspect, height: height)
        }
    }
}

struct ZoomableImageView: UIViewRepresentable {
    let image: UIImage
    var imageIdentity: String = ""
    let onSingleTap: () -> Void
    var onZoomChanged: ((Bool) -> Void)? = nil

    func makeCoordinator() -> Coordinator {
        Coordinator(
            currentImageIdentity: imageIdentity,
            onSingleTap: onSingleTap,
            onZoomChanged: onZoomChanged
        )
    }

    func makeUIView(context: Context) -> ImageHostScrollView {
        let scrollView = ImageHostScrollView()
        scrollView.delegate = context.coordinator
        scrollView.imageView.image = image
        context.coordinator.currentImageIdentity = imageIdentity

        let doubleTap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        scrollView.addGestureRecognizer(doubleTap)

        let singleTap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.handleSingleTap))
        singleTap.numberOfTapsRequired = 1
        singleTap.require(toFail: doubleTap)
        scrollView.addGestureRecognizer(singleTap)

        return scrollView
    }

    func updateUIView(_ scrollView: ImageHostScrollView, context: Context) {
        context.coordinator.onSingleTap = onSingleTap
        context.coordinator.onZoomChanged = onZoomChanged
        let imageChanged = scrollView.imageView.image !== image
        let identityChanged = !imageIdentity.isEmpty && context.coordinator.currentImageIdentity != imageIdentity
        let shouldResetZoom = identityChanged || (imageIdentity.isEmpty && imageChanged)
        if imageChanged {
            scrollView.imageView.image = image
            if shouldResetZoom {
                scrollView.setZoomScale(scrollView.minimumZoomScale, animated: false)
                scrollView.isScrollEnabled = false
                scrollView.updateImageLayout(resetZoom: true)
                let callback = context.coordinator.onZoomChanged
                DispatchQueue.main.async {
                    callback?(false)
                }
            } else if scrollView.zoomScale <= scrollView.minimumZoomScale + 0.01 {
                scrollView.updateImageLayout(resetZoom: false)
            }
        }
        if !imageIdentity.isEmpty {
            context.coordinator.currentImageIdentity = imageIdentity
        }
    }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        var currentImageIdentity: String
        var onSingleTap: () -> Void
        var onZoomChanged: ((Bool) -> Void)?

        init(currentImageIdentity: String, onSingleTap: @escaping () -> Void, onZoomChanged: ((Bool) -> Void)?) {
            self.currentImageIdentity = currentImageIdentity
            self.onSingleTap = onSingleTap
            self.onZoomChanged = onZoomChanged
        }

        func viewForZooming(in scrollView: UIScrollView) -> UIView? {
            (scrollView as? ImageHostScrollView)?.imageView
        }

        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            let zoomed = scrollView.zoomScale > scrollView.minimumZoomScale + 0.01
            scrollView.isScrollEnabled = zoomed
            (scrollView as? ImageHostScrollView)?.centerImageView()
            let callback = onZoomChanged
            DispatchQueue.main.async {
                callback?(zoomed)
            }
        }

        @objc func handleSingleTap() {
            onSingleTap()
        }

        @objc func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
            guard let scrollView = gesture.view as? ImageHostScrollView else { return }
            if scrollView.zoomScale > scrollView.minimumZoomScale + 0.01 {
                scrollView.setZoomScale(scrollView.minimumZoomScale, animated: true)
            } else {
                let imgBounds = scrollView.imageView.bounds
                guard imgBounds.width > 0, imgBounds.height > 0 else { return }
                let rawPoint = gesture.location(in: scrollView.imageView)
                let point = CGPoint(
                    x: min(max(0, rawPoint.x), imgBounds.width),
                    y: min(max(0, rawPoint.y), imgBounds.height)
                )
                let scale: CGFloat = min(scrollView.maximumZoomScale, 2.6)
                let zoomWidth = min(imgBounds.width, scrollView.bounds.width / scale)
                let zoomHeight = min(imgBounds.height, scrollView.bounds.height / scale)
                let maxOriginX = max(0, imgBounds.width - zoomWidth)
                let maxOriginY = max(0, imgBounds.height - zoomHeight)
                let origin = CGPoint(
                    x: min(max(0, point.x - zoomWidth * 0.5), maxOriginX),
                    y: min(max(0, point.y - zoomHeight * 0.5), maxOriginY)
                )
                scrollView.zoom(to: CGRect(origin: origin, size: CGSize(width: zoomWidth, height: zoomHeight)), animated: true)
            }
        }
    }
}

private final class PhotoSaveContext {
    let completion: (Error?) -> Void
    init(completion: @escaping (Error?) -> Void) {
        self.completion = completion
    }
}

private final class PhotoSaver: NSObject, ObservableObject {
    func save(_ image: UIImage, completion: @escaping (Error?) -> Void) {
        let context = Unmanaged.passRetained(PhotoSaveContext(completion: completion)).toOpaque()
        UIImageWriteToSavedPhotosAlbum(
            image,
            self,
            #selector(saveCompleted(_:didFinishSavingWithError:contextInfo:)),
            context
        )
    }

    @objc private func saveCompleted(_ image: UIImage, didFinishSavingWithError error: Error?, contextInfo: UnsafeMutableRawPointer) {
        let context = Unmanaged<PhotoSaveContext>.fromOpaque(contextInfo).takeRetainedValue()
        DispatchQueue.main.async {
            context.completion(error)
        }
    }
}

struct ActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
