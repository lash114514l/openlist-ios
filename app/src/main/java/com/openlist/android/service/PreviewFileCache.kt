package com.openlist.android.service

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.openlist.android.core.util.AppLogger
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.data.network.OpenListApiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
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
 * SHA-256 keyed LRU disk cache for downloaded document, PDF, web, and office previews,
 * supporting atomic `.part` streaming writes and [FileProvider] content URI sharing.
 */
class PreviewFileCache(
    private val cacheDir: File,
    private val maxBytes: Long = 150L * 1024L * 1024L,
    private val httpClient: OkHttpClient = OpenListApi.transferClient,
    private val cryptTempDir: File = File(cacheDir.parentFile ?: cacheDir, CRYPT_TEMP_DIR_NAME),
    private val shareExportDir: File = File(cacheDir.parentFile ?: cacheDir, SHARE_EXPORT_DIR_NAME),
) {
    private val ioLock = Any()
    private val cryptTmpLock = Any()

    val cryptTempDirectory: File
        get() = cryptTempDir

    val shareExportDirectory: File
        get() = shareExportDir

    init {
        ensureCacheDir()
        purgeCryptTempFiles()
        purgeShareExports()
    }

    fun existingFile(key: String, extension: String): File? = synchronized(ioLock) {
        val file = targetFile(key, extension)
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return@synchronized null
        }
        runCatching { file.setLastModified(System.currentTimeMillis()) }
        file
    }

    fun targetFile(key: String, extension: String): File {
        val hash = DiskImageCache.sha256Hex(key)
        val cleanExt = sanitizeExtension(extension)
        val name = if (cleanExt.isEmpty()) hash else "$hash.$cleanExt"
        return File(cacheDir, name)
    }

    suspend fun saveBytes(key: String, extension: String, bytes: ByteArray): File =
        withContext(Dispatchers.IO) {
            ensureCacheDir()
            val target = targetFile(key, extension)
            val part = File(cacheDir, ".${target.name}.${UUID.randomUUID()}.part")
            var moved = false
            try {
                FileOutputStream(part).use { out ->
                    out.write(bytes)
                    out.flush()
                }
                synchronized(ioLock) {
                    ensureCacheDir()
                    moveAtomically(part, target)
                    moved = true
                    trimLocked(protectedFile = target)
                }
                target
            } finally {
                if (!moved) {
                    runCatching { if (part.exists()) part.delete() }
                }
            }
        }

    suspend fun downloadToCache(
        key: String,
        extension: String,
        url: String,
        headers: Map<String, String>,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        existingFile(key, extension)?.let { cached ->
            val len = cached.length()
            onProgress(len, len)
            return@withContext cached
        }

        ensureCacheDir()
        val target = targetFile(key, extension)
        val part = File(cacheDir, ".${target.name}.${UUID.randomUUID()}.part")
        var moved = false

        val request = try {
            val requestBuilder = Request.Builder().url(url).get()
            for ((k, v) in headers) {
                requestBuilder.header(k, v)
            }
            requestBuilder.build()
        } catch (ex: IllegalArgumentException) {
            throw OpenListApiError.InvalidUrl(ex.message ?: "无效的预览文件地址")
        }

        try {
            coroutineScope {
                val call = httpClient.newCall(request)
                val completedNormally = AtomicBoolean(false)
                val cancelWatcher = launch(
                    context = Dispatchers.Unconfined,
                    start = CoroutineStart.UNDISPATCHED,
                ) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!completedNormally.get()) {
                            call.cancel()
                        }
                    }
                }

                try {
                    currentCoroutineContext().ensureActive()
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            throw OpenListApiError.HttpStatus(
                                response.code,
                                "预览文件下载失败 (HTTP ${response.code})",
                            )
                        }
                        val body = response.body
                            ?: throw OpenListApiError.NetworkError("预览文件响应体为空")
                        val total = body.contentLength().coerceAtLeast(0L)
                        val buffer = ByteArray(STREAM_BUFFER_SIZE)
                        var written = 0L
                        var lastEmitMs = 0L

                        body.byteStream().use { input ->
                            FileOutputStream(part).use { output ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    if (read > 0) {
                                        output.write(buffer, 0, read)
                                        written += read.toLong()
                                        val now = System.currentTimeMillis()
                                        if (now - lastEmitMs >= PROGRESS_INTERVAL_MS ||
                                            (total > 0L && written >= total)
                                        ) {
                                            lastEmitMs = now
                                            onProgress(written, total)
                                        }
                                    }
                                }
                                output.flush()
                            }
                        }
                        if (total > 0L && written < total) {
                            throw OpenListApiError.NetworkError(
                                "预览文件下载不完整 ($written / $total 字节)",
                            )
                        }
                        onProgress(written, if (total > 0L) total else written)
                        completedNormally.set(true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    throw OpenListApiError.NetworkError(e.message ?: "预览文件下载失败", e)
                } finally {
                    completedNormally.set(true)
                    cancelWatcher.cancel()
                }
            }

            synchronized(ioLock) {
                ensureCacheDir()
                moveAtomically(part, target)
                moved = true
                trimLocked(protectedFile = target)
            }
            target
        } finally {
            if (!moved) {
                runCatching { if (part.exists()) part.delete() }
            }
        }
    }

    fun contentUri(context: Context, file: File): Uri {
        if (isInsideDirectory(file, cryptTempDir)) {
            throw SecurityException("Refusing to export ephemeral crypt temp file via FileProvider")
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    /**
     * Sanitizes [rawName] to a safe leaf filename by stripping directory separators,
     * NUL/control bytes, traversal tokens (`..`), and leading dots.
     */
    fun sanitizeFileName(rawName: String): String = Companion.sanitizeFileName(rawName)

    /**
     * Allocates a unique ephemeral file path inside the non-exported `openlist_crypt_tmp` directory
     * strictly for in-app preview of decrypted Crypt files (never cached in persistent LRU storage).
     */
    fun createEphemeralCryptFile(displayName: String): File = synchronized(cryptTmpLock) {
        ensureCryptTempDir()
        val safeLeaf = Companion.sanitizeFileName(displayName)
        val candidate = File(cryptTempDir, "${UUID.randomUUID()}_$safeLeaf")
        val canonicalParent = cryptTempDir.canonicalFile
        val canonicalCandidate = candidate.canonicalFile
        if (canonicalCandidate.parentFile != canonicalParent) {
            throw SecurityException("Refusing to create ephemeral crypt file outside crypt-tmp directory")
        }
        canonicalCandidate
    }

    /**
     * Allocates a unique temporary export file inside the FileProvider-allowed `openlist_exports`
     * directory for explicit user-initiated sharing, cleaned up on lock scrub and cold start.
     */
    fun createShareExportFile(displayName: String): File = synchronized(cryptTmpLock) {
        ensureShareExportDir()
        val safeLeaf = Companion.sanitizeFileName(displayName)
        val candidate = File(shareExportDir, "${UUID.randomUUID()}_$safeLeaf")
        val canonicalParent = shareExportDir.canonicalFile
        val canonicalCandidate = candidate.canonicalFile
        if (canonicalCandidate.parentFile != canonicalParent) {
            throw SecurityException("Refusing to create share export file outside exports directory")
        }
        canonicalCandidate
    }

    /**
     * Deletes an ephemeral crypt preview or share export file created by this cache.
     */
    fun deleteEphemeralFile(file: File?) {
        if (file == null) return
        synchronized(cryptTmpLock) {
            if (!isInsideDirectory(file, cryptTempDir) && !isInsideDirectory(file, shareExportDir)) {
                return
            }
            runCatching {
                if (file.exists()) {
                    file.delete()
                }
            }
        }
    }

    /**
     * Deletes all decrypted ephemeral files under `openlist_crypt_tmp` (and staged share exports).
     * Invoked on AppLock scrub, cold start, and cache clear (AND-CORE-02, AND-UI-04).
     */
    fun purgeCryptTempFiles() {
        synchronized(cryptTmpLock) {
            if (cryptTempDir.exists()) {
                cryptTempDir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                }
            }
            if (shareExportDir.exists()) {
                shareExportDir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                }
            }
        }
    }

    fun purgeShareExports() {
        synchronized(cryptTmpLock) {
            if (shareExportDir.exists()) {
                shareExportDir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                }
            }
        }
    }

    suspend fun diskUsageBytes(): Long = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val files = cacheDir.listFiles() ?: return@synchronized 0L
            var total = 0L
            for (file in files) {
                if (file.isFile && !file.name.startsWith(".")) {
                    total += maxOf(0L, file.length())
                }
            }
            total
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            cacheDir.listFiles()?.forEach { child ->
                runCatching { child.deleteRecursively() }
            }
            ensureCacheDir()
        }
        purgeCryptTempFiles()
    }

    private fun trimLocked(protectedFile: File?) {
        val files = cacheDir.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?: return
        if (files.isEmpty()) return

        var total = 0L
        val entries = ArrayList<Triple<File, Long, Long>>(files.size)
        for (file in files) {
            val len = maxOf(0L, file.length())
            total += len
            entries.add(Triple(file, file.lastModified(), len))
        }
        if (total <= maxBytes) return

        val trimTarget = (maxBytes * 3L) / 4L
        val protectedPath = protectedFile?.canonicalPath
        entries.sortWith(
            compareBy<Triple<File, Long, Long>> { it.second }
                .thenBy { it.first.name },
        )

        for ((file, _, size) in entries) {
            if (total <= trimTarget) break
            if (protectedPath != null && runCatching { file.canonicalPath }.getOrNull() == protectedPath) {
                continue
            }
            if (runCatching { file.delete() }.getOrDefault(false)) {
                total = maxOf(0L, total - size)
            }
        }
    }

    private fun ensureCacheDir() {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
    }

    private fun ensureCryptTempDir() {
        if (!cryptTempDir.exists()) {
            cryptTempDir.mkdirs()
        }
    }

    private fun ensureShareExportDir() {
        if (!shareExportDir.exists()) {
            shareExportDir.mkdirs()
        }
    }

    private fun isInsideDirectory(file: File, dir: File): Boolean {
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return false
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return false
        val prefix = canonicalDir.path.trimEnd(File.separatorChar) + File.separatorChar
        return canonicalFile.path.startsWith(prefix)
    }

    private fun sanitizeExtension(extension: String): String =
        extension.trim()
            .trimStart('.')
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]"), "")
            .take(16)

    companion object {
        const val CRYPT_TEMP_DIR_NAME: String = "openlist_crypt_tmp"
        const val SHARE_EXPORT_DIR_NAME: String = "openlist_exports"
        private const val STREAM_BUFFER_SIZE: Int = 32 * 1024
        private const val PROGRESS_INTERVAL_MS: Long = 120L
        private const val MAX_SAFE_FILENAME_LEN: Int = 128

        fun sanitizeFileName(rawName: String): String {
            val leaf = rawName
                .replace('\u0000', '_')
                .replace('\\', '/')
                .substringAfterLast('/')
                .trim()
            val cleaned = buildString(leaf.length) {
                for (ch in leaf) {
                    if (ch.code < 0x20 || ch.code == 0x7F) continue
                    when (ch) {
                        '/', '\\', ':', '*', '?', '"', '<', '>', '|' -> append('_')
                        else -> append(ch)
                    }
                }
            }
            var collapsed = cleaned
            while (collapsed.contains("..")) {
                collapsed = collapsed.replace("..", "_")
            }
            collapsed = collapsed.trim().trimStart('.')
            if (collapsed.isEmpty() || collapsed == "." || collapsed == "..") {
                return "preview.bin"
            }
            if (collapsed.length <= MAX_SAFE_FILENAME_LEN) {
                return collapsed
            }
            val dotIdx = collapsed.lastIndexOf('.')
            if (dotIdx > 0 && collapsed.length - dotIdx <= 16) {
                val ext = collapsed.substring(dotIdx)
                val stemMax = (MAX_SAFE_FILENAME_LEN - ext.length).coerceAtLeast(1)
                return collapsed.substring(0, stemMax) + ext
            }
            return collapsed.take(MAX_SAFE_FILENAME_LEN)
        }

        private fun moveAtomically(source: File, target: File) {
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
            } catch (ex: Exception) {
                AppLogger.w("PreviewFileCache", "Atomic move fallback copy: ${ex.message}")
                Files.copy(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                source.delete()
            }
        }
    }
}
