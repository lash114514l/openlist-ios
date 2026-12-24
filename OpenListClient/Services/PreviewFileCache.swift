import Foundation
import CryptoKit
import UIKit

final class PreviewFileCache {
    static let shared = PreviewFileCache()

    private let fileManager = FileManager.default
    private let cacheDirectory: URL
    let cryptTempDirectory: URL
    private let ioQueue = DispatchQueue(label: "com.openlistclient.previewcache", qos: .utility)
    private let maxDiskBytes: Int64 = 150 * 1024 * 1024 // 150 MB LRU

    private init() {
        let caches = fileManager.urls(for: .cachesDirectory, in: .userDomainMask).first!
        cacheDirectory = caches.appendingPathComponent("OpenListPreviewCache", isDirectory: true)
        cryptTempDirectory = fileManager.temporaryDirectory.appendingPathComponent("OpenListCryptTmp", isDirectory: true)
        configureProtectedDirectory(cacheDirectory)
        // Clean any orphaned ephemeral Crypt preview files left from prior runs/crashes on launch.
        purgeCryptTempDirectoryLocked()
    }

    private func configureProtectedDirectory(_ dir: URL) {
        try? fileManager.createDirectory(
            at: dir,
            withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
        )
        try? fileManager.setAttributes(
            [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
            ofItemAtPath: dir.path
        )
        var mutableDir = dir
        var rv = URLResourceValues()
        rv.isExcludedFromBackup = true
        try? mutableDir.setResourceValues(rv)
    }

    private func purgeCryptTempDirectoryLocked() {
        try? fileManager.removeItem(at: cryptTempDirectory)
        configureProtectedDirectory(cryptTempDirectory)
    }

    /// Extracts a safe leaf filename by stripping path separators (`/`, `\`), NUL/control characters,
    /// and `..` traversal sequences, falling back to `"file"` when empty.
    static func sanitizeFilename(_ rawName: String) -> String {
        let noControlScalars = rawName.unicodeScalars.filter { scalar in
            scalar.value >= 0x20
                && scalar.value != 0x7F
                && !CharacterSet.controlCharacters.contains(scalar)
        }
        let cleanedInput = String(String.UnicodeScalarView(noControlScalars))
            .replacingOccurrences(of: "\\", with: "/")

        let components = cleanedInput
            .split(separator: "/", omittingEmptySubsequences: true)
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        guard let rawLeaf = components.last else {
            return "file"
        }
        if rawLeaf == "." || rawLeaf == ".." {
            return "file"
        }

        var leaf = rawLeaf
            .replacingOccurrences(of: "/", with: "")
            .replacingOccurrences(of: "\\", with: "")
            .replacingOccurrences(of: "\0", with: "")
        while leaf.contains("..") {
            leaf = leaf.replacingOccurrences(of: "..", with: "")
        }
        leaf = leaf.trimmingCharacters(in: .whitespacesAndNewlines)
        while leaf.hasPrefix(".") {
            leaf.removeFirst()
        }
        leaf = leaf.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !leaf.isEmpty, leaf != ".", leaf != ".." else {
            return "file"
        }

        // Guard against filesystem NAME_MAX (255 bytes) while preserving extension when possible.
        if leaf.utf8.count > 200 {
            let ext = PathUtils.fileExtension(of: leaf)
            if !ext.isEmpty && ext.utf8.count <= 16 {
                let suffix = ".\(ext)"
                let maxStemBytes = max(1, 200 - suffix.utf8.count)
                var stem = String(leaf.dropLast(suffix.count))
                while stem.utf8.count > maxStemBytes, !stem.isEmpty {
                    stem.removeLast()
                }
                let candidate = (stem.isEmpty ? "file" : stem) + suffix
                return candidate
            }
            var truncated = leaf
            while truncated.utf8.count > 200, !truncated.isEmpty {
                truncated.removeLast()
            }
            return truncated.isEmpty ? "file" : truncated
        }
        return leaf
    }

    /// Creates a unique ephemeral file URL inside `cryptTempDirectory` with a sanitized leaf filename.
    /// Decrypted Crypt previews must use this instead of the persistent LRU `OpenListPreviewCache`.
    func makeEphemeralCryptURL(fileName: String) throws -> URL {
        let safeLeaf = Self.sanitizeFilename(fileName)
        return try ioQueue.sync {
            configureProtectedDirectory(cryptTempDirectory)
            let subDir = cryptTempDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
            try fileManager.createDirectory(
                at: subDir,
                withIntermediateDirectories: true,
                attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
            )
            let candidate = subDir.appendingPathComponent(safeLeaf, isDirectory: false)
            let rootPath = cryptTempDirectory.standardizedFileURL.path
            let candidatePath = candidate.standardizedFileURL.path
            guard candidatePath.hasPrefix(rootPath + "/") else {
                try? fileManager.removeItem(at: subDir)
                throw CocoaError(.fileWriteInvalidFileName)
            }
            return candidate
        }
    }

    /// Alias matching Wave 0 contract naming (`makeEphemeralCryptTempFile(sanitizedName:)`).
    func makeEphemeralCryptTempFile(sanitizedName: String) throws -> URL {
        try makeEphemeralCryptURL(fileName: sanitizedName)
    }

    /// Removes a single ephemeral Crypt temp file (and its unique UUID parent directory if inside `cryptTempDirectory`).
    func removeEphemeralFile(at url: URL?) {
        guard let url else { return }
        let rootPath = cryptTempDirectory.standardizedFileURL.path
        let targetPath = url.standardizedFileURL.path
        guard targetPath.hasPrefix(rootPath + "/") else { return }
        ioQueue.sync {
            try? fileManager.removeItem(at: url)
            let parent = url.deletingLastPathComponent().standardizedFileURL
            if parent.deletingLastPathComponent().standardizedFileURL.path == rootPath {
                try? fileManager.removeItem(at: parent)
            }
        }
    }

    /// Convenience unlabeled overload matching Wave 0 contract naming (`removeEphemeralFile(_:)`).
    func removeEphemeralFile(_ url: URL?) {
        removeEphemeralFile(at: url)
    }

    /// Immediately removes all ephemeral Crypt temp files (invoked on AppLock lock, app launch, and cache clear).
    func purgeCryptTempFiles() {
        ioQueue.sync {
            purgeCryptTempDirectoryLocked()
        }
    }

    func cachedFileURL(key: String, originalFilename: String) -> URL? {
        let url = destinationURL(key: key, originalFilename: originalFilename)
        let exists = ioQueue.sync { fileManager.fileExists(atPath: url.path) }
        guard exists else { return nil }
        ioQueue.async {
            try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        }
        return url
    }

    func destinationURL(key: String, originalFilename: String) -> URL {
        let digest = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        let safeOriginal = Self.sanitizeFilename(originalFilename)
        let rawExt = PathUtils.fileExtension(of: safeOriginal)
        let safeExt = (rawExt.count <= 16 && rawExt.unicodeScalars.allSatisfy { CharacterSet.alphanumerics.contains($0) })
            ? rawExt
            : ""
        let safeName = safeExt.isEmpty ? digest : "\(digest).\(safeExt)"
        return cacheDirectory.appendingPathComponent(safeName)
    }

    func storeDownloadedTempFile(_ tempURL: URL, key: String, originalFilename: String) throws -> URL {
        let dest = destinationURL(key: key, originalFilename: originalFilename)
        try ioQueue.sync {
            if !fileManager.fileExists(atPath: cacheDirectory.path) {
                configureProtectedDirectory(cacheDirectory)
            }
            try? fileManager.removeItem(at: dest)
            try fileManager.moveItem(at: tempURL, to: dest)
            try? fileManager.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: dest.path
            )
            trimIfNeeded(excluding: dest)
        }
        return dest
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
        ioQueue.async { [weak self] in
            guard let self else { return }
            try? self.fileManager.removeItem(at: self.cacheDirectory)
            self.configureProtectedDirectory(self.cacheDirectory)
            self.purgeCryptTempDirectoryLocked()
        }
    }

    private func trimIfNeeded(excluding protectedURL: URL? = nil) {
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        guard let files = try? fileManager.contentsOfDirectory(
            at: cacheDirectory,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles]
        ) else {
            return
        }
        let protectedPath = protectedURL?.standardizedFileURL.path
        var entries: [(url: URL, date: Date, size: Int64)] = []
        var total: Int64 = 0
        for url in files {
            guard let values = try? url.resourceValues(forKeys: Set(keys)),
                  let size = values.fileSize else { continue }
            entries.append((url, values.contentModificationDate ?? .distantPast, Int64(size)))
            total += Int64(size)
        }
        guard total > maxDiskBytes else { return }
        entries.sort { $0.date < $1.date }
        for entry in entries {
            if let protectedPath, entry.url.standardizedFileURL.path == protectedPath {
                continue
            }
            try? fileManager.removeItem(at: entry.url)
            total -= entry.size
            if total <= (maxDiskBytes * 3) / 4 { break }
        }
    }
}

/// Thread-safe throttle for high-frequency URLSessionDownloadDelegate progress callbacks.
final class ProgressThrottle: @unchecked Sendable {
    private let lock = NSLock()
    private var timestamps: [Int: CFTimeInterval] = [:]
    private let minInterval: CFTimeInterval

    init(minInterval: CFTimeInterval = 0.12) {
        self.minInterval = minInterval
    }

    func shouldEmit(taskID: Int, force: Bool = false) -> Bool {
        let now = CFAbsoluteTimeGetCurrent()
        lock.lock()
        defer { lock.unlock() }
        if force {
            timestamps.removeValue(forKey: taskID)
            return true
        }
        if let last = timestamps[taskID], now - last < minInterval {
            return false
        }
        timestamps[taskID] = now
        return true
    }

    func clear(taskID: Int) {
        lock.lock()
        timestamps.removeValue(forKey: taskID)
        lock.unlock()
    }

    func clearAll() {
        lock.lock()
        timestamps.removeAll()
        lock.unlock()
    }
}

private final class PreviewDownloadDelegateProxy: NSObject, URLSessionDownloadDelegate {
    weak var owner: PreviewDownloader?

    init(owner: PreviewDownloader) {
        self.owner = owner
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        guard let owner else {
            session.invalidateAndCancel()
            return
        }
        owner.handleDidWriteData(
            downloadTask: downloadTask,
            bytesWritten: bytesWritten,
            totalBytesWritten: totalBytesWritten,
            totalBytesExpectedToWrite: totalBytesExpectedToWrite
        )
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        guard let owner else {
            session.invalidateAndCancel()
            return
        }
        owner.handleDidFinishDownloading(downloadTask: downloadTask, location: location)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let owner else {
            session.invalidateAndCancel()
            return
        }
        owner.handleDidComplete(task: task, error: error)
    }
}

/// Download helper with live progress for document/PDF/QuickLook previews.
@MainActor
final class PreviewDownloader: NSObject, ObservableObject {
    @Published var isDownloading: Bool = false
    @Published var progress: Double = 0
    @Published var bytesWritten: Int64 = 0
    @Published var totalBytes: Int64 = 0

    private var session: URLSession?
    private var task: URLSessionDownloadTask?
    private var cacheKey: String = ""
    private var originalFilename: String = ""
    private var completion: ((Result<URL, Error>) -> Void)?
    private let progressThrottle = ProgressThrottle(minInterval: 0.12)
    private var backgroundTaskID: UIBackgroundTaskIdentifier = .invalid

    func fetch(
        key: String,
        originalFilename: String,
        url: URL,
        serverBase: URL,
        token: String?,
        completion: @escaping (Result<URL, Error>) -> Void
    ) {
        if let cached = PreviewFileCache.shared.cachedFileURL(key: key, originalFilename: originalFilename) {
            completion(.success(cached))
            return
        }
        cancel()
        self.cacheKey = key
        self.originalFilename = originalFilename
        self.completion = completion
        isDownloading = true
        progress = 0
        bytesWritten = 0
        totalBytes = 0

        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 300
        cfg.urlCache = nil
        cfg.requestCachePolicy = .reloadIgnoringLocalCacheData
        let proxy = PreviewDownloadDelegateProxy(owner: self)
        let s = URLSession(configuration: cfg, delegate: proxy, delegateQueue: nil)
        session = s
        var req = URLRequest(url: url)
        req.cachePolicy = .reloadIgnoringLocalCacheData
        if let token, !token.isEmpty, PathUtils.isSameOrigin(url, serverBase) {
            req.setValue(token, forHTTPHeaderField: "Authorization")
        }
        let t = s.downloadTask(with: req)
        task = t
        backgroundTaskID = UIApplication.shared.beginBackgroundTask(withName: "OpenListPreviewDownload") { [weak self] in
            Task { @MainActor [weak self] in
                self?.endBackgroundTask()
            }
        }
        t.resume()
    }

    func cancel() {
        task?.cancel()
        task = nil
        progressThrottle.clearAll()
        session?.invalidateAndCancel()
        session = nil
        isDownloading = false
        completion = nil
        endBackgroundTask()
    }

    private func endBackgroundTask() {
        guard backgroundTaskID != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTaskID)
        backgroundTaskID = .invalid
    }

    nonisolated fileprivate func handleDidWriteData(
        downloadTask: URLSessionDownloadTask,
        bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        let force = totalBytesExpectedToWrite > 0 && totalBytesWritten >= totalBytesExpectedToWrite
        guard progressThrottle.shouldEmit(taskID: downloadTask.taskIdentifier, force: force) else { return }
        Task { @MainActor [weak self] in
            guard let self, self.task === downloadTask else { return }
            self.bytesWritten = totalBytesWritten
            if totalBytesExpectedToWrite > 0 {
                self.totalBytes = totalBytesExpectedToWrite
                self.progress = min(1.0, max(0.0, Double(totalBytesWritten) / Double(totalBytesExpectedToWrite)))
            }
        }
    }

    nonisolated fileprivate func handleDidFinishDownloading(
        downloadTask: URLSessionDownloadTask,
        location: URL
    ) {
        progressThrottle.clear(taskID: downloadTask.taskIdentifier)
        if let http = downloadTask.response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            let err = OpenListAPIError.httpStatus(http.statusCode, "下载失败")
            Task { @MainActor [weak self] in
                guard let self, self.task === downloadTask else { return }
                self.finish(.failure(err))
            }
            return
        }

        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("ol_prev_\(UUID().uuidString)")
        do {
            try FileManager.default.moveItem(at: location, to: tmp)
        } catch {
            do {
                try FileManager.default.copyItem(at: location, to: tmp)
            } catch {
                Task { @MainActor [weak self] in
                    guard let self, self.task === downloadTask else { return }
                    self.finish(.failure(error))
                }
                return
            }
        }

        Task { @MainActor [weak self] in
            guard let self, self.task === downloadTask else {
                try? FileManager.default.removeItem(at: tmp)
                return
            }
            let key = self.cacheKey
            let filename = self.originalFilename
            let storeResult = await Task.detached(priority: .utility) { () -> Result<URL, Error> in
                do {
                    let stored = try PreviewFileCache.shared.storeDownloadedTempFile(
                        tmp,
                        key: key,
                        originalFilename: filename
                    )
                    return .success(stored)
                } catch {
                    try? FileManager.default.removeItem(at: tmp)
                    return .failure(error)
                }
            }.value
            guard self.task === downloadTask else {
                // Keep freshly stored preview file in cache so reopening is instant.
                return
            }
            self.finish(storeResult)
        }
    }

    nonisolated fileprivate func handleDidComplete(task: URLSessionTask, error: Error?) {
        progressThrottle.clear(taskID: task.taskIdentifier)
        guard let error else { return }
        if (error as NSError).code == NSURLErrorCancelled { return }
        Task { @MainActor [weak self] in
            guard let self, self.task === task else { return }
            self.finish(.failure(error))
        }
    }

    private func finish(_ result: Result<URL, Error>) {
        let cb = completion
        task = nil
        session?.finishTasksAndInvalidate()
        session = nil
        isDownloading = false
        completion = nil
        endBackgroundTask()
        cb?(result)
    }
}
