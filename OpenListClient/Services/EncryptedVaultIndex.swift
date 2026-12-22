import Foundation
import CryptoKit

struct VaultProfileCredential: Sendable {
    let password: String
    let salt: String
}

struct VaultIndexEntry: Codable, Sendable, Hashable {
    let serverID: UUID
    let profileID: UUID
    let parent: String
    let name: String
    let size: Int64
    let isDir: Bool
    let type: Int
    let modified: Date
    let indexedAt: Date
}

struct VaultIndexStats: Sendable, Equatable {
    let entryCount: Int
    let profileCount: Int
    let diskBytes: Int64
    let lastUpdated: Date?
}

actor EncryptedVaultIndex {
    static let shared = EncryptedVaultIndex()

    private static let keyDomainSeparator = "openlist.vault.index.v1"
    private static let fingerprintDomainSeparator = "openlist.vault.index.fp.v1"
    private static let payloadVersion = 1
    private static let maxEntriesPerProfile = 50_000
    private static let debounceNanoseconds: UInt64 = 1_500_000_000
    private static let directoryName = "OpenListVaultIndex"
    private static let fileExtension = "vidx"
    private static let metaFileName = "meta.json"

    private struct DiskPayload: Codable, Sendable {
        let version: Int
        let profileID: UUID
        let updatedAt: Date
        let entries: [VaultIndexEntry]
    }

    private struct ProfileMeta: Codable, Sendable {
        var entryCount: Int
        var lastUpdated: Date
    }

    private struct MetaFile: Codable, Sendable {
        var profiles: [String: ProfileMeta]
    }

    private struct RankedMatch {
        let rank: Int
        let fullPath: String
        let entry: VaultIndexEntry
    }

    private let baseDirectoryURL: URL
    private let encoder: JSONEncoder
    private let decoder: JSONDecoder

    private var loadedProfiles: [UUID: [String: VaultIndexEntry]] = [:]
    private var loadedKeyFingerprints: [UUID: String] = [:]
    private var loadedKeys: [UUID: SymmetricKey] = [:]
    private var dirtyProfiles: Set<UUID> = []
    private var flushTasks: [UUID: Task<Void, Never>] = [:]
    private var flushTokens: [UUID: UInt64] = [:]
    private var metaCache: MetaFile?

    private init() {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        self.baseDirectoryURL = appSupport.appendingPathComponent(Self.directoryName, isDirectory: true)

        let enc = JSONEncoder()
        enc.dateEncodingStrategy = .secondsSince1970
        self.encoder = enc

        let dec = JSONDecoder()
        dec.dateDecodingStrategy = .secondsSince1970
        self.decoder = dec
    }

    static func isIndexingEnabled() -> Bool {
        UserDefaults.standard.object(forKey: AppStorageKeys.enableEncryptedVaultIndex) as? Bool ?? true
    }

    func indexDirectory(
        serverID: UUID,
        profile: CryptProfile,
        password: String,
        salt: String,
        directoryPath: String,
        objects: [OpenListObject]
    ) {
        guard Self.isIndexingEnabled() else { return }

        let (key, fingerprint) = Self.deriveKeyAndFingerprint(
            profileID: profile.id,
            password: password,
            salt: salt
        )
        ensureProfileLoaded(profileID: profile.id, key: key, fingerprint: fingerprint)

        let normalizedDir = PathUtils.normalizePath(directoryPath)
        var entries = loadedProfiles[profile.id] ?? [:]

        // Replace only entries belonging to this normalized directory so deletions/renames
        // in this folder are reflected while all other indexed directories remain intact.
        let staleKeys = entries.compactMap { (path, entry) -> String? in
            entry.parent == normalizedDir ? path : nil
        }
        for staleKey in staleKeys {
            entries.removeValue(forKey: staleKey)
        }

        let now = Date()
        for obj in objects {
            guard !obj.name.isEmpty else { continue }
            let fullPath = PathUtils.join(directory: normalizedDir, name: obj.name)
            entries[fullPath] = VaultIndexEntry(
                serverID: serverID,
                profileID: profile.id,
                parent: normalizedDir,
                name: obj.name,
                size: obj.size,
                isDir: obj.isDir,
                type: obj.type,
                modified: obj.modified,
                indexedAt: now
            )
        }

        if entries.count > Self.maxEntriesPerProfile {
            let overflow = entries.count - Self.maxEntriesPerProfile
            let oldestKeys = entries
                .sorted { lhs, rhs in
                    if lhs.value.indexedAt != rhs.value.indexedAt {
                        return lhs.value.indexedAt < rhs.value.indexedAt
                    }
                    return lhs.key < rhs.key
                }
                .prefix(overflow)
                .map(\.key)
            for keyToPrune in oldestKeys {
                entries.removeValue(forKey: keyToPrune)
            }
        }

        loadedProfiles[profile.id] = entries
        loadedKeyFingerprints[profile.id] = fingerprint
        loadedKeys[profile.id] = key
        dirtyProfiles.insert(profile.id)

        var meta = loadMetaIfNeeded()
        meta.profiles[profile.id.uuidString] = ProfileMeta(
            entryCount: entries.count,
            lastUpdated: now
        )
        metaCache = meta

        scheduleDebouncedFlush(for: profile.id)
    }

    func search(
        serverID: UUID,
        profiles: [CryptProfile],
        credentials: [UUID: VaultProfileCredential],
        keyword: String,
        filter: BrowserFilter,
        subtreePrefix: String?,
        limit: Int = 200
    ) -> [SearchResultNode] {
        guard limit > 0 else { return [] }

        let trimmedKeyword = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedKeyword.isEmpty else { return [] }
        let lowerKeyword = trimmedKeyword.lowercased()
        let tokens = lowerKeyword
            .components(separatedBy: .whitespacesAndNewlines)
            .filter { !$0.isEmpty }
        guard !tokens.isEmpty else { return [] }

        let normalizedSubtree: String? = {
            guard let raw = subtreePrefix?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !raw.isEmpty else {
                return nil
            }
            let normalized = PathUtils.normalizePath(raw)
            return normalized == "/" ? nil : normalized
        }()
        let subtreeSlashPrefix = normalizedSubtree.map { $0 + "/" }

        var matches: [RankedMatch] = []
        matches.reserveCapacity(min(limit, 256))

        for profile in profiles where profile.isEnabled && profile.serverID == serverID {
            guard let credential = credentials[profile.id] else { continue }
            let (key, fingerprint) = Self.deriveKeyAndFingerprint(
                profileID: profile.id,
                password: credential.password,
                salt: credential.salt
            )
            ensureProfileLoaded(profileID: profile.id, key: key, fingerprint: fingerprint)

            guard let entries = loadedProfiles[profile.id], !entries.isEmpty else { continue }

            for (fullPath, entry) in entries {
                guard entry.serverID == serverID else { continue }

                if let normalizedSubtree, let subtreeSlashPrefix {
                    let inSubtree = entry.parent == normalizedSubtree
                        || entry.parent.hasPrefix(subtreeSlashPrefix)
                        || fullPath == normalizedSubtree
                        || fullPath.hasPrefix(subtreeSlashPrefix)
                    if !inSubtree { continue }
                }

                let lowerName = entry.name.lowercased()
                let rank: Int
                if Self.containsAllTokens(lowerName, tokens: tokens) {
                    if lowerName == lowerKeyword {
                        rank = 0
                    } else if lowerName.hasPrefix(lowerKeyword) {
                        rank = 1
                    } else if lowerName.contains(lowerKeyword) {
                        rank = 2
                    } else {
                        rank = 3
                    }
                } else {
                    let lowerPath = fullPath.lowercased()
                    guard Self.containsAllTokens(lowerPath, tokens: tokens) else { continue }
                    rank = 4
                }

                guard Self.matchesFilter(entry, filter: filter) else { continue }

                matches.append(RankedMatch(rank: rank, fullPath: fullPath, entry: entry))
            }
        }

        guard !matches.isEmpty else { return [] }

        matches.sort { lhs, rhs in
            if lhs.rank != rhs.rank {
                return lhs.rank < rhs.rank
            }
            if lhs.entry.modified != rhs.entry.modified {
                return lhs.entry.modified > rhs.entry.modified
            }
            return lhs.fullPath < rhs.fullPath
        }

        var results: [SearchResultNode] = []
        results.reserveCapacity(min(limit, matches.count))
        var seenIDs: Set<String> = []
        seenIDs.reserveCapacity(min(limit, matches.count))

        for match in matches {
            let node = SearchResultNode(
                parent: match.entry.parent,
                name: match.entry.name,
                isDir: match.entry.isDir,
                size: match.entry.size,
                type: match.entry.type
            )
            if seenIDs.insert(node.id).inserted {
                results.append(node)
                if results.count >= limit {
                    break
                }
            }
        }

        return results
    }

    func lockMemoryCache() {
        for (profileID, task) in flushTasks {
            task.cancel()
            flushTokens[profileID] = (flushTokens[profileID] ?? 0) &+ 1
        }
        flushTasks.removeAll()

        let pending = Array(dirtyProfiles)
        for profileID in pending {
            flushProfileToDisk(profileID: profileID)
        }
        dirtyProfiles.removeAll()

        loadedProfiles.removeAll(keepingCapacity: false)
        loadedKeyFingerprints.removeAll(keepingCapacity: false)
        loadedKeys.removeAll(keepingCapacity: false)

        AppLogger.shared.info("VaultIndex", "Scrubbed decrypted vault index cache from memory")
    }

    func clearProfile(profileID: UUID) {
        flushTasks.removeValue(forKey: profileID)?.cancel()
        flushTokens[profileID] = (flushTokens[profileID] ?? 0) &+ 1
        dirtyProfiles.remove(profileID)
        loadedProfiles.removeValue(forKey: profileID)
        loadedKeyFingerprints.removeValue(forKey: profileID)
        loadedKeys.removeValue(forKey: profileID)

        let fileURL = profileFileURL(for: profileID)
        if FileManager.default.fileExists(atPath: fileURL.path) {
            try? FileManager.default.removeItem(at: fileURL)
        }

        var meta = loadMetaIfNeeded()
        if meta.profiles.removeValue(forKey: profileID.uuidString) != nil {
            metaCache = meta
            saveMetaToDisk(meta)
        }
    }

    func clearAll() {
        for (profileID, task) in flushTasks {
            task.cancel()
            flushTokens[profileID] = (flushTokens[profileID] ?? 0) &+ 1
        }
        flushTasks.removeAll()
        dirtyProfiles.removeAll()
        loadedProfiles.removeAll(keepingCapacity: false)
        loadedKeyFingerprints.removeAll(keepingCapacity: false)
        loadedKeys.removeAll(keepingCapacity: false)
        metaCache = MetaFile(profiles: [:])

        let fm = FileManager.default
        if fm.fileExists(atPath: baseDirectoryURL.path),
           let items = try? fm.contentsOfDirectory(at: baseDirectoryURL, includingPropertiesForKeys: nil) {
            for item in items {
                try? fm.removeItem(at: item)
            }
        }
    }

    func stats() -> VaultIndexStats {
        let fm = FileManager.default
        let meta = loadMetaIfNeeded()

        var diskBytes: Int64 = 0
        var diskProfileDates: [UUID: Date] = [:]

        if fm.fileExists(atPath: baseDirectoryURL.path),
           let items = try? fm.contentsOfDirectory(
               at: baseDirectoryURL,
               includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey],
               options: [.skipsHiddenFiles]
           ) {
            for item in items {
                let values = try? item.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
                if let size = values?.fileSize {
                    diskBytes += Int64(size)
                }
                if item.pathExtension == Self.fileExtension {
                    let stem = item.deletingPathExtension().lastPathComponent
                    if let uuid = UUID(uuidString: stem) {
                        diskProfileDates[uuid] = values?.contentModificationDate ?? .distantPast
                    }
                }
            }
        }

        var allProfileIDs = Set(diskProfileDates.keys)
        for (profileID, entries) in loadedProfiles where !entries.isEmpty {
            allProfileIDs.insert(profileID)
        }

        var totalEntries = 0
        var latestUpdate: Date?

        for profileID in allProfileIDs {
            let key = profileID.uuidString
            if let loaded = loadedProfiles[profileID] {
                totalEntries += loaded.count
                let candidateDate = meta.profiles[key]?.lastUpdated
                    ?? loaded.values.map(\.indexedAt).max()
                    ?? diskProfileDates[profileID]
                if let candidateDate, candidateDate != .distantPast {
                    if let current = latestUpdate {
                        if candidateDate > current { latestUpdate = candidateDate }
                    } else {
                        latestUpdate = candidateDate
                    }
                }
            } else if let profileMeta = meta.profiles[key] {
                totalEntries += profileMeta.entryCount
                if let current = latestUpdate {
                    if profileMeta.lastUpdated > current { latestUpdate = profileMeta.lastUpdated }
                } else {
                    latestUpdate = profileMeta.lastUpdated
                }
            } else if let mdate = diskProfileDates[profileID], mdate != .distantPast {
                if let current = latestUpdate {
                    if mdate > current { latestUpdate = mdate }
                } else {
                    latestUpdate = mdate
                }
            }
        }

        return VaultIndexStats(
            entryCount: totalEntries,
            profileCount: allProfileIDs.count,
            diskBytes: diskBytes,
            lastUpdated: latestUpdate
        )
    }

    // MARK: - Private Helpers

    private static func appendLengthPrefixed(_ string: String, to data: inout Data) {
        let utf8 = Array(string.utf8)
        var countLE = UInt64(utf8.count).littleEndian
        withUnsafeBytes(of: &countLE) { data.append(contentsOf: $0) }
        if !utf8.isEmpty {
            data.append(contentsOf: utf8)
        }
    }

    private static func deriveKeyAndFingerprint(
        profileID: UUID,
        password: String,
        salt: String
    ) -> (SymmetricKey, String) {
        let revealedPassword = RcloneCryptEngine.revealIfNeeded(password)
        let revealedSalt = RcloneCryptEngine.revealIfNeeded(salt)

        var ikmData = Data()
        appendLengthPrefixed(revealedPassword, to: &ikmData)
        appendLengthPrefixed(revealedSalt, to: &ikmData)

        var saltData = Data()
        appendLengthPrefixed(profileID.uuidString, to: &saltData)
        appendLengthPrefixed(revealedSalt, to: &saltData)

        let infoData = Data(keyDomainSeparator.utf8)
        let derivedKey = HKDF<SHA256>.deriveKey(
            inputKeyMaterial: SymmetricKey(data: ikmData),
            salt: saltData,
            info: infoData,
            outputByteCount: 32
        )

        var hasher = SHA256()
        hasher.update(data: Data(fingerprintDomainSeparator.utf8))
        derivedKey.withUnsafeBytes { rawBuffer in
            hasher.update(bufferPointer: rawBuffer)
        }
        let digest = hasher.finalize()
        let fingerprint = digest.map { String(format: "%02x", $0) }.joined()
        return (derivedKey, fingerprint)
    }

    private static func containsAllTokens(_ text: String, tokens: [String]) -> Bool {
        for token in tokens {
            if !text.contains(token) {
                return false
            }
        }
        return true
    }

    private static func matchesFilter(_ entry: VaultIndexEntry, filter: BrowserFilter) -> Bool {
        guard filter != .all else { return true }
        let obj = OpenListObject(
            name: entry.name,
            size: entry.size,
            isDir: entry.isDir,
            type: entry.type
        )
        switch filter {
        case .all:
            return true
        case .video:
            return obj.isVideo
        case .image:
            return obj.isImage
        case .audio:
            return obj.isAudio
        case .document:
            return obj.isDocumentLike
        case .archive:
            return obj.isArchive
        case .folder:
            return obj.isFolder
        }
    }

    private func profileFileURL(for profileID: UUID) -> URL {
        baseDirectoryURL.appendingPathComponent("\(profileID.uuidString).\(Self.fileExtension)")
    }

    private func metaFileURL() -> URL {
        baseDirectoryURL.appendingPathComponent(Self.metaFileName)
    }

    @discardableResult
    private func ensureStorageDirectory() -> Bool {
        let fm = FileManager.default
        do {
            if !fm.fileExists(atPath: baseDirectoryURL.path) {
                try fm.createDirectory(
                    at: baseDirectoryURL,
                    withIntermediateDirectories: true,
                    attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
                )
            } else {
                try? fm.setAttributes(
                    [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                    ofItemAtPath: baseDirectoryURL.path
                )
            }
            var dirURL = baseDirectoryURL
            var resourceValues = URLResourceValues()
            resourceValues.isExcludedFromBackup = true
            try? dirURL.setResourceValues(resourceValues)
            return true
        } catch {
            AppLogger.shared.error("VaultIndex", "Failed to prepare index directory: \(error.localizedDescription)")
            return false
        }
    }

    private func ensureProfileLoaded(profileID: UUID, key: SymmetricKey, fingerprint: String) {
        if loadedProfiles[profileID] != nil, loadedKeyFingerprints[profileID] == fingerprint {
            loadedKeys[profileID] = key
            return
        }

        if let existingFingerprint = loadedKeyFingerprints[profileID], existingFingerprint != fingerprint {
            flushTasks.removeValue(forKey: profileID)?.cancel()
            flushTokens[profileID] = (flushTokens[profileID] ?? 0) &+ 1
            dirtyProfiles.remove(profileID)
        }

        // Key changed or not yet loaded: reload cleanly from encrypted disk file.
        let fileURL = profileFileURL(for: profileID)
        guard FileManager.default.fileExists(atPath: fileURL.path) else {
            loadedProfiles[profileID] = [:]
            loadedKeyFingerprints[profileID] = fingerprint
            loadedKeys[profileID] = key
            return
        }

        do {
            let ciphertext = try Data(contentsOf: fileURL)
            let sealedBox = try AES.GCM.SealedBox(combined: ciphertext)
            let plaintext = try AES.GCM.open(sealedBox, using: key)
            let payload = try decoder.decode(DiskPayload.self, from: plaintext)

            guard payload.profileID == profileID else {
                AppLogger.shared.warn("VaultIndex", "Profile ID mismatch while loading vault index \(profileID.uuidString)")
                loadedProfiles[profileID] = [:]
                loadedKeyFingerprints[profileID] = fingerprint
                loadedKeys[profileID] = key
                return
            }

            var map: [String: VaultIndexEntry] = [:]
            map.reserveCapacity(payload.entries.count)
            for entry in payload.entries {
                let normalizedParent = PathUtils.normalizePath(entry.parent)
                let fullPath = PathUtils.join(directory: normalizedParent, name: entry.name)
                map[fullPath] = entry
            }

            loadedProfiles[profileID] = map
            loadedKeyFingerprints[profileID] = fingerprint
            loadedKeys[profileID] = key

            var meta = loadMetaIfNeeded()
            if meta.profiles[profileID.uuidString] == nil {
                meta.profiles[profileID.uuidString] = ProfileMeta(
                    entryCount: map.count,
                    lastUpdated: payload.updatedAt
                )
                metaCache = meta
            }
        } catch {
            // Credential rotation or corrupt index file: start fresh rather than serving stale entries.
            AppLogger.shared.warn("VaultIndex", "Unable to decrypt vault index for profile \(profileID.uuidString); re-initializing in memory")
            loadedProfiles[profileID] = [:]
            loadedKeyFingerprints[profileID] = fingerprint
            loadedKeys[profileID] = key
        }
    }

    private func scheduleDebouncedFlush(for profileID: UUID) {
        let token = (flushTokens[profileID] ?? 0) &+ 1
        flushTokens[profileID] = token
        flushTasks[profileID]?.cancel()
        flushTasks[profileID] = Task { [weak self] in
            do {
                try await Task.sleep(nanoseconds: Self.debounceNanoseconds)
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            await self?.flushProfileIfCurrent(profileID: profileID, token: token)
        }
    }

    private func flushProfileIfCurrent(profileID: UUID, token: UInt64) {
        guard flushTokens[profileID] == token else { return }
        flushTasks.removeValue(forKey: profileID)
        flushProfileToDisk(profileID: profileID)
    }

    private func flushProfileToDisk(profileID: UUID) {
        guard dirtyProfiles.contains(profileID),
              let entriesMap = loadedProfiles[profileID],
              let key = loadedKeys[profileID] else {
            return
        }
        guard ensureStorageDirectory() else { return }

        let now = Date()
        let payload = DiskPayload(
            version: Self.payloadVersion,
            profileID: profileID,
            updatedAt: now,
            entries: Array(entriesMap.values)
        )

        do {
            let encodedJSON = try encoder.encode(payload)
            let sealedBox = try AES.GCM.seal(encodedJSON, using: key)
            guard let combined = sealedBox.combined else {
                AppLogger.shared.error("VaultIndex", "AES-GCM combined output unexpectedly nil for profile \(profileID.uuidString)")
                return
            }

            var targetURL = profileFileURL(for: profileID)
            try combined.write(
                to: targetURL,
                options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
            )
            var resourceValues = URLResourceValues()
            resourceValues.isExcludedFromBackup = true
            try? targetURL.setResourceValues(resourceValues)

            dirtyProfiles.remove(profileID)

            var meta = loadMetaIfNeeded()
            meta.profiles[profileID.uuidString] = ProfileMeta(
                entryCount: entriesMap.count,
                lastUpdated: now
            )
            metaCache = meta
            saveMetaToDisk(meta)
        } catch {
            AppLogger.shared.error("VaultIndex", "Failed to persist encrypted index for profile \(profileID.uuidString): \(error.localizedDescription)")
        }
    }

    private func loadMetaIfNeeded() -> MetaFile {
        if let cached = metaCache {
            return cached
        }
        let url = metaFileURL()
        if FileManager.default.fileExists(atPath: url.path),
           let data = try? Data(contentsOf: url),
           let decoded = try? decoder.decode(MetaFile.self, from: data) {
            metaCache = decoded
            return decoded
        }
        let empty = MetaFile(profiles: [:])
        metaCache = empty
        return empty
    }

    private func saveMetaToDisk(_ meta: MetaFile) {
        guard ensureStorageDirectory() else { return }
        do {
            let data = try encoder.encode(meta)
            var url = metaFileURL()
            try data.write(
                to: url,
                options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
            )
            var resourceValues = URLResourceValues()
            resourceValues.isExcludedFromBackup = true
            try? url.setResourceValues(resourceValues)
        } catch {
            AppLogger.shared.warn("VaultIndex", "Failed to persist vault index metadata: \(error.localizedDescription)")
        }
    }
}
