package com.openlist.android.core.crypt

import com.openlist.android.core.model.BrowserFilter
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.SearchResultNode
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

/**
 * Disk usage and indexed-entry telemetry for [EncryptedVaultIndex].
 */
data class VaultIndexTelemetry(
    val entryCount: Int,
    val diskBytes: Long,
    val profileCount: Int = 0,
    val lastUpdatedMs: Long? = null,
)

/**
 * Pure Kotlin/JVM encrypted at-rest filename search index for Rclone Crypt vaults.
 *
 * - Per-profile key derived with HKDF-SHA256 matching OpenList iOS v1.9.3.
 * - `.vidx` wire format: `[12B random IV] || [AES-256-GCM ciphertext + 16B tag]` (no AAD).
 * - Plaintext `meta.json` stores only per-profile `entryCount` and `lastUpdatedMs` (zero filenames).
 * - [lockMemoryCache] flushes dirty indices and scrubs all decrypted entries and raw keys from RAM.
 */
class EncryptedVaultIndex(
    private val storageDir: File,
    private val enabledProvider: () -> Boolean = { true },
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    @Serializable
    private data class VaultIndexEntry(
        val serverId: String,
        val profileId: String,
        val parent: String,
        val name: String,
        val size: Long,
        val isDir: Boolean,
        val type: Int,
        val modifiedEpochMs: Long,
        val indexedAtMs: Long,
    )

    @Serializable
    private data class DiskPayload(
        val version: Int,
        val profileId: String,
        val updatedAtMs: Long,
        val entries: List<VaultIndexEntry>,
    )

    @Serializable
    private data class ProfileMeta(
        val entryCount: Int,
        val lastUpdatedMs: Long,
    )

    @Serializable
    private data class MetaFile(
        val profiles: MutableMap<String, ProfileMeta> = LinkedHashMap(),
    )

    private data class RankedMatch(
        val rank: Int,
        val fullPath: String,
        val entry: VaultIndexEntry,
    )

    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val loadedProfiles = HashMap<String, MutableMap<String, VaultIndexEntry>>()
    private val loadedKeyFingerprints = HashMap<String, String>()
    private val loadedKeys = HashMap<String, ByteArray>()
    private val dirtyProfiles = HashSet<String>()
    private val flushFutures = HashMap<String, ScheduledFuture<*>>()
    private val flushTokens = HashMap<String, Long>()
    private var metaCache: MetaFile? = null

    private val flushExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "OpenListVaultIndexFlush").apply { isDaemon = true }
    }

    /**
     * Replaces indexed entries whose `parent == PathUtils.normalizePath(directoryPath)` for
     * [profileId], enforces the 50,000-entry per-profile cap, and schedules a 1.5s debounced flush.
     */
    fun indexDirectory(
        serverId: String,
        profileId: String,
        password: String,
        salt: String,
        directoryPath: String,
        objects: List<OpenListObject>,
    ) = synchronized(lock) {
        if (!enabledProvider()) return@synchronized
        val canonicalProfileId = canonicalProfileId(profileId)
        val (key, fingerprint) = deriveKeyAndFingerprint(canonicalProfileId, password, salt)
        ensureProfileLoadedLocked(canonicalProfileId, key, fingerprint)

        val normalizedDir = PathUtils.normalizePath(directoryPath)
        val entries = loadedProfiles.getOrPut(canonicalProfileId) { LinkedHashMap() }

        val staleKeys = entries.entries
            .filter { it.value.parent == normalizedDir }
            .map { it.key }
        for (staleKey in staleKeys) {
            entries.remove(staleKey)
        }

        val now = System.currentTimeMillis()
        for (obj in objects) {
            if (obj.name.isEmpty()) continue
            val fullPath = PathUtils.join(normalizedDir, obj.name)
            entries[fullPath] = VaultIndexEntry(
                serverId = serverId,
                profileId = canonicalProfileId,
                parent = normalizedDir,
                name = obj.name,
                size = obj.size,
                isDir = obj.isDir,
                type = obj.type,
                modifiedEpochMs = obj.modifiedEpochMs,
                indexedAtMs = now,
            )
        }

        if (entries.size > MAX_ENTRIES_PER_PROFILE) {
            val overflow = entries.size - MAX_ENTRIES_PER_PROFILE
            val oldestKeys = entries.entries
                .sortedWith(
                    compareBy<Map.Entry<String, VaultIndexEntry>> { it.value.indexedAtMs }
                        .thenBy { it.key }
                )
                .take(overflow)
                .map { it.key }
            for (k in oldestKeys) {
                entries.remove(k)
            }
        }

        dirtyProfiles.add(canonicalProfileId)

        val meta = loadMetaIfNeededLocked()
        meta.profiles[canonicalProfileId] = ProfileMeta(
            entryCount = entries.size,
            lastUpdatedMs = now,
        )
        metaCache = meta

        scheduleDebouncedFlushLocked(canonicalProfileId)
    }

    /**
     * Multi-token lowercase AND search across enabled profiles belonging to [serverId].
     *
     * Exact 5-tier ranking:
     * - `0`: exact lowercase filename match
     * - `1`: filename starts with query
     * - `2`: filename contains full query substring
     * - `3`: filename contains all whitespace-separated tokens
     * - `4`: full path contains all tokens
     *
     * Sorted by `(rank ASC, modifiedEpochMs DESC, fullPath ASC)`.
     */
    fun search(
        serverId: String,
        profilesWithSecrets: List<Triple<CryptProfile, String, String>>,
        query: String,
        subtreePrefix: String? = null,
        filter: BrowserFilter = BrowserFilter.ALL,
        limit: Int = 200,
    ): List<SearchResultNode> = synchronized(lock) {
        if (limit <= 0) return@synchronized emptyList()

        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return@synchronized emptyList()
        val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
        val tokens = lowerQuery.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return@synchronized emptyList()

        val normalizedSubtree: String? = subtreePrefix?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            val normalized = PathUtils.normalizePath(raw)
            if (normalized == "/") null else normalized
        }
        val subtreeSlashPrefix = normalizedSubtree?.let { "$it/" }

        val matches = ArrayList<RankedMatch>(minOf(limit, 256))

        for ((profile, password, salt) in profilesWithSecrets) {
            if (!profile.isEnabled || profile.serverId != serverId) continue
            val canonicalProfileId = canonicalProfileId(profile.id)
            val (key, fingerprint) = deriveKeyAndFingerprint(canonicalProfileId, password, salt)
            ensureProfileLoadedLocked(canonicalProfileId, key, fingerprint)

            val entries = loadedProfiles[canonicalProfileId]
            if (entries.isNullOrEmpty()) continue

            for ((fullPath, entry) in entries) {
                if (entry.serverId != serverId) continue

                if (normalizedSubtree != null && subtreeSlashPrefix != null) {
                    val inSubtree = entry.parent == normalizedSubtree ||
                        entry.parent.startsWith(subtreeSlashPrefix) ||
                        fullPath == normalizedSubtree ||
                        fullPath.startsWith(subtreeSlashPrefix)
                    if (!inSubtree) continue
                }

                val lowerName = entry.name.lowercase(Locale.ROOT)
                val rank: Int = if (containsAllTokens(lowerName, tokens)) {
                    when {
                        lowerName == lowerQuery -> 0
                        lowerName.startsWith(lowerQuery) -> 1
                        lowerName.contains(lowerQuery) -> 2
                        else -> 3
                    }
                } else {
                    val lowerPath = fullPath.lowercase(Locale.ROOT)
                    if (!containsAllTokens(lowerPath, tokens)) continue
                    4
                }

                if (!matchesFilter(entry, filter)) continue
                matches.add(RankedMatch(rank = rank, fullPath = fullPath, entry = entry))
            }
        }

        if (matches.isEmpty()) return@synchronized emptyList()

        matches.sortWith(
            compareBy<RankedMatch> { it.rank }
                .thenByDescending { it.entry.modifiedEpochMs }
                .thenBy { it.fullPath }
        )

        val results = ArrayList<SearchResultNode>(minOf(limit, matches.size))
        val seenIds = HashSet<String>(minOf(limit, matches.size))
        for (match in matches) {
            val node = SearchResultNode(
                parent = match.entry.parent,
                name = match.entry.name,
                isDir = match.entry.isDir,
                size = match.entry.size,
                type = match.entry.type,
                isFromVaultIndex = true,
            )
            if (seenIds.add(node.id)) {
                results.add(node)
                if (results.size >= limit) break
            }
        }

        results
    }

    /**
     * Cancels pending debounce timers and immediately encrypts and flushes all dirty profiles to disk.
     */
    fun flushNow() = synchronized(lock) {
        cancelAllFlushFuturesLocked()
        val pending = dirtyProfiles.toList()
        for (profileId in pending) {
            flushProfileToDiskLocked(profileId)
        }
    }

    /**
     * Cancels pending debounce timers, flushes all dirty profiles as encrypted `.vidx` files,
     * and immediately wipes all decrypted entries and raw key bytes from RAM.
     */
    fun lockMemoryCache() = synchronized(lock) {
        cancelAllFlushFuturesLocked()
        val pending = dirtyProfiles.toList()
        for (profileId in pending) {
            flushProfileToDiskLocked(profileId)
        }
        dirtyProfiles.clear()

        for (keyBytes in loadedKeys.values) {
            keyBytes.fill(0)
        }
        loadedKeys.clear()
        loadedKeyFingerprints.clear()
        loadedProfiles.clear()

        AppLogger.i("VaultIndex", "Scrubbed decrypted vault index cache from memory")
    }

    /**
     * Removes all in-memory and on-disk index data for [profileId].
     */
    fun clearProfile(profileId: String) = synchronized(lock) {
        val canonicalProfileId = canonicalProfileId(profileId)
        flushFutures.remove(canonicalProfileId)?.cancel(false)
        flushTokens[canonicalProfileId] = (flushTokens[canonicalProfileId] ?: 0L) + 1L
        dirtyProfiles.remove(canonicalProfileId)
        loadedProfiles.remove(canonicalProfileId)
        loadedKeyFingerprints.remove(canonicalProfileId)
        loadedKeys.remove(canonicalProfileId)?.fill(0)

        val file = profileFile(canonicalProfileId)
        if (file.exists()) {
            file.delete()
        }

        val meta = loadMetaIfNeededLocked()
        if (meta.profiles.remove(canonicalProfileId) != null) {
            metaCache = meta
            saveMetaToDiskLocked(meta)
        }
    }

    /**
     * Removes all in-memory and on-disk index files across all profiles.
     */
    fun clearAll() = synchronized(lock) {
        cancelAllFlushFuturesLocked()
        dirtyProfiles.clear()
        loadedProfiles.clear()
        loadedKeyFingerprints.clear()
        for (keyBytes in loadedKeys.values) {
            keyBytes.fill(0)
        }
        loadedKeys.clear()
        metaCache = MetaFile()

        if (storageDir.exists()) {
            storageDir.listFiles()?.forEach { child ->
                if (child.isFile) child.delete()
            }
        }
    }

    /**
     * Returns aggregate entry count and disk usage without decrypting locked `.vidx` files.
     */
    fun telemetry(): VaultIndexTelemetry = synchronized(lock) {
        val meta = loadMetaIfNeededLocked()
        var diskBytes = 0L
        val diskProfileModMs = HashMap<String, Long>()

        if (storageDir.exists()) {
            val items = storageDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }
                .orEmpty()
            for (item in items) {
                diskBytes += maxOf(0L, item.length())
                if (item.name.endsWith(".$FILE_EXTENSION")) {
                    val stem = item.name.dropLast(FILE_EXTENSION.length + 1)
                    diskProfileModMs[stem] = item.lastModified()
                }
            }
        }

        val allProfileIds = LinkedHashSet<String>()
        allProfileIds.addAll(diskProfileModMs.keys)
        for ((pid, map) in loadedProfiles) {
            if (map.isNotEmpty()) allProfileIds.add(pid)
        }

        var totalEntries = 0
        var latestUpdate: Long? = null

        for (pid in allProfileIds) {
            val loaded = loadedProfiles[pid]
            val profileMeta = meta.profiles[pid]
            if (loaded != null) {
                totalEntries += loaded.size
                val candidate = profileMeta?.lastUpdatedMs
                    ?: loaded.values.maxOfOrNull { it.indexedAtMs }
                    ?: diskProfileModMs[pid]
                if (candidate != null && candidate > 0L) {
                    latestUpdate = maxOfNullable(latestUpdate, candidate)
                }
            } else if (profileMeta != null) {
                totalEntries += profileMeta.entryCount
                if (profileMeta.lastUpdatedMs > 0L) {
                    latestUpdate = maxOfNullable(latestUpdate, profileMeta.lastUpdatedMs)
                }
            } else {
                val modMs = diskProfileModMs[pid]
                if (modMs != null && modMs > 0L) {
                    latestUpdate = maxOfNullable(latestUpdate, modMs)
                }
            }
        }

        VaultIndexTelemetry(
            entryCount = totalEntries,
            diskBytes = diskBytes,
            profileCount = allProfileIds.size,
            lastUpdatedMs = latestUpdate,
        )
    }

    private fun ensureProfileLoadedLocked(
        profileId: String,
        key: ByteArray,
        fingerprint: String,
    ) {
        if (loadedProfiles.containsKey(profileId) && loadedKeyFingerprints[profileId] == fingerprint) {
            replaceKeyLocked(profileId, key)
            return
        }

        val existingFp = loadedKeyFingerprints[profileId]
        if (existingFp != null && existingFp != fingerprint) {
            flushFutures.remove(profileId)?.cancel(false)
            flushTokens[profileId] = (flushTokens[profileId] ?: 0L) + 1L
            dirtyProfiles.remove(profileId)
        }

        val file = profileFile(profileId)
        if (!file.exists()) {
            loadedProfiles[profileId] = LinkedHashMap()
            loadedKeyFingerprints[profileId] = fingerprint
            replaceKeyLocked(profileId, key)
            return
        }

        try {
            val combined = file.readBytes()
            val plaintext = decryptAesGcmCombined(combined, key)
            val payload = json.decodeFromString<DiskPayload>(String(plaintext, Charsets.UTF_8))

            if (!payload.profileId.equals(profileId, ignoreCase = true)) {
                AppLogger.w("VaultIndex", "Profile ID mismatch while loading vault index $profileId")
                loadedProfiles[profileId] = LinkedHashMap()
                loadedKeyFingerprints[profileId] = fingerprint
                replaceKeyLocked(profileId, key)
                return
            }

            val map = LinkedHashMap<String, VaultIndexEntry>(payload.entries.size)
            for (entry in payload.entries) {
                val normalizedParent = PathUtils.normalizePath(entry.parent)
                val fullPath = PathUtils.join(normalizedParent, entry.name)
                map[fullPath] = entry
            }

            loadedProfiles[profileId] = map
            loadedKeyFingerprints[profileId] = fingerprint
            replaceKeyLocked(profileId, key)

            val meta = loadMetaIfNeededLocked()
            if (!meta.profiles.containsKey(profileId)) {
                meta.profiles[profileId] = ProfileMeta(
                    entryCount = map.size,
                    lastUpdatedMs = payload.updatedAtMs,
                )
                metaCache = meta
            }
        } catch (_: Exception) {
            AppLogger.w(
                "VaultIndex",
                "Unable to decrypt vault index for profile $profileId; re-initializing in memory"
            )
            loadedProfiles[profileId] = LinkedHashMap()
            loadedKeyFingerprints[profileId] = fingerprint
            replaceKeyLocked(profileId, key)
        }
    }

    private fun replaceKeyLocked(profileId: String, newKey: ByteArray) {
        val oldKey = loadedKeys.put(profileId, newKey)
        if (oldKey != null && oldKey !== newKey) {
            oldKey.fill(0)
        }
    }

    private fun scheduleDebouncedFlushLocked(profileId: String) {
        val token = (flushTokens[profileId] ?: 0L) + 1L
        flushTokens[profileId] = token
        flushFutures.remove(profileId)?.cancel(false)

        val delay = maxOf(0L, debounceMs)
        flushFutures[profileId] = flushExecutor.schedule(
            { flushProfileIfCurrent(profileId, token) },
            delay,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun flushProfileIfCurrent(profileId: String, token: Long) = synchronized(lock) {
        if (flushTokens[profileId] != token) return@synchronized
        flushFutures.remove(profileId)
        flushProfileToDiskLocked(profileId)
    }

    private fun cancelAllFlushFuturesLocked() {
        for ((profileId, future) in flushFutures) {
            future.cancel(false)
            flushTokens[profileId] = (flushTokens[profileId] ?: 0L) + 1L
        }
        flushFutures.clear()
    }

    private fun flushProfileToDiskLocked(profileId: String) {
        if (!dirtyProfiles.contains(profileId)) return
        val entriesMap = loadedProfiles[profileId] ?: return
        val key = loadedKeys[profileId] ?: return
        if (!ensureStorageDirectoryLocked()) return

        val now = System.currentTimeMillis()
        val payload = DiskPayload(
            version = PAYLOAD_VERSION,
            profileId = profileId,
            updatedAtMs = now,
            entries = entriesMap.values.toList(),
        )

        val target = profileFile(profileId)
        val tmp = File(storageDir, ".${profileId}.${UUID.randomUUID()}.vidx.tmp")
        try {
            val plaintextBytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
            val combined = try {
                encryptAesGcmCombined(plaintextBytes, key)
            } finally {
                plaintextBytes.fill(0)
            }
            tmp.writeBytes(combined)
            moveOrCopyReplace(tmp, target)
            dirtyProfiles.remove(profileId)

            val meta = loadMetaIfNeededLocked()
            meta.profiles[profileId] = ProfileMeta(
                entryCount = entriesMap.size,
                lastUpdatedMs = now,
            )
            metaCache = meta
            saveMetaToDiskLocked(meta)
        } catch (ex: Exception) {
            AppLogger.e(
                "VaultIndex",
                "Failed to persist encrypted index for profile $profileId: ${ex.message}"
            )
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun encryptAesGcmCombined(plaintext: ByteArray, key: ByteArray): ByteArray {
        val iv = ByteArray(GCM_IV_SIZE)
        secureRandom.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        val ctWithTag = cipher.doFinal(plaintext)
        val out = ByteArray(GCM_IV_SIZE + ctWithTag.size)
        System.arraycopy(iv, 0, out, 0, GCM_IV_SIZE)
        System.arraycopy(ctWithTag, 0, out, GCM_IV_SIZE, ctWithTag.size)
        return out
    }

    private fun decryptAesGcmCombined(combined: ByteArray, key: ByteArray): ByteArray {
        require(combined.size >= GCM_IV_SIZE + GCM_TAG_BYTES) {
            "Corrupt AES-GCM ciphertext: too short"
        }
        val iv = combined.copyOfRange(0, GCM_IV_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        return cipher.doFinal(combined, GCM_IV_SIZE, combined.size - GCM_IV_SIZE)
    }

    private fun loadMetaIfNeededLocked(): MetaFile {
        metaCache?.let { return it }
        val file = metaFile()
        if (file.exists()) {
            val decoded = runCatching {
                json.decodeFromString<MetaFile>(file.readText(Charsets.UTF_8))
            }.getOrNull()
            if (decoded != null) {
                metaCache = decoded
                return decoded
            }
        }
        val empty = MetaFile()
        metaCache = empty
        return empty
    }

    private fun saveMetaToDiskLocked(meta: MetaFile) {
        if (!ensureStorageDirectoryLocked()) return
        val target = metaFile()
        val tmp = File(storageDir, ".meta.${UUID.randomUUID()}.tmp")
        try {
            tmp.writeText(json.encodeToString(meta), Charsets.UTF_8)
            moveOrCopyReplace(tmp, target)
        } catch (ex: Exception) {
            AppLogger.w("VaultIndex", "Failed to persist vault index metadata: ${ex.message}")
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun ensureStorageDirectoryLocked(): Boolean {
        if (storageDir.exists()) return storageDir.isDirectory
        val created = storageDir.mkdirs()
        if (!created && !storageDir.exists()) {
            AppLogger.e("VaultIndex", "Failed to create vault index directory")
            return false
        }
        return true
    }

    private fun profileFile(canonicalProfileId: String): File {
        val safeStem = canonicalProfileId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(storageDir, "$safeStem.$FILE_EXTENSION")
    }

    private fun metaFile(): File = File(storageDir, META_FILE_NAME)

    private fun moveOrCopyReplace(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            Files.copy(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            source.delete()
        }
    }

    private fun maxOfNullable(a: Long?, b: Long): Long = if (a == null || b > a) b else a

    private fun matchesFilter(entry: VaultIndexEntry, filter: BrowserFilter): Boolean {
        if (filter == BrowserFilter.ALL) return true
        val obj = OpenListObject(
            name = entry.name,
            size = entry.size,
            isDir = entry.isDir,
            type = entry.type,
        )
        return when (filter) {
            BrowserFilter.ALL -> true
            BrowserFilter.VIDEO -> obj.isVideo
            BrowserFilter.IMAGE -> obj.isImage
            BrowserFilter.AUDIO -> obj.isAudio
            BrowserFilter.DOCUMENT -> obj.isDocumentLike
            BrowserFilter.ARCHIVE -> obj.isArchive
            BrowserFilter.FOLDER -> obj.isFolder
        }
    }

    companion object {
        const val KEY_DOMAIN_SEPARATOR: String = "openlist.vault.index.v1"
        const val FINGERPRINT_DOMAIN_SEPARATOR: String = "openlist.vault.index.fp.v1"
        const val PAYLOAD_VERSION: Int = 1
        const val MAX_ENTRIES_PER_PROFILE: Int = 50_000
        const val DEFAULT_DEBOUNCE_MS: Long = 1_500L

        private const val FILE_EXTENSION: String = "vidx"
        private const val META_FILE_NAME: String = "meta.json"
        private const val GCM_IV_SIZE: Int = 12
        private const val GCM_TAG_BYTES: Int = 16
        private const val GCM_TAG_BITS: Int = 128
        private val WHITESPACE_REGEX = Regex("\\s+")

        /**
         * Derives the 32-byte AES-256-GCM key and its 64-char hex SHA-256 fingerprint using
         * HKDF-SHA256 matching OpenList iOS v1.9.3:
         * - `IKM = lenPrefixed(revealedPW) || lenPrefixed(revealedSalt)`
         * - `salt = lenPrefixed(profileId.uppercase()) || lenPrefixed(revealedSalt)`
         * - `info = "openlist.vault.index.v1"`
         * - `fingerprint = sha256Hex("openlist.vault.index.fp.v1" || key)`
         */
        fun deriveKeyAndFingerprint(
            profileId: String,
            password: String,
            salt: String,
        ): Pair<ByteArray, String> {
            val revealedPw = RcloneCryptEngine.revealIfNeeded(password)
            val revealedSalt = RcloneCryptEngine.revealIfNeeded(salt)

            val ikmStream = ByteArrayOutputStream()
            appendLengthPrefixed(ikmStream, revealedPw)
            appendLengthPrefixed(ikmStream, revealedSalt)
            val ikmBytes = ikmStream.toByteArray()

            val saltStream = ByteArrayOutputStream()
            appendLengthPrefixed(saltStream, canonicalProfileId(profileId))
            appendLengthPrefixed(saltStream, revealedSalt)
            val saltBytes = saltStream.toByteArray()

            val infoBytes = KEY_DOMAIN_SEPARATOR.toByteArray(Charsets.UTF_8)
            val key = ByteArray(32)
            try {
                val hkdf = HKDFBytesGenerator(SHA256Digest())
                hkdf.init(HKDFParameters(ikmBytes, saltBytes, infoBytes))
                hkdf.generateBytes(key, 0, 32)
            } finally {
                ikmBytes.fill(0)
                saltBytes.fill(0)
            }

            val fpDigest = MessageDigest.getInstance("SHA-256")
            fpDigest.update(FINGERPRINT_DOMAIN_SEPARATOR.toByteArray(Charsets.UTF_8))
            fpDigest.update(key)
            val fingerprint = bytesToLowerHex(fpDigest.digest())
            return key to fingerprint
        }

        private fun canonicalProfileId(profileId: String): String =
            profileId.trim().uppercase(Locale.ROOT)

        private fun appendLengthPrefixed(out: ByteArrayOutputStream, value: String) {
            val utf8 = value.toByteArray(Charsets.UTF_8)
            val len = utf8.size.toLong()
            for (i in 0 until 8) {
                out.write(((len ushr (i * 8)) and 0xFFL).toInt())
            }
            if (utf8.isNotEmpty()) {
                out.write(utf8)
            }
        }

        private fun containsAllTokens(text: String, tokens: List<String>): Boolean {
            for (token in tokens) {
                if (!text.contains(token)) return false
            }
            return true
        }

        private fun bytesToLowerHex(bytes: ByteArray): String {
            val chars = CharArray(bytes.size * 2)
            val hex = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }
    }
}
