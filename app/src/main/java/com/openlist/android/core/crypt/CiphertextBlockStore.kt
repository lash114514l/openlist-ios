package com.openlist.android.core.crypt

import android.system.Os
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * On-disk metadata persisted alongside each `<fileKey>.ct` ciphertext block cache file.
 */
@Serializable
data class CachedCiphertextMeta(
    val fileKey: String,
    val header32Base64: String,
    val encryptedSize: Long,
    val plaintextSize: Long,
    val totalBlocks: Long,
    val isPinned: Boolean = false,
    val lastAccessedMs: Long = System.currentTimeMillis(),
    val bitmask: BlockBitmask,
) {
    val isComplete: Boolean
        get() = bitmask.isComplete()

    val presentBlockCount: Long
        get() = bitmask.presentCount()

    val completionFraction: Double
        get() = bitmask.completionFraction()

    val header32Bytes: ByteArray
        get() = try {
            Base64.getDecoder().decode(header32Base64)
        } catch (_: IllegalArgumentException) {
            ByteArray(0)
        }
}

/**
 * Disk usage and entry count snapshot for [CiphertextBlockStore].
 */
data class StoreTelemetry(
    val ephemeralBytes: Long,
    val pinnedBytes: Long,
    val ephemeralFileCount: Int,
    val pinnedFileCount: Int,
)

/**
 * Persistent thread-safe block-level Rclone Crypt ciphertext store supporting sparse ephemeral
 * caching and zero-re-download promotion to pinned offline storage.
 */
class CiphertextBlockStore(
    private val ephemeralDir: File,
    private val pinnedDir: File,
    private val userCapBytesProvider: () -> Long = { DEFAULT_CACHE_CAP_BYTES },
    private val availableDiskBytesProvider: () -> Long = { Long.MAX_VALUE },
    private val recommendedCapBytesProvider: () -> Long = { DEFAULT_RECOMMENDED_CAP_BYTES },
) {
    private val lock = Any()
    private val metaCache = HashMap<String, CachedCiphertextMeta>()
    private val lastPersistedAccessMs = HashMap<String, Long>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        ensureDirectory(ephemeralDir)
        ensureDirectory(pinnedDir)
    }

    /**
     * Loads metadata for [fileKey], preferring pinned storage over ephemeral storage.
     */
    fun loadMeta(fileKey: String): CachedCiphertextMeta? = synchronized(lock) {
        if (!isValidFileKey(fileKey)) return@synchronized null

        metaCache[fileKey]?.let { cached ->
            val metaFile = metaFile(fileKey, pinned = cached.isPinned)
            val ctFile = ctFile(fileKey, pinned = cached.isPinned)
            val ctRequired = cached.bitmask.presentCount() > 0L || cached.encryptedSize > 0L
            if (metaFile.exists() && (!ctRequired || ctFile.exists())) {
                return@synchronized cached
            }
            metaCache.remove(fileKey)
            lastPersistedAccessMs.remove(fileKey)
        }

        loadMetaFromDiskLocked(fileKey, pinned = true)?.let { return@synchronized it }
        loadMetaFromDiskLocked(fileKey, pinned = false)?.let { return@synchronized it }
        null
    }

    /**
     * Saves or validates the 32-byte Rclone Crypt header for [fileKey].
     * Any change to [header32], [encryptedSize], or [plaintextSize] resets the `.ct` file and
     * bitmask while preserving [CachedCiphertextMeta.isPinned].
     */
    fun saveHeader(
        fileKey: String,
        header32: ByteArray,
        encryptedSize: Long,
        plaintextSize: Long,
    ): CachedCiphertextMeta = synchronized(lock) {
        require(isValidFileKey(fileKey)) { "Invalid fileKey" }
        require(header32.size == RcloneCryptCore.FILE_HEADER_SIZE) {
            "header32 must be exactly ${RcloneCryptCore.FILE_HEADER_SIZE} bytes"
        }
        require(encryptedSize >= RcloneCryptCore.FILE_HEADER_SIZE) {
            "encryptedSize must be >= ${RcloneCryptCore.FILE_HEADER_SIZE}"
        }
        require(plaintextSize >= 0L) { "plaintextSize must be non-negative" }

        val totalBlocks = computeTotalBlocks(encryptedSize)
        val headerBase64 = Base64.getEncoder().encodeToString(header32)
        val now = System.currentTimeMillis()
        val existing = loadMetaLocked(fileKey)

        var needsResetCt = false
        val meta: CachedCiphertextMeta = if (existing != null) {
            if (existing.header32Base64 == headerBase64 &&
                existing.encryptedSize == encryptedSize &&
                existing.plaintextSize == plaintextSize &&
                existing.totalBlocks == totalBlocks
            ) {
                existing.copy(lastAccessedMs = now)
            } else {
                needsResetCt = true
                CachedCiphertextMeta(
                    fileKey = fileKey,
                    header32Base64 = headerBase64,
                    encryptedSize = encryptedSize,
                    plaintextSize = plaintextSize,
                    totalBlocks = totalBlocks,
                    isPinned = existing.isPinned,
                    lastAccessedMs = now,
                    bitmask = BlockBitmask.empty(totalBlocks),
                )
            }
        } else {
            CachedCiphertextMeta(
                fileKey = fileKey,
                header32Base64 = headerBase64,
                encryptedSize = encryptedSize,
                plaintextSize = plaintextSize,
                totalBlocks = totalBlocks,
                isPinned = false,
                lastAccessedMs = now,
                bitmask = BlockBitmask.empty(totalBlocks),
            )
        }

        ensureDirectory(directory(pinned = meta.isPinned))
        val targetCt = ctFile(fileKey, pinned = meta.isPinned)
        if (needsResetCt && targetCt.exists()) {
            targetCt.delete()
        }

        try {
            RandomAccessFile(targetCt, "rw").use { raf ->
                if (needsResetCt || raf.length() < RcloneCryptCore.FILE_HEADER_SIZE.toLong()) {
                    raf.seek(0L)
                    raf.write(header32)
                }
            }
        } catch (ex: Exception) {
            AppLogger.w(
                "CryptStore",
                "saveHeader I/O failed for ${fileKey.take(12)}: ${ex.message}"
            )
            return@synchronized meta
        }

        persistMetaLocked(meta)
        meta
    }

    /**
     * Writes a contiguous sequence of ciphertext blocks starting at [startBlock] at exact offsets
     * `32L + blockIndex * 65552L`. Skips ephemeral writes when available disk headroom is below
     * 150 MiB.
     */
    fun writeCiphertextBlocks(
        fileKey: String,
        header32: ByteArray,
        encryptedSize: Long,
        plaintextSize: Long,
        startBlock: Long,
        blocks: List<ByteArray>,
    ) {
        if (startBlock < 0L) return
        val indexed = LinkedHashMap<Long, ByteArray>(blocks.size)
        for (i in blocks.indices) {
            indexed[startBlock + i.toLong()] = blocks[i]
        }
        writeCiphertextBlocks(
            fileKey = fileKey,
            header32 = header32,
            encryptedSize = encryptedSize,
            plaintextSize = plaintextSize,
            blocks = indexed,
        )
    }

    /**
     * Writes a sparse map of ciphertext blocks (`blockIndex -> blockBytes`) at exact offsets
     * `32L + blockIndex * 65552L`. Skips ephemeral writes when available disk headroom is below
     * 150 MiB.
     */
    fun writeCiphertextBlocks(
        fileKey: String,
        header32: ByteArray,
        encryptedSize: Long,
        plaintextSize: Long,
        blocks: Map<Long, ByteArray>,
    ) = synchronized(lock) {
        if (!isValidFileKey(fileKey) ||
            header32.size != RcloneCryptCore.FILE_HEADER_SIZE ||
            encryptedSize < RcloneCryptCore.FILE_HEADER_SIZE ||
            plaintextSize < 0L
        ) {
            return@synchronized
        }

        val totalBlocks = computeTotalBlocks(encryptedSize)
        val headerBase64 = Base64.getEncoder().encodeToString(header32)
        val now = System.currentTimeMillis()
        val existing = loadMetaLocked(fileKey)

        var needsResetCt = false
        var meta: CachedCiphertextMeta = if (existing != null) {
            if (existing.header32Base64 == headerBase64 &&
                existing.encryptedSize == encryptedSize &&
                existing.plaintextSize == plaintextSize &&
                existing.totalBlocks == totalBlocks
            ) {
                existing
            } else {
                needsResetCt = true
                CachedCiphertextMeta(
                    fileKey = fileKey,
                    header32Base64 = headerBase64,
                    encryptedSize = encryptedSize,
                    plaintextSize = plaintextSize,
                    totalBlocks = totalBlocks,
                    isPinned = existing.isPinned,
                    lastAccessedMs = now,
                    bitmask = BlockBitmask.empty(totalBlocks),
                )
            }
        } else {
            CachedCiphertextMeta(
                fileKey = fileKey,
                header32Base64 = headerBase64,
                encryptedSize = encryptedSize,
                plaintextSize = plaintextSize,
                totalBlocks = totalBlocks,
                isPinned = false,
                lastAccessedMs = now,
                bitmask = BlockBitmask.empty(totalBlocks),
            )
        }

        if (!meta.isPinned) {
            val available = availableDiskBytesProvider()
            // Negative values (e.g. ResourcePolicySnapshot.UNAVAILABLE_BYTES = -1L) indicate an
            // unavailable disk probe rather than low headroom; 0L is a valid full-disk reading and
            // must still block opportunistic ephemeral writes.
            if (available >= 0L && available < MIN_EPHEMERAL_DISK_HEADROOM_BYTES) {
                AppLogger.d(
                    "CryptStore",
                    "Skipping ephemeral write for ${fileKey.take(12)}: low disk headroom ($available B)"
                )
                return@synchronized
            }
        }

        data class ValidatedBlock(val blockIndex: Long, val offset: Long, val data: ByteArray)

        val validated = ArrayList<ValidatedBlock>(blocks.size)
        for (blockIndex in blocks.keys.sorted()) {
            if (blockIndex < 0L || blockIndex >= totalBlocks) continue
            val data = blocks[blockIndex] ?: continue
            val offset = blockOffset(blockIndex) ?: continue
            val expectedLen = expectedCiphertextBlockLength(blockIndex, encryptedSize) ?: continue
            if (data.size != expectedLen) {
                AppLogger.w(
                    "CryptStore",
                    "Ignoring mismatched block length file=${fileKey.take(12)} " +
                        "block=$blockIndex got=${data.size} expected=$expectedLen"
                )
                continue
            }
            validated.add(ValidatedBlock(blockIndex, offset, data))
        }

        ensureDirectory(directory(pinned = meta.isPinned))
        val targetCt = ctFile(fileKey, pinned = meta.isPinned)

        if (validated.isEmpty() && existing != null && !needsResetCt && targetCt.exists()) {
            return@synchronized
        }

        if (needsResetCt && targetCt.exists()) {
            targetCt.delete()
        }

        var wroteHeader = false
        var wroteAnyBlock = false
        val writtenIndices = ArrayList<Long>(validated.size)

        try {
            RandomAccessFile(targetCt, "rw").use { raf ->
                if (needsResetCt || raf.length() < RcloneCryptCore.FILE_HEADER_SIZE.toLong()) {
                    raf.seek(0L)
                    raf.write(header32)
                    wroteHeader = true
                }
                for (item in validated) {
                    raf.seek(item.offset)
                    raf.write(item.data)
                    writtenIndices.add(item.blockIndex)
                    wroteAnyBlock = true
                }
            }
        } catch (ex: Exception) {
            AppLogger.w(
                "CryptStore",
                "Batch write interrupted for ${fileKey.take(12)}: ${ex.message}"
            )
        }

        if (wroteHeader || wroteAnyBlock || needsResetCt || existing == null) {
            val updatedBitmask = if (writtenIndices.isNotEmpty()) {
                meta.bitmask.setAll(writtenIndices)
            } else {
                meta.bitmask
            }
            meta = meta.copy(
                bitmask = updatedBitmask,
                lastAccessedMs = now,
            )
            persistMetaLocked(meta)
        }
    }

    /**
     * Reads a single cached ciphertext block if marked present in the file's bitmask.
     * Throttles `lastAccessedMs` disk persistence to 30 seconds.
     */
    fun readCiphertextBlock(fileKey: String, blockIndex: Long): ByteArray? =
        readCiphertextBlocks(fileKey, listOf(blockIndex))[blockIndex]

    /**
     * Reads multiple cached ciphertext blocks in ascending offset order.
     */
    fun readCiphertextBlocks(fileKey: String, indices: Collection<Long>): Map<Long, ByteArray> =
        synchronized(lock) {
            if (indices.isEmpty() || !isValidFileKey(fileKey)) return@synchronized emptyMap()
            val meta = loadMetaLocked(fileKey) ?: return@synchronized emptyMap()

            data class ReadTarget(val blockIndex: Long, val offset: Long, val expectedLen: Int)

            val targets = ArrayList<ReadTarget>(indices.size)
            for (blockIndex in indices.distinct().sorted()) {
                if (!meta.bitmask.isSet(blockIndex)) continue
                val offset = blockOffset(blockIndex) ?: continue
                val expectedLen = expectedCiphertextBlockLength(blockIndex, meta.encryptedSize)
                    ?: continue
                targets.add(ReadTarget(blockIndex, offset, expectedLen))
            }
            if (targets.isEmpty()) return@synchronized emptyMap()

            val targetCt = ctFile(fileKey, pinned = meta.isPinned)
            if (!targetCt.exists()) {
                if (!meta.isPinned) {
                    metaCache.remove(fileKey)
                    lastPersistedAccessMs.remove(fileKey)
                }
                return@synchronized emptyMap()
            }

            val result = LinkedHashMap<Long, ByteArray>(targets.size)
            try {
                RandomAccessFile(targetCt, "r").use { raf ->
                    val fileLength = raf.length()
                    for (target in targets) {
                        if (target.offset + target.expectedLen.toLong() > fileLength) continue
                        val buf = ByteArray(target.expectedLen)
                        raf.seek(target.offset)
                        raf.readFully(buf)
                        result[target.blockIndex] = buf
                    }
                }
            } catch (ex: Exception) {
                AppLogger.w(
                    "CryptStore",
                    "Read failed file=${fileKey.take(12)}: ${ex.message}"
                )
            }

            if (result.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val updated = meta.copy(lastAccessedMs = now)
                metaCache[fileKey] = updated
                val lastPersisted = lastPersistedAccessMs[fileKey] ?: 0L
                if (now - lastPersisted >= ACCESS_PERSIST_THROTTLE_MS) {
                    persistMetaLocked(updated)
                }
            }

            result
        }

    /**
     * Returns contiguous missing block ranges for [fileKey] relative to [totalBlocks].
     */
    fun missingBlockRanges(fileKey: String, totalBlocks: Long): List<LongRange> =
        synchronized(lock) {
            if (totalBlocks <= 0L) return@synchronized emptyList()
            val meta = loadMetaLocked(fileKey)
            if (meta == null || meta.totalBlocks != totalBlocks) {
                return@synchronized listOf(0L..(totalBlocks - 1L))
            }
            val ct = ctFile(fileKey, pinned = meta.isPinned)
            if (!ct.exists()) {
                return@synchronized listOf(0L..(totalBlocks - 1L))
            }
            meta.bitmask.missingBlockRanges()
        }

    /**
     * Promotes an ephemeral cached file into pinned offline storage with atomic `.meta.json`
     * persistence and rollback on failure.
     */
    fun promoteToPinned(fileKey: String): Boolean = synchronized(lock) {
        if (!isValidFileKey(fileKey)) return@synchronized false
        ensureDirectory(pinnedDir)

        val pinnedCt = ctFile(fileKey, pinned = true)
        val ephCt = ctFile(fileKey, pinned = false)
        val ephMeta = metaFile(fileKey, pinned = false)

        loadMetaFromDiskLocked(fileKey, pinned = true)?.let { existingPinned ->
            if (!existingPinned.isPinned) {
                persistMetaLocked(existingPinned.copy(isPinned = true))
            } else {
                metaCache[fileKey] = existingPinned
            }
            if (ephCt.exists()) ephCt.delete()
            if (ephMeta.exists()) ephMeta.delete()
            return@synchronized true
        }

        val hasEphCt = ephCt.exists()
        val hasEphMeta = ephMeta.exists()
        if (!hasEphCt && !hasEphMeta) {
            metaCache.remove(fileKey)
            lastPersistedAccessMs.remove(fileKey)
            return@synchronized false
        }

        val ephemeralMeta = loadMetaFromDiskLocked(fileKey, pinned = false)
            ?: return@synchronized false

        if (hasEphCt) {
            try {
                moveOrCopyReplace(ephCt, pinnedCt)
            } catch (ex: Exception) {
                AppLogger.e(
                    "CryptStore",
                    "Failed to move .ct to pinned for ${fileKey.take(12)}: ${ex.message}"
                )
                return@synchronized false
            }
        }

        val promotedMeta = ephemeralMeta.copy(
            isPinned = true,
            lastAccessedMs = System.currentTimeMillis(),
        )
        val persisted = persistMetaLocked(promotedMeta)
        if (!persisted) {
            if (hasEphCt && pinnedCt.exists()) {
                runCatching { moveOrCopyReplace(pinnedCt, ephCt) }
            }
            return@synchronized false
        }

        if (ephMeta.exists()) ephMeta.delete()
        true
    }

    /**
     * Demotes a pinned file back into ephemeral storage.
     */
    fun unpin(fileKey: String) = synchronized(lock) {
        if (!isValidFileKey(fileKey)) return@synchronized
        val pinnedCt = ctFile(fileKey, pinned = true)
        val pinnedMeta = metaFile(fileKey, pinned = true)
        val hasPinnedCt = pinnedCt.exists()
        val hasPinnedMeta = pinnedMeta.exists()

        if (!hasPinnedCt && !hasPinnedMeta) {
            if (metaCache[fileKey]?.isPinned == true) {
                metaCache.remove(fileKey)
                lastPersistedAccessMs.remove(fileKey)
            }
            return@synchronized
        }

        ensureDirectory(ephemeralDir)
        val ephCt = ctFile(fileKey, pinned = false)
        val ephMeta = metaFile(fileKey, pinned = false)

        val meta = loadMetaFromDiskLocked(fileKey, pinned = true)
        if (meta != null) {
            var ctMoved = !hasPinnedCt
            if (hasPinnedCt) {
                try {
                    moveOrCopyReplace(pinnedCt, ephCt)
                    ctMoved = true
                } catch (ex: Exception) {
                    AppLogger.w(
                        "CryptStore",
                        "Failed to demote .ct on unpin for ${fileKey.take(12)}: ${ex.message}"
                    )
                    if (pinnedCt.exists()) pinnedCt.delete()
                }
            }
            if (ctMoved) {
                persistMetaLocked(
                    meta.copy(
                        isPinned = false,
                        lastAccessedMs = System.currentTimeMillis(),
                    )
                )
            } else {
                if (ephMeta.exists()) ephMeta.delete()
                metaCache.remove(fileKey)
                lastPersistedAccessMs.remove(fileKey)
            }
            if (pinnedMeta.exists()) pinnedMeta.delete()
        } else {
            if (pinnedCt.exists()) pinnedCt.delete()
            if (pinnedMeta.exists()) pinnedMeta.delete()
            metaCache.remove(fileKey)
            lastPersistedAccessMs.remove(fileKey)
        }
    }

    /**
     * Returns the `.ct` file for [fileKey] if and only if both `.ct` and `.meta.json` exist,
     * the bitmask is complete, and `ctFile.length() >= meta.encryptedSize`.
     */
    fun completeCiphertextFile(fileKey: String): File? = synchronized(lock) {
        if (!isValidFileKey(fileKey)) return@synchronized null

        for (pinned in listOf(true, false)) {
            val ct = ctFile(fileKey, pinned = pinned)
            val mf = metaFile(fileKey, pinned = pinned)
            if (!ct.exists() || !mf.exists()) continue

            val cached = metaCache[fileKey]
            val meta = if (cached != null && cached.isPinned == pinned) {
                cached
            } else {
                loadMetaFromDiskLocked(fileKey, pinned = pinned)
            } ?: continue

            if (!meta.isComplete) continue
            if (ct.length() >= meta.encryptedSize) {
                return@synchronized ct
            }
        }
        null
    }

    /**
     * Deletes both ephemeral and pinned artifacts for [fileKey].
     */
    fun purgeFile(fileKey: String) = synchronized(lock) {
        if (!isValidFileKey(fileKey)) return@synchronized
        for (pinned in listOf(false, true)) {
            val ct = ctFile(fileKey, pinned = pinned)
            val mf = metaFile(fileKey, pinned = pinned)
            if (ct.exists()) ct.delete()
            if (mf.exists()) mf.delete()
        }
        metaCache.remove(fileKey)
        lastPersistedAccessMs.remove(fileKey)
    }

    /**
     * Deletes all ephemeral cached files without affecting pinned files.
     */
    fun clearEphemeral() = synchronized(lock) {
        deleteDirectoryContents(ephemeralDir)
        ensureDirectory(ephemeralDir)
        val keysToRemove = metaCache.entries.filter { !it.value.isPinned }.map { it.key }
        for (key in keysToRemove) {
            metaCache.remove(key)
            lastPersistedAccessMs.remove(key)
        }
        AppLogger.i("CryptStore", "Cleared ephemeral ciphertext block cache")
    }

    /**
     * Deletes all pinned cached files without affecting ephemeral files.
     */
    fun clearAllPinned() = synchronized(lock) {
        deleteDirectoryContents(pinnedDir)
        ensureDirectory(pinnedDir)
        val keysToRemove = metaCache.entries.filter { it.value.isPinned }.map { it.key }
        for (key in keysToRemove) {
            metaCache.remove(key)
            lastPersistedAccessMs.remove(key)
        }
        AppLogger.i("CryptStore", "Cleared all pinned ciphertext files")
    }

    /**
     * Prunes ephemeral files down to 75% of the effective cap when usage exceeds cap.
     * Pinned files are never evicted. Ephemeral entries are evicted in `(lastAccessedMs ASC, fileKey ASC)` order.
     */
    fun pruneIfNeeded(explicitMaxBytes: Long? = null) = synchronized(lock) {
        val effectiveCap: Long = if (explicitMaxBytes != null) {
            maxOf(0L, explicitMaxBytes)
        } else {
            val userCap = userCapBytesProvider().coerceIn(MIN_CACHE_CAP_BYTES, MAX_CACHE_CAP_BYTES)
            val recommendedCap = maxOf(0L, recommendedCapBytesProvider())
            minOf(userCap, recommendedCap)
        }

        val files = ephemeralDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }
            ?: return@synchronized
        if (files.isEmpty()) return@synchronized

        class EphemeralEntry(val fileKey: String) {
            var ctFile: File? = null
            var metaFile: File? = null
            var parsedMeta: CachedCiphertextMeta? = null
            var bytes: Long = 0L
            var fallbackModMs: Long = Long.MIN_VALUE
        }

        val entriesByKey = HashMap<String, EphemeralEntry>()
        val strayFiles = ArrayList<Pair<File, Long>>()
        var totalUsage = 0L

        for (file in files) {
            val name = file.name
            val modMs = file.lastModified()

            when {
                name.endsWith(META_EXTENSION) -> {
                    val key = name.dropLast(META_EXTENSION.length)
                    val entry = entriesByKey.getOrPut(key) { EphemeralEntry(key) }
                    entry.metaFile = file
                    if (modMs > entry.fallbackModMs) entry.fallbackModMs = modMs
                }
                name.endsWith(CT_EXTENSION) -> {
                    val key = name.dropLast(CT_EXTENSION.length)
                    val entry = entriesByKey.getOrPut(key) { EphemeralEntry(key) }
                    entry.ctFile = file
                    if (modMs > entry.fallbackModMs) entry.fallbackModMs = modMs
                }
                else -> {
                    val size = maxOf(0L, file.length())
                    totalUsage += size
                    strayFiles.add(file to size)
                }
            }
        }

        for (entry in entriesByKey.values) {
            val cached = metaCache[entry.fileKey]?.takeIf { !it.isPinned }
            val resolvedMeta = cached ?: entry.metaFile?.let { mf ->
                runCatching {
                    json.decodeFromString<CachedCiphertextMeta>(mf.readText(Charsets.UTF_8))
                }.getOrNull()
            }
            entry.parsedMeta = resolvedMeta

            var entryBytes = 0L
            entry.metaFile?.let { mf ->
                entryBytes += maxOf(0L, mf.length())
            }
            entry.ctFile?.let { ct ->
                entryBytes += physicalCtFileSizeBytes(ct, entry.fileKey, resolvedMeta)
            }
            entry.bytes = entryBytes
            totalUsage += entryBytes
        }

        if (totalUsage <= effectiveCap) return@synchronized

        val targetBytes = (effectiveCap * 3L) / 4L
        var evictedCount = 0
        var evictedBytes = 0L

        for ((stray, size) in strayFiles) {
            if (totalUsage <= targetBytes) break
            stray.delete()
            totalUsage = maxOf(0L, totalUsage - size)
            evictedBytes += size
        }

        data class RankedEntry(val entry: EphemeralEntry, val lastAccessedMs: Long)

        val ranked = ArrayList<RankedEntry>(entriesByKey.size)
        for (entry in entriesByKey.values) {
            val accessedMs = entry.parsedMeta?.lastAccessedMs ?: entry.fallbackModMs
            ranked.add(RankedEntry(entry, accessedMs))
        }

        ranked.sortWith(
            compareBy<RankedEntry> { it.lastAccessedMs }
                .thenBy { it.entry.fileKey }
        )

        for (item in ranked) {
            if (totalUsage <= targetBytes) break
            item.entry.ctFile?.delete()
            item.entry.metaFile?.delete()
            if (metaCache[item.entry.fileKey]?.isPinned != true) {
                metaCache.remove(item.entry.fileKey)
                lastPersistedAccessMs.remove(item.entry.fileKey)
            }
            totalUsage = maxOf(0L, totalUsage - item.entry.bytes)
            evictedCount += 1
            evictedBytes += item.entry.bytes
        }

        if (evictedCount > 0) {
            AppLogger.i(
                "CryptStore",
                "Pruned $evictedCount ephemeral ciphertext files (${evictedBytes / (1024L * 1024L)} MB), " +
                    "remaining=${totalUsage / (1024L * 1024L)} MB, cap=${effectiveCap / (1024L * 1024L)} MB"
            )
        }
    }

    /**
     * Returns current disk usage and file counts for ephemeral and pinned storage.
     */
    fun telemetry(): StoreTelemetry = synchronized(lock) {
        val (ephBytes, ephCount) = directoryStats(ephemeralDir)
        val (pinBytes, pinCount) = directoryStats(pinnedDir)
        StoreTelemetry(
            ephemeralBytes = ephBytes,
            pinnedBytes = pinBytes,
            ephemeralFileCount = ephCount,
            pinnedFileCount = pinCount,
        )
    }

    private fun loadMetaLocked(fileKey: String): CachedCiphertextMeta? {
        metaCache[fileKey]?.let { cached ->
            val mf = metaFile(fileKey, pinned = cached.isPinned)
            val ct = ctFile(fileKey, pinned = cached.isPinned)
            val ctRequired = cached.bitmask.presentCount() > 0L || cached.encryptedSize > 0L
            if (mf.exists() && (!ctRequired || ct.exists())) {
                return cached
            }
            metaCache.remove(fileKey)
            lastPersistedAccessMs.remove(fileKey)
        }
        loadMetaFromDiskLocked(fileKey, pinned = true)?.let { return it }
        loadMetaFromDiskLocked(fileKey, pinned = false)?.let { return it }
        return null
    }

    private fun loadMetaFromDiskLocked(fileKey: String, pinned: Boolean): CachedCiphertextMeta? {
        val mf = metaFile(fileKey, pinned = pinned)
        if (!mf.exists()) return null

        return try {
            val rawText = mf.readText(Charsets.UTF_8)
            var decoded = json.decodeFromString<CachedCiphertextMeta>(rawText)
            if (decoded.header32Bytes.size != RcloneCryptCore.FILE_HEADER_SIZE ||
                decoded.encryptedSize < RcloneCryptCore.FILE_HEADER_SIZE ||
                decoded.plaintextSize < 0L ||
                decoded.totalBlocks != computeTotalBlocks(decoded.encryptedSize)
            ) {
                mf.delete()
                return null
            }
            if (decoded.isPinned != pinned) {
                decoded = decoded.copy(isPinned = pinned)
            }
            val ct = ctFile(fileKey, pinned = pinned)
            if (!ct.exists()) {
                mf.delete()
                return null
            }
            metaCache[fileKey] = decoded
            lastPersistedAccessMs[fileKey] = decoded.lastAccessedMs
            decoded
        } catch (ex: Exception) {
            AppLogger.w(
                "CryptStore",
                "Corrupt meta JSON for ${fileKey.take(12)} (${if (pinned) "pinned" else "ephemeral"}): ${ex.message}"
            )
            mf.delete()
            null
        }
    }

    private fun persistMetaLocked(meta: CachedCiphertextMeta): Boolean {
        val dir = directory(pinned = meta.isPinned)
        ensureDirectory(dir)
        val target = metaFile(meta.fileKey, pinned = meta.isPinned)
        val tmp = File(dir, ".${meta.fileKey}.${UUID.randomUUID()}.meta.tmp")
        return try {
            val encoded = json.encodeToString(meta)
            tmp.writeText(encoded, Charsets.UTF_8)
            moveOrCopyReplace(tmp, target)
            metaCache[meta.fileKey] = meta
            lastPersistedAccessMs[meta.fileKey] = meta.lastAccessedMs
            true
        } catch (ex: Exception) {
            AppLogger.w(
                "CryptStore",
                "Failed to persist meta for ${meta.fileKey.take(12)}: ${ex.message}"
            )
            if (tmp.exists()) tmp.delete()
            false
        }
    }

    private fun isValidFileKey(fileKey: String): Boolean =
        fileKey.isNotEmpty() && !fileKey.contains('/') && !fileKey.contains('\\') && !fileKey.contains("..")

    private fun directory(pinned: Boolean): File = if (pinned) pinnedDir else ephemeralDir

    private fun ctFile(fileKey: String, pinned: Boolean): File =
        File(directory(pinned), fileKey + CT_EXTENSION)

    private fun metaFile(fileKey: String, pinned: Boolean): File =
        File(directory(pinned), fileKey + META_EXTENSION)

    private fun directoryStats(dir: File): Pair<Long, Int> {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }
            ?: return 0L to 0
        val ctByKey = HashMap<String, File>()
        val metaByKey = HashMap<String, File>()
        val keys = HashSet<String>()
        var totalBytes = 0L
        for (file in files) {
            val name = file.name
            when {
                name.endsWith(META_EXTENSION) -> {
                    val key = name.dropLast(META_EXTENSION.length)
                    keys.add(key)
                    metaByKey[key] = file
                    totalBytes += maxOf(0L, file.length())
                }
                name.endsWith(CT_EXTENSION) -> {
                    val key = name.dropLast(CT_EXTENSION.length)
                    keys.add(key)
                    ctByKey[key] = file
                }
                else -> totalBytes += maxOf(0L, file.length())
            }
        }
        val isPinnedDir = dir == pinnedDir
        for ((key, ctFile) in ctByKey) {
            val cached = metaCache[key]?.takeIf { it.isPinned == isPinnedDir }
            val resolvedMeta = cached ?: metaByKey[key]?.let { mf ->
                runCatching {
                    json.decodeFromString<CachedCiphertextMeta>(mf.readText(Charsets.UTF_8))
                }.getOrNull()
            }
            totalBytes += physicalCtFileSizeBytes(ctFile, key, resolvedMeta)
        }
        return totalBytes to keys.size
    }

    /**
     * Returns allocated physical disk size for a sparse `.ct` ciphertext cache file.
     * Uses `android.system.Os.stat(path).st_blocks * 512L` on Android, and falls back cleanly
     * to `min(logicalLength, 32 + presentBlocks * 65552)` when `Os.stat` is unavailable
     * (e.g. host JVM unit tests) or returns `st_blocks <= 0`.
     */
    private fun physicalCtFileSizeBytes(
        ctFile: File,
        fileKey: String,
        metaHint: CachedCiphertextMeta?,
    ): Long {
        val logicalLength = maxOf(0L, ctFile.length())
        if (logicalLength == 0L) return 0L

        val statBlocksBytes: Long = try {
            val stat = Os.stat(ctFile.path)
            if (stat != null && stat.st_blocks > 0L) {
                stat.st_blocks * 512L
            } else {
                -1L
            }
        } catch (_: Throwable) {
            -1L
        }
        if (statBlocksBytes > 0L) {
            return statBlocksBytes
        }

        val meta = metaHint ?: metaCache[fileKey]
        if (meta != null) {
            val presentBlocks = maxOf(0L, meta.bitmask.presentCount())
            val blockSize = RcloneCryptCore.BLOCK_SIZE.toLong()
            val headerSize = RcloneCryptCore.FILE_HEADER_SIZE.toLong()
            val estimatedBytes = if (presentBlocks > (Long.MAX_VALUE - headerSize) / blockSize) {
                logicalLength
            } else {
                headerSize + presentBlocks * blockSize
            }
            return minOf(logicalLength, estimatedBytes)
        }

        return logicalLength
    }

    private fun ensureDirectory(dir: File) {
        if (!dir.exists()) {
            dir.mkdirs()
        }
    }

    private fun deleteDirectoryContents(dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                deleteDirectoryContents(child)
            }
            child.delete()
        }
    }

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

    companion object {
        const val MIN_EPHEMERAL_DISK_HEADROOM_BYTES: Long = 150L * 1024L * 1024L
        const val DEFAULT_CACHE_CAP_BYTES: Long = 512L * 1024L * 1024L
        const val MIN_CACHE_CAP_BYTES: Long = 128L * 1024L * 1024L
        const val MAX_CACHE_CAP_BYTES: Long = 2048L * 1024L * 1024L
        const val DEFAULT_RECOMMENDED_CAP_BYTES: Long = 1024L * 1024L * 1024L
        const val ACCESS_PERSIST_THROTTLE_MS: Long = 30_000L

        private const val CT_EXTENSION: String = ".ct"
        private const val META_EXTENSION: String = ".meta.json"

        /**
         * Canonical lowercase hex SHA-256 key over `"$serverBase|${PathUtils.normalizePath(remoteEncryptedPath)}"`.
         */
        fun fileKey(serverBase: String, remoteEncryptedPath: String): String {
            val normalized = PathUtils.normalizePath(remoteEncryptedPath)
            val canonical = "$serverBase|$normalized"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
            val chars = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }

        fun computeTotalBlocks(encryptedSize: Long): Long {
            val headerSize = RcloneCryptCore.FILE_HEADER_SIZE.toLong()
            val blockSize = RcloneCryptCore.BLOCK_SIZE.toLong()
            if (encryptedSize <= headerSize) return 0L
            val body = encryptedSize - headerSize
            return (body + blockSize - 1L) / blockSize
        }

        fun blockOffset(blockIndex: Long): Long? {
            if (blockIndex < 0L) return null
            val headerSize = RcloneCryptCore.FILE_HEADER_SIZE.toLong()
            val blockSize = RcloneCryptCore.BLOCK_SIZE.toLong()
            if (blockIndex > (Long.MAX_VALUE - headerSize) / blockSize) return null
            return headerSize + blockIndex * blockSize
        }

        fun expectedCiphertextBlockLength(blockIndex: Long, encryptedSize: Long): Int? {
            val offset = blockOffset(blockIndex) ?: return null
            if (offset >= encryptedSize) return null
            val remaining = encryptedSize - offset
            val expected = minOf(RcloneCryptCore.BLOCK_SIZE.toLong(), remaining)
            if (expected <= 0L || expected > Int.MAX_VALUE.toLong()) return null
            return expected.toInt()
        }
    }
}
