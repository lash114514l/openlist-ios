import Foundation
import CryptoKit
import SwiftUI

struct OfflineFileRecord: Identifiable, Codable, Equatable {
    var id: String { "\(serverID.uuidString)|\(path)" }
    let serverID: UUID
    let serverName: String
    let path: String
    let name: String
    let fileExtension: String
    let localFileName: String
    let isVideo: Bool
    let isImage: Bool
    let sizeBytes: Int64
    let downloadedAt: Date
}

struct ActiveDownloadTask: Identifiable {
    let id: String
    let name: String
    let isVideo: Bool
    var progress: Double
    var bytesWritten: Int64
    var totalBytes: Int64
    var errorMessage: String?
}

@MainActor
final class OfflineManager: NSObject, ObservableObject, URLSessionDownloadDelegate {
    static let shared = OfflineManager()

    @Published var files: [OfflineFileRecord] = []
    @Published var activeDownloads: [ActiveDownloadTask] = []
    @Published var lastErrorMessage: String?

    private let fileManager = FileManager.default
    private let baseDirectory: URL
    private let indexURL: URL
    private let ioQueue = DispatchQueue(label: "com.openlistclient.offlineio", qos: .utility)
    private let progressThrottle = ProgressThrottle(minInterval: 0.12)
    private var urlSession: URLSession!
    private var taskMap: [Int: (id: String, serverID: UUID, serverName: String, path: String, name: String, ext: String, isVideo: Bool, isImage: Bool)] = [:]
    private var taskObjects: [String: URLSessionDownloadTask] = [:]
    private var cryptTasks: [String: Task<Void, Never>] = [:]

    private override init() {
        let docs = fileManager.urls(for: .documentDirectory, in: .userDomainMask).first!
        baseDirectory = docs.appendingPathComponent("OfflineMedia", isDirectory: true)
        indexURL = baseDirectory.appendingPathComponent("index.json")
        super.init()
        try? fileManager.createDirectory(at: baseDirectory, withIntermediateDirectories: true)
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 3600
        urlSession = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)
        loadIndex()
    }

    func localURL(serverID: UUID, path: String) -> URL? {
        let key = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        guard let record = files.first(where: { $0.id == key }) else { return nil }
        let url = baseDirectory.appendingPathComponent(record.localFileName)
        return fileManager.fileExists(atPath: url.path) ? url : nil
    }

    func localURL(for record: OfflineFileRecord) -> URL {
        baseDirectory.appendingPathComponent(record.localFileName)
    }

    func isDownloaded(serverID: UUID, path: String) -> Bool {
        localURL(serverID: serverID, path: path) != nil
    }

    func isDownloading(serverID: UUID, path: String) -> Bool {
        let key = "\(serverID.uuidString)|\(PathUtils.normalizePath(path))"
        return activeDownloads.contains(where: { $0.id == key })
    }

    func enqueue(
        server: ServerConfig,
        path: String,
        object: OpenListObject,
        remoteURL: URL,
        token: String?
    ) {
        let normalized = PathUtils.normalizePath(path)
        let key = "\(server.id.uuidString)|\(normalized)"
        guard !isDownloaded(serverID: server.id, path: normalized),
              !activeDownloads.contains(where: { $0.id == key }) else {
            return
        }

        var request = URLRequest(url: remoteURL)
        if let token, !token.isEmpty, let base = server.baseURL, PathUtils.isSameOrigin(remoteURL, base) {
            request.setValue(token, forHTTPHeaderField: "Authorization")
        }
        let task = urlSession.downloadTask(with: request)
        let ext = object.fileExtension.isEmpty ? (object.isVideo ? "mp4" : "bin") : object.fileExtension
        taskMap[task.taskIdentifier] = (key, server.id, server.displayName, normalized, object.name, ext, object.isVideo, object.isImage)
        taskObjects[key] = task
        activeDownloads.append(ActiveDownloadTask(
            id: key,
            name: object.name,
            isVideo: object.isVideo,
            progress: 0,
            bytesWritten: 0,
            totalBytes: object.size,
            errorMessage: nil
        ))
        AppLogger.shared.info("Offline", "Enqueue name=\(object.name) path=\(normalized) url=\(AppLogger.safeURLString(remoteURL))")
        task.resume()
    }

    func enqueueCryptDirect(
        server: ServerConfig,
        path: String,
        object: OpenListObject,
        cryptContext: CryptDirectContext
    ) {
        let normalized = PathUtils.normalizePath(path)
        let key = "\(server.id.uuidString)|\(normalized)"
        guard !isDownloaded(serverID: server.id, path: normalized),
              !activeDownloads.contains(where: { $0.id == key }) else {
            return
        }
        let ext = object.fileExtension.isEmpty ? (object.isVideo ? "mp4" : "bin") : object.fileExtension
        let filename = Self.hashedFilename(id: key, ext: ext)
        let dest = baseDirectory.appendingPathComponent(filename)
        activeDownloads.append(ActiveDownloadTask(
            id: key,
            name: object.name,
            isVideo: object.isVideo,
            progress: 0,
            bytesWritten: 0,
            totalBytes: object.size,
            errorMessage: nil
        ))
        AppLogger.shared.info("Offline", "Enqueue Crypt direct name=\(object.name) path=\(normalized)")

        let serverID = server.id
        let serverName = server.displayName
        let objName = object.name
        let isVideo = object.isVideo
        let isImage = object.isImage
        let throttle = ProgressThrottle(minInterval: 0.15)
        let task = Task { [weak self] in
            do {
                let bytes = try await CryptLocalProxyServer.shared.downloadDecryptedToFile(
                    server: cryptContext.server,
                    adminToken: cryptContext.adminToken,
                    virtualPath: normalized,
                    filename: objName,
                    destinationURL: dest,
                    profile: cryptContext.profile,
                    password: cryptContext.password,
                    salt: cryptContext.salt,
                    onProgress: { written, total in
                        let force = total > 0 && written >= total
                        guard throttle.shouldEmit(taskID: 1, force: force) else { return }
                        Task { @MainActor [weak self] in
                            guard let self,
                                  let idx = self.activeDownloads.firstIndex(where: { $0.id == key }) else { return }
                            self.activeDownloads[idx].bytesWritten = written
                            if total > 0 {
                                self.activeDownloads[idx].totalBytes = total
                                self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(written) / Double(total)))
                            }
                        }
                    }
                )
                guard !Task.isCancelled else {
                    try? FileManager.default.removeItem(at: dest)
                    return
                }
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    self.cryptTasks.removeValue(forKey: key)
                    self.activeDownloads.removeAll { $0.id == key }
                    let record = OfflineFileRecord(
                        serverID: serverID,
                        serverName: serverName,
                        path: normalized,
                        name: objName,
                        fileExtension: ext,
                        localFileName: filename,
                        isVideo: isVideo,
                        isImage: isImage,
                        sizeBytes: bytes,
                        downloadedAt: Date()
                    )
                    self.files.removeAll { $0.id == record.id }
                    self.files.insert(record, at: 0)
                    self.saveIndex()
                    AppLogger.shared.info("Offline", "Crypt direct complete name=\(objName) bytes=\(bytes)")
                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                }
            } catch {
                try? FileManager.default.removeItem(at: dest)
                let cancelled = Task.isCancelled || (error is CancellationError)
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    self.cryptTasks.removeValue(forKey: key)
                    self.activeDownloads.removeAll { $0.id == key }
                    if !cancelled {
                        self.lastErrorMessage = "「\(objName)」直连解密下载失败：\(error.localizedDescription)"
                        AppLogger.shared.error("Offline", "Crypt direct error name=\(objName): \(error.localizedDescription)")
                    }
                }
            }
        }
        cryptTasks[key] = task
    }

    func cancelDownload(id: String) {
        if let ct = cryptTasks.removeValue(forKey: id) {
            ct.cancel()
        }
        if let task = taskObjects.removeValue(forKey: id) {
            progressThrottle.clear(taskID: task.taskIdentifier)
            task.cancel()
        }
        activeDownloads.removeAll { $0.id == id }
    }

    func delete(_ record: OfflineFileRecord) {
        let url = localURL(for: record)
        ioQueue.async {
            try? FileManager.default.removeItem(at: url)
        }
        files.removeAll { $0.id == record.id }
        saveIndex()
    }

    func clearAll() {
        for ct in cryptTasks.values {
            ct.cancel()
        }
        cryptTasks.removeAll()
        for task in taskObjects.values {
            task.cancel()
        }
        taskObjects.removeAll()
        progressThrottle.clearAll()
        activeDownloads.removeAll()
        let urls = files.map { localURL(for: $0) }
        ioQueue.async {
            for url in urls {
                try? FileManager.default.removeItem(at: url)
            }
        }
        files.removeAll()
        saveIndex()
    }

    func totalDiskBytes() -> Int64 {
        files.reduce(0) { $0 + $1.sizeBytes }
    }

    private func loadIndex() {
        guard let data = try? Data(contentsOf: indexURL),
              let decoded = try? JSONDecoder().decode([OfflineFileRecord].self, from: data) else {
            return
        }
        files = decoded.filter { fileManager.fileExists(atPath: baseDirectory.appendingPathComponent($0.localFileName).path) }
    }

    private func saveIndex() {
        let snapshot = files
        let destination = indexURL
        ioQueue.async {
            if let data = try? JSONEncoder().encode(snapshot) {
                try? data.write(to: destination, options: .atomic)
            }
        }
    }

    private static func hashedFilename(id: String, ext: String) -> String {
        let digest = SHA256.hash(data: Data(id.utf8)).map { String(format: "%02x", $0) }.joined()
        return "\(digest).\(ext)"
    }

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        let taskID = downloadTask.taskIdentifier
        let force = totalBytesExpectedToWrite > 0 && totalBytesWritten >= totalBytesExpectedToWrite
        guard progressThrottle.shouldEmit(taskID: taskID, force: force) else { return }
        Task { @MainActor [weak self] in
            guard let self,
                  let meta = self.taskMap[taskID],
                  self.taskObjects[meta.id]?.taskIdentifier == taskID,
                  let idx = self.activeDownloads.firstIndex(where: { $0.id == meta.id }) else { return }
            let denom = totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : self.activeDownloads[idx].totalBytes
            self.activeDownloads[idx].bytesWritten = totalBytesWritten
            if denom > 0 {
                self.activeDownloads[idx].totalBytes = denom
                self.activeDownloads[idx].progress = min(1.0, max(0.0, Double(totalBytesWritten) / Double(denom)))
            }
        }
    }

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        let taskID = downloadTask.taskIdentifier
        progressThrottle.clear(taskID: taskID)

        if let http = downloadTask.response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            let status = http.statusCode
            Task { @MainActor [weak self] in
                guard let self, let meta = self.taskMap.removeValue(forKey: taskID) else { return }
                if self.taskObjects[meta.id]?.taskIdentifier == taskID {
                    self.taskObjects.removeValue(forKey: meta.id)
                    self.activeDownloads.removeAll { $0.id == meta.id }
                    self.lastErrorMessage = "「\(meta.name)」下载失败（HTTP \(status)）"
                    AppLogger.shared.error("Offline", "HTTP \(status) name=\(meta.name) path=\(meta.path)")
                }
            }
            return
        }

        let tmpCopy = FileManager.default.temporaryDirectory.appendingPathComponent("ol_dl_\(UUID().uuidString)")
        do {
            try FileManager.default.moveItem(at: location, to: tmpCopy)
        } catch {
            do {
                try FileManager.default.copyItem(at: location, to: tmpCopy)
            } catch {
                Task { @MainActor [weak self] in
                    guard let self, let meta = self.taskMap.removeValue(forKey: taskID) else { return }
                    if self.taskObjects[meta.id]?.taskIdentifier == taskID {
                        self.taskObjects.removeValue(forKey: meta.id)
                        self.activeDownloads.removeAll { $0.id == meta.id }
                        self.lastErrorMessage = "「\(meta.name)」保存临时文件失败：\(error.localizedDescription)"
                    }
                }
                return
            }
        }

        Task { @MainActor [weak self] in
            guard let self, let meta = self.taskMap.removeValue(forKey: taskID) else {
                try? FileManager.default.removeItem(at: tmpCopy)
                return
            }
            guard self.taskObjects[meta.id]?.taskIdentifier == taskID else {
                try? FileManager.default.removeItem(at: tmpCopy)
                return
            }
            self.taskObjects.removeValue(forKey: meta.id)
            self.activeDownloads.removeAll { $0.id == meta.id }

            let filename = Self.hashedFilename(id: meta.id, ext: meta.ext)
            let dest = self.baseDirectory.appendingPathComponent(filename)
            let moveResult = await Task.detached(priority: .utility) { () -> Result<Int64, Error> in
                let fm = FileManager.default
                try? fm.removeItem(at: dest)
                do {
                    try fm.moveItem(at: tmpCopy, to: dest)
                    let attrs = try? fm.attributesOfItem(atPath: dest.path)
                    let size = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
                    return .success(size)
                } catch {
                    try? fm.removeItem(at: tmpCopy)
                    return .failure(error)
                }
            }.value

            switch moveResult {
            case .success(let size):
                let record = OfflineFileRecord(
                    serverID: meta.serverID,
                    serverName: meta.serverName,
                    path: meta.path,
                    name: meta.name,
                    fileExtension: meta.ext,
                    localFileName: filename,
                    isVideo: meta.isVideo,
                    isImage: meta.isImage,
                    sizeBytes: size,
                    downloadedAt: Date()
                )
                self.files.removeAll { $0.id == record.id }
                self.files.insert(record, at: 0)
                self.saveIndex()
                AppLogger.shared.info("Offline", "Download complete name=\(meta.name) bytes=\(size)")
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            case .failure(let error):
                self.lastErrorMessage = "「\(meta.name)」写入离线目录失败：\(error.localizedDescription)"
                AppLogger.shared.error("Offline", "Move failed name=\(meta.name): \(error.localizedDescription)")
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let taskID = task.taskIdentifier
        progressThrottle.clear(taskID: taskID)
        guard let error else { return }
        let isCancelled = (error as NSError).code == NSURLErrorCancelled
        Task { @MainActor [weak self] in
            guard let self, let meta = self.taskMap.removeValue(forKey: taskID) else { return }
            if self.taskObjects[meta.id]?.taskIdentifier == taskID {
                self.taskObjects.removeValue(forKey: meta.id)
                self.activeDownloads.removeAll { $0.id == meta.id }
                if !isCancelled {
                    self.lastErrorMessage = "「\(meta.name)」下载失败：\(error.localizedDescription)"
                    AppLogger.shared.error("Offline", "Download error name=\(meta.name): \(error.localizedDescription)")
                }
            }
        }
    }
}
