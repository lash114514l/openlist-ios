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
        OpenListObject(
            name: name,
            size: size,
            isDir: false,
            modified: lastOpenedAt,
            created: lastOpenedAt,
            sign: sign,
            thumb: thumb,
            type: isVideo ? OpenListFileKind.video.rawValue : OpenListFileKind.image.rawValue
        )
    }
}
