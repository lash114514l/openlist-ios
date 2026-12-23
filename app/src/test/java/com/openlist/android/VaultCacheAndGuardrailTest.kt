package com.openlist.android

import com.openlist.android.core.crypt.BlockBitmask
import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.EncryptedVaultIndex
import com.openlist.android.core.crypt.RcloneCryptCore
import com.openlist.android.core.model.BrowserFilter
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.ucdp.ResourceGuardrailMonitor
import com.openlist.android.core.ucdp.ResourcePolicySnapshot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random

class VaultCacheAndGuardrailTest {

    @Test
    fun testBlockBitmaskBoundariesAndMissingRanges() {
        // 0-block file is complete by definition
        val emptyZero = BlockBitmask.empty(0L)
        assertTrue(emptyZero.isComplete())
        assertEquals(0L, emptyZero.presentCount())
        assertEquals(1.0, emptyZero.completionFraction(), 1e-9)
        assertTrue(emptyZero.missingBlockRanges().isEmpty())

        // 11-block bitmask with [0x00, 0xFF]: top 5 unused bits must be masked off -> presentCount == 3
        val elevenMask = BlockBitmask.fromBytes(
            raw = byteArrayOf(0x00, 0xFF.toByte()),
            totalBlocks = 11L,
        )
        assertEquals(3L, elevenMask.presentCount())
        assertFalse(elevenMask.isComplete())
        assertEquals(0x07.toByte(), elevenMask.rawBytes()[1])
        assertFalse(elevenMask.isSet(0L))
        assertFalse(elevenMask.isSet(7L))
        assertTrue(elevenMask.isSet(8L))
        assertTrue(elevenMask.isSet(9L))
        assertTrue(elevenMask.isSet(10L))
        assertFalse(elevenMask.isSet(11L))
        assertEquals(listOf(0L..7L), elevenMask.missingBlockRanges())

        // Sparse 8-block bitmask: set [0, 1, 5] -> missing [2..4, 6..7]
        var sparse = BlockBitmask.empty(8L)
            .set(0L)
            .set(1L)
            .set(5L)
        assertEquals(3L, sparse.presentCount())
        assertFalse(sparse.isComplete())
        assertEquals(listOf(2L..4L, 6L..7L), sparse.missingBlockRanges())

        // Fill remaining blocks -> complete
        sparse = sparse.setRange(2L, 4L).setRange(6L, 7L)
        assertTrue(sparse.isComplete())
        assertEquals(8L, sparse.presentCount())
        assertEquals(1.0, sparse.completionFraction(), 1e-9)
        assertTrue(sparse.missingBlockRanges().isEmpty())
    }

    @Test
    fun testCiphertextBlockStoreReadWriteHeaderResetAndPromotion() {
        val rootDir = Files.createTempDirectory("ct_block_store_test_").toFile()
        try {
            val ephemeralDir = File(rootDir, "ephemeral")
            val pinnedDir = File(rootDir, "pinned")
            val store = CiphertextBlockStore(
                ephemeralDir = ephemeralDir,
                pinnedDir = pinnedDir,
            )

            val fileKey = CiphertextBlockStore.fileKey("https://nas.example.com", "/raw/enc_video.bin")
            val headerA = ByteArray(RcloneCryptCore.FILE_HEADER_SIZE).also {
                System.arraycopy(RcloneCryptCore.FILE_MAGIC, 0, it, 0, 8)
                for (i in 8 until 32) it[i] = (i + 1).toByte()
            }
            val block0 = ByteArray(RcloneCryptCore.BLOCK_SIZE).also { Random(101L).nextBytes(it) }
            val block1 = ByteArray(1024 + RcloneCryptCore.BLOCK_HEADER_SIZE).also { Random(202L).nextBytes(it) }
            val encryptedSize = RcloneCryptCore.FILE_HEADER_SIZE.toLong() + block0.size + block1.size
            val plaintextSize = RcloneCryptCore.BLOCK_DATA_SIZE.toLong() + 1024L

            // Write first block only -> incomplete
            store.writeCiphertextBlocks(
                fileKey = fileKey,
                header32 = headerA,
                encryptedSize = encryptedSize,
                plaintextSize = plaintextSize,
                startBlock = 0L,
                blocks = listOf(block0),
            )
            val metaPartial = store.loadMeta(fileKey)
            assertNotNull(metaPartial)
            assertEquals(2L, metaPartial!!.totalBlocks)
            assertEquals(1L, metaPartial.presentBlockCount)
            assertFalse(metaPartial.isComplete)
            assertNull(store.completeCiphertextFile(fileKey))
            assertEquals(listOf(1L..1L), store.missingBlockRanges(fileKey, 2L))
            assertArrayEquals(block0, store.readCiphertextBlock(fileKey, 0L))
            assertNull(store.readCiphertextBlock(fileKey, 1L))

            // Write second block -> complete in ephemeral storage
            store.writeCiphertextBlocks(
                fileKey = fileKey,
                header32 = headerA,
                encryptedSize = encryptedSize,
                plaintextSize = plaintextSize,
                blocks = mapOf(1L to block1),
            )
            val metaComplete = store.loadMeta(fileKey)
            assertNotNull(metaComplete)
            assertTrue(metaComplete!!.isComplete)
            assertFalse(metaComplete.isPinned)
            assertArrayEquals(block1, store.readCiphertextBlock(fileKey, 1L))
            val ephCompleteFile = store.completeCiphertextFile(fileKey)
            assertNotNull(ephCompleteFile)
            assertEquals(ephemeralDir.canonicalFile, ephCompleteFile!!.parentFile?.canonicalFile)

            // Promote to pinned offline storage (zero re-download)
            assertTrue(store.promoteToPinned(fileKey))
            val pinnedMeta = store.loadMeta(fileKey)
            assertNotNull(pinnedMeta)
            assertTrue(pinnedMeta!!.isPinned)
            assertTrue(pinnedMeta.isComplete)
            val pinnedCompleteFile = store.completeCiphertextFile(fileKey)
            assertNotNull(pinnedCompleteFile)
            assertEquals(pinnedDir.canonicalFile, pinnedCompleteFile!!.parentFile?.canonicalFile)
            val pinnedTelemetry = store.telemetry()
            assertEquals(1, pinnedTelemetry.pinnedFileCount)
            assertEquals(0, pinnedTelemetry.ephemeralFileCount)

            // Unpin moves back to ephemeral storage
            store.unpin(fileKey)
            val unpinnedMeta = store.loadMeta(fileKey)
            assertNotNull(unpinnedMeta)
            assertFalse(unpinnedMeta!!.isPinned)
            assertTrue(unpinnedMeta.isComplete)
            val backInEph = store.completeCiphertextFile(fileKey)
            assertNotNull(backInEph)
            assertEquals(ephemeralDir.canonicalFile, backInEph!!.parentFile?.canonicalFile)

            // Changing header32 resets bitmask to 0 and clears reads
            val headerB = headerA.copyOf().also { it[31] = (it[31].toInt() xor 0xFF).toByte() }
            val resetMeta = store.saveHeader(
                fileKey = fileKey,
                header32 = headerB,
                encryptedSize = encryptedSize,
                plaintextSize = plaintextSize,
            )
            assertEquals(0L, resetMeta.presentBlockCount)
            assertFalse(resetMeta.isComplete)
            assertNull(store.readCiphertextBlock(fileKey, 0L))
            assertNull(store.readCiphertextBlock(fileKey, 1L))
            assertNull(store.completeCiphertextFile(fileKey))

            // Purge removes all artifacts
            store.purgeFile(fileKey)
            assertNull(store.loadMeta(fileKey))
            assertNull(store.completeCiphertextFile(fileKey))
            val emptyTelemetry = store.telemetry()
            assertEquals(0, emptyTelemetry.ephemeralFileCount)
            assertEquals(0, emptyTelemetry.pinnedFileCount)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testEncryptedVaultIndexSearchSubtreeAndLockMemoryScrub() {
        val indexDir = Files.createTempDirectory("vault_index_test_").toFile()
        try {
            val index = EncryptedVaultIndex(
                storageDir = indexDir,
                debounceMs = 60_000L, // manual flush via lockMemoryCache()
            )
            val serverId = "srv-cjk"
            val profile = CryptProfile(
                id = "vault-profile-alpha",
                serverId = serverId,
                mountPath = "/vault",
                remotePath = "/raw_vault",
            )
            val password = "vault-master-password"
            val salt = "vault-master-salt"

            val videoObj = OpenListObject(
                name = "2024 功夫熊猫 4K典藏版.mp4",
                size = 4_200_000_000L,
                isDir = false,
                modified = "2025-05-01T12:00:00Z",
                type = OpenListFileKind.VIDEO.raw,
            )
            val posterObj = OpenListObject(
                name = "2024 功夫熊猫 海报.jpg",
                size = 1_200_000L,
                isDir = false,
                modified = "2025-05-01T11:00:00Z",
                type = OpenListFileKind.IMAGE.raw,
            )
            val docObj = OpenListObject(
                name = "功夫秘籍笔记.pdf",
                size = 350_000L,
                isDir = false,
                modified = "2025-05-02T09:00:00Z",
                type = OpenListFileKind.UNKNOWN.raw,
            )

            index.indexDirectory(
                serverId = serverId,
                profileId = profile.id,
                password = password,
                salt = salt,
                directoryPath = "/vault/电影/动作",
                objects = listOf(videoObj, posterObj),
            )
            index.indexDirectory(
                serverId = serverId,
                profileId = profile.id,
                password = password,
                salt = salt,
                directoryPath = "/vault/文档",
                objects = listOf(docObj),
            )

            val secrets = listOf(Triple(profile, password, salt))

            // Multi-token CJK search across indexed subdirs
            val multiTokenHits = index.search(
                serverId = serverId,
                profilesWithSecrets = secrets,
                query = "功夫 4k",
            )
            assertEquals(1, multiTokenHits.size)
            assertEquals("2024 功夫熊猫 4K典藏版.mp4", multiTokenHits[0].name)
            assertEquals("/vault/电影/动作", multiTokenHits[0].parent)
            assertTrue(multiTokenHits[0].isFromVaultIndex)

            // Subtree + BrowserFilter.VIDEO restricts to videos under /vault/电影
            val videoSubtreeHits = index.search(
                serverId = serverId,
                profilesWithSecrets = secrets,
                query = "功夫",
                subtreePrefix = "/vault/电影",
                filter = BrowserFilter.VIDEO,
            )
            assertEquals(1, videoSubtreeHits.size)
            assertEquals("2024 功夫熊猫 4K典藏版.mp4", videoSubtreeHits[0].name)

            // Lock memory cache -> flushes encrypted .vidx to disk & scrubs RAM
            index.lockMemoryCache()

            val vidxFiles = indexDir.listFiles()?.filter { it.name.endsWith(".vidx") }.orEmpty()
            assertEquals("Expected one encrypted .vidx file on disk", 1, vidxFiles.size)
            val rawVidxBytes = vidxFiles[0].readBytes()
            assertTrue("Encrypted .vidx file must be non-empty", rawVidxBytes.size > 28)

            // Raw .vidx bytes on disk must NOT contain plaintext CJK filename bytes
            assertFalse(
                "Encrypted .vidx must not leak plaintext filename",
                containsSubarray(rawVidxBytes, "功夫熊猫".toByteArray(Charsets.UTF_8)),
            )
            assertFalse(
                "Encrypted .vidx must not leak plaintext ASCII filename fragment",
                containsSubarray(rawVidxBytes, "4K典藏版.mp4".toByteArray(Charsets.UTF_8)),
            )

            // Plaintext meta.json must also contain zero filenames
            val metaFile = File(indexDir, "meta.json")
            assertTrue(metaFile.exists())
            assertFalse(metaFile.readText(Charsets.UTF_8).contains("功夫"))

            // Wrong password fails AES-GCM authentication and returns empty
            val wrongHits = index.search(
                serverId = serverId,
                profilesWithSecrets = listOf(Triple(profile, "wrong-password", salt)),
                query = "功夫",
            )
            assertTrue("Wrong password must return empty results", wrongHits.isEmpty())

            // Right password reloads encrypted .vidx from disk seamlessly
            val reloadedHits = index.search(
                serverId = serverId,
                profilesWithSecrets = secrets,
                query = "功夫",
            )
            assertEquals(3, reloadedHits.size)
            assertTrue(reloadedHits.any { it.name == "2024 功夫熊猫 4K典藏版.mp4" })
            assertTrue(reloadedHits.any { it.name == "功夫秘籍笔记.pdf" })
        } finally {
            indexDir.deleteRecursively()
        }
    }

    @Test
    fun testResourceGuardrailPolicyMatrix() {
        val mib = 1024L * 1024L
        val gib = 1024L * mib
        val monitor = ResourceGuardrailMonitor()

        // 1. Nominal: 32 blocks / 3 peek concurrency / 1 GiB ephemeral cap
        val nominal = ResourcePolicySnapshot(
            isLowPowerMode = false,
            isThermallyThrottled = false,
            isConstrainedNetwork = false,
            isExpensiveNetwork = false,
            isOffline = false,
            availableOpportunisticBytes = 4L * gib,
        )
        monitor.updateSnapshotForTest(nominal)
        assertEquals(nominal, monitor.currentPolicy())
        assertFalse(nominal.isThrottled)
        assertTrue(nominal.allowOpportunisticPrefetch)
        assertTrue(nominal.allowAggressiveGalleryPeeking)
        assertEquals(32, nominal.recommendedReadAheadBlocks)
        assertEquals(3, nominal.recommendedPeekConcurrency)
        assertEquals(1L * gib, nominal.recommendedEphemeralCacheCapBytes)

        // 2. Cellular / metered network: 16 blocks / 2 peek concurrency
        val cellular = nominal.copy(isExpensiveNetwork = true)
        assertFalse(cellular.isThrottled)
        assertTrue(cellular.allowOpportunisticPrefetch)
        assertTrue(cellular.allowAggressiveGalleryPeeking)
        assertEquals(16, cellular.recommendedReadAheadBlocks)
        assertEquals(2, cellular.recommendedPeekConcurrency)

        // 3. Throttled (low power / thermal / constrained) + low disk headroom (<512 MiB)
        val throttledCases = listOf(
            nominal.copy(isLowPowerMode = true, availableOpportunisticBytes = 400L * mib),
            nominal.copy(isThermallyThrottled = true, availableOpportunisticBytes = 400L * mib),
            nominal.copy(isConstrainedNetwork = true, availableOpportunisticBytes = 400L * mib),
        )
        for (throttled in throttledCases) {
            assertTrue(throttled.isThrottled)
            assertFalse(throttled.allowOpportunisticPrefetch)
            assertFalse(throttled.allowAggressiveGalleryPeeking)
            assertEquals(4, throttled.recommendedReadAheadBlocks)
            assertEquals(1, throttled.recommendedPeekConcurrency)
            assertEquals(128L * mib, throttled.recommendedEphemeralCacheCapBytes)
        }

        // 4. Low disk (<256 MiB) disables prefetch while not throttled
        val lowDisk = nominal.copy(availableOpportunisticBytes = 200L * mib)
        assertFalse(lowDisk.isThrottled)
        assertFalse(lowDisk.allowOpportunisticPrefetch)
        assertTrue(lowDisk.allowAggressiveGalleryPeeking)
        assertEquals(128L * mib, lowDisk.recommendedEphemeralCacheCapBytes)

        // Medium disk (512 MiB .. <2 GiB) caps ephemeral cache at 256 MiB
        val midDisk = nominal.copy(availableOpportunisticBytes = 1L * gib)
        assertTrue(midDisk.allowOpportunisticPrefetch)
        assertEquals(256L * mib, midDisk.recommendedEphemeralCacheCapBytes)

        // 5. Offline disables both prefetch and gallery peeking
        val offline = nominal.copy(isOffline = true)
        monitor.updateSnapshotForTest(offline)
        assertFalse(monitor.currentPolicy().allowOpportunisticPrefetch)
        assertFalse(monitor.currentPolicy().allowAggressiveGalleryPeeking)
    }

    @Test
    fun testCiphertextBlockStorePruneEvictsOldestEphemeralAndPreservesPinned() {
        val rootDir = Files.createTempDirectory("ct_prune_test_").toFile()
        try {
            val store = CiphertextBlockStore(
                ephemeralDir = File(rootDir, "eph"),
                pinnedDir = File(rootDir, "pin"),
            )
            val header = ByteArray(RcloneCryptCore.FILE_HEADER_SIZE).also {
                System.arraycopy(RcloneCryptCore.FILE_MAGIC, 0, it, 0, 8)
            }
            val block = ByteArray(RcloneCryptCore.BLOCK_SIZE) { 0x11 }
            val encSize = RcloneCryptCore.FILE_HEADER_SIZE.toLong() + block.size
            val plainSize = RcloneCryptCore.BLOCK_DATA_SIZE.toLong()

            val keyPinned = CiphertextBlockStore.fileKey("https://s", "/pinned")
            val keyOld = CiphertextBlockStore.fileKey("https://s", "/eph_old")
            val keyNew = CiphertextBlockStore.fileKey("https://s", "/eph_new")

            store.writeCiphertextBlocks(keyPinned, header, encSize, plainSize, 0L, listOf(block))
            assertTrue(store.promoteToPinned(keyPinned))

            store.writeCiphertextBlocks(keyOld, header, encSize, plainSize, 0L, listOf(block))
            Thread.sleep(15)
            store.writeCiphertextBlocks(keyNew, header, encSize, plainSize, 0L, listOf(block))

            // Prune ephemeral storage down to a cap that can keep at most 1 entry
            store.pruneIfNeeded(explicitMaxBytes = 100_000L)

            assertNotNull("Pinned file must never be evicted", store.completeCiphertextFile(keyPinned))
            assertNull("Oldest ephemeral entry should be evicted", store.completeCiphertextFile(keyOld))
            assertNotNull("Newest ephemeral entry should survive prune", store.completeCiphertextFile(keyNew))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    private fun containsSubarray(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
