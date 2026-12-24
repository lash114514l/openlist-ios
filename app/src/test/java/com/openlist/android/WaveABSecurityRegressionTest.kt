package com.openlist.android

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.EncryptedVaultIndex
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.AppSettings
import com.openlist.android.core.model.AuthMode
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.ucdp.CryptLocalProxyServer
import com.openlist.android.core.ucdp.ResourceGuardrailMonitor
import com.openlist.android.core.ucdp.ResourcePolicySnapshot
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.storage.AppState
import com.openlist.android.data.storage.InMemoryCredentialStore
import com.openlist.android.data.storage.InMemoryPreferencesStore
import com.openlist.android.data.storage.PersistedAppData
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.service.DiskImageCache
import com.openlist.android.service.ExternalPlayerLauncher
import com.openlist.android.service.OfflineManager
import com.openlist.android.service.OpenListAudioService
import com.openlist.android.service.PreviewFileCache
import com.openlist.android.ui.preview.MarkdownBlock
import com.openlist.android.ui.preview.parseMarkdownBlocks
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.TimeUnit

/**
 * Host-JVM regression suite for Wave A & Wave B Android security, crash-safety,
 * and protocol hardening fixes (AND-UI-01, AND-CORE-01, V-18a/b, V-15, AND-CORE-15,
 * AND-CORE-05, AND-CORE-06, AND-CORE-09, AND-CORE-13, AND-UI-02, AND-CORE-02/03).
 */
class WaveABSecurityRegressionTest {

    @After
    fun tearDown() {
        RcloneCryptEngine.clearCache()
    }

    // -------------------------------------------------------------------------
    // AND-UI-01: parseMarkdownBlocks non-heading hash inputs must terminate
    // -------------------------------------------------------------------------

    @Test(timeout = 5_000L)
    fun testAndUi01ParseMarkdownBlocksHashEdgeCasesTerminateCleanly() {
        assertEquals(listOf(MarkdownBlock.Paragraph("#hashtag")), parseMarkdownBlocks("#hashtag"))
        assertEquals(
            listOf(MarkdownBlock.Paragraph("#include <stdio.h>")),
            parseMarkdownBlocks("#include <stdio.h>"),
        )
        assertEquals(listOf(MarkdownBlock.Paragraph("###")), parseMarkdownBlocks("###"))
        assertEquals(listOf(MarkdownBlock.Paragraph("#######")), parseMarkdownBlocks("#######"))
        assertEquals(
            listOf(MarkdownBlock.Paragraph("####### Seven Hashes")),
            parseMarkdownBlocks("####### Seven Hashes"),
        )
        assertEquals(listOf(MarkdownBlock.Paragraph("# ")), parseMarkdownBlocks("# "))

        assertEquals(
            listOf(MarkdownBlock.Heading(1, "Heading")),
            parseMarkdownBlocks("# Heading"),
        )
        assertEquals(
            listOf(MarkdownBlock.Heading(6, "Level Six")),
            parseMarkdownBlocks("###### Level Six"),
        )

        val mixed = listOf(
            "# Main Title",
            "#hashtag",
            "#include <stdio.h>",
            "###",
            "#######",
            "# ",
            "## Next Section",
            "Regular paragraph line",
            "",
            "- Bullet item",
            "---",
        ).joinToString("\n")

        val blocks = parseMarkdownBlocks(mixed)
        assertEquals(6, blocks.size)
        assertEquals(MarkdownBlock.Heading(1, "Main Title"), blocks[0])
        assertEquals(
            MarkdownBlock.Paragraph("#hashtag\n#include <stdio.h>\n###\n#######\n# "),
            blocks[1],
        )
        assertEquals(MarkdownBlock.Heading(2, "Next Section"), blocks[2])
        assertEquals(MarkdownBlock.Paragraph("Regular paragraph line"), blocks[3])
        assertEquals(MarkdownBlock.Bullet("•", "Bullet item"), blocks[4])
        assertEquals(MarkdownBlock.Divider, blocks[5])
    }

    // -------------------------------------------------------------------------
    // AND-CORE-01, V-18a, V-18b: PathUtils HTTPS default, cleartext check,
    // scheme rejection, share URL password stripping, ExternalPlayerLauncher
    // -------------------------------------------------------------------------

    @Test
    fun testAndCore01AndV18aPathUtilsHttpsDefaultCleartextAndSchemeRejection() {
        // Public host with custom port MUST default to https://
        assertEquals(
            "https://files.example.com:5244",
            PathUtils.normalizeServerBaseUrl("files.example.com:5244"),
        )
        assertEquals(
            "https://files.example.com:5244/openlist",
            PathUtils.normalizeServerBaseUrl("files.example.com:5244/openlist///"),
        )

        // Private/local hosts continue to default to http://
        assertEquals(
            "http://192.168.1.10:5244",
            PathUtils.normalizeServerBaseUrl("192.168.1.10:5244"),
        )
        assertEquals(
            "http://localhost:5244",
            PathUtils.normalizeServerBaseUrl("localhost:5244"),
        )
        assertEquals(
            "http://10.0.0.5:5244",
            PathUtils.normalizeServerBaseUrl("10.0.0.5:5244"),
        )
        assertEquals(
            "http://100.64.0.1:5244",
            PathUtils.normalizeServerBaseUrl("100.64.0.1:5244"),
        )
        assertEquals(
            "http://[::1]:5244",
            PathUtils.normalizeServerBaseUrl("[::1]:5244"),
        )

        // Cleartext public URL detection
        assertTrue(PathUtils.isCleartextPublicUrl("http://files.example.com:5244"))
        assertTrue(PathUtils.isCleartextPublicUrl("http://files.example.com/openlist"))
        assertFalse(PathUtils.isCleartextPublicUrl("http://192.168.1.10:5244"))
        assertFalse(PathUtils.isCleartextPublicUrl("http://localhost:5244"))
        assertFalse(PathUtils.isCleartextPublicUrl("http://127.0.0.1:5244"))
        assertFalse(PathUtils.isCleartextPublicUrl("http://nas.local:5244"))
        assertFalse(PathUtils.isCleartextPublicUrl("https://files.example.com:5244"))
        assertFalse(PathUtils.isCleartextPublicUrl("files.example.com:5244"))

        // resolveMediaUrl MUST reject dangerous non-HTTP(S) schemes
        val base = "https://files.example.com"
        assertNull(
            PathUtils.resolveMediaUrl(
                "file:///data/data/com.openlist.android/files/datastore/openlist_secure_creds.preferences_pb",
                base,
            ),
        )
        assertNull(PathUtils.resolveMediaUrl("FILE:///etc/hosts", base))
        assertNull(
            PathUtils.resolveMediaUrl(
                "content://com.openlist.android.fileprovider/offline_media/secret.mp4",
                base,
            ),
        )
        assertNull(PathUtils.resolveMediaUrl("javascript:alert(1)", base))
        assertNull(PathUtils.resolveMediaUrl("data:text/html,<script>alert(1)</script>", base))
        assertNull(PathUtils.resolveMediaUrl("blob:https://files.example.com/1234", base))
        assertNull(PathUtils.resolveMediaUrl("intent:#Intent;scheme=https;end", base))
        assertNull(PathUtils.resolveMediaUrl("ftp://files.example.com/file.mp4", base))
    }

    @Test
    fun testV18bShareUrlArchivePasswordSanitization() {
        val withPassAndSign = "https://files.example.com/d/secret.zip?pass=secret&sign=xyz#part1"
        assertTrue(PathUtils.containsArchivePassword(withPassAndSign))
        assertEquals(
            "https://files.example.com/d/secret.zip?sign=xyz#part1",
            PathUtils.sanitizedShareUrl(withPassAndSign),
        )

        val withUpperArchivePass =
            "https://files.example.com/d/archive.7z?sign=xyz&ARCHIVE_PASS=abc&dl=1#sec2"
        assertTrue(PathUtils.containsArchivePassword(withUpperArchivePass))
        assertEquals(
            "https://files.example.com/d/archive.7z?sign=xyz&dl=1#sec2",
            PathUtils.sanitizedShareUrl(withUpperArchivePass),
        )

        // Stripping all query params preserves fragment and drops dangling '?'
        val onlyPasswords = "https://files.example.com/d/a.zip?PaSs=s1&archive_pass=s2#onlyfrag"
        assertTrue(PathUtils.containsArchivePassword(onlyPasswords))
        assertEquals(
            "https://files.example.com/d/a.zip#onlyfrag",
            PathUtils.sanitizedShareUrl(onlyPasswords),
        )

        // Percent-encoded key variant (%70ass -> pass) is also stripped
        val encodedKey = "https://files.example.com/d/a.zip?%70ass=s1&sign=keep%3A1"
        assertTrue(PathUtils.containsArchivePassword(encodedKey))
        assertEquals(
            "https://files.example.com/d/a.zip?sign=keep%3A1",
            PathUtils.sanitizedShareUrl(encodedKey),
        )

        // Empty pass value or no pass param -> containsArchivePassword is false
        assertFalse(PathUtils.containsArchivePassword("https://files.example.com/d/a.zip?pass=&sign=xyz"))
        assertFalse(PathUtils.containsArchivePassword("https://files.example.com/d/a.zip?sign=xyz#frag"))
        assertEquals(
            "https://files.example.com/d/a.zip?sign=xyz#frag",
            PathUtils.sanitizedShareUrl("https://files.example.com/d/a.zip?sign=xyz#frag"),
        )
    }

    @Test
    fun testExternalPlayerLauncherBlocksLocalLoopbackAndDisallowedPaths() {
        assertTrue(
            ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl(
                "file:///data/data/com.openlist.android/files/datastore/openlist_secure_creds.preferences_pb",
            ),
        )
        assertTrue(
            ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl(
                "content://com.openlist.android.fileprovider/offline_media/a.mp4",
            ),
        )
        assertTrue(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("javascript:alert(1)"))
        assertTrue(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("data:video/mp4;base64,AAAA"))
        assertTrue(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("http://127.0.0.1:8080/x"))
        assertTrue(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("http://localhost:8080/x"))
        assertTrue(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("http://[::1]:8080/x"))
        assertTrue(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("http://0.0.0.0:8080/x"))
        assertTrue(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl(""))

        assertFalse(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("https://cdn.example.com/v.mp4"))
        assertFalse(ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl("http://192.168.1.20:5244/d/v.mkv"))

        // Allowed directory canonical containment check (blocks datastore & openlist_crypt_tmp)
        val rootDir = Files.createTempDirectory("ext_player_path_gate_").toFile()
        try {
            val offlineDir = File(rootDir, "openlist_offline").apply { mkdirs() }
            val datastoreDir = File(rootDir, "datastore").apply { mkdirs() }
            val cryptTmpDir = File(rootDir, "openlist_crypt_tmp").apply { mkdirs() }

            val okVideo = File(offlineDir, "clip.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val secretPrefs = File(datastoreDir, "openlist_secure_creds.preferences_pb").apply {
                writeBytes(byteArrayOf(4, 5, 6))
            }
            val ephemeralCrypt = File(cryptTmpDir, "decrypted.mp4").apply {
                writeBytes(byteArrayOf(7, 8, 9))
            }
            val traversal = File(offlineDir, "../datastore/openlist_secure_creds.preferences_pb")

            val allowedRoots = listOf(offlineDir)
            assertTrue(ExternalPlayerLauncher.isPathWithinAllowedDirectories(okVideo, allowedRoots))
            assertFalse(ExternalPlayerLauncher.isPathWithinAllowedDirectories(secretPrefs, allowedRoots))
            assertFalse(ExternalPlayerLauncher.isPathWithinAllowedDirectories(ephemeralCrypt, allowedRoots))
            assertFalse(ExternalPlayerLauncher.isPathWithinAllowedDirectories(traversal, allowedRoots))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // V-15: EncryptedVaultIndex v2 magic ("VIDX2"), round-trip, wrong password
    // -------------------------------------------------------------------------

    @Test
    fun testV15EncryptedVaultIndexV2MagicRoundTripAndWrongPasswordPreservesFile() {
        val indexDir = Files.createTempDirectory("vidx2_regression_").toFile()
        try {
            val profile = CryptProfile(
                id = "vault-v2-prof",
                serverId = "srv-v2",
                mountPath = "/vault",
                remotePath = "/raw_vault",
            )
            val password = "correct-scrypt-password"
            val salt = "correct-scrypt-salt"

            val writer = EncryptedVaultIndex(storageDir = indexDir, debounceMs = 60_000L)
            writer.indexDirectory(
                serverId = "srv-v2",
                profileId = profile.id,
                password = password,
                salt = salt,
                directoryPath = "/vault/docs",
                objects = listOf(
                    OpenListObject(
                        name = "top_secret_budget_2026.pdf",
                        size = 42_000L,
                        isDir = false,
                        type = OpenListFileKind.UNKNOWN.raw,
                    ),
                ),
            )
            writer.lockMemoryCache()

            val vidxFiles = indexDir.listFiles { f -> f.isFile && f.name.endsWith(".vidx") }
                .orEmpty()
            assertEquals("Expected exactly one persisted .vidx file", 1, vidxFiles.size)
            val vidxFile = vidxFiles[0]
            val persistedBytes = vidxFile.readBytes()

            // Must carry v2 magic "VIDX2" and hide plaintext filename
            assertTrue("Persisted .vidx must start with VIDX2 magic", EncryptedVaultIndex.hasV2Magic(persistedBytes))
            assertArrayEquals(
                "VIDX2".toByteArray(Charsets.US_ASCII),
                persistedBytes.copyOfRange(0, 5),
            )
            assertArrayEquals(EncryptedVaultIndex.VIDX_V2_MAGIC, persistedBytes.copyOfRange(0, 5))
            assertFalse(
                "Plaintext filename must never appear inside .vidx ciphertext",
                String(persistedBytes, Charsets.ISO_8859_1).contains("top_secret_budget_2026"),
            )

            // Round-trip search from fresh instance with correct password succeeds
            val readerOk = EncryptedVaultIndex(storageDir = indexDir, debounceMs = 60_000L)
            val hits = readerOk.search(
                serverId = "srv-v2",
                profilesWithSecrets = listOf(Triple(profile, password, salt)),
                query = "budget 2026",
            )
            assertEquals(1, hits.size)
            assertEquals("top_secret_budget_2026.pdf", hits[0].name)
            readerOk.lockMemoryCache()

            // Wrong password returns empty results AND must NOT delete or corrupt the v2 file
            val readerWrong = EncryptedVaultIndex(storageDir = indexDir, debounceMs = 60_000L)
            val wrongHits = readerWrong.search(
                serverId = "srv-v2",
                profilesWithSecrets = listOf(Triple(profile, "wrong-password", salt)),
                query = "budget",
            )
            assertTrue("Wrong password must yield zero search hits", wrongHits.isEmpty())
            readerWrong.lockMemoryCache()

            assertTrue("v2 .vidx file must still exist after wrong password attempt", vidxFile.exists())
            assertArrayEquals(
                "v2 .vidx bytes must remain completely untouched after wrong password attempt",
                persistedBytes,
                vidxFile.readBytes(),
            )

            // Right password still decrypts cleanly afterwards
            val readerAfter = EncryptedVaultIndex(storageDir = indexDir, debounceMs = 60_000L)
            val recoveredHits = readerAfter.search(
                serverId = "srv-v2",
                profilesWithSecrets = listOf(Triple(profile, password, salt)),
                query = "top_secret",
            )
            assertEquals(1, recoveredHits.size)
            assertEquals("top_secret_budget_2026.pdf", recoveredHits[0].name)
            readerAfter.lockMemoryCache()
        } finally {
            indexDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // AND-CORE-15: 0L (full disk) vs -1L (probe unavailable) semantics
    // -------------------------------------------------------------------------

    @Test
    fun testAndCore15ResourcePolicySnapshotAndOfflineDiskHeadroomSentinel() {
        // 0L means genuinely full disk -> disable prefetch and cap ephemeral cache at 128 MiB
        val fullDisk = ResourcePolicySnapshot(availableOpportunisticBytes = 0L)
        assertFalse(fullDisk.allowOpportunisticPrefetch)
        assertEquals(128L * 1024L * 1024L, fullDisk.recommendedEphemeralCacheCapBytes)

        // Low disk (< 256 MiB) -> disable prefetch and cap at 128 MiB
        val lowDisk = ResourcePolicySnapshot(availableOpportunisticBytes = 100L * 1024L * 1024L)
        assertFalse(lowDisk.allowOpportunisticPrefetch)
        assertEquals(128L * 1024L * 1024L, lowDisk.recommendedEphemeralCacheCapBytes)

        // UNAVAILABLE_BYTES (-1L) means probe unavailable -> allow prefetch, 512 MiB fallback cap
        assertEquals(-1L, ResourcePolicySnapshot.UNAVAILABLE_BYTES)
        val unavailable = ResourcePolicySnapshot(
            availableOpportunisticBytes = ResourcePolicySnapshot.UNAVAILABLE_BYTES,
        )
        assertTrue(unavailable.allowOpportunisticPrefetch)
        assertEquals(512L * 1024L * 1024L, unavailable.recommendedEphemeralCacheCapBytes)

        // Healthy disk (>= 2 GiB) -> allow prefetch, 1 GiB cap
        val healthy = ResourcePolicySnapshot(availableOpportunisticBytes = 2L * 1024L * 1024L * 1024L)
        assertTrue(healthy.allowOpportunisticPrefetch)
        assertEquals(1024L * 1024L * 1024L, healthy.recommendedEphemeralCacheCapBytes)

        // OfflineManager.checkDiskHeadroom: usableBytes == 0L MUST throw IOException
        try {
            OfflineManager.checkDiskHeadroom(
                usableBytes = 0L,
                requiredBytes = 1024L,
                stageLabel = "test",
            )
            fail("Expected IOException when usableBytes == 0L")
        } catch (_: IOException) {
            // expected
        }

        // Overflow-safe addition: Long.MAX_VALUE - 10 + reserve must saturate to Long.MAX_VALUE and throw
        try {
            OfflineManager.checkDiskHeadroom(
                usableBytes = 1024L,
                requiredBytes = Long.MAX_VALUE - 10L,
                stageLabel = "overflow-test",
            )
            fail("Expected IOException on near-Long.MAX_VALUE requiredBytes")
        } catch (_: IOException) {
            // expected
        }

        // usableBytes == -1L (probe unavailable) MUST NOT throw
        OfflineManager.checkDiskHeadroom(
            usableBytes = -1L,
            requiredBytes = 1024L,
            stageLabel = "test",
        )

        // Sufficient usableBytes (>= required + 64 MiB reserve) MUST NOT throw
        OfflineManager.checkDiskHeadroom(
            usableBytes = 128L * 1024L * 1024L,
            requiredBytes = 1024L,
            stageLabel = "test",
        )
    }

    // -------------------------------------------------------------------------
    // AND-CORE-05: OfflineManager.sanitizeGalleryFileName path traversal guard
    // -------------------------------------------------------------------------

    @Test
    fun testAndCore05OfflineManagerSanitizeGalleryFileName() {
        assertEquals("evil.jpg", OfflineManager.sanitizeGalleryFileName("../../evil\u0000.jpg"))
        assertEquals("passwd", OfflineManager.sanitizeGalleryFileName("/etc/passwd"))
        assertEquals("win.png", OfflineManager.sanitizeGalleryFileName("..\\win.png"))
        assertEquals(
            "a_b_c_d_e_f_g_h.mp4",
            OfflineManager.sanitizeGalleryFileName("..\\..\\secret\\a:b*c?d\"e<f>g|h.mp4"),
        )
        assertEquals("openlist_media", OfflineManager.sanitizeGalleryFileName("."))
        assertEquals("openlist_media", OfflineManager.sanitizeGalleryFileName(".."))
        assertEquals("_", OfflineManager.sanitizeGalleryFileName("..."))
        assertEquals("fallback.jpg", OfflineManager.sanitizeGalleryFileName("\u0000\u0001/", "fallback.jpg"))

        val samples = listOf(
            "../../evil\u0000.jpg",
            "/etc/passwd",
            "..\\win.png",
            "foo/bar/..hidden..name.mp4",
        )
        for (sample in samples) {
            val clean = OfflineManager.sanitizeGalleryFileName(sample)
            assertTrue("Sanitized name must be non-empty for $sample", clean.isNotEmpty())
            assertFalse("Sanitized name must not contain '/': $clean", clean.contains('/'))
            assertFalse("Sanitized name must not contain '\\': $clean", clean.contains('\\'))
            assertFalse("Sanitized name must not contain '..': $clean", clean.contains(".."))
            assertTrue("Sanitized name must not contain control chars: $clean", clean.all { it.code >= 0x20 })
        }
    }

    // -------------------------------------------------------------------------
    // AND-CORE-06: OpenListAudioService controller allowlist & encrypted mediaId
    // -------------------------------------------------------------------------

    @Test
    @OptIn(UnstableApi::class)
    fun testAndCore06AudioServiceControllerAllowlistAndEncryptedTrackIdHashing() {
        assertTrue(OpenListAudioService.isTrustedSystemControllerPackage("com.android.systemui"))
        assertTrue(OpenListAudioService.isTrustedSystemControllerPackage("com.google.android.projection.gearhead"))
        assertTrue(OpenListAudioService.isTrustedSystemControllerPackage("com.android.bluetooth"))
        assertTrue(OpenListAudioService.isTrustedSystemControllerPackage("com.android.wearable.app"))

        assertFalse(OpenListAudioService.isTrustedSystemControllerPackage("com.evil.app"))
        assertFalse(OpenListAudioService.isTrustedSystemControllerPackage("com.android.systemui.evil"))
        assertFalse(OpenListAudioService.isTrustedSystemControllerPackage(""))
        assertFalse(OpenListAudioService.isTrustedSystemControllerPackage("   "))
        assertFalse(OpenListAudioService.isTrustedSystemControllerPackage(null))

        // Verify AudioTrackItem encrypted flag & deterministic SHA-256 mediaId hashing contract
        // (note: AudioPlayerManager.resolveMediaId uses "crypt:${DiskImageCache.sha256Hex("${track.serverId}|${track.path}")}")
        val encryptedTrack = AudioTrackItem(
            id = "srv-1|/vault/private_diary_recording.flac",
            serverId = "srv-1",
            serverName = "Home NAS",
            path = "/vault/private_diary_recording.flac",
            title = "private_diary_recording.flac",
            url = "http://127.0.0.1:45678/crypt/abc/track.flac",
            isEncrypted = true,
        )
        val hashedMediaId = "crypt:${DiskImageCache.sha256Hex("${encryptedTrack.serverId}|${encryptedTrack.path}")}"
        assertTrue(hashedMediaId.startsWith("crypt:"))
        assertEquals(6 + 64, hashedMediaId.length)
        assertFalse(hashedMediaId.contains("private_diary_recording"))
        assertFalse(hashedMediaId.contains("/vault/"))
        assertNotEquals(encryptedTrack.id, hashedMediaId)
    }

    // -------------------------------------------------------------------------
    // AND-CORE-09: RcloneCryptEngine isDir handling for off & directoryNameEncryption=false
    // -------------------------------------------------------------------------

    @Test
    fun testAndCore09RcloneCryptEngineIsDirOffModeAndDirectoryNameEncryptionFalse() {
        // 1. filenameEncryption = "off" with ".bin" suffix: files get ".bin", dirs do NOT
        val offProfile = CryptProfile(
            id = "crypt-off-isdir",
            serverId = "srv-1",
            mountPath = "/crypt",
            remotePath = "/raw_crypt",
            filenameEncryption = "off",
            directoryNameEncryption = false,
            encryptedSuffix = ".bin",
        )
        val offEngine = RcloneCryptEngine.engine(offProfile, "pw-off", "salt-off")
        assertNotNull(offEngine)

        assertEquals(
            "/raw_crypt/movies/clip.mp4.bin",
            offEngine!!.encryptedRemotePath("/crypt/movies/clip.mp4", isDir = false),
        )
        assertEquals(
            "/raw_crypt/movies/clip.mp4.bin",
            offEngine.encryptedRemotePath("/crypt/movies/clip.mp4"),
        )
        assertEquals(
            "/raw_crypt/movies",
            offEngine.encryptedRemotePath("/crypt/movies", isDir = true),
        )
        assertEquals(
            "/raw_crypt/movies/season1",
            offEngine.encryptedRemotePath("/crypt/movies/season1", isDir = true),
        )
        assertEquals(
            "/raw_crypt/movies",
            offEngine.resolveEncryptedRemotePath("/crypt/movies", isDir = true),
        )
        assertEquals(
            "/raw_crypt/movies/clip.mp4.bin",
            offEngine.resolveEncryptedRemotePath("/crypt/movies/clip.mp4", isDir = false),
        )

        // 2. filenameEncryption = "standard" with directoryNameEncryption = false
        val noDirEncProfile = CryptProfile(
            id = "crypt-std-nodir",
            serverId = "srv-1",
            mountPath = "/crypt",
            remotePath = "/raw_crypt",
            filenameEncryption = "standard",
            directoryNameEncryption = false,
            filenameEncoding = "base32",
        )
        val noDirEngine = RcloneCryptEngine.engine(noDirEncProfile, "pw-std", "salt-std")
        assertNotNull(noDirEngine)

        // Directory path must leave every directory segment unencrypted
        assertEquals(
            "/raw_crypt/Season 01/Extras",
            noDirEngine!!.encryptedRemotePath("/crypt/Season 01/Extras", isDir = true),
        )
        assertEquals(
            "Extras",
            noDirEngine.decryptedLastComponent("/raw_crypt/Season 01/Extras", isDir = true),
        )

        // File path under plaintext directory encrypts ONLY the final file segment
        val encFilePath = noDirEngine.encryptedRemotePath("/crypt/Season 01/episode01.mkv", isDir = false)
        assertNotNull(encFilePath)
        assertTrue(
            "Parent directory must remain plaintext when directoryNameEncryption=false: $encFilePath",
            encFilePath!!.startsWith("/raw_crypt/Season 01/"),
        )
        val encLeaf = encFilePath.removePrefix("/raw_crypt/Season 01/")
        assertNotEquals("episode01.mkv", encLeaf)
        assertEquals("episode01.mkv", noDirEngine.decryptedLastComponent(encFilePath, isDir = false))
    }

    // -------------------------------------------------------------------------
    // AND-CORE-13: CryptLocalProxyServer Host allowlist & Cache-Control: no-store
    // -------------------------------------------------------------------------

    @Test
    fun testAndCore13CryptLocalProxyLoopbackHostValidationAndNoStoreHeader() {
        assertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1:8080"))
        assertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("localhost:8080"))
        assertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("LOCALHOST:8080", expectedPort = 8080))
        assertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1:8080", expectedPort = 8080))
        assertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1"))
        assertTrue(CryptLocalProxyServer.isAllowedLoopbackHost(null))

        assertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1:8080", expectedPort = 9090))
        assertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("evil.com:8080"))
        assertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("192.168.1.5:8080"))
        assertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1.evil.com:8080"))
        assertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1@evil.com:8080"))
        assertFalse(CryptLocalProxyServer.isAllowedLoopbackHost(""))
        assertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("   "))

        // Live loopback socket check: foreign Host header -> 403 Forbidden + Cache-Control: no-store;
        // valid loopback Host header -> 200 OK + Cache-Control: no-store
        val tempDir = Files.createTempDirectory("crypt_proxy_host_test_").toFile()
        val mockServer = MockWebServer()
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        var proxyServer: CryptLocalProxyServer? = null

        try {
            val password = "host-test-password"
            val salt = "host-test-salt"
            val profile = CryptProfile(
                id = "host-test-prof",
                serverId = "mock-srv",
                mountPath = "/crypt",
                remotePath = "/raw_crypt",
            )
            val engine = RcloneCryptEngine.engine(profile, password, salt)!!
            val plaintext = ByteArray(1024).also { Random(99L).nextBytes(it) }
            val plainFile = File(tempDir, "note.txt").apply { writeBytes(plaintext) }
            val encFile = File(tempDir, "note.txt.rclone")
            engine.encryptFile(plainFile, encFile)
            val encryptedBytes = encFile.readBytes()

            mockServer.start()
            val mockBaseUrl = mockServer.url("/").toString().trimEnd('/')
            mockServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    if (path == "/api/fs/link" && request.method == "POST") {
                        val directUrl = "$mockBaseUrl/raw/note.bin"
                        return MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody("""{"code":200,"message":"success","data":{"url":"$directUrl"}}""")
                    }
                    if (path == "/raw/note.bin") {
                        val range = request.getHeader("Range")
                        if (range != null && range.startsWith("bytes=")) {
                            val parts = range.removePrefix("bytes=").split("-")
                            val start = parts[0].toInt()
                            val reqEnd = parts.getOrNull(1)?.toIntOrNull() ?: encryptedBytes.lastIndex
                            val clampedEnd = minOf(reqEnd, encryptedBytes.lastIndex)
                            val slice = encryptedBytes.copyOfRange(start, clampedEnd + 1)
                            return MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Type", "application/octet-stream")
                                .setHeader("Content-Range", "bytes $start-$clampedEnd/${encryptedBytes.size}")
                                .setBody(Buffer().write(slice))
                        }
                        return MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/octet-stream")
                            .setBody(Buffer().write(encryptedBytes))
                    }
                    return MockResponse().setResponseCode(404)
                }
            }

            proxyServer = CryptLocalProxyServer(
                blockStore = CiphertextBlockStore(
                    ephemeralDir = File(tempDir, "eph"),
                    pinnedDir = File(tempDir, "pin"),
                ),
                guardrailMonitor = ResourceGuardrailMonitor(),
                httpClient = client,
            )
            val registered = proxyServer.registerSession(
                context = CryptDirectContext(
                    server = ServerConfig(
                        id = "mock-srv",
                        name = "Mock",
                        baseUrlString = mockBaseUrl,
                        authMode = AuthMode.TOKEN,
                    ),
                    adminToken = "test-token",
                    profile = profile,
                    password = password,
                    salt = salt,
                ),
                virtualOrRemotePath = "/crypt/note.txt",
                fileName = "note.txt",
                allowTailPrefetch = false,
            )
            assertNotNull(registered)
            val uri = URI(registered!!.proxyUrl)
            val port = uri.port
            val reqPath = uri.rawPath

            // Foreign Host -> 403 + Cache-Control: no-store
            val evilResponse = sendRawHttpHead(port, reqPath, "evil.com:$port")
            assertTrue("Expected 403 for foreign Host, got: ${evilResponse.first}", evilResponse.first.startsWith("HTTP/1.1 403"))
            assertEquals("no-store", evilResponse.second["cache-control"])

            // Valid loopback Host -> 200 + Cache-Control: no-store
            val okResponse = sendRawHttpHead(port, reqPath, "127.0.0.1:$port")
            assertTrue("Expected 200 for 127.0.0.1 Host, got: ${okResponse.first}", okResponse.first.startsWith("HTTP/1.1 200"))
            assertEquals("no-store", okResponse.second["cache-control"])
        } finally {
            proxyServer?.stop()
            runCatching { mockServer.shutdown() }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // AND-UI-02: Underlying pure-JVM scheme & local/private host guards backing
    // WebPreviewScreen.isBlockedSandboxedNavigationUri
    // -------------------------------------------------------------------------

    @Test
    fun testAndUi02SandboxedNavigationUnderlyingSchemeAndHostGuards() {
        // Dangerous schemes rejected by PathUtils.resolveMediaUrl
        val serverBase = "https://files.example.com"
        for (blocked in listOf(
            "data:text/html,<script>alert(1)</script>",
            "javascript:alert(1)",
            "file:///etc/hosts",
            "content://com.openlist.android.fileprovider/offline_media/a.html",
            "blob:https://files.example.com/uuid",
            "intent:#Intent;end",
        )) {
            assertNull("Expected dangerous URI to be blocked: $blocked", PathUtils.resolveMediaUrl(blocked, serverBase))
        }

        // Loopback & private hosts blocked from sandboxed WebView external navigation
        for (localHost in listOf(
            "127.0.0.1",
            "localhost",
            "::1",
            "192.168.1.1",
            "10.0.0.1",
            "172.16.0.1",
            "169.254.169.254",
            "100.64.0.1",
            "nas.local",
        )) {
            assertTrue(
                "Expected local/private host to be flagged: $localHost",
                PathUtils.isLoopbackHost(localHost) || PathUtils.isLocalOrPrivateHost(localHost),
            )
        }

        // Public host is not local/loopback
        assertFalse(PathUtils.isLoopbackHost("example.com"))
        assertFalse(PathUtils.isLocalOrPrivateHost("example.com"))
    }

    // -------------------------------------------------------------------------
    // Wave 2: AppState.load onBeforeLoaded ordering (AND-CORE-03) and
    // memory-only / ephemeral crypt cache cleanup (AND-CORE-02 / AND-UI-04)
    // -------------------------------------------------------------------------

    @Test
    fun testWave2AppStateOnBeforeLoadedOrderingAndEphemeralCachePurge() = runTest {
        val prefs = InMemoryPreferencesStore(
            PersistedAppData(settings = AppSettings(appLockEnabled = true)),
        )
        val appState = AppState(
            credentialStore = InMemoryCredentialStore(),
            preferencesStore = prefs,
            scope = backgroundScope,
        )

        var callbackInvoked = false
        var isLoadedDuringCallback: Boolean? = null
        var seenAppLockEnabled: Boolean? = null

        appState.load(
            onBeforeLoaded = { loadedSettings ->
                callbackInvoked = true
                isLoadedDuringCallback = appState.isLoaded.value
                seenAppLockEnabled = loadedSettings.appLockEnabled
            },
        )

        assertTrue("onBeforeLoaded callback must be invoked during load()", callbackInvoked)
        assertEquals(
            "isLoaded must still be false during onBeforeLoaded so AppLock arms before UI renders",
            false,
            isLoadedDuringCallback,
        )
        assertEquals(true, seenAppLockEnabled)
        assertTrue("isLoaded must transition to true after load() completes", appState.isLoaded.value)

        // Memory-only DiskImageCache storage writes zero disk files and clears cleanly on scrub
        val rootDir = Files.createTempDirectory("wave2_cache_scrub_").toFile()
        try {
            val imgDir = File(rootDir, "img_cache")
            val diskImageCache = DiskImageCache(cacheDir = imgDir)
            val thumbBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
            diskImageCache.putMemoryOnly("crypt-thumb-key", thumbBytes)

            assertArrayEquals(thumbBytes, diskImageCache.getMemoryOnly("crypt-thumb-key"))
            assertTrue(
                "putMemoryOnly must write zero files to disk",
                imgDir.listFiles().orEmpty().isEmpty(),
            )
            diskImageCache.clearMemory()
            assertNull(diskImageCache.getMemoryOnly("crypt-thumb-key"))

            // PreviewFileCache isolates crypt temp files outside preview_cache and purges them
            val previewDir = File(rootDir, "openlist_preview_cache")
            val previewCache = PreviewFileCache(cacheDir = previewDir)
            assertEquals("openlist_crypt_tmp", previewCache.cryptTempDirectory.name)
            assertEquals("openlist_exports", previewCache.shareExportDirectory.name)

            previewCache.cryptTempDirectory.mkdirs()
            previewCache.shareExportDirectory.mkdirs()
            val tmpSecret = File(previewCache.cryptTempDirectory, "dec.pdf").apply { writeText("secret") }
            val tmpExport = File(previewCache.shareExportDirectory, "share.pdf").apply { writeText("share") }
            assertTrue(tmpSecret.exists())
            assertTrue(tmpExport.exists())

            previewCache.purgeCryptTempFiles()
            assertFalse("purgeCryptTempFiles must remove ephemeral crypt files", tmpSecret.exists())
            assertFalse("purgeCryptTempFiles must remove staged share exports", tmpExport.exists())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    private fun sendRawHttpHead(
        port: Int,
        path: String,
        hostHeader: String,
    ): Pair<String, Map<String, String>> {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            val req = "HEAD $path HTTP/1.1\r\nHost: $hostHeader\r\nConnection: close\r\n\r\n"
            out.write(req.toByteArray(Charsets.US_ASCII))
            out.flush()

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
            val statusLine = reader.readLine().orEmpty()
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }
            return statusLine to headers
        }
    }
}
