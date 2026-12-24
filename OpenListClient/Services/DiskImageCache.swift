import UIKit
import CryptoKit
import ImageIO

final class DiskImageCache {
    static let shared = DiskImageCache()

    private let memory = NSCache<NSString, UIImage>()
    private let fileManager = FileManager.default
    private let cacheDirectory: URL
    private let ioQueue = DispatchQueue(label: "com.openlistclient.diskcache", qos: .utility)
    private let maxDiskBytes: Int64 = 200 * 1024 * 1024 // 200 MB
    private let trimLock = NSLock()
    private var writesSinceLastTrim: Int = 0
    private var lastTrimDate: Date = .distantPast

    private init() {
        memory.countLimit = 350
        memory.totalCostLimit = 96 * 1024 * 1024
        let caches = fileManager.urls(for: .cachesDirectory, in: .userDomainMask).first!
        cacheDirectory = caches.appendingPathComponent("OpenListThumbCache", isDirectory: true)
        configureCacheDirectory()
    }

    private func configureCacheDirectory() {
        try? fileManager.createDirectory(
            at: cacheDirectory,
            withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
        )
        try? fileManager.setAttributes(
            [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
            ofItemAtPath: cacheDirectory.path
        )
        var cacheDir = cacheDirectory
        var rv = URLResourceValues()
        rv.isExcludedFromBackup = true
        try? cacheDir.setResourceValues(rv)
    }

    func keyHash(_ key: String) -> String {
        let digest = SHA256.hash(data: Data(key.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    /// Zero-SHA256 fast memory lookup for smooth 120Hz scrolling.
    func memoryImage(forKey key: String) -> UIImage? {
        memory.object(forKey: key as NSString)
    }

    private static func memoryCost(for image: UIImage) -> Int {
        if let cg = image.cgImage {
            return max(1, cg.bytesPerRow * cg.height)
        }
        let scale = image.scale > 0 ? image.scale : 1
        return max(1, Int(image.size.width * scale * image.size.height * scale * 4))
    }

    func image(forKey key: String) -> UIImage? {
        if let cached = memory.object(forKey: key as NSString) {
            return cached
        }
        let hashed = keyHash(key)
        let candidateURLs = [
            cacheDirectory.appendingPathComponent("\(hashed).heic"),
            cacheDirectory.appendingPathComponent("\(hashed).jpg")
        ]
        var decoded: (url: URL, image: UIImage)?
        for candidate in candidateURLs {
            if let data = try? Data(contentsOf: candidate),
               let image = Self.eagerDecodedImage(from: data) {
                decoded = (candidate, image)
                break
            }
        }
        guard let (url, image) = decoded else {
            return nil
        }
        let cost = Self.memoryCost(for: image)
        memory.setObject(image, forKey: key as NSString, cost: cost)
        ioQueue.async {
            let fm = FileManager.default
            if let attrs = try? fm.attributesOfItem(atPath: url.path),
               let mod = attrs[.modificationDate] as? Date,
               Date().timeIntervalSince(mod) <= 86_400 {
                return
            }
            try? fm.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        }
        return image
    }

    func store(_ image: UIImage, forKey key: String) {
        let cost = Self.memoryCost(for: image)
        memory.setObject(image, forKey: key as NSString, cost: cost)
        ioQueue.async { [weak self] in
            guard let self else { return }
            let hashed = self.keyHash(key)
            let heicURL = self.cacheDirectory.appendingPathComponent("\(hashed).heic")
            let jpgURL = self.cacheDirectory.appendingPathComponent("\(hashed).jpg")
            let writeOptions = Data.WritingOptions([.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            if let encoded = HeaderFirstThumbnailPeeker.encodeCompactThumbnail(image, quality: 0.78) {
                if encoded.isHEIC {
                    try? encoded.data.write(to: heicURL, options: writeOptions)
                    try? self.fileManager.removeItem(at: jpgURL)
                } else {
                    try? encoded.data.write(to: jpgURL, options: writeOptions)
                    try? self.fileManager.removeItem(at: heicURL)
                }
            } else if let jpeg = image.jpegData(compressionQuality: 0.78) {
                try? jpeg.write(to: jpgURL, options: writeOptions)
                try? self.fileManager.removeItem(at: heicURL)
            }
            self.trimIfNeededThrottled()
        }
    }

    func storeMemoryOnly(_ image: UIImage, forKey key: String) {
        let cost = Self.memoryCost(for: image)
        memory.setObject(image, forKey: key as NSString, cost: cost)
    }

    /// Evicts all in-memory thumbnails (including memory-only Crypt thumbnails) without touching disk cache.
    func clearMemoryCache() {
        memory.removeAllObjects()
    }

    func remove(forKey key: String) {
        memory.removeObject(forKey: key as NSString)
        ioQueue.async { [weak self] in
            guard let self else { return }
            let hashed = self.keyHash(key)
            let heicURL = self.cacheDirectory.appendingPathComponent("\(hashed).heic")
            let jpgURL = self.cacheDirectory.appendingPathComponent("\(hashed).jpg")
            try? self.fileManager.removeItem(at: heicURL)
            try? self.fileManager.removeItem(at: jpgURL)
        }
    }

    func diskUsageBytes() -> Int64 {
        ioQueue.sync {
            guard let enumerator = fileManager.enumerator(
                at: cacheDirectory,
                includingPropertiesForKeys: [.fileSizeKey],
                options: [.skipsHiddenFiles]
            ) else {
                return 0
            }
            var total: Int64 = 0
            for case let fileURL as URL in enumerator {
                if let values = try? fileURL.resourceValues(forKeys: [.fileSizeKey]),
                   let size = values.fileSize {
                    total += Int64(size)
                }
            }
            return total
        }
    }

    func clearAll() {
        memory.removeAllObjects()
        ioQueue.async { [weak self] in
            guard let self else { return }
            try? self.fileManager.removeItem(at: self.cacheDirectory)
            self.configureCacheDirectory()
            self.trimLock.withLock {
                self.writesSinceLastTrim = 0
                self.lastTrimDate = Date()
            }
        }
    }

    private static func eagerDecodedImage(from data: Data) -> UIImage? {
        let cfData = data as CFData
        guard let source = CGImageSourceCreateWithData(cfData, [kCGImageSourceShouldCache: false] as CFDictionary) else {
            return UIImage(data: data)
        }
        let opts: [CFString: Any] = [
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailFromImageIfAbsent: false
        ]
        guard let cg = CGImageSourceCreateImageAtIndex(source, 0, opts as CFDictionary) else {
            return UIImage(data: data)
        }
        return UIImage(cgImage: cg)
    }

    private func trimIfNeededThrottled() {
        let now = Date()
        let shouldTrim: Bool = trimLock.withLock {
            writesSinceLastTrim += 1
            let trigger = writesSinceLastTrim >= 20 || now.timeIntervalSince(lastTrimDate) >= 30
            if trigger {
                writesSinceLastTrim = 0
                lastTrimDate = now
            }
            return trigger
        }
        if shouldTrim {
            trimIfNeeded()
        }
    }

    private func trimIfNeeded() {
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        guard let files = try? fileManager.contentsOfDirectory(
            at: cacheDirectory,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles]
        ) else {
            return
        }
        var entries: [(url: URL, date: Date, size: Int64)] = []
        var total: Int64 = 0
        for url in files {
            guard let values = try? url.resourceValues(forKeys: Set(keys)),
                  let size = values.fileSize else { continue }
            let date = values.contentModificationDate ?? .distantPast
            entries.append((url, date, Int64(size)))
            total += Int64(size)
        }
        guard total > maxDiskBytes else { return }
        entries.sort { $0.date < $1.date }
        for entry in entries {
            try? fileManager.removeItem(at: entry.url)
            total -= entry.size
            if total <= maxDiskBytes * 3 / 4 {
                break
            }
        }
    }
}
