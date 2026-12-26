package com.openlist.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.openlist.android.player.engine.EngineCapabilities
import com.openlist.android.player.engine.EngineErrorKind
import com.openlist.android.player.engine.MediaTrackKind
import com.openlist.android.player.engine.MpvLogErrorClassifier
import com.openlist.android.player.engine.MpvTrackListParser
import com.openlist.android.player.engine.PlaybackEngineFactory
import com.openlist.android.player.engine.PlaybackSnapshot
import com.openlist.android.player.engine.PlaybackSource
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.player.engine.SubtitleRenderOwner
import com.openlist.android.player.engine.VideoAspectMode
import com.openlist.android.player.engine.VideoPlaybackEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvTrackParserAndFallbackTest {

    private class FakePlaybackEngine(
        override val engineType: PlayerEngineType,
    ) : VideoPlaybackEngine {
        override val capabilities: EngineCapabilities = EngineCapabilities(
            supportsEmbeddedAudioTracks = engineType == PlayerEngineType.MPV,
            supportsEmbeddedSubtitles = engineType == PlayerEngineType.MPV,
            supportsAssEffects = engineType == PlayerEngineType.MPV,
            supportsPgsBitmaps = engineType == PlayerEngineType.MPV,
            supportsExternalSubtitleAttachments = engineType == PlayerEngineType.MPV,
            supportsDirectCryptDataSource = engineType == PlayerEngineType.MEDIA3,
            supportsPipSurfaceView = true,
        )
        override val state: StateFlow<PlaybackSnapshot> = MutableStateFlow(
            PlaybackSnapshot(
                engineType = engineType,
                subtitleRenderOwner = if (engineType == PlayerEngineType.MPV) {
                    SubtitleRenderOwner.ENGINE_RENDERED
                } else {
                    SubtitleRenderOwner.COMPOSE_OVERLAY
                },
            ),
        )

        override fun prepare(source: PlaybackSource) = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun seekTo(positionSeconds: Double) = Unit
        override fun setPlaybackRate(rate: Float) = Unit
        override fun setAspectMode(mode: VideoAspectMode) = Unit
        override fun selectAudioTrack(trackId: String) = Unit
        override fun selectSubtitleTrack(trackId: String?) = Unit
        override fun attachExternalSubtitle(urlOrPath: String, title: String?) = Unit
        override fun clearExternalSubtitles() = Unit
        override fun updateCacheBudget(isCrypt: Boolean, isConstrainedMode: Boolean) = Unit
        override fun release() = Unit

        @Composable
        override fun VideoSurface(aspectMode: VideoAspectMode, modifier: Modifier) = Unit
    }

    @Test
    fun testParseRealisticTrackListWithMultipleAudioAndEmbeddedPlusExternalSubtitles() {
        val trackListJson = """
            [
              {
                "id": 1,
                "type": "video",
                "src-id": 1,
                "codec": "hevc",
                "selected": true,
                "default": true,
                "forced": false,
                "external": false
              },
              {
                "id": 1,
                "type": "audio",
                "src-id": 2,
                "title": "Japanese 5.1",
                "lang": "jpn",
                "codec": "eac3",
                "demux-channels": "5.1",
                "selected": true,
                "default": true,
                "forced": false,
                "external": false
              },
              {
                "id": 2,
                "type": "audio",
                "src-id": 3,
                "title": "English DTS-HD",
                "lang": "eng",
                "codec": "dts",
                "demux-channels": "5.1",
                "selected": false,
                "default": false,
                "forced": false,
                "external": false
              },
              {
                "id": 3,
                "type": "audio",
                "lang": "chi",
                "codec": "aac",
                "selected": "no"
              },
              {
                "id": 1,
                "type": "sub",
                "title": "Simplified Chinese ASS",
                "lang": "chi",
                "codec": "ass",
                "selected": true,
                "default": true,
                "forced": false,
                "external": false
              },
              {
                "id": 2,
                "type": "sub",
                "lang": "eng",
                "codec": "hdmv_pgs_subtitle",
                "selected": false,
                "default": false,
                "forced": true,
                "external": false
              },
              {
                "id": 3,
                "type": "sub",
                "codec": "ass",
                "selected": false,
                "external": true,
                "external-filename": "/data/user/0/com.openlist.android/cache/ep01.chs.ass?sign=secret"
              }
            ]
        """.trimIndent()

        val parsed = MpvTrackListParser.parse(trackListJson)

        assertEquals(3, parsed.audioTracks.size)
        assertEquals(3, parsed.subtitleTracks.size)
        assertEquals("1", parsed.activeAudioTrackId)
        assertEquals("1", parsed.activeSubtitleTrackId)

        val audio1 = parsed.audioTracks[0]
        assertEquals("1", audio1.id)
        assertEquals(MediaTrackKind.AUDIO, audio1.kind)
        assertEquals("jpn", audio1.language)
        assertEquals("eac3", audio1.codec)
        assertTrue(audio1.isSelected)
        assertTrue(audio1.isDefault)
        assertFalse(audio1.isExternal)
        assertTrue(audio1.label.contains("Japanese 5.1"))
        assertTrue(audio1.label.contains("EAC3"))

        val audio2 = parsed.audioTracks[1]
        assertEquals("2", audio2.id)
        assertEquals("dts", audio2.codec)
        assertFalse(audio2.isSelected)

        val audio3 = parsed.audioTracks[2]
        assertEquals("3", audio3.id)
        assertEquals("aac", audio3.codec)
        assertFalse(audio3.isSelected)

        val sub1 = parsed.subtitleTracks[0]
        assertEquals("1", sub1.id)
        assertEquals(MediaTrackKind.SUBTITLE, sub1.kind)
        assertEquals("ass", sub1.codec)
        assertTrue(sub1.isSelected)
        assertTrue(sub1.isDefault)
        assertFalse(sub1.isExternal)

        val sub2 = parsed.subtitleTracks[1]
        assertEquals("2", sub2.id)
        assertEquals("hdmv_pgs_subtitle", sub2.codec)
        assertTrue(sub2.isForced)
        assertTrue(sub2.label.contains("PGS"))
        assertTrue(sub2.label.contains("Forced"))

        val sub3 = parsed.subtitleTracks[2]
        assertEquals("3", sub3.id)
        assertTrue(sub3.isExternal)
        assertTrue(sub3.label.contains("ep01.chs.ass"))
        assertTrue(sub3.label.contains("External"))
        assertFalse(sub3.label.contains("sign=secret"))
    }

    @Test
    fun testParseWithDisabledSidOverrideClearsActiveSubtitle() {
        val trackListJson = """
            [
              {"id": 1, "type": "sub", "title": "CHS", "codec": "ass", "selected": true}
            ]
        """.trimIndent()

        val parsed = MpvTrackListParser.parse(trackListJson, currentAid = null, currentSid = "no")
        assertEquals(1, parsed.subtitleTracks.size)
        assertFalse(parsed.subtitleTracks[0].isSelected)
        assertNull(parsed.activeSubtitleTrackId)
    }

    @Test
    fun testParseMalformedAndEmptyJsonReturnsEmptyWithoutThrowing() {
        val cases = listOf(
            null,
            "",
            "   ",
            "{not valid json",
            """{"id": 1, "type": "audio"}""",
            """[123, "bad", {"type": "audio"}, {"id": "no", "type": "sub"}]""",
        )

        for (raw in cases) {
            val parsed = MpvTrackListParser.parse(raw)
            assertTrue("Expected empty audioTracks for input: $raw", parsed.audioTracks.isEmpty())
            assertTrue("Expected empty subtitleTracks for input: $raw", parsed.subtitleTracks.isEmpty())
            assertNull(parsed.activeAudioTrackId)
            assertNull(parsed.activeSubtitleTrackId)
        }
    }

    @Test
    fun testFactoryReturnsMpvWhenAvailable() {
        val fakeMpv = FakePlaybackEngine(PlayerEngineType.MPV)
        val fakeMedia3 = FakePlaybackEngine(PlayerEngineType.MEDIA3)
        var media3Invoked = false

        val result = PlaybackEngineFactory.create(
            requestedType = PlayerEngineType.MPV,
            createMpv = { fakeMpv },
            createMedia3 = {
                media3Invoked = true
                fakeMedia3
            },
        )

        assertSame(fakeMpv, result.engine)
        assertEquals(PlayerEngineType.MPV, result.actualType)
        assertNull(result.fallbackReason)
        assertFalse(media3Invoked)
    }

    @Test
    fun testFactoryFallsBackToMedia3WhenMpvReturnsNull() {
        val fakeMedia3 = FakePlaybackEngine(PlayerEngineType.MEDIA3)

        val result = PlaybackEngineFactory.create(
            requestedType = PlayerEngineType.MPV,
            createMpv = { null },
            createMedia3 = { fakeMedia3 },
        )

        assertSame(fakeMedia3, result.engine)
        assertEquals(PlayerEngineType.MEDIA3, result.actualType)
        assertNotNull(result.fallbackReason)
        assertTrue(result.fallbackReason!!.contains("Media3"))
    }

    @Test
    fun testFactoryFallsBackToMedia3WhenMpvThrowsUnsatisfiedLinkError() {
        val fakeMedia3 = FakePlaybackEngine(PlayerEngineType.MEDIA3)

        val result = PlaybackEngineFactory.create(
            requestedType = PlayerEngineType.MPV,
            createMpv = { throw UnsatisfiedLinkError("dlopen failed: libmpv.so not found") },
            createMedia3 = { fakeMedia3 },
        )

        assertSame(fakeMedia3, result.engine)
        assertEquals(PlayerEngineType.MEDIA3, result.actualType)
        assertNotNull(result.fallbackReason)
        assertTrue(result.fallbackReason!!.contains("UnsatisfiedLinkError"))
    }

    @Test
    fun testFactoryUsesMedia3DirectlyWhenRequested() {
        val fakeMedia3 = FakePlaybackEngine(PlayerEngineType.MEDIA3)
        var mpvInvoked = false

        val result = PlaybackEngineFactory.create(
            requestedType = PlayerEngineType.MEDIA3,
            createMpv = {
                mpvInvoked = true
                FakePlaybackEngine(PlayerEngineType.MPV)
            },
            createMedia3 = { fakeMedia3 },
        )

        assertSame(fakeMedia3, result.engine)
        assertEquals(PlayerEngineType.MEDIA3, result.actualType)
        assertNull(result.fallbackReason)
        assertFalse(mpvInvoked)
    }

    @Test
    fun testLogErrorClassifierDetectsAuthExpiryAndOtherCategories() {
        val err401 = MpvLogErrorClassifier.classify(
            "HTTP error 401 Unauthorized when opening https://cdn.example.com/v.mkv?sign=secret123",
        )
        assertNotNull(err401)
        assertEquals(EngineErrorKind.NETWORK_AUTH_EXPIRED, err401!!.kind)
        assertEquals(401, err401.httpStatusCode)
        assertFalse(err401.redactedMessage.contains("secret123"))

        val err403 = MpvLogErrorClassifier.classify(
            "Server returned 403 Forbidden for https://oss.example.com/movie.mp4?token=tok_abc&sign=sig_xyz",
        )
        assertNotNull(err403)
        assertEquals(EngineErrorKind.NETWORK_AUTH_EXPIRED, err403!!.kind)
        assertEquals(403, err403.httpStatusCode)
        assertFalse(err403.redactedMessage.contains("tok_abc"))
        assertFalse(err403.redactedMessage.contains("sig_xyz"))

        val err410 = MpvLogErrorClassifier.classify("HTTP error 410 Gone")
        assertNotNull(err410)
        assertEquals(EngineErrorKind.NETWORK_AUTH_EXPIRED, err410!!.kind)
        assertEquals(410, err410.httpStatusCode)

        val errNet = MpvLogErrorClassifier.classify(
            "Failed to open https://nas.example.com/video.mkv?sign=abc: Connection timed out",
        )
        assertNotNull(errNet)
        assertEquals(EngineErrorKind.NETWORK_IO, errNet!!.kind)
        assertFalse(errNet.redactedMessage.contains("sign=abc"))

        val errFormat = MpvLogErrorClassifier.classify("Failed to recognize file format.")
        assertNotNull(errFormat)
        assertEquals(EngineErrorKind.DECODER_OR_FORMAT, errFormat!!.kind)

        assertNull(MpvLogErrorClassifier.classify("AO: [aaudio] 48000Hz stereo 2ch float"))
    }

    @Test
    fun testLogClassifierRedactsQuerySecretsAndCryptLoopbackUrls() {
        val cryptLine = "Failed to open http://127.0.0.1:45821/crypt/session-99/private_clip.mkv?k=topsecret: Connection reset"
        val redactedCrypt = MpvLogErrorClassifier.redactSensitiveUrls(cryptLine)
        assertTrue(redactedCrypt.contains("http://127.0.0.1/<redacted>"))
        assertFalse(redactedCrypt.contains("45821"))
        assertFalse(redactedCrypt.contains("session-99"))
        assertFalse(redactedCrypt.contains("private_clip.mkv"))
        assertFalse(redactedCrypt.contains("topsecret"))

        val signedLine = "Opening https://user:mySecretPass@dl.example.com/a/movie.mkv?sign=deadbeef&expires=1700000000"
        val redactedSigned = MpvLogErrorClassifier.redactSensitiveUrls(signedLine)
        assertTrue(redactedSigned.contains("https://user:***@dl.example.com/a/movie.mkv?<redacted>"))
        assertFalse(redactedSigned.contains("mySecretPass"))
        assertFalse(redactedSigned.contains("deadbeef"))
        assertFalse(redactedSigned.contains("expires="))
    }
}
