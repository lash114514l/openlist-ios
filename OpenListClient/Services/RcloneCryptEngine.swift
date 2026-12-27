import Foundation
import CryptoKit

/// Swift wrapper over `RcloneCryptCore.c` with per-profile derived key caching.
final class RcloneCryptEngine: @unchecked Sendable {
    static let blockHeaderSize = Int(RCLONE_BLOCK_HEADER_SIZE) // 16
    static let blockDataSize = Int(RCLONE_BLOCK_DATA_SIZE)     // 65536
    static let blockSize = Int(RCLONE_BLOCK_SIZE)              // 65552
    static let fileHeaderSize = Int(RCLONE_FILE_HEADER_SIZE)   // 32

    let profile: CryptProfile
    private var dataKey: [UInt8]
    private var nameKey: [UInt8]
    private var nameTweak: [UInt8]

    private static let cacheLock = NSLock()
    private static var engineCache: [String: RcloneCryptEngine] = [:]
    private static var engineCacheOrder: [String] = []
    private static let maxCachedEngines = 16

    private static func zeroBuffer(_ rawBuffer: UnsafeMutableRawBufferPointer) {
        guard let baseAddress = rawBuffer.baseAddress, rawBuffer.count > 0 else { return }
        rclone_crypt_secure_zero(baseAddress, rawBuffer.count)
    }

    static func zeroBytes(_ bytes: inout [UInt8]) {
        bytes.withUnsafeMutableBytes(zeroBuffer)
    }

    static func zeroData(_ data: inout Data) {
        data.withUnsafeMutableBytes(zeroBuffer)
    }

    static func revealIfNeeded(_ raw: String) -> String {
        guard raw.hasPrefix("___Obfuscated___") else { return raw }
        let cap = max(256, raw.utf8.count + 64)
        var out = [CChar](repeating: 0, count: cap)
        defer { out.withUnsafeMutableBytes(zeroBuffer) }
        let n = raw.withCString { cStr in
            rclone_obscure_reveal(cStr, &out, cap)
        }
        guard n >= 0 else { return raw }
        return String(decoding: out.prefix(Int(n)).map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }

    private static func makeCacheKey(profile: CryptProfile, revealedPW: String, revealedSalt: String) -> String {
        var hasher = SHA256()
        func feed(_ s: String) {
            var bytes = Array(s.utf8)
            defer { zeroBytes(&bytes) }
            var lengthLE = UInt64(bytes.count).littleEndian
            withUnsafeBytes(of: &lengthLE) { hasher.update(bufferPointer: $0) }
            if !bytes.isEmpty {
                hasher.update(data: bytes)
            }
        }
        feed(profile.id.uuidString)
        feed(revealedPW)
        feed(revealedSalt)
        feed(profile.mountPath)
        feed(profile.remotePath)
        feed(profile.filenameEncryption)
        feed(profile.directoryNameEncryption ? "1" : "0")
        feed(profile.filenameEncoding)
        feed(profile.encryptedSuffix)
        let digest = hasher.finalize()
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    static func engine(for profile: CryptProfile, password: String, salt: String) -> RcloneCryptEngine? {
        let revealedPW = revealIfNeeded(password)
        let revealedSalt = revealIfNeeded(salt)
        let cacheKey = makeCacheKey(profile: profile, revealedPW: revealedPW, revealedSalt: revealedSalt)
        cacheLock.lock()
        if let hit = engineCache[cacheKey] {
            if let idx = engineCacheOrder.firstIndex(of: cacheKey) {
                engineCacheOrder.remove(at: idx)
                engineCacheOrder.append(cacheKey)
            }
            cacheLock.unlock()
            return hit
        }
        cacheLock.unlock()

        var pwBytes = Array(revealedPW.utf8)
        var saltBytes = Array(revealedSalt.utf8)
        defer {
            zeroBytes(&pwBytes)
            zeroBytes(&saltBytes)
        }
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
            zeroBytes(&dKey)
            zeroBytes(&nKey)
            zeroBytes(&nTweak)
            AppLogger.shared.error("Crypt", "scrypt derive failed for mount=\(profile.mountPath)")
            return nil
        }

        let created = RcloneCryptEngine(profile: profile, dataKey: dKey, nameKey: nKey, nameTweak: nTweak)
        var evicted: [RcloneCryptEngine] = []
        cacheLock.lock()
        if engineCache[cacheKey] == nil {
            engineCacheOrder.append(cacheKey)
        }
        if let previous = engineCache.updateValue(created, forKey: cacheKey) {
            evicted.append(previous)
        }
        while engineCacheOrder.count > maxCachedEngines {
            let oldest = engineCacheOrder.removeFirst()
            if let removed = engineCache.removeValue(forKey: oldest) {
                evicted.append(removed)
            }
        }
        cacheLock.unlock()
        evicted.removeAll()
        return created
    }

    /// Derives 80-byte scrypt(16384, 8, 1) key material (`dataKey || nameKey || nameTweak`)
    /// directly via `rclone_crypt_derive_keys`, zeroing all temporary buffers before returning.
    /// Callers must zero the returned `Data` buffer via `RcloneCryptEngine.zeroData(_:)` after use.
    static func deriveVaultIndexKeyMaterial(password: String, salt: String) throws -> Data {
        let revealedPW = revealIfNeeded(password)
        let revealedSalt = revealIfNeeded(salt)
        var pwBytes = Array(revealedPW.utf8)
        var saltBytes = Array(revealedSalt.utf8)
        var dKey = [UInt8](repeating: 0, count: 32)
        var nKey = [UInt8](repeating: 0, count: 32)
        var nTweak = [UInt8](repeating: 0, count: 16)
        defer {
            zeroBytes(&pwBytes)
            zeroBytes(&saltBytes)
            zeroBytes(&dKey)
            zeroBytes(&nKey)
            zeroBytes(&nTweak)
        }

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
            throw NSError(
                domain: "RcloneCryptEngine",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "scrypt key derivation failed"]
            )
        }

        var material = Data()
        material.reserveCapacity(80)
        material.append(contentsOf: dKey)
        material.append(contentsOf: nKey)
        material.append(contentsOf: nTweak)
        return material
    }

    static func clearCache() {
        let evicted: [RcloneCryptEngine]
        cacheLock.lock()
        evicted = Array(engineCache.values)
        engineCache.removeAll(keepingCapacity: false)
        engineCacheOrder.removeAll(keepingCapacity: false)
        cacheLock.unlock()
        _ = evicted
    }

    private init(profile: CryptProfile, dataKey: [UInt8], nameKey: [UInt8], nameTweak: [UInt8]) {
        self.profile = profile
        self.dataKey = dataKey
        self.nameKey = nameKey
        self.nameTweak = nameTweak
    }

    deinit {
        Self.zeroBytes(&dataKey)
        Self.zeroBytes(&nameKey)
        Self.zeroBytes(&nameTweak)
    }

    /// Returns the 80-byte scrypt-derived key material (`dataKey || nameKey || nameTweak`)
    /// for domain-separated subkey derivation (e.g. encrypted vault index).
    /// Callers must zero the returned `Data` buffer via `RcloneCryptEngine.zeroData(_:)` after use.
    func vaultIndexKeyMaterial() -> Data {
        var material = Data()
        material.reserveCapacity(80)
        material.append(contentsOf: dataKey)
        material.append(contentsOf: nameKey)
        material.append(contentsOf: nameTweak)
        return material
    }

    /// Effective file suffix for `filename_encryption = off`:
    /// `"none"` (case-insensitive) means no suffix (`""`), empty defaults to `".bin"`.
    var effectiveEncryptedSuffix: String {
        let trimmed = profile.encryptedSuffix.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return ".bin" }
        if trimmed.lowercased() == "none" { return "" }
        return trimmed
    }

    private func validatedEncodingMode() -> Int32? {
        switch profile.filenameEncoding.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "base32":
            return 0
        case "base64":
            return 1
        default:
            AppLogger.shared.warn("Crypt", "Unsupported filename_encoding=\(profile.filenameEncoding) for mount=\(profile.mountPath)")
            return nil
        }
    }

    func encryptSegment(_ segment: String) -> String? {
        let bytes = Array(segment.utf8)
        guard !bytes.isEmpty else { return "" }
        guard let encodingMode = validatedEncodingMode() else { return nil }
        var out = [CChar](repeating: 0, count: 4096)
        let n = bytes.withUnsafeBufferPointer { ptr in
            rclone_crypt_encrypt_segment(nameKey, nameTweak, ptr.baseAddress, bytes.count, encodingMode, &out, out.count)
        }
        guard n >= 0 else { return nil }
        return String(decoding: out.prefix(Int(n)).map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }

    func decryptSegment(_ segment: String) -> String? {
        guard !segment.isEmpty else { return "" }
        guard let encodingMode = validatedEncodingMode() else { return nil }
        var out = [UInt8](repeating: 0, count: 2048)
        defer { Self.zeroBytes(&out) }
        let n = segment.withCString { cStr in
            rclone_crypt_decrypt_segment(nameKey, nameTweak, cStr, encodingMode, &out, out.count)
        }
        guard n > 0 else { return nil }
        let slice = out.prefix(Int(n))
        return String(bytes: slice, encoding: .utf8)
    }

    /// Decrypts a single directory entry name when browsing the raw encrypted remote folder.
    /// Falls back to the original segment if it does not match the Crypt encoding/padding.
    func decryptedObjectName(for segment: String, isDir: Bool) -> String {
        let mode = profile.filenameEncryption.lowercased()
        if mode == "off" {
            guard !isDir else { return segment }
            let suffix = effectiveEncryptedSuffix
            if !suffix.isEmpty, segment.hasSuffix(suffix), segment.count > suffix.count {
                return String(segment.dropLast(suffix.count))
            }
            return segment
        }
        if mode == "standard" {
            if isDir && !profile.directoryNameEncryption { return segment }
            return decryptSegment(segment) ?? segment
        }
        return segment
    }

    /// Returns a human-readable decrypted display label for a raw encrypted remote path's last segment.
    /// Defaults `isDir` to `true` to match directory-title callers while allowing file callers to pass `isDir: false`.
    func decryptedLastComponent(forRemotePath remotePath: String, isDir: Bool = true) -> String? {
        guard let rel = profile.remoteRelativePath(for: remotePath), !rel.isEmpty else { return nil }
        let last = rel.split(separator: "/").last.map(String.init) ?? ""
        guard !last.isEmpty else { return nil }
        return decryptedObjectName(for: last, isDir: isDir)
    }

    /// Resolves either a virtual Crypt mount path (maps -> encrypted remote path) OR an already-raw
    /// encrypted remote path (returns normalized as-is) for `/api/fs/link`.
    /// When both `mountPath` and `remotePath` match (e.g. `remotePath == "/"` or ancestor of `mountPath`),
    /// the longer (more specific) prefix wins.
    func resolveEncryptedRemotePath(forPath path: String) -> String? {
        let hasMount = profile.relativePath(for: path) != nil
        let hasRemote = profile.remoteRelativePath(for: path) != nil
        if hasMount && hasRemote {
            let mountLen = profile.normalizedMountPath.count
            let remoteLen = profile.normalizedRemotePath.count
            if mountLen >= remoteLen {
                return encryptedRemotePath(forVirtualPath: path)
            }
            return PathUtils.normalizePath(path)
        }
        if hasRemote {
            return PathUtils.normalizePath(path)
        }
        if hasMount {
            return encryptedRemotePath(forVirtualPath: path)
        }
        return nil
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
            let suffix = effectiveEncryptedSuffix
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

    func encryptBlock(headerNonce: Data, blockIndex: UInt64, plaintext: Data) -> Data? {
        guard headerNonce.count == 24,
              !plaintext.isEmpty,
              plaintext.count <= Self.blockDataSize else {
            return nil
        }
        var ct = Data(count: plaintext.count + Self.blockHeaderSize)
        let rc = headerNonce.withUnsafeBytes { nonceRaw in
            plaintext.withUnsafeBytes { ptRaw in
                ct.withUnsafeMutableBytes { ctRaw in
                    guard let nPtr = nonceRaw.bindMemory(to: UInt8.self).baseAddress,
                          let pPtr = ptRaw.bindMemory(to: UInt8.self).baseAddress,
                          let cPtr = ctRaw.bindMemory(to: UInt8.self).baseAddress else {
                        return Int32(-1)
                    }
                    return rclone_crypt_encrypt_block(dataKey, nPtr, blockIndex, pPtr, plaintext.count, cPtr)
                }
            }
        }
        return rc == 0 ? ct : nil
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

    /// Streams and decrypts an already-downloaded rclone Crypt file from disk to disk
    /// using constant ~128 KB RAM (64 KiB blocks + autoreleasepool).
    /// Returns plaintext bytes written on success.
    /// If `shouldStop()` returns `true` (e.g. background task expiration or cancel),
    /// throws `CancellationError` and removes the partial destination file.
    func decryptFile(
        from encryptedURL: URL,
        to destinationURL: URL,
        shouldStop: () -> Bool = { false },
        onProgress: ((Int64, Int64) -> Void)? = nil
    ) throws -> Int64 {
        let fm = FileManager.default
        let attrs = try fm.attributesOfItem(atPath: encryptedURL.path)
        let encSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0
        guard let expectedPT = decryptedSize(encryptedSize: encSize) else {
            throw NSError(domain: "CryptDecrypt", code: 1, userInfo: [NSLocalizedDescriptionKey: "加密文件大小异常 (\(encSize))"])
        }

        let reader = try FileHandle(forReadingFrom: encryptedURL)
        defer { try? reader.close() }

        guard let header = try reader.read(upToCount: Self.fileHeaderSize),
              header.count == Self.fileHeaderSize,
              checkMagic(header) else {
            throw NSError(domain: "CryptDecrypt", code: 2, userInfo: [NSLocalizedDescriptionKey: "不是有效的 RCLONE 加密文件头"])
        }
        let headerNonce = Data(header[8..<32])

        try? fm.removeItem(at: destinationURL)
        fm.createFile(atPath: destinationURL.path, contents: nil)
        let writer = try FileHandle(forWritingTo: destinationURL)
        var completed = false
        defer {
            try? writer.close()
            if !completed {
                try? fm.removeItem(at: destinationURL)
            }
        }

        var blockIndex: UInt64 = 0
        var written: Int64 = 0
        while true {
            if shouldStop() || Task.isCancelled {
                throw CancellationError()
            }
            var eof = false
            try autoreleasepool {
                guard let chunk = try reader.read(upToCount: Self.blockSize), !chunk.isEmpty else {
                    eof = true
                    return
                }
                guard let pt = decryptBlock(headerNonce: headerNonce, blockIndex: blockIndex, ciphertext: chunk) else {
                    throw NSError(domain: "CryptDecrypt", code: 3, userInfo: [NSLocalizedDescriptionKey: "第 #\(blockIndex) 块解密校验失败（密钥或密文异常）"])
                }
                try writer.write(contentsOf: pt)
                written += Int64(pt.count)
                blockIndex += 1
            }
            if eof { break }
            onProgress?(written, expectedPT)
        }

        guard written == expectedPT else {
            throw NSError(domain: "CryptDecrypt", code: 4, userInfo: [NSLocalizedDescriptionKey: "解密长度不一致 (\(written)/\(expectedPT))"])
        }
        completed = true
        onProgress?(written, expectedPT)
        return written
    }
}
