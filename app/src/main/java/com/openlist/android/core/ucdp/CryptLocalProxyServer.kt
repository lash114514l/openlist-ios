package com.openlist.android.core.ucdp

import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handle for a session registered on [CryptLocalProxyServer].
 */
data class RegisteredCryptSession(
    val sessionId: String,
    val proxyUrl: String,
    val session: CryptFileSession,
)

/**
 * Result of parsing an HTTP `Range` header against a known total plaintext byte length.
 */
sealed class RangeParseResult {
    data object Full : RangeParseResult()
    data class Partial(val start: Long, val endInclusive: Long) : RangeParseResult()
    data object Unsatisfiable : RangeParseResult()
}

/**
 * Loopback-only (`127.0.0.1`) HTTP/1.1 streaming proxy serving decrypted Rclone Crypt files
 * with full `GET`/`HEAD` and byte-range (`200`/`206`/`416`) support. Testable on plain JVM.
 */
class CryptLocalProxyServer(
    private val blockStore: CiphertextBlockStore,
    private val guardrailMonitor: ResourceGuardrailMonitor,
    private val httpClient: OkHttpClient = OpenListApi.defaultClient,
) {
    val directLinkCache: DirectLinkCache = DirectLinkCache()

    private val serverLock = Any()
    private val sessionLock = Any()
    private val connectionSemaphore = Semaphore(MAX_CONCURRENT_CONNECTIONS)

    private val sessions = LinkedHashMap<String, CryptFileSession>(MAX_SESSIONS + 2, 0.75f, true)
    private val directSessions = ArrayList<WeakReference<CryptFileSession>>()

    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var listeningPort: Int = -1
    @Volatile
    private var lastBoundPort: Int = -1
    private var serverScope: CoroutineScope? = null
    private var acceptJob: Job? = null

    /**
     * Registers a decrypted streaming session on the loopback proxy server, lazily starting the
     * listener on an ephemeral `127.0.0.1` port and evicting the least-recently-used session past 12 entries.
     */
    fun registerSession(
        context: CryptDirectContext,
        virtualOrRemotePath: String,
        fileName: String,
        allowTailPrefetch: Boolean = true,
    ): RegisteredCryptSession? {
        val session = createDirectSession(
            context = context,
            virtualOrRemotePath = virtualOrRemotePath,
            fileName = fileName,
            allowTailPrefetch = allowTailPrefetch,
        ) ?: return null

        val port = ensureServerStarted()
        if (port <= 0) {
            session.invalidate()
            return null
        }

        val sessionId = UUID.randomUUID().toString().replace("-", "")
        var evicted: CryptFileSession? = null
        synchronized(sessionLock) {
            if (sessions.size >= MAX_SESSIONS) {
                val eldestKey = sessions.keys.firstOrNull()
                if (eldestKey != null) {
                    evicted = sessions.remove(eldestKey)
                }
            }
            sessions[sessionId] = session
        }
        evicted?.invalidate()

        val encodedName = encodePathComponent(fileName.ifBlank { "file" })
        val proxyUrl = "http://127.0.0.1:$port/crypt/$sessionId/$encodedName"
        return RegisteredCryptSession(
            sessionId = sessionId,
            proxyUrl = proxyUrl,
            session = session,
        )
    }

    /**
     * Unregisters and invalidates a single session by [sessionId] (e.g. after short-lived
     * video thumbnail extraction) so transient sessions never evict active playback sessions.
     */
    fun unregisterSession(sessionId: String) {
        val removed = synchronized(sessionLock) {
            sessions.remove(sessionId)
        }
        removed?.let { runCatching { it.invalidate() } }
    }

    /**
     * Ensures the loopback socket is actively listening whenever at least one session is
     * registered (recovering from OS socket teardown during app background/Doze).
     */
    fun ensureListeningIfHasSessions(): Int {
        val hasSessions = synchronized(sessionLock) { sessions.isNotEmpty() }
        if (!hasSessions) return listeningPort
        return ensureServerStarted()
    }

    /**
     * Creates a standalone [CryptFileSession] without starting or registering on the loopback
     * socket (ideal for direct Media3 DataSource streaming or thumbnail/file fetches).
     */
    fun createDirectSession(
        context: CryptDirectContext,
        virtualOrRemotePath: String,
        fileName: String,
        allowTailPrefetch: Boolean = true,
    ): CryptFileSession? {
        val engine = RcloneCryptEngine.engine(
            profile = context.profile,
            password = context.password,
            salt = context.salt,
        ) ?: return null

        val remoteEncryptedPath = engine.resolveEncryptedRemotePath(virtualOrRemotePath)
            ?: return null

        val session = CryptFileSession(
            context = context,
            remoteEncryptedPath = remoteEncryptedPath,
            fileName = fileName,
            engine = engine,
            blockStore = blockStore,
            guardrailMonitor = guardrailMonitor,
            directLinkCache = directLinkCache,
            httpClient = httpClient,
            allowTailPrefetch = allowTailPrefetch,
        )
        synchronized(sessionLock) {
            directSessions.removeAll { it.get() == null }
            directSessions.add(WeakReference(session))
        }
        return session
    }

    fun getSession(sessionId: String): CryptFileSession? = synchronized(sessionLock) {
        sessions[sessionId]
    }

    fun clearDirectLinkCache() {
        directLinkCache.clear()
    }

    /**
     * Immediately scrubs all proxy and direct streaming state on AppLock lock transition:
     * closes the loopback listener, cancels active client tasks, invalidates all registered
     * and standalone [CryptFileSession] instances (clearing their decrypted RAM block caches
     * and prefetch jobs), and clears cached direct download links.
     *
     * Call this BEFORE [RcloneCryptEngine.clearCache] so no in-flight reader references wiped keys.
     */
    fun scrubForAppLock() {
        stop()
        directLinkCache.clear()
        AppLogger.i("CryptProxy", "Scrubbed active crypt proxy sessions and RAM caches for app lock")
    }

    /**
     * Stops the loopback server socket, cancels active client tasks, and invalidates all
     * registered and tracked direct sessions.
     */
    fun stop() {
        val socketToClose: ServerSocket?
        val scopeToCancel: CoroutineScope?
        synchronized(serverLock) {
            socketToClose = serverSocket
            serverSocket = null
            listeningPort = -1
            lastBoundPort = -1
            acceptJob?.cancel()
            acceptJob = null
            scopeToCancel = serverScope
            serverScope = null
        }

        runCatching { socketToClose?.close() }
        scopeToCancel?.cancel()

        val toInvalidate = LinkedHashSet<CryptFileSession>()
        synchronized(sessionLock) {
            toInvalidate.addAll(sessions.values)
            sessions.clear()
            for (ref in directSessions) {
                ref.get()?.let { toInvalidate.add(it) }
            }
            directSessions.clear()
        }
        for (session in toInvalidate) {
            runCatching { session.invalidate() }
        }
    }

    private fun ensureServerStarted(): Int = synchronized(serverLock) {
        val existing = serverSocket
        if (existing != null && !existing.isClosed && listeningPort > 0 && acceptJob?.isActive == true) {
            return@synchronized listeningPort
        }

        // Clean up any stale/dead socket or scope before rebinding
        runCatching { existing?.close() }
        acceptJob?.cancel()
        acceptJob = null
        serverScope?.cancel()
        serverScope = null
        serverSocket = null
        listeningPort = -1

        try {
            val loopback = InetAddress.getByName("127.0.0.1")
            val socket = bindLoopbackSocket(loopback, preferredPort = lastBoundPort)
            val port = socket.localPort
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

            serverSocket = socket
            listeningPort = port
            lastBoundPort = port
            serverScope = scope
            acceptJob = scope.launch {
                acceptLoop(socket, scope)
            }
            AppLogger.i("CryptProxy", "Started loopback proxy on 127.0.0.1:$port")
            port
        } catch (ex: Exception) {
            AppLogger.e("CryptProxy", "Failed to bind loopback proxy socket: ${ex.message}")
            -1
        }
    }

    private fun bindLoopbackSocket(loopback: InetAddress, preferredPort: Int): ServerSocket {
        if (preferredPort in 1024..65535) {
            try {
                val preferred = ServerSocket()
                preferred.reuseAddress = true
                preferred.bind(InetSocketAddress(loopback, preferredPort), BACKLOG)
                return preferred
            } catch (_: IOException) {
                // Previous port unavailable; fall back to an ephemeral OS-assigned port.
            }
        }
        val ephemeral = ServerSocket()
        ephemeral.reuseAddress = true
        ephemeral.bind(InetSocketAddress(loopback, 0), BACKLOG)
        return ephemeral
    }

    private suspend fun acceptLoop(socket: ServerSocket, scope: CoroutineScope) {
        try {
            while (scope.isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (ex: IOException) {
                    if (socket.isClosed) break
                    AppLogger.w("CryptProxy", "Accept error: ${ex.message}")
                    continue
                }

                if (!scope.isActive) {
                    runCatching { client.close() }
                    break
                }

                if (!connectionSemaphore.tryAcquire()) {
                    rejectBusyClient(client)
                    continue
                }

                val permitReleased = AtomicBoolean(false)
                fun releasePermitOnce() {
                    if (permitReleased.compareAndSet(false, true)) {
                        connectionSemaphore.release()
                    }
                }

                val clientJob = scope.launch {
                    try {
                        handleClient(client)
                    } finally {
                        releasePermitOnce()
                    }
                }
                clientJob.invokeOnCompletion {
                    if (permitReleased.compareAndSet(false, true)) {
                        runCatching { client.close() }
                        connectionSemaphore.release()
                    }
                }
            }
        } finally {
            runCatching { if (!socket.isClosed) socket.close() }
            synchronized(serverLock) {
                if (serverSocket === socket) {
                    serverSocket = null
                    listeningPort = -1
                    acceptJob = null
                }
            }
        }
    }

    private fun rejectBusyClient(socket: Socket) {
        runCatching {
            socket.use { client ->
                runCatching { client.soTimeout = BUSY_REJECT_TIMEOUT_MS }
                val output = client.getOutputStream()
                writeSimpleStatus(output, 503, "Service Unavailable")
            }
        }
    }

    private sealed class HeaderReadResult {
        data class Ok(val raw: String) : HeaderReadResult()
        data object TooLarge : HeaderReadResult()
        data object Invalid : HeaderReadResult()
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { client ->
            runCatching { client.soTimeout = HEADER_READ_TIMEOUT_MS }
            runCatching { client.tcpNoDelay = true }
            val input = BufferedInputStream(client.getInputStream(), HEADER_BUFFER_SIZE)
            val output = BufferedOutputStream(client.getOutputStream(), SOCKET_BUFFER_SIZE)

            val headerResult = try {
                readHttpHeaders(input)
            } catch (_: IOException) {
                return
            }

            val rawHeaders = when (headerResult) {
                is HeaderReadResult.Ok -> headerResult.raw
                HeaderReadResult.TooLarge -> {
                    writeSimpleStatus(output, 431, "Request Header Fields Too Large")
                    return
                }
                HeaderReadResult.Invalid -> {
                    writeSimpleStatus(output, 400, "Bad Request")
                    return
                }
            }

            // Restore standard streaming socket timeout after headers are read.
            runCatching { client.soTimeout = CLIENT_SO_TIMEOUT_MS }

            val parsed = parseHttpRequestHead(rawHeaders)
            if (parsed == null) {
                writeSimpleStatus(output, 400, "Bad Request")
                return
            }

            // Reject foreign Host headers (DNS rebinding protection).
            if (parsed.headers.containsKey("host") &&
                !isAllowedLoopbackHost(parsed.headers["host"], expectedPort = client.localPort)
            ) {
                writeSimpleStatus(output, 403, "Forbidden")
                return
            }

            val method = parsed.method.uppercase(Locale.ROOT)
            if (method != "GET" && method != "HEAD") {
                writeSimpleStatus(
                    output = output,
                    statusCode = 405,
                    reason = "Method Not Allowed",
                    extraHeaders = listOf("Allow: GET, HEAD"),
                )
                return
            }

            val sessionId = extractSessionId(parsed.targetPath)
            if (sessionId == null) {
                writeSimpleStatus(output, 404, "Not Found")
                return
            }

            val session = getSession(sessionId)
            if (session == null) {
                writeSimpleStatus(output, 404, "Not Found")
                return
            }

            val meta = try {
                session.ensureMetadata()
            } catch (e: CancellationException) {
                throw e
            } catch (ex: Exception) {
                AppLogger.w("CryptProxy", "Upstream metadata failed for session=${sessionId.take(8)}: ${ex.message}")
                writeSimpleStatus(output, 502, "Bad Gateway")
                return
            }

            val mimeType = PathUtils.mimeTypeForName(session.fileName)
            val rangeHeader = parsed.headers["range"]
            val rangeResult = parseRange(rangeHeader, meta.plaintextSize)

            when (rangeResult) {
                RangeParseResult.Unsatisfiable -> {
                    writeSimpleStatus(
                        output = output,
                        statusCode = 416,
                        reason = "Range Not Satisfiable",
                        extraHeaders = listOf(
                            "Accept-Ranges: bytes",
                            "Content-Range: bytes */${meta.plaintextSize}",
                        ),
                    )
                }
                RangeParseResult.Full -> {
                    val responseHeaders = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: ").append(mimeType).append("\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        append("Cache-Control: no-store\r\n")
                        append("Content-Length: ").append(meta.plaintextSize).append("\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    try {
                        output.write(responseHeaders.toByteArray(Charsets.US_ASCII))
                        output.flush()
                        if (method == "GET" && meta.plaintextSize > 0L) {
                            streamDecryptedBody(
                                session = session,
                                start = 0L,
                                endInclusive = meta.plaintextSize - 1L,
                                output = output,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IOException) {
                        // Client closed connection mid-stream (normal during seek/cancel)
                    }
                }
                is RangeParseResult.Partial -> {
                    val contentLength = rangeResult.endInclusive - rangeResult.start + 1L
                    val responseHeaders = buildString {
                        append("HTTP/1.1 206 Partial Content\r\n")
                        append("Content-Type: ").append(mimeType).append("\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        append("Cache-Control: no-store\r\n")
                        append("Content-Range: bytes ")
                            .append(rangeResult.start)
                            .append('-')
                            .append(rangeResult.endInclusive)
                            .append('/')
                            .append(meta.plaintextSize)
                            .append("\r\n")
                        append("Content-Length: ").append(contentLength).append("\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    try {
                        output.write(responseHeaders.toByteArray(Charsets.US_ASCII))
                        output.flush()
                        if (method == "GET") {
                            streamDecryptedBody(
                                session = session,
                                start = rangeResult.start,
                                endInclusive = rangeResult.endInclusive,
                                output = output,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IOException) {
                        // Client closed connection mid-stream (normal during seek/cancel)
                    }
                }
            }
        }
    }

    private suspend fun streamDecryptedBody(
        session: CryptFileSession,
        start: Long,
        endInclusive: Long,
        output: OutputStream,
    ) {
        var cursor = start
        while (cursor <= endInclusive) {
            val batchEnd = minOf(endInclusive, cursor + STREAM_BATCH_BYTES - 1L)
            val chunk = session.readDecryptedRange(
                start = cursor,
                endInclusive = batchEnd,
                updateSequentialCursor = true,
            )
            if (chunk.isEmpty()) break
            output.write(chunk)
            output.flush()
            cursor += chunk.size.toLong()
        }
    }

    private data class HttpRequestHead(
        val method: String,
        val targetPath: String,
        val headers: Map<String, String>,
    )

    private fun readHttpHeaders(input: InputStream): HeaderReadResult {
        val out = ByteArrayOutputStream(1024)
        var state = 0
        var totalRead = 0
        while (totalRead < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return HeaderReadResult.Invalid
            out.write(b)
            totalRead++
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) {
                return HeaderReadResult.Ok(out.toString(Charsets.ISO_8859_1.name()))
            }
        }
        return HeaderReadResult.TooLarge
    }

    private fun parseHttpRequestHead(raw: String): HttpRequestHead? {
        val lines = raw.split("\r\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        if (requestLine.isEmpty()) return null

        val parts = requestLine.split(' ').filter { it.isNotEmpty() }
        if (parts.size != 3) return null
        val method = parts[0]
        val rawTarget = parts[1]
        val version = parts[2]
        if (!version.startsWith("HTTP/1.", ignoreCase = true)) return null

        val stripped = rawTarget.substringBefore('#').substringBefore('?')
        val pathOnly = if (stripped.startsWith("http://", ignoreCase = true) ||
            stripped.startsWith("https://", ignoreCase = true)
        ) {
            val schemeEnd = stripped.indexOf("://") + 3
            val pathStart = stripped.indexOf('/', startIndex = schemeEnd)
            if (pathStart >= 0) stripped.substring(pathStart) else "/"
        } else {
            stripped
        }
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim()
            headers[key] = value
        }
        return HttpRequestHead(method = method, targetPath = pathOnly, headers = headers)
    }

    private fun extractSessionId(targetPath: String): String? {
        if (!targetPath.startsWith("/crypt/")) return null
        val remainder = targetPath.removePrefix("/crypt/")
        val slashIdx = remainder.indexOf('/')
        val sessionId = if (slashIdx >= 0) remainder.substring(0, slashIdx) else remainder
        return sessionId.takeIf { it.isNotEmpty() && !it.contains("..") }
    }

    private fun writeSimpleStatus(
        output: OutputStream,
        statusCode: Int,
        reason: String,
        extraHeaders: List<String> = emptyList(),
    ) {
        val resp = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            for (h in extraHeaders) {
                append(h).append("\r\n")
            }
            append("Cache-Control: no-store\r\n")
            append("Content-Length: 0\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        runCatching {
            output.write(resp.toByteArray(Charsets.US_ASCII))
            output.flush()
        }
    }

    private fun encodePathComponent(name: String): String =
        URLEncoder.encode(name, Charsets.UTF_8.name()).replace("+", "%20")

    companion object {
        const val MAX_SESSIONS: Int = 12
        const val MAX_CONCURRENT_CONNECTIONS: Int = 16
        const val MAX_HEADER_BYTES: Int = 16 * 1024
        const val STREAM_BATCH_BYTES: Long = 1024L * 1024L

        private const val BACKLOG: Int = 50
        private const val HEADER_READ_TIMEOUT_MS: Int = 5_000
        private const val CLIENT_SO_TIMEOUT_MS: Int = 30_000
        private const val BUSY_REJECT_TIMEOUT_MS: Int = 500
        private const val HEADER_BUFFER_SIZE: Int = 4 * 1024
        private const val SOCKET_BUFFER_SIZE: Int = 64 * 1024

        /**
         * Validates that an HTTP `Host` header (when present) refers exclusively to loopback
         * (`127.0.0.1` or `localhost`, with optional `:port` matching [expectedPort] when > 0).
         */
        fun isAllowedLoopbackHost(hostHeader: String?, expectedPort: Int = -1): Boolean {
            if (hostHeader == null) return true
            val trimmed = hostHeader.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.any { it.isWhitespace() || it == '/' || it == '@' || it == '\\' }) return false

            val colonIdx = trimmed.indexOf(':')
            val hostPart: String
            val portPart: String?
            if (colonIdx >= 0) {
                if (trimmed.indexOf(':', colonIdx + 1) >= 0) return false
                hostPart = trimmed.substring(0, colonIdx).lowercase(Locale.ROOT)
                portPart = trimmed.substring(colonIdx + 1)
            } else {
                hostPart = trimmed.lowercase(Locale.ROOT)
                portPart = null
            }

            if (hostPart != "127.0.0.1" && hostPart != "localhost") return false
            if (portPart == null) return true
            if (portPart.isEmpty() || !portPart.all { it.isDigit() }) return false
            val port = portPart.toIntOrNull() ?: return false
            if (port !in 1..65535) return false
            return expectedPort <= 0 || port == expectedPort
        }

        /**
         * Parses an RFC 9110 / RFC 7233 `Range` header against [total] plaintext bytes.
         *
         * - Absent / blank / non-`bytes=` / multi-range header -> [RangeParseResult.Full]
         * - `bytes=start-end`, `bytes=start-`, `bytes=-suffix` -> [RangeParseResult.Partial]
         * - Out-of-bounds, inverted, zero-suffix, or malformed byte spec -> [RangeParseResult.Unsatisfiable]
         */
        fun parseRange(rangeHeader: String?, total: Long): RangeParseResult {
            val trimmed = rangeHeader?.trim()
            if (trimmed.isNullOrEmpty()) return RangeParseResult.Full

            if (!trimmed.startsWith("bytes=", ignoreCase = true)) {
                return RangeParseResult.Full
            }

            val spec = trimmed.substring(6).trim()
            if (spec.isEmpty()) return RangeParseResult.Unsatisfiable

            // Multi-range requests are served as 200 Full per RFC 9110 §14.2
            if (spec.contains(',')) {
                return RangeParseResult.Full
            }

            if (total <= 0L) return RangeParseResult.Unsatisfiable

            val dashIdx = spec.indexOf('-')
            if (dashIdx < 0 || spec.indexOf('-', dashIdx + 1) >= 0) {
                return RangeParseResult.Unsatisfiable
            }

            val startPart = spec.substring(0, dashIdx).trim()
            val endPart = spec.substring(dashIdx + 1).trim()

            // Suffix range: bytes=-N
            if (startPart.isEmpty()) {
                if (endPart.isEmpty()) return RangeParseResult.Unsatisfiable
                val suffix = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                if (suffix <= 0L) return RangeParseResult.Unsatisfiable
                val start = if (suffix >= total) 0L else total - suffix
                return RangeParseResult.Partial(start = start, endInclusive = total - 1L)
            }

            val start = startPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
            if (start < 0L || start >= total) {
                return RangeParseResult.Unsatisfiable
            }

            // Open-ended range: bytes=start-
            if (endPart.isEmpty()) {
                return RangeParseResult.Partial(start = start, endInclusive = total - 1L)
            }

            // Closed range: bytes=start-end
            val requestedEnd = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
            if (requestedEnd < start) {
                return RangeParseResult.Unsatisfiable
            }
            val clampedEnd = minOf(requestedEnd, total - 1L)
            return RangeParseResult.Partial(start = start, endInclusive = clampedEnd)
        }
    }
}
