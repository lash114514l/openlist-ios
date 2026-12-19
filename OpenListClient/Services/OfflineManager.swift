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

    private let fileManager = FileManager.default
    private let baseDirectory: URL
    private let indexURL: URL
    private var urlSession: URLSession!
    private var taskMap: [Int: (id: String, serverID: UUID, serverName: String, path: String, name: String, ext: String, isVideo: Bool, isImage: Bool)] = [:]
    private var taskObjects: [String: URLSessionDownloadTask] = [:]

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
        task.resume()
    }

    func cancelDownload(id: String) {
        if let task = taskObjects[id] {
            task.cancel()
            taskObjects.removeValue(forKey: id)
        }
        activeDownloads.removeAll { $0.id == id }
    }

    func delete(_ record: OfflineFileRecord) {
        let url = localURL(for: record)
        try? fileManager.removeItem(at: url)
        files.removeAll { $0.id == record.id }
        saveIndex()
    }

    func clearAll() {
        for key in taskObjects.keys {
            taskObjects[key]?.cancel()
        }
        taskObjects.removeAll()
        activeDownloads.removeAll()
        for f in files {
            try? fileManager.removeItem(at: localURL(for: f))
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
        if let data = try? JSONEncoder().encode(files) {
            try? data.write(to: indexURL, options: .atomic)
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
        Task { @MainActor [weak self] in
            guard let self, let meta = self.taskMap[taskID],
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
        let tmpCopy = FileManager.default.temporaryDirectory.appendingPathComponent("ol_dl_\(UUID().uuidString)")
        do {
            try FileManager.default.copyItem(at: location, to: tmpCopy)
        } catch {
            Task { @MainActor [weak self] in
                guard let self, let meta = self.taskMap.removeValue(forKey: taskID) else { return }
                self.taskObjects.removeValue(forKey: meta.id)
                self.activeDownloads.removeAll { $0.id == meta.id }
            }
            return
        }

        Task { @MainActor [weak self] in
            guard let self, let meta = self.taskMap.removeValue(forKey: taskID) else {
                try? FileManager.default.removeItem(at: tmpCopy)
                return
            }
            self.taskObjects.removeValue(forKey: meta.id)
            self.activeDownloads.removeAll { $0.id == meta.id }

            let filename = Self.hashedFilename(id: meta.id, ext: meta.ext)
            let dest = self.baseDirectory.appendingPathComponent(filename)
            try? self.fileManager.removeItem(at: dest)
            do {
                try self.fileManager.moveItem(at: tmpCopy, to: dest)
                let attrs = try? self.fileManager.attributesOfItem(atPath: dest.path)
                let size = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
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
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            } catch {
                try? self.fileManager.removeItem(at: tmpCopy)
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard error != nil else { return }
        let taskID = task.taskIdentifier
        Task { @MainActor [weak self] in
            guard let self, let meta = self.taskMap.removeValue(forKey: taskID) else { return }
            self.taskObjects.removeValue(forKey: meta.id)
            self.activeDownloads.removeAll { $0.id == meta.id }
        }
    }
}
