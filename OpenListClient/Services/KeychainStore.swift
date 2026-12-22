import Foundation
import Security

enum KeychainReadResult {
    case found(String)
    case notFound
    case error(OSStatus)
}

enum KeychainStore {
    private static let service = "com.openlistclient.app.credentials"

    static func set(_ value: String, for key: String) {
        let data = Data(value.utf8)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key
        ]
        let updateAttributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlock
        ]
        let updateStatus = SecItemUpdate(query as CFDictionary, updateAttributes as CFDictionary)
        if updateStatus == errSecSuccess {
            return
        }
        if updateStatus == errSecItemNotFound {
            var addAttributes = query
            addAttributes[kSecValueData as String] = data
            addAttributes[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
            let addStatus = SecItemAdd(addAttributes as CFDictionary, nil)
            if addStatus != errSecSuccess {
                AppLogger.shared.error("Keychain", "SecItemAdd failed key=\(key) status=\(addStatus)")
            }
        } else {
            AppLogger.shared.error("Keychain", "SecItemUpdate failed key=\(key) status=\(updateStatus)")
        }
    }

    static func getResult(_ key: String) -> KeychainReadResult {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecSuccess {
            if let data = result as? Data, let decoded = String(data: data, encoding: .utf8) {
                return .found(decoded)
            }
            AppLogger.shared.warn("Keychain", "Invalid UTF-8 payload for key=\(key)")
            return .error(errSecDecode)
        }
        if status == errSecItemNotFound {
            return .notFound
        }
        AppLogger.shared.warn("Keychain", "SecItemCopyMatching failed key=\(key) status=\(status)")
        return .error(status)
    }

    static func get(_ key: String) -> String? {
        if case .found(let value) = getResult(key) {
            return value
        }
        return nil
    }

    static func delete(_ key: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key
        ]
        let status = SecItemDelete(query as CFDictionary)
        if status != errSecSuccess && status != errSecItemNotFound {
            AppLogger.shared.warn("Keychain", "SecItemDelete failed key=\(key) status=\(status)")
        }
    }

    static func tokenKey(serverID: UUID) -> String { "token.\(serverID.uuidString)" }
    static func passwordKey(serverID: UUID) -> String { "password.\(serverID.uuidString)" }
    static func cryptPasswordKey(profileID: UUID) -> String { "crypt.pw.\(profileID.uuidString)" }
    static func cryptSaltKey(profileID: UUID) -> String { "crypt.salt.\(profileID.uuidString)" }
}
