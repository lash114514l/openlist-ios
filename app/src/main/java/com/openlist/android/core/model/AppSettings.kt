package com.openlist.android.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class BrowserLayoutMode(val label: String) {
    GRID("网格"),
    LIST("列表"),
}

@Serializable
enum class BrowserFilter(val label: String) {
    ALL("全部"),
    VIDEO("视频"),
    IMAGE("图片"),
    AUDIO("音频"),
    DOCUMENT("文档"),
    ARCHIVE("压缩包"),
    FOLDER("文件夹"),
}

@Serializable
enum class SortField(val label: String) {
    NAME("名称"),
    MODIFIED("修改时间"),
    SIZE("大小"),
}

@Serializable
enum class ExternalPlayerApp(
    val id: String,
    val displayName: String,
    val packageName: String?,
) {
    SYSTEM("system", "内置播放器", null),
    MX_PRO("mx_pro", "MX Player Pro", "com.mxtech.videoplayer.pro"),
    MX_AD("mx_ad", "MX Player", "com.mxtech.videoplayer.ad"),
    VLC("vlc", "VLC", "org.videolan.vlc"),
    NOVA("nova", "Nova Video Player", "org.courville.nova"),
    MPV("mpv", "mpv", "is.xyz.mpv"),
    KODI("kodi", "Kodi", "org.xbmc.kodi");

    companion object {
        fun fromId(id: String): ExternalPlayerApp =
            entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

@Serializable
data class AppSettings(
    val layoutMode: BrowserLayoutMode = BrowserLayoutMode.GRID,
    val sortField: SortField = SortField.NAME,
    val sortAscending: Boolean = true,
    val autoExtractVideoCover: Boolean = true,
    val pairSiblingVideoCovers: Boolean = true,
    val videoThumbFraction: Double = 0.1,
    val preferredPlayerId: String = "system",
    val preferredVideoEngineId: String = "media3",
    val mpvHardwareDecoding: Boolean = true,
    val mpvGpuNextEnabled: Boolean = false,
    val autoResumePlayback: Boolean = true,
    val autoPlayNext: Boolean = true,
    val autoTryTranscode: Boolean = true,
    val autoLoadSubtitles: Boolean = true,
    val slideshowIntervalSeconds: Double = 4.0,
    val subtitleFontScale: Double = 1.0,
    val gridColumnCount: Int = 2,
    val compactMediaWall: Boolean = false,
    val textPreviewFontSize: Double = 13.0,
    val textPreviewWrapLines: Boolean = true,
    val allowWebPreviewJs: Boolean = false,
    val allowsCellularOfflineDownload: Boolean = true,
    val notifyDownloadComplete: Boolean = true,
    val appLockEnabled: Boolean = false,
    val redactEncryptedNowPlaying: Boolean = true,
    val protectSwitcherSnapshotInCrypt: Boolean = true,
    val ciphertextCacheCapMb: Int = 512,
    val enableEncryptedVaultIndex: Boolean = true,
) {
    val preferredPlayer: ExternalPlayerApp
        get() = ExternalPlayerApp.fromId(preferredPlayerId)

    /**
     * Clamps numeric settings to safe bounds after loading from disk or user updates
     * (prevents non-finite or out-of-range values from crashing Compose layouts or caches).
     */
    fun sanitized(): AppSettings = copy(
        preferredVideoEngineId = if (preferredVideoEngineId == "mpv") "mpv" else "media3",
        videoThumbFraction = if (videoThumbFraction.isFinite()) videoThumbFraction.coerceIn(0.05, 0.95) else 0.1,
        slideshowIntervalSeconds = if (slideshowIntervalSeconds.isFinite()) slideshowIntervalSeconds.coerceIn(2.0, 120.0) else 4.0,
        subtitleFontScale = if (subtitleFontScale.isFinite()) subtitleFontScale.coerceIn(0.7, 2.5) else 1.0,
        gridColumnCount = gridColumnCount.coerceIn(2, 4),
        textPreviewFontSize = if (textPreviewFontSize.isFinite()) textPreviewFontSize.coerceIn(10.0, 32.0) else 13.0,
        ciphertextCacheCapMb = ciphertextCacheCapMb.coerceIn(32, 8192),
    )
}
