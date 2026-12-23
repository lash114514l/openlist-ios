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
        return try {
            val exif = ExifInterface(ByteArrayInputStream(bytes))
            extractInfo(exif)
        } catch (_: Throwable) {
            ImageExifInfo()
        }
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
}
