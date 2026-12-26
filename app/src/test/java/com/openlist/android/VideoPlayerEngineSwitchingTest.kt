package com.openlist.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.openlist.android.core.ucdp.ResourcePolicySnapshot
import com.openlist.android.player.engine.EngineCapabilities
import com.openlist.android.player.engine.EngineCreationResult
import com.openlist.android.player.engine.EngineError
import com.openlist.android.player.engine.EngineErrorKind
import com.openlist.android.player.engine.ExternalSubtitleFormats
import com.openlist.android.player.engine.PlaybackEngineFactory
import com.openlist.android.player.engine.PlaybackSnapshot
import com.openlist.android.player.engine.PlaybackSource
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.player.engine.SubtitleRenderOwner
import com.openlist.android.player.engine.VideoAspectMode
import com.openlist.android.player.engine.VideoPlaybackEngine
import com.openlist.android.ui.player.PlaybackFailureAction
import com.openlist.android.ui.player.VideoPlayerEngineController
import com.openlist.android.ui.player.VideoPlayerPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM JUnit4 verification for Wave 3 player integration:
 * 1. Media3 <-> libmpv switching preserving exact position/rate, releasing prior engine & Crypt direct key.
 * 2. MPV fatal auto-downgrade to Media3 once per item without infinite downgrade loops.
 * 3. External subtitle format filtering (.srt/.vtt/.ass/.ssa on Media3 + .sup on MPV).
 * 4. Crypt security invariants (denies HLS transcode fallback and external player export).
 * 5. Anti-double-subtitle render ownership & guardrail cache-budget propagation.
 */
class VideoPlayerEngineSwitchingTest {

    private class RecordingFakeEngine(
        override val engineType: PlayerEngineType,
    ) : VideoPlaybackEngine {
        override val capabilities: EngineCapabilities = EngineCapabilities(
            supportsEmbeddedAudioTracks = true,
            supportsEmbeddedSubtitles = true,
            supportsAssEffects = engineType == PlayerEngineType.MPV,
            supportsPgsBitmaps = engineType == PlayerEngineType.MPV,
            supportsExternalSubtitleAttachments = engineType == PlayerEngineType.MPV,
            supportsDirectCryptDataSource = engineType == PlayerEngineType.MEDIA3,
            supportsPipSurfaceView = true,
        )

        private val _state = MutableStateFlow(
            PlaybackSnapshot(
                engineType = engineType,
                subtitleRenderOwner = if (engineType == PlayerEngineType.MPV) {
                    SubtitleRenderOwner.ENGINE_RENDERED
                } else {
                    SubtitleRenderOwner.COMPOSE_OVERLAY
                },
            ),
        )
        override val state: StateFlow<PlaybackSnapshot> = _state.asStateFlow()

        val preparedSources = mutableListOf<PlaybackSource>()
        val cacheBudgetCalls = mutableListOf<Pair<Boolean, Boolean>>()
        val aspectModes = mutableListOf<VideoAspectMode>()
        val selectedSubtitles = mutableListOf<String?>()
        val attachedExternalSubtitles = mutableListOf<Pair<String, String?>>()
        var releaseCount: Int = 0
            private set
        var pauseCount: Int = 0
            private set

        fun emitState(transform: (PlaybackSnapshot) -> PlaybackSnapshot) {
            _state.value = transform(_state.value)
        }

        override fun prepare(source: PlaybackSource) {
            preparedSources += source
            _state.value = _state.value.copy(
                positionSeconds = source.initialPositionSeconds,
                playbackRate = source.initialPlaybackRate,
                isPlaying = true,
                error = null,
            )
        }

        override fun play() {
            _state.value = _state.value.copy(isPlaying = true)
        }

        override fun pause() {
            pauseCount += 1
            _state.value = _state.value.copy(isPlaying = false)
        }

        override fun seekTo(positionSeconds: Double) {
            _state.value = _state.value.copy(positionSeconds = positionSeconds)
        }

        override fun setPlaybackRate(rate: Float) {
            _state.value = _state.value.copy(playbackRate = rate)
        }

        override fun setAspectMode(mode: VideoAspectMode) {
            aspectModes += mode
        }

        override fun selectAudioTrack(trackId: String) {
            _state.value = _state.value.copy(activeAudioTrackId = trackId)
        }

        override fun selectSubtitleTrack(trackId: String?) {
            selectedSubtitles += trackId
            _state.value = _state.value.copy(
                activeSubtitleTrackId = trackId,
                subtitleRenderOwner = when {
                    engineType == PlayerEngineType.MPV -> SubtitleRenderOwner.ENGINE_RENDERED
                    trackId != null -> SubtitleRenderOwner.ENGINE_RENDERED
                    else -> SubtitleRenderOwner.COMPOSE_OVERLAY
                },
            )
        }

        override fun attachExternalSubtitle(urlOrPath: String, title: String?) {
            attachedExternalSubtitles += (urlOrPath to title)
            _state.value = _state.value.copy(
                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
            )
        }

        override fun clearExternalSubtitles() = Unit

        override fun updateCacheBudget(isCrypt: Boolean, isConstrainedMode: Boolean) {
            cacheBudgetCalls += (isCrypt to isConstrainedMode)
        }

        override fun release() {
            releaseCount += 1
        }

        @Composable
        override fun VideoSurface(aspectMode: VideoAspectMode, modifier: Modifier) = Unit
    }

    @Test
    fun switchEngineBetweenMedia3AndMpvPreservesPositionRateAndReleasesPriorResources() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val createdEngines = mutableListOf<RecordingFakeEngine>()
            val releasedCryptKeys = mutableListOf<String>()

            val controller = VideoPlayerEngineController(
                initialEngineType = PlayerEngineType.MEDIA3,
                engineProvider = { requested ->
                    val fake = RecordingFakeEngine(requested)
                    createdEngines += fake
                    EngineCreationResult(engine = fake, actualType = requested, fallbackReason = null)
                },
                scope = scope,
                onReleaseCryptDirectKey = { key -> releasedCryptKeys += key },
            )

            // 1. Start on Media3 with direct openlist-crypt:// session key
            val initialSource = PlaybackSource(
                playbackUrl = "openlist-crypt://crypt-key-1",
                title = "secret_movie.mkv",
                isCrypt = true,
                isLocalFile = false,
                cryptSessionKey = "crypt-key-1",
                initialPositionSeconds = 12.0,
                initialPlaybackRate = 1.0f,
            )
            controller.prepareSource(
                itemKey = "/vault/secret_movie.mkv",
                source = initialSource,
                requestedEngineType = PlayerEngineType.MEDIA3,
            )
            assertEquals(1, createdEngines.size)
            val media3Engine1 = createdEngines[0]
            assertEquals(PlayerEngineType.MEDIA3, controller.activeEngineType.value)
            assertEquals(1, media3Engine1.preparedSources.size)
            assertEquals("openlist-crypt://crypt-key-1", media3Engine1.preparedSources.first().playbackUrl)
            assertTrue(releasedCryptKeys.isEmpty())

            // 2. Switch Media3 -> MPV at 187.45s, 1.5x speed, migrating Crypt transport to loopback proxy
            val switchToMpv = controller.switchEngine(
                target = PlayerEngineType.MPV,
                currentPositionSeconds = 187.45,
                currentPlaybackRate = 1.5f,
                sourceTransform = { prev, target ->
                    assertEquals(PlayerEngineType.MPV, target)
                    prev.copy(
                        playbackUrl = "http://127.0.0.1:41234/crypt/session-1",
                        cryptSessionKey = null,
                        headers = emptyMap(),
                    )
                },
            )
            assertEquals(PlayerEngineType.MPV, switchToMpv.actualType)
            assertEquals(PlayerEngineType.MPV, controller.activeEngineType.value)
            assertEquals(1, media3Engine1.releaseCount)
            assertEquals(listOf("crypt-key-1"), releasedCryptKeys)

            val mpvEngine = createdEngines[1]
            assertEquals(1, mpvEngine.preparedSources.size)
            val mpvSource = mpvEngine.preparedSources.single()
            assertEquals(187.45, mpvSource.initialPositionSeconds, 1e-6)
            assertEquals(1.5f, mpvSource.initialPlaybackRate, 1e-6f)
            assertEquals("http://127.0.0.1:41234/crypt/session-1", mpvSource.playbackUrl)
            assertNull(mpvSource.cryptSessionKey)

            // 3. Switch MPV -> Media3 at 245.25s, 1.25x speed, allocating new direct Crypt key
            val switchBackToMedia3 = controller.switchEngine(
                target = PlayerEngineType.MEDIA3,
                currentPositionSeconds = 245.25,
                currentPlaybackRate = 1.25f,
                sourceTransform = { prev, target ->
                    assertEquals(PlayerEngineType.MEDIA3, target)
                    prev.copy(
                        playbackUrl = "openlist-crypt://crypt-key-2",
                        cryptSessionKey = "crypt-key-2",
                    )
                },
            )
            assertEquals(PlayerEngineType.MEDIA3, switchBackToMedia3.actualType)
            assertEquals(1, mpvEngine.releaseCount)
            val media3Engine2 = createdEngines[2]
            val media3Source2 = media3Engine2.preparedSources.single()
            assertEquals(245.25, media3Source2.initialPositionSeconds, 1e-6)
            assertEquals(1.25f, media3Source2.initialPlaybackRate, 1e-6f)
            assertEquals("crypt-key-2", media3Source2.cryptSessionKey)

            // 4. Full controller release unregisters active Crypt direct key & releases active engine
            controller.release()
            assertEquals(1, media3Engine2.releaseCount)
            assertEquals(listOf("crypt-key-1", "crypt-key-2"), releasedCryptKeys)
            assertNull(controller.activeEngine)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mpvFatalErrorAutoDowngradesToMedia3OncePerItemWithoutInfiniteLoop() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val createdEngines = mutableListOf<RecordingFakeEngine>()
            val controller = VideoPlayerEngineController(
                initialEngineType = PlayerEngineType.MPV,
                engineProvider = { requested ->
                    val fake = RecordingFakeEngine(requested)
                    createdEngines += fake
                    EngineCreationResult(engine = fake, actualType = requested, fallbackReason = null)
                },
                scope = scope,
            )

            val ep1Source = PlaybackSource(
                playbackUrl = "https://cdn.example.com/anime/ep01.mkv",
                title = "ep01.mkv",
                isCrypt = false,
                isLocalFile = false,
            )
            controller.prepareSource(
                itemKey = "/anime/ep01.mkv",
                source = ep1Source,
                requestedEngineType = PlayerEngineType.MPV,
            )
            val mpvEngine1 = createdEngines[0]
            assertEquals(PlayerEngineType.MPV, controller.activeEngineType.value)

            // First fatal decoder error on MPV -> auto-downgrade to Media3 carrying position & rate
            val firstDecision = controller.handleEngineErrorWithAutoDowngrade(
                error = EngineError(
                    kind = EngineErrorKind.DECODER_OR_FORMAT,
                    message = "Hardware decoder init failed",
                    isFatalToEngine = true,
                ),
                currentPositionSeconds = 92.5,
                currentPlaybackRate = 1.25f,
            )
            assertEquals(PlaybackFailureAction.AUTO_DOWNGRADE_TO_MEDIA3, firstDecision.action)
            assertEquals(VideoPlayerPolicy.MPV_AUTO_DOWNGRADE_NOTICE, firstDecision.notice)
            assertEquals(1, mpvEngine1.releaseCount)
            assertEquals(PlayerEngineType.MEDIA3, controller.activeEngineType.value)

            val media3Engine = createdEngines[1]
            assertEquals(92.5, media3Engine.preparedSources.single().initialPositionSeconds, 1e-6)
            assertEquals(1.25f, media3Engine.preparedSources.single().initialPlaybackRate, 1e-6f)

            // Manually switch back to MPV on the SAME item without resetting guards
            controller.switchEngine(
                target = PlayerEngineType.MPV,
                currentPositionSeconds = 95.0,
                currentPlaybackRate = 1.25f,
            )
            assertEquals(PlayerEngineType.MPV, controller.activeEngineType.value)

            // Second MPV fatal error on the SAME item must NOT auto-downgrade again (prevents loop)
            val secondDecision = controller.handleEngineErrorWithAutoDowngrade(
                error = EngineError(
                    kind = EngineErrorKind.ENGINE_INIT_FAILED,
                    message = "libmpv init failed again",
                    isFatalToEngine = true,
                ),
                currentPositionSeconds = 95.0,
                currentPlaybackRate = 1.25f,
            )
            assertEquals(PlaybackFailureAction.SHOW_ERROR, secondDecision.action)
            assertEquals(PlayerEngineType.MPV, controller.activeEngineType.value)

            // Moving to a NEW item resets the per-item auto-downgrade guard
            controller.prepareSource(
                itemKey = "/anime/ep02.mkv",
                source = ep1Source.copy(playbackUrl = "https://cdn.example.com/anime/ep02.mkv", title = "ep02.mkv"),
                requestedEngineType = PlayerEngineType.MPV,
                resetItemGuards = true,
            )
            val ep2Decision = controller.handleEngineErrorWithAutoDowngrade(
                error = EngineError(
                    kind = EngineErrorKind.ENGINE_INIT_FAILED,
                    message = "libmpv vo failure",
                    isFatalToEngine = true,
                ),
                currentPositionSeconds = 10.0,
                currentPlaybackRate = 1.0f,
            )
            assertEquals(PlaybackFailureAction.AUTO_DOWNGRADE_TO_MEDIA3, ep2Decision.action)
            assertEquals(PlayerEngineType.MEDIA3, controller.activeEngineType.value)

            controller.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun externalSubtitleFormatsFilterSupportsSrtVttAssSsaOnMedia3AndAddsSupOnMpv() {
        val siblingFiles = listOf(
            "movie.srt",
            "movie.VTT",
            "movie.chs.ass",
            "movie.cht.SSA",
            "movie.bluray.sup",
            "movie.SUP",
            "movie.mkv",
            "cover.jpg",
            "notes.txt",
        )

        val media3Supported = VideoPlayerPolicy.filterExternalSubtitleNames(
            fileNames = siblingFiles,
            engineType = PlayerEngineType.MEDIA3,
        )
        assertEquals(
            listOf("movie.srt", "movie.VTT", "movie.chs.ass", "movie.cht.SSA"),
            media3Supported,
        )
        assertFalse(ExternalSubtitleFormats.isSupported("movie.bluray.sup", PlayerEngineType.MEDIA3))

        val mpvSupported = VideoPlayerPolicy.filterExternalSubtitleNames(
            fileNames = siblingFiles,
            engineType = PlayerEngineType.MPV,
        )
        assertEquals(
            listOf(
                "movie.srt",
                "movie.VTT",
                "movie.chs.ass",
                "movie.cht.SSA",
                "movie.bluray.sup",
                "movie.SUP",
            ),
            mpvSupported,
        )
        assertTrue(ExternalSubtitleFormats.isSupported("movie.bluray.sup", PlayerEngineType.MPV))
    }

    @Test
    fun cryptFilesNeverAllowHlsTranscodeFallbackOrExternalPlayerExport() {
        // Pure policy assertions
        assertFalse(
            VideoPlayerPolicy.canAutoTryHlsTranscode(
                isLocalFile = false,
                isCrypt = true,
                isHlsTranscode = false,
                autoTryTranscodeEnabled = true,
            ),
        )
        assertFalse(
            VideoPlayerPolicy.canAllowExternalPlayerExport(
                isLocalFile = false,
                isCrypt = true,
                externalUrl = "https://openlist.example.com/d/secret.mp4",
            ),
        )
        assertFalse(
            VideoPlayerPolicy.canAllowExternalPlayerExport(
                isLocalFile = true,
                isCrypt = false,
                externalUrl = "file:///storage/emulated/0/offline.mp4",
            ),
        )
        assertTrue(
            VideoPlayerPolicy.canAutoTryHlsTranscode(
                isLocalFile = false,
                isCrypt = false,
                isHlsTranscode = false,
                autoTryTranscodeEnabled = true,
            ),
        )
        assertTrue(
            VideoPlayerPolicy.canAllowExternalPlayerExport(
                isLocalFile = false,
                isCrypt = false,
                externalUrl = "https://openlist.example.com/d/public.mp4",
            ),
        )

        // Controller-level assertions on Media3 with a Crypt source
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = VideoPlayerEngineController(
                initialEngineType = PlayerEngineType.MEDIA3,
                engineProvider = { requested ->
                    EngineCreationResult(
                        engine = RecordingFakeEngine(requested),
                        actualType = requested,
                        fallbackReason = null,
                    )
                },
                scope = scope,
            )

            val cryptSource = PlaybackSource(
                playbackUrl = "openlist-crypt://vault-key",
                title = "encrypted.mkv",
                isCrypt = true,
                isLocalFile = false,
                isHlsTranscode = false,
                cryptSessionKey = "vault-key",
            )
            controller.prepareSource("/vault/encrypted.mkv", cryptSource, PlayerEngineType.MEDIA3)

            val decoderDecision = controller.evaluateEngineError(
                error = EngineError(EngineErrorKind.DECODER_OR_FORMAT, "Unsupported codec"),
                autoTryTranscodeEnabled = true,
            )
            assertEquals(PlaybackFailureAction.SHOW_ERROR, decoderDecision.action)

            val authDecision = controller.evaluateEngineError(
                error = EngineError(EngineErrorKind.NETWORK_AUTH_EXPIRED, "HTTP 403", httpStatusCode = 403),
                autoTryTranscodeEnabled = true,
            )
            assertEquals(PlaybackFailureAction.SHOW_ERROR, authDecision.action)

            // HLS transcode streams must not route to direct /api/fs/get signed-URL refresh (M3)
            val hlsSource = PlaybackSource(
                playbackUrl = "https://cdn.example.com/transcode/master.m3u8",
                title = "video.mkv",
                isCrypt = false,
                isLocalFile = false,
                isHlsTranscode = true,
            )
            controller.prepareSource("/movies/video_hls.mkv", hlsSource, PlayerEngineType.MEDIA3)
            val hlsAuthDecision = controller.evaluateEngineError(
                error = EngineError(EngineErrorKind.NETWORK_AUTH_EXPIRED, "HTTP 403", httpStatusCode = 403),
                autoTryTranscodeEnabled = true,
            )
            assertEquals(PlaybackFailureAction.SHOW_ERROR, hlsAuthDecision.action)

            // Contrast with non-Crypt remote source on Media3: triggers signed-URL refresh on 403 and HLS once on codec error
            val remoteSource = PlaybackSource(
                playbackUrl = "https://cdn.example.com/video.mkv",
                title = "video.mkv",
                isCrypt = false,
                isLocalFile = false,
                isHlsTranscode = false,
            )
            controller.prepareSource("/movies/video.mkv", remoteSource, PlayerEngineType.MEDIA3)

            val remoteAuth = controller.evaluateEngineError(
                error = EngineError(EngineErrorKind.NETWORK_AUTH_EXPIRED, "HTTP 403", httpStatusCode = 403),
                autoTryTranscodeEnabled = true,
            )
            assertEquals(PlaybackFailureAction.REFRESH_SIGNED_URL, remoteAuth.action)

            val firstTranscode = controller.evaluateEngineError(
                error = EngineError(EngineErrorKind.DECODER_OR_FORMAT, "Codec unsupported"),
                autoTryTranscodeEnabled = true,
            )
            assertEquals(PlaybackFailureAction.AUTO_TRY_HLS_TRANSCODE, firstTranscode.action)

            val secondTranscode = controller.evaluateEngineError(
                error = EngineError(EngineErrorKind.DECODER_OR_FORMAT, "Codec unsupported again"),
                autoTryTranscodeEnabled = true,
            )
            assertEquals(PlaybackFailureAction.SHOW_ERROR, secondTranscode.action)

            controller.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun antiDoubleSubtitleRenderOwnerAndGuardrailCacheBudgetPropagation() {
        // Anti-double-subtitle contract
        assertTrue(VideoPlayerPolicy.isComposeSubtitleOverlayActive(SubtitleRenderOwner.COMPOSE_OVERLAY))
        assertFalse(VideoPlayerPolicy.isComposeSubtitleOverlayActive(SubtitleRenderOwner.ENGINE_RENDERED))

        // ResourceGuardrailMonitor policy mapping
        assertFalse(VideoPlayerPolicy.isConstrainedResourcePolicy(ResourcePolicySnapshot()))
        assertTrue(VideoPlayerPolicy.isConstrainedResourcePolicy(ResourcePolicySnapshot(isLowPowerMode = true)))
        assertTrue(VideoPlayerPolicy.isConstrainedResourcePolicy(ResourcePolicySnapshot(isThermallyThrottled = true)))
        assertTrue(VideoPlayerPolicy.isConstrainedResourcePolicy(ResourcePolicySnapshot(isExpensiveNetwork = true)))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val createdEngines = mutableListOf<RecordingFakeEngine>()
            val controller = VideoPlayerEngineController(
                initialEngineType = PlayerEngineType.MEDIA3,
                engineProvider = { requested ->
                    val fake = RecordingFakeEngine(requested)
                    createdEngines += fake
                    EngineCreationResult(engine = fake, actualType = requested, fallbackReason = null)
                },
                scope = scope,
            )

            controller.updateCacheBudget(isConstrainedMode = true)
            controller.prepareSource(
                itemKey = "/videos/demo.mkv",
                source = PlaybackSource(
                    playbackUrl = "https://cdn.example.com/demo.mkv",
                    title = "demo.mkv",
                    isCrypt = false,
                ),
                requestedEngineType = PlayerEngineType.MEDIA3,
            )

            val media3Engine = createdEngines[0]
            assertEquals(listOf(false to true), media3Engine.cacheBudgetCalls)
            assertEquals(SubtitleRenderOwner.COMPOSE_OVERLAY, controller.snapshot.value.subtitleRenderOwner)

            // Selecting an embedded subtitle on Media3 hands render ownership to engine (Compose suppresses)
            controller.selectSubtitleTrack("0:1")
            assertEquals(SubtitleRenderOwner.ENGINE_RENDERED, controller.snapshot.value.subtitleRenderOwner)
            assertFalse(VideoPlayerPolicy.isComposeSubtitleOverlayActive(controller.snapshot.value.subtitleRenderOwner))

            // Clearing embedded subtitle returns ownership to Compose overlay
            controller.selectSubtitleTrack(null)
            assertEquals(SubtitleRenderOwner.COMPOSE_OVERLAY, controller.snapshot.value.subtitleRenderOwner)
            assertTrue(VideoPlayerPolicy.isComposeSubtitleOverlayActive(controller.snapshot.value.subtitleRenderOwner))

            // Switching to MPV carries over constrained cache budget and hands subtitle ownership to libmpv
            controller.switchEngine(
                target = PlayerEngineType.MPV,
                currentPositionSeconds = 42.0,
                currentPlaybackRate = 1.0f,
            )
            val mpvEngine = createdEngines[1]
            assertEquals(listOf(false to true), mpvEngine.cacheBudgetCalls)
            assertEquals(SubtitleRenderOwner.ENGINE_RENDERED, controller.snapshot.value.subtitleRenderOwner)
            assertFalse(VideoPlayerPolicy.isComposeSubtitleOverlayActive(controller.snapshot.value.subtitleRenderOwner))

            // Updating cache budget to unconstrained propagates immediately to active MPV engine
            controller.updateCacheBudget(isConstrainedMode = false)
            assertEquals(listOf(false to true, false to false), mpvEngine.cacheBudgetCalls)

            controller.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun switchEnginePreservesPausedAndPlayingStateAcrossMedia3AndMpv() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val createdEngines = mutableListOf<RecordingFakeEngine>()
            val controller = VideoPlayerEngineController(
                initialEngineType = PlayerEngineType.MEDIA3,
                engineProvider = { requested ->
                    val fake = RecordingFakeEngine(requested)
                    createdEngines += fake
                    EngineCreationResult(engine = fake, actualType = requested, fallbackReason = null)
                },
                scope = scope,
            )

            controller.prepareSource(
                itemKey = "/movies/pause_test.mkv",
                source = PlaybackSource(
                    playbackUrl = "https://cdn.example.com/pause_test.mkv",
                    title = "pause_test.mkv",
                ),
                requestedEngineType = PlayerEngineType.MEDIA3,
            )
            assertTrue(controller.snapshot.value.isPlaying)

            // Pause on Media3, then switch Media3 -> MPV: must stay paused and invoke pause() on MPV
            controller.pause()
            assertFalse(controller.snapshot.value.isPlaying)
            controller.switchEngine(
                target = PlayerEngineType.MPV,
                currentPositionSeconds = 55.0,
                currentPlaybackRate = 1.0f,
            )
            val mpvPaused = createdEngines[1]
            assertEquals(PlayerEngineType.MPV, controller.activeEngineType.value)
            assertEquals(1, mpvPaused.pauseCount)
            assertFalse(controller.snapshot.value.isPlaying)

            // Switch MPV -> Media3 while still paused: must stay paused and invoke pause() on Media3
            controller.switchEngine(
                target = PlayerEngineType.MEDIA3,
                currentPositionSeconds = 55.0,
                currentPlaybackRate = 1.0f,
            )
            val media3Paused = createdEngines[2]
            assertEquals(PlayerEngineType.MEDIA3, controller.activeEngineType.value)
            assertEquals(1, media3Paused.pauseCount)
            assertFalse(controller.snapshot.value.isPlaying)

            // Resume playback and switch Media3 -> MPV -> Media3: must stay playing with zero pause() calls
            controller.play()
            assertTrue(controller.snapshot.value.isPlaying)
            controller.switchEngine(
                target = PlayerEngineType.MPV,
                currentPositionSeconds = 60.0,
                currentPlaybackRate = 1.5f,
            )
            val mpvPlaying = createdEngines[3]
            assertEquals(0, mpvPlaying.pauseCount)
            assertTrue(controller.snapshot.value.isPlaying)

            controller.switchEngine(
                target = PlayerEngineType.MEDIA3,
                currentPositionSeconds = 75.0,
                currentPlaybackRate = 1.5f,
            )
            val media3Playing = createdEngines[4]
            assertEquals(0, media3Playing.pauseCount)
            assertTrue(controller.snapshot.value.isPlaying)

            controller.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun fallbackToMedia3WhenMpvFactoryReturnsNullSimulatingMpvDisabledBuild() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = VideoPlayerEngineController(
                initialEngineType = PlayerEngineType.MPV,
                engineProvider = { requested ->
                    PlaybackEngineFactory.create(
                        requestedType = requested,
                        createMpv = { null },
                        createMedia3 = { RecordingFakeEngine(PlayerEngineType.MEDIA3) },
                    )
                },
                scope = scope,
            )

            val result = controller.prepareSource(
                itemKey = "/videos/sample.mp4",
                source = PlaybackSource(
                    playbackUrl = "https://cdn.example.com/sample.mp4",
                    title = "sample.mp4",
                ),
                requestedEngineType = PlayerEngineType.MPV,
            )

            assertEquals(PlayerEngineType.MEDIA3, result.actualType)
            assertEquals(PlayerEngineType.MEDIA3, controller.activeEngineType.value)
            assertNotNull(result.fallbackReason)

            controller.release()
        } finally {
            scope.cancel()
        }
    }
}
