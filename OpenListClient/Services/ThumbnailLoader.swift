import UIKit
import AVFoundation
import ImageIO

actor ThumbnailFailureTracker {
    private var failedAt: [String: Date] = [:]
    private let ttl: TimeInterval = 60

    func isFailed(_ key: String) -> Bool {
        guard let date = failedAt[key] else { return false }
        if Date().timeIntervalSince(date) > ttl {
            failedAt.removeValue(forKey: key)
            return false
        }
        return true
    }

    func markFailed(_ key: String) {
        failedAt[key] = Date()
    }

    func clear(key: String) {
        failedAt.removeValue(forKey: key)
    }

    func clearAll() {
        failedAt.removeAll()
    }
}

private final class WaiterCancelFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var cancelled = false

    func markCancelled() {
        lock.lock()
        cancelled = true
        lock.unlock()
    }

    var isCancelled: Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelled
    }
}

actor InFlightThumbnailRegistry {
    private final class Entry {
        var task: Task<Void, Never>?
        var waiters: [UUID: CheckedContinuation<UIImage?, Never>] = [:]
    }

    private var entries: [String: Entry] = [:]

    nonisolated func getOrCreate(key: String, work: @escaping @Sendable () async -> UIImage?) async -> UIImage? {
        if Task.isCancelled { return nil }
        let waiterID = UUID()
        let cancelFlag = WaiterCancelFlag()

        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                Task {
                    await self.registerWaiter(
                        key: key,
                        waiterID: waiterID,
                        cancelFlag: cancelFlag,
                        continuation: continuation,
                        work: work
                    )
                }
            }
        } onCancel: {
            cancelFlag.markCancelled()
            Task {
                await self.cancelWaiter(key: key, waiterID: waiterID)
            }
        }
    }

    private func registerWaiter(
        key: String,
        waiterID: UUID,
        cancelFlag: WaiterCancelFlag,
        continuation: CheckedContinuation<UIImage?, Never>,
        work: @escaping @Sendable () async -> UIImage?
    ) {
        if cancelFlag.isCancelled {
            continuation.resume(returning: nil)
            return
        }
        if let existing = entries[key] {
            existing.waiters[waiterID] = continuation
            return
        }
        let entry = Entry()
        entry.waiters[waiterID] = continuation
        entries[key] = entry
        entry.task = Task { [weak self] in
            let value = await work()
            await self?.complete(key: key, entry: entry, value: value)
        }
    }

    private func cancelWaiter(key: String, waiterID: UUID) {
        guard let entry = entries[key],
              let continuation = entry.waiters.removeValue(forKey: waiterID) else {
            return
        }
        continuation.resume(returning: nil)
        if entry.waiters.isEmpty {
            entries.removeValue(forKey: key)
            entry.task?.cancel()
        }
    }

    private func complete(key: String, entry: Entry, value: UIImage?) {
        guard entries[key] === entry else { return }
        entries.removeValue(forKey: key)
        let waiters = entry.waiters.values
        entry.waiters.removeAll()
        for continuation in waiters {
            continuation.resume(returning: value)
        }
    }
}

actor InFlightFullImageRegistry {
    private final class Entry {
        var task: Task<Void, Never>?
        var waiters: [UUID: CheckedContinuation<(image: UIImage, exif: PhotoEXIFInfo)?, Never>] = [:]
    }

    private var entries: [String: Entry] = [:]

    nonisolated func getOrCreate(
        key: String,
        work: @escaping @Sendable () async -> (image: UIImage, exif: PhotoEXIFInfo)?
    ) async -> (image: UIImage, exif: PhotoEXIFInfo)? {
        if Task.isCancelled { return nil }
        let waiterID = UUID()
        let cancelFlag = WaiterCancelFlag()

        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                Task {
                    await self.registerWaiter(
                        key: key,
                        waiterID: waiterID,
                        cancelFlag: cancelFlag,
                        continuation: continuation,
                        work: work
                    )
                }
            }
        } onCancel: {
            cancelFlag.markCancelled()
            Task {
                await self.cancelWaiter(key: key, waiterID: waiterID)
            }
        }
    }

    private func registerWaiter(
        key: String,
        waiterID: UUID,
        cancelFlag: WaiterCancelFlag,
        continuation: CheckedContinuation<(image: UIImage, exif: PhotoEXIFInfo)?, Never>,
        work: @escaping @Sendable () async -> (image: UIImage, exif: PhotoEXIFInfo)?
    ) {
        if cancelFlag.isCancelled {
            continuation.resume(returning: nil)
            return
        }
        if let existing = entries[key] {
            existing.waiters[waiterID] = continuation
            return
        }
        let entry = Entry()
        entry.waiters[waiterID] = continuation
        entries[key] = entry
        entry.task = Task { [weak self] in
            let value = await work()
            await self?.complete(key: key, entry: entry, value: value)
        }
    }

    private func cancelWaiter(key: String, waiterID: UUID) {
        guard let entry = entries[key],
              let continuation = entry.waiters.removeValue(forKey: waiterID) else {
            return
        }
        continuation.resume(returning: nil)
        if entry.waiters.isEmpty {
            entries.removeValue(forKey: key)
            entry.task?.cancel()
        }
    }

    private func complete(key: String, entry: Entry, value: (image: UIImage, exif: PhotoEXIFInfo)?) {
        guard entries[key] === entry else { return }
        entries.removeValue(forKey: key)
        let waiters = entry.waiters.values
        entry.waiters.removeAll()
        for continuation in waiters {
            continuation.resume(returning: value)
        }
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
    private let imageDownloadSemaphore = AsyncSemaphore(value: 8)
    private let cryptImageSemaphore = AsyncSemaphore(value: 3)
    private let videoExtractSemaphore = AsyncSemaphore(value: 4)
    private let session: URLSession

    private static let maxFullImageBytes = 50 * 1024 * 1024
    private static let avExtractableVideoExtensions: Set<String> = [
        "mp4", "mov", "m4v", "3gp"
    ]

    private init() {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 12
        config.timeoutIntervalForResource = 25
        config.httpMaximumConnectionsPerHost = 10
        config.waitsForConnectivity = true
        config.urlCache = nil
        session = URLSession(configuration: config)
    }

    static func thumbnailVariant(
        for object: OpenListObject,
        hasSiblingCover: Bool,
        videoThumbFraction: Double
    ) -> String {
        guard object.isVideo else { return "" }
        if hasSiblingCover { return "sib" }
        let pct = Int((min(0.95, max(0.0, videoThumbFraction)) * 100.0).rounded())
        return "v\(pct)"
    }

    /// Canonical key shared across BrowserView, RecentView (history/favorites), and Search
    /// so entries with changing `lastOpenedAt`/`addedAt` timestamps still hit cached covers.
    static func cacheKey(serverID: UUID, path: String, object: OpenListObject, variant: String = "") -> String {
        let normalized = PathUtils.normalizePath(path)
        let base: String
        if object.size > 0 {
            base = "\(serverID.uuidString)|\(normalized)|\(object.size)"
        } else {
            base = "\(serverID.uuidString)|\(normalized)"
        }
        return variant.isEmpty ? base : "\(base)|\(variant)"
    }

    func memoryCachedImage(serverID: UUID, path: String, object: OpenListObject, variant: String = "") -> UIImage? {
        cache.memoryImage(forKey: Self.cacheKey(serverID: serverID, path: path, object: object, variant: variant))
    }

    func cachedImage(serverID: UUID, path: String, object: OpenListObject, variant: String = "") -> UIImage? {
        cache.image(forKey: Self.cacheKey(serverID: serverID, path: path, object: object, variant: variant))
    }

    func resetFailures() async {
        await failureTracker.clearAll()
    }

    func evict(serverID: UUID, path: String, object: OpenListObject, variant: String = "") async {
        var variantsToEvict: Set<String> = [variant, ""]
        if object.isVideo {
            variantsToEvict.insert("sib")
            if variant.isEmpty {
                for pct in [5, 10, 15, 20, 25, 30, 40, 50, 60, 70, 75, 80] {
                    variantsToEvict.insert("v\(pct)")
                }
                let savedFrac = UserDefaults.standard.double(forKey: AppStorageKeys.videoThumbFraction)
                if savedFrac > 0 {
                    variantsToEvict.insert(Self.thumbnailVariant(for: object, hasSiblingCover: false, videoThumbFraction: savedFrac))
                }
            }
        }
        for v in variantsToEvict {
            let key = Self.cacheKey(serverID: serverID, path: path, object: object, variant: v)
            cache.remove(forKey: key)
            await failureTracker.clear(key: key)
        }
    }

    func loadThumbnail(
        serverID: UUID,
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        object: OpenListObject,
        autoExtractVideoCover: Bool,
        videoThumbFraction: Double = 0.1,
        cryptContext: CryptDirectContext? = nil,
        siblingCover: (path: String, object: OpenListObject)? = nil
    ) async -> UIImage? {
        let variant = Self.thumbnailVariant(
            for: object,
            hasSiblingCover: siblingCover?.object.isImage == true,
            videoThumbFraction: videoThumbFraction
        )
        let key = Self.cacheKey(serverID: serverID, path: path, object: object, variant: variant)
        if let hit = cache.memoryImage(forKey: key) {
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
                serverID: serverID,
                serverBase: serverBase,
                token: token,
                path: path,
                folderPassword: folderPassword,
                object: object,
                autoExtractVideoCover: autoExtractVideoCover,
                videoThumbFraction: videoThumbFraction,
                cryptContext: cryptContext,
                siblingCover: siblingCover
            )
        }
    }

    private func performLoadThumbnail(
        key: String,
        serverID: UUID,
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        object: OpenListObject,
        autoExtractVideoCover: Bool,
        videoThumbFraction: Double,
        cryptContext: CryptDirectContext?,
        siblingCover: (path: String, object: OpenListObject)? = nil
    ) async -> UIImage? {
        let isCrypt = (cryptContext != nil)
        if let hit = (isCrypt ? cache.memoryImage(forKey: key) : cache.image(forKey: key)) {
            return hit
        }

        // 0. If a paired same-stem cover image exists in the same folder, load it first
        //    (sharp cover, tiny read, zero AVAssetImageGenerator seek, zero black frame).
        //    Route through failureTracker + inFlightRegistry and alias memory-only on the video key
        //    to avoid duplicate downloads and double JPEG disk writes.
        if object.isVideo, let sibling = siblingCover, sibling.object.isImage {
            let siblingKey = Self.cacheKey(serverID: serverID, path: sibling.path, object: sibling.object)
            if let cachedSibling = (isCrypt ? cache.memoryImage(forKey: siblingKey) : cache.image(forKey: siblingKey)) {
                cache.storeMemoryOnly(cachedSibling, forKey: key)
                return cachedSibling
            }
            if !(await failureTracker.isFailed(siblingKey)) {
                let sidecarImage = await inFlightRegistry.getOrCreate(key: siblingKey) { [weak self] in
                    guard let self else { return nil }
                    return await self.performLoadThumbnail(
                        key: siblingKey,
                        serverID: serverID,
                        serverBase: serverBase,
                        token: token,
                        path: sibling.path,
                        folderPassword: folderPassword,
                        object: sibling.object,
                        autoExtractVideoCover: false,
                        videoThumbFraction: videoThumbFraction,
                        cryptContext: cryptContext,
                        siblingCover: nil
                    )
                }
                if let sidecarImage {
                    cache.storeMemoryOnly(sidecarImage, forKey: key)
                    AppLogger.shared.debug("Thumb", isCrypt ? "Crypt sibling sidecar cover ok" : "Sibling sidecar cover ok video=\(path)")
                    return sidecarImage
                }
            }
        }

        // 0.5. If an offline local file exists, generate cover locally without touching the network.
        let localFile = OfflineManager.localURLFast(serverID: serverID, path: path)
        if let localFile {
            if object.isImage, let img = Self.downsample(url: localFile, maxPixelSize: 640) {
                if isCrypt {
                    cache.storeMemoryOnly(img, forKey: key)
                } else {
                    cache.store(img, forKey: key)
                }
                AppLogger.shared.debug("Thumb", isCrypt ? "Offline crypt image thumb ok" : "Offline image thumb ok path=\(path)")
                return img
            }
            if object.isVideo, autoExtractVideoCover,
               let img = await extractVideoFrame(url: localFile, serverBase: serverBase, token: nil, fraction: videoThumbFraction) {
                if isCrypt {
                    cache.storeMemoryOnly(img, forKey: key)
                } else {
                    cache.store(img, forKey: key)
                }
                AppLogger.shared.debug("Thumb", isCrypt ? "Offline crypt video frame ok" : "Offline video frame ok path=\(path)")
                return img
            }
        }

        // 1. Zero-VPS Direct Crypt decrypt (evaluated BEFORE remote object.thumb — IOS-CORE-14 & IOS-CORE-22).
        //    All Crypt thumbnails are cached strictly in RAM via storeMemoryOnly and NEVER fall back to VPS URLs.
        if let ctx = cryptContext {
            var skippedByGuardrail = false
            if object.isImage, object.size > 0 {
                let cryptResult = await cryptImageSemaphore.withPermitIfActive { [weak self] () -> (image: UIImage?, skippedByGuardrail: Bool)? in
                    guard let self, !Task.isCancelled else { return nil }
                    if let cachedAgain = self.cache.memoryImage(forKey: key) { return (cachedAgain, false) }
                    let policy = ResourceGuardrailMonitor.currentPolicy()

                    // Tier 1/2: Header-first peek (<= 256 KiB = 4 ciphertext blocks)
                    if let head = try? await CryptLocalProxyServer.shared.fetchDecryptedHeadBytes(
                        server: ctx.server,
                        adminToken: ctx.adminToken,
                        virtualPath: path,
                        filename: object.name,
                        profile: ctx.profile,
                        password: ctx.password,
                        salt: ctx.salt,
                        maxBytes: 256 * 1024
                    ), !head.data.isEmpty {
                        let peeked: UIImage?
                        if head.plaintextSize > 0 && head.plaintextSize <= Int64(head.data.count) {
                            peeked = Self.downsample(data: head.data, maxPixelSize: 480)
                        } else {
                            peeked = HeaderFirstThumbnailPeeker.extractQuickImageThumbnail(
                                headBytes: head.data,
                                fileExtension: object.fileExtension,
                                maxPixelSize: 480
                            )
                        }
                        if let peeked {
                            AppLogger.shared.debug("Thumb", "Crypt header-first peek ok headBytes=\(head.data.count)")
                            return (peeked, false)
                        }
                    }

                    // Tier 3: Bounded full-file fallback
                    guard !Task.isCancelled else { return nil }
                    guard object.size > 0 && object.size <= 15 * 1024 * 1024 else {
                        return nil
                    }
                    guard policy.allowAggressiveGalleryPeeking || object.size <= 3 * 1024 * 1024 else {
                        return (nil, true)
                    }
                    guard let data = try? await CryptLocalProxyServer.shared.fetchDecryptedData(
                        server: ctx.server,
                        adminToken: ctx.adminToken,
                        virtualPath: path,
                        filename: object.name,
                        profile: ctx.profile,
                        password: ctx.password,
                        salt: ctx.salt,
                        maxBytes: 15 * 1024 * 1024
                    ) else {
                        return nil
                    }
                    return (Self.downsample(data: data, maxPixelSize: 480), false)
                }
                if let cryptImg = cryptResult?.image {
                    cache.storeMemoryOnly(cryptImg, forKey: key)
                    AppLogger.shared.debug("Thumb", "Crypt direct image thumb ok (memory-only)")
                    return cryptImg
                }
                if cryptResult?.skippedByGuardrail == true {
                    skippedByGuardrail = true
                }
            } else if object.isAudio, object.size > 0 {
                if ResourceGuardrailMonitor.currentPolicy().allowAggressiveGalleryPeeking {
                    let audioResult = await cryptImageSemaphore.withPermitIfActive { [weak self] () -> (image: UIImage?, skippedByGuardrail: Bool)? in
                        guard let self, !Task.isCancelled else { return nil }
                        if let cachedAgain = self.cache.memoryImage(forKey: key) { return (cachedAgain, false) }
                        guard ResourceGuardrailMonitor.currentPolicy().allowAggressiveGalleryPeeking else {
                            return (nil, true)
                        }
                        guard let head = try? await CryptLocalProxyServer.shared.fetchDecryptedHeadBytes(
                            server: ctx.server,
                            adminToken: ctx.adminToken,
                            virtualPath: path,
                            filename: object.name,
                            profile: ctx.profile,
                            password: ctx.password,
                            salt: ctx.salt,
                            maxBytes: 256 * 1024
                        ), !head.data.isEmpty else {
                            return nil
                        }
                        let cover = HeaderFirstThumbnailPeeker.extractAudioCoverArt(
                            headBytes: head.data,
                            fileExtension: object.fileExtension,
                            maxPixelSize: 480
                        )
                        return (cover, false)
                    }
                    if let coverArt = audioResult?.image {
                        cache.storeMemoryOnly(coverArt, forKey: key)
                        AppLogger.shared.debug("Thumb", "Crypt audio cover peek ok (memory-only)")
                        return coverArt
                    }
                    if audioResult?.skippedByGuardrail == true {
                        skippedByGuardrail = true
                    }
                } else {
                    skippedByGuardrail = true
                }
            } else if object.isVideo,
                      autoExtractVideoCover,
                      Self.avExtractableVideoExtensions.contains(object.fileExtension) {
                if !ResourceGuardrailMonitor.currentPolicy().allowAggressiveGalleryPeeking {
                    skippedByGuardrail = true
                    AppLogger.shared.debug("Thumb", "Crypt video frame skipped by guardrail")
                } else {
                    let videoResult = await videoExtractSemaphore.withPermitIfActive { [weak self] () -> (image: UIImage?, skippedByGuardrail: Bool)? in
                        guard let self, !Task.isCancelled else { return nil }
                        if let cachedAgain = self.cache.memoryImage(forKey: key) { return (cachedAgain, false) }
                        guard ResourceGuardrailMonitor.currentPolicy().allowAggressiveGalleryPeeking else {
                            return (nil, true)
                        }
                        guard let (localURL, sid) = try? await CryptLocalProxyServer.shared.preparePlaybackURL(
                            server: ctx.server,
                            adminToken: ctx.adminToken,
                            virtualPath: path,
                            filename: object.name,
                            profile: ctx.profile,
                            password: ctx.password,
                            salt: ctx.salt
                        ) else {
                            return nil
                        }
                        defer { CryptLocalProxyServer.shared.releaseSession(id: sid) }
                        let frame = await self.extractVideoFrame(url: localURL, serverBase: localURL, token: nil, fraction: videoThumbFraction)
                        return (frame, false)
                    }
                    if let extracted = videoResult?.image {
                        cache.storeMemoryOnly(extracted, forKey: key)
                        AppLogger.shared.debug("Thumb", "Crypt direct video frame ok (memory-only)")
                        return extracted
                    }
                    if videoResult?.skippedByGuardrail == true {
                        skippedByGuardrail = true
                    }
                }
            }

            // Unconditionally fail closed for Crypt items: never fetch remote object.thumb,
            // /api/fs/get, or /p/ VPS proxy regardless of whether object.thumb is populated.
            if !Task.isCancelled && !skippedByGuardrail {
                await failureTracker.markFailed(key)
            }
            return nil
        }

        // 1.5. Try server-provided preset thumb URL first for non-Crypt items (single tiny GET).
        if !object.thumb.isEmpty,
           let thumbURL = PathUtils.resolveMediaURL(object.thumb, serverBase: serverBase) {
            if let image = await fetchDownsampledImage(
                url: thumbURL,
                serverBase: serverBase,
                token: token,
                maxPixelSize: 480
            ) {
                cache.store(image, forKey: key)
                return image
            }
            AppLogger.shared.warn("Thumb", "Preset thumb failed path=\(path) url=\(AppLogger.safeURLString(thumbURL))")
        }

        // 1.75. Non-Crypt video fast path: if we already have a signed URL and no preset thumb,
        // extract the cover directly without spending an extra /api/fs/get round-trip first.
        if object.isVideo,
           object.thumb.isEmpty,
           !object.sign.isEmpty,
           autoExtractVideoCover,
           Self.avExtractableVideoExtensions.contains(object.fileExtension),
           let directURL = PathUtils.directDownloadURL(base: serverBase, path: path, sign: object.sign) {
            let extracted = await videoExtractSemaphore.withPermitIfActive { [weak self] () -> UIImage? in
                guard let self, !Task.isCancelled else { return nil }
                if let cachedAgain = self.cache.image(forKey: key) { return cachedAgain }
                return await self.extractVideoFrame(
                    url: directURL,
                    serverBase: serverBase,
                    token: token,
                    fraction: videoThumbFraction
                )
            }
            if let extracted {
                cache.store(extracted, forKey: key)
                AppLogger.shared.debug("Thumb", "Direct signed video frame ok path=\(path)")
                return extracted
            }
        }

        // 2. Fetch fresh metadata once (/api/fs/get) to recover expired/missing thumb URLs & get raw_url.
        let freshInfo = await resolveFileInfo(
            serverBase: serverBase,
            token: token,
            path: path,
            folderPassword: folderPassword
        )
        if let freshThumb = freshInfo?.thumb,
           !freshThumb.isEmpty,
           freshThumb != object.thumb,
           let thumbURL = PathUtils.resolveMediaURL(freshThumb, serverBase: serverBase) {
            if let image = await fetchDownsampledImage(
                url: thumbURL,
                serverBase: serverBase,
                token: token,
                maxPixelSize: 480
            ) {
                cache.store(image, forKey: key)
                AppLogger.shared.debug("Thumb", "Fresh info.thumb ok path=\(path)")
                return image
            }
            AppLogger.shared.warn("Thumb", "Fresh info.thumb failed path=\(path) url=\(AppLogger.safeURLString(thumbURL))")
        }

        // Belt-and-suspenders Zero-VPS guard (already returned above for cryptContext != nil).
        guard cryptContext == nil else {
            return nil
        }

        let resolvedRawURL: URL? = {
            if let raw = freshInfo?.rawURL, !raw.isEmpty,
               let url = PathUtils.resolveMediaURL(raw, serverBase: serverBase) {
                return url
            }
            let sign = (freshInfo?.sign.isEmpty == false) ? freshInfo?.sign : (object.sign.isEmpty ? nil : object.sign)
            return PathUtils.directDownloadURL(base: serverBase, path: path, sign: sign)
        }()

        // 3. Fallback for images without server thumb (avoid huge RAW downloads while scrolling).
        let effectiveSize = (freshInfo?.size ?? 0) > 0 ? (freshInfo?.size ?? object.size) : object.size
        if object.isImage, effectiveSize > 0, effectiveSize <= 15 * 1024 * 1024, let rawURL = resolvedRawURL {
            if let image = await fetchDownsampledImage(
                url: rawURL,
                serverBase: serverBase,
                token: token,
                maxPixelSize: 480
            ) {
                cache.store(image, forKey: key)
                return image
            }
            AppLogger.shared.warn("Thumb", "Image raw fallback failed path=\(path)")
        }

        // 4. Fallback for videos without server thumb: extract cover frame via AVAssetImageGenerator.
        if object.isVideo,
           autoExtractVideoCover,
           Self.avExtractableVideoExtensions.contains(object.fileExtension),
           !(object.thumb.isEmpty && !object.sign.isEmpty),
           let rawURL = resolvedRawURL {
            let extracted = await videoExtractSemaphore.withPermitIfActive { [weak self] () -> UIImage? in
                guard let self, !Task.isCancelled else { return nil }
                if let cachedAgain = self.cache.image(forKey: key) {
                    return cachedAgain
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
                AppLogger.shared.debug("Thumb", "Video frame extracted path=\(path)")
                return extracted
            }
            AppLogger.shared.warn("Thumb", "Video frame extract failed path=\(path) url=\(AppLogger.safeURLString(rawURL))")
        } else if object.isVideo && !Self.avExtractableVideoExtensions.contains(object.fileExtension) {
            AppLogger.shared.debug("Thumb", "No server thumb & non-AV ext=\(object.fileExtension) path=\(path)")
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
        sign: String,
        cryptContext: CryptDirectContext? = nil
    ) async -> UIImage? {
        await fetchFullImagePayload(
            serverBase: serverBase,
            token: token,
            path: path,
            folderPassword: folderPassword,
            sign: sign,
            cryptContext: cryptContext
        )?.image
    }

    func fetchFullImagePayload(
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        sign: String,
        cryptContext: CryptDirectContext? = nil
    ) async -> (image: UIImage, exif: PhotoEXIFInfo)? {
        let dedupKey = "\(serverBase.absoluteString)|\(path)|\(sign)"
        return await inFlightFullImageRegistry.getOrCreate(key: dedupKey) { [weak self] in
            guard let self else { return nil }
            if let ctx = cryptContext {
                do {
                    let data = try await CryptLocalProxyServer.shared.fetchDecryptedData(
                        server: ctx.server,
                        adminToken: ctx.adminToken,
                        virtualPath: path,
                        filename: (path as NSString).lastPathComponent,
                        profile: ctx.profile,
                        password: ctx.password,
                        salt: ctx.salt,
                        maxBytes: 40 * 1024 * 1024
                    )
                    let exif = ImageMetadataParser.parse(data: data)
                    if Self.isAnimatedGIF(data: data), let animated = Self.decodeAnimatedGIF(data: data) {
                        AppLogger.shared.info("Crypt", "Direct full GIF ok bytes=\(data.count)")
                        return (animated, exif)
                    }
                    if let img = Self.downsample(data: data, maxPixelSize: 3200) ?? UIImage(data: data) {
                        AppLogger.shared.info("Crypt", "Direct full image ok bytes=\(data.count)")
                        return (img, exif)
                    }
                } catch {
                    AppLogger.shared.warn("Crypt", "Direct full image failed: \(error.localizedDescription)")
                }
                // Never fall back to OpenList VPS proxy for Crypt images (preserves zero-VPS-traffic).
                return nil
            }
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
                let (data, response, hitLimit) = try await OpenListAPI.fetchBoundedData(
                    session: self.session,
                    request: request,
                    maxBytes: Self.maxFullImageBytes
                )
                if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                    return nil
                }
                if hitLimit {
                    AppLogger.shared.warn("Thumb", "Full image exceeded \(Self.maxFullImageBytes)B cap; aborted path=\(path)")
                    return nil
                }
                guard !data.isEmpty else { return nil }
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
        await imageDownloadSemaphore.withPermitIfActive {
            guard !Task.isCancelled else { return nil }
            var request = URLRequest(url: url)
            request.timeoutInterval = 18
            if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
                request.setValue(token, forHTTPHeaderField: "Authorization")
            }
            do {
                let (data, response) = try await session.data(for: request)
                if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                    AppLogger.shared.warn("Thumb", "HTTP \(http.statusCode) url=\(AppLogger.safeURLString(url))")
                    return nil
                }
                guard !data.isEmpty else { return nil }
                return Self.downsample(data: data, maxPixelSize: maxPixelSize)
            } catch {
                if (error as NSError).code != NSURLErrorCancelled {
                    AppLogger.shared.warn("Thumb", "Fetch error \(error.localizedDescription) url=\(AppLogger.safeURLString(url))")
                }
                return nil
            }
        }
    }

    private func resolveFileInfo(
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String
    ) async -> (thumb: String, rawURL: String, sign: String, size: Int64)? {
        let api = OpenListAPI(baseURL: serverBase, token: token)
        guard let info = try? await api.getFile(path: path, password: folderPassword) else {
            return nil
        }
        return (info.object.thumb, info.rawURL, info.object.sign, info.object.size)
    }

    private func resolveStreamURL(
        serverBase: URL,
        token: String?,
        path: String,
        folderPassword: String,
        sign: String
    ) async -> URL? {
        if let info = await resolveFileInfo(serverBase: serverBase, token: token, path: path, folderPassword: folderPassword),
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
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 360, height: 240)
        generator.requestedTimeToleranceBefore = CMTime(seconds: 2, preferredTimescale: 600)
        generator.requestedTimeToleranceAfter = CMTime(seconds: 2, preferredTimescale: 600)

        return await withTaskCancellationHandler {
            defer {
                generator.cancelAllCGImageGeneration()
                asset.cancelLoading()
            }
            guard !Task.isCancelled, let duration = try? await asset.load(.duration) else { return [] }
            let seconds = CMTimeGetSeconds(duration)
            guard seconds.isFinite && seconds > 5 else { return [] }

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
            return frames
        } onCancel: {
            generator.cancelAllCGImageGeneration()
            asset.cancelLoading()
        }
    }

    private func extractVideoFrame(url: URL, serverBase: URL, token: String?, fraction: Double) async -> UIImage? {
        if !url.isFileURL && url.host != "127.0.0.1" {
            _ = await OpenListAPI.warmUpByteRangeIfNeeded(url: url, serverBase: serverBase, token: token, maxAttempts: 2)
            guard !Task.isCancelled else { return nil }
        }
        var options: [String: Any] = [
            AVURLAssetPreferPreciseDurationAndTimingKey: false
        ]
        if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
            options["AVURLAssetHTTPHeaderFieldsKey"] = ["Authorization": token]
        }
        let asset = AVURLAsset(url: url, options: options)
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 480, height: 480)
        // Grab the nearest keyframe immediately rather than decoding 50-150 extra P/B frames.
        generator.requestedTimeToleranceBefore = .positiveInfinity
        generator.requestedTimeToleranceAfter = .positiveInfinity
        let clampedFraction = min(max(fraction, 0.05), 0.8)

        return await withTaskCancellationHandler {
            await withTaskGroup(of: UIImage?.self) { group in
                group.addTask {
                    do {
                        let duration = try await asset.load(.duration)
                        let seconds = CMTimeGetSeconds(duration)
                        let targetSeconds: Double
                        if seconds.isFinite && seconds > 2 {
                            let rawTarget = min(max(seconds * clampedFraction, 1.0), max(seconds - 1.0, 1.0))
                            // For default 10% covers on long movies, stay within the first 12s to avoid deep HTTP seeks.
                            targetSeconds = (clampedFraction <= 0.12) ? min(rawTarget, 12.0) : rawTarget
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
                    try? await Task.sleep(nanoseconds: 12_000_000_000)
                    return nil
                }
                let first = await group.next() ?? nil
                generator.cancelAllCGImageGeneration()
                asset.cancelLoading()
                group.cancelAll()
                return first
            }
        } onCancel: {
            generator.cancelAllCGImageGeneration()
            asset.cancelLoading()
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
        let maxFrames = min(count, 100)
        let maxPixelSize: CGFloat = 1024
        let maxDecodedBytes: Int64 = 128 * 1024 * 1024 // Cap uncompressed RAM at ~128 MB
        var usedBytes: Int64 = 0
        let thumbOptions: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize
        ]
        var frames: [UIImage] = []
        var totalDuration: Double = 0
        for i in 0..<maxFrames {
            guard let cg = CGImageSourceCreateThumbnailAtIndex(source, i, thumbOptions as CFDictionary) else { continue }
            let frameBytes = Int64(cg.width) * Int64(cg.height) * 4
            if usedBytes + frameBytes > maxDecodedBytes, !frames.isEmpty {
                break
            }
            usedBytes += frameBytes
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

    static func downsample(url: URL, maxPixelSize: CGFloat) -> UIImage? {
        let sourceOptions = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let source = CGImageSourceCreateWithURL(url as CFURL, sourceOptions) else {
            return nil
        }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize
        ]
        guard let cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return nil
        }
        return UIImage(cgImage: cgImage)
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
