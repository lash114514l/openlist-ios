package com.openlist.android.core.util

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

object Formatters {
    private val displayDateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA)

    private val shortDateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd", Locale.CHINA)

    private val spaceDateTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val byteUnits = arrayOf("B", "KB", "MB", "GB", "TB", "PB")

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        var value = bytes.toDouble()
        var unitIndex = 0
        while (value >= 1024.0 && unitIndex < byteUnits.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        val pattern = when {
            value >= 100.0 -> "%.0f %s"
            value >= 10.0 -> "%.1f %s"
            else -> "%.2f %s"
        }
        return String.format(Locale.US, pattern, value, byteUnits[unitIndex])
    }

    fun formatDuration(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0.0 || seconds >= Int.MAX_VALUE.toDouble()) {
            return "00:00"
        }
        val total = floor(seconds).toInt()
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, secs)
        }
    }

    fun formatSpeed(bytesPerSec: Double): String {
        if (!bytesPerSec.isFinite() || bytesPerSec <= 0.0) return "0 B/s"
        return "${formatBytes(bytesPerSec.toLong())}/s"
    }

    fun formatEta(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0.0 || seconds >= 365.0 * 86_400.0) return "--"
        val total = ceil(seconds).toLong()
        return when {
            total < 60L -> "${total}s"
            total < 3600L -> {
                val m = total / 60L
                val s = total % 60L
                if (s == 0L) "${m}m" else "${m}m ${s}s"
            }
            else -> {
                val h = total / 3600L
                val m = (total % 3600L) / 60L
                if (m == 0L) "${h}h" else "${h}h ${m}m"
            }
        }
    }

    fun formatDate(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        return Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(displayDateFormatter)
    }

    fun formatShortDate(epochMs: Long): String {
        if (epochMs <= 0L) return ""
        return Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(shortDateFormatter)
    }

    fun formatRelativeDate(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        val diffMs = System.currentTimeMillis() - epochMs
        return when {
            diffMs in 0L until 60_000L -> "刚刚"
            diffMs in 60_000L until 3_600_000L -> "${diffMs / 60_000L} 分钟前"
            diffMs in 3_600_000L until 86_400_000L -> "${diffMs / 3_600_000L} 小时前"
            diffMs in 86_400_000L until 7L * 86_400_000L -> "${diffMs / 86_400_000L} 天前"
            else -> formatDate(epochMs)
        }
    }

    fun formatIsoTimestamp(epochMs: Long): String {
        if (epochMs <= 0L) return ""
        return Instant.ofEpochMilli(epochMs).toString()
    }

    fun parseOpenListDateMs(raw: String): Long {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0L
        val isoCandidate = if (trimmed.length >= 19 && trimmed[10] == ' ') {
            trimmed.replaceRange(10, 11, "T")
        } else {
            trimmed
        }

        // Handles standard RFC3339 as well as Go nanosecond timestamps (e.g. .123456789+08:00 or Z).
        try {
            val odt = OffsetDateTime.parse(isoCandidate, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
            if (odt.year <= 1) return 0L
            return odt.toInstant().toEpochMilli().coerceAtLeast(0L)
        } catch (_: Exception) {
            // Try next format
        }

        try {
            val instant = Instant.parse(isoCandidate)
            val epochMs = instant.toEpochMilli()
            return if (epochMs <= 0L) 0L else epochMs
        } catch (_: Exception) {
            // Try next format
        }

        try {
            val ldt = LocalDateTime.parse(isoCandidate, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            if (ldt.year <= 1) return 0L
            return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli().coerceAtLeast(0L)
        } catch (_: Exception) {
            // Try next format
        }

        try {
            val ldt = LocalDateTime.parse(trimmed, spaceDateTimeFormatter)
            if (ldt.year <= 1) return 0L
            return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli().coerceAtLeast(0L)
        } catch (_: Exception) {
            // Unparseable timestamp
        }

        return 0L
    }
}
