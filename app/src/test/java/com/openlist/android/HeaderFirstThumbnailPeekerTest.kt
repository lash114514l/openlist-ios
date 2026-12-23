package com.openlist.android

import com.openlist.android.core.ucdp.HeaderFirstThumbnailPeeker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random

class HeaderFirstThumbnailPeekerTest {

    @Test
    fun testInspectVideoContainerFastStartTailMoovAndMkv() {
        // 1. Fast-start MP4: ftyp(20B) + moov(32B)
        val fastStartMp4 = ByteArrayOutputStream().apply {
            writeBox("ftyp", ByteArray(12))
            writeBox("moov", ByteArray(24))
        }.toByteArray()
        val fastHint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
            headBytes = fastStartMp4,
            fileExtension = "mp4",
            totalPlaintextSize = 50L * 1024L * 1024L,
        )
        assertEquals("isobmff", fastHint.containerKind)
        assertTrue(fastHint.isFastStart)
        assertEquals(0L, fastHint.tailPrefetchBytes)

        // 2. Tail-moov MP4: ftyp(20B) + 40 MiB mdat header inside headBytes
        val mdatSize = 40L * 1024L * 1024L
        val totalMp4Size = 20L + mdatSize + 600L * 1024L // 600 KiB trailing moov
        val tailMoovHead = ByteArrayOutputStream().apply {
            writeBox("ftyp", ByteArray(12))
            writeUInt32BE(mdatSize)
            write("mdat".toByteArray(Charsets.US_ASCII))
            write(ByteArray(64))
        }.toByteArray()
        val tailHint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
            headBytes = tailMoovHead,
            fileExtension = "mp4",
            totalPlaintextSize = totalMp4Size,
        )
        assertEquals("isobmff", tailHint.containerKind)
        assertFalse(tailHint.isFastStart)
        assertEquals(600L * 1024L, tailHint.tailPrefetchBytes)

        // 3. MKV EBML container: magic 1A 45 DF A3
        val mkvHead = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x86.toByte(), 0x81.toByte())
        val mkvHint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
            headBytes = mkvHead,
            fileExtension = "mkv",
            totalPlaintextSize = 100L * 1024L * 1024L,
        )
        assertEquals("ebml", mkvHint.containerKind)
        assertTrue(mkvHint.isFastStart)
        assertEquals(256L * 1024L, mkvHint.tailPrefetchBytes)
    }

    @Test
    fun testTruncatedPngAndBaselineJpegRejected() {
        // Truncated PNG (signature + IHDR 128x128 + IDAT, no IEND)
        val truncatedPng = buildMinimalPng(width = 128, height = 128, includeIend = false)
        assertFalse(HeaderFirstThumbnailPeeker.hasCompletePngIend(truncatedPng))
        assertNull(HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(truncatedPng))

        // Complete small PNG (signature + IHDR 128x128 + IEND)
        val completePng = buildMinimalPng(width = 128, height = 128, includeIend = true)
        assertTrue(HeaderFirstThumbnailPeeker.hasCompletePngIend(completePng))
        assertNotNull(HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(completePng))

        // Complete PNG below 64px minimum dimension gate is rejected by quick-thumbnail extractor
        val tinyPng = buildMinimalPng(width = 32, height = 32, includeIend = true)
        assertTrue(HeaderFirstThumbnailPeeker.hasCompletePngIend(tinyPng))
        assertNull(HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(tinyPng))

        // Truncated baseline JPEG (SOI + SOF0 128x128 + SOS + scan data without EOI or EXIF)
        val truncatedJpeg = buildMinimalBaselineJpeg(width = 128, height = 128, includeEoi = false)
        assertFalse(HeaderFirstThumbnailPeeker.hasCompleteJpegEoi(truncatedJpeg))
        assertNull(HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(truncatedJpeg))

        // Complete baseline JPEG (SOI + SOF0 128x128 + SOS + stuffed FF 00 + RST0 FF D0 + EOI FF D9)
        val completeJpeg = buildMinimalBaselineJpeg(width = 128, height = 128, includeEoi = true)
        assertTrue(HeaderFirstThumbnailPeeker.hasCompleteJpegEoi(completeJpeg))
        assertNotNull(HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(completeJpeg))

        // Progressive JPEG (SOF2 = FF C2) with completed first scan
        val progressiveJpeg = buildMinimalProgressiveJpeg(width = 256, height = 256)
        assertTrue(HeaderFirstThumbnailPeeker.isProgressiveJpegWithCompletedScan(progressiveJpeg))
        assertNotNull(HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(progressiveJpeg))
    }

    @Test
    fun testAudioCoverArtId3FlacAndMp4Extraction() {
        val sampleJpeg = buildMinimalBaselineJpeg(width = 128, height = 128, includeEoi = true)

        // 1. Synthetic ID3v2.3 with APIC frame
        val apicPayload = ByteArrayOutputStream().apply {
            write(0x00) // ISO-8859-1 encoding
            write("image/jpeg".toByteArray(Charsets.US_ASCII))
            write(0x00) // MIME null terminator
            write(0x03) // Front cover picture type
            write(0x00) // Empty description null terminator
            write(sampleJpeg)
        }.toByteArray()

        val id3TagBody = ByteArrayOutputStream().apply {
            write("APIC".toByteArray(Charsets.US_ASCII))
            writeUInt32BE(apicPayload.size.toLong())
            write(byteArrayOf(0x00, 0x00)) // frame flags
            write(apicPayload)
        }.toByteArray()

        val id3Bytes = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0x03, 0x00, 0x00)) // v2.3.0, flags=0
            writeSynchsafe32(id3TagBody.size)
            write(id3TagBody)
        }.toByteArray()

        val extractedId3 = HeaderFirstThumbnailPeeker.extractAudioCoverArt(id3Bytes, "mp3")
        assertNotNull("ID3v2.3 APIC cover art should extract", extractedId3)
        assertArrayEquals(sampleJpeg, extractedId3)

        // 2. Synthetic FLAC fLaC with metadata block type 6 (PICTURE)
        val mimeBytes = "image/jpeg".toByteArray(Charsets.US_ASCII)
        val flacPicBody = ByteArrayOutputStream().apply {
            writeUInt32BE(3L) // pictureType: front cover
            writeUInt32BE(mimeBytes.size.toLong())
            write(mimeBytes)
            writeUInt32BE(0L) // description length
            write(ByteArray(16)) // width, height, depth, indexed colors
            writeUInt32BE(sampleJpeg.size.toLong())
            write(sampleJpeg)
        }.toByteArray()

        val flacBytes = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            write(0x86) // isLast=1 (0x80) | type=6 (PICTURE)
            writeUInt24BE(flacPicBody.size)
            write(flacPicBody)
        }.toByteArray()

        val extractedFlac = HeaderFirstThumbnailPeeker.extractAudioCoverArt(flacBytes, "flac")
        assertNotNull("FLAC PICTURE cover art should extract", extractedFlac)
        assertArrayEquals(sampleJpeg, extractedFlac)

        // 3. Synthetic MP4/M4A with ftyp + moov -> udta -> meta(fullbox) -> ilst -> covr -> data
        val dataAtom = ByteArrayOutputStream().apply {
            writeUInt32BE(13L) // JPEG data type indicator
            writeUInt32BE(0L) // locale
            write(sampleJpeg)
        }.toByteArray()
        val covrBox = wrapBox("covr", wrapBox("data", dataAtom))
        val ilstBox = wrapBox("ilst", covrBox)
        val metaBody = ByteArrayOutputStream().apply {
            write(ByteArray(4)) // version + flags
            write(ilstBox)
        }.toByteArray()
        val mp4Bytes = ByteArrayOutputStream().apply {
            writeBox("ftyp", "M4A \u0000\u0000\u0000\u0000M4A ".toByteArray(Charsets.US_ASCII))
            write(wrapBox("moov", wrapBox("udta", wrapBox("meta", metaBody))))
        }.toByteArray()

        val extractedMp4 = HeaderFirstThumbnailPeeker.extractAudioCoverArt(mp4Bytes, "m4a")
        assertNotNull("MP4 covr/data cover art should extract", extractedMp4)
        assertArrayEquals(sampleJpeg, extractedMp4)
    }

    @Test
    fun testExtractExifApp1ThumbnailWithOrientation() {
        val embeddedThumb = buildMinimalBaselineJpeg(width = 160, height = 120, includeEoi = true)

        // Build little-endian TIFF structure:
        // Header (8B): "II" + 0x002A + ifd0Offset(8)
        // IFD0 (2 + 12 + 4 = 18B at offset 8..26): 1 entry (Orientation 0x0112 = 6), nextIFD = 26
        // IFD1 (2 + 24 + 4 = 30B at offset 26..56): 2 entries (0x0201 offset=56, 0x0202 len=thumb.size), nextIFD = 0
        // Thumbnail JPEG starts at offset 56
        val tiff = ByteArrayOutputStream().apply {
            write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte()))
            writeUInt16LE(0x002A)
            writeUInt32LE(8L) // IFD0 offset
            // IFD0
            writeUInt16LE(1) // count=1
            writeUInt16LE(0x0112) // Orientation
            writeUInt16LE(3) // SHORT
            writeUInt32LE(1L) // count=1
            writeUInt16LE(6) // Rotate 90 CW
            writeUInt16LE(0) // padding
            writeUInt32LE(26L) // IFD1 offset
            // IFD1
            writeUInt16LE(2) // count=2
            writeUInt16LE(0x0201) // JPEGInterchangeFormat
            writeUInt16LE(4) // LONG
            writeUInt32LE(1L)
            writeUInt32LE(56L)
            writeUInt16LE(0x0202) // JPEGInterchangeFormatLength
            writeUInt16LE(4) // LONG
            writeUInt32LE(1L)
            writeUInt32LE(embeddedThumb.size.toLong())
            writeUInt32LE(0L) // next IFD = 0
            write(embeddedThumb)
        }.toByteArray()

        val app1Payload = ByteArrayOutputStream().apply {
            write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
            write(tiff)
        }.toByteArray()

        val outerJpeg = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            write(byteArrayOf(0xFF.toByte(), 0xE1.toByte()))
            writeUInt16BE(app1Payload.size + 2)
            write(app1Payload)
            // Outer image truncated before EOI: Strategy A must still recover EXIF thumbnail
            write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00))
        }.toByteArray()

        val extracted = HeaderFirstThumbnailPeeker.extractExifApp1Thumbnail(outerJpeg)
        assertNotNull(extracted)
        assertEquals(6, extracted!!.second)
        assertArrayEquals(embeddedThumb, extracted.first)
        assertNotNull(HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(outerJpeg))
    }

    @Test
    fun testFuzzAndConcurrentPeekingNeverCrash() = runTest {
        val rng = Random(987654321L)
        val random16k = ByteArray(16 * 1024).also { rng.nextBytes(it) }

        val truncatedApp1 = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00, 0x40,
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
            'I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F,
        )
        val truncatedId3 = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 0x03, 0x00, 0x00,
            0x7F, 0x7F, 0x7F, 0x7F,
            'A'.code.toByte(), 'P'.code.toByte(), 'I'.code.toByte(), 'C'.code.toByte(),
            0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00,
        )
        val truncatedFlac = byteArrayOf(
            'f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(),
            0x86.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0x00, 0x00, 0x00, 0x03, 0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        )
        val overflow64Mp4 = ByteArrayOutputStream().apply {
            writeUInt32BE(1L) // 64-bit extended box size
            write("mdat".toByteArray(Charsets.US_ASCII))
            write(
                byteArrayOf(
                    0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                    0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                )
            )
            writeUInt32BE(1L)
            write("moov".toByteArray(Charsets.US_ASCII))
            write(ByteArray(8) { 0xFF.toByte() })
        }.toByteArray()

        val corpus = listOf(
            ByteArray(0),
            byteArrayOf(0xFF.toByte()),
            truncatedApp1,
            truncatedId3,
            truncatedFlac,
            overflow64Mp4,
            random16k,
        )
        val extensions = listOf("jpg", "mp4", "mp3", "flac", "m4a")

        val jobs = (0 until 18).map { worker ->
            async(Dispatchers.Default) {
                var processed = 0
                for (payload in corpus) {
                    for (ext in extensions) {
                        HeaderFirstThumbnailPeeker.inspectVideoContainer(payload, ext, Long.MAX_VALUE)
                        HeaderFirstThumbnailPeeker.extractQuickImageThumbnailBytes(payload)
                        HeaderFirstThumbnailPeeker.extractExifApp1Thumbnail(payload)
                        HeaderFirstThumbnailPeeker.extractAudioCoverArt(payload, ext)
                        HeaderFirstThumbnailPeeker.hasCompleteJpegEoi(payload)
                        HeaderFirstThumbnailPeeker.hasCompletePngIend(payload)
                        HeaderFirstThumbnailPeeker.isProgressiveJpegWithCompletedScan(payload)
                        processed++
                    }
                }
                worker to processed
            }
        }

        val results = jobs.awaitAll()
        assertEquals(18, results.size)
        for ((_, count) in results) {
            assertEquals(corpus.size * extensions.size, count)
        }
    }

    // -----------------------------------------------------------------------------------------
    // Minimal binary container builders
    // -----------------------------------------------------------------------------------------

    private fun buildMinimalPng(width: Int, height: Int, includeIend: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        // PNG signature
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        // IHDR chunk (length 13)
        out.writeUInt32BE(13L)
        out.write("IHDR".toByteArray(Charsets.US_ASCII))
        out.writeUInt32BE(width.toLong())
        out.writeUInt32BE(height.toLong())
        out.write(byteArrayOf(8, 2, 0, 0, 0)) // bit depth, color type, compression, filter, interlace
        out.write(ByteArray(4)) // placeholder CRC
        // Fake IDAT payload
        out.writeUInt32BE(8L)
        out.write("IDAT".toByteArray(Charsets.US_ASCII))
        out.write(ByteArray(8) { 0x55 })
        out.write(ByteArray(4)) // placeholder CRC
        if (includeIend) {
            out.write(
                byteArrayOf(
                    0x00, 0x00, 0x00, 0x00,
                    0x49, 0x45, 0x4E, 0x44,
                    0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
                )
            )
        }
        return out.toByteArray()
    }

    private fun buildMinimalBaselineJpeg(width: Int, height: Int, includeEoi: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        // SOI
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        // SOF0 (baseline DCT) length=11 (2+1+2+2+1+3)
        out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte()))
        out.writeUInt16BE(11)
        out.write(8) // precision
        out.writeUInt16BE(height)
        out.writeUInt16BE(width)
        out.write(1) // 1 component
        out.write(byteArrayOf(1, 0x11, 0))
        // SOS length=8
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte()))
        out.writeUInt16BE(8)
        out.write(byteArrayOf(1, 1, 0, 0, 63, 0))
        // Entropy scan data with byte-stuffed 0xFF 0x00 and restart marker 0xFF 0xD0
        out.write(byteArrayOf(0x12, 0xFF.toByte(), 0x00, 0x34, 0xFF.toByte(), 0xD0.toByte(), 0x56))
        if (includeEoi) {
            out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        }
        return out.toByteArray()
    }

    private fun buildMinimalProgressiveJpeg(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        // SOF2 (progressive DCT)
        out.write(byteArrayOf(0xFF.toByte(), 0xC2.toByte()))
        out.writeUInt16BE(11)
        out.write(8)
        out.writeUInt16BE(height)
        out.writeUInt16BE(width)
        out.write(1)
        out.write(byteArrayOf(1, 0x11, 0))
        // First SOS scan
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte()))
        out.writeUInt16BE(8)
        out.write(byteArrayOf(1, 1, 0, 0, 0, 0))
        out.write(byteArrayOf(0x11, 0x22, 0xFF.toByte(), 0x00, 0x33))
        // Next SOS marker indicates first scan completed (even without final EOI)
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x01, 0x3F, 0x00))
        return out.toByteArray()
    }

    private fun wrapBox(type: String, payload: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            writeBox(type, payload)
        }.toByteArray()

    private fun ByteArrayOutputStream.writeBox(type: String, payload: ByteArray) {
        writeUInt32BE(8L + payload.size.toLong())
        write(type.toByteArray(Charsets.US_ASCII))
        write(payload)
    }

    private fun ByteArrayOutputStream.writeUInt16BE(v: Int) {
        write((v ushr 8) and 0xFF)
        write(v and 0xFF)
    }

    private fun ByteArrayOutputStream.writeUInt16LE(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeUInt24BE(v: Int) {
        write((v ushr 16) and 0xFF)
        write((v ushr 8) and 0xFF)
        write(v and 0xFF)
    }

    private fun ByteArrayOutputStream.writeUInt32BE(v: Long) {
        write(((v ushr 24) and 0xFFL).toInt())
        write(((v ushr 16) and 0xFFL).toInt())
        write(((v ushr 8) and 0xFFL).toInt())
        write((v and 0xFFL).toInt())
    }

    private fun ByteArrayOutputStream.writeUInt32LE(v: Long) {
        write((v and 0xFFL).toInt())
        write(((v ushr 8) and 0xFFL).toInt())
        write(((v ushr 16) and 0xFFL).toInt())
        write(((v ushr 24) and 0xFFL).toInt())
    }

    private fun ByteArrayOutputStream.writeSynchsafe32(v: Int) {
        write((v ushr 21) and 0x7F)
        write((v ushr 14) and 0x7F)
        write((v ushr 7) and 0x7F)
        write(v and 0x7F)
    }
}
