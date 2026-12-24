package com.openlist.android.core.crypt

import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException

/**
 * Exception raised for Rclone Crypt header, size, or Poly1305 authentication failures.
 */
class CryptException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Pure Kotlin/JVM Rclone Crypt engine wrapping [RcloneCryptCore] with a synchronized
 * per-profile LRU key cache matching OpenList iOS v1.9.3 (`RcloneCryptEngine.swift`).
 */
class RcloneCryptEngine private constructor(
    val profile: CryptProfile,
    val keys: CryptKeyMaterial,
) {
    /**
     * Effective file suffix for `filename_encryption = off`:
     * empty -> `".bin"`, `"none"` (case-insensitive) -> `""`, otherwise trimmed literal suffix.
     */
    val effectiveEncryptedSuffix: String
        get() {
            val trimmed = profile.encryptedSuffix.trim()
            if (trimmed.isEmpty()) return ".bin"
            if (trimmed.equals("none", ignoreCase = true)) return ""
            return trimmed
        }

    private fun validatedEncodingMode(): String? {
        return when (val enc = profile.filenameEncoding.trim().lowercase(Locale.ROOT)) {
            "base32", "base64" -> enc
            else -> {
                AppLogger.w(
                    "Crypt",
                    "Unsupported filename_encoding=${profile.filenameEncoding} for mount=${profile.mountPath}"
                )
                null
            }
        }
    }

    /**
     * Encrypts a single path segment using this profile's configured encoding (`base32` or `base64`).
     */
    fun encryptSegment(plain: String): String? {
        if (plain.isEmpty()) return ""
        val encMode = validatedEncodingMode() ?: return null
        return RcloneCryptCore.encryptSegmentStandard(keys, plain, encMode)
    }

    /**
     * Decrypts a single path segment using this profile's configured encoding (`base32` or `base64`).
     */
    fun decryptSegment(enc: String): String? {
        if (enc.isEmpty()) return ""
        val encMode = validatedEncodingMode() ?: return null
        return RcloneCryptCore.decryptSegmentStandard(keys, enc, encMode)
    }

    /**
     * Decrypts a single directory entry name when browsing the raw encrypted remote folder.
     * Falls back to [segment] unchanged when the segment is not valid Crypt ciphertext or suffix.
     */
    fun decryptedObjectName(segment: String, isDir: Boolean): String {
        val mode = profile.filenameEncryption.trim().lowercase(Locale.ROOT)
        if (mode == "off") {
            if (isDir) return segment
            val suffix = effectiveEncryptedSuffix
            if (suffix.isNotEmpty() && segment.endsWith(suffix) && segment.length > suffix.length) {
                return segment.dropLast(suffix.length)
            }
            return segment
        }
        if (mode == "standard") {
            if (isDir && !profile.directoryNameEncryption) return segment
            return decryptSegment(segment) ?: segment
        }
        return segment
    }

    /**
     * Returns a fresh 80-byte copy of the scrypt-derived key material
     * (`dataKey(32) || nameKey(32) || nameTweak(16)`) for VaultIndex key derivation.
     * Callers MUST zero the returned byte array in a `finally` block after use.
     */
    fun deriveVaultIndexKeyMaterial(): ByteArray = keys.toCombined80Bytes()

    /**
     * Zeroes this engine's derived key material in memory.
     */
    fun wipeKeys() {
        keys.wipe()
    }

    /**
     * Returns a decrypted display label for a raw encrypted remote path's final component.
     */
    fun decryptedLastComponent(remotePath: String, isDir: Boolean = false): String? {
        val rel = profile.remoteRelativePath(remotePath) ?: return null
        if (rel.isEmpty()) return null
        val last = rel.split('/').lastOrNull { it.isNotEmpty() } ?: return null
        return decryptedObjectName(last, isDir = isDir)
    }

    /**
     * Maps a plaintext virtual path under `profile.mountPath` to the underlying encrypted remote path.
     * When [isDir] is `true`, the final segment is treated as a directory (no file suffix in `off`
     * mode, and respects [CryptProfile.directoryNameEncryption] in `standard` mode).
     */
    fun encryptedRemotePath(virtualPath: String, isDir: Boolean = false): String? {
        val rel = profile.relativePath(virtualPath) ?: return null
        if (rel.isEmpty()) return profile.normalizedRemotePath()
        val parts = rel.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return profile.normalizedRemotePath()

        val mode = profile.filenameEncryption.trim().lowercase(Locale.ROOT)
        val encParts: List<String> = when (mode) {
            "off" -> {
                val suffix = effectiveEncryptedSuffix
                parts.mapIndexed { idx, seg ->
                    if (!isDir && idx == parts.lastIndex) seg + suffix else seg
                }
            }
            "standard" -> {
                val list = ArrayList<String>(parts.size)
                for (idx in parts.indices) {
                    val seg = parts[idx]
                    val isFinalFile = !isDir && (idx == parts.lastIndex)
                    if (isFinalFile || profile.directoryNameEncryption) {
                        val encrypted = encryptSegment(seg) ?: return null
                        list.add(encrypted)
                    } else {
                        list.add(seg)
                    }
                }
                list
            }
            else -> {
                AppLogger.w("Crypt", "Unsupported filename_encryption mode=$mode")
                return null
            }
        }

        return PathUtils.join(profile.normalizedRemotePath(), encParts.joinToString("/"))
    }

    /**
     * Resolves either a virtual Crypt mount path (maps -> encrypted remote path) OR an already-raw
     * encrypted remote path (normalized as-is). When both prefixes match, the longer prefix wins
     * (ties favor `mountPath` over `remotePath`, matching iOS v1.9.3).
     */
    fun resolveEncryptedRemotePath(virtualPath: String, isDir: Boolean = false): String? {
        val hasMount = profile.relativePath(virtualPath) != null
        val hasRemote = profile.remoteRelativePath(virtualPath) != null
        if (hasMount && hasRemote) {
            val mountLen = profile.normalizedMountPath().length
            val remoteLen = profile.normalizedRemotePath().length
            return if (mountLen >= remoteLen) {
                encryptedRemotePath(virtualPath, isDir = isDir)
            } else {
                PathUtils.normalizePath(virtualPath)
            }
        }
        if (hasRemote) {
            return PathUtils.normalizePath(virtualPath)
        }
        if (hasMount) {
            return encryptedRemotePath(virtualPath, isDir = isDir)
        }
        return null
    }

    fun checkMagic(header: ByteArray): Boolean = RcloneCryptCore.checkMagic(header)

    fun decryptedSize(encryptedSize: Long): Long? = RcloneCryptCore.decryptedSize(encryptedSize)

    fun encryptedSize(plaintextSize: Long): Long = RcloneCryptCore.encryptedSize(plaintextSize)

    fun decryptBlock(headerNonce: ByteArray, blockIndex: Long, ciphertext: ByteArray): ByteArray? =
        RcloneCryptCore.decryptBlock(keys.dataKey, headerNonce, blockIndex, ciphertext)

    fun encryptBlock(headerNonce: ByteArray, blockIndex: Long, plaintext: ByteArray): ByteArray =
        RcloneCryptCore.encryptBlock(keys.dataKey, headerNonce, blockIndex, plaintext)

    /**
     * Streams and decrypts an Rclone Crypt file block-by-block into a sibling `.part` file,
     * verifying header magic and Poly1305 authentication on every block, then atomically renames
     * to [destFile]. Removes any temp/partial file on failure or cancellation.
     *
     * @return Total plaintext bytes written.
     */
    @Throws(IOException::class, CancellationException::class)
    fun decryptFile(
        sourceFile: File,
        destFile: File,
        shouldStop: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Long {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            throw CryptException("Encrypted source file not found: ${sourceFile.name}")
        }
        val encSize = sourceFile.length()
        val expectedPlaintextSize = decryptedSize(encSize)
            ?: throw CryptException("Invalid encrypted file size ($encSize)")

        val parentDir = destFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }

        val tempFile = File(
            parentDir ?: File("."),
            ".${destFile.name}.${UUID.randomUUID()}.part"
        )
        var completed = false

        try {
            FileInputStream(sourceFile).use { input ->
                val header = ByteArray(FILE_HEADER_SIZE)
                val headerRead = readUpTo(input, header, FILE_HEADER_SIZE)
                if (headerRead != FILE_HEADER_SIZE || !checkMagic(header)) {
                    throw CryptException("Invalid RCLONE crypt file header")
                }
                val headerNonce = header.copyOfRange(RcloneCryptCore.FILE_MAGIC_SIZE, FILE_HEADER_SIZE)

                val chunkBuf = ByteArray(BLOCK_SIZE)
                var blockIndex = 0L
                var written = 0L

                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        if (shouldStop() || Thread.currentThread().isInterrupted) {
                            throw CancellationException("Crypt file decryption cancelled")
                        }
                        val readBytes = readUpTo(input, chunkBuf, BLOCK_SIZE)
                        if (readBytes <= 0) break

                        val ciphertextChunk = if (readBytes == BLOCK_SIZE) {
                            chunkBuf
                        } else {
                            chunkBuf.copyOf(readBytes)
                        }
                        val plaintext = decryptBlock(headerNonce, blockIndex, ciphertextChunk)
                            ?: throw CryptException(
                                "Poly1305 verification failed at block #$blockIndex"
                            )
                        output.write(plaintext)
                        written += plaintext.size.toLong()
                        blockIndex += 1L
                        onProgress(written, expectedPlaintextSize)
                    }
                    output.flush()
                }

                if (written != expectedPlaintextSize) {
                    throw CryptException(
                        "Decrypted length mismatch ($written / $expectedPlaintextSize)"
                    )
                }

                moveAtomically(tempFile, destFile)
                completed = true
                onProgress(written, expectedPlaintextSize)
                return written
            }
        } finally {
            if (!completed) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    /**
     * Streams and encrypts [sourceFile] into an Rclone Crypt file at [destFile] via a sibling
     * `.part` file and atomic rename.
     *
     * @param headerNonce Optional 24-byte nonce (random when `null`).
     * @return Total encrypted bytes written.
     */
    @Throws(IOException::class)
    fun encryptFile(
        sourceFile: File,
        destFile: File,
        headerNonce: ByteArray? = null,
    ): Long {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            throw CryptException("Plaintext source file not found: ${sourceFile.name}")
        }
        val effectiveNonce = if (headerNonce != null) {
            require(headerNonce.size == FILE_NONCE_SIZE) {
                "headerNonce must be exactly $FILE_NONCE_SIZE bytes"
            }
            headerNonce.copyOf()
        } else {
            ByteArray(FILE_NONCE_SIZE).also { secureRandom.nextBytes(it) }
        }

        val parentDir = destFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }

        val tempFile = File(
            parentDir ?: File("."),
            ".${destFile.name}.${UUID.randomUUID()}.part"
        )
        var completed = false

        try {
            FileInputStream(sourceFile).use { input ->
                var totalWritten = 0L
                val plainBuf = ByteArray(BLOCK_DATA_SIZE)
                var blockIndex = 0L

                FileOutputStream(tempFile).use { output ->
                    val magic = RcloneCryptCore.FILE_MAGIC
                    output.write(magic)
                    output.write(effectiveNonce)
                    totalWritten += FILE_HEADER_SIZE.toLong()

                    while (true) {
                        val readBytes = readUpTo(input, plainBuf, BLOCK_DATA_SIZE)
                        if (readBytes <= 0) break

                        val plainChunk = if (readBytes == BLOCK_DATA_SIZE) {
                            plainBuf
                        } else {
                            plainBuf.copyOf(readBytes)
                        }
                        val encryptedChunk = encryptBlock(effectiveNonce, blockIndex, plainChunk)
                        output.write(encryptedChunk)
                        totalWritten += encryptedChunk.size.toLong()
                        blockIndex += 1L
                    }
                    output.flush()
                }

                moveAtomically(tempFile, destFile)
                completed = true
                return totalWritten
            }
        } finally {
            effectiveNonce.fill(0)
            if (!completed) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    companion object {
        const val BLOCK_HEADER_SIZE: Int = RcloneCryptCore.BLOCK_HEADER_SIZE
        const val BLOCK_DATA_SIZE: Int = RcloneCryptCore.BLOCK_DATA_SIZE
        const val BLOCK_SIZE: Int = RcloneCryptCore.BLOCK_SIZE
        const val FILE_HEADER_SIZE: Int = RcloneCryptCore.FILE_HEADER_SIZE
        const val FILE_NONCE_SIZE: Int = RcloneCryptCore.FILE_NONCE_SIZE
        const val MAX_CACHED_ENGINES: Int = 16

        private val secureRandom = SecureRandom()
        private val cacheLock = Any()
        private val engineCache = object : LinkedHashMap<String, RcloneCryptEngine>(
            MAX_CACHED_ENGINES,
            0.75f,
            true,
        ) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, RcloneCryptEngine>?,
            ): Boolean = size > MAX_CACHED_ENGINES
        }
        private val vaultKeyMaterialCache = object : LinkedHashMap<String, CryptKeyMaterial>(
            MAX_CACHED_ENGINES,
            0.75f,
            true,
        ) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CryptKeyMaterial>?,
            ): Boolean {
                if (size > MAX_CACHED_ENGINES) {
                    eldest?.value?.wipe()
                    return true
                }
                return false
            }
        }

        /**
         * Reveals an obfuscated credential ONLY when prefixed with `"___Obfuscated___"`.
         * Returns [raw] unchanged otherwise or if reveal fails.
         */
        fun revealIfNeeded(raw: String): String {
            if (!raw.startsWith(RcloneCryptCore.OBFUSCATED_PREFIX)) return raw
            return RcloneCryptCore.obscureReveal(raw) ?: raw
        }

        /**
         * Returns a cached or newly derived [RcloneCryptEngine] for [profile], [password], and [salt].
         */
        fun engine(
            profile: CryptProfile,
            password: String,
            salt: String,
        ): RcloneCryptEngine? {
            val revealedPw = revealIfNeeded(password)
            val revealedSalt = revealIfNeeded(salt)
            val cacheKey = makeCacheKey(profile, revealedPw, revealedSalt)

            synchronized(cacheLock) {
                engineCache[cacheKey]?.let { return it }
            }

            val keys = try {
                RcloneCryptCore.deriveKeys(revealedPw, revealedSalt)
            } catch (ex: Exception) {
                AppLogger.e("Crypt", "scrypt derive failed for mount=${profile.mountPath}: ${ex.message}")
                return null
            }

            val vaultCacheKey = makeVaultMaterialCacheKey(revealedPw, revealedSalt)
            val created = RcloneCryptEngine(profile = profile, keys = keys)
            synchronized(cacheLock) {
                engineCache[cacheKey]?.let { existing ->
                    keys.wipe()
                    return existing
                }
                engineCache[cacheKey] = created
                if (!vaultKeyMaterialCache.containsKey(vaultCacheKey)) {
                    vaultKeyMaterialCache[vaultCacheKey] = keys.deepCopy()
                }
            }
            return created
        }

        /**
         * Returns a fresh 80-byte copy of the `scrypt(N=16384, r=8, p=1)` key material
         * (`dataKey(32) || nameKey(32) || nameTweak(16)`) for [password] and [salt], using
         * the wipeable in-memory cache so repeated VaultIndex lookups avoid redundant scrypt runs.
         * Callers MUST zero the returned array in a `finally` block after use.
         */
        fun deriveVaultIndexKeyMaterial(password: String, salt: String): ByteArray {
            val revealedPw = revealIfNeeded(password)
            val revealedSalt = revealIfNeeded(salt)
            val cacheKey = makeVaultMaterialCacheKey(revealedPw, revealedSalt)

            synchronized(cacheLock) {
                vaultKeyMaterialCache[cacheKey]?.let { return it.toCombined80Bytes() }
            }

            val derived = RcloneCryptCore.deriveKeys(revealedPw, revealedSalt)
            val combined = derived.toCombined80Bytes()
            synchronized(cacheLock) {
                val existing = vaultKeyMaterialCache[cacheKey]
                if (existing != null) {
                    derived.wipe()
                } else {
                    vaultKeyMaterialCache[cacheKey] = derived
                }
            }
            return combined
        }

        /**
         * Clears the in-memory LRU engine and vault key-material caches and zeroes all derived
         * key byte arrays (`dataKey`, `nameKey`, `nameTweak`).
         */
        fun clearCache() {
            val enginesToWipe: List<RcloneCryptEngine>
            val vaultKeysToWipe: List<CryptKeyMaterial>
            synchronized(cacheLock) {
                enginesToWipe = engineCache.values.toList()
                engineCache.clear()
                vaultKeysToWipe = vaultKeyMaterialCache.values.toList()
                vaultKeyMaterialCache.clear()
            }
            for (engine in enginesToWipe) {
                engine.keys.wipe()
            }
            for (material in vaultKeysToWipe) {
                material.wipe()
            }
        }

        internal fun makeCacheKey(
            profile: CryptProfile,
            revealedPw: String,
            revealedSalt: String,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun feed(value: String) {
                val utf8 = value.toByteArray(Charsets.UTF_8)
                try {
                    val lenBuf = ByteArray(8)
                    val len = utf8.size.toLong()
                    for (i in 0 until 8) {
                        lenBuf[i] = ((len ushr (i * 8)) and 0xFFL).toByte()
                    }
                    digest.update(lenBuf)
                    if (utf8.isNotEmpty()) {
                        digest.update(utf8)
                    }
                } finally {
                    utf8.fill(0)
                }
            }

            feed(profile.id)
            feed(revealedPw)
            feed(revealedSalt)
            feed(profile.mountPath)
            feed(profile.remotePath)
            feed(profile.filenameEncryption)
            feed(if (profile.directoryNameEncryption) "1" else "0")
            feed(profile.filenameEncoding)
            feed(profile.encryptedSuffix)

            return bytesToLowerHex(digest.digest())
        }

        private fun makeVaultMaterialCacheKey(
            revealedPw: String,
            revealedSalt: String,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun feed(value: String) {
                val utf8 = value.toByteArray(Charsets.UTF_8)
                try {
                    val lenBuf = ByteArray(8)
                    val len = utf8.size.toLong()
                    for (i in 0 until 8) {
                        lenBuf[i] = ((len ushr (i * 8)) and 0xFFL).toByte()
                    }
                    digest.update(lenBuf)
                    if (utf8.isNotEmpty()) {
                        digest.update(utf8)
                    }
                } finally {
                    utf8.fill(0)
                }
            }
            feed(revealedPw)
            feed(revealedSalt)
            return bytesToLowerHex(digest.digest())
        }

        private fun readUpTo(input: InputStream, buffer: ByteArray, maxBytes: Int): Int {
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buffer, total, maxBytes - total)
                if (n < 0) break
                total += n
            }
            return total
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
            }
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
