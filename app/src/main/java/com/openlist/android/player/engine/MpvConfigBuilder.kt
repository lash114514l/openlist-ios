package com.openlist.android.player.engine

import java.util.Locale

data class MpvLaunchOptions(
    val isCrypt: Boolean,
    val isConstrainedMode: Boolean,
    val hardwareDecoding: Boolean = true,
    val useGpuNext: Boolean = false,
    val userAgent: String = DEFAULT_USER_AGENT,
    val sameOriginHeaders: Map<String, String> = emptyMap(),
    val startPositionSeconds: Double = 0.0,
    val subtitleFontScale: Double = 1.0,
) {
    companion object {
        const val DEFAULT_USER_AGENT: String = "OpenList-Android/1.9.8"
    }
}

data class MpvCacheBudget(
    val demuxerMaxBytes: String,
    val demuxerMaxBackBytes: String,
    val demuxerReadaheadSecs: String,
)

object MpvConfigBuilder {
    const val DEFAULT_USER_AGENT: String = MpvLaunchOptions.DEFAULT_USER_AGENT
    private const val STREAM_LAVF_OPTIONS: String =
        "reconnect=1,reconnect_streamed=0,reconnect_delay_max=3"
    private const val FORBIDDEN_AUTH_SCHEME: String = "bearer"

    fun cacheBudgetFor(isCrypt: Boolean, isConstrainedMode: Boolean): MpvCacheBudget =
        when {
            isCrypt && isConstrainedMode -> MpvCacheBudget(
                demuxerMaxBytes = "12MiB",
                demuxerMaxBackBytes = "4MiB",
                demuxerReadaheadSecs = "6",
            )
            isCrypt -> MpvCacheBudget(
                demuxerMaxBytes = "32MiB",
                demuxerMaxBackBytes = "8MiB",
                demuxerReadaheadSecs = "15",
            )
            isConstrainedMode -> MpvCacheBudget(
                demuxerMaxBytes = "24MiB",
                demuxerMaxBackBytes = "8MiB",
                demuxerReadaheadSecs = "10",
            )
            else -> MpvCacheBudget(
                demuxerMaxBytes = "64MiB",
                demuxerMaxBackBytes = "16MiB",
                demuxerReadaheadSecs = "30",
            )
        }

    fun buildPreInitOptions(options: MpvLaunchOptions): List<Pair<String, String>> {
        val budget = cacheBudgetFor(
            isCrypt = options.isCrypt,
            isConstrainedMode = options.isConstrainedMode,
        )
        val sanitizedUserAgent = sanitizeHeaderValue(options.userAgent)
            .ifEmpty { DEFAULT_USER_AGENT }
        val sanitizedSubScale = formatSubtitleScale(options.subtitleFontScale)

        val result = ArrayList<Pair<String, String>>(26)
        result.add("cache" to "yes")
        result.add("cache-on-disk" to "no")
        result.add("demuxer-max-bytes" to budget.demuxerMaxBytes)
        result.add("demuxer-max-back-bytes" to budget.demuxerMaxBackBytes)
        result.add("demuxer-readahead-secs" to budget.demuxerReadaheadSecs)
        result.add("force-seekable" to "yes")
        result.add("network-timeout" to "30")
        result.add("stream-lavf-o" to STREAM_LAVF_OPTIONS)
        result.add("vo" to if (options.useGpuNext) "gpu-next" else "gpu")
        result.add("gpu-context" to "android")
        result.add("gpu-api" to "opengl")
        result.add("opengl-es" to "yes")
        result.add("hwdec" to if (options.hardwareDecoding) "mediacodec" else "no")
        result.add("hwdec-codecs" to "all")
        result.add("ao" to "aaudio,audiotrack,opensles")
        result.add("keep-open" to "yes")
        result.add("osc" to "no")
        result.add("input-default-bindings" to "no")
        result.add("input-vo-keyboard" to "no")
        result.add("sub-auto" to "no")
        result.add("embeddedfonts" to "yes")
        result.add("sub-scale" to sanitizedSubScale)
        result.add("user-agent" to sanitizedUserAgent)

        if (options.isCrypt) {
            result.add("http-proxy" to "")
        } else {
            for (headerEntry in buildHttpHeaderFieldEntries(options.sameOriginHeaders)) {
                result.add("http-header-fields-append" to headerEntry)
            }
        }

        if (options.startPositionSeconds.isFinite() && options.startPositionSeconds > 0.0) {
            result.add("start" to "+%.3f".format(Locale.US, options.startPositionSeconds))
        }

        return result
    }

    fun buildRuntimeCacheProperties(
        isCrypt: Boolean,
        isConstrainedMode: Boolean,
    ): Map<String, String> {
        val budget = cacheBudgetFor(
            isCrypt = isCrypt,
            isConstrainedMode = isConstrainedMode,
        )
        return linkedMapOf(
            "demuxer-max-bytes" to budget.demuxerMaxBytes,
            "demuxer-max-back-bytes" to budget.demuxerMaxBackBytes,
            "demuxer-readahead-secs" to budget.demuxerReadaheadSecs,
        )
    }

    fun aspectModeProperties(mode: VideoAspectMode): Map<String, String> =
        when (mode) {
            VideoAspectMode.FIT -> mapOf("panscan" to "0.0")
            VideoAspectMode.FILL -> mapOf("panscan" to "1.0")
        }

    private fun formatSubtitleScale(scale: Double): String {
        val safe = if (scale.isFinite()) scale.coerceIn(0.7, 2.5) else 1.0
        return "%.2f".format(Locale.US, safe)
    }

    private fun buildHttpHeaderFieldEntries(headers: Map<String, String>): List<String> {
        if (headers.isEmpty()) return emptyList()
        val entries = ArrayList<String>(headers.size)
        for ((rawName, rawValue) in headers) {
            val name = sanitizeHeaderName(rawName)
            if (name.isEmpty()) continue
            if (name.equals("User-Agent", ignoreCase = true)) continue
            val isAuthorization = name.equals("Authorization", ignoreCase = true)
            if (isAuthorization && hasForbiddenBearerPrefix(rawValue)) continue
            val value = sanitizeHeaderValue(rawValue)
            if (value.isEmpty()) continue
            if (isAuthorization && hasForbiddenBearerPrefix(value)) continue
            entries.add("$name: $value")
        }
        return entries
    }

    private fun sanitizeHeaderName(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch == '\r' || ch == '\n' || ch == ':' || ch == ',' || ch.code < 0x21 || ch.code >= 0x7F) {
                continue
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun sanitizeHeaderValue(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch == '\r' || ch == '\n' || ch.code < 0x20 || ch.code == 0x7F) {
                continue
            }
            sb.append(ch)
        }
        return sb.toString().trim()
    }

    private fun hasForbiddenBearerPrefix(candidate: String): Boolean {
        val trimmed = candidate.trim()
        val prefixLen = FORBIDDEN_AUTH_SCHEME.length
        if (trimmed.length < prefixLen) return false
        if (!trimmed.regionMatches(
                thisOffset = 0,
                other = FORBIDDEN_AUTH_SCHEME,
                otherOffset = 0,
                length = prefixLen,
                ignoreCase = true,
            )
        ) {
            return false
        }
        return trimmed.length == prefixLen || trimmed[prefixLen].isWhitespace()
    }
}
