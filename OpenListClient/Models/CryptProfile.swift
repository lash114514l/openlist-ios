import Foundation

struct CryptProfile: Identifiable, Codable, Equatable, Hashable {
    var id: UUID = UUID()
    var serverID: UUID
    var mountPath: String
    var remotePath: String
    var filenameEncryption: String = "standard" // "standard" or "off"
    var directoryNameEncryption: Bool = true
    var filenameEncoding: String = "base32" // "base32" or "base64"
    var encryptedSuffix: String = ".bin"
    var isEnabled: Bool = true

    var normalizedMountPath: String {
        PathUtils.normalizePath(mountPath)
    }

    var normalizedRemotePath: String {
        PathUtils.normalizePath(remotePath)
    }

    /// Returns the relative path under `mountPath` if `fullPath` belongs to this Crypt mount.
    func relativePath(for fullPath: String) -> String? {
        let mount = normalizedMountPath
        let target = PathUtils.normalizePath(fullPath)
        guard mount != "/" else {
            return target == "/" ? "" : String(target.dropFirst())
        }
        if target == mount { return "" }
        let prefix = mount + "/"
        guard target.hasPrefix(prefix) else { return nil }
        return String(target.dropFirst(prefix.count))
    }

    /// Returns the relative path under `remotePath` if `fullPath` belongs to the underlying
    /// raw encrypted directory (e.g. `/gdrive/encrypted/...`).
    func remoteRelativePath(for fullPath: String) -> String? {
        let remote = normalizedRemotePath
        let target = PathUtils.normalizePath(fullPath)
        guard remote != "/" else {
            return target == "/" ? "" : String(target.dropFirst())
        }
        if target == remote { return "" }
        let prefix = remote + "/"
        guard target.hasPrefix(prefix) else { return nil }
        return String(target.dropFirst(prefix.count))
    }
}

struct AdminStorageSummary: Decodable, Identifiable {
    let id: Int
    let mountPath: String
    let driver: String
    let disabled: Bool
    let addition: String

    enum CodingKeys: String, CodingKey {
        case id, driver, disabled, addition
        case mountPath = "mount_path"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(Int.self, forKey: .id) ?? 0
        mountPath = try c.decodeIfPresent(String.self, forKey: .mountPath) ?? ""
        driver = try c.decodeIfPresent(String.self, forKey: .driver) ?? ""
        disabled = try c.decodeIfPresent(Bool.self, forKey: .disabled) ?? false
        addition = try c.decodeIfPresent(String.self, forKey: .addition) ?? "{}"
    }
}

struct AdminStorageListResponse: Decodable {
    let content: [AdminStorageSummary]

    enum CodingKeys: String, CodingKey {
        case content
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        content = try c.decodeIfPresent([AdminStorageSummary].self, forKey: .content) ?? []
    }
}

struct DirectLinkResponse: Decodable {
    let url: String
    let header: [String: [String]]

    enum CodingKeys: String, CodingKey {
        case url, header
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        url = try c.decodeIfPresent(String.self, forKey: .url) ?? ""
        header = try c.decodeIfPresent([String: [String]].self, forKey: .header) ?? [:]
    }

    var flatHeaders: [String: String] {
        var out: [String: String] = [:]
        for (k, values) in header {
            if let first = values.first, !first.isEmpty {
                out[k] = first
            }
        }
        return out
    }
}
