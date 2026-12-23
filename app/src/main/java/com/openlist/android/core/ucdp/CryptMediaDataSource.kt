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

/**
 * Zero-loopback Media3 [DataSource] reading directly from a [CryptFileSession] on ExoPlayer's
 * background loader thread with a 256 KiB decrypted read buffer for low-overhead streaming and
 * instant seeking.
 */
@UnstableApi
class CryptMediaDataSource(
    private val sessionProvider: (Uri) -> CryptFileSession?,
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

        val startPos = dataSpec.position
        if (startPos < 0L || startPos > meta.plaintextSize) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        if (dataSpec.length != C.LENGTH_UNSET.toLong() && dataSpec.length < 0L) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

        val availableFromPos = meta.plaintextSize - startPos
        val remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, availableFromPos)
        } else {
            availableFromPos
        }

        currentUri = uri
        activeSession = session
        totalPlaintextSize = meta.plaintextSize
        currentPosition = startPos
        bytesRemaining = remaining
        readBuffer = ByteArray(0)
        readBufferStartOffset = -1L
        opened = true

        transferStarted(dataSpec)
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
        readBuffer = ByteArray(0)
        readBufferStartOffset = -1L
        if (opened) {
            opened = false
            transferEnded()
        }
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
    private val sessionProvider: (Uri) -> CryptFileSession?,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = CryptMediaDataSource(sessionProvider)
}
