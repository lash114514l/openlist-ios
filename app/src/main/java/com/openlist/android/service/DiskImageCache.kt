package com.openlist.android.service

import com.openlist.android.core.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Two-tier (48 MiB in-memory LRU + SHA-256 keyed disk) cache for thumbnail image bytes.
 */
class DiskImageCache(
    private val cacheDir: File,
    private val maxDiskBytes: Long = 200L * 1024L * 1024L,
    private val trimTargetBytes: Long = 150L * 1024L * 1024L,
) {
    private val memoryLock = Any()
    private val memoryCache = LinkedHashMap<String, ByteArray>(128, 0.75f, true)
    private var currentMemoryBytes: Long = 0L

    private val diskLock = Any()
    private val trimThrottleLock = Any()
    private var writesSinceTrim: Int = 0
    private var lastTrimMs: Long = 0L

    init {
        ensureCacheDir()
    }

    fun getMemoryOnly(key: String): ByteArray? = synchronized(memoryLock) {
        memoryCache[key]
    }

    fun get(key: String): ByteArray? {
        getMemoryOnly(key)?.let { return it }

        val file = diskFileForKey(key)
        if (!file.exists() || !file.isFile) return null
        val fileLen = file.length()
        if (fileLen <= 0L || fileLen > MAX_SINGLE_DISK_ENTRY_BYTES) {
            AppLogger.w("DiskImageCache", "Skipping invalid cached image size=$fileLen")
            runCatching { synchronized(diskLock) { if (file.exists()) file.delete() } }
            return null
        }

        val bytes = try {
            file.readBytes()
        } catch (ex: Exception) {
            AppLogger.w("DiskImageCache", "Failed reading cached image: ${ex.message}")
            return null
        }
        if (bytes.isEmpty()) return null

        putMemoryOnly(key, bytes)

        val now = System.currentTimeMillis()
        if (now - file.lastModified() > TOUCH_INTERVAL_MS) {
            runCatching { file.setLastModified(now) }
        }
        return bytes
    }

    fun putMemoryOnly(key: String, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_MEMORY_BYTES) return
        synchronized(memoryLock) {
            val previous = memoryCache.put(key, bytes)
            if (previous != null) {
                currentMemoryBytes = maxOf(0L, currentMemoryBytes - previous.size.toLong())
            }
            currentMemoryBytes += bytes.size.toLong()

            val iter = memoryCache.entries.iterator()
            while (currentMemoryBytes > MAX_MEMORY_BYTES && iter.hasNext()) {
                val eldest = iter.next()
                if (eldest.key == key && memoryCache.size == 1) break
                currentMemoryBytes = maxOf(0L, currentMemoryBytes - eldest.value.size.toLong())
                iter.remove()
            }
        }
    }

    fun clearMemory() {
        synchronized(memoryLock) {
            memoryCache.clear()
            currentMemoryBytes = 0L
        }
    }

    fun clearMemoryCache() {
        clearMemory()
    }

    suspend fun put(key: String, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        putMemoryOnly(key, bytes)
        if (bytes.size.toLong() > MAX_SINGLE_DISK_ENTRY_BYTES) return

        var writtenTarget: File? = null
        withContext(Dispatchers.IO) {
            ensureCacheDir()
            val target = diskFileForKey(key)
            val tmp = File(cacheDir, ".${target.name}.${UUID.randomUUID()}.tmp")
            try {
                tmp.writeBytes(bytes)
                synchronized(diskLock) {
                    ensureCacheDir()
                    moveAtomically(tmp, target)
                }
                writtenTarget = target
            } catch (ex: Exception) {
                AppLogger.w("DiskImageCache", "Failed writing disk image cache: ${ex.message}")
                runCatching { if (tmp.exists()) tmp.delete() }
            }
        }

        if (shouldTriggerTrim()) {
            trimIfNeededInternal(protectedFile = writtenTarget)
        }
    }

    fun remove(key: String) {
        synchronized(memoryLock) {
            memoryCache.remove(key)?.let { removed ->
                currentMemoryBytes = maxOf(0L, currentMemoryBytes - removed.size.toLong())
            }
        }
        val file = diskFileForKey(key)
        synchronized(diskLock) {
            runCatching { if (file.exists()) file.delete() }
        }
    }

    suspend fun clearAll() {
        clearMemory()
        withContext(Dispatchers.IO) {
            synchronized(diskLock) {
                cacheDir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                }
                ensureCacheDir()
            }
            synchronized(trimThrottleLock) {
                writesSinceTrim = 0
                lastTrimMs = System.currentTimeMillis()
            }
        }
    }

    suspend fun diskUsageBytes(): Long = withContext(Dispatchers.IO) {
        synchronized(diskLock) {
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

    suspend fun trimIfNeeded() {
        trimIfNeededInternal(protectedFile = null)
    }

    private suspend fun trimIfNeededInternal(protectedFile: File?) = withContext(Dispatchers.IO) {
        synchronized(diskLock) {
            val files = cacheDir.listFiles()
                ?.filter { it.isFile && !it.name.startsWith(".") }
                ?: return@synchronized
            if (files.isEmpty()) return@synchronized

            var total = 0L
            val entries = ArrayList<Triple<File, Long, Long>>(files.size)
            for (file in files) {
                val len = maxOf(0L, file.length())
                total += len
                entries.add(Triple(file, file.lastModified(), len))
            }
            if (total <= maxDiskBytes) return@synchronized

            val target = trimTargetBytes.coerceIn(0L, maxDiskBytes)
            val protectedPath = protectedFile?.let { runCatching { it.canonicalPath }.getOrNull() }
            entries.sortWith(
                compareBy<Triple<File, Long, Long>> { it.second }
                    .thenBy { it.first.name },
            )

            for ((file, _, size) in entries) {
                if (total <= target) break
                if (protectedPath != null && runCatching { file.canonicalPath }.getOrNull() == protectedPath) {
                    continue
                }
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    total = maxOf(0L, total - size)
                }
            }
        }
    }

    private fun shouldTriggerTrim(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(trimThrottleLock) {
            writesSinceTrim += 1
            val due = writesSinceTrim >= TRIM_WRITE_INTERVAL || (now - lastTrimMs) >= TRIM_TIME_INTERVAL_MS
            if (due) {
                writesSinceTrim = 0
                lastTrimMs = now
            }
            return due
        }
    }

    private fun diskFileForKey(key: String): File =
        File(cacheDir, "${sha256Hex(key)}.img")

    private fun ensureCacheDir() {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
    }

    companion object {
        const val MAX_MEMORY_BYTES: Long = 48L * 1024L * 1024L
        private const val MAX_SINGLE_DISK_ENTRY_BYTES: Long = 16L * 1024L * 1024L
        private const val TOUCH_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L
        private const val TRIM_WRITE_INTERVAL: Int = 20
        private const val TRIM_TIME_INTERVAL_MS: Long = 30_000L
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        internal fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            val out = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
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
            } catch (_: Exception) {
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
