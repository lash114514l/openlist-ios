package com.openlist.android.player.engine

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

enum class PlayerEngineType(
    val id: String,
    val displayName: String,
    val description: String,
) {
    MEDIA3(
        id = "media3",
        displayName = "Media3 (默认)",
        description = "原生硬件解码快路径，功耗更低且保留设备认证杜比视界",
    ),
    MPV(
        id = "mpv",
        displayName = "libmpv (增强)",
        description = "支持 ASS/SSA 特效字幕、PGS 位图字幕与 AC-3/DTS/TrueHD 全格式音频",
    );

    companion object {
        fun fromId(id: String?): PlayerEngineType =
            entries.firstOrNull { it.id == id } ?: MEDIA3
    }
}

enum class VideoAspectMode(val label: String) {
    FIT("适应"),
    FILL("填充");

    fun toggled(): VideoAspectMode = if (this == FIT) FILL else FIT
}

enum class SubtitleRenderOwner {
    COMPOSE_OVERLAY,
    ENGINE_RENDERED,
}

enum class MediaTrackKind {
    AUDIO,
    SUBTITLE,
}

data class MediaTrackInfo(
    val id: String,
    val kind: MediaTrackKind,
    val label: String,
    val language: String? = null,
    val codec: String? = null,
    val isSelected: Boolean = false,
    val isExternal: Boolean = false,
    val isForced: Boolean = false,
    val isDefault: Boolean = false,
)

data class EngineCapabilities(
    val supportsEmbeddedAudioTracks: Boolean,
    val supportsEmbeddedSubtitles: Boolean,
    val supportsAssEffects: Boolean,
    val supportsPgsBitmaps: Boolean,
    val supportsExternalSubtitleAttachments: Boolean,
    val supportsDirectCryptDataSource: Boolean,
    val supportsPipSurfaceView: Boolean,
)

data class PlaybackSource(
    val playbackUrl: String,
    val title: String,
    val mimeType: String? = null,
    val isCrypt: Boolean = false,
    val isLocalFile: Boolean = false,
    val isHlsTranscode: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val cryptSessionKey: String? = null,
    val initialPositionSeconds: Double = 0.0,
    val initialPlaybackRate: Float = 1.0f,
)

enum class EngineErrorKind {
    NETWORK_AUTH_EXPIRED,
    NETWORK_IO,
    DECODER_OR_FORMAT,
    ENGINE_INIT_FAILED,
    UNKNOWN,
}

data class EngineError(
    val kind: EngineErrorKind,
    val message: String,
    val httpStatusCode: Int? = null,
    val isFatalToEngine: Boolean = false,
)

data class PlaybackSnapshot(
    val engineType: PlayerEngineType,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasEnded: Boolean = false,
    val hasLoadedFirstFrame: Boolean = false,
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val bufferedRatio: Float = 0f,
    val playbackRate: Float = 1.0f,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val subtitleRenderOwner: SubtitleRenderOwner = SubtitleRenderOwner.COMPOSE_OVERLAY,
    val audioTracks: List<MediaTrackInfo> = emptyList(),
    val subtitleTracks: List<MediaTrackInfo> = emptyList(),
    val activeAudioTrackId: String? = null,
    val activeSubtitleTrackId: String? = null,
    val error: EngineError? = null,
)

interface VideoPlaybackEngine {
    val engineType: PlayerEngineType
    val capabilities: EngineCapabilities
    val state: StateFlow<PlaybackSnapshot>

    fun prepare(source: PlaybackSource)
    fun play()
    fun pause()
    fun seekTo(positionSeconds: Double)
    fun setPlaybackRate(rate: Float)
    fun setAspectMode(mode: VideoAspectMode)
    fun selectAudioTrack(trackId: String)
    fun selectSubtitleTrack(trackId: String?)
    fun attachExternalSubtitle(urlOrPath: String, title: String? = null)
    fun clearExternalSubtitles()
    fun updateCacheBudget(isCrypt: Boolean, isConstrainedMode: Boolean)
    fun release()

    @Composable
    fun VideoSurface(aspectMode: VideoAspectMode, modifier: Modifier)
}

object ExternalSubtitleFormats {
    val ALL_EXTENSIONS: Set<String> = setOf("srt", "vtt", "ass", "ssa", "sup")
    val COMPOSE_TEXT_EXTENSIONS: Set<String> = setOf("srt", "vtt", "ass", "ssa")

    fun extensionOf(fileName: String): String {
        val withoutFragment = fileName.substringBefore('#')
        val withoutQuery = withoutFragment.substringBefore('?')
        val trimmed = withoutQuery.trim().trimEnd('/')
        val lastComponent = trimmed.substringAfterLast('/')
        val dotIdx = lastComponent.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx >= lastComponent.lastIndex) return ""
        return lastComponent.substring(dotIdx + 1).lowercase(Locale.ROOT)
    }

    fun isSupported(fileName: String, engineType: PlayerEngineType): Boolean {
        val ext = extensionOf(fileName)
        if (ext.isEmpty()) return false
        return when (engineType) {
            PlayerEngineType.MPV -> ext in ALL_EXTENSIONS
            PlayerEngineType.MEDIA3 -> ext in COMPOSE_TEXT_EXTENSIONS
        }
    }
}
