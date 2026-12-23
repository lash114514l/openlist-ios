package com.openlist.android.data.network

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class BoundedFetchException(
    val code: Int,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {
    companion object {
        const val CODE_REJECTED_FULL_200: Int = 6
    }
}

data class BoundedFetchResult(
    val data: ByteArray,
    val statusCode: Int,
    val headers: Map<String, String>,
    val contentType: String?,
    val contentRange: String?,
    val contentLength: Long?,
    val hitLimit: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BoundedFetchResult) return false
        return data.contentEquals(other.data) &&
            statusCode == other.statusCode &&
            headers == other.headers &&
            contentType == other.contentType &&
            contentRange == other.contentRange &&
            contentLength == other.contentLength &&
            hitLimit == other.hitLimit
    }

    override fun hashCode(): Int {
        var result = data.contentHashCode()
        result = 31 * result + statusCode
        result = 31 * result + headers.hashCode()
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + (contentRange?.hashCode() ?: 0)
        result = 31 * result + (contentLength?.hashCode() ?: 0)
        result = 31 * result + hitLimit.hashCode()
        return result
    }
}

object BoundedRangeFetcher {
    private const val CHUNK_SIZE_BYTES: Int = 16 * 1024
    private const val MIN_HARD_LIMIT_BYTES: Long = 65_536L
    private const val REJECT_LARGE_200_THRESHOLD_BYTES: Long = 512L * 1024L
    private const val MAX_IN_MEMORY_BYTES: Long = Int.MAX_VALUE.toLong() - 8L

    suspend fun fetchRange(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
        expectedMaxBytes: Long,
        rejectFull200: Boolean = false,
    ): BoundedFetchResult {
        currentCoroutineContext().ensureActive()

        val hardLimit = expectedMaxBytes.coerceIn(MIN_HARD_LIMIT_BYTES, MAX_IN_MEMORY_BYTES)
        val rejectLarge200 = expectedMaxBytes <= REJECT_LARGE_200_THRESHOLD_BYTES
        val request = buildGetRequest(url, headers)

        return executeBounded(client, request) { response, call ->
            val statusCode = response.code
            val responseHeaders = extractHeaders(response)
            val contentType = response.header("Content-Type")
            val contentRange = response.header("Content-Range")
            val contentLength = extractContentLength(response)

            if (statusCode != 200 && statusCode != 206) {
                return@executeBounded BoundedFetchResult(
                    data = ByteArray(0),
                    statusCode = statusCode,
                    headers = responseHeaders,
                    contentType = contentType,
                    contentRange = contentRange,
                    contentLength = contentLength,
                    hitLimit = false,
                )
            }

            if (statusCode == 200) {
                val loweredType = contentType?.lowercase(Locale.ROOT).orEmpty()
                if (loweredType.contains("text/html") || loweredType.contains("application/json")) {
                    if (contentLength == null || contentLength > CHUNK_SIZE_BYTES) {
                        call.cancel()
                    }
                    return@executeBounded BoundedFetchResult(
                        data = ByteArray(0),
                        statusCode = 200,
                        headers = responseHeaders,
                        contentType = contentType,
                        contentRange = contentRange,
                        contentLength = contentLength,
                        hitLimit = false,
                    )
                }
                if (rejectFull200) {
                    call.cancel()
                    throw BoundedFetchException(
                        code = BoundedFetchException.CODE_REJECTED_FULL_200,
                        message = "Unexpected HTTP 200 when 206 Range required",
                    )
                }
                if (rejectLarge200 && contentLength != null && contentLength > hardLimit) {
                    call.cancel()
                    throw BoundedFetchException(
                        code = BoundedFetchException.CODE_REJECTED_FULL_200,
                        message = "HTTP 200 Content-Length ($contentLength) exceeds hard limit ($hardLimit)",
                    )
                }
            }

            val (bytes, hitLimit) = readStreamBounded(
                response = response,
                call = call,
                limitBytes = hardLimit,
                contentLength = contentLength,
            )

            BoundedFetchResult(
                data = bytes,
                statusCode = statusCode,
                headers = responseHeaders,
                contentType = contentType,
                contentRange = contentRange,
                contentLength = contentLength,
                hitLimit = hitLimit,
            )
        }
    }

    suspend fun fetchBounded(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long,
    ): BoundedFetchResult {
        currentCoroutineContext().ensureActive()

        val limit = maxBytes.coerceIn(0L, MAX_IN_MEMORY_BYTES)
        val request = buildGetRequest(url, headers)

        return executeBounded(client, request) { response, call ->
            val statusCode = response.code
            val responseHeaders = extractHeaders(response)
            val contentType = response.header("Content-Type")
            val contentRange = response.header("Content-Range")
            val contentLength = extractContentLength(response)

            if (statusCode !in 200..299) {
                return@executeBounded BoundedFetchResult(
                    data = ByteArray(0),
                    statusCode = statusCode,
                    headers = responseHeaders,
                    contentType = contentType,
                    contentRange = contentRange,
                    contentLength = contentLength,
                    hitLimit = false,
                )
            }

            val (bytes, hitLimit) = readStreamBounded(
                response = response,
                call = call,
                limitBytes = limit,
                contentLength = contentLength,
            )

            BoundedFetchResult(
                data = bytes,
                statusCode = statusCode,
                headers = responseHeaders,
                contentType = contentType,
                contentRange = contentRange,
                contentLength = contentLength,
                hitLimit = hitLimit,
            )
        }
    }

    private fun buildGetRequest(url: String, headers: Map<String, String>): Request {
        val builder = try {
            Request.Builder().url(url).get()
        } catch (e: IllegalArgumentException) {
            throw IOException("Invalid request URL: ${e.message}", e)
        }
        for ((key, value) in headers) {
            builder.header(key, value)
        }
        return builder.build()
    }

    private fun extractHeaders(response: okhttp3.Response): Map<String, String> {
        val headers = response.headers
        val map = LinkedHashMap<String, String>(headers.size)
        for (i in 0 until headers.size) {
            map[headers.name(i)] = headers.value(i)
        }
        return map
    }

    private fun extractContentLength(response: okhttp3.Response): Long? {
        val headerVal = response.header("Content-Length")?.trim()?.toLongOrNull()
        if (headerVal != null && headerVal >= 0L) return headerVal
        val bodyLen = response.body?.contentLength() ?: -1L
        return if (bodyLen >= 0L) bodyLen else null
    }

    private suspend fun readStreamBounded(
        response: okhttp3.Response,
        call: okhttp3.Call,
        limitBytes: Long,
        contentLength: Long?,
    ): Pair<ByteArray, Boolean> {
        val body = response.body ?: return ByteArray(0) to false
        val input = body.byteStream()

        if (limitBytes <= 0L) {
            val hasMore = (contentLength != null && contentLength > 0L) || input.read() != -1
            if (hasMore) {
                call.cancel()
            }
            return ByteArray(0) to hasMore
        }

        val initialCapacity = minOf(contentLength ?: limitBytes, limitBytes, 256L * 1024L)
            .toInt()
            .coerceAtLeast(1024)
        val out = ByteArrayOutputStream(initialCapacity)
        val buffer = ByteArray(CHUNK_SIZE_BYTES)
        var totalRead = 0L
        var reachedEof = false

        while (totalRead < limitBytes) {
            currentCoroutineContext().ensureActive()
            val remaining = limitBytes - totalRead
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) {
                reachedEof = true
                break
            }
            if (read > 0) {
                out.write(buffer, 0, read)
                totalRead += read
            }
        }

        currentCoroutineContext().ensureActive()

        var hitLimit = false
        if (!reachedEof && totalRead >= limitBytes) {
            hitLimit = when {
                contentLength != null && contentLength > limitBytes -> true
                contentLength != null && contentLength <= limitBytes -> false
                else -> input.read() != -1
            }
            if (hitLimit) {
                call.cancel()
            }
        }

        return out.toByteArray() to hitLimit
    }

    private suspend fun <T> executeBounded(
        client: OkHttpClient,
        request: Request,
        block: suspend (okhttp3.Response, okhttp3.Call) -> T,
    ): T = withContext(Dispatchers.IO) {
        coroutineScope {
            val call = client.newCall(request)
            val completedNormally = AtomicBoolean(false)
            val cancelWatcher = launch(
                context = Dispatchers.Unconfined,
                start = CoroutineStart.UNDISPATCHED,
            ) {
                try {
                    awaitCancellation()
                } finally {
                    if (!completedNormally.get()) {
                        call.cancel()
                    }
                }
            }

            try {
                currentCoroutineContext().ensureActive()
                call.execute().use { response ->
                    val result = block(response, call)
                    completedNormally.set(true)
                    result
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw e
            } finally {
                completedNormally.set(true)
                cancelWatcher.cancel()
            }
        }
    }
}
