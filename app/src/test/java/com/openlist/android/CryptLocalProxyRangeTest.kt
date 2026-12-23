package com.openlist.android

import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.AuthMode
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.ucdp.CryptLocalProxyServer
import com.openlist.android.core.ucdp.RangeParseResult
import com.openlist.android.core.ucdp.ResourceGuardrailMonitor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.TimeUnit

class CryptLocalProxyRangeTest {

    @After
    fun tearDown() {
        RcloneCryptEngine.clearCache()
    }

    @Test
    fun testParseRangeAllRfc7233Cases() {
        // Missing / blank / non-bytes / multi-range -> Full
        assertEquals(RangeParseResult.Full, CryptLocalProxyServer.parseRange(null, 1000L))
        assertEquals(RangeParseResult.Full, CryptLocalProxyServer.parseRange("", 1000L))
        assertEquals(RangeParseResult.Full, CryptLocalProxyServer.parseRange("   ", 1000L))
        assertEquals(RangeParseResult.Full, CryptLocalProxyServer.parseRange("items=0-10", 1000L))
        assertEquals(RangeParseResult.Full, CryptLocalProxyServer.parseRange("bytes=0-10, 20-30", 1000L))

        // Closed range bytes=0-99
        assertEquals(
            RangeParseResult.Partial(0L, 99L),
            CryptLocalProxyServer.parseRange("bytes=0-99", 1000L),
        )

        // Open-ended range bytes=50-
        assertEquals(
            RangeParseResult.Partial(50L, 999L),
            CryptLocalProxyServer.parseRange("bytes=50-", 1000L),
        )

        // Suffix range bytes=-20 and suffix larger than total
        assertEquals(
            RangeParseResult.Partial(980L, 999L),
            CryptLocalProxyServer.parseRange("bytes=-20", 1000L),
        )
        assertEquals(
            RangeParseResult.Partial(0L, 999L),
            CryptLocalProxyServer.parseRange("bytes=-5000", 1000L),
        )

        // End beyond total clamped to total - 1
        assertEquals(
            RangeParseResult.Partial(0L, 999L),
            CryptLocalProxyServer.parseRange("bytes=0-99999", 1000L),
        )

        // Unsatisfiable: inverted, start >= total, zero suffix, malformed, and total == 0
        assertEquals(
            RangeParseResult.Unsatisfiable,
            CryptLocalProxyServer.parseRange("bytes=100-50", 1000L),
        )
        assertEquals(
            RangeParseResult.Unsatisfiable,
            CryptLocalProxyServer.parseRange("bytes=1000-2000", 1000L),
        )
        assertEquals(
            RangeParseResult.Unsatisfiable,
            CryptLocalProxyServer.parseRange("bytes=-0", 1000L),
        )
        assertEquals(
            RangeParseResult.Unsatisfiable,
            CryptLocalProxyServer.parseRange("bytes=-", 1000L),
        )
        assertEquals(
            RangeParseResult.Unsatisfiable,
            CryptLocalProxyServer.parseRange("bytes=abc-def", 1000L),
        )
        assertEquals(
            RangeParseResult.Unsatisfiable,
            CryptLocalProxyServer.parseRange("bytes=0-0", 0L),
        )
        assertEquals(
            RangeParseResult.Unsatisfiable,
            CryptLocalProxyServer.parseRange("bytes=-10", 0L),
        )
    }

    @Test
    fun testEndToEndLoopbackProxyServesMultiBlockDecryptedRanges() {
        val tempDir = Files.createTempDirectory("crypt_proxy_e2e_").toFile()
        val mockServer = MockWebServer()
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        var proxyServer: CryptLocalProxyServer? = null

        try {
            val password = "proxy-e2e-password"
            val salt = "proxy-e2e-salt"
            val profile = CryptProfile(
                id = "proxy-e2e-prof",
                serverId = "mock-srv",
                mountPath = "/crypt",
                remotePath = "/raw_crypt",
                filenameEncryption = "standard",
                directoryNameEncryption = true,
                filenameEncoding = "base32",
            )
            val engine = RcloneCryptEngine.engine(profile, password, salt)!!

            // Multi-block plaintext (180,000 B = 2 full 64 KiB blocks + 48,928 B third block)
            val plainSize = 180_000
            val plaintext = ByteArray(plainSize).also { Random(424242L).nextBytes(it) }
            val plainFile = File(tempDir, "movie.mp4").apply { writeBytes(plaintext) }
            val encFile = File(tempDir, "movie.mp4.rclone")
            engine.encryptFile(plainFile, encFile)
            val encryptedBytes = encFile.readBytes()

            val expectedRemotePath = engine.resolveEncryptedRemotePath("/crypt/movie.mp4")!!
            val capturedLinkBody = java.util.concurrent.atomic.AtomicReference<String?>(null)
            mockServer.start()
            val mockBaseUrl = mockServer.url("/").toString().trimEnd('/')

            mockServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    if (path == "/api/fs/link" && request.method == "POST") {
                        capturedLinkBody.set(request.body.readUtf8())
                        val directUrl = "$mockBaseUrl/raw/blob.bin"
                        val json = """{"code":200,"message":"success","data":{"url":"$directUrl","header":{"X-Upstream":["ok"]}}}"""
                        return MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody(json)
                    }

                    if (path == "/raw/blob.bin") {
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
            val guardrail = ResourceGuardrailMonitor()
            proxyServer = CryptLocalProxyServer(
                blockStore = blockStore,
                guardrailMonitor = guardrail,
                httpClient = client,
            )

            val context = CryptDirectContext(
                server = ServerConfig(
                    id = "mock-srv",
                    name = "Mock",
                    baseUrlString = mockBaseUrl,
                    authMode = AuthMode.TOKEN,
                ),
                adminToken = "test-admin-token",
                profile = profile,
                password = password,
                salt = salt,
            )

            val registered = proxyServer.registerSession(
                context = context,
                virtualOrRemotePath = "/crypt/movie.mp4",
                fileName = "movie.mp4",
                allowTailPrefetch = false,
            )
            assertNotNull(registered)
            val proxyUrl = registered!!.proxyUrl
            assertTrue("Proxy URL must bind to loopback 127.0.0.1", proxyUrl.startsWith("http://127.0.0.1:"))

            // 1. HEAD request returns 200 OK with exact plaintext Content-Length & video/mp4
            client.newCall(Request.Builder().url(proxyUrl).head().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("bytes", resp.header("Accept-Ranges"))
                assertEquals(plainSize.toString(), resp.header("Content-Length"))
                assertEquals("video/mp4", resp.header("Content-Type"))
            }

            // 2. Cross-block partial Range request spanning blocks 0, 1, and 2 (65500..131200)
            val rangeStart = 65_500
            val rangeEnd = 131_200
            client.newCall(
                Request.Builder()
                    .url(proxyUrl)
                    .header("Range", "bytes=$rangeStart-$rangeEnd")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(206, resp.code)
                assertEquals("bytes", resp.header("Accept-Ranges"))
                assertEquals("bytes $rangeStart-$rangeEnd/$plainSize", resp.header("Content-Range"))
                assertEquals((rangeEnd - rangeStart + 1).toString(), resp.header("Content-Length"))
                val body = resp.body!!.bytes()
                assertArrayEquals(plaintext.copyOfRange(rangeStart, rangeEnd + 1), body)
            }

            // 3. Suffix Range request (last 1024 bytes)
            client.newCall(
                Request.Builder()
                    .url(proxyUrl)
                    .header("Range", "bytes=-1024")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(206, resp.code)
                assertEquals("bytes ${plainSize - 1024}-${plainSize - 1}/$plainSize", resp.header("Content-Range"))
                val body = resp.body!!.bytes()
                assertArrayEquals(plaintext.copyOfRange(plainSize - 1024, plainSize), body)
            }

            // 4. Full GET returns complete decrypted plaintext byte-for-byte
            client.newCall(Request.Builder().url(proxyUrl).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals(plainSize.toString(), resp.header("Content-Length"))
                val body = resp.body!!.bytes()
                assertArrayEquals(plaintext, body)
            }

            // 5. Out-of-bounds Range returns 416 Range Not Satisfiable
            client.newCall(
                Request.Builder()
                    .url(proxyUrl)
                    .header("Range", "bytes=200000-250000")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(416, resp.code)
                assertEquals("bytes */$plainSize", resp.header("Content-Range"))
            }

            // 6. Disallowed HTTP method (POST) returns 405
            client.newCall(
                Request.Builder()
                    .url(proxyUrl)
                    .post("".toRequestBody(null))
                    .build()
            ).execute().use { resp ->
                assertEquals(405, resp.code)
            }

            // 7. Unknown session returns 404
            val baseProxyOrigin = proxyUrl.substringBefore("/crypt/")
            client.newCall(
                Request.Builder().url("$baseProxyOrigin/crypt/doesnotexist/movie.mp4").get().build()
            ).execute().use { resp ->
                assertEquals(404, resp.code)
            }

            // Verify /api/fs/link was invoked with the encrypted remote path
            val linkBody = capturedLinkBody.get()
            assertNotNull("Expected /api/fs/link POST request", linkBody)
            assertTrue(
                "Expected /api/fs/link request to reference encrypted remote path $expectedRemotePath, got: $linkBody",
                linkBody!!.contains(expectedRemotePath),
            )
        } finally {
            proxyServer?.stop()
            mockServer.shutdown()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testSessionEvictionPastMaxSessions() {
        val tempDir = Files.createTempDirectory("crypt_proxy_evict_").toFile()
        val blockStore = CiphertextBlockStore(
            ephemeralDir = File(tempDir, "eph"),
            pinnedDir = File(tempDir, "pin"),
        )
        val proxyServer = CryptLocalProxyServer(
            blockStore = blockStore,
            guardrailMonitor = ResourceGuardrailMonitor(),
        )
        try {
            val profile = CryptProfile(
                id = "evict-prof",
                serverId = "srv-evict",
                mountPath = "/crypt",
                remotePath = "/raw_crypt",
            )
            val context = CryptDirectContext(
                server = ServerConfig(
                    id = "srv-evict",
                    name = "Evict",
                    baseUrlString = "http://127.0.0.1:5244",
                    authMode = AuthMode.TOKEN,
                ),
                adminToken = "tok",
                profile = profile,
                password = "pw",
                salt = "salt",
            )

            val registered = (0 until CryptLocalProxyServer.MAX_SESSIONS + 2).map { idx ->
                proxyServer.registerSession(
                    context = context,
                    virtualOrRemotePath = "/crypt/file_$idx.mp4",
                    fileName = "file_$idx.mp4",
                    allowTailPrefetch = false,
                )!!
            }

            // Oldest 2 sessions must be evicted once MAX_SESSIONS (12) is exceeded
            org.junit.Assert.assertNull(proxyServer.getSession(registered[0].sessionId))
            org.junit.Assert.assertNull(proxyServer.getSession(registered[1].sessionId))
            for (i in 2 until registered.size) {
                assertNotNull(proxyServer.getSession(registered[i].sessionId))
            }
        } finally {
            proxyServer.stop()
            tempDir.deleteRecursively()
        }
    }
}
