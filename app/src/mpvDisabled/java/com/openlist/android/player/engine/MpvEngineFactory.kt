package com.openlist.android.player.engine

import android.content.Context

object MpvEngineFactory {
    fun isCompiledIn(): Boolean = false

    fun create(
        context: Context,
        hardwareDecoding: Boolean,
        useGpuNext: Boolean,
        isCrypt: Boolean,
        isConstrainedMode: Boolean,
        subtitleFontScale: Double,
        userAgent: String = MpvConfigBuilder.DEFAULT_USER_AGENT,
        sameOriginHeaders: Map<String, String> = emptyMap(),
        startPositionSeconds: Double = 0.0,
    ): VideoPlaybackEngine? = null
}
