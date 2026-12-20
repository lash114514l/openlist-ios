import Foundation
import CryptoKit
import UIKit

final class PreviewFileCache {
    static let shared = PreviewFileCache()

    private let fileManager = FileManager.default
    private let cacheDirectory: URL
    private let maxDiskBytes: Int64 = 150 * 1024 * 1024 // 150 MB LRU

    private init() {
        let caches = fileManager.urls(for: .cachesDirectory, in: .userDomainMask).first!
        cacheDirectory = caches.appendingPathComponent("OpenListPreviewCache", isDirectory: true)
        try? fileManager.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)
    }

    func cachedFileURL(key: String, originalFilename: String) -> URL? {
        let url = destinationURL(key: key, originalFilename: originalFilename)
        guard fileManager.fileExists(atPath: url.path) else { return nil }
        try? fileManager.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return url
    }

    func destinationURL(key: String, originalFilename: String) -> URL {
        let digest = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        let ext = PathUtils.fileExtension(of: originalFilename)
        let safeName = ext.isEmpty ? digest : "\(digest).\(ext)"
        return cacheDirectory.appendingPathComponent(safeName)
    }

    func storeDownloadedTempFile(_ tempURL: URL, key: String, originalFilename: String) throws -> URL {
        let dest = destinationURL(key: key, originalFilename: originalFilename)
        try? fileManager.removeItem(at: dest)
        try fileManager.moveItem(at: tempURL, to: dest)
        trimIfNeeded()
        return dest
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
        try? fileManager.removeItem(at: cacheDirectory)
        try? fileManager.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)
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
            entries.append((url, values.contentModificationDate ?? .distantPast, Int64(size)))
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

/// Download helper with live progress for document/PDF/QuickLook previews.
@MainActor
final class PreviewDownloader: NSObject, ObservableObject, URLSessionDownloadDelegate {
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
        let s = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)
        session = s
        var req = URLRequest(url: url)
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

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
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

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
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
                if case .success(let stored) = storeResult {
                    try? FileManager.default.removeItem(at: stored)
                }
                return
            }
            self.finish(storeResult)
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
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
