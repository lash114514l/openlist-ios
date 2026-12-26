package com.openlist.android.core.ucdp

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe registry mapping zero-loopback `openlist-crypt://<key>` URIs to active
 * [CryptFileSession] instances for direct Media3 [CryptMediaDataSource] streaming.
 */
object CryptDirectSessionRegistry {
    const val SCHEME: String = "openlist-crypt"

    private val sessions = ConcurrentHashMap<String, CryptFileSession>()

    /**
     * Builds the canonical `openlist-crypt://<sessionKey>` URI string.
     */
    fun buildUriString(sessionKey: String): String = "$SCHEME://$sessionKey"

    /**
     * Registers [session] under a unique or caller-supplied [key] and returns the session key.
     * Any previous session registered under the same key is cleanly invalidated.
     */
    fun registerKey(session: CryptFileSession, key: String? = null): String {
        val sessionKey = sanitizeKey(key) ?: UUID.randomUUID().toString().replace("-", "")
        val previous = sessions.put(sessionKey, session)
        if (previous != null && previous !== session) {
            runCatching { previous.invalidate() }
        }
        return sessionKey
    }

    /**
     * Registers [session] and returns an Android [Uri] (`openlist-crypt://<uuid>`).
     */
    fun register(session: CryptFileSession): Uri {
        val sessionKey = registerKey(session)
        return Uri.parse(buildUriString(sessionKey))
    }

    /**
     * Registers [session] under a deterministic [key] and returns an Android [Uri].
     */
    fun register(session: CryptFileSession, key: String): Uri {
        val sessionKey = registerKey(session, key)
        return Uri.parse(buildUriString(sessionKey))
    }

    /**
     * Resolves a registered [CryptFileSession] from an `openlist-crypt://<key>` [Uri].
     */
    fun resolve(uri: Uri): CryptFileSession? {
        val key = extractSessionKey(uri) ?: return null
        return sessions[key]
    }

    /**
     * Resolves a registered [CryptFileSession] from either a raw session key or an
     * `openlist-crypt://<key>` URI string.
     */
    fun resolveKey(keyOrUri: String): CryptFileSession? {
        val key = extractSessionKey(keyOrUri) ?: sanitizeKey(keyOrUri) ?: return null
        return sessions[key]
    }

    /**
     * Unregisters and invalidates the session associated with [uri].
     */
    fun unregister(uri: Uri) {
        val key = extractSessionKey(uri) ?: return
        unregisterKey(key)
    }

    /**
     * Unregisters and invalidates the session associated with a raw key or `openlist-crypt://` URI.
     */
    fun unregisterKey(keyOrUri: String) {
        val key = extractSessionKey(keyOrUri) ?: sanitizeKey(keyOrUri) ?: return
        val removed = sessions.remove(key)
        removed?.let { runCatching { it.invalidate() } }
    }

    /**
     * Invalidates and clears all registered direct Crypt sessions (called during AppLock scrubbing).
     */
    fun scrubAll() {
        val toInvalidate = ArrayList<CryptFileSession>(sessions.size)
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (sessions.remove(entry.key, entry.value)) {
                toInvalidate.add(entry.value)
            }
        }
        for (session in toInvalidate) {
            runCatching { session.invalidate() }
        }
    }

    /**
     * Returns the current number of active registered direct sessions.
     */
    fun activeSessionCount(): Int = sessions.size

    /**
     * Extracts the session key from an `openlist-crypt://<key>` [Uri].
     */
    fun extractSessionKey(uri: Uri?): String? {
        if (uri == null) return null
        val scheme = uri.scheme
        val host = uri.host
        if (scheme != null && scheme.equals(SCHEME, ignoreCase = true) && !host.isNullOrBlank()) {
            return sanitizeKey(host)
        }
        return extractSessionKey(uri.toString())
    }

    /**
     * Extracts the session key from an `openlist-crypt://<key>` URI string.
     */
    fun extractSessionKey(uriString: String?): String? {
        val trimmed = uriString?.trim().orEmpty()
        val prefix = "$SCHEME://"
        if (!trimmed.startsWith(prefix, ignoreCase = true)) return null
        val afterScheme = trimmed.substring(prefix.length)
        val authority = afterScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        return sanitizeKey(authority)
    }

    private fun sanitizeKey(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains("..") ||
            trimmed.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' || it == '\\' }
        ) {
            return null
        }
        return trimmed
    }
}

/**
 * Zero-loopback Media3 [DataSource] reading directly from a [CryptFileSession] on ExoPlayer's
 * background loader thread with a 256 KiB decrypted read buffer for low-overhead streaming and
 * instant seeking.
 */
@UnstableApi
class CryptMediaDataSource(
    private val sessionProvider: (Uri) -> CryptFileSession? = CryptDirectSessionRegistry::resolve,
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentUri: Uri? = null
    private var activeSession: CryptFileSession? = null
    private var totalPlaintextSize: Long = 0L
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    private var readBuffer: ByteArray = ByteArray(0)
    private var readBufferStartOffset: Long = -1L

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        assertNotMainThread()
        if (opened) {
            close()
        }
        transferInitializing(dataSpec)

        val uri = dataSpec.uri
        val session = sessionProvider(uri)
            ?: throw IOException("No CryptFileSession found for URI: $uri")

        val remaining = openResolvedSession(
            session = session,
            startPos = dataSpec.position,
            requestedLength = dataSpec.length,
            uri = uri,
        )

        transferStarted(dataSpec)
        return remaining
    }

    /**
     * Core session-opening routine shared with [open] and directly exercisable in plain JVM unit
     * tests where `android.net.Uri.parse` returns default `null` stubs.
     */
    @Throws(IOException::class)
    internal fun openResolvedSession(
        session: CryptFileSession,
        startPos: Long = 0L,
        requestedLength: Long = C.LENGTH_UNSET.toLong(),
        uri: Uri? = null,
    ): Long {
        assertNotMainThread()
        if (opened) {
            close()
        }

        val meta = try {
            runBlocking(Dispatchers.IO) {
                session.ensureMetadata()
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while opening CryptMediaDataSource", e)
        } catch (e: CancellationException) {
            throw IOException("Cancelled while opening CryptMediaDataSource", e)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Failed to initialize CryptFileSession metadata: ${e.message}", e)
        }

        if (startPos < 0L || startPos > meta.plaintextSize) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        if (requestedLength != C.LENGTH_UNSET.toLong() && requestedLength < 0L) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

        val availableFromPos = meta.plaintextSize - startPos
        val remaining = if (requestedLength != C.LENGTH_UNSET.toLong()) {
            minOf(requestedLength, availableFromPos)
        } else {
            availableFromPos
        }

        zeroAndClearReadBuffer()
        currentUri = uri
        activeSession = session
        totalPlaintextSize = meta.plaintextSize
        currentPosition = startPos
        bytesRemaining = remaining
        opened = true

        return bytesRemaining
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        assertNotMainThread()
        val session = activeSession
            ?: throw IOException("CryptMediaDataSource is not open")

        val bufEnd = if (readBufferStartOffset >= 0L) {
            readBufferStartOffset + readBuffer.size.toLong()
        } else {
            -1L
        }

        if (readBufferStartOffset < 0L ||
            currentPosition < readBufferStartOffset ||
            currentPosition >= bufEnd
        ) {
            val fetchLen = minOf(READ_BUFFER_SIZE.toLong(), bytesRemaining)
            val fetchEndInclusive = currentPosition + fetchLen - 1L
            val fetched = try {
                runBlocking(Dispatchers.IO) {
                    session.readDecryptedRange(
                        start = currentPosition,
                        endInclusive = fetchEndInclusive,
                        updateSequentialCursor = true,
                    )
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while reading decrypted range", e)
            } catch (e: CancellationException) {
                throw IOException("Cancelled while reading decrypted range", e)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("Failed reading decrypted range: ${e.message}", e)
            }

            if (fetched.isEmpty()) {
                return C.RESULT_END_OF_INPUT
            }
            zeroAndClearReadBuffer()
            readBuffer = fetched
            readBufferStartOffset = currentPosition
        }

        val inBufOffset = (currentPosition - readBufferStartOffset).toInt()
        val availableInBuf = readBuffer.size - inBufOffset
        val bytesToCopy = minOf(
            length.toLong(),
            bytesRemaining,
            availableInBuf.toLong(),
        ).toInt()

        if (bytesToCopy <= 0) return C.RESULT_END_OF_INPUT

        System.arraycopy(readBuffer, inBufOffset, buffer, offset, bytesToCopy)
        currentPosition += bytesToCopy.toLong()
        bytesRemaining -= bytesToCopy.toLong()
        bytesTransferred(bytesToCopy)
        return bytesToCopy
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        activeSession = null
        totalPlaintextSize = 0L
        currentPosition = 0L
        bytesRemaining = 0L
        zeroAndClearReadBuffer()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun zeroAndClearReadBuffer() {
        if (readBuffer.isNotEmpty()) {
            readBuffer.fill(0)
        }
        readBuffer = ByteArray(0)
        readBufferStartOffset = -1L
    }

    private fun assertNotMainThread() {
        val onMainThread = runCatching {
            val mainLooper = Looper.getMainLooper()
            mainLooper != null && Looper.myLooper() === mainLooper
        }.getOrDefault(false)
        if (onMainThread) {
            throw IOException("CryptMediaDataSource must not be called on the Android main thread")
        }
    }

    companion object {
        const val READ_BUFFER_SIZE: Int = 256 * 1024
    }
}

/**
 * [DataSource.Factory] creating [CryptMediaDataSource] instances backed by [sessionProvider].
 */
@UnstableApi
class CryptMediaDataSourceFactory(
    private val sessionProvider: (Uri) -> CryptFileSession? = CryptDirectSessionRegistry::resolve,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = CryptMediaDataSource(sessionProvider)
}
