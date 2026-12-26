package com.openlist.android.player.engine

import android.content.Context
import com.openlist.android.core.util.AppLogger

object MpvEngineFactory {
    fun isCompiledIn(): Boolean = true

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
    ): VideoPlaybackEngine? {
        return try {
            val launchOptions = MpvLaunchOptions(
                isCrypt = isCrypt,
                isConstrainedMode = isConstrainedMode,
                hardwareDecoding = hardwareDecoding,
                useGpuNext = useGpuNext,
                userAgent = userAgent,
                sameOriginHeaders = sameOriginHeaders,
                startPositionSeconds = startPositionSeconds,
                subtitleFontScale = subtitleFontScale,
            )
            val engine = MpvPlaybackEngine(
                context = context,
                launchOptions = launchOptions,
            )
            if (engine.isInitialized) {
                engine
            } else {
                engine.release()
                null
            }
        } catch (t: Throwable) {
            AppLogger.e(
                "MpvEngineFactory",
                "Unable to construct libmpv engine (${t::class.java.simpleName}: ${t.message ?: "unknown error"})",
            )
            null
        }
    }
}
