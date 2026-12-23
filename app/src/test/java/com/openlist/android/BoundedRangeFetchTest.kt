package com.openlist.android

import com.openlist.android.data.network.BoundedFetchException
import com.openlist.android.data.network.BoundedRangeFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher as MockDispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Random
import java.util.concurrent.TimeUnit

class BoundedRangeFetchTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 32
                }
            )
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun testSequentialAnd12Concurrent206RangeFetches() = runTest {
        val blob = ByteArray(256 * 1024).also { Random(777L).nextBytes(it) }
        server.dispatcher = object : MockDispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range").orEmpty()
                val match = Regex("^bytes=(\\d+)-(\\d+)$").find(range)
                    ?: return MockResponse().setResponseCode(400)
                val start = match.groupValues[1].toInt()
                val end = minOf(match.groupValues[2].toInt(), blob.lastIndex)
                val slice = blob.copyOfRange(start, end + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "application/octet-stream")
                    .setHeader("Content-Range", "bytes $start-$end/${blob.size}")
                    .setBody(Buffer().write(slice))
            }
        }

        val url = server.url("/file.bin").toString()

        // 3 sequential fetches
        for (i in 0 until 3) {
            val start = i * 4096
            val end = start + 4095
            val res = BoundedRangeFetcher.fetchRange(
                client = client,
                url = url,
                headers = mapOf("Range" to "bytes=$start-$end"),
                expectedMaxBytes = 4096L,
                rejectFull200 = true,
            )
            assertEquals(206, res.statusCode)
            assertFalse(res.hitLimit)
            assertEquals("bytes $start-$end/${blob.size}", res.contentRange)
            assertArrayEquals(blob.copyOfRange(start, end + 1), res.data)
        }

        // 12 concurrent fetches
        val jobs = (0 until 12).map { idx ->
            async(Dispatchers.IO) {
                val start = idx * 8192
                val end = start + 4095
                val res = BoundedRangeFetcher.fetchRange(
                    client = client,
                    url = url,
                    headers = mapOf("Range" to "bytes=$start-$end"),
                    expectedMaxBytes = 4096L,
                    rejectFull200 = true,
                )
                Triple(start, end, res)
            }
        }

        for ((start, end, res) in jobs.awaitAll()) {
            assertEquals(206, res.statusCode)
            assertFalse(res.hitLimit)
            assertEquals("bytes $start-$end/${blob.size}", res.contentRange)
            assertArrayEquals(blob.copyOfRange(start, end + 1), res.data)
        }
    }

    @Test
    fun testStrictRejectFull200ThrowsCode6() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/octet-stream")
                .setBody(Buffer().write(ByteArray(1024) { 0x2A }))
        )

        try {
            BoundedRangeFetcher.fetchRange(
                client = client,
                url = server.url("/strict.bin").toString(),
                headers = mapOf("Range" to "bytes=65536-131071"),
                expectedMaxBytes = 65_536L,
                rejectFull200 = true,
            )
            fail("Expected BoundedFetchException(code=6) on HTTP 200 when rejectFull200=true")
        } catch (ex: BoundedFetchException) {
            assertEquals(BoundedFetchException.CODE_REJECTED_FULL_200, ex.code)
        }
    }

    @Test
    fun testOversized200RejectedOnHeadersWithCode6() = runTest {
        // expectedMaxBytes <= 512 KiB enables rejectLarge200; hardLimit = max(expectedMaxBytes, 65_536) = 65_536
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/octet-stream")
                .setBody(Buffer().write(ByteArray(256 * 1024) { 0x33 }))
        )

        try {
            BoundedRangeFetcher.fetchRange(
                client = client,
                url = server.url("/oversized.bin").toString(),
                headers = mapOf("Range" to "bytes=0-65535"),
                expectedMaxBytes = 65_536L,
                rejectFull200 = false,
            )
            fail("Expected BoundedFetchException(code=6) for oversized HTTP 200 Content-Length")
        } catch (ex: BoundedFetchException) {
            assertEquals(BoundedFetchException.CODE_REJECTED_FULL_200, ex.code)
        }
    }

    @Test
    fun testHtml200ReturnsEmptyForExpiredLinkDetection() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html><body>Link expired</body></html>")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":403,"message":"expired"}""")
        )

        val htmlResult = BoundedRangeFetcher.fetchRange(
            client = client,
            url = server.url("/expired-html").toString(),
            expectedMaxBytes = 65_536L,
            rejectFull200 = true,
        )
        assertEquals(200, htmlResult.statusCode)
        assertTrue("HTML 200 should return empty bytes for expired-link detection", htmlResult.data.isEmpty())
        assertFalse(htmlResult.hitLimit)
        assertTrue(htmlResult.contentType.orEmpty().contains("text/html"))

        val jsonResult = BoundedRangeFetcher.fetchRange(
            client = client,
            url = server.url("/expired-json").toString(),
            expectedMaxBytes = 65_536L,
            rejectFull200 = true,
        )
        assertEquals(200, jsonResult.statusCode)
        assertTrue("JSON 200 should return empty bytes for expired-link detection", jsonResult.data.isEmpty())
        assertFalse(jsonResult.hitLimit)
    }

    @Test
    fun testUnboundedChunked200CapsCleanlyAtHardLimit() = runTest {
        val fullStream = ByteArray(150_000) { (it and 0xFF).toByte() }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/octet-stream")
                .setChunkedBody(Buffer().write(fullStream), 4096)
        )

        val result = BoundedRangeFetcher.fetchRange(
            client = client,
            url = server.url("/chunked.bin").toString(),
            expectedMaxBytes = 65_536L,
            rejectFull200 = false,
        )

        assertEquals(200, result.statusCode)
        assertEquals(65_536, result.data.size)
        assertTrue("Chunked stream exceeding hard limit must set hitLimit=true", result.hitLimit)
        assertArrayEquals(fullStream.copyOf(65_536), result.data)
    }

    @Test
    fun testNon2xx404ReturnsEmpty() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "text/plain")
                .setBody("Not Found")
        )

        val result = BoundedRangeFetcher.fetchRange(
            client = client,
            url = server.url("/missing.bin").toString(),
            expectedMaxBytes = 65_536L,
            rejectFull200 = false,
        )

        assertEquals(404, result.statusCode)
        assertTrue(result.data.isEmpty())
        assertFalse(result.hitLimit)
    }

    @Test
    fun testPreCancelledCoroutineThrowsCancellationException() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("never reached"))
        val url = server.url("/cancelled").toString()

        val job = async(Dispatchers.Unconfined) {
            cancel("Pre-cancelled before fetchRange")
            BoundedRangeFetcher.fetchRange(
                client = client,
                url = url,
                expectedMaxBytes = 65_536L,
            )
        }

        try {
            job.await()
            fail("Expected CancellationException for pre-cancelled coroutine")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals("Pre-cancelled coroutine must not issue network request", 0, server.requestCount)
    }

    @Test
    fun testFetchBoundedUnderLimitExactCapAnd404() = runTest {
        val underPayload = ByteArray(500) { (it % 251).toByte() }
        val exactPayload = ByteArray(1024) { ((it * 3) % 251).toByte() }
        val overPayload = ByteArray(2048) { ((it * 7) % 251).toByte() }

        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(underPayload)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(exactPayload)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(overPayload)))
        server.enqueue(MockResponse().setResponseCode(404).setBody("gone"))

        // 1. Under limit
        val underRes = BoundedRangeFetcher.fetchBounded(
            client = client,
            url = server.url("/under").toString(),
            maxBytes = 1024L,
        )
        assertEquals(200, underRes.statusCode)
        assertFalse(underRes.hitLimit)
        assertArrayEquals(underPayload, underRes.data)

        // 2. Exact cap
        val exactRes = BoundedRangeFetcher.fetchBounded(
            client = client,
            url = server.url("/exact").toString(),
            maxBytes = 1024L,
        )
        assertEquals(200, exactRes.statusCode)
        assertFalse("Exact Content-Length == maxBytes must not flag hitLimit", exactRes.hitLimit)
        assertArrayEquals(exactPayload, exactRes.data)

        // 3. Over cap -> truncated cleanly with hitLimit = true
        val overRes = BoundedRangeFetcher.fetchBounded(
            client = client,
            url = server.url("/over").toString(),
            maxBytes = 1024L,
        )
        assertEquals(200, overRes.statusCode)
        assertTrue(overRes.hitLimit)
        assertArrayEquals(overPayload.copyOf(1024), overRes.data)

        // 4. 404 returns empty body
        val notFoundRes = BoundedRangeFetcher.fetchBounded(
            client = client,
            url = server.url("/404").toString(),
            maxBytes = 1024L,
        )
        assertEquals(404, notFoundRes.statusCode)
        assertTrue(notFoundRes.data.isEmpty())
        assertFalse(notFoundRes.hitLimit)
    }
}
