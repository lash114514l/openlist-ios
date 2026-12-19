import UIKit
import AVFoundation
import ImageIO

actor ThumbnailFailureTracker {
    private var failedKeys = Set<String>()

    func isFailed(_ key: String) -> Bool {
        failedKeys.contains(key)
    }

    func markFailed(_ key: String) {
        failedKeys.insert(key)
    }

    func clear(key: String) {
        failedKeys.remove(key)
    }

    func clearAll() {
        failedKeys.removeAll()
    }
}

actor InFlightThumbnailRegistry {
    private var tasks: [String: Task<UIImage?, Never>] = [:]

    func getOrCreate(key: String, work: @escaping () async -> UIImage?) async -> UIImage? {
        if let existing = tasks[key] {
            return await existing.value
        }
        let task = Task {
            await work()
        }
        tasks[key] = task
        let result = await task.value
        tasks.removeValue(forKey: key)
        return result
    }
}

actor InFlightFullImageRegistry {
    private var tasks: [String: Task<(image: UIImage, exif: PhotoEXIFInfo)?, Never>] = [:]

    func getOrCreate(
        key: String,
        work: @escaping () async -> (image: UIImage, exif: PhotoEXIFInfo)?
    ) async -> (image: UIImage, exif: PhotoEXIFInfo)? {
        if let existing = tasks[key] {
            return await existing.value
        }
        let task = Task {
            await work()
        }
        tasks[key] = task
        let result = await task.value
        tasks.removeValue(forKey: key)
        return result
    }
}

struct StoryboardFrame: Identifiable {
    let id = UUID()
    let timestamp: Double
    let image: UIImage
}

final class ThumbnailLoader {
    static let shared = ThumbnailLoader()

    private let cache = DiskImageCache.shared
    private let failureTracker = ThumbnailFailureTracker()
    private let inFlightRegistry = InFlightThumbnailRegistry()
    private let inFlightFullImageRegistry = InFlightFullImageRegistry()
    private let imageDownloadSemaphore = AsyncSemaphore(value: 6)
    private let videoExtractSemaphore = AsyncSemaphore(value: 2)
    private let session: URLSession

    private static let avExtractableVideoExtensions: Set<String> = [
        "mp4", "mov", "m4v", "3gp"
    ]

    private init() {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 30
        config.httpMaximumConnectionsPerHost = 6
        session = URLSession(configuration: config)
    }

    static func cacheKey(serverID: UUID, path: String, object: OpenListObject) -> String {
        let stamp = Int(object.modified.timeIntervalSince1970)
        return "\(serverID.uuidString)|\(path)|\(object.size)|\(stamp)|\(object.thumb)"
    }

    func memoryCachedImage(serverID: UUID, path: String, object: OpenListObject) -> UIImage? {
        cache.memoryImage(forKey: Self.cacheKey(serverID: serverID, path: path, object: object))
    }

    func cachedImage(serverID: UUID, path: String, object: OpenListObject) -> UIImage? {
        cache.image(forKey: Self.cacheKey(serverID: serverID, path: path, object: object))
    }

    func resetFailures() async {
        await failureTracker.clearAll()
    }

    func evict(serverID: UUID, path: String, object: OpenListObject) async {
        let key = Self.cacheKey(serverID: serverID, path: path, object: object)
        cache.remove(forKey: key)
        await failureTracker.clear(key: key)
    }

    func loadThumbnail(
        serverID: UUID,
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        object: OpenListObject,
        autoExtractVideoCover: Bool,
        videoThumbFraction: Double = 0.1
    ) async -> UIImage? {
        let key = Self.cacheKey(serverID: serverID, path: path, object: object)
        if let hit = cache.image(forKey: key) {
            return hit
        }
        if await failureTracker.isFailed(key) {
            return nil
        }

        // Coalesce concurrent requests for the exact same thumbnail key.
        return await inFlightRegistry.getOrCreate(key: key) { [weak self] in
            guard let self else { return nil }
            return await self.performLoadThumbnail(
                key: key,
                serverBase: serverBase,
                token: token,
                path: path,
                folderPassword: folderPassword,
                object: object,
                autoExtractVideoCover: autoExtractVideoCover,
                videoThumbFraction: videoThumbFraction
            )
        }
    }

    private func performLoadThumbnail(
        key: String,
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        object: OpenListObject,
        autoExtractVideoCover: Bool,
        videoThumbFraction: Double
    ) async -> UIImage? {
        if let hit = cache.image(forKey: key) {
            return hit
        }

        // 1. Try server-provided thumb URL first (works for local FFmpeg & cloud drives).
        if !object.thumb.isEmpty,
           let thumbURL = PathUtils.resolveMediaURL(object.thumb, serverBase: serverBase) {
            if let image = await fetchDownsampledImage(
                url: thumbURL,
                serverBase: serverBase,
                token: token,
                maxPixelSize: 640
            ) {
                cache.store(image, forKey: key)
                return image
            }
        }

        // 2. Fallback for images without server thumb (avoid huge RAW downloads while scrolling).
        if object.isImage, object.size > 0, object.size <= 15 * 1024 * 1024 {
            if let rawURL = await resolveStreamURL(
                serverBase: serverBase,
                token: token,
                path: path,
                folderPassword: folderPassword,
                sign: object.sign
            ),
               let image = await fetchDownsampledImage(
                url: rawURL,
                serverBase: serverBase,
                token: token,
                maxPixelSize: 640
               ) {
                cache.store(image, forKey: key)
                return image
            }
        }

        // 3. Fallback for videos without server thumb: extract cover frame via AVAssetImageGenerator.
        if object.isVideo,
           autoExtractVideoCover,
           Self.avExtractableVideoExtensions.contains(object.fileExtension) {
            let extracted = await videoExtractSemaphore.withPermit { [weak self] () -> UIImage? in
                guard let self, !Task.isCancelled else { return nil }
                if let cachedAgain = self.cache.image(forKey: key) {
                    return cachedAgain
                }
                guard let rawURL = await self.resolveStreamURL(
                    serverBase: serverBase,
                    token: token,
                    path: path,
                    folderPassword: folderPassword,
                    sign: object.sign
                ) else {
                    return nil
                }
                return await self.extractVideoFrame(
                    url: rawURL,
                    serverBase: serverBase,
                    token: token,
                    fraction: videoThumbFraction
                )
            }
            if let extracted {
                cache.store(extracted, forKey: key)
                return extracted
            }
        }

        if !Task.isCancelled {
            await failureTracker.markFailed(key)
        }
        return nil
    }

    func fetchFullImage(
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        sign: String
    ) async -> UIImage? {
        await fetchFullImagePayload(
            serverBase: serverBase,
            token: token,
            path: path,
            folderPassword: folderPassword,
            sign: sign
        )?.image
    }

    func fetchFullImagePayload(
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        sign: String
    ) async -> (image: UIImage, exif: PhotoEXIFInfo)? {
        let dedupKey = "\(serverBase.absoluteString)|\(path)|\(sign)"
        return await inFlightFullImageRegistry.getOrCreate(key: dedupKey) { [weak self] in
            guard let self else { return nil }
            guard let url = await self.resolveStreamURL(
                serverBase: serverBase,
                token: token,
                path: path,
                folderPassword: folderPassword,
                sign: sign
            ) else {
                return nil
            }
            var request = URLRequest(url: url)
            request.timeoutInterval = 45
            if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
                request.setValue(token, forHTTPHeaderField: "Authorization")
            }
            do {
                let (data, response) = try await self.session.data(for: request)
                if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                    return nil
                }
                let exif = ImageMetadataParser.parse(data: data)
                if Self.isAnimatedGIF(data: data), let animated = Self.decodeAnimatedGIF(data: data) {
                    return (animated, exif)
                }
                guard let img = Self.downsample(data: data, maxPixelSize: 3200) ?? UIImage(data: data) else {
                    return nil
                }
                return (img, exif)
            } catch {
                return nil
            }
        }
    }

    private func fetchDownsampledImage(
        url: URL,
        serverBase: URL,
        token: String?,
        maxPixelSize: CGFloat
    ) async -> UIImage? {
        await imageDownloadSemaphore.withPermit {
            guard !Task.isCancelled else { return nil }
            var request = URLRequest(url: url)
            request.timeoutInterval = 18
            if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
                request.setValue(token, forHTTPHeaderField: "Authorization")
            }
            do {
                let (data, response) = try await session.data(for: request)
                if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                    return nil
                }
                guard !data.isEmpty else { return nil }
                return Self.downsample(data: data, maxPixelSize: maxPixelSize)
            } catch {
                return nil
            }
        }
    }

    private func resolveStreamURL(
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        sign: String
    ) async -> URL? {
        let api = OpenListAPI(baseURL: serverBase, token: token)
        if let info = try? await api.getFile(path: path, password: folderPassword),
           !info.rawURL.isEmpty,
           let resolved = PathUtils.resolveMediaURL(info.rawURL, serverBase: serverBase) {
            return resolved
        }
        return PathUtils.directDownloadURL(base: serverBase, path: path, sign: sign.isEmpty ? nil : sign)
    }

    func extractStoryboardFrames(
        url: URL,
        serverBase: URL,
        token: String?,
        fileExtension: String,
        count: Int = 5
    ) async -> [StoryboardFrame] {
        guard url.isFileURL || Self.avExtractableVideoExtensions.contains(fileExtension.lowercased()) else {
            return []
        }
        var options: [String: Any] = [:]
        if !url.isFileURL, let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
            options["AVURLAssetHTTPHeaderFieldsKey"] = ["Authorization": token]
        }
        let asset = AVURLAsset(url: url, options: options.isEmpty ? nil : options)
        guard let duration = try? await asset.load(.duration) else { return [] }
        let seconds = CMTimeGetSeconds(duration)
        guard seconds.isFinite && seconds > 5 else { return [] }

        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 360, height: 240)
        generator.requestedTimeToleranceBefore = CMTime(seconds: 2, preferredTimescale: 600)
        generator.requestedTimeToleranceAfter = CMTime(seconds: 2, preferredTimescale: 600)

        let fractions: [Double] = count == 5 ? [0.10, 0.28, 0.48, 0.68, 0.86] : (0..<max(1, count)).map {
            Double($0 + 1) / Double(max(1, count) + 1)
        }

        var frames: [StoryboardFrame] = []
        for f in fractions {
            if Task.isCancelled { break }
            let ts = min(seconds - 0.5, max(0.5, seconds * f))
            let cm = CMTime(seconds: ts, preferredTimescale: 600)
            if let (cg, actual) = try? await generator.image(at: cm) {
                let actualSec = CMTimeGetSeconds(actual)
                frames.append(StoryboardFrame(
                    timestamp: actualSec.isFinite ? actualSec : ts,
                    image: UIImage(cgImage: cg)
                ))
            }
        }
        generator.cancelAllCGImageGeneration()
        return frames
    }

    private func extractVideoFrame(url: URL, serverBase: URL, token: String?, fraction: Double) async -> UIImage? {
        var options: [String: Any] = [:]
        if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
            options["AVURLAssetHTTPHeaderFieldsKey"] = ["Authorization": token]
        }
        let asset = AVURLAsset(url: url, options: options.isEmpty ? nil : options)
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 640, height: 640)
        generator.requestedTimeToleranceBefore = CMTime(seconds: 2, preferredTimescale: 600)
        generator.requestedTimeToleranceAfter = CMTime(seconds: 2, preferredTimescale: 600)
        let clampedFraction = min(max(fraction, 0.05), 0.8)

        return await withTaskGroup(of: UIImage?.self) { group in
            group.addTask {
                do {
                    let duration = try await asset.load(.duration)
                    let seconds = CMTimeGetSeconds(duration)
                    let targetSeconds: Double
                    if seconds.isFinite && seconds > 2 {
                        targetSeconds = min(max(seconds * clampedFraction, 1.0), max(seconds - 1.0, 1.0))
                    } else {
                        targetSeconds = 0.5
                    }
                    let targetTime = CMTime(seconds: targetSeconds, preferredTimescale: 600)
                    let (cgImage, _) = try await generator.image(at: targetTime)
                    return UIImage(cgImage: cgImage)
                } catch {
                    return nil
                }
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: 15_000_000_000)
                return nil
            }
            let first = await group.next() ?? nil
            generator.cancelAllCGImageGeneration()
            group.cancelAll()
            return first
        }
    }

    private static func isAnimatedGIF(data: Data) -> Bool {
        guard data.count >= 6 else { return false }
        let header = String(decoding: data.prefix(6), as: UTF8.self)
        return header == "GIF87a" || header == "GIF89a"
    }

    private static func decodeAnimatedGIF(data: Data) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let count = CGImageSourceGetCount(source)
        guard count > 1 else { return nil }
        let maxFrames = min(count, 120)
        var frames: [UIImage] = []
        var totalDuration: Double = 0
        for i in 0..<maxFrames {
            guard let cg = CGImageSourceCreateImageAtIndex(source, i, nil) else { continue }
            var frameDuration = 0.1
            if let props = CGImageSourceCopyPropertiesAtIndex(source, i, nil) as? [CFString: Any],
               let gifProps = props[kCGImagePropertyGIFDictionary] as? [CFString: Any] {
                if let unclamped = gifProps[kCGImagePropertyGIFUnclampedDelayTime] as? Double, unclamped > 0.01 {
                    frameDuration = unclamped
                } else if let delay = gifProps[kCGImagePropertyGIFDelayTime] as? Double, delay > 0.01 {
                    frameDuration = delay
                }
            }
            totalDuration += frameDuration
            frames.append(UIImage(cgImage: cg))
        }
        guard !frames.isEmpty else { return nil }
        return UIImage.animatedImage(with: frames, duration: max(totalDuration, 0.2))
    }

    static func downsample(data: Data, maxPixelSize: CGFloat) -> UIImage? {
        let cfData = data as CFData
        let sourceOptions = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let source = CGImageSourceCreateWithData(cfData, sourceOptions) else {
            return nil
        }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize
        ]
        guard let cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return UIImage(data: data)
        }
        return UIImage(cgImage: cgImage)
    }
}
