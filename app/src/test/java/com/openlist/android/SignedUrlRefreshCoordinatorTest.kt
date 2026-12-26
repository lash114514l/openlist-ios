package com.openlist.android

import com.openlist.android.player.engine.RefreshAttemptResult
import com.openlist.android.player.engine.SignedUrlRefreshCoordinator
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SignedUrlRefreshCoordinatorTest {

    private fun loopbackDnsClient(): OkHttpClient = OkHttpClient.Builder()
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getByName("127.0.0.1"))
            },
        )
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @Test
    fun sameOriginRedirectPreservesRawAuthorizationWithoutPrefix() = runTest {
        val originServer = MockWebServer()
        originServer.start()
        try {
            val port = originServer.port
            val serverBaseUrl = "http://origin.openlist.test:$port"
            val initialUrl = "$serverBaseUrl/d/movies/demo.mp4"
            val finalUrl = "$serverBaseUrl/d/movies/final.mp4?sign=ok"
            val rawToken = "openlist-raw-jwt-token-value"

            originServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "/d/movies/final.mp4?sign=ok"),
            )
            originServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4"),
            )

            val coordinator = SignedUrlRefreshCoordinator(baseClient = loopbackDnsClient())
            val resolved = coordinator.resolvePlaybackUrl(
                initialUrl = initialUrl,
                serverBaseUrl = serverBaseUrl,
                authToken = rawToken,
            )

            assertEquals(finalUrl, resolved.finalUrl)
            assertTrue(resolved.isSameOriginWithServer)
            assertEquals(1, resolved.redirectCount)
            assertEquals(200, resolved.httpStatusCode)
            assertFalse(resolved.isAuthOrLinkExpired)
            assertEquals(mapOf("Authorization" to rawToken), resolved.sameOriginHeaders)

            val firstReq = originServer.takeRequest(2, TimeUnit.SECONDS)!!
            val secondReq = originServer.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("HEAD", firstReq.method)
            assertEquals(rawToken, firstReq.getHeader("Authorization"))
            assertFalse(firstReq.getHeader("Authorization").orEmpty().lowercase().startsWith("bearer"))
            assertEquals("HEAD", secondReq.method)
            assertEquals(rawToken, secondReq.getHeader("Authorization"))
        } finally {
            originServer.shutdown()
        }
    }

    @Test
    fun crossOriginRedirectStripsAuthorizationAndReturnsEmptySameOriginHeaders() = runTest {
        val originServer = MockWebServer()
        val cdnServer = MockWebServer()
        originServer.start()
        cdnServer.start()
        try {
            val serverBaseUrl = "http://origin.openlist.test:${originServer.port}"
            val initialUrl = "$serverBaseUrl/d/movies/demo.mp4"
            val cdnFinalUrl = "http://cdn.external.test:${cdnServer.port}/bucket/demo.mp4?sig=signed123"
            val rawToken = "openlist-raw-jwt-token-value"

            originServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", cdnFinalUrl),
            )
            cdnServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4"),
            )

            val coordinator = SignedUrlRefreshCoordinator(baseClient = loopbackDnsClient())
            val resolved = coordinator.resolvePlaybackUrl(
                initialUrl = initialUrl,
                serverBaseUrl = serverBaseUrl,
                authToken = rawToken,
            )

            assertEquals(cdnFinalUrl, resolved.finalUrl)
            assertFalse(resolved.isSameOriginWithServer)
            assertEquals(1, resolved.redirectCount)
            assertEquals(200, resolved.httpStatusCode)
            assertFalse(resolved.isAuthOrLinkExpired)
            assertTrue(
                "Cross-origin final URL must not carry same-origin Authorization headers",
                resolved.sameOriginHeaders.isEmpty(),
            )

            val originReq = originServer.takeRequest(2, TimeUnit.SECONDS)!!
            val cdnReq = cdnServer.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals(rawToken, originReq.getHeader("Authorization"))
            assertNull(
                "Cross-origin redirect hop must strip Authorization header",
                cdnReq.getHeader("Authorization"),
            )
        } finally {
            originServer.shutdown()
            cdnServer.shutdown()
        }
    }

    @Test
    fun loopbackHostNeverReceivesAuthorizationHeader() = runTest {
        val loopbackServer = MockWebServer()
        loopbackServer.start()
        try {
            val baseUrl = "http://127.0.0.1:${loopbackServer.port}"
            loopbackServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4"),
            )

            val coordinator = SignedUrlRefreshCoordinator(baseClient = loopbackDnsClient())
            val resolved = coordinator.resolvePlaybackUrl(
                initialUrl = "$baseUrl/crypt/sess1/video.mp4",
                serverBaseUrl = baseUrl,
                authToken = "secret-admin-token",
            )

            assertEquals(200, resolved.httpStatusCode)
            assertTrue(resolved.sameOriginHeaders.isEmpty())
            val req = loopbackServer.takeRequest(2, TimeUnit.SECONDS)!!
            assertNull(req.getHeader("Authorization"))
        } finally {
            loopbackServer.shutdown()
        }
    }

    @Test
    fun head405And501FallBackToSingleByteRangeGet() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = "http://origin.openlist.test:${server.port}"
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Range", "bytes 0-0/1024")
                    .setBody("a"),
            )

            val coordinator = SignedUrlRefreshCoordinator(baseClient = loopbackDnsClient())
            val resolved = coordinator.resolvePlaybackUrl(
                initialUrl = "$baseUrl/d/video.mp4",
                serverBaseUrl = baseUrl,
                authToken = "tok-123",
            )

            assertEquals(206, resolved.httpStatusCode)
            assertFalse(resolved.isAuthOrLinkExpired)
            assertEquals(mapOf("Authorization" to "tok-123"), resolved.sameOriginHeaders)

            val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
            val req2 = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("HEAD", req1.method)
            assertEquals("GET", req2.method)
            assertEquals("bytes=0-0", req2.getHeader("Range"))
            assertEquals("tok-123", req2.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun expiredHttpStatusesAndHtml200MarkLinkExpired() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = "http://cdn.external.test:${server.port}"
            val coordinator = SignedUrlRefreshCoordinator(baseClient = loopbackDnsClient())

            for (code in listOf(401, 403, 410)) {
                server.enqueue(MockResponse().setResponseCode(code))
                val res = coordinator.resolvePlaybackUrl(
                    initialUrl = "$baseUrl/signed/video.mp4",
                    serverBaseUrl = "https://origin.openlist.test",
                )
                assertEquals(code, res.httpStatusCode)
                assertTrue("HTTP $code must set isAuthOrLinkExpired=true", res.isAuthOrLinkExpired)
            }

            // 200 OK returning text/html error page must also be flagged as expired/invalid link
            // (HEAD responses carry no wire body; emitting a body on HEAD corrupts keep-alive framing.)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .setHeader("Content-Length", "38"),
            )
            val htmlRes = coordinator.resolvePlaybackUrl(
                initialUrl = "$baseUrl/signed/video.mp4",
                serverBaseUrl = "https://origin.openlist.test",
            )
            assertEquals(200, htmlRes.httpStatusCode)
            assertTrue("200 text/html must set isAuthOrLinkExpired=true", htmlRes.isAuthOrLinkExpired)

            // Valid 200 video/mp4 must NOT be flagged as expired
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4"),
            )
            val okRes = coordinator.resolvePlaybackUrl(
                initialUrl = "$baseUrl/signed/video.mp4",
                serverBaseUrl = "https://origin.openlist.test",
            )
            assertEquals(200, okRes.httpStatusCode)
            assertFalse(okRes.isAuthOrLinkExpired)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun refreshGateEnforcesCooldownMaxAttemptsAndReset() = runTest {
        var nowMs = 100_000L
        val invocationCount = AtomicInteger(0)
        val coordinator = SignedUrlRefreshCoordinator(
            cooldownMillis = 15_000L,
            maxAutoRefreshes = 2,
            clock = { nowMs },
        )

        // Attempt 1 succeeds
        val r1 = coordinator.tryRefresh {
            invocationCount.incrementAndGet()
            Result.success("https://cdn.example.com/video.mp4?sig=1")
        }
        assertEquals(RefreshAttemptResult.Refreshed("https://cdn.example.com/video.mp4?sig=1"), r1)
        assertEquals(1, invocationCount.get())
        assertEquals(1, coordinator.currentAttemptCount())

        // Within 15s cooldown (5s elapsed -> 10s remaining)
        nowMs += 5_000L
        val rCooldown = coordinator.tryRefresh {
            invocationCount.incrementAndGet()
            Result.success("https://cdn.example.com/video.mp4?sig=should-not-run")
        }
        assertEquals(RefreshAttemptResult.CooldownActive(10_000L), rCooldown)
        assertEquals(1, invocationCount.get())
        assertEquals(1, coordinator.currentAttemptCount())

        // Still 1ms inside cooldown
        nowMs += 9_999L
        val rCooldownEdge = coordinator.tryRefresh {
            invocationCount.incrementAndGet()
            Result.success("https://cdn.example.com/video.mp4?sig=should-not-run-2")
        }
        assertEquals(RefreshAttemptResult.CooldownActive(1L), rCooldownEdge)
        assertEquals(1, invocationCount.get())

        // Exactly at 15s elapsed -> Attempt 2 allowed
        nowMs += 1L
        val r2 = coordinator.tryRefresh {
            invocationCount.incrementAndGet()
            Result.success("https://cdn.example.com/video.mp4?sig=2")
        }
        assertEquals(RefreshAttemptResult.Refreshed("https://cdn.example.com/video.mp4?sig=2"), r2)
        assertEquals(2, invocationCount.get())
        assertEquals(2, coordinator.currentAttemptCount())

        // Attempt 3 after cooldown -> Exhausted
        nowMs += 30_000L
        val r3 = coordinator.tryRefresh {
            invocationCount.incrementAndGet()
            Result.success("https://cdn.example.com/video.mp4?sig=3")
        }
        assertEquals(RefreshAttemptResult.Exhausted, r3)
        assertEquals(2, invocationCount.get())

        // Reset for new item clears attempts & cooldown immediately
        coordinator.resetForNewItem()
        assertEquals(0, coordinator.currentAttemptCount())
        assertEquals(0L, coordinator.remainingCooldownMillis())

        nowMs += 1L
        val rAfterReset = coordinator.tryRefresh {
            invocationCount.incrementAndGet()
            Result.success("https://cdn.example.com/next-item.mp4?sig=1")
        }
        assertEquals(
            RefreshAttemptResult.Refreshed("https://cdn.example.com/next-item.mp4?sig=1"),
            rAfterReset,
        )
        assertEquals(3, invocationCount.get())

        // Failure propagates as RefreshAttemptResult.Failed
        nowMs += 15_000L
        val rFailed = coordinator.tryRefresh {
            invocationCount.incrementAndGet()
            Result.failure(IOException("upstream unreachable"))
        }
        assertEquals(RefreshAttemptResult.Failed("upstream unreachable"), rFailed)
        assertEquals(4, invocationCount.get())
    }
}
