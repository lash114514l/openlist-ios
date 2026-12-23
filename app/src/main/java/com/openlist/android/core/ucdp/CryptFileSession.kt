package com.openlist.android.core.ucdp

import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.CryptException
import com.openlist.android.core.crypt.RcloneCryptCore
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.DirectLinkResponse
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.BoundedFetchException
import com.openlist.android.data.network.BoundedFetchResult
import com.openlist.android.data.network.BoundedRangeFetcher
import com.openlist.android.data.network.OpenListApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe TTL + bounded LRU cache for resolved OpenList `/api/fs/link` direct download URLs.
 */
class DirectLinkCache(
    private val ttlMs: Long = 600_000L,
    private val maxEntries: Int = 256,
) {
    private data class Entry(
        val link: DirectLinkResponse,
        val storedAtMs: Long,
    )

    private val lock = Any()
    private val map = object : LinkedHashMap<String, Entry>(
        maxEntries.coerceAtLeast(16),
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }

    fun get(key: String): DirectLinkResponse? = synchronized(lock) {
        val entry = map[key] ?: return@synchronized null
        val ageMs = System.currentTimeMillis() - entry.storedAtMs
        if (ageMs < 0L || ageMs > ttlMs) {
            map.remove(key)
            return@synchronized null
        }
        entry.link
    }

    fun put(key: String, link: DirectLinkResponse) {
        if (link.url.isBlank()) return
        synchronized(lock) {
            map[key] = Entry(link = link, storedAtMs = System.currentTimeMillis())
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            map.remove(key)
        }
    }

    fun clear() {
        synchronized(lock) {
            map.clear()
        }
    }
}

/**
 * Parsed Rclone Crypt file header and exact size geometry for a [CryptFileSession].
 */
data class CryptFileMetadata(
    val header32: ByteArray,
    val headerNonce: ByteArray,
    val encryptedSize: Long,
    val plaintextSize: Long,
    val totalBlocks: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CryptFileMetadata) return false
        return header32.contentEquals(other.header32) &&
            headerNonce.contentEquals(other.headerNonce) &&
            encryptedSize == other.encryptedSize &&
            plaintextSize == other.plaintextSize &&
            totalBlocks == other.totalBlocks
    }

    override fun hashCode(): Int {
        var result = header32.contentHashCode()
        result = 31 * result + headerNonce.contentHashCode()
        result = 31 * result + encryptedSize.hashCode()
        result = 31 * result + plaintextSize.hashCode()
        result = 31 * result + totalBlocks.hashCode()
        return result
    }
}

/**
 * Three-tier (RAM FIFO -> [CiphertextBlockStore] -> coalesced upstream Range) streaming session
 * for a single Rclone Crypt encrypted remote file.
 */
class CryptFileSession(
    val context: CryptDirectContext,
    val remoteEncryptedPath: String,
    val fileName: String,
    private val engine: RcloneCryptEngine,
    private val blockStore: CiphertextBlockStore,
    private val guardrailMonitor: ResourceGuardrailMonitor,
    private val directLinkCache: DirectLinkCache,
    private val httpClient: OkHttpClient = OpenListApi.defaultClient,
    private val allowTailPrefetch: Boolean = true,
) {
    private val normalizedServerBase: String =
        context.server.normalizedBaseUrl ?: context.server.baseUrlString.trim().trimEnd('/')
    private val normalizedRemotePath: String = PathUtils.normalizePath(remoteEncryptedPath)
    private val fileKey: String = CiphertextBlockStore.fileKey(normalizedServerBase, normalizedRemotePath)
    private val directLinkKey: String = "$normalizedServerBase|$normalizedRemotePath"

    private val metaMutex = Mutex()
    @Volatile
    private var cachedMetadata: CryptFileMetadata? = null

    private val ramLock = Any()
    private val ramBlocks = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > MAX_RAM_BLOCKS
    }

    private val sequentialLock = Any()
    private var lastSequentialEndBlock: Long = -1L
    private var sequentialStreak: Int = 0
    private var activeReadAheadEndBlock: Long = -1L

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tailPrefetchTriggered = AtomicBoolean(false)
    private val invalidated = AtomicBoolean(false)

    private val prefetchJobLock = Any()
    private var readAheadJob: Job? = null
    private var tailPrefetchJob: Job? = null

    /**
     * Ensures the Rclone Crypt 32-byte header and exact plaintext geometry are loaded.
     * Uses a zero-RTT fast path when the file is already complete on disk or the device is offline;
     * otherwise performs a single-RTT warmup fetch (`Range: bytes=0-262239`) that caches the
     * initial 4 blocks and schedules optional non-fast-start tail prefetching.
     */
    suspend fun ensureMetadata(): CryptFileMetadata {
        cachedMetadata?.let { return it }

        return metaMutex.withLock {
            cachedMetadata?.let { return@withLock it }

            // Zero-RTT offline / complete fast path from CiphertextBlockStore
            val storedMeta = withContext(Dispatchers.IO) { blockStore.loadMeta(fileKey) }
            val policy = guardrailMonitor.currentPolicy()
            if (storedMeta != null && (storedMeta.isComplete || policy.isOffline)) {
                val hdr = storedMeta.header32Bytes
                if (hdr.size == RcloneCryptCore.FILE_HEADER_SIZE && RcloneCryptCore.checkMagic(hdr)) {
                    val nonce = hdr.copyOfRange(RcloneCryptCore.FILE_MAGIC_SIZE, RcloneCryptCore.FILE_HEADER_SIZE)
                    val meta = CryptFileMetadata(
                        header32 = hdr,
                        headerNonce = nonce,
                        encryptedSize = storedMeta.encryptedSize,
                        plaintextSize = storedMeta.plaintextSize,
                        totalBlocks = storedMeta.totalBlocks,
                    )
                    cachedMetadata = meta
                    return@withLock meta
                }
            }

            if (policy.isOffline) {
                throw IOException("当前处于离线模式且本地未缓存加密文件头: $fileName")
            }

            // Single-RTT warmup: 32-byte header + up to 4 initial ciphertext blocks (0..262239)
            val warmupResult = fetchUpstreamRange(
                rangeStart = 0L,
                rangeEndInclusive = WARMUP_RANGE_END_INCLUSIVE,
                expectedMaxBytes = WARMUP_EXPECTED_MAX_BYTES,
                rejectFull200 = false,
            )

            val data = warmupResult.data
            if (data.size < RcloneCryptCore.FILE_HEADER_SIZE) {
                throw CryptException("Encrypted file too short (${data.size} B) for RCLONE header")
            }

            val encryptedSize = resolveTotalEncryptedSize(warmupResult)
                ?: throw CryptException("Unable to determine total encrypted file size for $fileName")
            if (encryptedSize < RcloneCryptCore.FILE_HEADER_SIZE.toLong()) {
                throw CryptException("Invalid encrypted file size ($encryptedSize)")
            }

            val header32 = data.copyOfRange(0, RcloneCryptCore.FILE_HEADER_SIZE)
            if (!RcloneCryptCore.checkMagic(header32)) {
                throw CryptException("Invalid RCLONE crypt header magic for $fileName")
            }

            val headerNonce = header32.copyOfRange(RcloneCryptCore.FILE_MAGIC_SIZE, RcloneCryptCore.FILE_HEADER_SIZE)
            val plaintextSize = RcloneCryptCore.decryptedSize(encryptedSize)
                ?: throw CryptException("Invalid encrypted file residue for size $encryptedSize")
            val totalBlocks = CiphertextBlockStore.computeTotalBlocks(encryptedSize)

            val metadata = CryptFileMetadata(
                header32 = header32,
                headerNonce = headerNonce,
                encryptedSize = encryptedSize,
                plaintextSize = plaintextSize,
                totalBlocks = totalBlocks,
            )

            // Decrypt and cache complete initial blocks contained in the warmup response
            val ciphertextToPersist = LinkedHashMap<Long, ByteArray>()
            val decryptedHeadOut = ByteArrayOutputStream(minOf(data.size, 256 * 1024))
            var offset = RcloneCryptCore.FILE_HEADER_SIZE
            var blockIndex = 0L
            while (blockIndex < totalBlocks && offset < data.size) {
                val expectedLen = CiphertextBlockStore.expectedCiphertextBlockLength(blockIndex, encryptedSize)
                    ?: break
                if (offset + expectedLen > data.size) break

                val ctBlock = data.copyOfRange(offset, offset + expectedLen)
                val ptBlock = engine.decryptBlock(headerNonce, blockIndex, ctBlock)
                    ?: throw CryptException("Poly1305 verification failed at warmup block #$blockIndex")

                putRamBlock(blockIndex, ptBlock)
                ciphertextToPersist[blockIndex] = ctBlock
                decryptedHeadOut.write(ptBlock)

                offset += expectedLen
                blockIndex += 1L
            }

            cachedMetadata = metadata

            // Async persist header + initial ciphertext blocks to CiphertextBlockStore
            if (!invalidated.get()) {
                backgroundScope.launch {
                    runCatching {
                        if (ciphertextToPersist.isEmpty()) {
                            blockStore.saveHeader(
                                fileKey = fileKey,
                                header32 = header32,
                                encryptedSize = encryptedSize,
                                plaintextSize = plaintextSize,
                            )
                        } else {
                            blockStore.writeCiphertextBlocks(
                                fileKey = fileKey,
                                header32 = header32,
                                encryptedSize = encryptedSize,
                                plaintextSize = plaintextSize,
                                blocks = ciphertextToPersist,
                            )
                        }
                    }.onFailure { ex ->
                        AppLogger.w("UCDP", "Warmup persist failed for $fileName: ${ex.message}")
                    }
                }
            }

            // Optional low-priority tail prefetch for non-fast-start MP4/MOV containers
            if (allowTailPrefetch && totalBlocks > 0L && decryptedHeadOut.size() > 0) {
                val headBytes = decryptedHeadOut.toByteArray()
                val hint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
                    headBytes = headBytes,
                    fileExtension = PathUtils.fileExtension(fileName),
                    totalPlaintextSize = plaintextSize,
                )
                val currentPolicy = guardrailMonitor.currentPolicy()
                if (!hint.isFastStart &&
                    hint.tailPrefetchBytes > 0L &&
                    currentPolicy.allowOpportunisticPrefetch
                ) {
                    launchTailPrefetch(metadata, hint.tailPrefetchBytes)
                }
            }

            metadata
        }
    }

    /**
     * Reads the inclusive decrypted plaintext byte range `[start..endInclusive]` across the
     * 3-tier cache (RAM -> [CiphertextBlockStore] -> coalesced upstream Range fetches) and
     * schedules adaptive sequential read-ahead when [updateSequentialCursor] is `true`.
     */
    suspend fun readDecryptedRange(
        start: Long,
        endInclusive: Long,
        updateSequentialCursor: Boolean = true,
    ): ByteArray {
        currentCoroutineContext().ensureActive()
        val meta = ensureMetadata()
        if (meta.plaintextSize <= 0L || endInclusive < 0L || start >= meta.plaintextSize) {
            return ByteArray(0)
        }
        val clampedStart = start.coerceAtLeast(0L)
        val clampedEnd = endInclusive.coerceAtMost(meta.plaintextSize - 1L)
        if (clampedStart > clampedEnd) {
            return ByteArray(0)
        }

        val totalOutputLen = clampedEnd - clampedStart + 1L
        if (totalOutputLen > Int.MAX_VALUE.toLong()) {
            throw IOException("Requested decrypted range exceeds ByteArray capacity ($totalOutputLen B)")
        }

        val blockDataSize = RcloneCryptCore.BLOCK_DATA_SIZE.toLong()
        val startBlock = clampedStart / blockDataSize
        val endBlock = clampedEnd / blockDataSize

        val blocks = loadPlaintextBlocks(meta, startBlock, endBlock)

        val output = ByteArray(totalOutputLen.toInt())
        var outOffset = 0
        for (blockIdx in startBlock..endBlock) {
            val ptBlock = blocks[blockIdx]
                ?: throw IOException("Missing decrypted block #$blockIdx for $fileName")
            val blockPlainStart = blockIdx * blockDataSize
            val copyStart = maxOf(clampedStart, blockPlainStart) - blockPlainStart
            val copyEnd = minOf(clampedEnd, blockPlainStart + ptBlock.size.toLong() - 1L) - blockPlainStart
            val copyLen = (copyEnd - copyStart + 1L).toInt()
            if (copyLen > 0) {
                System.arraycopy(ptBlock, copyStart.toInt(), output, outOffset, copyLen)
                outOffset += copyLen
            }
        }

        if (updateSequentialCursor) {
            maybeScheduleAdaptiveReadAhead(meta, startBlock, endBlock)
        }

        return if (outOffset == output.size) output else output.copyOf(outOffset)
    }

    /**
     * Reads up to [maxBytes] from the beginning of the decrypted plaintext stream without
     * advancing the sequential streaming cursor.
     */
    suspend fun fetchDecryptedHeadBytes(maxBytes: Long = 256L * 1024L): ByteArray {
        if (maxBytes <= 0L) return ByteArray(0)
        val meta = ensureMetadata()
        if (meta.plaintextSize <= 0L) return ByteArray(0)
        val endInclusive = minOf(meta.plaintextSize, maxBytes) - 1L
        return readDecryptedRange(0L, endInclusive, updateSequentialCursor = false)
    }

    /**
     * Reads the full decrypted file into memory up to [maxBytes] (default 20 MiB).
     * Throws [IOException] if the file exceeds [maxBytes].
     */
    suspend fun fetchDecryptedData(maxBytes: Long = 20L * 1024L * 1024L): ByteArray {
        if (maxBytes <= 0L) return ByteArray(0)
        val meta = ensureMetadata()
        if (meta.plaintextSize <= 0L) return ByteArray(0)
        if (meta.plaintextSize > maxBytes) {
            throw IOException(
                "Decrypted file size (${meta.plaintextSize} B) exceeds in-memory limit ($maxBytes B)"
            )
        }

        val totalSize = meta.plaintextSize.toInt()
        val output = ByteArray(totalSize)
        var offset = 0L
        while (offset < meta.plaintextSize) {
            currentCoroutineContext().ensureActive()
            val end = minOf(meta.plaintextSize - 1L, offset + DOWNLOAD_CHUNK_BYTES - 1L)
            val chunk = readDecryptedRange(offset, end, updateSequentialCursor = false)
            if (chunk.isEmpty()) break
            System.arraycopy(chunk, 0, output, offset.toInt(), chunk.size)
            offset += chunk.size.toLong()
        }
        return if (offset == meta.plaintextSize) output else output.copyOf(offset.toInt())
    }

    /**
     * Streams the entire decrypted file to [destFile] in 1 MiB chunks, reporting `(written, total)`
     * progress and removing any partial file on error or cancellation.
     */
    suspend fun downloadDecryptedToFile(
        destFile: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        val meta = ensureMetadata()
        val parentDir = destFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tempFile = File(
            parentDir ?: File("."),
            ".${destFile.name}.${UUID.randomUUID()}.part",
        )

        var completed = false
        try {
            withContext(Dispatchers.IO) {
                FileOutputStream(tempFile).use { fos ->
                    if (meta.plaintextSize == 0L) {
                        fos.flush()
                        onProgress(0L, 0L)
                    } else {
                        var offset = 0L
                        while (offset < meta.plaintextSize) {
                            currentCoroutineContext().ensureActive()
                            val end = minOf(meta.plaintextSize - 1L, offset + DOWNLOAD_CHUNK_BYTES - 1L)
                            val chunk = readDecryptedRange(offset, end, updateSequentialCursor = true)
                            if (chunk.isEmpty()) {
                                throw IOException("Unexpected EOF while downloading $fileName at offset $offset")
                            }
                            fos.write(chunk)
                            offset += chunk.size.toLong()
                            onProgress(offset, meta.plaintextSize)
                        }
                        fos.flush()
                    }
                }
                moveAtomicallyOrCopy(tempFile, destFile)
                completed = true
            }
        } catch (t: Throwable) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            throw t
        } finally {
            if (!completed) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    /**
     * Cancels all active background prefetch tasks and clears the in-memory decrypted block cache.
     */
    fun invalidate() {
        invalidated.set(true)
        synchronized(prefetchJobLock) {
            readAheadJob?.cancel()
            readAheadJob = null
            tailPrefetchJob?.cancel()
            tailPrefetchJob = null
        }
        backgroundScope.cancel()
        synchronized(ramLock) {
            ramBlocks.clear()
        }
        synchronized(sequentialLock) {
            lastSequentialEndBlock = -1L
            sequentialStreak = 0
            activeReadAheadEndBlock = -1L
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 3-tier block loading & coalesced upstream range fetching
    // ---------------------------------------------------------------------------------------------

    private suspend fun loadPlaintextBlocks(
        meta: CryptFileMetadata,
        startBlock: Long,
        endBlock: Long,
    ): Map<Long, ByteArray> {
        val result = HashMap<Long, ByteArray>(((endBlock - startBlock + 1L).toInt()).coerceAtLeast(1))
        val missingFromRam = ArrayList<Long>()

        // Tier 1: RAM FIFO cache
        synchronized(ramLock) {
            for (idx in startBlock..endBlock) {
                val cached = ramBlocks[idx]
                if (cached != null) {
                    result[idx] = cached
                } else {
                    missingFromRam.add(idx)
                }
            }
        }
        if (missingFromRam.isEmpty()) return result

        // Tier 2: Persistent CiphertextBlockStore on disk
        val diskCiphertext = withContext(Dispatchers.IO) {
            blockStore.readCiphertextBlocks(fileKey, missingFromRam)
        }
        val missingFromDisk = ArrayList<Long>()
        for (idx in missingFromRam) {
            val ct = diskCiphertext[idx]
            if (ct != null) {
                val pt = engine.decryptBlock(meta.headerNonce, idx, ct)
                if (pt != null) {
                    putRamBlock(idx, pt)
                    result[idx] = pt
                } else {
                    AppLogger.w("UCDP", "Disk block #$idx failed Poly1305 for $fileName; re-fetching upstream")
                    missingFromDisk.add(idx)
                }
            } else {
                missingFromDisk.add(idx)
            }
        }
        if (missingFromDisk.isEmpty()) return result

        // Tier 3: Coalesced upstream fetches (max 64 blocks per HTTP request)
        val runs = buildCoalescedBlockRuns(missingFromDisk, MAX_UPSTREAM_BLOCKS_PER_FETCH)
        for (run in runs) {
            currentCoroutineContext().ensureActive()
            val fetched = fetchAndDecryptBlockRun(meta, run.first, run.last)
            result.putAll(fetched)
        }

        return result
    }

    private suspend fun fetchAndDecryptBlockRun(
        meta: CryptFileMetadata,
        runStartBlock: Long,
        runEndBlock: Long,
    ): Map<Long, ByteArray> {
        val encStart = CiphertextBlockStore.blockOffset(runStartBlock)
            ?: throw IOException("Block offset overflow at block #$runStartBlock")
        val lastOffset = CiphertextBlockStore.blockOffset(runEndBlock)
            ?: throw IOException("Block offset overflow at block #$runEndBlock")
        val lastLen = CiphertextBlockStore.expectedCiphertextBlockLength(runEndBlock, meta.encryptedSize)
            ?: throw IOException("Invalid block index #$runEndBlock for encryptedSize=${meta.encryptedSize}")
        val encEndInclusive = lastOffset + lastLen.toLong() - 1L
        val expectedBytes = encEndInclusive - encStart + 1L

        val fetchResult = fetchUpstreamRange(
            rangeStart = encStart,
            rangeEndInclusive = encEndInclusive,
            expectedMaxBytes = expectedBytes,
            rejectFull200 = encStart > 0L,
        )

        val payload = fetchResult.data
        val payloadBaseOffset: Long = if (fetchResult.statusCode == 200) 0L else encStart

        val decryptedMap = LinkedHashMap<Long, ByteArray>((runEndBlock - runStartBlock + 1L).toInt())
        val ciphertextToPersist = LinkedHashMap<Long, ByteArray>((runEndBlock - runStartBlock + 1L).toInt())

        for (blockIdx in runStartBlock..runEndBlock) {
            val blkOffset = CiphertextBlockStore.blockOffset(blockIdx)
                ?: throw IOException("Block offset overflow at block #$blockIdx")
            val blkLen = CiphertextBlockStore.expectedCiphertextBlockLength(blockIdx, meta.encryptedSize)
                ?: throw IOException("Invalid block length at block #$blockIdx")

            val relStartLong = blkOffset - payloadBaseOffset
            val relEndLong = relStartLong + blkLen.toLong()
            if (relStartLong < 0L || relEndLong > payload.size.toLong()) {
                throw IOException(
                    "Truncated upstream response for $fileName block #$blockIdx " +
                        "(got=${payload.size}, needed [$relStartLong..$relEndLong))"
                )
            }

            val ctBlock = payload.copyOfRange(relStartLong.toInt(), relEndLong.toInt())
            val ptBlock = engine.decryptBlock(meta.headerNonce, blockIdx, ctBlock)
                ?: throw CryptException("Poly1305 verification failed at block #$blockIdx for $fileName")

            putRamBlock(blockIdx, ptBlock)
            decryptedMap[blockIdx] = ptBlock
            ciphertextToPersist[blockIdx] = ctBlock
        }

        if (ciphertextToPersist.isNotEmpty() && !invalidated.get()) {
            backgroundScope.launch {
                runCatching {
                    blockStore.writeCiphertextBlocks(
                        fileKey = fileKey,
                        header32 = meta.header32,
                        encryptedSize = meta.encryptedSize,
                        plaintextSize = meta.plaintextSize,
                        blocks = ciphertextToPersist,
                    )
                }.onFailure { ex ->
                    AppLogger.w("UCDP", "Async block persist failed for $fileName: ${ex.message}")
                }
            }
        }

        return decryptedMap
    }

    private suspend fun fetchUpstreamRange(
        rangeStart: Long,
        rangeEndInclusive: Long,
        expectedMaxBytes: Long,
        rejectFull200: Boolean,
    ): BoundedFetchResult {
        var refreshedLinkOnce = false
        var forceRefreshNext = false
        var transientAttempt = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            val link = resolveDirectLink(forceRefresh = forceRefreshNext)
            forceRefreshNext = false

            val requestHeaders = LinkedHashMap<String, String>(link.flatHeaders.size + 2).apply {
                for ((k, v) in link.flatHeaders) {
                    if (!k.equals("Range", ignoreCase = true)) {
                        put(k, v)
                    }
                }
                if (context.adminToken.isNotEmpty() &&
                    PathUtils.isSameOrigin(link.url, normalizedServerBase) &&
                    keys.none { it.equals("Authorization", ignoreCase = true) }
                ) {
                    put("Authorization", context.adminToken)
                }
                put("Range", "bytes=$rangeStart-$rangeEndInclusive")
            }

            val result = try {
                BoundedRangeFetcher.fetchRange(
                    client = httpClient,
                    url = link.url,
                    headers = requestHeaders,
                    expectedMaxBytes = expectedMaxBytes,
                    rejectFull200 = rejectFull200,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: BoundedFetchException) {
                if (!refreshedLinkOnce) {
                    refreshedLinkOnce = true
                    forceRefreshNext = true
                    directLinkCache.remove(directLinkKey)
                    continue
                }
                throw e
            } catch (e: IOException) {
                if (transientAttempt < MAX_TRANSIENT_RETRIES) {
                    transientAttempt++
                    delay(TRANSIENT_BACKOFF_MS * transientAttempt)
                    continue
                }
                throw e
            }

            if (isExpiredLinkResponse(result) && !refreshedLinkOnce) {
                refreshedLinkOnce = true
                forceRefreshNext = true
                directLinkCache.remove(directLinkKey)
                continue
            }

            if (result.statusCode in TRANSIENT_HTTP_CODES && transientAttempt < MAX_TRANSIENT_RETRIES) {
                transientAttempt++
                delay(TRANSIENT_BACKOFF_MS * transientAttempt)
                continue
            }

            if (result.statusCode != 200 && result.statusCode != 206) {
                throw IOException("Upstream Range HTTP ${result.statusCode} for $fileName")
            }

            if (result.statusCode == 200 && isHtmlOrJsonContentType(result.contentType)) {
                throw IOException("Upstream returned error page (${result.contentType}) for $fileName")
            }

            return result
        }
    }

    private suspend fun resolveDirectLink(forceRefresh: Boolean): DirectLinkResponse {
        if (!forceRefresh) {
            directLinkCache.get(directLinkKey)?.let { return it }
        }
        val api = OpenListApi(
            baseUrl = normalizedServerBase,
            token = context.adminToken,
            client = httpClient,
        )
        val fresh = api.getDirectLink(normalizedRemotePath)
        if (fresh.url.isBlank()) {
            throw IOException("OpenList /api/fs/link returned empty URL for $normalizedRemotePath")
        }
        val resolvedUrl = PathUtils.resolveMediaUrl(fresh.url, normalizedServerBase) ?: fresh.url
        val normalizedLink = fresh.copy(url = resolvedUrl)
        directLinkCache.put(directLinkKey, normalizedLink)
        return normalizedLink
    }

    private fun isExpiredLinkResponse(result: BoundedFetchResult): Boolean {
        if (result.statusCode in EXPIRED_LINK_HTTP_CODES) return true
        return result.statusCode == 200 && isHtmlOrJsonContentType(result.contentType)
    }

    private fun isHtmlOrJsonContentType(contentType: String?): Boolean {
        val lower = contentType?.lowercase(Locale.ROOT).orEmpty()
        return lower.contains("text/html") || lower.contains("application/json")
    }

    private fun resolveTotalEncryptedSize(result: BoundedFetchResult): Long? {
        if (result.statusCode == 206) {
            parseContentRangeTotal(result.contentRange)?.let { return it }
        }
        if (result.statusCode == 200) {
            val cl = result.contentLength
            if (cl != null && cl >= 0L) return cl
            if (!result.hitLimit) return result.data.size.toLong()
        }
        return null
    }

    // ---------------------------------------------------------------------------------------------
    // Adaptive sequential read-ahead & tail prefetch
    // ---------------------------------------------------------------------------------------------

    private fun maybeScheduleAdaptiveReadAhead(
        meta: CryptFileMetadata,
        startBlock: Long,
        endBlock: Long,
    ) {
        if (invalidated.get() || meta.totalBlocks <= 0L) return
        val nextBlock = endBlock + 1L
        if (nextBlock >= meta.totalBlocks) return

        val policy = guardrailMonitor.currentPolicy()
        if (!policy.allowOpportunisticPrefetch) return

        val desiredBlocks: Int
        val prefetchEnd: Long
        synchronized(sequentialLock) {
            val isSequential = lastSequentialEndBlock >= 0L &&
                startBlock >= lastSequentialEndBlock &&
                startBlock <= lastSequentialEndBlock + 2L
            sequentialStreak = if (isSequential) (sequentialStreak + 1).coerceAtMost(8) else 1
            lastSequentialEndBlock = endBlock

            val rawRamp = when {
                sequentialStreak >= 3 -> 32
                sequentialStreak == 2 -> 16
                else -> 4
            }
            desiredBlocks = minOf(rawRamp, policy.recommendedReadAheadBlocks)
            if (desiredBlocks <= 0) return

            prefetchEnd = minOf(meta.totalBlocks - 1L, nextBlock + desiredBlocks.toLong() - 1L)
        }

        synchronized(prefetchJobLock) {
            val active = readAheadJob?.isActive == true
            if (active && prefetchEnd <= activeReadAheadEndBlock) return
            if (active) return
            activeReadAheadEndBlock = prefetchEnd
            readAheadJob = backgroundScope.launch {
                runCatching {
                    loadPlaintextBlocks(meta, nextBlock, prefetchEnd)
                }.onFailure { ex ->
                    if (ex !is CancellationException) {
                        AppLogger.d("UCDP", "Read-ahead skipped for $fileName: ${ex.message}")
                    }
                }
            }
        }
    }

    private fun launchTailPrefetch(meta: CryptFileMetadata, tailPrefetchBytes: Long) {
        if (invalidated.get() || meta.plaintextSize <= 0L || tailPrefetchBytes <= 0L) return
        if (!tailPrefetchTriggered.compareAndSet(false, true)) return

        val tailStartPlain = maxOf(0L, meta.plaintextSize - tailPrefetchBytes)
        val blockDataSize = RcloneCryptCore.BLOCK_DATA_SIZE.toLong()
        val startBlock = tailStartPlain / blockDataSize
        val endBlock = minOf(
            meta.totalBlocks - 1L,
            startBlock + MAX_UPSTREAM_BLOCKS_PER_FETCH.toLong() - 1L,
        )
        if (startBlock > endBlock) return

        synchronized(prefetchJobLock) {
            tailPrefetchJob = backgroundScope.launch {
                runCatching {
                    loadPlaintextBlocks(meta, startBlock, endBlock)
                }.onFailure { ex ->
                    if (ex !is CancellationException) {
                        AppLogger.d("UCDP", "Tail prefetch skipped for $fileName: ${ex.message}")
                    }
                }
            }
        }
    }

    private fun putRamBlock(blockIndex: Long, plaintext: ByteArray) {
        synchronized(ramLock) {
            ramBlocks[blockIndex] = plaintext
        }
    }

    private fun buildCoalescedBlockRuns(
        sortedBlocks: List<Long>,
        maxRunLength: Int,
    ): List<LongRange> {
        if (sortedBlocks.isEmpty()) return emptyList()
        val runs = ArrayList<LongRange>()
        var runStart = sortedBlocks[0]
        var runEnd = sortedBlocks[0]

        for (i in 1 until sortedBlocks.size) {
            val next = sortedBlocks[i]
            val contiguous = next == runEnd + 1L
            val withinCap = (next - runStart + 1L) <= maxRunLength.toLong()
            if (contiguous && withinCap) {
                runEnd = next
            } else {
                runs.add(runStart..runEnd)
                runStart = next
                runEnd = next
            }
        }
        runs.add(runStart..runEnd)
        return runs
    }

    private fun moveAtomicallyOrCopy(source: File, target: File) {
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
        const val MAX_RAM_BLOCKS: Int = 256
        const val MAX_UPSTREAM_BLOCKS_PER_FETCH: Int = 64
        const val WARMUP_RANGE_END_INCLUSIVE: Long = 262_239L
        const val WARMUP_EXPECTED_MAX_BYTES: Long = WARMUP_RANGE_END_INCLUSIVE + 1L
        const val DOWNLOAD_CHUNK_BYTES: Long = 1024L * 1024L

        private const val MAX_TRANSIENT_RETRIES: Int = 2
        private const val TRANSIENT_BACKOFF_MS: Long = 200L
        private val EXPIRED_LINK_HTTP_CODES: Set<Int> = setOf(400, 401, 403, 404)
        private val TRANSIENT_HTTP_CODES: Set<Int> = setOf(408, 429, 500, 502, 503, 504)

        /**
         * Parses the total entity length after `/` in an HTTP `Content-Range` header
         * (e.g. `bytes 0-262239/1048576` -> `1048576L`).
         */
        fun parseContentRangeTotal(contentRange: String?): Long? {
            if (contentRange.isNullOrBlank()) return null
            val slashIdx = contentRange.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx >= contentRange.lastIndex) return null
            val totalPart = contentRange.substring(slashIdx + 1).trim()
            if (totalPart == "*" || totalPart.isEmpty()) return null
            val parsed = totalPart.toLongOrNull() ?: return null
            return if (parsed >= 0L) parsed else null
        }
    }
}
