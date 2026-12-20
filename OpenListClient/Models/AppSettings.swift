import Foundation

enum BrowserLayoutMode: String, CaseIterable, Identifiable {
    case grid
    case list

    var id: String { rawValue }
    var iconName: String { self == .grid ? "square.grid.2x2" : "list.bullet" }
    var label: String { self == .grid ? "网格" : "列表" }
}

enum BrowserFilter: String, CaseIterable, Identifiable {
    case all
    case video
    case image
    case audio
    case document
    case archive
    case folder

    var id: String { rawValue }
    var label: String {
        switch self {
        case .all: return "全部"
        case .video: return "视频"
        case .image: return "图片"
        case .audio: return "音频"
        case .document: return "文档"
        case .archive: return "压缩包"
        case .folder: return "文件夹"
        }
    }
}

enum SortField: String, CaseIterable, Identifiable {
    case name
    case modified
    case size

    var id: String { rawValue }
    var label: String {
        switch self {
        case .name: return "名称"
        case .modified: return "修改时间"
        case .size: return "大小"
        }
    }
}

enum BuiltInPlayerEngine: String, CaseIterable, Identifiable {
    case aether
    case auto
    case avPlayer

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .aether: return "AetherEngine 增强引擎（推荐）"
        case .auto: return "智能切换（常规 AVPlayer / 其他 Aether）"
        case .avPlayer: return "系统原生 AVPlayer"
        }
    }

    private static let nativePreferredExtensions: Set<String> = [
        "mp4", "m4v", "mov", "m3u8"
    ]

    func shouldUseAether(forExtension ext: String) -> Bool {
        switch self {
        case .aether: return true
        case .avPlayer: return false
        case .auto: return !Self.nativePreferredExtensions.contains(ext.lowercased())
        }
    }
}

enum ExternalPlayerApp: String, CaseIterable, Identifiable {
    case system
    case infuse
    case vlc
    case senplayer
    case outplayer
    case nplayer

    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .system: return "内置播放器（Aether / AVPlayer）"
        case .infuse: return "Infuse"
        case .vlc: return "VLC"
        case .senplayer: return "SenPlayer"
        case .outplayer: return "Outplayer"
        case .nplayer: return "nPlayer"
        }
    }
}
