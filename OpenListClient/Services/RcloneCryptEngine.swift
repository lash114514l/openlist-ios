import Foundation

/// Swift wrapper over `RcloneCryptCore.c` with per-profile derived key caching.
final class RcloneCryptEngine: @unchecked Sendable {
    static let blockHeaderSize = Int(RCLONE_BLOCK_HEADER_SIZE) // 16
    static let blockDataSize = Int(RCLONE_BLOCK_DATA_SIZE)     // 65536
    static let blockSize = Int(RCLONE_BLOCK_SIZE)              // 65552
    static let fileHeaderSize = Int(RCLONE_FILE_HEADER_SIZE)   // 32

    let profile: CryptProfile
    private let dataKey: [UInt8]
    private let nameKey: [UInt8]
    private let nameTweak: [UInt8]

    private static let cacheLock = NSLock()
    private static var engineCache: [String: RcloneCryptEngine] = [:]

    static func revealIfNeeded(_ raw: String) -> String {
        guard raw.hasPrefix("___Obfuscated___") else { return raw }
        let cap = max(256, raw.utf8.count + 64)
        var out = [CChar](repeating: 0, count: cap)
        let n = raw.withCString { cStr in
            rclone_obscure_reveal(cStr, &out, cap)
        }
        guard n >= 0 else { return raw }
        return String(decoding: out.prefix(Int(n)).map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }

    static func engine(for profile: CryptProfile, password: String, salt: String) -> RcloneCryptEngine? {
        let revealedPW = revealIfNeeded(password)
        let revealedSalt = revealIfNeeded(salt)
        let cacheKey = "\(profile.id.uuidString)|\(revealedPW.hashValue)|\(revealedSalt.hashValue)|\(profile.filenameEncryption)|\(profile.directoryNameEncryption)|\(profile.filenameEncoding)|\(profile.encryptedSuffix)"
        cacheLock.lock()
        if let hit = engineCache[cacheKey] {
            cacheLock.unlock()
            return hit
        }
        cacheLock.unlock()

        let pwBytes = Array(revealedPW.utf8)
        let saltBytes = Array(revealedSalt.utf8)
        var dKey = [UInt8](repeating: 0, count: 32)
        var nKey = [UInt8](repeating: 0, count: 32)
        var nTweak = [UInt8](repeating: 0, count: 16)

        let rc = pwBytes.withUnsafeBufferPointer { pwPtr in
            saltBytes.withUnsafeBufferPointer { saltPtr in
                rclone_crypt_derive_keys(
                    pwPtr.baseAddress, pwBytes.count,
                    saltPtr.baseAddress, saltBytes.count,
                    &dKey, &nKey, &nTweak
                )
            }
        }
        guard rc == 0 else {
            AppLogger.shared.error("Crypt", "scrypt derive failed for mount=\(profile.mountPath)")
            return nil
        }

        let created = RcloneCryptEngine(profile: profile, dataKey: dKey, nameKey: nKey, nameTweak: nTweak)
        cacheLock.lock()
        engineCache[cacheKey] = created
        cacheLock.unlock()
        return created
    }

    static func clearCache() {
        cacheLock.lock()
        engineCache.removeAll()
        cacheLock.unlock()
    }

    private init(profile: CryptProfile, dataKey: [UInt8], nameKey: [UInt8], nameTweak: [UInt8]) {
        self.profile = profile
        self.dataKey = dataKey
        self.nameKey = nameKey
        self.nameTweak = nameTweak
    }

    func encryptSegment(_ segment: String) -> String? {
        let bytes = Array(segment.utf8)
        guard !bytes.isEmpty else { return "" }
        let encodingMode: Int32 = (profile.filenameEncoding.lowercased() == "base64") ? 1 : 0
        var out = [CChar](repeating: 0, count: 4096)
        let n = bytes.withUnsafeBufferPointer { ptr in
            rclone_crypt_encrypt_segment(nameKey, nameTweak, ptr.baseAddress, bytes.count, encodingMode, &out, out.count)
        }
        guard n >= 0 else { return nil }
        return String(decoding: out.prefix(Int(n)).map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }

    /// Maps a plaintext virtual path (e.g. `/vault/a/b/video.mp4`) to the encrypted underlying
    /// path (e.g. `/gdrive/encrypted/<encA>/<encB>/<encVideo>`).
    func encryptedRemotePath(forVirtualPath virtualPath: String) -> String? {
        guard let rel = profile.relativePath(for: virtualPath) else { return nil }
        if rel.isEmpty { return profile.normalizedRemotePath }
        let parts = rel.split(separator: "/").map(String.init)
        guard !parts.isEmpty else { return profile.normalizedRemotePath }

        let mode = profile.filenameEncryption.lowercased()
        let encParts: [String]
        if mode == "off" {
            let suffix = profile.encryptedSuffix.isEmpty ? ".bin" : profile.encryptedSuffix
            var list = parts
            list[list.count - 1] = list[list.count - 1] + suffix
            encParts = list
        } else if mode == "standard" {
            var list: [String] = []
            for (idx, seg) in parts.enumerated() {
                let isFile = (idx == parts.count - 1)
                if isFile || profile.directoryNameEncryption {
                    guard let enc = encryptSegment(seg) else { return nil }
                    list.append(enc)
                } else {
                    list.append(seg)
                }
            }
            encParts = list
        } else {
            AppLogger.shared.warn("Crypt", "Unsupported filename_encryption mode=\(mode)")
            return nil
        }

        return PathUtils.join(directory: profile.normalizedRemotePath, name: encParts.joined(separator: "/"))
    }

    func checkMagic(_ header: Data) -> Bool {
        header.withUnsafeBytes { raw in
            guard let ptr = raw.bindMemory(to: UInt8.self).baseAddress else { return false }
            return rclone_crypt_check_magic(ptr, header.count) == 1
        }
    }

    func decryptedSize(encryptedSize: Int64) -> Int64? {
        let sz = rclone_crypt_decrypted_size(encryptedSize)
        return sz >= 0 ? sz : nil
    }

    func decryptBlock(headerNonce: Data, blockIndex: UInt64, ciphertext: Data) -> Data? {
        guard headerNonce.count == 24,
              ciphertext.count > Self.blockHeaderSize,
              ciphertext.count <= Self.blockSize else {
            return nil
        }
        var pt = Data(count: ciphertext.count - Self.blockHeaderSize)
        let rc = headerNonce.withUnsafeBytes { nonceRaw in
            ciphertext.withUnsafeBytes { ctRaw in
                pt.withUnsafeMutableBytes { ptRaw in
                    guard let nPtr = nonceRaw.bindMemory(to: UInt8.self).baseAddress,
                          let cPtr = ctRaw.bindMemory(to: UInt8.self).baseAddress,
                          let pPtr = ptRaw.bindMemory(to: UInt8.self).baseAddress else {
                        return Int32(-1)
                    }
                    return rclone_crypt_decrypt_block(dataKey, nPtr, blockIndex, cPtr, ciphertext.count, pPtr)
                }
            }
        }
        return rc == 0 ? pt : nil
    }
}
