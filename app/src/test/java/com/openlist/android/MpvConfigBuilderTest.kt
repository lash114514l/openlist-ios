package com.openlist.android

import com.openlist.android.core.model.AppSettings
import com.openlist.android.player.engine.ExternalSubtitleFormats
import com.openlist.android.player.engine.MpvCacheBudget
import com.openlist.android.player.engine.MpvConfigBuilder
import com.openlist.android.player.engine.MpvLaunchOptions
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.player.engine.VideoAspectMode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvConfigBuilderTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun testCacheBudgetAllFourModes() {
        assertEquals(
            MpvCacheBudget(
                demuxerMaxBytes = "32MiB",
                demuxerMaxBackBytes = "8MiB",
                demuxerReadaheadSecs = "15",
            ),
            MpvConfigBuilder.cacheBudgetFor(isCrypt = true, isConstrainedMode = false),
        )
        assertEquals(
            MpvCacheBudget(
                demuxerMaxBytes = "12MiB",
                demuxerMaxBackBytes = "4MiB",
                demuxerReadaheadSecs = "6",
            ),
            MpvConfigBuilder.cacheBudgetFor(isCrypt = true, isConstrainedMode = true),
        )
        assertEquals(
            MpvCacheBudget(
                demuxerMaxBytes = "64MiB",
                demuxerMaxBackBytes = "16MiB",
                demuxerReadaheadSecs = "30",
            ),
            MpvConfigBuilder.cacheBudgetFor(isCrypt = false, isConstrainedMode = false),
        )
        assertEquals(
            MpvCacheBudget(
                demuxerMaxBytes = "24MiB",
                demuxerMaxBackBytes = "8MiB",
                demuxerReadaheadSecs = "10",
            ),
            MpvConfigBuilder.cacheBudgetFor(isCrypt = false, isConstrainedMode = true),
        )
    }

    @Test
    fun testCacheOnDiskIsAlwaysNoAndLavfNeverUsesMultipleRequests() {
        val modes = listOf(
            true to false,
            true to true,
            false to false,
            false to true,
        )
        for ((isCrypt, isConstrained) in modes) {
            val opts = MpvConfigBuilder.buildPreInitOptions(
                MpvLaunchOptions(
                    isCrypt = isCrypt,
                    isConstrainedMode = isConstrained,
                ),
            ).toMap()

            assertEquals("yes", opts["cache"])
            assertEquals("no", opts["cache-on-disk"])
            assertEquals("yes", opts["force-seekable"])
            assertEquals("30", opts["network-timeout"])
            val lavf = opts["stream-lavf-o"].orEmpty()
            assertEquals("reconnect=1,reconnect_streamed=0,reconnect_delay_max=3", lavf)
            assertFalse(lavf.contains("multiple_requests"))

            val runtimeProps = MpvConfigBuilder.buildRuntimeCacheProperties(isCrypt, isConstrained)
            assertEquals(opts["demuxer-max-bytes"], runtimeProps["demuxer-max-bytes"])
            assertEquals(opts["demuxer-max-back-bytes"], runtimeProps["demuxer-max-back-bytes"])
            assertEquals(opts["demuxer-readahead-secs"], runtimeProps["demuxer-readahead-secs"])
        }
    }

    @Test
    fun testCryptModeOmitsHeadersAndClearsHttpProxy() {
        val optionList = MpvConfigBuilder.buildPreInitOptions(
            MpvLaunchOptions(
                isCrypt = true,
                isConstrainedMode = false,
                sameOriginHeaders = linkedMapOf(
                    "Authorization" to "raw_openlist_session_token",
                    "Referer" to "https://nas.example.com/",
                ),
            ),
        )
        val opts = optionList.toMap()

        assertEquals("", opts["http-proxy"])
        assertTrue(optionList.none { it.first == "http-header-fields" })
        assertTrue(optionList.none { it.first == "http-header-fields-append" })
        assertEquals("32MiB", opts["demuxer-max-bytes"])
        assertEquals("8MiB", opts["demuxer-max-back-bytes"])
        assertEquals("15", opts["demuxer-readahead-secs"])
    }

    @Test
    fun testNonCryptUsesHeaderAppendPreservesCommasAndBlocksHeaderSplitting() {
        val optionList = MpvConfigBuilder.buildPreInitOptions(
            MpvLaunchOptions(
                isCrypt = false,
                isConstrainedMode = false,
                userAgent = "OpenList-Android/1.9.8\r\nX-Injected: evil",
                sameOriginHeaders = linkedMapOf(
                    "User-Agent" to "ShouldBeExcluded",
                    "Authorization" to "raw_token_value\r\n",
                    "Referer" to "https://nas.example.com/Movies/A, B.mp4",
                    "X-Custom" to "ok",
                ),
            ),
        )
        val opts = optionList.toMap()
        assertNull(opts["http-proxy"])
        assertTrue(optionList.none { it.first == "http-header-fields" })
        assertEquals("OpenList-Android/1.9.8X-Injected: evil", opts["user-agent"])

        val appendedHeaders = optionList
            .filter { it.first == "http-header-fields-append" }
            .map { it.second }
        assertEquals(
            listOf(
                "Authorization: raw_token_value",
                "Referer: https://nas.example.com/Movies/A, B.mp4",
                "X-Custom: ok",
            ),
            appendedHeaders,
        )

        val craftedCommaList = MpvConfigBuilder.buildPreInitOptions(
            MpvLaunchOptions(
                isCrypt = false,
                isConstrainedMode = false,
                sameOriginHeaders = linkedMapOf(
                    "Referer" to "https://nas.example.com/a,X-Evil: 1,Authorization: leak\r\n",
                ),
            ),
        )
        val craftedHeaders = craftedCommaList
            .filter { it.first == "http-header-fields-append" }
            .map { it.second }
        assertEquals(1, craftedHeaders.size)
        assertEquals("Referer: https://nas.example.com/a,X-Evil: 1,Authorization: leak", craftedHeaders.single())
        assertFalse(craftedHeaders.single().contains("\r"))
        assertFalse(craftedHeaders.single().contains("\n"))
    }

    @Test
    fun testBearerFilterRejectsAuthorizationVariantsAndPreservesOtherHeadersAndRawToken() {
        val bearerSpace = listOf("Bearer", "forbidden-token").joinToString(" ")
        val bearerTab = "Bearer\ttoken"
        val bearerBare = "Bearer"
        val bearerTrailingSpaces = "Bearer" + "   "
        val bearerLeadingCtrl = "\u0000" + bearerSpace

        for (badAuth in listOf(bearerSpace, bearerTab, bearerBare, bearerTrailingSpaces, bearerLeadingCtrl)) {
            val optionList = MpvConfigBuilder.buildPreInitOptions(
                MpvLaunchOptions(
                    isCrypt = false,
                    isConstrainedMode = false,
                    sameOriginHeaders = linkedMapOf(
                        "Authorization" to badAuth,
                        "Referer" to "https://nas.example.com/\r\nX-Evil: 1",
                    ),
                ),
            )
            val appended = optionList
                .filter { it.first == "http-header-fields-append" }
                .map { it.second }
            assertEquals(
                listOf("Referer: https://nas.example.com/X-Evil: 1"),
                appended,
            )
        }

        val nonAuthBearerValue = listOf("Bearer", "display-label").joinToString(" ")
        val scopedOptionList = MpvConfigBuilder.buildPreInitOptions(
            MpvLaunchOptions(
                isCrypt = false,
                isConstrainedMode = false,
                sameOriginHeaders = linkedMapOf(
                    "Authorization" to "raw_openlist_token_123",
                    "X-Note" to nonAuthBearerValue,
                    "X-Tag" to "Bearer",
                ),
            ),
        )
        val scopedHeaders = scopedOptionList
            .filter { it.first == "http-header-fields-append" }
            .map { it.second }
        assertEquals(
            listOf(
                "Authorization: raw_openlist_token_123",
                "X-Note: $nonAuthBearerValue",
                "X-Tag: Bearer",
            ),
            scopedHeaders,
        )
    }

    @Test
    fun testVideoOutputHardwareDecodingAspectAndStartOffset() {
        val defaultOpts = MpvConfigBuilder.buildPreInitOptions(
            MpvLaunchOptions(
                isCrypt = false,
                isConstrainedMode = false,
                hardwareDecoding = true,
                useGpuNext = false,
                startPositionSeconds = 0.0,
                subtitleFontScale = 1.25,
            ),
        ).toMap()

        assertEquals("gpu", defaultOpts["vo"])
        assertEquals("android", defaultOpts["gpu-context"])
        assertEquals("opengl", defaultOpts["gpu-api"])
        assertEquals("yes", defaultOpts["opengl-es"])
        assertEquals("mediacodec", defaultOpts["hwdec"])
        assertEquals("all", defaultOpts["hwdec-codecs"])
        assertEquals("aaudio,audiotrack,opensles", defaultOpts["ao"])
        assertEquals("yes", defaultOpts["keep-open"])
        assertEquals("no", defaultOpts["osc"])
        assertEquals("no", defaultOpts["input-default-bindings"])
        assertEquals("no", defaultOpts["input-vo-keyboard"])
        assertEquals("no", defaultOpts["sub-auto"])
        assertEquals("yes", defaultOpts["embeddedfonts"])
        assertEquals("1.25", defaultOpts["sub-scale"])
        assertNull(defaultOpts["start"])

        val gpuNextSoftOpts = MpvConfigBuilder.buildPreInitOptions(
            MpvLaunchOptions(
                isCrypt = false,
                isConstrainedMode = true,
                hardwareDecoding = false,
                useGpuNext = true,
                startPositionSeconds = 125.5,
                subtitleFontScale = Double.NaN,
            ),
        ).toMap()

        assertEquals("gpu-next", gpuNextSoftOpts["vo"])
        assertEquals("no", gpuNextSoftOpts["hwdec"])
        assertEquals("+125.500", gpuNextSoftOpts["start"])
        assertEquals("1.00", gpuNextSoftOpts["sub-scale"])

        val nanStartOpts = MpvConfigBuilder.buildPreInitOptions(
            MpvLaunchOptions(
                isCrypt = false,
                isConstrainedMode = false,
                startPositionSeconds = Double.POSITIVE_INFINITY,
            ),
        ).toMap()
        assertNull(nanStartOpts["start"])

        assertEquals(mapOf("panscan" to "0.0"), MpvConfigBuilder.aspectModeProperties(VideoAspectMode.FIT))
        assertEquals(mapOf("panscan" to "1.0"), MpvConfigBuilder.aspectModeProperties(VideoAspectMode.FILL))
    }

    @Test
    fun testEngineEnumsAndExternalSubtitleSupport() {
        assertEquals(PlayerEngineType.MEDIA3, PlayerEngineType.fromId(null))
        assertEquals(PlayerEngineType.MEDIA3, PlayerEngineType.fromId("unknown"))
        assertEquals(PlayerEngineType.MEDIA3, PlayerEngineType.fromId("media3"))
        assertEquals(PlayerEngineType.MPV, PlayerEngineType.fromId("mpv"))

        assertEquals(VideoAspectMode.FILL, VideoAspectMode.FIT.toggled())
        assertEquals(VideoAspectMode.FIT, VideoAspectMode.FILL.toggled())

        for (ext in listOf("srt", "vtt", "ass", "ssa")) {
            assertTrue(ExternalSubtitleFormats.isSupported("movie.$ext", PlayerEngineType.MPV))
            assertTrue(ExternalSubtitleFormats.isSupported("movie.$ext", PlayerEngineType.MEDIA3))
        }
        assertTrue(ExternalSubtitleFormats.isSupported("bluray.SUP?sign=abc", PlayerEngineType.MPV))
        assertFalse(ExternalSubtitleFormats.isSupported("bluray.sup", PlayerEngineType.MEDIA3))
        assertFalse(ExternalSubtitleFormats.isSupported("movie.mkv", PlayerEngineType.MPV))
    }

    @Test
    fun testAppSettingsBackwardCompatibleJsonAndSanitization() {
        val legacyJson = """
            {
                "layoutMode": "LIST",
                "preferredPlayerId": "system",
                "subtitleFontScale": 1.4,
                "ciphertextCacheCapMb": 256
            }
        """.trimIndent()

        val decoded = json.decodeFromString(AppSettings.serializer(), legacyJson).sanitized()
        assertEquals("media3", decoded.preferredVideoEngineId)
        assertTrue(decoded.mpvHardwareDecoding)
        assertFalse(decoded.mpvGpuNextEnabled)
        assertEquals(1.4, decoded.subtitleFontScale, 1e-6)
        assertEquals(256, decoded.ciphertextCacheCapMb)

        val clampedUnknown = AppSettings(preferredVideoEngineId = "vlc").sanitized()
        assertEquals("media3", clampedUnknown.preferredVideoEngineId)

        val preservedMpv = AppSettings(
            preferredVideoEngineId = "mpv",
            mpvHardwareDecoding = false,
            mpvGpuNextEnabled = true,
        ).sanitized()
        assertEquals("mpv", preservedMpv.preferredVideoEngineId)
        assertFalse(preservedMpv.mpvHardwareDecoding)
        assertTrue(preservedMpv.mpvGpuNextEnabled)
    }
}
