import Foundation

struct WatchHistoryItem: Identifiable, Codable, Equatable {
    var id: String { "\(serverID.uuidString)|\(path)" }
    let serverID: UUID
    let serverName: String
    let path: String
    let name: String
    let size: Int64
    let isVideo: Bool
    var thumb: String
    var sign: String
    var positionSeconds: Double
    var durationSeconds: Double
    var lastOpenedAt: Date

    var progressRatio: Double {
        guard durationSeconds > 1 else { return 0 }
        return min(1.0, max(0.0, positionSeconds / durationSeconds))
    }

    var shouldOfferResume: Bool {
        isVideo && positionSeconds >= 5 && (durationSeconds <= 0 || progressRatio < 0.95)
    }

    func toObject() -> OpenListObject {
        let leaf = (path as NSString).lastPathComponent
        let raw = (!leaf.isEmpty && leaf != name) ? leaf : nil
        return OpenListObject(
            name: name,
            size: size,
            isDir: false,
            modified: lastOpenedAt,
            created: lastOpenedAt,
            sign: sign,
            thumb: thumb,
            type: isVideo ? OpenListFileKind.video.rawValue : OpenListFileKind.image.rawValue,
            rawName: raw
        )
    }
}

struct FavoriteItem: Identifiable, Codable, Equatable {
    var id: String { "\(serverID.uuidString)|\(isFolder ? "D" : "F")|\(path)" }
    let serverID: UUID
    let serverName: String
    let path: String
    let name: String
    let size: Int64
    let isFolder: Bool
    let isVideo: Bool
    let isImage: Bool
    var thumb: String
    var sign: String
    var addedAt: Date

    func toObject() -> OpenListObject {
        let kind: Int
        if isFolder {
            kind = OpenListFileKind.folder.rawValue
        } else if isVideo {
            kind = OpenListFileKind.video.rawValue
        } else if isImage {
            kind = OpenListFileKind.image.rawValue
        } else {
            kind = OpenListFileKind.unknown.rawValue
        }
        let leaf = (path as NSString).lastPathComponent
        let raw = (!leaf.isEmpty && leaf != name) ? leaf : nil
        return OpenListObject(
            name: name,
            size: size,
            isDir: isFolder,
            modified: addedAt,
            created: addedAt,
            sign: sign,
            thumb: thumb,
            type: kind,
            rawName: raw
        )
    }
}
