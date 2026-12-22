import UIKit

enum ExternalPlayerLauncher {
    static func schemeURL(for app: ExternalPlayerApp, streamURL: URL) -> URL? {
        let raw = streamURL.absoluteString
        var queryValueAllowed = CharacterSet.urlQueryAllowed
        queryValueAllowed.remove(charactersIn: "&=+#;%")
        let encoded = raw.addingPercentEncoding(withAllowedCharacters: queryValueAllowed) ?? raw
        switch app {
        case .system:
            return nil
        case .infuse:
            return URL(string: "infuse://x-callback-url/play?url=\(encoded)")
        case .vlc:
            return URL(string: "vlc-x-callback://x-callback-url/stream?url=\(encoded)")
        case .senplayer:
            return URL(string: "senplayer://x-callback-url/play?url=\(encoded)")
        case .outplayer:
            return URL(string: "outplayer://\(raw)")
        case .nplayer:
            return URL(string: "nplayer-\(raw)")
        }
    }

    @MainActor
    static func open(_ app: ExternalPlayerApp, streamURL: URL) -> Bool {
        guard let url = schemeURL(for: app, streamURL: streamURL),
              UIApplication.shared.canOpenURL(url) else {
            return false
        }
        UIApplication.shared.open(url, options: [:], completionHandler: nil)
        return true
    }

    @MainActor
    static func installedApps() -> [ExternalPlayerApp] {
        ExternalPlayerApp.allCases.filter { app in
            guard app != .system else { return false }
            guard let testURL = schemeURL(for: app, streamURL: URL(string: "https://example.com/v.mp4")!) else {
                return false
            }
            return UIApplication.shared.canOpenURL(testURL)
        }
    }
}
