package com.openlist.android.core.crypt

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.generators.SCrypt
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV

/**
 * Derived Rclone Crypt key schedule (80 bytes total from scrypt(N=16384, r=8, p=1)):
 * - [dataKey]: 32-byte XSalsa20-Poly1305 key for file block encryption/decryption
 * - [nameKey]: 32-byte AES-256-EME key for standard filename encryption/decryption
 * - [nameTweak]: 16-byte AES-256-EME tweak
 */
data class CryptKeyMaterial(
    val dataKey: ByteArray,
    val nameKey: ByteArray,
    val nameTweak: ByteArray,
) {
    fun wipe() {
        dataKey.fill(0)
        nameKey.fill(0)
        nameTweak.fill(0)
    }

    /**
     * Returns a fresh 80-byte concatenation (`dataKey(32) || nameKey(32) || nameTweak(16)`).
     * Callers must zero the returned array in a `finally` block after use.
     */
    fun toCombined80Bytes(): ByteArray {
        val out = ByteArray(dataKey.size + nameKey.size + nameTweak.size)
        System.arraycopy(dataKey, 0, out, 0, dataKey.size)
        System.arraycopy(nameKey, 0, out, dataKey.size, nameKey.size)
        System.arraycopy(nameTweak, 0, out, dataKey.size + nameKey.size, nameTweak.size)
        return out
    }

    /**
     * Returns a deep copy of all three key arrays so caches can be wiped independently.
     */
    fun deepCopy(): CryptKeyMaterial = CryptKeyMaterial(
        dataKey = dataKey.copyOf(),
        nameKey = nameKey.copyOf(),
        nameTweak = nameTweak.copyOf(),
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CryptKeyMaterial) return false
        return MessageDigest.isEqual(dataKey, other.dataKey) &&
            MessageDigest.isEqual(nameKey, other.nameKey) &&
            MessageDigest.isEqual(nameTweak, other.nameTweak)
    }

    override fun hashCode(): Int {
        var result = dataKey.contentHashCode()
        result = 31 * result + nameKey.contentHashCode()
        result = 31 * result + nameTweak.contentHashCode()
        return result
    }

    override fun toString(): String =
        "CryptKeyMaterial(dataKey=${dataKey.size}B, nameKey=${nameKey.size}B, nameTweak=${nameTweak.size}B)"
}

/**
 * Pure Kotlin/JVM implementation of the Rclone Crypt specification matching upstream Rclone
 * and OpenList iOS v1.9.3 (`RcloneCryptCore.c`) byte-for-byte.
 */
object RcloneCryptCore {
    const val FILE_MAGIC_SIZE: Int = 8
    const val FILE_NONCE_SIZE: Int = 24
    const val FILE_HEADER_SIZE: Int = 32
    const val BLOCK_HEADER_SIZE: Int = 16
    const val BLOCK_DATA_SIZE: Int = 65536
    const val BLOCK_SIZE: Int = 65552
    const val OBFUSCATED_PREFIX: String = "___Obfuscated___"

    private const val SCRYPT_N: Int = 16384
    private const val SCRYPT_R: Int = 8
    private const val SCRYPT_P: Int = 1
    private const val DERIVED_KEY_LEN: Int = 80
    private const val MAX_EME_PADDED_BYTES: Int = 2048
    private const val MAX_EME_BLOCKS: Int = 128

    private val FILE_MAGIC_INTERNAL: ByteArray = byteArrayOf(
        0x52, 0x43, 0x4C, 0x4F, 0x4E, 0x45, 0x00, 0x00
    )

    private val RCLONE_OBSCURE_KEY_INTERNAL: ByteArray = byteArrayOf(
        0x9c.toByte(), 0x93.toByte(), 0x5b.toByte(), 0x48.toByte(),
        0x73.toByte(), 0x0a.toByte(), 0x55.toByte(), 0x4d.toByte(),
        0x6b.toByte(), 0xfd.toByte(), 0x7c.toByte(), 0x63.toByte(),
        0xc8.toByte(), 0x86.toByte(), 0xa9.toByte(), 0x2b.toByte(),
        0xd3.toByte(), 0x90.toByte(), 0x19.toByte(), 0x8e.toByte(),
        0xb8.toByte(), 0x12.toByte(), 0x8a.toByte(), 0xfb.toByte(),
        0xf4.toByte(), 0xde.toByte(), 0x16.toByte(), 0x2b.toByte(),
        0x8b.toByte(), 0x95.toByte(), 0xf6.toByte(), 0x38.toByte(),
    )

    private val RCLONE_DEFAULT_SALT_INTERNAL: ByteArray = byteArrayOf(
        0xa8.toByte(), 0x0d.toByte(), 0xf4.toByte(), 0x3a.toByte(),
        0x8f.toByte(), 0xbd.toByte(), 0x03.toByte(), 0x08.toByte(),
        0xa7.toByte(), 0xca.toByte(), 0xb8.toByte(), 0x3e.toByte(),
        0x58.toByte(), 0x1f.toByte(), 0x86.toByte(), 0xb1.toByte(),
    )

    val FILE_MAGIC: ByteArray
        get() = FILE_MAGIC_INTERNAL.copyOf()

    val RCLONE_OBSCURE_KEY: ByteArray
        get() = RCLONE_OBSCURE_KEY_INTERNAL.copyOf()

    val RCLONE_DEFAULT_SALT: ByteArray
        get() = RCLONE_DEFAULT_SALT_INTERNAL.copyOf()

    private const val BASE32HEX_LOWER: String = "0123456789abcdefghijklmnopqrstuv"
    private const val BASE64URL_ALPHABET: String =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val secureRandom = SecureRandom()

    /**
     * Reveals an Rclone-obscured password or salt string.
     * Strips `"___Obfuscated___"` if present, performs lenient Base64url decoding,
     * and decrypts using AES-256-CTR with [RCLONE_OBSCURE_KEY] and `raw[0..15]` as IV.
     */
    fun obscureReveal(obfuscated: String): String? {
        val stripped = if (obfuscated.startsWith(OBFUSCATED_PREFIX)) {
            obfuscated.substring(OBFUSCATED_PREFIX.length)
        } else {
            obfuscated
        }
        if (stripped.isEmpty()) return ""

        val raw = base64UrlDecodeLenient(stripped) ?: return null
        if (raw.size < 16) {
            raw.fill(0)
            return null
        }

        val iv = raw.copyOfRange(0, 16)
        val ciphertext = raw.copyOfRange(16, raw.size)
        return try {
            if (ciphertext.isEmpty()) {
                ""
            } else {
                val cipher = Cipher.getInstance("AES/CTR/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(RCLONE_OBSCURE_KEY_INTERNAL, "AES"),
                    IvParameterSpec(iv)
                )
                val plainBytes = cipher.doFinal(ciphertext)
                try {
                    String(plainBytes, Charsets.UTF_8)
                } finally {
                    plainBytes.fill(0)
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            raw.fill(0)
            iv.fill(0)
            ciphertext.fill(0)
        }
    }

    /**
     * Obscures a plaintext string using Rclone's AES-256-CTR obscure scheme (without prefix).
     * If [iv] is provided it must be exactly 16 bytes; otherwise 16 random bytes are generated.
     */
    fun obscure(plain: String, iv: ByteArray? = null): String {
        val effectiveIv = if (iv != null) {
            require(iv.size == 16) { "Obscure IV must be exactly 16 bytes" }
            iv.copyOf()
        } else {
            ByteArray(16).also { secureRandom.nextBytes(it) }
        }
        val plainBytes = plain.toByteArray(Charsets.UTF_8)
        return try {
            val encrypted = if (plainBytes.isEmpty()) {
                ByteArray(0)
            } else {
                val cipher = Cipher.getInstance("AES/CTR/NoPadding")
                cipher.init(
                    Cipher.ENCRYPT_MODE,
                    SecretKeySpec(RCLONE_OBSCURE_KEY_INTERNAL, "AES"),
                    IvParameterSpec(effectiveIv)
                )
                cipher.doFinal(plainBytes)
            }
            val combined = ByteArray(16 + encrypted.size)
            System.arraycopy(effectiveIv, 0, combined, 0, 16)
            if (encrypted.isNotEmpty()) {
                System.arraycopy(encrypted, 0, combined, 16, encrypted.size)
            }
            base64UrlEncode(combined)
        } finally {
            effectiveIv.fill(0)
            plainBytes.fill(0)
        }
    }

    /**
     * Derives the 80-byte Rclone Crypt key material (`dataKey(32)`, `nameKey(32)`, `nameTweak(16)`).
     * Empty password yields 80 zero bytes (bypassing scrypt); empty salt uses [RCLONE_DEFAULT_SALT].
     */
    fun deriveKeys(password: String, salt: String): CryptKeyMaterial {
        if (password.isEmpty()) {
            return CryptKeyMaterial(
                dataKey = ByteArray(32),
                nameKey = ByteArray(32),
                nameTweak = ByteArray(16),
            )
        }
        val pwBytes = password.toByteArray(Charsets.UTF_8)
        val saltBytes = if (salt.isEmpty()) {
            RCLONE_DEFAULT_SALT_INTERNAL
        } else {
            salt.toByteArray(Charsets.UTF_8)
        }
        val derived = try {
            SCrypt.generate(pwBytes, saltBytes, SCRYPT_N, SCRYPT_R, SCRYPT_P, DERIVED_KEY_LEN)
        } finally {
            pwBytes.fill(0)
            if (saltBytes !== RCLONE_DEFAULT_SALT_INTERNAL) {
                saltBytes.fill(0)
            }
        }
        return try {
            CryptKeyMaterial(
                dataKey = derived.copyOfRange(0, 32),
                nameKey = derived.copyOfRange(32, 64),
                nameTweak = derived.copyOfRange(64, 80),
            )
        } finally {
            derived.fill(0)
        }
    }

    /**
     * Little-endian GF(2^128) doubling used by Halevi-Rogaway EME with reduction polynomial 0x87
     * when the MSB of byte 15 (`input[15] & 0x80`) is set.
     */
    fun emeMultByTwo(input: ByteArray): ByteArray {
        require(input.size == 16) { "EME block must be 16 bytes" }
        val out = ByteArray(16)
        val b0 = input[0].toInt() and 0xFF
        val b15 = input[15].toInt() and 0xFF
        var first = (b0 shl 1) and 0xFF
        if ((b15 and 0x80) != 0) {
            first = first xor 0x87
        }
        out[0] = first.toByte()
        for (j in 1 until 16) {
            val cur = input[j].toInt() and 0xFF
            val prev = input[j - 1].toInt() and 0xFF
            out[j] = (((cur shl 1) + (prev ushr 7)) and 0xFF).toByte()
        }
        return out
    }

    /**
     * Halevi-Rogaway AES-256-EME encryption over a 16-byte-aligned padded plaintext (16..2048 bytes).
     */
    fun emeEncrypt(nameKey: ByteArray, tweak: ByteArray, plaintextPadded: ByteArray): ByteArray {
        require(nameKey.size == 32) { "EME nameKey must be 32 bytes" }
        require(tweak.size == 16) { "EME tweak must be 16 bytes" }
        require(plaintextPadded.isNotEmpty() && plaintextPadded.size % 16 == 0) {
            "EME plaintext must be a non-empty multiple of 16 bytes"
        }
        val m = plaintextPadded.size / 16
        require(m <= MAX_EME_BLOCKS) { "EME input exceeds 128 blocks (2048 bytes)" }

        val keySpec = SecretKeySpec(nameKey, "AES")
        val encCipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, keySpec)
        }

        val lTable = buildEmeLTable(encCipher, m)
        val ct = ByteArray(plaintextPadded.size)
        val blockBuf = ByteArray(16)

        for (j in 0 until m) {
            xorBlock(plaintextPadded, j * 16, lTable[j], 0, blockBuf)
            encCipher.update(blockBuf, 0, 16, ct, j * 16)
        }

        val mp = ByteArray(16)
        xorBlock(ct, 0, tweak, 0, mp)
        for (j in 1 until m) {
            xorBlockInPlace(mp, ct, j * 16)
        }

        val mc = ByteArray(16)
        encCipher.update(mp, 0, 16, mc, 0)

        var mMask = ByteArray(16)
        xorBlock(mp, 0, mc, 0, mMask)
        for (j in 1 until m) {
            mMask = emeMultByTwo(mMask)
            xorSliceInPlace(ct, j * 16, mMask)
        }

        val ccc1 = ByteArray(16)
        xorBlock(mc, 0, tweak, 0, ccc1)
        for (j in 1 until m) {
            xorBlockInPlace(ccc1, ct, j * 16)
        }
        System.arraycopy(ccc1, 0, ct, 0, 16)

        for (j in 0 until m) {
            encCipher.update(ct, j * 16, 16, blockBuf, 0)
            xorBlock(blockBuf, 0, lTable[j], 0, ct, j * 16)
        }

        return ct
    }

    /**
     * Halevi-Rogaway AES-256-EME decryption over a 16-byte-aligned ciphertext (16..2048 bytes).
     * Builds `LTable[0..m-1]` strictly with AES-256-ENC.
     */
    fun emeDecrypt(nameKey: ByteArray, tweak: ByteArray, ciphertext: ByteArray): ByteArray {
        require(nameKey.size == 32) { "EME nameKey must be 32 bytes" }
        require(tweak.size == 16) { "EME tweak must be 16 bytes" }
        require(ciphertext.isNotEmpty() && ciphertext.size % 16 == 0) {
            "EME ciphertext must be a non-empty multiple of 16 bytes"
        }
        val m = ciphertext.size / 16
        require(m <= MAX_EME_BLOCKS) { "EME input exceeds 128 blocks (2048 bytes)" }

        val keySpec = SecretKeySpec(nameKey, "AES")
        val encCipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, keySpec)
        }
        val decCipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, keySpec)
        }

        val lTable = buildEmeLTable(encCipher, m)
        val pt = ByteArray(ciphertext.size)
        val blockBuf = ByteArray(16)

        for (j in 0 until m) {
            xorBlock(ciphertext, j * 16, lTable[j], 0, blockBuf)
            decCipher.update(blockBuf, 0, 16, pt, j * 16)
        }

        val mc = ByteArray(16)
        xorBlock(pt, 0, tweak, 0, mc)
        for (j in 1 until m) {
            xorBlockInPlace(mc, pt, j * 16)
        }

        val mp = ByteArray(16)
        decCipher.update(mc, 0, 16, mp, 0)

        var mMask = ByteArray(16)
        xorBlock(mp, 0, mc, 0, mMask)
        for (j in 1 until m) {
            mMask = emeMultByTwo(mMask)
            xorSliceInPlace(pt, j * 16, mMask)
        }

        val ppp1 = ByteArray(16)
        xorBlock(mp, 0, tweak, 0, ppp1)
        for (j in 1 until m) {
            xorBlockInPlace(ppp1, pt, j * 16)
        }
        System.arraycopy(ppp1, 0, pt, 0, 16)

        for (j in 0 until m) {
            decCipher.update(pt, j * 16, 16, blockBuf, 0)
            xorBlock(blockBuf, 0, lTable[j], 0, pt, j * 16)
        }

        return pt
    }

    /**
     * RFC 4648 Section 7 Base32hex encoding (lowercase, no `=` padding).
     */
    fun base32HexEncode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder((bytes.size * 8 + 4) / 5)
        var buf = 0
        var bits = 0
        for (b in bytes) {
            buf = (buf shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out.append(BASE32HEX_LOWER[(buf ushr bits) and 0x1F])
            }
        }
        if (bits > 0) {
            out.append(BASE32HEX_LOWER[(buf shl (5 - bits)) and 0x1F])
        }
        return out.toString()
    }

    /**
     * Strict canonical RFC 4648 Section 7 Base32hex decoding (case-insensitive, no `=` padding).
     * Rejects `=`, invalid characters, leftover `bits >= 5`, or non-zero trailing pad bits.
     */
    fun base32HexDecode(str: String): ByteArray? {
        if (str.isEmpty()) return ByteArray(0)
        val out = ByteArray((str.length * 5) / 8)
        var pos = 0
        var buf = 0
        var bits = 0
        for (ch in str) {
            val v = when (ch) {
                in '0'..'9' -> ch - '0'
                in 'a'..'v' -> ch - 'a' + 10
                in 'A'..'V' -> ch - 'A' + 10
                else -> return null
            }
            buf = (buf shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                if (pos >= out.size) return null
                out[pos++] = ((buf ushr bits) and 0xFF).toByte()
            }
        }
        if (bits >= 5) return null
        if (bits > 0 && (buf and ((1 shl bits) - 1)) != 0) return null
        return if (pos == out.size) out else out.copyOf(pos)
    }

    /**
     * RFC 4648 Section 5 Base64url encoding (no `=` padding).
     */
    fun base64UrlEncode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder((bytes.size * 8 + 5) / 6)
        var buf = 0
        var bits = 0
        for (b in bytes) {
            buf = (buf shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 6) {
                bits -= 6
                out.append(BASE64URL_ALPHABET[(buf ushr bits) and 0x3F])
            }
        }
        if (bits > 0) {
            out.append(BASE64URL_ALPHABET[(buf shl (6 - bits)) and 0x3F])
        }
        return out.toString()
    }

    /**
     * Strict RFC 4648 Section 5 Base64url decoding (no `=` padding).
     * Rejects `+`, `/`, `=`, whitespace, invalid characters, leftover `bits >= 6`,
     * or non-zero trailing pad bits.
     */
    fun base64UrlDecode(str: String): ByteArray? {
        if (str.isEmpty()) return ByteArray(0)
        val out = ByteArray((str.length * 6) / 8)
        var pos = 0
        var buf = 0
        var bits = 0
        for (ch in str) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '-' -> 62
                '_' -> 63
                else -> return null
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                if (pos >= out.size) return null
                out[pos++] = ((buf ushr bits) and 0xFF).toByte()
            }
        }
        if (bits >= 6) return null
        if (bits > 0 && (buf and ((1 shl bits) - 1)) != 0) return null
        return if (pos == out.size) out else out.copyOf(pos)
    }

    /**
     * Encrypts a single path segment using Rclone `standard` filename encryption
     * (PKCS#7 padding 1..16 up to 2048 B -> AES-256-EME -> base32hex or base64url).
     */
    fun encryptSegmentStandard(
        keys: CryptKeyMaterial,
        plainSegment: String,
        encoding: String = "base32",
    ): String? {
        if (plainSegment.isEmpty()) return ""
        val encMode = encoding.trim().lowercase()
        if (encMode != "base32" && encMode != "base64") return null

        val plainBytes = plainSegment.toByteArray(Charsets.UTF_8)
        val pad = 16 - (plainBytes.size % 16)
        val paddedLen = plainBytes.size + pad
        if (paddedLen > MAX_EME_PADDED_BYTES) {
            plainBytes.fill(0)
            return null
        }

        val padded = ByteArray(paddedLen)
        System.arraycopy(plainBytes, 0, padded, 0, plainBytes.size)
        padded.fill(pad.toByte(), plainBytes.size, paddedLen)

        return try {
            val encrypted = emeEncrypt(keys.nameKey, keys.nameTweak, padded)
            if (encMode == "base64") {
                base64UrlEncode(encrypted)
            } else {
                base32HexEncode(encrypted)
            }
        } catch (_: Exception) {
            null
        } finally {
            plainBytes.fill(0)
            padded.fill(0)
        }
    }

    /**
     * Decrypts a single path segment using Rclone `standard` filename encryption.
     * Enforces strict canonical decoding, strict PKCS#7 unpadding, and valid UTF-8 output.
     */
    fun decryptSegmentStandard(
        keys: CryptKeyMaterial,
        encSegment: String,
        encoding: String = "base32",
    ): String? {
        if (encSegment.isEmpty()) return ""
        val encMode = encoding.trim().lowercase()
        val decoded = when (encMode) {
            "base32" -> base32HexDecode(encSegment)
            "base64" -> base64UrlDecode(encSegment)
            else -> return null
        } ?: return null

        if (decoded.isEmpty() || decoded.size % 16 != 0 || decoded.size > MAX_EME_PADDED_BYTES) {
            return null
        }

        val padded = try {
            emeDecrypt(keys.nameKey, keys.nameTweak, decoded)
        } catch (_: Exception) {
            return null
        }

        return try {
            val pad = padded[padded.size - 1].toInt() and 0xFF
            if (pad == 0 || pad > 16 || pad > padded.size) return null
            for (i in 0 until pad) {
                if ((padded[padded.size - 1 - i].toInt() and 0xFF) != pad) {
                    return null
                }
            }
            val ptLen = padded.size - pad
            if (ptLen <= 0) return null

            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(padded, 0, ptLen)).toString()
        } catch (_: CharacterCodingException) {
            null
        } finally {
            padded.fill(0)
        }
    }

    /**
     * Verifies the 8-byte Rclone Crypt file header magic (`RCLONE\0\0`).
     */
    fun checkMagic(header: ByteArray): Boolean {
        if (header.size < FILE_MAGIC_SIZE) return false
        for (i in 0 until FILE_MAGIC_SIZE) {
            if (header[i] != FILE_MAGIC_INTERNAL[i]) return false
        }
        return true
    }

    /**
     * Computes exact plaintext byte size from an encrypted Rclone Crypt file size.
     * Returns `null` if `< 32` bytes or if the trailing block residue is in `1..16` bytes.
     */
    fun decryptedSize(encryptedSize: Long): Long? {
        if (encryptedSize < FILE_HEADER_SIZE) return null
        val body = encryptedSize - FILE_HEADER_SIZE
        if (body == 0L) return 0L
        val blocks = body / BLOCK_SIZE
        val residue = body % BLOCK_SIZE
        if (residue == 0L) {
            return blocks * BLOCK_DATA_SIZE
        }
        if (residue <= BLOCK_HEADER_SIZE) {
            return null
        }
        return blocks * BLOCK_DATA_SIZE + (residue - BLOCK_HEADER_SIZE)
    }

    /**
     * Computes exact encrypted Rclone Crypt file size for a given non-negative [plaintextSize].
     */
    fun encryptedSize(plaintextSize: Long): Long {
        require(plaintextSize >= 0L) { "Plaintext size must be non-negative" }
        if (plaintextSize == 0L) return FILE_HEADER_SIZE.toLong()
        val blocks = plaintextSize / BLOCK_DATA_SIZE
        val residue = plaintextSize % BLOCK_DATA_SIZE
        val body = blocks * BLOCK_SIZE + if (residue == 0L) 0L else (BLOCK_HEADER_SIZE + residue)
        return FILE_HEADER_SIZE.toLong() + body
    }

    /**
     * Little-endian 192-bit addition of unsigned 64-bit [blockIndex] to a 24-byte [headerNonce].
     */
    fun nonceAddU64(headerNonce: ByteArray, blockIndex: Long): ByteArray {
        require(headerNonce.size == FILE_NONCE_SIZE) { "Header nonce must be 24 bytes" }
        val out = headerNonce.copyOf()
        var add = blockIndex
        var carry = 0
        for (i in 0 until 8) {
            carry += (out[i].toInt() and 0xFF) + (add and 0xFFL).toInt()
            out[i] = (carry and 0xFF).toByte()
            carry = carry ushr 8
            add = add ushr 8
        }
        var i = 8
        while (i < FILE_NONCE_SIZE && carry != 0) {
            carry += out[i].toInt() and 0xFF
            out[i] = (carry and 0xFF).toByte()
            carry = carry ushr 8
            i++
        }
        return out
    }

    /**
     * Authenticates and decrypts a single Rclone Crypt ciphertext block (`16B Poly1305 tag || payload`)
     * using NaCl XSalsa20-Poly1305 (`secretbox_open_easy`).
     * Returns `null` on invalid lengths or Poly1305 authentication failure.
     */
    fun decryptBlock(
        dataKey: ByteArray,
        headerNonce: ByteArray,
        blockIndex: Long,
        ciphertext: ByteArray,
    ): ByteArray? {
        if (dataKey.size != 32 ||
            headerNonce.size != FILE_NONCE_SIZE ||
            ciphertext.size <= BLOCK_HEADER_SIZE ||
            ciphertext.size > BLOCK_SIZE
        ) {
            return null
        }

        val blockNonce = nonceAddU64(headerNonce, blockIndex)
        val polyKey = ByteArray(32)
        val expectedTag = ByteArray(BLOCK_HEADER_SIZE)
        val actualTag = ciphertext.copyOfRange(0, BLOCK_HEADER_SIZE)
        val msgLen = ciphertext.size - BLOCK_HEADER_SIZE

        return try {
            val engine = XSalsa20Engine()
            engine.init(false, ParametersWithIV(KeyParameter(dataKey), blockNonce))

            // Consume the first 32 bytes of XSalsa20 keystream as the Poly1305 one-time key.
            engine.processBytes(ByteArray(32), 0, 32, polyKey, 0)

            val poly = Poly1305()
            poly.init(KeyParameter(polyKey))
            poly.update(ciphertext, BLOCK_HEADER_SIZE, msgLen)
            poly.doFinal(expectedTag, 0)

            if (!MessageDigest.isEqual(expectedTag, actualTag)) {
                return null
            }

            val plaintext = ByteArray(msgLen)
            engine.processBytes(ciphertext, BLOCK_HEADER_SIZE, msgLen, plaintext, 0)
            plaintext
        } catch (_: Exception) {
            null
        } finally {
            blockNonce.fill(0)
            polyKey.fill(0)
            expectedTag.fill(0)
            actualTag.fill(0)
        }
    }

    /**
     * Encrypts and authenticates a single plaintext block (`1..65536` bytes) into a
     * `16B Poly1305 tag || ciphertext` Rclone Crypt block (`17..65552` bytes).
     */
    fun encryptBlock(
        dataKey: ByteArray,
        headerNonce: ByteArray,
        blockIndex: Long,
        plaintext: ByteArray,
    ): ByteArray {
        require(dataKey.size == 32) { "dataKey must be 32 bytes" }
        require(headerNonce.size == FILE_NONCE_SIZE) { "headerNonce must be 24 bytes" }
        require(plaintext.size in 1..BLOCK_DATA_SIZE) {
            "Plaintext block size must be in 1..$BLOCK_DATA_SIZE bytes"
        }

        val blockNonce = nonceAddU64(headerNonce, blockIndex)
        val polyKey = ByteArray(32)
        val out = ByteArray(BLOCK_HEADER_SIZE + plaintext.size)

        return try {
            val engine = XSalsa20Engine()
            engine.init(true, ParametersWithIV(KeyParameter(dataKey), blockNonce))

            // Advance 32 bytes to derive the Poly1305 one-time key.
            engine.processBytes(ByteArray(32), 0, 32, polyKey, 0)

            // Encrypt payload into out[16..].
            engine.processBytes(plaintext, 0, plaintext.size, out, BLOCK_HEADER_SIZE)

            // Compute Poly1305 tag over ciphertext into out[0..15].
            val poly = Poly1305()
            poly.init(KeyParameter(polyKey))
            poly.update(out, BLOCK_HEADER_SIZE, plaintext.size)
            poly.doFinal(out, 0)

            out
        } finally {
            blockNonce.fill(0)
            polyKey.fill(0)
        }
    }

    private fun buildEmeLTable(encCipher: Cipher, blockCount: Int): Array<ByteArray> {
        val zero = ByteArray(16)
        var li = ByteArray(16)
        encCipher.update(zero, 0, 16, li, 0)
        return Array(blockCount) {
            li = emeMultByTwo(li)
            li.copyOf()
        }
    }

    private fun xorBlock(
        a: ByteArray,
        aOffset: Int,
        b: ByteArray,
        bOffset: Int,
        out: ByteArray,
        outOffset: Int = 0,
    ) {
        for (i in 0 until 16) {
            out[outOffset + i] = ((a[aOffset + i].toInt() xor b[bOffset + i].toInt()) and 0xFF).toByte()
        }
    }

    private fun xorBlockInPlace(acc: ByteArray, src: ByteArray, srcOffset: Int) {
        for (i in 0 until 16) {
            acc[i] = ((acc[i].toInt() xor src[srcOffset + i].toInt()) and 0xFF).toByte()
        }
    }

    private fun xorSliceInPlace(dst: ByteArray, dstOffset: Int, mask: ByteArray) {
        for (i in 0 until 16) {
            dst[dstOffset + i] = ((dst[dstOffset + i].toInt() xor mask[i].toInt()) and 0xFF).toByte()
        }
    }

    private fun base64UrlDecodeLenient(input: String): ByteArray? {
        val out = ByteArray((input.length * 6) / 8 + 1)
        var pos = 0
        var buf = 0
        var bits = 0
        for (ch in input) {
            if (ch == '=' || ch == '\n' || ch == '\r' || ch == ' ' || ch == '\t') continue
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '-', '+' -> 62
                '_', '/' -> 63
                else -> return null
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                if (pos >= out.size) return null
                out[pos++] = ((buf ushr bits) and 0xFF).toByte()
            }
        }
        return out.copyOf(pos)
    }
}
