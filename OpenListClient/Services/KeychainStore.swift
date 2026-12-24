import Foundation
import Security

enum KeychainReadResult {
    case found(String)
    case notFound
    case error(OSStatus)
}

enum KeychainStore {
    private static let service = "com.openlistclient.app.credentials"

    private static let deviceOnlyAccessibility = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly

    static func set(_ value: String, for key: String) {
        let data = Data(value.utf8)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key
        ]
        let updateAttributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: deviceOnlyAccessibility
        ]
        let updateStatus = SecItemUpdate(query as CFDictionary, updateAttributes as CFDictionary)
        if updateStatus == errSecSuccess {
            return
        }
        if updateStatus == errSecItemNotFound {
            var addAttributes = query
            addAttributes[kSecValueData as String] = data
            addAttributes[kSecAttrAccessible as String] = deviceOnlyAccessibility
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
            kSecReturnAttributes as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecSuccess {
            let data: Data?
            let currentAccessible: String?
            if let dict = result as? [String: Any] {
                data = dict[kSecValueData as String] as? Data
                currentAccessible = dict[kSecAttrAccessible as String] as? String
            } else if let rawData = result as? Data {
                data = rawData
                currentAccessible = nil
            } else {
                data = nil
                currentAccessible = nil
            }

            guard let payload = data, let decoded = String(data: payload, encoding: .utf8) else {
                AppLogger.shared.warn("Keychain", "Invalid UTF-8 payload for key=\(key)")
                return .error(errSecDecode)
            }

            // Transparently migrate legacy items to device-only accessibility in place
            // without deleting the existing entry if SecItemUpdate fails.
            if currentAccessible != (deviceOnlyAccessibility as String) {
                let migrateQuery: [String: Any] = [
                    kSecClass as String: kSecClassGenericPassword,
                    kSecAttrService as String: service,
                    kSecAttrAccount as String: key
                ]
                let migrateAttributes: [String: Any] = [
                    kSecAttrAccessible as String: deviceOnlyAccessibility
                ]
                let migrateStatus = SecItemUpdate(migrateQuery as CFDictionary, migrateAttributes as CFDictionary)
                if migrateStatus != errSecSuccess {
                    AppLogger.shared.warn("Keychain", "Accessibility migration failed key=\(key) status=\(migrateStatus)")
                }
            }

            return .found(decoded)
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

    /// Deletes matching item regardless of its kSecAttrAccessible attribute (covers legacy and device-only items).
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
