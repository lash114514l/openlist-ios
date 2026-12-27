import Foundation
import CryptoKit

/// Compact bitmask tracking which Rclone Crypt ciphertext blocks (65,552 B each) are cached on disk.
struct BlockBitmask: Codable, Sendable, Equatable {
    var bytes: Data
    var totalBlocks: UInt64

    init(totalBlocks: UInt64, bytes: Data? = nil) {
        self.totalBlocks = totalBlocks
        let requiredBytes = Self.requiredByteCount(for: totalBlocks)
        if let existing = bytes {
            var normalized = Data()
            normalized.reserveCapacity(requiredBytes)
            if existing.count >= requiredBytes {
                normalized.append(existing.prefix(requiredBytes))
            } else {
                normalized.append(existing)
                normalized.append(Data(count: requiredBytes - existing.count))
            }
            Self.maskTrailingUnusedBits(in: &normalized, totalBlocks: totalBlocks)
            self.bytes = normalized
        } else {
            self.bytes = Data(count: requiredBytes)
        }
    }

    func contains(_ blockIndex: UInt64) -> Bool {
        guard blockIndex < totalBlocks else { return false }
        let byteIndex64 = blockIndex >> 3
        guard byteIndex64 < UInt64(Int.max) else { return false }
        let byteIndex = Int(byteIndex64)
        guard byteIndex < bytes.count else { return false }
        let mask: UInt8 = 1 << UInt8(blockIndex & 7)
        return (bytes[bytes.startIndex + byteIndex] & mask) != 0
    }

    mutating func markPresent(_ blockIndex: UInt64) {
        guard blockIndex < totalBlocks else { return }
        let byteIndex64 = blockIndex >> 3
        guard byteIndex64 < UInt64(Int.max) else { return }
        let byteIndex = Int(byteIndex64)
        if bytes.count <= byteIndex {
            bytes.append(Data(count: byteIndex + 1 - bytes.count))
        }
        let targetIndex = bytes.startIndex + byteIndex
        bytes[targetIndex] |= (1 << UInt8(blockIndex & 7))
    }

    var presentCount: UInt64 {
        guard totalBlocks > 0, !bytes.isEmpty else { return 0 }
        let fullByteCount64 = totalBlocks >> 3
        let trailingBits = Int(totalBlocks & 7)
        let fullBytesToScan = Int(min(fullByteCount64, UInt64(bytes.count)))

        return bytes.withUnsafeBytes { (raw: UnsafeRawBufferPointer) -> UInt64 in
            guard let ptr = raw.bindMemory(to: UInt8.self).baseAddress else { return 0 }
            var count: UInt64 = 0
            for i in 0..<fullBytesToScan {
                count += UInt64(ptr[i].nonzeroBitCount)
            }
            if trailingBits > 0,
               fullByteCount64 < UInt64(Int.max),
               Int(fullByteCount64) < raw.count {
                let validMask: UInt8 = (UInt8(1) << UInt8(trailingBits)) - 1
                count += UInt64((ptr[Int(fullByteCount64)] & validMask).nonzeroBitCount)
            }
            return count
        }
    }

    var completionFraction: Double {
        guard totalBlocks > 0 else { return 1.0 }
        return min(1.0, Double(presentCount) / Double(totalBlocks))
    }

    var isComplete: Bool {
        guard totalBlocks > 0 else { return true }
        return presentCount == totalBlocks
    }

    /// Returns contiguous missing block index ranges as inclusive `(startBlock, endBlock)` tuples.
    func missingBlockRanges() -> [(UInt64, UInt64)] {
        guard totalBlocks > 0 else { return [] }
        let requiredBytes = Self.requiredByteCount(for: totalBlocks)
        let bytesToScan = min(bytes.count, requiredBytes)

        var ranges: [(UInt64, UInt64)] = []
        var missingStart: UInt64?

        bytes.withUnsafeBytes { (raw: UnsafeRawBufferPointer) -> Void in
            guard let ptr = raw.bindMemory(to: UInt8.self).baseAddress else { return }
            for byteIndex in 0..<bytesToScan {
                let baseBlock = UInt64(byteIndex) << 3
                let byte = ptr[byteIndex]
                if byte == 0xFF {
                    if let start = missingStart {
                        ranges.append((start, baseBlock - 1))
                        missingStart = nil
                    }
                    continue
                }
                if byte == 0x00, baseBlock + 8 <= totalBlocks {
                    if missingStart == nil {
                        missingStart = baseBlock
                    }
                    continue
                }
                let bitLimit = Int(min(UInt64(8), totalBlocks - baseBlock))
                for bit in 0..<bitLimit {
                    let block = baseBlock + UInt64(bit)
                    let isPresent = (byte & (UInt8(1) << UInt8(bit))) != 0
                    if isPresent {
                        if let start = missingStart {
                            ranges.append((start, block - 1))
                            missingStart = nil
                        }
                    } else if missingStart == nil {
                        missingStart = block
                    }
                }
            }
        }

        let scannedBlocks = min(totalBlocks, UInt64(bytesToScan) << 3)
        if scannedBlocks < totalBlocks, missingStart == nil {
            missingStart = scannedBlocks
        }
        if let start = missingStart {
            ranges.append((start, totalBlocks - 1))
        }
        return ranges
    }

    private static func requiredByteCount(for totalBlocks: UInt64) -> Int {
        guard totalBlocks > 0 else { return 0 }
        let byteCount64 = ((totalBlocks - 1) >> 3) + 1
        return Int(min(byteCount64, UInt64(Int.max)))
    }

    private static func maskTrailingUnusedBits(in data: inout Data, totalBlocks: UInt64) {
        let rem = Int(totalBlocks & 7)
        guard rem > 0, !data.isEmpty else { return }
        let validMask: UInt8 = (UInt8(1) << UInt8(rem)) - 1
        let lastIndex = data.index(before: data.endIndex)
        data[lastIndex] &= validMask
    }
}

/// On-disk metadata persisted alongside each `<fileKey>.ct` ciphertext block cache file.
struct CachedCiphertextMeta: Codable, Sendable {
    let fileKey: String
    let header32: Data
    let encryptedSize: Int64
    let plaintextSize: Int64
    let totalBlocks: UInt64
    var isPinned: Bool
    var lastAccessed: Date
    var bitmask: BlockBitmask
    var isComplete: Bool { bitmask.isComplete }
    var presentBlockCount: UInt64 { bitmask.presentCount }
    var completionFraction: Double { bitmask.completionFraction }
}

/// Persistent block-level Rclone Crypt ciphertext store supporting sparse ephemeral caching
/// (`Library/Caches/OpenListCryptBlocks`) and pinned offline promotion
/// (`Application Support/OpenListCryptPinned`).
actor CiphertextBlockStore {
    static let shared = CiphertextBlockStore()

    private static let minEphemeralDiskHeadroomBytes: Int64 = 150 * 1024 * 1024
    private static let defaultCacheCapMB = 512
    private static let minCacheCapMB = 128
    private static let maxCacheCapMB = 2048
    private static let accessPersistThrottleSeconds: TimeInterval = 30.0
    private static let streamingMetaPersistThrottleSeconds: TimeInterval = 5.0

    private static let ctExtension = ".ct"
    private static let metaExtension = ".meta.json"

    private let ephemeralDir: URL
    private let pinnedDir: URL
    private var metaCache: [String: CachedCiphertextMeta] = [:]
    private var lastPersistedAccessDate: [String: Date] = [:]
    private var lastPersistedMetaDate: [String: Date] = [:]
    private var dirtyMetaKeys: Set<String> = []
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    private init() {
        let fm = FileManager.default
        let cachesBase = fm.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? fm.temporaryDirectory
        let appSupportBase = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fm.temporaryDirectory

        self.ephemeralDir = cachesBase.appendingPathComponent("OpenListCryptBlocks", isDirectory: true)
        self.pinnedDir = appSupportBase.appendingPathComponent("OpenListCryptPinned", isDirectory: true)

        Self.ensureDirectory(self.ephemeralDir)
        Self.ensureDirectory(self.pinnedDir)
    }

    static func fileKey(serverBase: URL, remoteEncryptedPath: String) -> String {
        let normalized = PathUtils.normalizePath(remoteEncryptedPath)
        let canonical = serverBase.absoluteString + "|" + normalized
        let digest = SHA256.hash(data: Data(canonical.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    func loadMeta(for fileKey: String) -> CachedCiphertextMeta? {
        guard isValidFileKey(fileKey) else { return nil }
        let fm = FileManager.default

        if let cached = metaCache[fileKey] {
            let metaPath = metaURL(for: fileKey, pinned: cached.isPinned).path
            let ctPath = ctURL(for: fileKey, pinned: cached.isPinned).path
            let ctRequired = cached.bitmask.presentCount > 0 || cached.encryptedSize > 0
            if fm.fileExists(atPath: metaPath) && (!ctRequired || fm.fileExists(atPath: ctPath)) {
                return cached
            }
            metaCache.removeValue(forKey: fileKey)
            lastPersistedAccessDate.removeValue(forKey: fileKey)
        }

        if let pinnedMeta = loadMetaFromDisk(fileKey: fileKey, pinned: true) {
            return pinnedMeta
        }
        if let ephemeralMeta = loadMetaFromDisk(fileKey: fileKey, pinned: false) {
            return ephemeralMeta
        }
        return nil
    }

    func saveHeader(fileKey: String, header32: Data, encryptedSize: Int64, plaintextSize: Int64) {
        guard isValidFileKey(fileKey),
              header32.count == RcloneCryptEngine.fileHeaderSize,
              encryptedSize >= Int64(RcloneCryptEngine.fileHeaderSize),
              plaintextSize >= 0 else {
            return
        }

        let totalBlocks = Self.computeTotalBlocks(encryptedSize: encryptedSize)
        let now = Date()
        let fm = FileManager.default

        var meta: CachedCiphertextMeta
        var needsResetCT = false

        if let existing = loadMeta(for: fileKey) {
            if existing.header32 == header32
                && existing.encryptedSize == encryptedSize
                && existing.plaintextSize == plaintextSize
                && existing.totalBlocks == totalBlocks {
                meta = existing
                meta.lastAccessed = now
            } else {
                needsResetCT = true
                meta = CachedCiphertextMeta(
                    fileKey: fileKey,
                    header32: header32,
                    encryptedSize: encryptedSize,
                    plaintextSize: plaintextSize,
                    totalBlocks: totalBlocks,
                    isPinned: existing.isPinned,
                    lastAccessed: now,
                    bitmask: BlockBitmask(totalBlocks: totalBlocks)
                )
            }
        } else {
            meta = CachedCiphertextMeta(
                fileKey: fileKey,
                header32: header32,
                encryptedSize: encryptedSize,
                plaintextSize: plaintextSize,
                totalBlocks: totalBlocks,
                isPinned: false,
                lastAccessed: now,
                bitmask: BlockBitmask(totalBlocks: totalBlocks)
            )
        }

        let targetDir = directory(pinned: meta.isPinned)
        Self.ensureDirectory(targetDir)
        let fileURL = ctURL(for: fileKey, pinned: meta.isPinned)

        if needsResetCT {
            try? fm.removeItem(at: fileURL)
        }

        do {
            if !fm.fileExists(atPath: fileURL.path) {
                let created = fm.createFile(
                    atPath: fileURL.path,
                    contents: header32,
                    attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
                )
                guard created else {
                    AppLogger.shared.warn("CryptStore", "Failed to create header file for \(fileKey.prefix(12))")
                    return
                }
            } else {
                let attrs = try fm.attributesOfItem(atPath: fileURL.path)
                let currentSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0
                if currentSize < Int64(RcloneCryptEngine.fileHeaderSize) {
                    let handle = try FileHandle(forUpdating: fileURL)
                    defer { try? handle.close() }
                    try handle.seek(toOffset: 0)
                    try handle.write(contentsOf: header32)
                }
            }
            applyFileProtection(to: fileURL)
        } catch {
            AppLogger.shared.warn("CryptStore", "saveHeader I/O failed for \(fileKey.prefix(12)): \(error.localizedDescription)")
            return
        }

        _ = persistMeta(meta)
    }

    func readCiphertextBlock(fileKey: String, blockIndex: UInt64) -> Data? {
        readCiphertextBlocks(fileKey: fileKey, indices: [blockIndex])[blockIndex]
    }

    func readCiphertextBlocks(fileKey: String, indices: [UInt64]) -> [UInt64: Data] {
        guard !indices.isEmpty, isValidFileKey(fileKey) else { return [:] }
        guard var meta = loadMeta(for: fileKey) else { return [:] }

        let uniqueSorted = Array(Set(indices)).sorted()
        var targets: [(blockIndex: UInt64, offset: Int64, expectedLen: Int)] = []
        targets.reserveCapacity(uniqueSorted.count)

        for blockIndex in uniqueSorted {
            guard meta.bitmask.contains(blockIndex),
                  let offset = Self.blockOffset(for: blockIndex),
                  let expectedLen = Self.expectedCiphertextBlockLength(
                      blockIndex: blockIndex,
                      encryptedSize: meta.encryptedSize
                  ) else {
                continue
            }
            targets.append((blockIndex, offset, expectedLen))
        }

        guard !targets.isEmpty else { return [:] }

        let fileURL = ctURL(for: fileKey, pinned: meta.isPinned)
        guard let handle = try? FileHandle(forReadingFrom: fileURL) else {
            if !meta.isPinned {
                metaCache.removeValue(forKey: fileKey)
                lastPersistedAccessDate.removeValue(forKey: fileKey)
            }
            return [:]
        }
        defer { try? handle.close() }

        var result: [UInt64: Data] = [:]
        result.reserveCapacity(targets.count)

        for target in targets {
            do {
                try handle.seek(toOffset: UInt64(target.offset))
                if let chunk = try handle.read(upToCount: target.expectedLen),
                   chunk.count == target.expectedLen {
                    result[target.blockIndex] = chunk
                }
            } catch {
                AppLogger.shared.warn(
                    "CryptStore",
                    "Read failed file=\(fileKey.prefix(12)) block=\(target.blockIndex): \(error.localizedDescription)"
                )
            }
        }

        if !result.isEmpty {
            let now = Date()
            meta.lastAccessed = now
            metaCache[fileKey] = meta

            let lastPersisted = lastPersistedAccessDate[fileKey] ?? .distantPast
            if now.timeIntervalSince(lastPersisted) >= Self.accessPersistThrottleSeconds {
                _ = persistMeta(meta)
            }
        }

        return result
    }

    func writeCiphertextBlocks(
        fileKey: String,
        blocks: [UInt64: Data],
        encryptedSize: Int64,
        header32: Data,
        plaintextSize: Int64,
        persistMetaImmediately: Bool = true
    ) {
        guard isValidFileKey(fileKey),
              header32.count == RcloneCryptEngine.fileHeaderSize,
              encryptedSize >= Int64(RcloneCryptEngine.fileHeaderSize),
              plaintextSize >= 0 else {
            return
        }

        let totalBlocks = Self.computeTotalBlocks(encryptedSize: encryptedSize)
        let now = Date()
        let fm = FileManager.default

        var meta: CachedCiphertextMeta
        var needsResetCT = false
        let existing = loadMeta(for: fileKey)

        if let existing {
            if existing.header32 == header32
                && existing.encryptedSize == encryptedSize
                && existing.plaintextSize == plaintextSize
                && existing.totalBlocks == totalBlocks {
                meta = existing
            } else {
                needsResetCT = true
                meta = CachedCiphertextMeta(
                    fileKey: fileKey,
                    header32: header32,
                    encryptedSize: encryptedSize,
                    plaintextSize: plaintextSize,
                    totalBlocks: totalBlocks,
                    isPinned: existing.isPinned,
                    lastAccessed: now,
                    bitmask: BlockBitmask(totalBlocks: totalBlocks)
                )
            }
        } else {
            meta = CachedCiphertextMeta(
                fileKey: fileKey,
                header32: header32,
                encryptedSize: encryptedSize,
                plaintextSize: plaintextSize,
                totalBlocks: totalBlocks,
                isPinned: false,
                lastAccessed: now,
                bitmask: BlockBitmask(totalBlocks: totalBlocks)
            )
        }

        if !meta.isPinned {
            let policy = ResourceGuardrailMonitor.currentPolicy()
            if let freeBytes = policy.availableOpportunisticBytes,
               freeBytes < Self.minEphemeralDiskHeadroomBytes {
                AppLogger.shared.debug(
                    "CryptStore",
                    "Skipping ephemeral write for \(fileKey.prefix(12)): low disk headroom (\(freeBytes) B)"
                )
                return
            }
        }

        var validatedBlocks: [(blockIndex: UInt64, offset: Int64, data: Data)] = []
        validatedBlocks.reserveCapacity(blocks.count)
        for blockIndex in blocks.keys.sorted() {
            guard blockIndex < totalBlocks,
                  let data = blocks[blockIndex],
                  let offset = Self.blockOffset(for: blockIndex),
                  let expectedLen = Self.expectedCiphertextBlockLength(
                      blockIndex: blockIndex,
                      encryptedSize: encryptedSize
                  ) else {
                continue
            }
            guard data.count == expectedLen else {
                AppLogger.shared.warn(
                    "CryptStore",
                    "Ignoring mismatched ciphertext block length file=\(fileKey.prefix(12)) block=\(blockIndex) got=\(data.count) expected=\(expectedLen)"
                )
                continue
            }
            validatedBlocks.append((blockIndex, offset, data))
        }

        let targetDir = directory(pinned: meta.isPinned)
        Self.ensureDirectory(targetDir)
        let fileURL = ctURL(for: fileKey, pinned: meta.isPinned)

        if validatedBlocks.isEmpty && existing != nil && !needsResetCT && fm.fileExists(atPath: fileURL.path) {
            return
        }

        if needsResetCT {
            try? fm.removeItem(at: fileURL)
        }

        var wroteHeader = false
        var wroteAnyBlock = false

        if !fm.fileExists(atPath: fileURL.path) {
            let created = fm.createFile(
                atPath: fileURL.path,
                contents: header32,
                attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
            )
            guard created else {
                AppLogger.shared.warn("CryptStore", "Failed to create .ct file for \(fileKey.prefix(12))")
                return
            }
            wroteHeader = true
        }

        do {
            let handle = try FileHandle(forUpdating: fileURL)
            defer { try? handle.close() }

            if !wroteHeader {
                let currentSize = try handle.seekToEnd()
                if currentSize < UInt64(RcloneCryptEngine.fileHeaderSize) {
                    try handle.seek(toOffset: 0)
                    try handle.write(contentsOf: header32)
                    wroteHeader = true
                }
            }

            for item in validatedBlocks {
                try handle.seek(toOffset: UInt64(item.offset))
                try handle.write(contentsOf: item.data)
                meta.bitmask.markPresent(item.blockIndex)
                wroteAnyBlock = true
            }
        } catch {
            AppLogger.shared.warn(
                "CryptStore",
                "Batch write interrupted for \(fileKey.prefix(12)): \(error.localizedDescription)"
            )
        }

        applyFileProtection(to: fileURL)

        if wroteHeader || wroteAnyBlock || needsResetCT || existing == nil {
            meta.lastAccessed = now
            metaCache[fileKey] = meta
            let lastMetaWrite = lastPersistedMetaDate[fileKey] ?? .distantPast
            let shouldPersistNow = persistMetaImmediately
                || wroteHeader
                || needsResetCT
                || existing == nil
                || meta.isComplete
                || now.timeIntervalSince(lastMetaWrite) >= Self.streamingMetaPersistThrottleSeconds
            if shouldPersistNow {
                _ = persistMeta(meta)
            } else {
                dirtyMetaKeys.insert(fileKey)
            }
        }
    }

    func flushMeta(for fileKey: String) {
        guard isValidFileKey(fileKey), dirtyMetaKeys.contains(fileKey), let meta = metaCache[fileKey] else {
            return
        }
        _ = persistMeta(meta)
    }

    func missingBlockRanges(fileKey: String, totalBlocks: UInt64) -> [(UInt64, UInt64)] {
        guard totalBlocks > 0 else { return [] }
        guard let meta = loadMeta(for: fileKey), meta.totalBlocks == totalBlocks else {
            return [(0, totalBlocks - 1)]
        }
        let ctPath = ctURL(for: fileKey, pinned: meta.isPinned).path
        guard FileManager.default.fileExists(atPath: ctPath) else {
            return [(0, totalBlocks - 1)]
        }
        return meta.bitmask.missingBlockRanges()
    }

    func promoteToPinned(fileKey: String) -> Bool {
        guard isValidFileKey(fileKey) else { return false }
        flushMeta(for: fileKey)
        let fm = FileManager.default
        Self.ensureDirectory(pinnedDir)

        let pinnedCT = ctURL(for: fileKey, pinned: true)
        let pinnedMeta = metaURL(for: fileKey, pinned: true)
        let ephCT = ctURL(for: fileKey, pinned: false)
        let ephMeta = metaURL(for: fileKey, pinned: false)

        if var existingPinned = loadMetaFromDisk(fileKey: fileKey, pinned: true) {
            if !existingPinned.isPinned {
                existingPinned.isPinned = true
                _ = persistMeta(existingPinned)
            } else {
                metaCache[fileKey] = existingPinned
            }
            applyFileProtection(to: pinnedCT)
            applyFileProtection(to: pinnedMeta)
            try? fm.removeItem(at: ephCT)
            try? fm.removeItem(at: ephMeta)
            return true
        }

        let hasEphCT = fm.fileExists(atPath: ephCT.path)
        let hasEphMeta = fm.fileExists(atPath: ephMeta.path)
        guard hasEphCT || hasEphMeta else {
            metaCache.removeValue(forKey: fileKey)
            lastPersistedAccessDate.removeValue(forKey: fileKey)
            return false
        }

        guard var meta = loadMetaFromDisk(fileKey: fileKey, pinned: false) else {
            return false
        }

        if hasEphCT {
            do {
                try? fm.removeItem(at: pinnedCT)
                try fm.moveItem(at: ephCT, to: pinnedCT)
                applyFileProtection(to: pinnedCT)
            } catch {
                AppLogger.shared.error(
                    "CryptStore",
                    "Failed to move .ct to pinned for \(fileKey.prefix(12)): \(error.localizedDescription)"
                )
                return false
            }
        }

        meta.isPinned = true
        meta.lastAccessed = Date()
        let persisted = persistMeta(meta)
        guard persisted else {
            if hasEphCT {
                try? fm.moveItem(at: pinnedCT, to: ephCT)
            }
            return false
        }

        try? fm.removeItem(at: ephMeta)
        return true
    }

    func unpin(fileKey: String) {
        guard isValidFileKey(fileKey) else { return }
        let fm = FileManager.default

        let pinnedCT = ctURL(for: fileKey, pinned: true)
        let pinnedMeta = metaURL(for: fileKey, pinned: true)
        let hasPinnedCT = fm.fileExists(atPath: pinnedCT.path)
        let hasPinnedMeta = fm.fileExists(atPath: pinnedMeta.path)

        guard hasPinnedCT || hasPinnedMeta else {
            if metaCache[fileKey]?.isPinned == true {
                metaCache.removeValue(forKey: fileKey)
                lastPersistedAccessDate.removeValue(forKey: fileKey)
            }
            return
        }

        Self.ensureDirectory(ephemeralDir)
        let ephCT = ctURL(for: fileKey, pinned: false)
        let ephMeta = metaURL(for: fileKey, pinned: false)

        if var meta = loadMetaFromDisk(fileKey: fileKey, pinned: true) {
            var ctMoved = !hasPinnedCT
            if hasPinnedCT {
                do {
                    try? fm.removeItem(at: ephCT)
                    try fm.moveItem(at: pinnedCT, to: ephCT)
                    applyFileProtection(to: ephCT)
                    ctMoved = true
                } catch {
                    AppLogger.shared.warn(
                        "CryptStore",
                        "Failed to demote .ct on unpin for \(fileKey.prefix(12)): \(error.localizedDescription)"
                    )
                    try? fm.removeItem(at: pinnedCT)
                }
            }
            if ctMoved {
                meta.isPinned = false
                meta.lastAccessed = Date()
                _ = persistMeta(meta)
            } else {
                try? fm.removeItem(at: ephMeta)
            }
            try? fm.removeItem(at: pinnedMeta)
        } else {
            try? fm.removeItem(at: pinnedCT)
            try? fm.removeItem(at: pinnedMeta)
        }

        metaCache.removeValue(forKey: fileKey)
        lastPersistedAccessDate.removeValue(forKey: fileKey)
    }

    func completeCiphertextFileURL(for fileKey: String) -> URL? {
        guard isValidFileKey(fileKey) else { return nil }
        let fm = FileManager.default

        for isPinned in [true, false] {
            let ct = ctURL(for: fileKey, pinned: isPinned)
            let metaFile = metaURL(for: fileKey, pinned: isPinned)
            guard fm.fileExists(atPath: ct.path), fm.fileExists(atPath: metaFile.path) else {
                continue
            }

            let meta: CachedCiphertextMeta?
            if let cached = metaCache[fileKey], cached.isPinned == isPinned {
                meta = cached
            } else {
                meta = loadMetaFromDisk(fileKey: fileKey, pinned: isPinned)
            }

            guard let resolvedMeta = meta, resolvedMeta.isComplete else {
                continue
            }

            if let attrs = try? fm.attributesOfItem(atPath: ct.path),
               let fileSize = (attrs[.size] as? NSNumber)?.int64Value,
               fileSize >= resolvedMeta.encryptedSize {
                return ct
            }
        }
        return nil
    }

    func ephemeralDiskUsageBytes() -> Int64 {
        Self.directoryDiskUsageBytes(at: ephemeralDir)
    }

    func pinnedDiskUsageBytes() -> Int64 {
        Self.directoryDiskUsageBytes(at: pinnedDir)
    }

    func clearEphemeralCache() {
        let fm = FileManager.default
        try? fm.removeItem(at: ephemeralDir)
        Self.ensureDirectory(ephemeralDir)

        let keysToRemove = metaCache.compactMap { key, value in
            value.isPinned ? nil : key
        }
        for key in keysToRemove {
            metaCache.removeValue(forKey: key)
            lastPersistedAccessDate.removeValue(forKey: key)
        }
        AppLogger.shared.info("CryptStore", "Cleared ephemeral ciphertext block cache")
    }

    func clearAllPinned() {
        let fm = FileManager.default
        try? fm.removeItem(at: pinnedDir)
        Self.ensureDirectory(pinnedDir)

        let keysToRemove = metaCache.compactMap { key, value in
            value.isPinned ? key : nil
        }
        for key in keysToRemove {
            metaCache.removeValue(forKey: key)
            lastPersistedAccessDate.removeValue(forKey: key)
        }
        AppLogger.shared.info("CryptStore", "Cleared all pinned ciphertext files")
    }

    func purgeFile(fileKey: String) {
        guard isValidFileKey(fileKey) else { return }
        let fm = FileManager.default
        for isPinned in [false, true] {
            try? fm.removeItem(at: ctURL(for: fileKey, pinned: isPinned))
            try? fm.removeItem(at: metaURL(for: fileKey, pinned: isPinned))
        }
        metaCache.removeValue(forKey: fileKey)
        lastPersistedAccessDate.removeValue(forKey: fileKey)
    }

    func pruneIfNeeded(maxBytes: Int64? = nil) {
        let effectiveCap: Int64
        if let explicitCap = maxBytes {
            effectiveCap = max(0, explicitCap)
        } else {
            let storedMB = UserDefaults.standard.integer(forKey: AppStorageKeys.ciphertextCacheCapMB)
            let clampedMB: Int
            if storedMB <= 0 {
                clampedMB = Self.defaultCacheCapMB
            } else {
                clampedMB = min(Self.maxCacheCapMB, max(Self.minCacheCapMB, storedMB))
            }
            let userConfiguredCap = Int64(clampedMB) * 1024 * 1024
            let guardrailCap = ResourceGuardrailMonitor.currentPolicy().recommendedEphemeralCacheCapBytes
            effectiveCap = min(userConfiguredCap, guardrailCap)
        }

        let fm = FileManager.default
        let resourceKeys: [URLResourceKey] = [
            .isRegularFileKey,
            .totalFileAllocatedSizeKey,
            .fileAllocatedSizeKey,
            .fileSizeKey,
            .contentModificationDateKey
        ]
        guard let files = try? fm.contentsOfDirectory(
            at: ephemeralDir,
            includingPropertiesForKeys: resourceKeys,
            options: [.skipsHiddenFiles]
        ), !files.isEmpty else {
            return
        }

        struct EphemeralEntry {
            let fileKey: String
            var ctURL: URL?
            var metaURL: URL?
            var bytes: Int64 = 0
            var fallbackDate: Date = .distantPast
        }

        var entriesByKey: [String: EphemeralEntry] = [:]
        var strayFiles: [(url: URL, bytes: Int64)] = []
        var totalUsage: Int64 = 0

        for url in files {
            guard let values = try? url.resourceValues(forKeys: Set(resourceKeys)),
                  values.isRegularFile == true else {
                continue
            }
            let size = Self.allocatedDiskSize(from: values)
            totalUsage += size
            let name = url.lastPathComponent
            let modDate = values.contentModificationDate ?? .distantPast

            if name.hasSuffix(Self.metaExtension) {
                let key = String(name.dropLast(Self.metaExtension.count))
                var entry = entriesByKey[key] ?? EphemeralEntry(fileKey: key)
                entry.metaURL = url
                entry.bytes += size
                entry.fallbackDate = max(entry.fallbackDate, modDate)
                entriesByKey[key] = entry
            } else if name.hasSuffix(Self.ctExtension) {
                let key = String(name.dropLast(Self.ctExtension.count))
                var entry = entriesByKey[key] ?? EphemeralEntry(fileKey: key)
                entry.ctURL = url
                entry.bytes += size
                entry.fallbackDate = max(entry.fallbackDate, modDate)
                entriesByKey[key] = entry
            } else {
                strayFiles.append((url, size))
            }
        }

        guard totalUsage > effectiveCap else { return }

        let targetBytes = (effectiveCap * 3) / 4
        var evictedCount = 0
        var evictedBytes: Int64 = 0

        for stray in strayFiles {
            guard totalUsage > targetBytes else { break }
            try? fm.removeItem(at: stray.url)
            totalUsage = max(0, totalUsage - stray.bytes)
            evictedBytes += stray.bytes
        }

        var ranked: [(entry: EphemeralEntry, lastAccessed: Date)] = []
        ranked.reserveCapacity(entriesByKey.count)

        for entry in entriesByKey.values {
            let accessed: Date
            if let cached = metaCache[entry.fileKey], !cached.isPinned {
                accessed = cached.lastAccessed
            } else if let metaFile = entry.metaURL,
                      let data = try? Data(contentsOf: metaFile),
                      let decoded = try? decoder.decode(CachedCiphertextMeta.self, from: data) {
                accessed = decoded.lastAccessed
            } else {
                accessed = entry.fallbackDate
            }
            ranked.append((entry, accessed))
        }

        ranked.sort { lhs, rhs in
            if lhs.lastAccessed != rhs.lastAccessed {
                return lhs.lastAccessed < rhs.lastAccessed
            }
            return lhs.entry.fileKey < rhs.entry.fileKey
        }

        for item in ranked {
            guard totalUsage > targetBytes else { break }
            if let ct = item.entry.ctURL {
                try? fm.removeItem(at: ct)
            }
            if let metaFile = item.entry.metaURL {
                try? fm.removeItem(at: metaFile)
            }
            if metaCache[item.entry.fileKey]?.isPinned != true {
                metaCache.removeValue(forKey: item.entry.fileKey)
                lastPersistedAccessDate.removeValue(forKey: item.entry.fileKey)
            }
            totalUsage = max(0, totalUsage - item.entry.bytes)
            evictedCount += 1
            evictedBytes += item.entry.bytes
        }

        if evictedCount > 0 {
            let evictedMB = evictedBytes / (1024 * 1024)
            let remainingMB = totalUsage / (1024 * 1024)
            let capMB = effectiveCap / (1024 * 1024)
            AppLogger.shared.info(
                "CryptStore",
                "Pruned \(evictedCount) ephemeral ciphertext files (\(evictedMB) MB), remaining=\(remainingMB) MB, cap=\(capMB) MB"
            )
        }
    }

    // MARK: - Private Helpers

    private func isValidFileKey(_ fileKey: String) -> Bool {
        !fileKey.isEmpty && !fileKey.contains("/") && !fileKey.contains("..")
    }

    private func directory(pinned: Bool) -> URL {
        pinned ? pinnedDir : ephemeralDir
    }

    private func ctURL(for fileKey: String, pinned: Bool) -> URL {
        directory(pinned: pinned).appendingPathComponent(fileKey + Self.ctExtension, isDirectory: false)
    }

    private func metaURL(for fileKey: String, pinned: Bool) -> URL {
        directory(pinned: pinned).appendingPathComponent(fileKey + Self.metaExtension, isDirectory: false)
    }

    private func loadMetaFromDisk(fileKey: String, pinned: Bool) -> CachedCiphertextMeta? {
        let fm = FileManager.default
        let metaFile = metaURL(for: fileKey, pinned: pinned)
        guard fm.fileExists(atPath: metaFile.path) else { return nil }

        do {
            let data = try Data(contentsOf: metaFile)
            var decoded = try decoder.decode(CachedCiphertextMeta.self, from: data)
            guard decoded.header32.count == RcloneCryptEngine.fileHeaderSize,
                  decoded.encryptedSize >= Int64(RcloneCryptEngine.fileHeaderSize) else {
                try? fm.removeItem(at: metaFile)
                return nil
            }
            if decoded.isPinned != pinned {
                decoded.isPinned = pinned
            }
            let ctFile = ctURL(for: fileKey, pinned: pinned)
            if !fm.fileExists(atPath: ctFile.path) {
                try? fm.removeItem(at: metaFile)
                return nil
            }
            metaCache[fileKey] = decoded
            lastPersistedAccessDate[fileKey] = decoded.lastAccessed
            return decoded
        } catch {
            AppLogger.shared.warn(
                "CryptStore",
                "Corrupt meta JSON for \(fileKey.prefix(12)) (\(pinned ? "pinned" : "ephemeral")): \(error.localizedDescription)"
            )
            try? fm.removeItem(at: metaFile)
            return nil
        }
    }

    private func persistMeta(_ meta: CachedCiphertextMeta) -> Bool {
        let targetDir = directory(pinned: meta.isPinned)
        Self.ensureDirectory(targetDir)
        let url = metaURL(for: meta.fileKey, pinned: meta.isPinned)

        do {
            let data = try encoder.encode(meta)
            try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            applyFileProtection(to: url)
            metaCache[meta.fileKey] = meta
            lastPersistedAccessDate[meta.fileKey] = meta.lastAccessed
            lastPersistedMetaDate[meta.fileKey] = Date()
            dirtyMetaKeys.remove(meta.fileKey)
            return true
        } catch {
            AppLogger.shared.warn(
                "CryptStore",
                "Failed to persist meta for \(meta.fileKey.prefix(12)): \(error.localizedDescription)"
            )
            return false
        }
    }

    private func applyFileProtection(to url: URL) {
        guard FileManager.default.fileExists(atPath: url.path) else { return }
        try? FileManager.default.setAttributes(
            [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
            ofItemAtPath: url.path
        )
    }

    private static func ensureDirectory(_ dir: URL) {
        let fm = FileManager.default
        if !fm.fileExists(atPath: dir.path) {
            do {
                try fm.createDirectory(
                    at: dir,
                    withIntermediateDirectories: true,
                    attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
                )
            } catch {
                AppLogger.shared.error(
                    "CryptStore",
                    "Failed to create directory \(dir.lastPathComponent): \(error.localizedDescription)"
                )
            }
        }
        var mutableDir = dir
        var rv = URLResourceValues()
        rv.isExcludedFromBackup = true
        try? mutableDir.setResourceValues(rv)
        try? fm.setAttributes(
            [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
            ofItemAtPath: dir.path
        )
    }

    private static func computeTotalBlocks(encryptedSize: Int64) -> UInt64 {
        let headerSize = Int64(RcloneCryptEngine.fileHeaderSize)
        let blockSize = Int64(RcloneCryptEngine.blockSize)
        guard encryptedSize > headerSize else { return 0 }
        let body = encryptedSize - headerSize
        return UInt64((body + blockSize - 1) / blockSize)
    }

    private static func blockOffset(for blockIndex: UInt64) -> Int64? {
        let headerSize = Int64(RcloneCryptEngine.fileHeaderSize)
        let blockSize = Int64(RcloneCryptEngine.blockSize)
        guard blockIndex <= UInt64(Int64.max / blockSize) else { return nil }
        let (product, overflow1) = Int64(blockIndex).multipliedReportingOverflow(by: blockSize)
        if overflow1 { return nil }
        let (offset, overflow2) = headerSize.addingReportingOverflow(product)
        if overflow2 { return nil }
        return offset
    }

    private static func expectedCiphertextBlockLength(blockIndex: UInt64, encryptedSize: Int64) -> Int? {
        guard let offset = blockOffset(for: blockIndex), offset < encryptedSize else { return nil }
        let remaining = encryptedSize - offset
        let expected = min(Int64(RcloneCryptEngine.blockSize), remaining)
        guard expected > 0, expected <= Int64(Int.max) else { return nil }
        return Int(expected)
    }

    private static func directoryDiskUsageBytes(at dir: URL) -> Int64 {
        let fm = FileManager.default
        let keys: [URLResourceKey] = [
            .isRegularFileKey,
            .totalFileAllocatedSizeKey,
            .fileAllocatedSizeKey,
            .fileSizeKey
        ]
        guard let enumerator = fm.enumerator(
            at: dir,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        var total: Int64 = 0
        let keySet = Set(keys)
        for case let fileURL as URL in enumerator {
            guard let values = try? fileURL.resourceValues(forKeys: keySet),
                  values.isRegularFile == true else {
                continue
            }
            total += allocatedDiskSize(from: values)
        }
        return total
    }

    private static func allocatedDiskSize(from values: URLResourceValues) -> Int64 {
        if let totalAllocated = values.totalFileAllocatedSize, totalAllocated > 0 {
            return Int64(totalAllocated)
        }
        if let allocated = values.fileAllocatedSize, allocated > 0 {
            return Int64(allocated)
        }
        if let logical = values.fileSize, logical > 0 {
            return Int64(logical)
        }
        return 0
    }
}
