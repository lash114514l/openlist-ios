package com.openlist.android.player.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

data class ParsedMpvTracks(
    val audioTracks: List<MediaTrackInfo> = emptyList(),
    val subtitleTracks: List<MediaTrackInfo> = emptyList(),
    val activeAudioTrackId: String? = null,
    val activeSubtitleTrackId: String? = null,
)

object MpvTrackListParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(
        trackListJson: String?,
        currentAid: String? = null,
        currentSid: String? = null,
    ): ParsedMpvTracks {
        if (trackListJson.isNullOrBlank()) return ParsedMpvTracks()
        val root = runCatching { json.parseToJsonElement(trackListJson) }.getOrNull()
            ?: return ParsedMpvTracks()
        val array = root as? JsonArray ?: return ParsedMpvTracks()

        val normalizedAid = normalizeTrackOverride(currentAid)
        val normalizedSid = normalizeTrackOverride(currentSid)
        val aidDisabled = isDisabledSelection(currentAid)
        val sidDisabled = isDisabledSelection(currentSid)

        val audioTracks = mutableListOf<MediaTrackInfo>()
        val subtitleTracks = mutableListOf<MediaTrackInfo>()

        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val type = obj.stringField("type")?.lowercase(Locale.ROOT) ?: continue
            val kind = when (type) {
                "audio" -> MediaTrackKind.AUDIO
                "sub" -> MediaTrackKind.SUBTITLE
                else -> continue
            }

            val id = obj.idField("id") ?: continue
            val title = obj.stringField("title")
            val language = obj.stringField("lang")
            val codec = obj.stringField("codec")
            val channels = obj.stringField("demux-channels")
            val externalFilename = obj.stringField("external-filename")
            val isExternal = obj.boolField("external")
            val isForced = obj.boolField("forced")
            val isDefault = obj.boolField("default")
            val jsonSelected = obj.boolField("selected")

            val isSelected = when (kind) {
                MediaTrackKind.AUDIO -> when {
                    aidDisabled -> false
                    normalizedAid != null -> id == normalizedAid
                    else -> jsonSelected
                }
                MediaTrackKind.SUBTITLE -> when {
                    sidDisabled -> false
                    normalizedSid != null -> id == normalizedSid
                    else -> jsonSelected
                }
            }

            val label = buildTrackLabel(
                kind = kind,
                id = id,
                title = title,
                language = language,
                codec = codec,
                channels = channels,
                externalFilename = externalFilename,
                isExternal = isExternal,
                isForced = isForced,
            )

            val track = MediaTrackInfo(
                id = id,
                kind = kind,
                label = label,
                language = language,
                codec = codec,
                isSelected = isSelected,
                isExternal = isExternal,
                isForced = isForced,
                isDefault = isDefault,
            )
            when (kind) {
                MediaTrackKind.AUDIO -> audioTracks.add(track)
                MediaTrackKind.SUBTITLE -> subtitleTracks.add(track)
            }
        }

        val activeAudioId = if (aidDisabled) {
            null
        } else {
            audioTracks.firstOrNull { it.isSelected }?.id
        }
        val activeSubtitleId = if (sidDisabled) {
            null
        } else {
            subtitleTracks.firstOrNull { it.isSelected }?.id
        }

        return ParsedMpvTracks(
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            activeAudioTrackId = activeAudioId,
            activeSubtitleTrackId = activeSubtitleId,
        )
    }

    private fun buildTrackLabel(
        kind: MediaTrackKind,
        id: String,
        title: String?,
        language: String?,
        codec: String?,
        channels: String?,
        externalFilename: String?,
        isExternal: Boolean,
        isForced: Boolean,
    ): String {
        val primaryName = title
            ?: externalFilename?.let { extractSafeBasename(it) }?.takeIf { it.isNotEmpty() }

        val langTag = language?.uppercase(Locale.ROOT)
        val codecTag = formatCodecTag(codec)
        val channelTag = if (kind == MediaTrackKind.AUDIO) channels else null

        val metaParts = mutableListOf<String>()
        if (langTag != null && (primaryName == null || !primaryName.contains(langTag, ignoreCase = true))) {
            metaParts.add(langTag)
        }
        if (codecTag != null && (primaryName == null || !primaryName.contains(codecTag, ignoreCase = true))) {
            metaParts.add(codecTag)
        }
        if (channelTag != null && (primaryName == null || !primaryName.contains(channelTag, ignoreCase = true))) {
            metaParts.add(channelTag)
        }
        if (isForced) {
            metaParts.add("Forced")
        }
        if (isExternal) {
            metaParts.add("External")
        }

        if (primaryName != null) {
            return if (metaParts.isEmpty()) {
                primaryName
            } else {
                "$primaryName (${metaParts.joinToString(" · ")})"
            }
        }
        if (metaParts.isNotEmpty()) {
            return metaParts.joinToString(" · ")
        }
        val fallbackPrefix = if (kind == MediaTrackKind.AUDIO) "Audio" else "Subtitle"
        return "$fallbackPrefix #$id"
    }

    private fun extractSafeBasename(rawPathOrUrl: String): String {
        val withoutQuery = rawPathOrUrl.substringBefore('?').substringBefore('#').trim().trimEnd('/', '\\')
        val slashIndex = maxOf(withoutQuery.lastIndexOf('/'), withoutQuery.lastIndexOf('\\'))
        return if (slashIndex >= 0 && slashIndex < withoutQuery.lastIndex) {
            withoutQuery.substring(slashIndex + 1)
        } else {
            withoutQuery
        }
    }

    private fun formatCodecTag(codec: String?): String? {
        val raw = codec?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        return when (raw) {
            "hdmv_pgs_subtitle", "pgssub" -> "PGS"
            "subrip", "srt" -> "SRT"
            "webvtt", "vtt" -> "VTT"
            "mov_text" -> "TX3G"
            "dvd_subtitle", "dvdsub" -> "VobSub"
            "dvb_subtitle", "dvbsub" -> "DVB"
            else -> raw.uppercase(Locale.ROOT)
        }
    }

    private fun normalizeTrackOverride(value: String?): String? {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower == "auto" || lower == "no" || lower == "false" || lower == "null") return null
        return trimmed
    }

    private fun isDisabledSelection(value: String?): Boolean {
        val lower = value?.trim()?.lowercase(Locale.ROOT) ?: return false
        return lower == "no" || lower == "false"
    }

    private fun JsonObject.stringField(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.idField(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        val raw = primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower == "no" || lower == "false" || lower == "null") return null
        return raw
    }

    private fun JsonObject.boolField(key: String): Boolean {
        val element: JsonElement = this[key] ?: return false
        val primitive = element as? JsonPrimitive ?: return false
        primitive.booleanOrNull?.let { return it }
        val text = primitive.contentOrNull?.trim()?.lowercase(Locale.ROOT) ?: return false
        return text == "yes" || text == "true" || text == "1"
    }
}

data class ClassifiedMpvLogError(
    val kind: EngineErrorKind,
    val httpStatusCode: Int? = null,
    val redactedMessage: String,
)

object MpvLogErrorClassifier {
    private val loopbackUrlRegex = Regex(
        pattern = """(?i)\bhttps?://(?:127\.0\.0\.1|localhost|\[::1\])(?::\d+)?(?:[/?#][^\s"'<>)\]]*)?""",
    )
    private val generalUrlRegex = Regex(
        pattern = """(?i)\b([a-z][a-z0-9+.-]*://)([^\s"'<>)\]]+)""",
    )
    private val basicAuthRegex = Regex(
        pattern = """^([^/?#:@]+:)[^/?#@]+@""",
    )
    private val rawSensitiveParamRegex = Regex(
        pattern = """(?i)([?&](?:sign|token|pass|password|secret|sig|signature|authorization|access_token|x-amz-signature|x-amz-security-token|x-amz-credential|x-oss-signature|x-cos-signature|apikey|api_key|auth_key)=)[^\s&"'<>)\]]+""",
    )
    private val authHeaderRegex = Regex(
        pattern = """(?i)\b(authorization\s*:\s*)[^\r\n]+""",
    )

    private val authExpiredStatusRegex = Regex(
        pattern = """(?i)(?:http\s+error|server\s+returned|status(?:\s+code)?[:=\s]+)\s*(401|403|410)\b|\b(401)\s+unauthorized\b|\b(403)\s+forbidden\b|\b(410)\s+gone\b""",
    )
    private val otherHttpErrorRegex = Regex(
        pattern = """(?i)(?:http\s+error|server\s+returned)\s*([45]\d\d)\b""",
    )
    private val decoderOrFormatPatterns = listOf(
        "failed to recognize file format",
        "invalid data found when processing input",
        "moov atom not found",
        "unsupported codec",
        "could not find codec",
        "could not open codec",
        "no video or audio streams selected",
        "failed to initialize a decoder",
        "mediacodec",
        "hwdec failed",
        "format not supported",
        "error decoding",
        "invalid nal unit",
        "matroska",
        "ebml",
    )
    private val networkIoPatterns = listOf(
        "connection refused",
        "connection reset",
        "connection timed out",
        "timed out",
        "timeout",
        "broken pipe",
        "network is unreachable",
        "no route to host",
        "name or service not known",
        "failed to resolve hostname",
        "handshake failed",
        "mbedtls",
        "tls",
        "ssl",
        "i/o error",
        "input/output error",
        "error reading from",
        "failed to open",
        "server returned",
    )

    fun redactSensitiveUrls(line: String): String {
        if (line.isEmpty()) return line
        var sanitized = loopbackUrlRegex.replace(line, "http://127.0.0.1/<redacted>")
        sanitized = generalUrlRegex.replace(sanitized) { match ->
            val scheme = match.groupValues[1]
            val rest = match.groupValues[2]
            if (rest.startsWith("127.0.0.1/<redacted>", ignoreCase = true)) {
                return@replace match.value
            }
            val withoutFragment = rest.substringBefore('#')
            val hasQuery = withoutFragment.contains('?')
            val beforeQuery = withoutFragment.substringBefore('?')
            val safeBeforeQuery = basicAuthRegex.replace(beforeQuery, "$1***@")
            if (hasQuery) {
                "$scheme$safeBeforeQuery?<redacted>"
            } else {
                "$scheme$safeBeforeQuery"
            }
        }
        sanitized = rawSensitiveParamRegex.replace(sanitized, "$1<redacted>")
        sanitized = authHeaderRegex.replace(sanitized, "$1<redacted>")
        return sanitized
    }

    fun classify(rawLine: String): ClassifiedMpvLogError? {
        val redacted = redactSensitiveUrls(rawLine.trim())
        if (redacted.isEmpty()) return null

        authExpiredStatusRegex.find(redacted)?.let { match ->
            val code = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.toIntOrNull()
            return ClassifiedMpvLogError(
                kind = EngineErrorKind.NETWORK_AUTH_EXPIRED,
                httpStatusCode = code,
                redactedMessage = redacted,
            )
        }

        otherHttpErrorRegex.find(redacted)?.let { match ->
            val code = match.groupValues.getOrNull(1)?.toIntOrNull()
            return ClassifiedMpvLogError(
                kind = EngineErrorKind.NETWORK_IO,
                httpStatusCode = code,
                redactedMessage = redacted,
            )
        }

        val lower = redacted.lowercase(Locale.ROOT)
        if (decoderOrFormatPatterns.any { lower.contains(it) }) {
            return ClassifiedMpvLogError(
                kind = EngineErrorKind.DECODER_OR_FORMAT,
                httpStatusCode = null,
                redactedMessage = redacted,
            )
        }

        if (networkIoPatterns.any { lower.contains(it) }) {
            return ClassifiedMpvLogError(
                kind = EngineErrorKind.NETWORK_IO,
                httpStatusCode = null,
                redactedMessage = redacted,
            )
        }

        return null
    }
}

data class EngineCreationResult(
    val engine: VideoPlaybackEngine,
    val actualType: PlayerEngineType,
    val fallbackReason: String?,
)

object PlaybackEngineFactory {
    fun isMpvAvailable(): Boolean = MpvEngineFactory.isCompiledIn()

    fun create(
        requestedType: PlayerEngineType,
        createMpv: () -> VideoPlaybackEngine?,
        createMedia3: () -> VideoPlaybackEngine,
    ): EngineCreationResult {
        if (requestedType != PlayerEngineType.MPV) {
            return EngineCreationResult(
                engine = createMedia3(),
                actualType = PlayerEngineType.MEDIA3,
                fallbackReason = null,
            )
        }

        var mpvFailureReason: String? = null
        val mpvEngine = try {
            createMpv()
        } catch (t: Throwable) {
            mpvFailureReason = "libmpv initialization failed (${t::class.java.simpleName}: ${t.message ?: "unknown error"}); fell back to Media3"
            null
        }

        if (mpvEngine != null) {
            return EngineCreationResult(
                engine = mpvEngine,
                actualType = PlayerEngineType.MPV,
                fallbackReason = null,
            )
        }

        val reason = mpvFailureReason ?: "libmpv engine unavailable; fell back to Media3"
        return EngineCreationResult(
            engine = createMedia3(),
            actualType = PlayerEngineType.MEDIA3,
            fallbackReason = reason,
        )
    }
}
