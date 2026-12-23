package com.openlist.android

import com.openlist.android.core.crypt.CryptException
import com.openlist.android.core.crypt.RcloneCryptCore
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.CryptProfile
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random

class RcloneCryptEngineTest {

    @After
    fun tearDown() {
        RcloneCryptEngine.clearCache()
    }

    private fun makeProfile(
        id: String = "crypt-test-1",
        mountPath: String = "/crypt",
        remotePath: String = "/raw_crypt",
        filenameEncryption: String = "standard",
        directoryNameEncryption: Boolean = true,
        filenameEncoding: String = "base32",
        encryptedSuffix: String = ".bin",
    ): CryptProfile = CryptProfile(
        id = id,
        serverId = "server-1",
        mountPath = mountPath,
        remotePath = remotePath,
        filenameEncryption = filenameEncryption,
        directoryNameEncryption = directoryNameEncryption,
        filenameEncoding = filenameEncoding,
        encryptedSuffix = encryptedSuffix,
        isEnabled = true,
    )

    @Test
    fun testStandardFilenameRoundTripBase32AndBase64() {
        val base32Regex = Regex("^[0-9a-v]+$")
        val base64Regex = Regex("^[A-Za-z0-9_-]+$")
        val longName = "segment_" + "x".repeat(148) + ".mp4"
        assertEquals(160, longName.length)

        val testNames = listOf(
            "a",
            "hello.txt",
            "中文目录",
            "测试视频.mp4",
            "日本語ファイル.txt",
            "한국어_테스트.pdf",
            "🎬映画_テスト.mkv",
            longName,
        )

        val engine32 = RcloneCryptEngine.engine(
            profile = makeProfile(id = "enc-b32", filenameEncoding = "base32"),
            password = "correct-horse-battery-staple",
            salt = "pepper-salt-2026",
        )
        assertNotNull(engine32)

        val engine64 = RcloneCryptEngine.engine(
            profile = makeProfile(id = "enc-b64", filenameEncoding = "base64"),
            password = "correct-horse-battery-staple",
            salt = "pepper-salt-2026",
        )
        assertNotNull(engine64)

        val wrongKeyEngine = RcloneCryptEngine.engine(
            profile = makeProfile(id = "enc-wrong", filenameEncoding = "base32"),
            password = "different-password",
            salt = "pepper-salt-2026",
        )
        assertNotNull(wrongKeyEngine)

        for (name in testNames) {
            val enc32 = engine32!!.encryptSegment(name)
            assertNotNull("Base32 encryption failed for $name", enc32)
            assertFalse("Base32 output must not contain '='", enc32!!.contains('='))
            assertTrue(
                "Base32 output must use lowercase Base32hex [0-9a-v]: $enc32",
                base32Regex.matches(enc32),
            )
            assertEquals(name, engine32.decryptSegment(enc32))
            assertNull("Wrong key must not decrypt $name", wrongKeyEngine!!.decryptSegment(enc32))

            val enc64 = engine64!!.encryptSegment(name)
            assertNotNull("Base64 encryption failed for $name", enc64)
            assertFalse("Base64 output must not contain '='", enc64!!.contains('='))
            assertTrue(
                "Base64 output must use Base64url [A-Za-z0-9-_]: $enc64",
                base64Regex.matches(enc64),
            )
            assertEquals(name, engine64.decryptSegment(enc64))
        }

        // Verify full multi-segment CJK path round-trip via encryptedRemotePath + decryptedObjectName
        val mapped32 = engine32!!.encryptedRemotePath("/crypt/中文目录/测试视频.mp4")
        assertNotNull(mapped32)
        val parts32 = mapped32!!.removePrefix("/raw_crypt/").split("/")
        assertEquals(2, parts32.size)
        assertTrue(base32Regex.matches(parts32[0]))
        assertTrue(base32Regex.matches(parts32[1]))
        assertEquals("中文目录", engine32.decryptedObjectName(parts32[0], isDir = true))
        assertEquals("测试视频.mp4", engine32.decryptedObjectName(parts32[1], isDir = false))

        val mapped64 = engine64!!.encryptedRemotePath("/crypt/中文目录/测试视频.mp4")
        assertNotNull(mapped64)
        val parts64 = mapped64!!.removePrefix("/raw_crypt/").split("/")
        assertEquals(2, parts64.size)
        assertTrue(base64Regex.matches(parts64[0]))
        assertTrue(base64Regex.matches(parts64[1]))
        assertEquals("中文目录", engine64.decryptedObjectName(parts64[0], isDir = true))
        assertEquals("测试视频.mp4", engine64.decryptedObjectName(parts64[1], isDir = false))
    }

    @Test
    fun testObscureAndRevealRoundTrip() {
        val secret = "SuperS3cret!密码_🎬"
        val fixedIv = ByteArray(16) { (it * 13 + 7).toByte() }
        val obscuredDeterministic = RcloneCryptCore.obscure(secret, iv = fixedIv)
        val obscuredRandom = RcloneCryptCore.obscure(secret)

        assertEquals(secret, RcloneCryptCore.obscureReveal(obscuredDeterministic))
        assertEquals(secret, RcloneCryptCore.obscureReveal(obscuredRandom))

        val prefixed = RcloneCryptCore.OBFUSCATED_PREFIX + obscuredDeterministic
        assertEquals(secret, RcloneCryptEngine.revealIfNeeded(prefixed))

        // Without the ___Obfuscated___ prefix, revealIfNeeded must pass through unchanged
        assertEquals("plain-password-123", RcloneCryptEngine.revealIfNeeded("plain-password-123"))
        assertEquals(obscuredDeterministic, RcloneCryptEngine.revealIfNeeded(obscuredDeterministic))

        // Engine key derivation using prefixed obfuscated password matches plain password
        val profile = makeProfile(id = "obscure-key-match")
        val fromPlain = RcloneCryptEngine.engine(profile, secret, "my-salt")
        val fromObfuscated = RcloneCryptEngine.engine(
            profile,
            RcloneCryptCore.OBFUSCATED_PREFIX + obscuredRandom,
            RcloneCryptCore.OBFUSCATED_PREFIX + RcloneCryptCore.obscure("my-salt"),
        )
        assertNotNull(fromPlain)
        assertNotNull(fromObfuscated)
        assertEquals(fromPlain!!.keys, fromObfuscated!!.keys)
    }

    @Test
    fun testDecryptedObjectNameModes() {
        // 1. standard + directoryNameEncryption = false: preserve dir names, decrypt files
        val noDirEncProfile = makeProfile(
            id = "std-no-dir",
            filenameEncryption = "standard",
            directoryNameEncryption = false,
            filenameEncoding = "base32",
        )
        val noDirEngine = RcloneCryptEngine.engine(noDirEncProfile, "pw", "salt")!!
        val encFile = noDirEngine.encryptSegment("episode01.mkv")!!
        val encDirLike = noDirEngine.encryptSegment("Season 01")!!

        assertEquals("Season 01", noDirEngine.decryptedObjectName("Season 01", isDir = true))
        assertEquals(encDirLike, noDirEngine.decryptedObjectName(encDirLike, isDir = true))
        assertEquals("episode01.mkv", noDirEngine.decryptedObjectName(encFile, isDir = false))

        // Invalid base32 falls back safely to original segment
        assertEquals("not-valid-base32!==", noDirEngine.decryptedObjectName("not-valid-base32!==", isDir = false))
        assertEquals("zzzz_invalid_xyz", noDirEngine.decryptedObjectName("zzzz_invalid_xyz", isDir = false))

        // 2. off mode with default ".bin" suffix
        val offDefaultProfile = makeProfile(
            id = "off-bin",
            filenameEncryption = "off",
            encryptedSuffix = ".bin",
        )
        val offDefaultEngine = RcloneCryptEngine.engine(offDefaultProfile, "pw", "salt")!!
        assertEquals(".bin", offDefaultEngine.effectiveEncryptedSuffix)
        assertEquals("movie.mp4", offDefaultEngine.decryptedObjectName("movie.mp4.bin", isDir = false))
        assertEquals("folder.bin", offDefaultEngine.decryptedObjectName("folder.bin", isDir = true))
        assertEquals(".bin", offDefaultEngine.decryptedObjectName(".bin", isDir = false))
        assertEquals("plain.txt", offDefaultEngine.decryptedObjectName("plain.txt", isDir = false))

        // 3. off mode with encryptedSuffix = "none" strips nothing
        val offNoneProfile = makeProfile(
            id = "off-none",
            filenameEncryption = "off",
            encryptedSuffix = "none",
        )
        val offNoneEngine = RcloneCryptEngine.engine(offNoneProfile, "pw", "salt")!!
        assertEquals("", offNoneEngine.effectiveEncryptedSuffix)
        assertEquals("movie.mp4.bin", offNoneEngine.decryptedObjectName("movie.mp4.bin", isDir = false))
        assertEquals("archive.bin", offNoneEngine.decryptedObjectName("archive.bin", isDir = true))
    }

    @Test
    fun testResolveEncryptedRemotePathPrecedence() {
        // Standard disjoint mountPath and remotePath
        val disjointProfile = makeProfile(
            id = "disjoint",
            mountPath = "/crypt",
            remotePath = "/raw_vault",
        )
        val disjointEngine = RcloneCryptEngine.engine(disjointProfile, "pw", "salt")!!
        val encSub = disjointEngine.encryptSegment("dir")!!
        val encLeaf = disjointEngine.encryptSegment("clip.mp4")!!

        assertEquals(
            "/raw_vault/$encSub/$encLeaf",
            disjointEngine.resolveEncryptedRemotePath("/crypt/dir/clip.mp4"),
        )
        assertEquals(
            "/raw_vault/already_raw_segment",
            disjointEngine.resolveEncryptedRemotePath("/raw_vault/already_raw_segment"),
        )
        assertNull(disjointEngine.resolveEncryptedRemotePath("/other/file.txt"))
        assertNull(disjointEngine.resolveEncryptedRemotePath("/crypt_other/file.txt"))

        // Overlapping prefix: mountPath = "/crypt", remotePath = "/" -> longer prefix ("/crypt") wins!
        val overlapMountLonger = makeProfile(
            id = "overlap-mount",
            mountPath = "/crypt",
            remotePath = "/",
        )
        val overlapEngine = RcloneCryptEngine.engine(overlapMountLonger, "pw", "salt")!!
        val encHello = overlapEngine.encryptSegment("hello.txt")!!
        assertEquals("/$encHello", overlapEngine.resolveEncryptedRemotePath("/crypt/hello.txt"))
        assertEquals("/raw_encrypted_entry", overlapEngine.resolveEncryptedRemotePath("/raw_encrypted_entry"))

        // Reverse overlap: mountPath = "/", remotePath = "/raw_vault" -> longer prefix ("/raw_vault") wins!
        val overlapRemoteLonger = makeProfile(
            id = "overlap-remote",
            mountPath = "/",
            remotePath = "/raw_vault",
        )
        val reverseEngine = RcloneCryptEngine.engine(overlapRemoteLonger, "pw", "salt")!!
        assertEquals(
            "/raw_vault/opaque_cipher",
            reverseEngine.resolveEncryptedRemotePath("/raw_vault/opaque_cipher"),
        )
    }

    @Test
    fun testDecryptedSizeBoundaries() {
        assertNull(RcloneCryptCore.decryptedSize(-1L))
        assertNull(RcloneCryptCore.decryptedSize(0L))
        assertNull(RcloneCryptCore.decryptedSize(31L))
        assertEquals(0L, RcloneCryptCore.decryptedSize(32L))
        assertNull(RcloneCryptCore.decryptedSize(33L))
        assertNull(RcloneCryptCore.decryptedSize(48L))
        assertEquals(1L, RcloneCryptCore.decryptedSize(49L))
        assertEquals(65536L, RcloneCryptCore.decryptedSize(32L + 65552L))
        assertNull(RcloneCryptCore.decryptedSize(32L + 65552L + 16L))
        assertEquals(65537L, RcloneCryptCore.decryptedSize(32L + 65552L + 17L))

        // Verify encryptedSize <-> decryptedSize exact bijection across block boundaries
        val plainSizes = listOf(0L, 1L, 16L, 65535L, 65536L, 65537L, 196608L, 200_000L)
        for (plain in plainSizes) {
            val enc = RcloneCryptCore.encryptedSize(plain)
            assertEquals("Round-trip size failed for plain=$plain", plain, RcloneCryptCore.decryptedSize(enc))
        }
    }

    @Test
    fun testMagicNonceIncrementAndBlockRoundTripAndTamperRejection() {
        // Magic checks
        val validHeader = ByteArray(32)
        System.arraycopy(RcloneCryptCore.FILE_MAGIC, 0, validHeader, 0, 8)
        assertTrue(RcloneCryptCore.checkMagic(RcloneCryptCore.FILE_MAGIC))
        assertTrue(RcloneCryptCore.checkMagic(validHeader))
        assertFalse(RcloneCryptCore.checkMagic(ByteArray(7)))
        val badMagic = validHeader.copyOf().also { it[7] = 0x01 }
        assertFalse(RcloneCryptCore.checkMagic(badMagic))

        // 192-bit little-endian nonceAddU64 carry propagation across 0xFF byte boundaries (including beyond byte 8)
        val carryNonce = ByteArray(24) { idx -> if (idx < 10) 0xFF.toByte() else 0x00 }
        val incremented = RcloneCryptCore.nonceAddU64(carryNonce, 1L)
        for (i in 0 until 10) {
            assertEquals("Byte $i should wrap to 0x00", 0x00.toByte(), incremented[i])
        }
        assertEquals("Byte 10 should receive propagated carry 0x01", 0x01.toByte(), incremented[10])
        for (i in 11 until 24) {
            assertEquals("Byte $i should remain 0x00", 0x00.toByte(), incremented[i])
        }

        val multiByteNonce = ByteArray(24) { 0 }
        multiByteNonce[0] = 0xFE.toByte()
        multiByteNonce[1] = 0xFF.toByte()
        val inc2 = RcloneCryptCore.nonceAddU64(multiByteNonce, 3L)
        assertEquals(0x01.toByte(), inc2[0])
        assertEquals(0x00.toByte(), inc2[1])
        assertEquals(0x01.toByte(), inc2[2])

        // Block encrypt/decrypt round-trip across 1B, 32B, and 64 KiB blocks
        val engine = RcloneCryptEngine.engine(makeProfile(id = "block-rt"), "block-pass", "block-salt")!!
        val headerNonce = ByteArray(24) { (it * 7 + 3).toByte() }
        val rng = Random(12345L)

        for ((idx, size) in listOf(0L to 1, 1L to 32, 7L to RcloneCryptCore.BLOCK_DATA_SIZE)) {
            val plain = ByteArray(size).also { rng.nextBytes(it) }
            val ct = engine.encryptBlock(headerNonce, idx, plain)
            assertEquals(size + RcloneCryptCore.BLOCK_HEADER_SIZE, ct.size)

            val pt = engine.decryptBlock(headerNonce, idx, ct)
            assertNotNull("Valid block of size $size must decrypt", pt)
            assertArrayEquals(plain, pt)

            // Corrupted Poly1305 tag -> null
            val badTag = ct.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
            assertNull(engine.decryptBlock(headerNonce, idx, badTag))

            // Corrupted ciphertext payload -> null
            val badBody = ct.copyOf().also { it[16] = (it[16].toInt() xor 0x80).toByte() }
            assertNull(engine.decryptBlock(headerNonce, idx, badBody))

            // Wrong block index -> null
            assertNull(engine.decryptBlock(headerNonce, idx + 1L, ct))
        }

        // Invalid ciphertext lengths (0B, 16B, 65553B) -> null
        assertNull(engine.decryptBlock(headerNonce, 0L, ByteArray(0)))
        assertNull(engine.decryptBlock(headerNonce, 0L, ByteArray(16)))
        assertNull(engine.decryptBlock(headerNonce, 0L, ByteArray(RcloneCryptCore.BLOCK_SIZE + 1)))
    }

    @Test
    fun testDecryptFileMultiBlockAndBadHeaderCleanup() {
        val tempDir = Files.createTempDirectory("rclone_crypt_test_").toFile()
        try {
            val engine = RcloneCryptEngine.engine(makeProfile(id = "file-rt"), "file-pass", "file-salt")!!

            // Multi-block payload (>150 KiB = 2 full 64 KiB blocks + partial 3rd block)
            val plainSize = 160_000
            val plainBytes = ByteArray(plainSize)
            Random(2026L).nextBytes(plainBytes)

            val plainFile = File(tempDir, "input.bin").apply { writeBytes(plainBytes) }
            val encFile = File(tempDir, "encrypted.rclone")
            val decFile = File(tempDir, "decrypted.bin")

            val encWritten = engine.encryptFile(plainFile, encFile)
            assertEquals(engine.encryptedSize(plainSize.toLong()), encWritten)
            assertEquals(encWritten, encFile.length())

            var lastWritten = -1L
            var lastTotal = -1L
            val decWritten = engine.decryptFile(
                sourceFile = encFile,
                destFile = decFile,
                onProgress = { written, total ->
                    lastWritten = written
                    lastTotal = total
                },
            )
            assertEquals(plainSize.toLong(), decWritten)
            assertEquals(plainSize.toLong(), lastWritten)
            assertEquals(plainSize.toLong(), lastTotal)
            assertArrayEquals(plainBytes, decFile.readBytes())

            // Bad header throws CryptException and leaves no output or partial .part files
            val badDir = File(tempDir, "bad_header_case").apply { mkdirs() }
            val badSrc = File(badDir, "corrupt.rclone").apply {
                writeBytes(ByteArray(128) { 0x42 })
            }
            val badDest = File(badDir, "should_not_exist.bin")
            try {
                engine.decryptFile(badSrc, badDest)
                fail("Expected CryptException for invalid RCLONE header")
            } catch (_: CryptException) {
                // expected
            }
            assertFalse("Output file must not exist after bad header failure", badDest.exists())
            val leftovers = badDir.listFiles()?.filter { it.name.endsWith(".part") }.orEmpty()
            assertTrue("No partial .part files should remain: $leftovers", leftovers.isEmpty())

            // Tampered second block also throws CryptException and cleans up partial file
            val tamperDir = File(tempDir, "tamper_case").apply { mkdirs() }
            val tamperedEnc = File(tamperDir, "tampered.rclone").apply {
                val bytes = encFile.readBytes()
                val secondBlockByteIdx = RcloneCryptCore.FILE_HEADER_SIZE + RcloneCryptCore.BLOCK_SIZE + 20
                bytes[secondBlockByteIdx] = (bytes[secondBlockByteIdx].toInt() xor 0xFF).toByte()
                writeBytes(bytes)
            }
            val tamperDest = File(tamperDir, "tampered_out.bin")
            try {
                engine.decryptFile(tamperedEnc, tamperDest)
                fail("Expected CryptException for tampered block #1")
            } catch (_: CryptException) {
                // expected
            }
            assertFalse("Output file must not exist after mid-stream Poly1305 failure", tamperDest.exists())
            val tamperLeftovers = tamperDir.listFiles()?.filter { it.name.endsWith(".part") }.orEmpty()
            assertTrue("No partial .part files should remain after mid-stream failure", tamperLeftovers.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testRcloneCryptoPrimitivesEmptyPasswordAndGf128Doubling() {
        // Rclone spec: empty password bypasses scrypt and yields 80 zero bytes
        val emptyKeys = RcloneCryptCore.deriveKeys(password = "", salt = "")
        assertArrayEquals(ByteArray(32), emptyKeys.dataKey)
        assertArrayEquals(ByteArray(32), emptyKeys.nameKey)
        assertArrayEquals(ByteArray(16), emptyKeys.nameTweak)

        // GF(2^128) doubling without carry out of MSB
        val v1 = ByteArray(16).also { it[0] = 0x01; it[1] = 0x80.toByte() }
        val d1 = RcloneCryptCore.emeMultByTwo(v1)
        assertEquals(0x02.toByte(), d1[0])
        assertEquals(0x00.toByte(), d1[1])
        assertEquals(0x01.toByte(), d1[2])

        // GF(2^128) doubling with MSB of byte 15 set -> XOR 0x87 into byte 0
        val v2 = ByteArray(16).also { it[15] = 0x80.toByte() }
        val d2 = RcloneCryptCore.emeMultByTwo(v2)
        assertEquals(0x87.toByte(), d2[0])
        for (i in 1 until 16) {
            assertEquals(0x00.toByte(), d2[i])
        }

        // Key wipe zeroes all sensitive buffers
        val derived = RcloneCryptCore.deriveKeys("vector-pass", "vector-salt")
        assertFalse(derived.dataKey.all { it == 0.toByte() })
        derived.wipe()
        assertArrayEquals(ByteArray(32), derived.dataKey)
        assertArrayEquals(ByteArray(32), derived.nameKey)
        assertArrayEquals(ByteArray(16), derived.nameTweak)
    }
}
