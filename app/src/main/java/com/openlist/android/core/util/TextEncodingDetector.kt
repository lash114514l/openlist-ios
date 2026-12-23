package com.openlist.android.core.util

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.min

data class DecodedTextResult(
    val text: String,
    val encodingName: String,
    val isBinary: Boolean = false,
)

object TextEncodingDetector {
    private const val BINARY_SAMPLE_LIMIT = 8192
    private const val BINARY_CONTROL_THRESHOLD = 0.05

    private val utf32LeCharset: Charset? = runCatching { Charset.forName("UTF-32LE") }.getOrNull()
    private val utf32BeCharset: Charset? = runCatching { Charset.forName("UTF-32BE") }.getOrNull()
    private val gb18030Charset: Charset? =
        runCatching { Charset.forName("GB18030") }.getOrNull()
            ?: runCatching { Charset.forName("GBK") }.getOrNull()

    fun decode(bytes: ByteArray, isTruncated: Boolean = false): DecodedTextResult {
        // UTF-32 BOM must be checked before UTF-16 BOM (UTF-32 LE starts with FF FE 00 00).
        if (startsWith(bytes, 0xFF, 0xFE, 0x00, 0x00)) {
            val rawPayload = bytes.copyOfRange(4, bytes.size)
            val payload = if (isTruncated) trimTrailingIncompleteUtf32(rawPayload) else rawPayload
            utf32LeCharset?.let { charset ->
                decodeStrict(payload, charset)?.let {
                    return DecodedTextResult(text = it, encodingName = "UTF-32 LE", isBinary = false)
                }
            }
        }
        if (startsWith(bytes, 0x00, 0x00, 0xFE, 0xFF)) {
            val rawPayload = bytes.copyOfRange(4, bytes.size)
            val payload = if (isTruncated) trimTrailingIncompleteUtf32(rawPayload) else rawPayload
            utf32BeCharset?.let { charset ->
                decodeStrict(payload, charset)?.let {
                    return DecodedTextResult(text = it, encodingName = "UTF-32 BE", isBinary = false)
                }
            }
        }

        // UTF-8 BOM
        if (startsWith(bytes, 0xEF, 0xBB, 0xBF)) {
            val rawPayload = bytes.copyOfRange(3, bytes.size)
            val payload = if (isTruncated) trimTrailingIncompleteUtf8(rawPayload) else rawPayload
            decodeStrict(payload, Charsets.UTF_8)?.let {
                return DecodedTextResult(text = it, encodingName = "UTF-8 BOM", isBinary = false)
            }
        }

        // UTF-16 BOM
        if (startsWith(bytes, 0xFF, 0xFE)) {
            val rawPayload = bytes.copyOfRange(2, bytes.size)
            val payload = if (isTruncated) {
                trimTrailingIncompleteUtf16(rawPayload, littleEndian = true)
            } else {
                rawPayload
            }
            decodeStrict(payload, Charsets.UTF_16LE)?.let {
                return DecodedTextResult(text = it, encodingName = "UTF-16 LE", isBinary = false)
            }
        }
        if (startsWith(bytes, 0xFE, 0xFF)) {
            val rawPayload = bytes.copyOfRange(2, bytes.size)
            val payload = if (isTruncated) {
                trimTrailingIncompleteUtf16(rawPayload, littleEndian = false)
            } else {
                rawPayload
            }
            decodeStrict(payload, Charsets.UTF_16BE)?.let {
                return DecodedTextResult(text = it, encodingName = "UTF-16 BE", isBinary = false)
            }
        }

        // Reject binary payloads before heuristic decoding or ISO-8859-1 fallback.
        if (looksBinary(bytes)) {
            return DecodedTextResult(text = "", encodingName = "Binary", isBinary = true)
        }

        // Strict UTF-8
        val utf8Candidate = if (isTruncated) trimTrailingIncompleteUtf8(bytes) else bytes
        decodeStrict(utf8Candidate, Charsets.UTF_8)?.let {
            return DecodedTextResult(text = it, encodingName = "UTF-8", isBinary = false)
        }

        // Strict GB18030
        if (gb18030Charset != null) {
            decodeStrict(bytes, gb18030Charset)?.let {
                return DecodedTextResult(text = it, encodingName = "GB18030", isBinary = false)
            }
            if (isTruncated) {
                val maxTrim = min(3, bytes.size)
                for (trim in 1..maxTrim) {
                    decodeStrict(bytes.copyOf(bytes.size - trim), gb18030Charset)?.let {
                        return DecodedTextResult(text = it, encodingName = "GB18030", isBinary = false)
                    }
                }
            }
        }

        // Final fallback: ISO-8859-1
        return DecodedTextResult(
            text = String(bytes, Charsets.ISO_8859_1),
            encodingName = "ISO-8859-1",
            isBinary = false,
        )
    }

    fun looksBinary(bytes: ByteArray): Boolean {
        val sampleCount = min(bytes.size, BINARY_SAMPLE_LIMIT)
        if (sampleCount <= 0) return false
        var suspiciousControls = 0
        for (i in 0 until sampleCount) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0x00) {
                return true
            }
            if (b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C && b != 0x0B && b != 0x1B) {
                suspiciousControls++
            }
        }
        return suspiciousControls.toDouble() / sampleCount.toDouble() > BINARY_CONTROL_THRESHOLD
    }

    private fun startsWith(bytes: ByteArray, vararg prefix: Int): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) {
            if ((bytes[i].toInt() and 0xFF) != prefix[i]) return false
        }
        return true
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun trimTrailingIncompleteUtf8(data: ByteArray): ByteArray {
        val count = data.size
        if (count == 0) return data
        var contCount = 0
        val maxCont = min(3, count)
        while (contCount < maxCont) {
            val b = data[count - 1 - contCount].toInt() and 0xFF
            if ((b and 0xC0) == 0x80) {
                contCount++
            } else {
                break
            }
        }
        val leadIndex = count - 1 - contCount
        if (leadIndex < 0) {
            return data.copyOf(count - contCount)
        }
        val lead = data[leadIndex].toInt() and 0xFF
        val expectedLength = when {
            lead < 0x80 -> 1
            (lead and 0xE0) == 0xC0 -> 2
            (lead and 0xF0) == 0xE0 -> 3
            (lead and 0xF8) == 0xF0 -> 4
            else -> return if (contCount > 0) data.copyOf(count - contCount) else data
        }
        val actualLength = contCount + 1
        return if (actualLength < expectedLength) {
            data.copyOf(count - actualLength)
        } else {
            data
        }
    }

    private fun trimTrailingIncompleteUtf16(data: ByteArray, littleEndian: Boolean): ByteArray {
        var trimmed = if (data.size % 2 == 1) data.copyOf(data.size - 1) else data
        if (trimmed.size >= 2) {
            val b0 = trimmed[trimmed.size - 2].toInt() and 0xFF
            val b1 = trimmed[trimmed.size - 1].toInt() and 0xFF
            val unit = if (littleEndian) (b0 or (b1 shl 8)) else ((b0 shl 8) or b1)
            if (unit in 0xD800..0xDBFF) {
                trimmed = trimmed.copyOf(trimmed.size - 2)
            }
        }
        return trimmed
    }

    private fun trimTrailingIncompleteUtf32(data: ByteArray): ByteArray {
        val remainder = data.size % 4
        return if (remainder == 0) data else data.copyOf(data.size - remainder)
    }
}
