package com.openlist.android.core.ucdp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Build
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Container layout hint parsed from the initial decrypted head bytes of a video file.
 */
data class VideoContainerHint(
    val containerKind: String,
    val isFastStart: Boolean,
    val tailPrefetchBytes: Long,
)

/**
 * Pure-byte header-first container, EXIF thumbnail, audio cover-art, and quick image thumbnail
 * extractor matching OpenList iOS v1.9.3 semantics. All byte parsers execute cleanly on plain JVM
 * and tolerate truncated, fuzz, or 64-bit-overflow inputs without crashing.
 */
object HeaderFirstThumbnailPeeker {
    const val MIN_QUICK_THUMBNAIL_DIMENSION: Int = 64

    private const val MAX_BMFF_ITERATIONS: Int = 1024
    private const val MIN_TAIL_PREFETCH_BYTES: Long = 256L * 1024L
    private const val DEFAULT_UNKNOWN_TAIL_PREFETCH_BYTES: Long = 512L * 1024L
    private const val MAX_TAIL_PREFETCH_BYTES: Long = 2L * 1024L * 1024L
    private const val PNG_IEND_SCAN_WINDOW: Int = 4096
    private const val MAX_ATOM_RECURSION_DEPTH: Int = 8

    private val ISO_BMFF_EXTENSIONS: Set<String> = setOf("mp4", "m4v", "mov", "3gp", "m4a")
    private val PNG_SIGNATURE: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private val PNG_IEND_CHUNK: ByteArray = byteArrayOf(
        0x00, 0x00, 0x00, 0x00,
        0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )
    private val EXIF_HEADER: ByteArray = byteArrayOf(
        0x45, 0x78, 0x69, 0x66, 0x00, 0x00,
    )

    private val encodeLock = Any()

    /**
     * Inspects video container headers from [headBytes] to determine fast-start readiness and
     * recommended tail prefetch byte budget for non-fast-start MP4/MOV or EBML files.
     */
    fun inspectVideoContainer(
        headBytes: ByteArray,
        fileExtension: String,
        totalPlaintextSize: Long,
    ): VideoContainerHint {
        val ext = fileExtension.trim().lowercase(Locale.ROOT)
        val safeTotal = maxOf(0L, totalPlaintextSize)

        // EBML (MKV / WebM): magic 1A 45 DF A3
        if (headBytes.size >= 4 &&
            headBytes[0] == 0x1A.toByte() &&
            headBytes[1] == 0x45.toByte() &&
            headBytes[2] == 0xDF.toByte() &&
            headBytes[3] == 0xA3.toByte()
        ) {
            val tailBytes = minOf(MIN_TAIL_PREFETCH_BYTES, maxOf(0L, safeTotal / 16L))
            return VideoContainerHint(
                containerKind = "ebml",
                isFastStart = true,
                tailPrefetchBytes = tailBytes,
            )
        }

        val hasFtyp = headBytes.size >= 8 &&
            headBytes[4] == 'f'.code.toByte() &&
            headBytes[5] == 't'.code.toByte() &&
            headBytes[6] == 'y'.code.toByte() &&
            headBytes[7] == 'p'.code.toByte()

        if (ext in ISO_BMFF_EXTENSIONS || hasFtyp) {
            var offset = 0L
            var iterations = 0
            val headLen = headBytes.size.toLong()

            while (iterations < MAX_BMFF_ITERATIONS && offset >= 0L && offset + 8L <= headLen) {
                iterations++
                val pos = offset.toInt()
                val size32 = readUInt32BE(headBytes, pos)
                val boxType = readFourCC(headBytes, pos + 4)

                var boxSize: Long
                var boxExtendsToEof = false

                when {
                    size32 == 1L -> {
                        if (offset + 16L > headLen) break
                        val size64 = readInt64BE(headBytes, pos + 8)
                        if (size64 < 16L) break
                        boxSize = size64
                    }
                    size32 == 0L -> {
                        boxExtendsToEof = true
                        boxSize = if (safeTotal > offset) safeTotal - offset else 0L
                    }
                    size32 < 8L -> break
                    else -> boxSize = size32
                }

                if (boxType == "moov") {
                    return VideoContainerHint(
                        containerKind = "isobmff",
                        isFastStart = true,
                        tailPrefetchBytes = 0L,
                    )
                }

                if (boxType == "mdat") {
                    if (safeTotal > 0L && safeTotal <= headLen) {
                        return VideoContainerHint(
                            containerKind = "isobmff",
                            isFastStart = true,
                            tailPrefetchBytes = 0L,
                        )
                    }
                    val tailPrefetch = if (!boxExtendsToEof &&
                        safeTotal > 0L &&
                        boxSize > 0L &&
                        offset <= Long.MAX_VALUE - boxSize
                    ) {
                        val mdatEnd = offset + boxSize
                        if (mdatEnd < safeTotal) {
                            (safeTotal - mdatEnd).coerceIn(MIN_TAIL_PREFETCH_BYTES, MAX_TAIL_PREFETCH_BYTES)
                        } else {
                            minOf(DEFAULT_UNKNOWN_TAIL_PREFETCH_BYTES, maxOf(0L, safeTotal - headLen))
                        }
                    } else {
                        minOf(DEFAULT_UNKNOWN_TAIL_PREFETCH_BYTES, maxOf(0L, safeTotal - headLen))
                    }

                    return VideoContainerHint(
                        containerKind = "isobmff",
                        isFastStart = false,
                        tailPrefetchBytes = tailPrefetch,
                    )
                }

                if (boxExtendsToEof || boxSize <= 0L || offset > Long.MAX_VALUE - boxSize) {
                    break
                }
                offset += boxSize
            }

            return VideoContainerHint(
                containerKind = "isobmff",
                isFastStart = true,
                tailPrefetchBytes = 0L,
            )
        }

        return VideoContainerHint(
            containerKind = ext,
            isFastStart = true,
            tailPrefetchBytes = 0L,
        )
    }

    /**
     * Returns `true` if [bytes] begins with JPEG SOI (`FF D8`), contains an SOS (`FF DA`)
     * segment, and reaches EOI (`FF D9`) after properly skipping `FF 00` byte stuffing and
     * `FF D0..D7` restart markers.
     */
    fun hasCompleteJpegEoi(bytes: ByteArray): Boolean {
        if (bytes.size < 4 || !isJpegStart(bytes)) return false

        var pos = 2
        val n = bytes.size
        var inScan = false

        while (pos < n) {
            if (!inScan) {
                while (pos < n && bytes[pos] != 0xFF.toByte()) {
                    pos++
                }
                while (pos < n && bytes[pos] == 0xFF.toByte()) {
                    pos++
                }
                if (pos >= n) return false

                val marker = bytes[pos].toInt() and 0xFF
                pos++

                when {
                    marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xD8 -> {
                        continue
                    }
                    marker == 0xD9 -> {
                        // EOI before any SOS is not a valid complete image scan
                        return false
                    }
                    marker == 0xDA -> {
                        if (pos + 2 > n) return false
                        val segLen = readUInt16BE(bytes, pos)
                        if (segLen < 2 || pos > n - segLen) return false
                        pos += segLen
                        inScan = true
                    }
                    else -> {
                        if (pos + 2 > n) return false
                        val segLen = readUInt16BE(bytes, pos)
                        if (segLen < 2 || pos > n - segLen) return false
                        pos += segLen
                    }
                }
            } else {
                if (bytes[pos] != 0xFF.toByte()) {
                    pos++
                    continue
                }
                while (pos < n && bytes[pos] == 0xFF.toByte()) {
                    pos++
                }
                if (pos >= n) return false

                val b = bytes[pos].toInt() and 0xFF
                pos++

                when {
                    b == 0x00 -> continue // Byte-stuffed literal 0xFF
                    b in 0xD0..0xD7 -> continue // RST0..RST7 restart marker
                    b == 0xD9 -> return true // Complete EOI reached
                    b == 0x01 || b == 0xD8 -> continue
                    else -> {
                        // Another marker (e.g., subsequent DHT/DQT/SOS in progressive JPEG)
                        if (pos + 2 > n) return false
                        val segLen = readUInt16BE(bytes, pos)
                        if (segLen < 2 || pos > n - segLen) return false
                        pos += segLen
                        // Stay in scan if SOS (0xDA); otherwise scan markers until next SOS or EOI
                        inScan = (b == 0xDA)
                    }
                }
            }
        }
        return false
    }

    /**
     * Returns `true` if [bytes] begins with the 8-byte PNG signature and contains the exact
     * 12-byte `IEND` chunk within the trailing 4096 bytes.
     */
    fun hasCompletePngIend(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_SIGNATURE.size + PNG_IEND_CHUNK.size) return false
        if (!matchesAt(bytes, 0, PNG_SIGNATURE)) return false

        val start = maxOf(PNG_SIGNATURE.size, bytes.size - PNG_IEND_SCAN_WINDOW)
        val lastCandidate = bytes.size - PNG_IEND_CHUNK.size
        for (i in start..lastCandidate) {
            if (matchesAt(bytes, i, PNG_IEND_CHUNK)) {
                return true
            }
        }
        return false
    }

    /**
     * Returns `true` if [bytes] is a progressive JPEG (`SOF2 = FF C2`) that has completed at least
     * one entropy-coded scan after `SOS` (`FF DA`), evidenced by a non-stuffed, non-restart marker.
     */
    fun isProgressiveJpegWithCompletedScan(bytes: ByteArray): Boolean {
        if (bytes.size < 4 || !isJpegStart(bytes)) return false

        var pos = 2
        val n = bytes.size
        var isProgressive = false

        while (pos < n) {
            while (pos < n && bytes[pos] != 0xFF.toByte()) {
                pos++
            }
            while (pos < n && bytes[pos] == 0xFF.toByte()) {
                pos++
            }
            if (pos >= n) return false

            val marker = bytes[pos].toInt() and 0xFF
            pos++

            when {
                marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xD8 -> {
                    continue
                }
                marker == 0xD9 -> return false
                marker == 0xC2 -> {
                    isProgressive = true
                    if (pos + 2 > n) return false
                    val segLen = readUInt16BE(bytes, pos)
                    if (segLen < 2 || pos > n - segLen) return false
                    pos += segLen
                }
                marker == 0xDA -> {
                    if (!isProgressive) return false
                    if (pos + 2 > n) return false
                    val segLen = readUInt16BE(bytes, pos)
                    if (segLen < 2 || pos > n - segLen) return false
                    pos += segLen

                    // Scan first entropy-coded segment for any non-stuffed, non-RST marker
                    while (pos < n) {
                        if (bytes[pos] != 0xFF.toByte()) {
                            pos++
                            continue
                        }
                        while (pos < n && bytes[pos] == 0xFF.toByte()) {
                            pos++
                        }
                        if (pos >= n) return false
                        val b = bytes[pos].toInt() and 0xFF
                        pos++
                        if (b == 0x00 || b in 0xD0..0xD7) {
                            continue
                        }
                        return true
                    }
                    return false
                }
                else -> {
                    if (pos + 2 > n) return false
                    val segLen = readUInt16BE(bytes, pos)
                    if (segLen < 2 || pos > n - segLen) return false
                    pos += segLen
                }
            }
        }
        return false
    }

    /**
     * Pure-byte JPEG APP1 EXIF scanner extracting an embedded IFD1 JPEG thumbnail together with
     * the IFD0 orientation value (1..8, defaulting to 1). Overflow-safe on untrusted inputs.
     */
    fun extractExifApp1Thumbnail(headBytes: ByteArray): Pair<ByteArray, Int>? {
        if (headBytes.size < 4 || !isJpegStart(headBytes)) return null

        var pos = 2
        val n = headBytes.size

        while (pos < n) {
            if (headBytes[pos] != 0xFF.toByte()) {
                pos++
                continue
            }
            while (pos < n && headBytes[pos] == 0xFF.toByte()) {
                pos++
            }
            if (pos >= n) break

            val marker = headBytes[pos].toInt() and 0xFF
            pos++

            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xD8) {
                continue
            }

            if (pos + 2 > n) break
            val segLen = readUInt16BE(headBytes, pos)
            if (segLen < 2) break

            val segDataStart = pos + 2
            val segEndLong = pos.toLong() + segLen.toLong()
            val segEnd = minOf(n.toLong(), segEndLong).toInt()

            if (marker == 0xE1 && segEnd - segDataStart >= EXIF_HEADER.size + 8) {
                if (matchesAt(headBytes, segDataStart, EXIF_HEADER)) {
                    val parsed = parseTiffExifThumbnail(
                        data = headBytes,
                        tiffStart = segDataStart + EXIF_HEADER.size,
                        tiffEnd = segEnd,
                    )
                    if (parsed != null) return parsed
                }
            }

            if (segEndLong > n.toLong()) break
            pos = segEndLong.toInt()
        }

        return null
    }

    /**
     * Pure-byte audio cover-art extractor supporting ID3v2.2 (`PIC`), ID3v2.3/v2.4 (`APIC`),
     * FLAC (`fLaC` metadata block type 6 `PICTURE`), and M4A/MP4 (`covr`/`data` atom).
     */
    fun extractAudioCoverArt(headBytes: ByteArray, fileExtension: String): ByteArray? {
        if (headBytes.size < 16) return null
        val ext = fileExtension.trim().lowercase(Locale.ROOT)

        // 1. ID3v2 header ("ID3")
        if (headBytes[0] == 'I'.code.toByte() &&
            headBytes[1] == 'D'.code.toByte() &&
            headBytes[2] == '3'.code.toByte()
        ) {
            extractId3CoverArt(headBytes)?.let { return it }
        }

        // 2. FLAC header ("fLaC")
        if (headBytes[0] == 'f'.code.toByte() &&
            headBytes[1] == 'L'.code.toByte() &&
            headBytes[2] == 'a'.code.toByte() &&
            headBytes[3] == 'C'.code.toByte()
        ) {
            extractFlacCoverArt(headBytes)?.let { return it }
        }

        // 3. MP4 / M4A container ("ftyp" at offset 4 or m4a/mp4/m4b/alac extension)
        val hasFtyp = headBytes.size >= 8 &&
            headBytes[4] == 'f'.code.toByte() &&
            headBytes[5] == 't'.code.toByte() &&
            headBytes[6] == 'y'.code.toByte() &&
            headBytes[7] == 'p'.code.toByte()
        if (hasFtyp || ext == "m4a" || ext == "mp4" || ext == "m4b" || ext == "alac") {
            extractMp4CoverArt(headBytes)?.let { return it }
        }

        return null
    }

    /**
     * Attempts zero-extra-RTT thumbnail extraction from [headBytes] using:
     * - Strategy A: EXIF APP1 embedded thumbnail (with orientation + `>= 64px` gate)
     * - Strategy B2: Complete small JPEG (`FF D9`) or complete small PNG (`IEND`)
     * - Strategy B3: Progressive JPEG (`SOF2`) with at least one completed scan
     *
     * Truncated baseline JPEGs (without EXIF thumbnail or EOI) and truncated PNGs (without IEND)
     * strictly return `null`.
     */
    fun extractQuickImageThumbnailBytes(
        headBytes: ByteArray,
        maxPixelSize: Int = 320,
        quality: Int = 78,
    ): ByteArray? {
        if (headBytes.size < 16) return null
        val safeMaxDim = maxPixelSize.coerceIn(MIN_QUICK_THUMBNAIL_DIMENSION, 2048)
        val safeQuality = quality.coerceIn(10, 100)

        // Strategy A: Embedded EXIF APP1 thumbnail
        extractExifApp1Thumbnail(headBytes)?.let { (thumbBytes, orientation) ->
            val dims = parseImageDimensions(thumbBytes)
            val passesDimGate = dims == null ||
                (dims.first >= MIN_QUICK_THUMBNAIL_DIMENSION && dims.second >= MIN_QUICK_THUMBNAIL_DIMENSION)
            if (passesDimGate) {
                when (val transcoded = transcodeThumbnail(thumbBytes, orientation, safeMaxDim, safeQuality)) {
                    is TranscodeOutcome.Encoded -> return transcoded.bytes
                    TranscodeOutcome.UnavailableOnJvm -> {
                        if (dims != null &&
                            dims.first >= MIN_QUICK_THUMBNAIL_DIMENSION &&
                            dims.second >= MIN_QUICK_THUMBNAIL_DIMENSION
                        ) {
                            return thumbBytes
                        }
                    }
                    TranscodeOutcome.Rejected -> Unit
                }
            }
        }

        // Strategy B2: Complete small JPEG or PNG already wholly within headBytes
        if (hasCompleteJpegEoi(headBytes) || hasCompletePngIend(headBytes)) {
            val dims = parseImageDimensions(headBytes)
            if (dims != null &&
                (dims.first < MIN_QUICK_THUMBNAIL_DIMENSION || dims.second < MIN_QUICK_THUMBNAIL_DIMENSION)
            ) {
                return null
            }
            val orientation = extractExifOrientation(headBytes)
            return when (val transcoded = transcodeThumbnail(headBytes, orientation, safeMaxDim, safeQuality)) {
                is TranscodeOutcome.Encoded -> transcoded.bytes
                TranscodeOutcome.UnavailableOnJvm -> {
                    if (dims != null &&
                        dims.first >= MIN_QUICK_THUMBNAIL_DIMENSION &&
                        dims.second >= MIN_QUICK_THUMBNAIL_DIMENSION
                    ) {
                        headBytes.copyOf()
                    } else {
                        null
                    }
                }
                TranscodeOutcome.Rejected -> null
            }
        }

        // Strategy B3: Progressive JPEG with at least one completed scan
        if (isProgressiveJpegWithCompletedScan(headBytes)) {
            val dims = parseImageDimensions(headBytes)
            if (dims != null &&
                (dims.first < MIN_QUICK_THUMBNAIL_DIMENSION || dims.second < MIN_QUICK_THUMBNAIL_DIMENSION)
            ) {
                return null
            }
            val orientation = extractExifOrientation(headBytes)
            return when (val transcoded = transcodeThumbnail(headBytes, orientation, safeMaxDim, safeQuality)) {
                is TranscodeOutcome.Encoded -> transcoded.bytes
                TranscodeOutcome.UnavailableOnJvm -> {
                    if (dims != null &&
                        dims.first >= MIN_QUICK_THUMBNAIL_DIMENSION &&
                        dims.second >= MIN_QUICK_THUMBNAIL_DIMENSION
                    ) {
                        headBytes.copyOf()
                    } else {
                        null
                    }
                }
                TranscodeOutcome.Rejected -> null
            }
        }

        // Truncated baseline JPEG / truncated PNG / unrecognized header
        return null
    }

    // ---------------------------------------------------------------------------------------------
    // Internal EXIF / TIFF helpers
    // ---------------------------------------------------------------------------------------------

    private fun parseTiffExifThumbnail(
        data: ByteArray,
        tiffStart: Int,
        tiffEnd: Int,
    ): Pair<ByteArray, Int>? {
        val tiffLen = tiffEnd - tiffStart
        if (tiffLen < 8) return null

        val isLE = when {
            data[tiffStart] == 0x49.toByte() && data[tiffStart + 1] == 0x49.toByte() -> true
            data[tiffStart] == 0x4D.toByte() && data[tiffStart + 1] == 0x4D.toByte() -> false
            else -> return null
        }

        val magic = readUInt16(data, tiffStart + 2, isLE)
        if (magic != 0x002A) return null

        val ifd0Offset = readUInt32(data, tiffStart + 4, isLE)
        if (ifd0Offset < 8L || ifd0Offset > tiffLen.toLong() - 2L) return null

        val ifd0Pos = tiffStart + ifd0Offset.toInt()
        val ifd0Count = readUInt16(data, ifd0Pos, isLE)
        val ifd0NextOffsetRel = ifd0Offset + 2L + ifd0Count.toLong() * 12L
        if (ifd0NextOffsetRel + 4L > tiffLen.toLong()) return null

        var orientation = 1
        for (i in 0 until ifd0Count) {
            val entryPos = ifd0Pos + 2 + i * 12
            val tag = readUInt16(data, entryPos, isLE)
            if (tag == 0x0112) {
                val value = readTiffScalarValue(data, entryPos, isLE)?.toInt()
                if (value != null && value in 1..8) {
                    orientation = value
                }
            }
        }

        val ifd1Offset = readUInt32(data, tiffStart + ifd0NextOffsetRel.toInt(), isLE)
        if (ifd1Offset == 0L || ifd1Offset > tiffLen.toLong() - 2L) return null

        val ifd1Pos = tiffStart + ifd1Offset.toInt()
        val ifd1Count = readUInt16(data, ifd1Pos, isLE)
        val ifd1EndRel = ifd1Offset + 2L + ifd1Count.toLong() * 12L
        if (ifd1EndRel > tiffLen.toLong()) return null

        var thumbOffset: Long? = null
        var thumbLength: Long? = null
        for (i in 0 until ifd1Count) {
            val entryPos = ifd1Pos + 2 + i * 12
            val tag = readUInt16(data, entryPos, isLE)
            when (tag) {
                0x0201 -> thumbOffset = readTiffScalarValue(data, entryPos, isLE)
                0x0202 -> thumbLength = readTiffScalarValue(data, entryPos, isLE)
            }
        }

        val off = thumbOffset ?: return null
        val len = thumbLength ?: return null
        if (off <= 0L || len < 4L) return null
        if (off > tiffLen.toLong() || len > tiffLen.toLong() - off) return null

        val absStart = tiffStart + off.toInt()
        val absEnd = absStart + len.toInt()
        if (absStart < tiffStart || absEnd > tiffEnd || absEnd - absStart < 4) return null
        if (data[absStart] != 0xFF.toByte() || data[absStart + 1] != 0xD8.toByte()) return null

        return data.copyOfRange(absStart, absEnd) to orientation
    }

    private fun extractExifOrientation(headBytes: ByteArray): Int {
        if (headBytes.size < 4 || !isJpegStart(headBytes)) return 1
        var pos = 2
        val n = headBytes.size
        while (pos < n) {
            if (headBytes[pos] != 0xFF.toByte()) {
                pos++
                continue
            }
            while (pos < n && headBytes[pos] == 0xFF.toByte()) pos++
            if (pos >= n) break
            val marker = headBytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xD8) continue
            if (pos + 2 > n) break
            val segLen = readUInt16BE(headBytes, pos)
            if (segLen < 2) break
            val segStart = pos + 2
            val segEndLong = pos.toLong() + segLen.toLong()
            val segEnd = minOf(n.toLong(), segEndLong).toInt()
            if (marker == 0xE1 && segEnd - segStart >= EXIF_HEADER.size + 8 &&
                matchesAt(headBytes, segStart, EXIF_HEADER)
            ) {
                val tiffStart = segStart + EXIF_HEADER.size
                val tiffLen = segEnd - tiffStart
                val isLE = when {
                    headBytes[tiffStart] == 0x49.toByte() && headBytes[tiffStart + 1] == 0x49.toByte() -> true
                    headBytes[tiffStart] == 0x4D.toByte() && headBytes[tiffStart + 1] == 0x4D.toByte() -> false
                    else -> null
                }
                if (isLE != null && readUInt16(headBytes, tiffStart + 2, isLE) == 0x002A) {
                    val ifd0Offset = readUInt32(headBytes, tiffStart + 4, isLE)
                    if (ifd0Offset >= 8L && ifd0Offset <= tiffLen.toLong() - 2L) {
                        val ifd0Pos = tiffStart + ifd0Offset.toInt()
                        val count = readUInt16(headBytes, ifd0Pos, isLE)
                        if (ifd0Offset + 2L + count.toLong() * 12L <= tiffLen.toLong()) {
                            for (i in 0 until count) {
                                val entryPos = ifd0Pos + 2 + i * 12
                                if (readUInt16(headBytes, entryPos, isLE) == 0x0112) {
                                    val v = readTiffScalarValue(headBytes, entryPos, isLE)?.toInt()
                                    if (v != null && v in 1..8) return v
                                }
                            }
                        }
                    }
                }
            }
            if (segEndLong > n.toLong()) break
            pos = segEndLong.toInt()
        }
        return 1
    }

    private fun readTiffScalarValue(data: ByteArray, entryPos: Int, isLE: Boolean): Long? {
        val type = readUInt16(data, entryPos + 2, isLE)
        val count = readUInt32(data, entryPos + 4, isLE)
        if (count < 1L) return null
        return when (type) {
            3 -> readUInt16(data, entryPos + 8, isLE).toLong() // SHORT
            4 -> readUInt32(data, entryPos + 8, isLE) // LONG
            else -> null
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Internal Audio Cover Art parsers
    // ---------------------------------------------------------------------------------------------

    private fun extractId3CoverArt(bytes: ByteArray): ByteArray? {
        if (bytes.size < 10) return null
        val majorVersion = bytes[3].toInt() and 0xFF
        if (majorVersion !in 2..4) return null
        val flags = bytes[5].toInt() and 0xFF
        val tagUnsync = (flags and 0x80) != 0
        val hasExtHeader = (flags and 0x40) != 0

        val tagSize = readSynchsafeInt32(bytes, 6) ?: return null
        val rawTagEnd = minOf(bytes.size.toLong(), 10L + tagSize.toLong()).toInt()
        val working: ByteArray
        var pos: Int
        val tagEnd: Int
        if (tagUnsync && majorVersion <= 3) {
            working = deUnsynchronize(bytes.copyOfRange(10, rawTagEnd))
            pos = 0
            tagEnd = working.size
        } else {
            working = bytes
            pos = 10
            tagEnd = rawTagEnd
        }

        if (hasExtHeader && majorVersion >= 3 && pos + 4 <= tagEnd) {
            if (majorVersion == 3) {
                val extSize = readUInt32BE(working, pos)
                if (extSize > tagEnd.toLong() - pos.toLong() - 4L) return null
                pos += 4 + extSize.toInt()
            } else {
                val extSize = readSynchsafeInt32(working, pos) ?: return null
                if (extSize < 6 || extSize > tagEnd - pos) return null
                pos += extSize
            }
        }

        if (majorVersion == 2) {
            // ID3v2.2: 3-byte frame ID + 3-byte big-endian size
            while (pos + 6 <= tagEnd) {
                if (working[pos] == 0.toByte() && working[pos + 1] == 0.toByte() && working[pos + 2] == 0.toByte()) {
                    break
                }
                val frameId = readAscii(working, pos, 3)
                val frameSize = readUInt24BE(working, pos + 3)
                val bodyStart = pos + 6
                if (frameSize <= 0 || frameSize > tagEnd - bodyStart) break
                val bodyEnd = bodyStart + frameSize
                if (frameId == "PIC") {
                    val payload = working.copyOfRange(bodyStart, bodyEnd)
                    parseId3v22PicPayload(payload)?.let { return it }
                }
                pos = bodyEnd
            }
        } else {
            // ID3v2.3 / ID3v2.4: 4-byte frame ID + 4-byte size + 2-byte flags
            while (pos + 10 <= tagEnd) {
                if (working[pos] == 0.toByte() &&
                    working[pos + 1] == 0.toByte() &&
                    working[pos + 2] == 0.toByte() &&
                    working[pos + 3] == 0.toByte()
                ) {
                    break
                }
                val frameId = readAscii(working, pos, 4)
                val frameSizeLong = if (majorVersion == 4) {
                    readSynchsafeInt32(working, pos + 4)?.toLong() ?: readUInt32BE(working, pos + 4)
                } else {
                    readUInt32BE(working, pos + 4)
                }
                val frameFlags = readUInt16BE(working, pos + 8)
                val bodyStart = pos + 10
                if (frameSizeLong <= 0L || frameSizeLong > (tagEnd - bodyStart).toLong()) break
                val bodyEnd = bodyStart + frameSizeLong.toInt()

                if (frameId == "APIC") {
                    var rawFrame = working.copyOfRange(bodyStart, bodyEnd)
                    val frameUnsync = majorVersion == 4 && (frameFlags and 0x0002) != 0
                    val hasDataLenIndicator = majorVersion == 4 && (frameFlags and 0x0001) != 0
                    if (majorVersion == 4 && (tagUnsync || frameUnsync)) {
                        rawFrame = deUnsynchronize(rawFrame)
                    }
                    val offset = if (hasDataLenIndicator && rawFrame.size > 4) 4 else 0
                    parseId3ApicPayload(rawFrame, offset)?.let { return it }
                }
                pos = bodyEnd
            }
        }
        return null
    }

    private fun parseId3v22PicPayload(payload: ByteArray): ByteArray? {
        // encoding (1) + format (3) + pictureType (1) + description (null-terminated) + image
        if (payload.size < 6) return null
        val encoding = payload[0].toInt() and 0xFF
        val descStart = 5
        val imgStart = skipNullTerminatedString(payload, descStart, encoding) ?: return null
        if (imgStart >= payload.size) return null
        val img = payload.copyOfRange(imgStart, payload.size)
        return if (looksLikeImageData(img)) img else null
    }

    private fun parseId3ApicPayload(payload: ByteArray, startOffset: Int): ByteArray? {
        // encoding (1) + mime (null-terminated) + picType (1) + desc (null-terminated) + image
        if (startOffset + 4 >= payload.size) return null
        val encoding = payload[startOffset].toInt() and 0xFF
        val afterMime = skipNullTerminatedString(payload, startOffset + 1, encoding = 0) ?: return null
        if (afterMime >= payload.size) return null
        val descStart = afterMime + 1 // skip pictureType byte
        if (descStart > payload.size) return null
        val imgStart = skipNullTerminatedString(payload, descStart, encoding) ?: return null
        if (imgStart >= payload.size) return null
        val img = payload.copyOfRange(imgStart, payload.size)
        return if (looksLikeImageData(img)) img else null
    }

    private fun skipNullTerminatedString(data: ByteArray, start: Int, encoding: Int): Int? {
        if (start >= data.size) return null
        return if (encoding == 1 || encoding == 2) {
            // UTF-16 (2-byte null terminator 00 00)
            var p = start
            while (p + 1 < data.size) {
                if (data[p] == 0.toByte() && data[p + 1] == 0.toByte()) {
                    return p + 2
                }
                p += 2
            }
            null
        } else {
            // ISO-8859-1 or UTF-8 (1-byte null terminator)
            var p = start
            while (p < data.size) {
                if (data[p] == 0.toByte()) {
                    return p + 1
                }
                p++
            }
            null
        }
    }

    private fun deUnsynchronize(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size)
        var i = 0
        while (i < input.size) {
            out.write(input[i].toInt() and 0xFF)
            if (input[i] == 0xFF.toByte() && i + 1 < input.size && input[i + 1] == 0x00.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun extractFlacCoverArt(bytes: ByteArray): ByteArray? {
        var pos = 4
        val n = bytes.size
        var iterations = 0

        while (pos + 4 <= n && iterations < 256) {
            iterations++
            val headerByte = bytes[pos].toInt() and 0xFF
            val isLast = (headerByte and 0x80) != 0
            val blockType = headerByte and 0x7F
            val blockLen = readUInt24BE(bytes, pos + 1)
            val bodyStart = pos + 4
            if (blockLen < 0 || blockLen > n - bodyStart) break
            val bodyEnd = bodyStart + blockLen

            if (blockType == 6) {
                parseFlacPictureBlock(bytes, bodyStart, bodyEnd)?.let { return it }
            }

            if (isLast) break
            pos = bodyEnd
        }
        return null
    }

    private fun parseFlacPictureBlock(bytes: ByteArray, start: Int, end: Int): ByteArray? {
        var p = start
        if (p + 8 > end) return null
        p += 4 // pictureType
        val mimeLen = readUInt32BE(bytes, p)
        p += 4
        if (mimeLen < 0L || mimeLen > (end - p).toLong()) return null
        p += mimeLen.toInt()

        if (p + 4 > end) return null
        val descLen = readUInt32BE(bytes, p)
        p += 4
        if (descLen < 0L || descLen > (end - p).toLong()) return null
        p += descLen.toInt()

        if (p + 20 > end) return null
        p += 16 // width, height, depth, indexedColors
        val dataLen = readUInt32BE(bytes, p)
        p += 4
        if (dataLen <= 0L || dataLen > (end - p).toLong()) return null

        val img = bytes.copyOfRange(p, p + dataLen.toInt())
        return if (looksLikeImageData(img)) img else null
    }

    private fun extractMp4CoverArt(bytes: ByteArray): ByteArray? {
        return findMp4CovrAtom(bytes, start = 0, end = bytes.size, depth = 0)
    }

    private fun findMp4CovrAtom(bytes: ByteArray, start: Int, end: Int, depth: Int): ByteArray? {
        if (depth > MAX_ATOM_RECURSION_DEPTH || start < 0 || end > bytes.size || start + 8 > end) {
            return null
        }

        var offset = start.toLong()
        val endLong = end.toLong()
        var iterations = 0

        while (iterations < MAX_BMFF_ITERATIONS && offset + 8L <= endLong) {
            iterations++
            val pos = offset.toInt()
            val size32 = readUInt32BE(bytes, pos)
            val boxType = readFourCC(bytes, pos + 4)

            val headerSize: Long
            val boxSize: Long
            when {
                size32 == 1L -> {
                    if (offset + 16L > endLong) break
                    val size64 = readInt64BE(bytes, pos + 8)
                    if (size64 < 16L) break
                    headerSize = 16L
                    boxSize = size64
                }
                size32 == 0L -> {
                    headerSize = 8L
                    boxSize = endLong - offset
                }
                size32 < 8L -> break
                else -> {
                    headerSize = 8L
                    boxSize = size32
                }
            }

            if (boxSize <= 0L || offset > Long.MAX_VALUE - boxSize) break
            val boxEndLong = minOf(endLong, offset + boxSize)
            val childStart = (offset + headerSize).toInt()
            val childEnd = boxEndLong.toInt()

            when (boxType) {
                "moov", "udta", "ilst" -> {
                    findMp4CovrAtom(bytes, childStart, childEnd, depth + 1)?.let { return it }
                }
                "meta" -> {
                    // `meta` is normally a FullBox with 4-byte version/flags header
                    if (childStart + 4 <= childEnd) {
                        findMp4CovrAtom(bytes, childStart + 4, childEnd, depth + 1)?.let { return it }
                    }
                    findMp4CovrAtom(bytes, childStart, childEnd, depth + 1)?.let { return it }
                }
                "covr" -> {
                    extractMp4CovrDataPayload(bytes, childStart, childEnd)?.let { return it }
                }
            }

            if (offset + boxSize > endLong) break
            offset += boxSize
        }

        return null
    }

    private fun extractMp4CovrDataPayload(bytes: ByteArray, start: Int, end: Int): ByteArray? {
        var offset = start.toLong()
        val endLong = end.toLong()
        var iterations = 0

        while (iterations < 64 && offset + 8L <= endLong) {
            iterations++
            val pos = offset.toInt()
            val size32 = readUInt32BE(bytes, pos)
            val boxType = readFourCC(bytes, pos + 4)
            val headerSize: Long
            val boxSize: Long
            when {
                size32 == 1L -> {
                    if (offset + 16L > endLong) break
                    val size64 = readInt64BE(bytes, pos + 8)
                    if (size64 < 16L) break
                    headerSize = 16L
                    boxSize = size64
                }
                size32 == 0L -> {
                    headerSize = 8L
                    boxSize = endLong - offset
                }
                size32 < 8L -> break
                else -> {
                    headerSize = 8L
                    boxSize = size32
                }
            }
            if (boxSize <= 0L || offset > Long.MAX_VALUE - boxSize) break
            val boxEnd = minOf(endLong, offset + boxSize).toInt()
            val payloadStart = (offset + headerSize).toInt()

            if (boxType == "data") {
                // `data` atom: 4-byte type indicator + 4-byte locale + raw image payload
                val imgStart = payloadStart + 8
                if (imgStart < boxEnd) {
                    val img = bytes.copyOfRange(imgStart, boxEnd)
                    if (looksLikeImageData(img)) return img
                }
            }

            if (offset + boxSize > endLong) break
            offset += boxSize
        }
        return null
    }

    private fun looksLikeImageData(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        // JPEG
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return true
        }
        // PNG
        if (matchesAt(bytes, 0, PNG_SIGNATURE)) {
            return true
        }
        // WebP: RIFF....WEBP
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            return true
        }
        // GIF87a / GIF89a
        if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            return true
        }
        // BMP
        if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) {
            return true
        }
        // HEIC / AVIF
        if (bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            return true
        }
        return false
    }

    // ---------------------------------------------------------------------------------------------
    // Pure-byte image dimension parser & Android BitmapFactory transcoder
    // ---------------------------------------------------------------------------------------------

    private fun parseImageDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size >= 24 && matchesAt(bytes, 0, PNG_SIGNATURE)) {
            // IHDR chunk is always first: length(4) + "IHDR"(4) + width(4) + height(4)
            if (bytes[12] == 'I'.code.toByte() && bytes[13] == 'H'.code.toByte() &&
                bytes[14] == 'D'.code.toByte() && bytes[15] == 'R'.code.toByte()
            ) {
                val w = readUInt32BE(bytes, 16)
                val h = readUInt32BE(bytes, 20)
                if (w in 1L..Int.MAX_VALUE.toLong() && h in 1L..Int.MAX_VALUE.toLong()) {
                    return w.toInt() to h.toInt()
                }
            }
            return null
        }

        if (isJpegStart(bytes)) {
            var pos = 2
            val n = bytes.size
            while (pos < n) {
                if (bytes[pos] != 0xFF.toByte()) {
                    pos++
                    continue
                }
                while (pos < n && bytes[pos] == 0xFF.toByte()) pos++
                if (pos >= n) break
                val marker = bytes[pos].toInt() and 0xFF
                pos++
                if (marker == 0xD9 || marker == 0xDA) break
                if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xD8) {
                    continue
                }
                if (pos + 2 > n) break
                val segLen = readUInt16BE(bytes, pos)
                if (segLen < 2) break

                val isSof = marker in 0xC0..0xCF &&
                    marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                if (isSof && pos + 7 <= n) {
                    val height = readUInt16BE(bytes, pos + 3)
                    val width = readUInt16BE(bytes, pos + 5)
                    if (width > 0 && height > 0) {
                        return width to height
                    }
                    return null
                }

                val nextPosLong = pos.toLong() + segLen.toLong()
                if (nextPosLong > n.toLong()) break
                pos = nextPosLong.toInt()
            }
        }
        return null
    }

    private sealed class TranscodeOutcome {
        data class Encoded(val bytes: ByteArray) : TranscodeOutcome()
        data object UnavailableOnJvm : TranscodeOutcome()
        data object Rejected : TranscodeOutcome()
    }

    private fun transcodeThumbnail(
        imageBytes: ByteArray,
        orientation: Int,
        maxPixelSize: Int,
        quality: Int,
    ): TranscodeOutcome {
        // Plain JVM unit tests have Build.FINGERPRINT == null (Android stubs return default values).
        if (Build.FINGERPRINT == null) {
            return TranscodeOutcome.UnavailableOnJvm
        }

        return synchronized(encodeLock) {
            var decoded: Bitmap? = null
            var transformed: Bitmap? = null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
                val outW = bounds.outWidth
                val outH = bounds.outHeight
                if (outW <= 0 || outH <= 0) {
                    return@synchronized TranscodeOutcome.Rejected
                }
                if (outW < MIN_QUICK_THUMBNAIL_DIMENSION || outH < MIN_QUICK_THUMBNAIL_DIMENSION) {
                    return@synchronized TranscodeOutcome.Rejected
                }

                var sampleSize = 1
                var maxDim = maxOf(outW, outH)
                while (maxDim / (sampleSize * 2) >= maxPixelSize) {
                    sampleSize *= 2
                }

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                decoded = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts)
                    ?: return@synchronized TranscodeOutcome.Rejected

                val srcW = decoded.width
                val srcH = decoded.height
                if (srcW <= 0 || srcH <= 0) {
                    return@synchronized TranscodeOutcome.Rejected
                }

                val matrix = buildOrientationAndScaleMatrix(srcW, srcH, orientation, maxPixelSize)
                val targetBitmap = if (!matrix.isIdentity) {
                    transformed = Bitmap.createBitmap(decoded, 0, 0, srcW, srcH, matrix, true)
                    transformed
                } else {
                    decoded
                }

                val out = ByteArrayOutputStream(16 * 1024)
                val ok = targetBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (!ok) {
                    TranscodeOutcome.Rejected
                } else {
                    val encoded = out.toByteArray()
                    if (encoded.size >= 16) {
                        TranscodeOutcome.Encoded(encoded)
                    } else {
                        TranscodeOutcome.Rejected
                    }
                }
            } catch (_: Throwable) {
                TranscodeOutcome.Rejected
            } finally {
                if (transformed != null && transformed !== decoded) {
                    runCatching { transformed.recycle() }
                }
                if (decoded != null) {
                    runCatching { decoded.recycle() }
                }
            }
        }
    }

    private fun buildOrientationAndScaleMatrix(
        srcW: Int,
        srcH: Int,
        orientation: Int,
        maxPixelSize: Int,
    ): Matrix {
        val matrix = Matrix()
        val maxSide = maxOf(srcW, srcH)
        if (maxSide > maxPixelSize) {
            val scale = maxPixelSize.toFloat() / maxSide.toFloat()
            matrix.postScale(scale, scale)
        }
        when (orientation) {
            2 -> matrix.postScale(-1f, 1f)
            3 -> matrix.postRotate(180f)
            4 -> matrix.postScale(1f, -1f)
            5 -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            6 -> matrix.postRotate(90f)
            7 -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            8 -> matrix.postRotate(270f)
        }
        return matrix
    }

    // ---------------------------------------------------------------------------------------------
    // Low-level binary reading helpers
    // ---------------------------------------------------------------------------------------------

    private fun isJpegStart(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

    private fun matchesAt(data: ByteArray, offset: Int, pattern: ByteArray): Boolean {
        if (offset < 0 || offset > data.size - pattern.size) return false
        for (i in pattern.indices) {
            if (data[offset + i] != pattern[i]) return false
        }
        return true
    }

    private fun readUInt16BE(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun readUInt16(data: ByteArray, offset: Int, isLE: Boolean): Int {
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        return if (isLE) (b0 or (b1 shl 8)) else ((b0 shl 8) or b1)
    }

    private fun readUInt24BE(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 16) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            (data[offset + 2].toInt() and 0xFF)

    private fun readUInt32BE(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFFL) shl 24) or
            ((data[offset + 1].toLong() and 0xFFL) shl 16) or
            ((data[offset + 2].toLong() and 0xFFL) shl 8) or
            (data[offset + 3].toLong() and 0xFFL)

    private fun readUInt32(data: ByteArray, offset: Int, isLE: Boolean): Long {
        val b0 = data[offset].toLong() and 0xFFL
        val b1 = data[offset + 1].toLong() and 0xFFL
        val b2 = data[offset + 2].toLong() and 0xFFL
        val b3 = data[offset + 3].toLong() and 0xFFL
        return if (isLE) {
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        } else {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }

    private fun readInt64BE(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFFL) shl 56) or
            ((data[offset + 1].toLong() and 0xFFL) shl 48) or
            ((data[offset + 2].toLong() and 0xFFL) shl 40) or
            ((data[offset + 3].toLong() and 0xFFL) shl 32) or
            ((data[offset + 4].toLong() and 0xFFL) shl 24) or
            ((data[offset + 5].toLong() and 0xFFL) shl 16) or
            ((data[offset + 6].toLong() and 0xFFL) shl 8) or
            (data[offset + 7].toLong() and 0xFFL)

    private fun readSynchsafeInt32(data: ByteArray, offset: Int): Int? {
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        val b2 = data[offset + 2].toInt() and 0xFF
        val b3 = data[offset + 3].toInt() and 0xFF
        if ((b0 and 0x80) != 0 || (b1 and 0x80) != 0 || (b2 and 0x80) != 0 || (b3 and 0x80) != 0) {
            return null
        }
        return (b0 shl 21) or (b1 shl 14) or (b2 shl 7) or b3
    }

    private fun readFourCC(data: ByteArray, offset: Int): String = readAscii(data, offset, 4)

    private fun readAscii(data: ByteArray, offset: Int, length: Int): String {
        val chars = CharArray(length)
        for (i in 0 until length) {
            chars[i] = (data[offset + i].toInt() and 0xFF).toChar()
        }
        return String(chars)
    }
}
