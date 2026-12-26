package com.openlist.android.player.engine

import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale

/**
 * Outcome of pre-resolving a non-Crypt playback URL's HTTP redirect chain before handing it
 * to `libmpv` or Media3.
 */
data class ResolvedPlaybackUrl(
    val finalUrl: String,
    val sameOriginHeaders: Map<String, String> = emptyMap(),
    val isSameOriginWithServer: Boolean = false,
    val httpStatusCode: Int? = null,
    val contentType: String? = null,
    val redirectCount: Int = 0,
    val isAuthOrLinkExpired: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Outcome of a throttled signed-URL refresh attempt.
 */
sealed class RefreshAttemptResult {
    data class Refreshed(val newUrl: String) : RefreshAttemptResult()
    data class CooldownActive(val remainingMillis: Long) : RefreshAttemptResult()
    data object Exhausted : RefreshAttemptResult()
    data class Failed(val reason: String) : RefreshAttemptResult()
}

/**
 * Pre-resolves HTTP 301/302/303/307/308 redirects with strict same-origin `Authorization`
 * enforcement and gates automatic signed-URL refreshes with a cooldown and retry ceiling.
 *
 * Security invariants:
 * - Never auto-follows redirects via OkHttp (`followRedirects(false)`, `followSslRedirects(false)`).
 * - Attaches the raw OpenList `Authorization` token ONLY when `PathUtils.isSameOrigin(hopUrl, serverBaseUrl)`
 *   is true AND `!PathUtils.isLoopbackHost(hopHost)`.
 * - Immediately strips `Authorization` (and `Cookie`) on any cross-origin redirect hop.
 * - Returns `sameOriginHeaders` containing `Authorization` ONLY when the final resolved URL
 *   remains same-origin with `serverBaseUrl` and non-loopback.
 */
class SignedUrlRefreshCoordinator(
    baseClient: OkHttpClient = OpenListApi.defaultClient,
    private val userAgent: String = MpvConfigBuilder.DEFAULT_USER_AGENT,
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MILLIS,
    private val maxAutoRefreshes: Int = DEFAULT_MAX_AUTO_REFRESHES,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val probeClient: OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val refreshMutex = Mutex()
    private val gateLock = Any()
    private var itemGeneration: Long = 0L
    private var refreshAttempts: Int = 0
    private var lastRefreshTimestampMs: Long = Long.MIN_VALUE

    /**
     * Resolves redirects for [initialUrl] up to [maxRedirects] hops, returning the final URL,
     * safe same-origin headers, and whether the endpoint signaled an expired/unauthorized link.
     */
    suspend fun resolvePlaybackUrl(
        initialUrl: String,
        serverBaseUrl: String,
        authToken: String = "",
        extraHeaders: Map<String, String> = emptyMap(),
    ): ResolvedPlaybackUrl {
        val trimmedInitial = initialUrl.trim()
        if (trimmedInitial.isEmpty()) {
            return ResolvedPlaybackUrl(
                finalUrl = initialUrl,
                errorMessage = "Empty playback URL",
            )
        }

        val initialScheme = trimmedInitial.substringBefore("://", missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
        if (initialScheme != "http" && initialScheme != "https") {
            return ResolvedPlaybackUrl(
                finalUrl = trimmedInitial,
                sameOriginHeaders = emptyMap(),
                isSameOriginWithServer = false,
            )
        }

        val normalizedServerBase = PathUtils.normalizeServerBaseUrl(serverBaseUrl)
            ?: serverBaseUrl.trim().trimEnd('/')
        val sanitizedToken = sanitizeRawAuthToken(authToken)
        val safeUserAgent = sanitizeHeaderValue(userAgent).ifEmpty { MpvConfigBuilder.DEFAULT_USER_AGENT }

        return withContext(Dispatchers.IO) {
            var currentUrl = trimmedInitial
            var redirects = 0

            while (redirects <= maxRedirects) {
                currentCoroutineContext().ensureActive()

                val parsedUrl = currentUrl.toHttpUrlOrNull()
                    ?: return@withContext ResolvedPlaybackUrl(
                        finalUrl = currentUrl,
                        sameOriginHeaders = emptyMap(),
                        isSameOriginWithServer = false,
                        redirectCount = redirects,
                        errorMessage = "Invalid HTTP URL",
                    )

                val hopHost = parsedUrl.host
                val hopSameOrigin = PathUtils.isSameOrigin(currentUrl, normalizedServerBase)
                val allowAuthOnHop = sanitizedToken.isNotEmpty() &&
                    hopSameOrigin &&
                    !PathUtils.isLoopbackHost(hopHost)

                val probe = try {
                    probeHop(
                        httpUrl = parsedUrl,
                        allowAuthOnHop = allowAuthOnHop,
                        rawToken = sanitizedToken,
                        safeUserAgent = safeUserAgent,
                        extraHeaders = extraHeaders,
                        isSameOrigin = hopSameOrigin,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    AppLogger.w(
                        "SignedUrl",
                        "Redirect probe failed for ${AppLogger.safeUrlString(currentUrl)}: ${e.message}",
                    )
                    return@withContext ResolvedPlaybackUrl(
                        finalUrl = currentUrl,
                        sameOriginHeaders = buildSameOriginHeaders(allowAuthOnHop, sanitizedToken),
                        isSameOriginWithServer = hopSameOrigin,
                        redirectCount = redirects,
                        isAuthOrLinkExpired = false,
                        errorMessage = e.message ?: "Network probe failed",
                    )
                }

                if (isRedirectStatus(probe.statusCode)) {
                    val location = probe.location?.trim()
                    if (location.isNullOrEmpty()) {
                        return@withContext ResolvedPlaybackUrl(
                            finalUrl = currentUrl,
                            sameOriginHeaders = buildSameOriginHeaders(allowAuthOnHop, sanitizedToken),
                            isSameOriginWithServer = hopSameOrigin,
                            httpStatusCode = probe.statusCode,
                            contentType = probe.contentType,
                            redirectCount = redirects,
                            isAuthOrLinkExpired = false,
                            errorMessage = "Redirect response missing Location header",
                        )
                    }

                    if (redirects >= maxRedirects) {
                        return@withContext ResolvedPlaybackUrl(
                            finalUrl = currentUrl,
                            sameOriginHeaders = buildSameOriginHeaders(allowAuthOnHop, sanitizedToken),
                            isSameOriginWithServer = hopSameOrigin,
                            httpStatusCode = probe.statusCode,
                            contentType = probe.contentType,
                            redirectCount = redirects,
                            isAuthOrLinkExpired = false,
                            errorMessage = "Exceeded max redirects ($maxRedirects)",
                        )
                    }

                    val nextHttpUrl = parsedUrl.resolve(location)
                    if (nextHttpUrl == null ||
                        (!nextHttpUrl.scheme.equals("http", ignoreCase = true) &&
                            !nextHttpUrl.scheme.equals("https", ignoreCase = true))
                    ) {
                        return@withContext ResolvedPlaybackUrl(
                            finalUrl = currentUrl,
                            sameOriginHeaders = buildSameOriginHeaders(allowAuthOnHop, sanitizedToken),
                            isSameOriginWithServer = hopSameOrigin,
                            httpStatusCode = probe.statusCode,
                            contentType = probe.contentType,
                            redirectCount = redirects,
                            isAuthOrLinkExpired = false,
                            errorMessage = "Blocked non-HTTP(S) redirect target",
                        )
                    }

                    currentUrl = nextHttpUrl.toString()
                    redirects += 1
                    continue
                }

                val expired = isExpiredResponse(probe.statusCode, probe.contentType)
                val finalHeaders = buildSameOriginHeaders(allowAuthOnHop, sanitizedToken)
                return@withContext ResolvedPlaybackUrl(
                    finalUrl = currentUrl,
                    sameOriginHeaders = finalHeaders,
                    isSameOriginWithServer = hopSameOrigin,
                    httpStatusCode = probe.statusCode,
                    contentType = probe.contentType,
                    redirectCount = redirects,
                    isAuthOrLinkExpired = expired,
                    errorMessage = if (expired) {
                        "Signed URL expired or unauthorized (HTTP ${probe.statusCode})"
                    } else {
                        null
                    },
                )
            }

            ResolvedPlaybackUrl(
                finalUrl = currentUrl,
                sameOriginHeaders = emptyMap(),
                isSameOriginWithServer = PathUtils.isSameOrigin(currentUrl, normalizedServerBase),
                redirectCount = redirects,
                isAuthOrLinkExpired = false,
                errorMessage = "Exceeded max redirects ($maxRedirects)",
            )
        }
    }

    /**
     * Resets the refresh attempt counter and cooldown timer when switching to a new playback item.
     */
    fun resetForNewItem() {
        synchronized(gateLock) {
            itemGeneration += 1L
            refreshAttempts = 0
            lastRefreshTimestampMs = Long.MIN_VALUE
        }
    }

    /**
     * Returns the number of auto-refresh attempts recorded for the current playback item.
     */
    fun currentAttemptCount(): Int = synchronized(gateLock) { refreshAttempts }

    /**
     * Returns the remaining cooldown duration in milliseconds, or `0L` if ready.
     */
    fun remainingCooldownMillis(): Long = synchronized(gateLock) {
        if (lastRefreshTimestampMs == Long.MIN_VALUE) return@synchronized 0L
        val elapsed = clock() - lastRefreshTimestampMs
        if (elapsed in 0L until cooldownMillis) cooldownMillis - elapsed else 0L
    }

    /**
     * Attempts a throttled signed-URL refresh using [refreshBlock], enforcing both the
     * [cooldownMillis] window and the [maxAutoRefreshes] ceiling per item.
     */
    suspend fun tryRefresh(refreshBlock: suspend () -> Result<String>): RefreshAttemptResult {
        return refreshMutex.withLock {
            val now = clock()
            val generationAtStart: Long
            synchronized(gateLock) {
                if (refreshAttempts >= maxAutoRefreshes) {
                    return@withLock RefreshAttemptResult.Exhausted
                }
                if (lastRefreshTimestampMs != Long.MIN_VALUE) {
                    val elapsed = now - lastRefreshTimestampMs
                    if (elapsed in 0L until cooldownMillis) {
                        return@withLock RefreshAttemptResult.CooldownActive(cooldownMillis - elapsed)
                    }
                }
                generationAtStart = itemGeneration
                refreshAttempts += 1
                lastRefreshTimestampMs = now
            }

            val result = try {
                refreshBlock()
            } catch (e: CancellationException) {
                synchronized(gateLock) {
                    if (itemGeneration == generationAtStart && refreshAttempts > 0) {
                        refreshAttempts -= 1
                    }
                }
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }

            val stillSameItem = synchronized(gateLock) { itemGeneration == generationAtStart }
            if (!stillSameItem) {
                return@withLock RefreshAttemptResult.Failed("Playback item changed during URL refresh")
            }

            result.fold(
                onSuccess = { freshUrl ->
                    val trimmed = freshUrl.trim()
                    if (trimmed.isEmpty()) {
                        RefreshAttemptResult.Failed("Refreshed URL was empty")
                    } else {
                        RefreshAttemptResult.Refreshed(trimmed)
                    }
                },
                onFailure = { err ->
                    RefreshAttemptResult.Failed(err.message ?: err.javaClass.simpleName)
                },
            )
        }
    }

    private data class HopProbeResult(
        val statusCode: Int,
        val location: String?,
        val contentType: String?,
    )

    private fun probeHop(
        httpUrl: HttpUrl,
        allowAuthOnHop: Boolean,
        rawToken: String,
        safeUserAgent: String,
        extraHeaders: Map<String, String>,
        isSameOrigin: Boolean,
    ): HopProbeResult {
        val headRequest = buildProbeRequest(
            httpUrl = httpUrl,
            useRangeGet = false,
            allowAuthOnHop = allowAuthOnHop,
            rawToken = rawToken,
            safeUserAgent = safeUserAgent,
            extraHeaders = extraHeaders,
            isSameOrigin = isSameOrigin,
        )
        val headProbe = probeClient.newCall(headRequest).execute().use { response ->
            HopProbeResult(
                statusCode = response.code,
                location = response.header("Location"),
                contentType = response.header("Content-Type"),
            )
        }

        if (headProbe.statusCode != 405 && headProbe.statusCode != 501) {
            return headProbe
        }

        val rangeGetRequest = buildProbeRequest(
            httpUrl = httpUrl,
            useRangeGet = true,
            allowAuthOnHop = allowAuthOnHop,
            rawToken = rawToken,
            safeUserAgent = safeUserAgent,
            extraHeaders = extraHeaders,
            isSameOrigin = isSameOrigin,
        )
        return probeClient.newCall(rangeGetRequest).execute().use { response ->
            HopProbeResult(
                statusCode = response.code,
                location = response.header("Location"),
                contentType = response.header("Content-Type"),
            )
        }
    }

    private fun buildProbeRequest(
        httpUrl: HttpUrl,
        useRangeGet: Boolean,
        allowAuthOnHop: Boolean,
        rawToken: String,
        safeUserAgent: String,
        extraHeaders: Map<String, String>,
        isSameOrigin: Boolean,
    ): Request {
        val builder = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", safeUserAgent)

        for ((rawKey, rawValue) in extraHeaders) {
            val key = rawKey.trim()
            if (key.isEmpty()) continue
            if (key.equals("Authorization", ignoreCase = true)) continue
            if (key.equals("User-Agent", ignoreCase = true)) continue
            if (key.equals("Range", ignoreCase = true)) continue
            if (key.equals("Host", ignoreCase = true)) continue
            if (!isSameOrigin && key.equals("Cookie", ignoreCase = true)) continue
            val value = sanitizeHeaderValue(rawValue)
            if (value.isNotEmpty()) {
                builder.header(key, value)
            }
        }

        if (allowAuthOnHop && rawToken.isNotEmpty()) {
            builder.header("Authorization", rawToken)
        } else {
            builder.removeHeader("Authorization")
        }

        if (useRangeGet) {
            builder.header("Range", "bytes=0-0")
            builder.get()
        } else {
            builder.head()
        }

        return builder.build()
    }

    private fun buildSameOriginHeaders(
        allowAuth: Boolean,
        rawToken: String,
    ): Map<String, String> =
        if (allowAuth && rawToken.isNotEmpty()) {
            mapOf("Authorization" to rawToken)
        } else {
            emptyMap()
        }

    private fun sanitizeRawAuthToken(raw: String): String {
        val clean = sanitizeHeaderValue(raw)
        if (clean.isEmpty()) return ""
        val prefixLen = FORBIDDEN_AUTH_SCHEME.length
        if (clean.length > prefixLen &&
            clean.regionMatches(
                thisOffset = 0,
                other = FORBIDDEN_AUTH_SCHEME,
                otherOffset = 0,
                length = prefixLen,
                ignoreCase = true,
            ) &&
            clean[prefixLen].isWhitespace()
        ) {
            return clean.substring(prefixLen).trim()
        }
        return clean
    }

    private fun sanitizeHeaderValue(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch == '\r' || ch == '\n' || ch.code < 0x20 || ch.code == 0x7F) {
                continue
            }
            sb.append(ch)
        }
        return sb.toString().trim()
    }

    companion object {
        const val DEFAULT_MAX_REDIRECTS: Int = 5
        const val DEFAULT_COOLDOWN_MILLIS: Long = 15_000L
        const val DEFAULT_MAX_AUTO_REFRESHES: Int = 2

        private const val FORBIDDEN_AUTH_SCHEME: String = "bearer"
        private val REDIRECT_STATUS_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)
        private val EXPIRED_STATUS_CODES: Set<Int> = setOf(401, 403, 410)

        fun isRedirectStatus(statusCode: Int): Boolean = statusCode in REDIRECT_STATUS_CODES

        fun isExpiredResponse(statusCode: Int, contentType: String?): Boolean {
            if (statusCode in EXPIRED_STATUS_CODES) return true
            if (statusCode == 200) {
                val normalized = contentType?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (normalized.startsWith("text/html")) return true
            }
            return false
        }
    }
}
