import UIKit
import CryptoKit

final class DiskImageCache {
    static let shared = DiskImageCache()

    private let memory = NSCache<NSString, UIImage>()
    private let fileManager = FileManager.default
    private let cacheDirectory: URL
    private let ioQueue = DispatchQueue(label: "com.openlistclient.diskcache", qos: .utility)
    private let maxDiskBytes: Int64 = 200 * 1024 * 1024 // 200 MB

    private init() {
        memory.countLimit = 300
        memory.totalCostLimit = 80 * 1024 * 1024
        let caches = fileManager.urls(for: .cachesDirectory, in: .userDomainMask).first!
        cacheDirectory = caches.appendingPathComponent("OpenListThumbCache", isDirectory: true)
        try? fileManager.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)
    }

    func keyHash(_ key: String) -> String {
        let digest = SHA256.hash(data: Data(key.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    func memoryImage(forKey key: String) -> UIImage? {
        let hashed = keyHash(key)
        return memory.object(forKey: hashed as NSString)
    }

    func image(forKey key: String) -> UIImage? {
        let hashed = keyHash(key)
        if let cached = memory.object(forKey: hashed as NSString) {
            return cached
        }
        let url = cacheDirectory.appendingPathComponent("\(hashed).jpg")
        guard let data = try? Data(contentsOf: url),
              let image = UIImage(data: data) else {
            return nil
        }
        let cost = Int(image.size.width * image.size.height * 4)
        memory.setObject(image, forKey: hashed as NSString, cost: cost)
        return image
    }

    func store(_ image: UIImage, forKey key: String) {
        let hashed = keyHash(key)
        let cost = Int(image.size.width * image.size.height * 4)
        memory.setObject(image, forKey: hashed as NSString, cost: cost)
        let url = cacheDirectory.appendingPathComponent("\(hashed).jpg")
        ioQueue.async { [weak self] in
            guard let self else { return }
            if let jpeg = image.jpegData(compressionQuality: 0.82) {
                try? jpeg.write(to: url, options: .atomic)
            }
            self.trimIfNeeded()
        }
    }

    func remove(forKey key: String) {
        let hashed = keyHash(key)
        memory.removeObject(forKey: hashed as NSString)
        let url = cacheDirectory.appendingPathComponent("\(hashed).jpg")
        ioQueue.async { [weak self] in
            try? self?.fileManager.removeItem(at: url)
        }
    }

    func diskUsageBytes() -> Int64 {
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

    func clearAll() {
        memory.removeAllObjects()
        ioQueue.async { [weak self] in
            guard let self else { return }
            try? self.fileManager.removeItem(at: self.cacheDirectory)
            try? self.fileManager.createDirectory(at: self.cacheDirectory, withIntermediateDirectories: true)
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
            if total <= (maxDiskBytes * 3) / 4 { break }
        }
    }
}
