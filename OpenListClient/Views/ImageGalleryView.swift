import SwiftUI
import UIKit

struct ImageGalleryView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let directoryPath: String
    let images: [OpenListObject]
    let startIndex: Int

    @State private var currentIndex: Int = 0
    @State private var showHUD: Bool = true
    @State private var showInfoSheet: Bool = false
    @State private var shareImage: UIImage?
    @State private var shareURL: URL?
    @State private var showShareSheet: Bool = false
    @State private var toastMessage: String?
    @State private var currentImageCache: [String: UIImage] = [:]
    @State private var photoSaver = PhotoSaver()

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
        return PathUtils.join(directory: directoryPath, name: obj.name)
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            TabView(selection: $currentIndex) {
                ForEach(Array(images.enumerated()), id: \.offset) { index, item in
                    let itemPath = PathUtils.join(directory: directoryPath, name: item.name)
                    GalleryImagePage(
                        server: server,
                        path: itemPath,
                        object: item,
                        onSingleTap: {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                showHUD.toggle()
                            }
                        },
                        onImageLoaded: { img in
                            currentImageCache[itemPath] = img
                        }
                    )
                    .tag(index)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .ignoresSafeArea()

            if showHUD {
                VStack {
                    topBar
                    Spacer()
                    bottomBar
                }
                .transition(.opacity)
            }

            if let toastMessage {
                VStack {
                    Spacer()
                    Text(toastMessage)
                        .font(.subheadline.weight(.medium))
                        .foregroundColor(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(.ultraThinMaterial.opacity(0.95))
                        .background(Color.black.opacity(0.6))
                        .clipShape(Capsule())
                        .padding(.bottom, 92)
                }
                .transition(.opacity)
            }
        }
        .statusBarHidden(!showHUD)
        .onAppear {
            recordCurrentImage()
        }
        .onChange(of: currentIndex) { _ in
            recordCurrentImage()
        }
        .sheet(isPresented: $showInfoSheet) {
            if let obj = currentObject {
                imageInfoSheet(object: obj, path: currentPath, loadedImage: currentImageCache[currentPath])
                    .presentationDetents([.medium])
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
        HStack(spacing: 12) {
            Button {
                dismiss()
            } label: {
                Image(systemName: "xmark")
                    .font(.headline)
                    .foregroundColor(.white)
                    .frame(width: 36, height: 36)
                    .background(.black.opacity(0.45))
                    .clipShape(Circle())
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(currentObject?.name ?? "")
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(.white)
                    .lineLimit(1)
                Text("\(currentIndex + 1) / \(images.count)")
                    .font(.caption2)
                    .foregroundColor(.white.opacity(0.78))
            }

            Spacer()

            Button {
                showInfoSheet = true
            } label: {
                Image(systemName: "info.circle")
                    .font(.title3)
                    .foregroundColor(.white)
            }

            Button {
                saveCurrentImageToPhotos()
            } label: {
                Image(systemName: "square.and.arrow.down")
                    .font(.title3)
                    .foregroundColor(.white)
            }

            Button {
                shareCurrentImage()
            } label: {
                Image(systemName: "square.and.arrow.up")
                    .font(.title3)
                    .foregroundColor(.white)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(
            LinearGradient(
                colors: [.black.opacity(0.72), .clear],
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea(edges: .top)
        )
    }

    private var bottomBar: some View {
        HStack {
            Button {
                withAnimation {
                    currentIndex = max(0, currentIndex - 1)
                }
            } label: {
                Image(systemName: "chevron.left")
                    .font(.headline)
                    .foregroundColor(.white.opacity(currentIndex > 0 ? 1 : 0.35))
                    .frame(width: 40, height: 40)
            }
            .disabled(currentIndex <= 0)

            Spacer()

            if let obj = currentObject {
                VStack(spacing: 2) {
                    Text(Formatters.byteCount(obj.size))
                        .font(.caption.weight(.medium))
                        .foregroundColor(.white)
                    if let img = currentImageCache[currentPath] {
                        let w = Int(img.size.width * img.scale)
                        let h = Int(img.size.height * img.scale)
                        Text("\(w) × \(h)")
                            .font(.caption2)
                            .foregroundColor(.white.opacity(0.75))
                    }
                }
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
                    .frame(width: 40, height: 40)
            }
            .disabled(currentIndex >= images.count - 1)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(
            LinearGradient(
                colors: [.clear, .black.opacity(0.72)],
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea(edges: .bottom)
        )
    }

    private func imageInfoSheet(object: OpenListObject, path: String, loadedImage: UIImage?) -> some View {
        NavigationStack {
            List {
                infoRow("文件名", object.name)
                infoRow("路径", path)
                infoRow("大小", Formatters.byteCount(object.size))
                if let loadedImage {
                    let w = Int(loadedImage.size.width * loadedImage.scale)
                    let h = Int(loadedImage.size.height * loadedImage.scale)
                    infoRow("尺寸", "\(w) × \(h) px")
                }
                infoRow("修改时间", Formatters.date(object.modified))
                Section {
                    Button {
                        Task {
                            guard let base = server.baseURL else { return }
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
                                UIPasteboard.general.string = direct.absoluteString
                                showToast("已复制图片直链")
                            }
                        }
                    } label: {
                        Label("复制图片直链", systemImage: "doc.on.doc")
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

    private func saveCurrentImageToPhotos() {
        guard let image = currentImageCache[currentPath] else {
            showToast("图片尚未加载完成")
            return
        }
        photoSaver.save(image) { error in
            if let error {
                showToast("保存失败：\(error.localizedDescription)")
            } else {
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
        guard let base = server.baseURL, let obj = currentObject else { return }
        shareImage = nil
        shareURL = PathUtils.directDownloadURL(base: base, path: currentPath, sign: obj.sign.isEmpty ? nil : obj.sign)
        if shareURL != nil {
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
    let onSingleTap: () -> Void
    let onImageLoaded: (UIImage) -> Void

    @State private var fullImage: UIImage?
    @State private var previewImage: UIImage?
    @State private var isLoading: Bool = true
    @State private var failed: Bool = false

    var body: some View {
        ZStack {
            if let displayed = fullImage ?? previewImage {
                ZoomableImageView(image: displayed, onSingleTap: onSingleTap)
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
                    .buttonStyle(.bordered)
                    .tint(.white)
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
                        .background(.black.opacity(0.45))
                        .clipShape(Circle())
                        .padding(.bottom, 76)
                }
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            if fullImage == nil && previewImage == nil {
                onSingleTap()
            }
        }
        .task(id: path) {
            previewImage = ThumbnailLoader.shared.cachedImage(serverID: server.id, path: path, object: object)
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
        let loaded = await ThumbnailLoader.shared.fetchFullImage(
            serverBase: base,
            token: appState.token(for: server),
            path: path,
            folderPassword: appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: path)),
            sign: object.sign
        )
        guard !Task.isCancelled else { return }
        isLoading = false
        if let loaded {
            fullImage = loaded
            onImageLoaded(loaded)
        } else if previewImage == nil {
            failed = true
        }
    }
}

private final class ImageHostScrollView: UIScrollView {
    let imageView = UIImageView()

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
        if zoomScale <= minimumZoomScale + 0.01 {
            imageView.frame = bounds
            contentSize = bounds.size
            isScrollEnabled = false
        }
    }
}

private struct ZoomableImageView: UIViewRepresentable {
    let image: UIImage
    let onSingleTap: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onSingleTap: onSingleTap)
    }

    func makeUIView(context: Context) -> ImageHostScrollView {
        let scrollView = ImageHostScrollView()
        scrollView.delegate = context.coordinator
        scrollView.imageView.image = image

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
        if scrollView.imageView.image !== image {
            scrollView.imageView.image = image
            scrollView.setZoomScale(1.0, animated: false)
            scrollView.isScrollEnabled = false
            scrollView.setNeedsLayout()
        }
    }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        var onSingleTap: () -> Void

        init(onSingleTap: @escaping () -> Void) {
            self.onSingleTap = onSingleTap
        }

        func viewForZooming(in scrollView: UIScrollView) -> UIView? {
            (scrollView as? ImageHostScrollView)?.imageView
        }

        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            scrollView.isScrollEnabled = scrollView.zoomScale > scrollView.minimumZoomScale + 0.01
        }

        @objc func handleSingleTap() {
            onSingleTap()
        }

        @objc func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
            guard let scrollView = gesture.view as? ImageHostScrollView else { return }
            if scrollView.zoomScale > scrollView.minimumZoomScale + 0.01 {
                scrollView.setZoomScale(scrollView.minimumZoomScale, animated: true)
            } else {
                let point = gesture.location(in: scrollView.imageView)
                let scale: CGFloat = 2.6
                let size = CGSize(
                    width: scrollView.bounds.width / scale,
                    height: scrollView.bounds.height / scale
                )
                let origin = CGPoint(x: point.x - size.width / 2, y: point.y - size.height / 2)
                scrollView.zoom(to: CGRect(origin: origin, size: size), animated: true)
            }
        }
    }
}

private final class PhotoSaver: NSObject {
    private var completion: ((Error?) -> Void)?

    func save(_ image: UIImage, completion: @escaping (Error?) -> Void) {
        self.completion = completion
        UIImageWriteToSavedPhotosAlbum(image, self, #selector(saveCompleted(_:didFinishSavingWithError:contextInfo:)), nil)
    }

    @objc private func saveCompleted(_ image: UIImage, didFinishSavingWithError error: Error?, contextInfo: UnsafeRawPointer) {
        DispatchQueue.main.async { [weak self] in
            self?.completion?(error)
            self?.completion = nil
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
