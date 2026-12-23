package com.openlist.android.core.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: LogLevel,
    val category: String,
    val message: String,
) {
    val formattedLine: String
        get() = "[${AppLogger.formatTimestamp(timestampMs)}] [${level.name}] [$category] $message"
}

object AppLogger {
    const val maxEntries: Int = 1000

    private val lock = Any()
    private val nextId = AtomicLong(0L)
    private val ringBuffer = ArrayDeque<LogEntry>(maxEntries)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    private val timestampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

    private val sensitiveQueryKeys: Set<String> = setOf(
        "sign", "pass", "password", "archive_pass", "otp_code", "token", "authorization",
        "access_token", "x-amz-signature", "x-amz-security-token", "x-amz-credential",
        "x-oss-signature", "x-cos-signature", "sig", "signature", "apikey", "api_key",
        "auth_key", "secret", "pwd",
    )

    private val basicAuthPasswordRegex = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://[^/?#:@]+:)[^/?#@]+@")

    fun formatTimestamp(timestampMs: Long): String =
        Instant.ofEpochMilli(timestampMs)
            .atZone(ZoneId.systemDefault())
            .format(timestampFormatter)

    /**
     * Strips sensitive credentials (HTTP basic password and sensitive query secrets)
     * before logging URLs.
     */
    fun safeUrlString(rawUrl: String): String {
        val uri = try {
            URI(rawUrl)
        } catch (_: Exception) {
            val withoutQueryOrFragment = rawUrl.substringBefore('?').substringBefore('#')
            return basicAuthPasswordRegex.replace(withoutQueryOrFragment, "$1***@")
        }
        val scheme = uri.scheme?.let { "$it://" }.orEmpty()
        val userInfo = uri.rawUserInfo?.let { ui ->
            val colon = ui.indexOf(':')
            if (colon >= 0) "${ui.substring(0, colon)}:***" else ui
        }
        val host = uri.host.orEmpty()
        val port = if (uri.port != -1) ":${uri.port}" else ""
        val authority = if (host.isNotEmpty()) {
            (if (userInfo != null) "$userInfo@" else "") + host + port
        } else {
            uri.rawAuthority.orEmpty()
        }
        val path = uri.rawPath.orEmpty()
        val rawQuery = uri.rawQuery
        val sanitizedQuery = if (!rawQuery.isNullOrEmpty()) {
            "?" + rawQuery.split('&').joinToString("&") { part ->
                val eq = part.indexOf('=')
                if (eq < 0) {
                    part
                } else {
                    val key = part.substring(0, eq)
                    if (key.lowercase(Locale.ROOT) in sensitiveQueryKeys) {
                        "$key=***"
                    } else {
                        part
                    }
                }
            }
        } else {
            ""
        }
        val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
        return "$scheme$authority$path$sanitizedQuery$fragment"
    }

    fun d(category: String, message: String) {
        record(LogLevel.DEBUG, category, message)
    }

    fun i(category: String, message: String) {
        record(LogLevel.INFO, category, message)
    }

    fun w(category: String, message: String) {
        record(LogLevel.WARN, category, message)
    }

    fun e(category: String, message: String) {
        record(LogLevel.ERROR, category, message)
    }

    fun snapshot(): List<LogEntry> = synchronized(lock) {
        ringBuffer.toList()
    }

    fun clear() {
        synchronized(lock) {
            ringBuffer.clear()
            _entries.value = emptyList()
        }
    }

    fun exportText(
        filterLevel: LogLevel? = null,
        filterCategory: String? = null,
        query: String? = null,
    ): String {
        val list = snapshot()
        val normalizedCategory = filterCategory?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        val filtered = list.filter { entry ->
            (filterLevel == null || entry.level == filterLevel) &&
                (normalizedCategory == null || entry.category.equals(normalizedCategory, ignoreCase = true)) &&
                (normalizedQuery == null ||
                    entry.message.contains(normalizedQuery, ignoreCase = true) ||
                    entry.category.contains(normalizedQuery, ignoreCase = true))
        }
        val header = "OpenList Android Logs (${filtered.size} entries)"
        if (filtered.isEmpty()) return header
        return header + "\n" + filtered.joinToString("\n") { it.formattedLine }
    }

    private fun record(level: LogLevel, category: String, message: String) {
        val entry = LogEntry(
            id = nextId.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            level = level,
            category = category,
            message = message,
        )
        synchronized(lock) {
            if (ringBuffer.size >= maxEntries) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(entry)
            _entries.value = ringBuffer.toList()
        }
    }
}
