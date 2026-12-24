package com.openlist.android.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.openlist.android.core.model.AppSettings
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.ucdp.CryptLocalProxyServer
import com.openlist.android.core.ucdp.HeaderFirstThumbnailPeeker
import com.openlist.android.core.ucdp.ResourceGuardrailMonitor
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Multi-tier thumbnail loader supporting:
 * 1. Disk + RAM LRU cache lookup ([DiskImageCache]) with in-flight request deduplication
 * 2. Sibling video cover image pairing (plaintext or Rclone Crypt)
 * 3. Server-generated thumbnails (`item.thumb`) for plaintext items
 * 4. Header-first zero-extra-RTT Crypt thumbnail & audio cover-art peeking ([HeaderFirstThumbnailPeeker])
 *    and loopback-proxy video frame extraction ([CryptLocalProxyServer])
 * 5. Remote plaintext video frame extraction via [MediaMetadataRetriever] under a 4-permit semaphore
 * 6. Plaintext image download and EXIF-aware 360px JPEG downsampling
 */
class ThumbnailLoader(
    private val diskCache: DiskImageCache,
    private val proxyServer: CryptLocalProxyServer,
    private val guardrailMonitor: ResourceGuardrailMonitor,
    private val folderPasswordProvider: ((serverId: String, path: String) -> String)? = null,
) {
    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Deferred<ByteArray?>>()
    private val videoFrameSemaphore = Semaphore(MAX_CONCURRENT_VIDEO_FRAMES)
    private val cryptPeekSemaphore = Semaphore(MAX_CONCURRENT_CRYPT_PEEKS)
    private val lowPeekSemaphore = Semaphore(1)
    private val mediumPeekSemaphore = Semaphore(2)

    fun cacheKey(serverId: String, path: String, item: OpenListObject): String {
        val normalizedPath = PathUtils.normalizePath(path)
        return "thumb|$serverId|$normalizedPath|${item.modified}|${item.size}"
    }

    suspend fun loadThumbnail(
        server: ServerConfig,
        api: OpenListApi,
        path: String,
        item: OpenListObject,
        siblingCoverPath: String? = null,
        cryptContext: CryptDirectContext? = null,
        settings: AppSettings,
        forceRegenerate: Boolean = false,
    ): ByteArray? {
        currentCoroutineContext().ensureActive()
        val normalizedPath = PathUtils.normalizePath(path)
        val key = cacheKey(server.id, normalizedPath, item)

        if (!forceRegenerate) {
            val cached = if (cryptContext != null) {
                diskCache.getMemoryOnly(key)
            } else {
                diskCache.get(key)
            }
            cached?.takeIf { it.isNotEmpty() }?.let { return it }
        } else {
            diskCache.remove(key)
        }

        val createdHolder = arrayOfNulls<Deferred<ByteArray?>>(1)
        val deferred = if (forceRegenerate) {
            val fresh = loaderScope.async(start = CoroutineStart.LAZY) {
                resolveAndCache(
                    key = key,
                    server = server,
                    api = api,
                    normalizedPath = normalizedPath,
                    item = item,
                    siblingCoverPath = siblingCoverPath,
                    cryptContext = cryptContext,
                    settings = settings,
                )
            }
            inFlight.put(key, fresh)?.cancel()
            createdHolder[0] = fresh
            fresh
        } else {
            inFlight.computeIfAbsent(key) {
                loaderScope.async(start = CoroutineStart.LAZY) {
                    resolveAndCache(
                        key = key,
                        server = server,
                        api = api,
                        normalizedPath = normalizedPath,
                        item = item,
                        siblingCoverPath = siblingCoverPath,
                        cryptContext = cryptContext,
                        settings = settings,
                    )
                }.also { createdHolder[0] = it }
            }
        }

        createdHolder[0]?.let { newlyCreated ->
            newlyCreated.invokeOnCompletion {
                inFlight.remove(key, newlyCreated)
            }
            newlyCreated.start()
        }

        return deferred.await()
    }

    fun evict(serverId: String, path: String, item: OpenListObject) {
        val key = cacheKey(serverId, path, item)
        diskCache.remove(key)
        inFlight.remove(key)?.cancel()
    }

    fun close() {
        inFlight.values.forEach { it.cancel() }
        inFlight.clear()
        loaderScope.cancel()
    }

    private suspend fun resolveAndCache(
        key: String,
        server: ServerConfig,
        api: OpenListApi,
        normalizedPath: String,
        item: OpenListObject,
        siblingCoverPath: String?,
        cryptContext: CryptDirectContext?,
        settings: AppSettings,
    ): ByteArray? {
        val bytes = resolveThumbnail(
            server = server,
            api = api,
            normalizedPath = normalizedPath,
            item = item,
            siblingCoverPath = siblingCoverPath,
            cryptContext = cryptContext,
            settings = settings,
        )
        if (bytes != null && bytes.isNotEmpty()) {
            if (cryptContext != null) {
                // Zero-plaintext-on-disk policy: Crypt thumbnails stay in RAM only (AND-CORE-03).
                diskCache.putMemoryOnly(key, bytes)
            } else {
                runCatching { diskCache.put(key, bytes) }
            }
        }
        return bytes
    }

    private suspend fun resolveThumbnail(
        server: ServerConfig,
        api: OpenListApi,
        normalizedPath: String,
        item: OpenListObject,
        siblingCoverPath: String?,
        cryptContext: CryptDirectContext?,
        settings: AppSettings,
    ): ByteArray? {
        val serverBase = server.normalizedBaseUrl ?: server.baseUrlString

        // 2. Sibling video cover image pairing
        if (!siblingCoverPath.isNullOrBlank() && settings.pairSiblingVideoCovers) {
            val siblingBytes = loadSiblingCover(
                server = server,
                serverBase = serverBase,
                api = api,
                siblingCoverPath = siblingCoverPath,
                cryptContext = cryptContext,
            )
            if (siblingBytes != null && siblingBytes.isNotEmpty()) {
                return siblingBytes
            }
        }

        // 3. Server-provided thumbnail (plaintext only)
        if (item.thumb.isNotBlank() && cryptContext == null) {
            val thumbUrl = PathUtils.resolveMediaUrl(item.thumb, serverBase)
            if (!thumbUrl.isNullOrBlank()) {
                val downloaded = try {
                    api.downloadData(thumbUrl, maxBytes = MAX_SERVER_THUMB_BYTES)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.d("Thumb", "Server thumb fetch failed for ${item.name}: ${e.message}")
                    null
                }
                if (downloaded != null && downloaded.isNotEmpty()) {
                    val prepared = prepareThumbnailBytes(
                        rawBytes = downloaded,
                        allowSmallPassthrough = true,
                    )
                    if (prepared != null) {
                        return prepared
                    }
                    AppLogger.d("Thumb", "Server thumb returned non-image payload for ${item.name}, falling back")
                }
            }
        }

        // 4. Rclone Crypt direct thumbnail / cover art / video frame
        if (cryptContext != null) {
            return loadCryptThumbnail(
                cryptContext = cryptContext,
                normalizedPath = normalizedPath,
                item = item,
                settings = settings,
            )
        }

        // 5. Plaintext video frame extraction via MediaMetadataRetriever
        if (item.isVideo && settings.autoExtractVideoCover) {
            val ext = item.extension.lowercase(Locale.ROOT)
            if (ext in SUPPORTED_VIDEO_THUMB_EXTENSIONS) {
                val mediaUrl = resolvePlaintextMediaUrl(
                    serverId = server.id,
                    serverBase = serverBase,
                    api = api,
                    normalizedPath = normalizedPath,
                    sign = item.sign,
                )
                if (!mediaUrl.isNullOrBlank()) {
                    val authHeaders = api.authHeadersForUrl(mediaUrl)
                    val frame = extractVideoFrame(
                        url = mediaUrl,
                        headers = authHeaders,
                        fraction = settings.videoThumbFraction,
                    )
                    if (frame != null && frame.isNotEmpty()) {
                        return frame
                    }
                }
            }
        }

        // 6. Plaintext image download and downsample to 360px JPEG
        if (item.isImage) {
            val mediaUrl = resolvePlaintextMediaUrl(
                serverId = server.id,
                serverBase = serverBase,
                api = api,
                normalizedPath = normalizedPath,
                sign = item.sign,
            )
            if (!mediaUrl.isNullOrBlank()) {
                val downloaded = try {
                    api.downloadData(mediaUrl, maxBytes = MAX_PLAINTEXT_IMAGE_BYTES)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.d("Thumb", "Image fetch failed for ${item.name}: ${e.message}")
                    null
                }
                if (downloaded != null && downloaded.isNotEmpty()) {
                    return downsampleToJpeg(downloaded, MAX_THUMB_DIMENSION, JPEG_QUALITY)
                }
            }
        }

        return null
    }

    private suspend fun <T> withGuardrailPeekPermit(block: suspend () -> T): T {
        val recommended = guardrailMonitor.currentPolicy().recommendedPeekConcurrency
        return when {
            recommended <= 1 -> lowPeekSemaphore.withPermit {
                cryptPeekSemaphore.withPermit { block() }
            }
            recommended == 2 -> mediumPeekSemaphore.withPermit {
                cryptPeekSemaphore.withPermit { block() }
            }
            else -> cryptPeekSemaphore.withPermit { block() }
        }
    }

    private suspend fun loadSiblingCover(
        server: ServerConfig,
        serverBase: String,
        api: OpenListApi,
        siblingCoverPath: String,
        cryptContext: CryptDirectContext?,
    ): ByteArray? {
        val normalizedSibling = PathUtils.normalizePath(siblingCoverPath)
        val siblingName = PathUtils.lastPathComponent(normalizedSibling).ifBlank { "cover.jpg" }

        if (cryptContext != null) {
            return withGuardrailPeekPermit {
                val session = proxyServer.createDirectSession(
                    context = cryptContext,
                    virtualOrRemotePath = normalizedSibling,
                    fileName = siblingName,
                    allowTailPrefetch = false,
                ) ?: return@withGuardrailPeekPermit null
                try {
                    val head = session.fetchDecryptedHeadBytes(CRYPT_HEAD_PEEK_BYTES)
                    HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(
                        headBytes = head,
                        maxPixelSize = MAX_THUMB_DIMENSION,
                        quality = JPEG_QUALITY,
                    )?.let { return@withGuardrailPeekPermit it }

                    val fullBytes = session.fetchDecryptedData(MAX_SIBLING_IMAGE_BYTES)
                    if (fullBytes.isNotEmpty()) {
                        prepareThumbnailBytes(fullBytes, allowSmallPassthrough = false)
                    } else {
                        null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.d("Thumb", "Crypt sibling cover failed: ${e::class.java.simpleName}")
                    null
                } finally {
                    session.invalidate()
                }
            }
        }

        val url = resolvePlaintextMediaUrl(
            serverId = server.id,
            serverBase = serverBase,
            api = api,
            normalizedPath = normalizedSibling,
            sign = "",
        ) ?: return null

        val downloaded = try {
            api.downloadData(url, maxBytes = MAX_SIBLING_IMAGE_BYTES)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.d("Thumb", "Sibling cover fetch failed for $siblingName: ${e.message}")
            null
        }
        return downloaded?.takeIf { it.isNotEmpty() }?.let { bytes ->
            prepareThumbnailBytes(bytes, allowSmallPassthrough = false)
        }
    }

    private suspend fun loadCryptThumbnail(
        cryptContext: CryptDirectContext,
        normalizedPath: String,
        item: OpenListObject,
        settings: AppSettings,
    ): ByteArray? {
        val policy = guardrailMonitor.currentPolicy()

        if (item.isImage || item.isAudio) {
            return withGuardrailPeekPermit {
                val session = proxyServer.createDirectSession(
                    context = cryptContext,
                    virtualOrRemotePath = normalizedPath,
                    fileName = item.name,
                    allowTailPrefetch = false,
                ) ?: return@withGuardrailPeekPermit null

                try {
                    val headBytes = session.fetchDecryptedHeadBytes(CRYPT_HEAD_PEEK_BYTES)
                    if (headBytes.isEmpty()) return@withGuardrailPeekPermit null

                    if (item.isImage) {
                        HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(
                            headBytes = headBytes,
                            maxPixelSize = MAX_THUMB_DIMENSION,
                            quality = JPEG_QUALITY,
                        )?.let { return@withGuardrailPeekPermit it }

                        val canFetchFull = policy.allowAggressiveGalleryPeeking &&
                            (item.size <= 0L || item.size <= MAX_CRYPT_FULL_IMAGE_BYTES)
                        if (canFetchFull) {
                            val fullBytes = session.fetchDecryptedData(MAX_CRYPT_FULL_IMAGE_BYTES)
                            if (fullBytes.isNotEmpty()) {
                                return@withGuardrailPeekPermit downsampleToJpeg(
                                    fullBytes,
                                    MAX_THUMB_DIMENSION,
                                    JPEG_QUALITY,
                                )
                            }
                        }
                        null
                    } else {
                        val cover = HeaderFirstThumbnailPeeker.extractAudioCoverArt(
                            headBytes = headBytes,
                            fileExtension = item.extension,
                        ) ?: return@withGuardrailPeekPermit null
                        prepareThumbnailBytes(cover, allowSmallPassthrough = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.d("Thumb", "Crypt head peek failed: ${e::class.java.simpleName}")
                    null
                } finally {
                    session.invalidate()
                }
            }
        }

        if (item.isVideo && settings.autoExtractVideoCover) {
            val ext = item.extension.lowercase(Locale.ROOT)
            if (ext in SUPPORTED_VIDEO_THUMB_EXTENSIONS) {
                val registered = proxyServer.registerSession(
                    context = cryptContext,
                    virtualOrRemotePath = normalizedPath,
                    fileName = item.name,
                    allowTailPrefetch = true,
                ) ?: return null
                return try {
                    extractVideoFrame(
                        url = registered.proxyUrl,
                        headers = emptyMap(),
                        fraction = settings.videoThumbFraction,
                    )
                } finally {
                    proxyServer.unregisterSession(registered.sessionId)
                }
            }
        }

        return null
    }

    private suspend fun resolvePlaintextMediaUrl(
        serverId: String,
        serverBase: String,
        api: OpenListApi,
        normalizedPath: String,
        sign: String,
    ): String? {
        val folderPassword = folderPasswordProvider?.invoke(serverId, normalizedPath).orEmpty()
        val rawUrl = try {
            api.getFile(normalizedPath, password = folderPassword).rawUrl
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }

        if (rawUrl.isNotBlank()) {
            PathUtils.resolveMediaUrl(rawUrl, serverBase)?.let { return it }
        }
        return PathUtils.directFileUrl(
            serverBase = serverBase,
            path = normalizedPath,
            sign = sign,
            proxy = false,
        )
    }

    private suspend fun extractVideoFrame(
        url: String,
        headers: Map<String, String>,
        fraction: Double,
    ): ByteArray? {
        if (Build.FINGERPRINT == null) return null

        return videoFrameSemaphore.withPermit {
            currentCoroutineContext().ensureActive()
            withTimeoutOrNull(VIDEO_FRAME_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    val retriever = MediaMetadataRetriever()
                    var frame: Bitmap? = null
                    var scaled: Bitmap? = null
                    try {
                        currentCoroutineContext().ensureActive()
                        retriever.setDataSource(url, headers)
                        currentCoroutineContext().ensureActive()
                        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull()
                            ?.coerceAtLeast(0L)
                            ?: 0L
                        val clampedFraction = fraction.coerceIn(0.0, 0.95)
                        val targetUs = if (durationMs > 0L) {
                            (durationMs * clampedFraction * 1_000.0).toLong().coerceAtLeast(0L)
                        } else {
                            DEFAULT_VIDEO_FRAME_US
                        }

                        frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(
                                targetUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                MAX_THUMB_DIMENSION,
                                MAX_THUMB_DIMENSION,
                            ) ?: run {
                                currentCoroutineContext().ensureActive()
                                retriever.getFrameAtTime(
                                    targetUs,
                                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                )
                            }
                        } else {
                            retriever.getFrameAtTime(
                                targetUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            )
                        } ?: run {
                            currentCoroutineContext().ensureActive()
                            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }

                        val decoded = frame ?: return@withContext null
                        val targetBitmap = scaleBitmapIfNeeded(decoded, MAX_THUMB_DIMENSION).also {
                            if (it !== decoded) scaled = it
                        }
                        compressBitmapToJpeg(targetBitmap, JPEG_QUALITY)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        AppLogger.d("Thumb", "Video frame extraction failed for ${AppLogger.safeUrlString(url)}: ${t.message}")
                        null
                    } finally {
                        if (scaled != null && scaled !== frame) {
                            runCatching { scaled?.recycle() }
                        }
                        if (frame != null) {
                            runCatching { frame?.recycle() }
                        }
                        runCatching { retriever.release() }
                    }
                }
            }
        }
    }

    private fun prepareThumbnailBytes(
        rawBytes: ByteArray,
        allowSmallPassthrough: Boolean,
    ): ByteArray? {
        if (rawBytes.isEmpty()) return null
        if (allowSmallPassthrough && rawBytes.size <= DIRECT_THUMB_PASSTHROUGH_BYTES) {
            return if (isDecodableImage(rawBytes)) rawBytes else null
        }
        return downsampleToJpeg(rawBytes, MAX_THUMB_DIMENSION, JPEG_QUALITY)
    }

    private fun isDecodableImage(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (Build.FINGERPRINT == null) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val isJpeg = b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF
            val isPng = b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47
            val isGif = b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38
            val isWebp = bytes.size >= 12 &&
                b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() &&
                bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
            val isBmp = b0 == 0x42 && b1 == 0x4D
            val isIsoBmff = bytes.size >= 12 &&
                bytes[4] == 0x66.toByte() && bytes[5] == 0x74.toByte() &&
                bytes[6] == 0x79.toByte() && bytes[7] == 0x70.toByte()
            return isJpeg || isPng || isGif || isWebp || isBmp || isIsoBmff
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            bounds.outWidth > 0 && bounds.outHeight > 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun downsampleToJpeg(
        imageBytes: ByteArray,
        maxDimension: Int,
        quality: Int,
    ): ByteArray? {
        if (imageBytes.isEmpty()) return null
        if (Build.FINGERPRINT == null) {
            return if (isDecodableImage(imageBytes)) imageBytes else null
        }

        var decoded: Bitmap? = null
        var transformed: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
            val outW = bounds.outWidth
            val outH = bounds.outHeight
            if (outW <= 0 || outH <= 0) return null

            var sampleSize = 1
            val maxSide = maxOf(outW, outH)
            while (maxSide / (sampleSize * 2) >= maxDimension) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            decoded = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts)
                ?: return null

            val orientation = readExifOrientation(imageBytes)
            val matrix = buildScaleAndOrientationMatrix(
                srcW = decoded.width,
                srcH = decoded.height,
                orientation = orientation,
                maxDimension = maxDimension,
            )
            val targetBitmap = if (!matrix.isIdentity) {
                transformed = Bitmap.createBitmap(
                    decoded,
                    0,
                    0,
                    decoded.width,
                    decoded.height,
                    matrix,
                    true,
                )
                transformed
            } else {
                decoded
            }

            compressBitmapToJpeg(targetBitmap, quality)
        } catch (_: Throwable) {
            null
        } finally {
            if (transformed != null && transformed !== decoded) {
                runCatching { transformed?.recycle() }
            }
            if (decoded != null) {
                runCatching { decoded?.recycle() }
            }
        }
    }

    private fun readExifOrientation(bytes: ByteArray): Int = runCatching {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun buildScaleAndOrientationMatrix(
        srcW: Int,
        srcH: Int,
        orientation: Int,
        maxDimension: Int,
    ): Matrix {
        val matrix = Matrix()
        val maxSide = maxOf(srcW, srcH)
        if (maxSide > maxDimension && maxSide > 0) {
            val scale = maxDimension.toFloat() / maxSide.toFloat()
            matrix.postScale(scale, scale)
        }
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        }
        return matrix
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val maxSide = maxOf(w, h)
        if (maxSide <= maxDimension || maxSide <= 0) return bitmap
        val scale = maxDimension.toFloat() / maxSide.toFloat()
        val targetW = (w * scale).toInt().coerceAtLeast(1)
        val targetH = (h * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun compressBitmapToJpeg(bitmap: Bitmap, quality: Int): ByteArray? {
        val out = ByteArrayOutputStream(16 * 1024)
        val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), out)
        if (!ok) return null
        val encoded = out.toByteArray()
        return encoded.takeIf { it.isNotEmpty() }
    }

    companion object {
        const val MAX_THUMB_DIMENSION: Int = 360
        const val JPEG_QUALITY: Int = 78
        const val CRYPT_HEAD_PEEK_BYTES: Long = 262_144L
        const val MAX_SERVER_THUMB_BYTES: Long = 8L * 1024L * 1024L
        const val MAX_PLAINTEXT_IMAGE_BYTES: Long = 12L * 1024L * 1024L
        const val MAX_CRYPT_FULL_IMAGE_BYTES: Long = 12L * 1024L * 1024L
        const val MAX_SIBLING_IMAGE_BYTES: Long = 12L * 1024L * 1024L

        private const val DIRECT_THUMB_PASSTHROUGH_BYTES: Int = 512 * 1024
        private const val DEFAULT_VIDEO_FRAME_US: Long = 1_000_000L
        private const val VIDEO_FRAME_TIMEOUT_MS: Long = 25_000L
        private const val MAX_CONCURRENT_VIDEO_FRAMES: Int = 4
        private const val MAX_CONCURRENT_CRYPT_PEEKS: Int = 4

        val SUPPORTED_VIDEO_THUMB_EXTENSIONS: Set<String> = setOf(
            "mp4", "mov", "m4v", "3gp", "mkv", "webm",
        )
    }
}
