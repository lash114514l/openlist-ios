package com.openlist.android.core.util

import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

data class ImageExifInfo(
    val width: Int? = null,
    val height: Int? = null,
    val camera: String? = null,
    val lens: String? = null,
    val aperture: String? = null,
    val shutter: String? = null,
    val iso: String? = null,
    val focalLength: String? = null,
    val dateTime: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
) {
    val hasCameraDetails: Boolean
        get() = camera != null ||
            lens != null ||
            aperture != null ||
            shutter != null ||
            iso != null ||
            focalLength != null

    val hasCoordinates: Boolean
        get() = latitude != null && longitude != null
}

object ImageMetadataParser {
    fun parseFromBytes(bytes: ByteArray): ImageExifInfo {
        if (bytes.isEmpty()) return ImageExifInfo()
        val exifInfo = try {
            val exif = ExifInterface(ByteArrayInputStream(bytes))
            extractInfo(exif)
        } catch (_: Throwable) {
            ImageExifInfo()
        }
        if (exifInfo.width != null && exifInfo.height != null) {
            return exifInfo
        }
        val dims = parseContainerDimensions(bytes) ?: return exifInfo
        return exifInfo.copy(
            width = exifInfo.width ?: dims.first,
            height = exifInfo.height ?: dims.second,
        )
    }

    private fun extractInfo(exif: ExifInterface): ImageExifInfo {
        val width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0).takeIf { it > 0 }
            ?: exif.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0).takeIf { it > 0 }
        val height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0).takeIf { it > 0 }
            ?: exif.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0).takeIf { it > 0 }

        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()?.takeIf { it.isNotEmpty() }
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.takeIf { it.isNotEmpty() }
        val camera = when {
            model != null && make != null &&
                !model.lowercase(Locale.ROOT).startsWith(make.lowercase(Locale.ROOT)) -> "$make $model"
            model != null -> model
            make != null -> make
            else -> null
        }

        val lens = exif.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()?.takeIf { it.isNotEmpty() }

        val fNumber = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, Double.NaN)
        val aperture = if (fNumber.isFinite() && fNumber > 0.0) {
            String.format(Locale.US, "ƒ/%.1f", fNumber)
        } else {
            null
        }

        val exposure = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, Double.NaN)
        val shutter = formatShutter(exposure)

        val isoRaw = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.trim()
            ?: exif.getAttribute(ExifInterface.TAG_RECOMMENDED_EXPOSURE_INDEX)?.trim()
            ?: exif.getAttribute(ExifInterface.TAG_STANDARD_OUTPUT_SENSITIVITY)?.trim()
        val iso = parseIso(isoRaw)

        val focalRaw = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, Double.NaN)
        val focalLength = if (focalRaw.isFinite() && focalRaw > 0.0) {
            String.format(Locale.US, "%.0f mm", focalRaw)
        } else {
            null
        }

        val dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.trim()?.takeIf { it.isNotEmpty() }
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)?.trim()?.takeIf { it.isNotEmpty() }

        val validLatLong = exif.latLong?.takeIf { coords ->
            coords.size == 2 &&
                coords[0].isFinite() &&
                coords[1].isFinite() &&
                abs(coords[0]) <= 90.0 &&
                abs(coords[1]) <= 180.0 &&
                (coords[0] != 0.0 || coords[1] != 0.0)
        }

        return ImageExifInfo(
            width = width,
            height = height,
            camera = camera,
            lens = lens,
            aperture = aperture,
            shutter = shutter,
            iso = iso,
            focalLength = focalLength,
            dateTime = dateTime,
            latitude = validLatLong?.get(0),
            longitude = validLatLong?.get(1),
        )
    }

    private fun formatShutter(exposureSeconds: Double): String? {
        if (!exposureSeconds.isFinite() || exposureSeconds <= 0.0) return null
        if (exposureSeconds >= 1.0) {
            return String.format(Locale.US, "%.1fs", exposureSeconds)
        }
        val reciprocal = 1.0 / exposureSeconds
        if (!reciprocal.isFinite() || reciprocal < 1.0 || reciprocal >= Long.MAX_VALUE.toDouble()) {
            return null
        }
        val denom = reciprocal.roundToLong().coerceAtLeast(1L)
        return "1/${denom}s"
    }

    private fun parseIso(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val firstToken = raw.split(',', ' ', ';').firstOrNull { it.isNotBlank() } ?: return null
        val parsed = firstToken.toIntOrNull()
        return if (parsed != null && parsed > 0) "ISO $parsed" else null
    }

    private fun parseContainerDimensions(bytes: ByteArray): Pair<Int, Int>? {
        // PNG signature + IHDR
        if (bytes.size >= 24 &&
            u8(bytes, 0) == 0x89 && u8(bytes, 1) == 0x50 && u8(bytes, 2) == 0x4E && u8(bytes, 3) == 0x47
        ) {
            val w = u32Be(bytes, 16)
            val h = u32Be(bytes, 20)
            if (w > 0 && h > 0) return w to h
        }
        // GIF87a / GIF89a
        if (bytes.size >= 10 &&
            u8(bytes, 0) == 'G'.code && u8(bytes, 1) == 'I'.code && u8(bytes, 2) == 'F'.code
        ) {
            val w = u16Le(bytes, 6)
            val h = u16Le(bytes, 8)
            if (w > 0 && h > 0) return w to h
        }
        // WebP (RIFF....WEBP)
        if (bytes.size >= 30 &&
            u8(bytes, 0) == 'R'.code && u8(bytes, 1) == 'I'.code && u8(bytes, 2) == 'F'.code && u8(bytes, 3) == 'F'.code &&
            u8(bytes, 8) == 'W'.code && u8(bytes, 9) == 'E'.code && u8(bytes, 10) == 'B'.code && u8(bytes, 11) == 'P'.code
        ) {
            val c0 = u8(bytes, 12)
            val c1 = u8(bytes, 13)
            val c2 = u8(bytes, 14)
            val c3 = u8(bytes, 15)
            // VP8X extended header
            if (c0 == 'V'.code && c1 == 'P'.code && c2 == '8'.code && c3 == 'X'.code) {
                val w = (u8(bytes, 24) or (u8(bytes, 25) shl 8) or (u8(bytes, 26) shl 16)) + 1
                val h = (u8(bytes, 27) or (u8(bytes, 28) shl 8) or (u8(bytes, 29) shl 16)) + 1
                if (w > 0 && h > 0) return w to h
            }
            // VP8L lossless header
            if (c0 == 'V'.code && c1 == 'P'.code && c2 == '8'.code && c3 == 'L'.code && bytes.size >= 25 && u8(bytes, 20) == 0x2F) {
                val bits = u8(bytes, 21) or (u8(bytes, 22) shl 8) or (u8(bytes, 23) shl 16) or (u8(bytes, 24) shl 24)
                val w = (bits and 0x3FFF) + 1
                val h = ((bits ushr 14) and 0x3FFF) + 1
                if (w > 0 && h > 0) return w to h
            }
            // VP8 lossy keyframe header
            if (c0 == 'V'.code && c1 == 'P'.code && c2 == '8'.code && c3 == ' '.code &&
                u8(bytes, 23) == 0x9D && u8(bytes, 24) == 0x01 && u8(bytes, 25) == 0x2A
            ) {
                val w = u16Le(bytes, 26) and 0x3FFF
                val h = u16Le(bytes, 28) and 0x3FFF
                if (w > 0 && h > 0) return w to h
            }
        }
        // JPEG SOF marker scan
        if (bytes.size >= 4 && u8(bytes, 0) == 0xFF && u8(bytes, 1) == 0xD8) {
            var pos = 2
            while (pos + 4 <= bytes.size) {
                while (pos < bytes.size && u8(bytes, pos) != 0xFF) pos++
                while (pos < bytes.size && u8(bytes, pos) == 0xFF) pos++
                if (pos >= bytes.size) break
                val marker = u8(bytes, pos++)
                if (marker == 0xD9 || marker == 0xDA) break
                if (marker == 0x01 || marker in 0xD0..0xD8) continue
                if (pos + 2 > bytes.size) break
                val segLen = u16Be(bytes, pos)
                if (segLen < 2 || pos + segLen > bytes.size) break
                val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                if (isSof && segLen >= 7) {
                    val h = u16Be(bytes, pos + 3)
                    val w = u16Be(bytes, pos + 5)
                    if (w > 0 && h > 0) return w to h
                    break
                }
                pos += segLen
            }
        }
        return null
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16Be(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun u16Le(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun u32Be(b: ByteArray, i: Int): Int =
        (u8(b, i) shl 24) or (u8(b, i + 1) shl 16) or (u8(b, i + 2) shl 8) or u8(b, i + 3)
}
