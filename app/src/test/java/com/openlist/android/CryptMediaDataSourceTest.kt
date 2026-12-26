package com.openlist.android

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.AuthMode
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.ucdp.CryptDirectSessionRegistry
import com.openlist.android.core.ucdp.CryptFileSession
import com.openlist.android.core.ucdp.CryptLocalProxyServer
import com.openlist.android.core.ucdp.CryptMediaDataSource
import com.openlist.android.core.ucdp.CryptMediaDataSourceFactory
import com.openlist.android.core.ucdp.ResourceGuardrailMonitor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class CryptMediaDataSourceTest {

    private data class EncryptedFixture(
        val tempDir: File,
        val mockServer: MockWebServer,
        val proxyServer: CryptLocalProxyServer,
        val session: CryptFileSession,
        val plaintext: ByteArray,
    ) : AutoCloseable {
        override fun close() {
            runCatching { session.invalidate() }
            runCatching { proxyServer.stop() }
            runCatching { mockServer.shutdown() }
            runCatching { tempDir.deleteRecursively() }
        }
    }

    @After
    fun tearDown() {
        CryptDirectSessionRegistry.scrubAll()
        RcloneCryptEngine.clearCache()
    }

    private fun createEncryptedFixture(plainSize: Int = 300_000, seed: Long = 20260409L): EncryptedFixture {
        val tempDir = Files.createTempDirectory("crypt_media_ds_test_").toFile()
        val mockServer = MockWebServer()
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

        val password = "media3-direct-password"
        val salt = "media3-direct-salt"
        val profile = CryptProfile(
            id = "media3-direct-prof",
            serverId = "mock-srv-media3",
            mountPath = "/crypt",
            remotePath = "/raw_crypt",
            filenameEncryption = "standard",
            directoryNameEncryption = true,
            filenameEncoding = "base32",
        )
        val engine = RcloneCryptEngine.engine(profile, password, salt)!!

        val plaintext = ByteArray(plainSize).also { bytes ->
            Random(seed).nextBytes(bytes)
            // Guarantee non-zero bytes in the first buffer window for zeroing verification
            for (i in 0 until minOf(1024, plainSize)) {
                if (bytes[i] == 0.toByte()) {
                    bytes[i] = 0x5A
                }
            }
        }
        val plainFile = File(tempDir, "clip.mp4").apply { writeBytes(plaintext) }
        val encFile = File(tempDir, "clip.mp4.rclone")
        engine.encryptFile(plainFile, encFile)
        val encryptedBytes = encFile.readBytes()

        mockServer.start()
        val mockBaseUrl = mockServer.url("/").toString().trimEnd('/')
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path == "/api/fs/link" && request.method == "POST") {
                    val directUrl = "$mockBaseUrl/raw/clip.bin"
                    val json = """{"code":200,"message":"success","data":{"url":"$directUrl"}}"""
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(json)
                }
                if (path == "/raw/clip.bin") {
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

        val blockStore = CiphertextBlockStore(
            ephemeralDir = File(tempDir, "cache_eph"),
            pinnedDir = File(tempDir, "cache_pin"),
        )
        val proxyServer = CryptLocalProxyServer(
            blockStore = blockStore,
            guardrailMonitor = ResourceGuardrailMonitor(),
            httpClient = client,
        )
        val context = CryptDirectContext(
            server = ServerConfig(
                id = "mock-srv-media3",
                name = "Mock",
                baseUrlString = mockBaseUrl,
                authMode = AuthMode.TOKEN,
            ),
            adminToken = "test-admin-token",
            profile = profile,
            password = password,
            salt = salt,
        )
        val session = proxyServer.createDirectSession(
            context = context,
            virtualOrRemotePath = "/crypt/clip.mp4",
            fileName = "clip.mp4",
            allowTailPrefetch = false,
        )!!

        return EncryptedFixture(
            tempDir = tempDir,
            mockServer = mockServer,
            proxyServer = proxyServer,
            session = session,
            plaintext = plaintext,
        )
    }

    @Test
    fun registryRegisterResolveUnregisterAndScrubAllWorkCleanly() {
        createEncryptedFixture(plainSize = 4096).use { fixtureA ->
            createEncryptedFixture(plainSize = 4096, seed = 999L).use { fixtureB ->
                assertEquals(0, CryptDirectSessionRegistry.activeSessionCount())

                val keyA = CryptDirectSessionRegistry.registerKey(fixtureA.session)
                val uriA = CryptDirectSessionRegistry.buildUriString(keyA)
                assertTrue(uriA.startsWith("openlist-crypt://"))
                assertEquals(keyA, CryptDirectSessionRegistry.extractSessionKey(uriA))
                assertSame(fixtureA.session, CryptDirectSessionRegistry.resolveKey(keyA))
                assertSame(fixtureA.session, CryptDirectSessionRegistry.resolveKey(uriA))
                assertEquals(1, CryptDirectSessionRegistry.activeSessionCount())

                val keyB = CryptDirectSessionRegistry.registerKey(fixtureB.session, key = "deterministic-key-b")
                assertEquals("deterministic-key-b", keyB)
                assertSame(fixtureB.session, CryptDirectSessionRegistry.resolveKey("openlist-crypt://deterministic-key-b"))
                assertEquals(2, CryptDirectSessionRegistry.activeSessionCount())

                // Reject invalid/traversal keys & non-crypt schemes
                assertNull(CryptDirectSessionRegistry.extractSessionKey("https://example.com/abc"))
                assertNull(CryptDirectSessionRegistry.extractSessionKey("openlist-crypt://../escape"))
                assertNull(CryptDirectSessionRegistry.resolveKey("../escape"))

                // Unregister single session
                CryptDirectSessionRegistry.unregisterKey(uriA)
                assertNull(CryptDirectSessionRegistry.resolveKey(keyA))
                assertEquals(1, CryptDirectSessionRegistry.activeSessionCount())
                assertSame(fixtureB.session, CryptDirectSessionRegistry.resolveKey(keyB))

                // Scrub all clears remaining sessions for AppLock
                CryptDirectSessionRegistry.scrubAll()
                assertEquals(0, CryptDirectSessionRegistry.activeSessionCount())
                assertNull(CryptDirectSessionRegistry.resolveKey(keyB))
            }
        }
    }

    @Test
    fun dataSourceReadsFullMultiBlockPayloadSeekAndEofAccurately() {
        // 300,000 bytes spans 5 Rclone blocks (64 KiB each) AND exceeds the 256 KiB readBuffer
        createEncryptedFixture(plainSize = 300_000).use { fixture ->
            val dataSource = CryptMediaDataSourceFactory().createDataSource() as CryptMediaDataSource
            try {
                // 1. Full sequential read across 256 KiB readBuffer refill boundary
                val totalRemaining = dataSource.openResolvedSession(
                    session = fixture.session,
                    startPos = 0L,
                    requestedLength = C.LENGTH_UNSET.toLong(),
                )
                assertEquals(fixture.plaintext.size.toLong(), totalRemaining)

                // Zero-length read returns 0
                assertEquals(0, dataSource.read(ByteArray(16), 0, 0))

                val out = ByteArrayOutputStream(fixture.plaintext.size)
                val chunkSizes = intArrayOf(4_096, 17_321, 65_536, 13_337)
                var step = 0
                while (true) {
                    val reqLen = chunkSizes[step % chunkSizes.size]
                    val buf = ByteArray(reqLen)
                    val read = dataSource.read(buf, 0, reqLen)
                    if (read == C.RESULT_END_OF_INPUT) break
                    assertTrue(read > 0)
                    out.write(buf, 0, read)
                    step++
                }
                assertArrayEquals(fixture.plaintext, out.toByteArray())
                assertEquals(C.RESULT_END_OF_INPUT, dataSource.read(ByteArray(64), 0, 64))
                dataSource.close()

                // 2. Mid-stream bounded seek spanning Rclone blocks 1..3 (65,500 .. 215,499)
                val seekStart = 65_500L
                val seekLen = 150_000L
                val openedSliceLen = dataSource.openResolvedSession(
                    session = fixture.session,
                    startPos = seekStart,
                    requestedLength = seekLen,
                )
                assertEquals(seekLen, openedSliceLen)

                val sliceOut = ByteArrayOutputStream(seekLen.toInt())
                val scratch = ByteArray(8_192)
                while (true) {
                    val read = dataSource.read(scratch, 0, scratch.size)
                    if (read == C.RESULT_END_OF_INPUT) break
                    sliceOut.write(scratch, 0, read)
                }
                assertArrayEquals(
                    fixture.plaintext.copyOfRange(seekStart.toInt(), (seekStart + seekLen).toInt()),
                    sliceOut.toByteArray(),
                )
                dataSource.close()

                // 3. Tail open to EOF
                val tailStart = fixture.plaintext.size.toLong() - 2_048L
                val tailRemaining = dataSource.openResolvedSession(
                    session = fixture.session,
                    startPos = tailStart,
                    requestedLength = C.LENGTH_UNSET.toLong(),
                )
                assertEquals(2_048L, tailRemaining)
                val tailBuf = ByteArray(4_096)
                val tailRead = dataSource.read(tailBuf, 0, tailBuf.size)
                assertEquals(2_048, tailRead)
                assertArrayEquals(
                    fixture.plaintext.copyOfRange(tailStart.toInt(), fixture.plaintext.size),
                    tailBuf.copyOf(tailRead),
                )
                assertEquals(C.RESULT_END_OF_INPUT, dataSource.read(tailBuf, 0, tailBuf.size))

                // 4. Exact EOF open returns 0 bytes remaining
                assertEquals(
                    0L,
                    dataSource.openResolvedSession(
                        session = fixture.session,
                        startPos = fixture.plaintext.size.toLong(),
                        requestedLength = C.LENGTH_UNSET.toLong(),
                    ),
                )
                assertEquals(C.RESULT_END_OF_INPUT, dataSource.read(tailBuf, 0, tailBuf.size))
            } finally {
                dataSource.close()
            }
        }
    }

    @Test
    fun dataSourceRejectsOutOfRangeOpenAndZeroesReadBufferOnClose() {
        createEncryptedFixture(plainSize = 16_384).use { fixture ->
            val dataSource = CryptMediaDataSource()
            try {
                // Negative start position -> ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                try {
                    dataSource.openResolvedSession(fixture.session, startPos = -1L)
                    fail("Expected DataSourceException for negative start position")
                } catch (e: DataSourceException) {
                    assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, e.reason)
                }

                // Start position past plaintext EOF -> ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                try {
                    dataSource.openResolvedSession(fixture.session, startPos = 16_385L)
                    fail("Expected DataSourceException for startPos > plaintextSize")
                } catch (e: DataSourceException) {
                    assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, e.reason)
                }

                // Negative explicit length (other than LENGTH_UNSET) -> ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                try {
                    dataSource.openResolvedSession(fixture.session, startPos = 0L, requestedLength = -2L)
                    fail("Expected DataSourceException for negative requestedLength")
                } catch (e: DataSourceException) {
                    assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, e.reason)
                }

                // Populate readBuffer via a real read, then verify close() zeroes all plaintext bytes
                assertEquals(16_384L, dataSource.openResolvedSession(fixture.session, startPos = 0L))
                val firstChunk = ByteArray(1024)
                assertEquals(1024, dataSource.read(firstChunk, 0, firstChunk.size))

                val readBufferField = CryptMediaDataSource::class.java.getDeclaredField("readBuffer").apply {
                    isAccessible = true
                }
                val bufferBeforeClose = readBufferField.get(dataSource) as ByteArray
                assertNotNull(bufferBeforeClose)
                assertTrue("readBuffer should be populated after read", bufferBeforeClose.isNotEmpty())
                assertTrue(
                    "readBuffer should contain non-zero plaintext before close()",
                    bufferBeforeClose.any { it != 0.toByte() },
                )

                dataSource.close()

                assertTrue(
                    "close() must zero every byte in the previously populated readBuffer",
                    bufferBeforeClose.all { it == 0.toByte() },
                )
                val bufferAfterClose = readBufferField.get(dataSource) as ByteArray
                assertEquals(0, bufferAfterClose.size)
            } finally {
                dataSource.close()
            }
        }
    }
}
