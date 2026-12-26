package com.openlist.android.player.engine

import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.openlist.android.core.ucdp.CryptDirectSessionRegistry
import com.openlist.android.core.ucdp.CryptFileSession
import com.openlist.android.core.ucdp.CryptMediaDataSourceFactory
import com.openlist.android.core.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.Locale

/**
 * [VideoPlaybackEngine] backed by Jetpack Media3 [ExoPlayer], supporting zero-loopback
 * `openlist-crypt://` streaming via [CryptMediaDataSource] with automatic fallback to
 * [DefaultDataSource] + [OkHttpDataSource] for HTTP/HTTPS/HLS/local/proxy URLs.
 */
@OptIn(UnstableApi::class)
class Media3PlaybackEngine(
    context: Context,
    okHttpClient: OkHttpClient,
    private val cryptSessionProvider: (Uri) -> CryptFileSession? = CryptDirectSessionRegistry::resolve,
    userAgent: String = MpvConfigBuilder.DEFAULT_USER_AGENT,
    coroutineScope: CoroutineScope? = null,
) : VideoPlaybackEngine {

    private val appContext: Context = context.applicationContext ?: context
    private val engineScope: CoroutineScope = CoroutineScope(
        SupervisorJob(coroutineScope?.coroutineContext?.get(Job)) + Dispatchers.Main.immediate,
    )

    override val engineType: PlayerEngineType = PlayerEngineType.MEDIA3

    override val capabilities: EngineCapabilities = EngineCapabilities(
        supportsEmbeddedAudioTracks = true,
        supportsEmbeddedSubtitles = true,
        supportsAssEffects = false,
        supportsPgsBitmaps = false,
        supportsExternalSubtitleAttachments = false,
        supportsDirectCryptDataSource = true,
        supportsPipSurfaceView = true,
    )

    private val _state = MutableStateFlow(
        PlaybackSnapshot(
            engineType = PlayerEngineType.MEDIA3,
            subtitleRenderOwner = SubtitleRenderOwner.COMPOSE_OVERLAY,
        ),
    )
    override val state: StateFlow<PlaybackSnapshot> = _state.asStateFlow()

    private val _aspectMode = MutableStateFlow(VideoAspectMode.FIT)

    val exoPlayer: ExoPlayer

    @Volatile
    private var released: Boolean = false
    private var progressJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (released) return
            _state.update { it.copy(isPlaying = isPlaying) }
            syncPlaybackProgress()
            if (isPlaying) {
                ensureProgressPollerRunning()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (released) return
            val isBuffering = playbackState == Player.STATE_BUFFERING
            val hasEnded = playbackState == Player.STATE_ENDED
            _state.update { current ->
                current.copy(
                    isBuffering = isBuffering,
                    hasEnded = hasEnded,
                )
            }
            syncPlaybackProgress()
            if (isBuffering || exoPlayer.isPlaying || exoPlayer.playWhenReady) {
                ensureProgressPollerRunning()
            }
            if (hasEnded || playbackState == Player.STATE_IDLE) {
                stopProgressPoller()
            }
        }

        override fun onRenderedFirstFrame() {
            if (released) return
            _state.update { it.copy(hasLoadedFirstFrame = true) }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (released) return
            if (videoSize.width > 0 && videoSize.height > 0) {
                _state.update {
                    it.copy(
                        videoWidth = videoSize.width,
                        videoHeight = videoSize.height,
                    )
                }
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            if (released) return
            _state.update { it.copy(playbackRate = playbackParameters.speed) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (released) return
            updateTracksFromMedia3(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (released) return
            val classified = classifyPlaybackError(error)
            AppLogger.w(
                "Media3Engine",
                "Playback error (${error.errorCodeName}, kind=${classified.kind}): ${classified.message}",
            )
            stopProgressPoller()
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    error = classified,
                )
            }
        }
    }

    init {
        val cryptFactory = CryptMediaDataSourceFactory(cryptSessionProvider)
        val okHttpFactory = OkHttpDataSource.Factory(okHttpClient).setUserAgent(userAgent)
        val fallbackFactory = DefaultDataSource.Factory(appContext, okHttpFactory)
        val compositeDataSourceFactory = CompositeMedia3DataSourceFactory(
            cryptFactory = cryptFactory,
            fallbackFactory = fallbackFactory,
        )

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        exoPlayer = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(compositeDataSourceFactory))
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        // Default to Compose overlay subtitle ownership until an embedded track is explicitly chosen.
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()

        exoPlayer.addListener(playerListener)
    }

    override fun prepare(source: PlaybackSource) {
        if (released) return

        val resolvedUriString = resolveTargetUri(source)
        val clampedRate = source.initialPlaybackRate.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1.0f
        val startPositionMs = if (source.initialPositionSeconds.isFinite() && source.initialPositionSeconds > 0.0) {
            (source.initialPositionSeconds * 1000.0).toLong()
        } else {
            0L
        }

        // Reset per-item track overrides and default subtitle ownership to Compose overlay.
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()

        _state.value = PlaybackSnapshot(
            engineType = PlayerEngineType.MEDIA3,
            isPlaying = false,
            isBuffering = true,
            hasEnded = false,
            hasLoadedFirstFrame = false,
            positionSeconds = startPositionMs / 1000.0,
            durationSeconds = 0.0,
            bufferedRatio = 0f,
            playbackRate = clampedRate,
            videoWidth = 0,
            videoHeight = 0,
            subtitleRenderOwner = SubtitleRenderOwner.COMPOSE_OVERLAY,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            activeAudioTrackId = null,
            activeSubtitleTrackId = null,
            error = null,
        )

        val mediaItemBuilder = MediaItem.Builder()
            .setUri(resolvedUriString)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(source.title)
                    .build(),
            )

        val explicitMime = source.mimeType?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitMime != null) {
            mediaItemBuilder.setMimeType(explicitMime)
        } else if (source.isHlsTranscode) {
            mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }

        val mediaItem = mediaItemBuilder.build()
        exoPlayer.setPlaybackSpeed(clampedRate)
        if (startPositionMs > 0L) {
            exoPlayer.setMediaItem(mediaItem, startPositionMs)
        } else {
            exoPlayer.setMediaItem(mediaItem)
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        ensureProgressPollerRunning()
    }

    override fun play() {
        if (released) return
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0L)
        }
        exoPlayer.play()
        ensureProgressPollerRunning()
    }

    override fun pause() {
        if (released) return
        exoPlayer.pause()
        syncPlaybackProgress()
    }

    override fun seekTo(positionSeconds: Double) {
        if (released) return
        val safeSec = if (positionSeconds.isFinite()) positionSeconds.coerceAtLeast(0.0) else 0.0
        val targetMs = (safeSec * 1000.0).toLong()
        exoPlayer.seekTo(targetMs)
        _state.update { current ->
            current.copy(
                positionSeconds = safeSec,
                hasEnded = false,
            )
        }
    }

    override fun setPlaybackRate(rate: Float) {
        if (released) return
        val clamped = if (rate.isFinite()) rate.coerceIn(0.25f, 4.0f) else 1.0f
        exoPlayer.setPlaybackSpeed(clamped)
        _state.update { it.copy(playbackRate = clamped) }
    }

    override fun setAspectMode(mode: VideoAspectMode) {
        _aspectMode.value = mode
    }

    override fun selectAudioTrack(trackId: String) {
        if (released) return
        val parsed = parseTrackId(trackId) ?: return
        val group = exoPlayer.currentTracks.groups.getOrNull(parsed.first) ?: return
        if (group.type != C.TRACK_TYPE_AUDIO || parsed.second !in 0 until group.length) return

        val params = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, parsed.second))
            .build()
        exoPlayer.trackSelectionParameters = params

        _state.update { current ->
            current.copy(
                activeAudioTrackId = trackId,
                audioTracks = current.audioTracks.map { it.copy(isSelected = it.id == trackId) },
            )
        }
    }

    override fun selectSubtitleTrack(trackId: String?) {
        if (released) return
        if (trackId == null) {
            val params = exoPlayer.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            exoPlayer.trackSelectionParameters = params
            _state.update { current ->
                current.copy(
                    subtitleRenderOwner = SubtitleRenderOwner.COMPOSE_OVERLAY,
                    activeSubtitleTrackId = null,
                    subtitleTracks = current.subtitleTracks.map { it.copy(isSelected = false) },
                )
            }
            return
        }

        val parsed = parseTrackId(trackId) ?: return
        val group = exoPlayer.currentTracks.groups.getOrNull(parsed.first) ?: return
        if (group.type != C.TRACK_TYPE_TEXT || parsed.second !in 0 until group.length) return

        val params = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, parsed.second))
            .build()
        exoPlayer.trackSelectionParameters = params

        _state.update { current ->
            current.copy(
                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                activeSubtitleTrackId = trackId,
                subtitleTracks = current.subtitleTracks.map { it.copy(isSelected = it.id == trackId) },
            )
        }
    }

    override fun attachExternalSubtitle(urlOrPath: String, title: String?) {
        if (released) return
        // Media3 uses Compose overlay for external text subtitles; ensure embedded text rendering
        // is disabled to guarantee zero double-subtitle rendering.
        selectSubtitleTrack(null)
    }

    override fun clearExternalSubtitles() {
        // External subtitles are rendered by Compose overlay for Media3; nothing to clear in ExoPlayer.
    }

    override fun updateCacheBudget(isCrypt: Boolean, isConstrainedMode: Boolean) {
        // Media3 load control and CryptMediaDataSource buffer sizing are fixed at player setup.
    }

    override fun release() {
        if (released) return
        released = true
        stopProgressPoller()
        engineScope.cancel()
        runCatching { exoPlayer.removeListener(playerListener) }
        runCatching { exoPlayer.release() }
    }

    @Composable
    override fun VideoSurface(aspectMode: VideoAspectMode, modifier: Modifier) {
        val snapshot by state.collectAsState()
        val targetResizeMode = resizeModeFor(aspectMode)
        val showEngineSubtitles = snapshot.subtitleRenderOwner == SubtitleRenderOwner.ENGINE_RENDERED
        val hostedViewHolder = remember(this) { arrayOfNulls<PlayerView>(1) }

        DisposableEffect(this) {
            onDispose {
                hostedViewHolder[0]?.player = null
                hostedViewHolder[0] = null
            }
        }

        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    resizeMode = targetResizeMode
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    subtitleView?.visibility = if (showEngineSubtitles) View.VISIBLE else View.GONE
                    hostedViewHolder[0] = this
                }
            },
            update = { playerView ->
                hostedViewHolder[0] = playerView
                if (!released && playerView.player !== exoPlayer) {
                    playerView.player = exoPlayer
                }
                if (playerView.resizeMode != targetResizeMode) {
                    playerView.resizeMode = targetResizeMode
                }
                val desiredSubVisibility = if (showEngineSubtitles) View.VISIBLE else View.GONE
                if (playerView.subtitleView?.visibility != desiredSubVisibility) {
                    playerView.subtitleView?.visibility = desiredSubVisibility
                }
            },
            modifier = modifier,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Internal helpers
    // ---------------------------------------------------------------------------------------------

    private fun resolveTargetUri(source: PlaybackSource): String {
        val rawUrl = source.playbackUrl.trim()
        if (rawUrl.startsWith("${CryptDirectSessionRegistry.SCHEME}://", ignoreCase = true)) {
            return rawUrl
        }
        val cryptKey = source.cryptSessionKey?.trim()?.takeIf { it.isNotEmpty() }
        if (source.isCrypt && cryptKey != null && CryptDirectSessionRegistry.resolveKey(cryptKey) != null) {
            return CryptDirectSessionRegistry.buildUriString(cryptKey)
        }
        return rawUrl
    }

    private fun ensureProgressPollerRunning() {
        if (released) return
        if (progressJob?.isActive == true) return
        progressJob = engineScope.launch {
            while (isActive && !released) {
                syncPlaybackProgress()
                val playbackState = exoPlayer.playbackState
                val active = exoPlayer.isPlaying ||
                    playbackState == Player.STATE_BUFFERING ||
                    (exoPlayer.playWhenReady && playbackState == Player.STATE_READY)
                if (!active) {
                    break
                }
                delay(PROGRESS_POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopProgressPoller() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun syncPlaybackProgress() {
        if (released) return
        val durMs = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val posMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        val bufMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)

        val posSeconds = posMs / 1000.0
        val durSeconds = durMs / 1000.0
        val bufferedRatio = if (durMs > 0L) {
            (bufMs.coerceIn(0L, durMs).toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        _state.update { current ->
            if (current.positionSeconds == posSeconds &&
                current.durationSeconds == durSeconds &&
                current.bufferedRatio == bufferedRatio
            ) {
                current
            } else {
                current.copy(
                    positionSeconds = posSeconds,
                    durationSeconds = durSeconds,
                    bufferedRatio = bufferedRatio,
                )
            }
        }
    }

    private fun updateTracksFromMedia3(tracks: Tracks) {
        val audioList = ArrayList<MediaTrackInfo>()
        val subtitleList = ArrayList<MediaTrackInfo>()
        var activeAudioId: String? = null
        var activeSubId: String? = null

        val textDisabled = exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)

        tracks.groups.forEachIndexed { groupIndex, group ->
            val kind = when (group.type) {
                C.TRACK_TYPE_AUDIO -> MediaTrackKind.AUDIO
                C.TRACK_TYPE_TEXT -> MediaTrackKind.SUBTITLE
                else -> return@forEachIndexed
            }

            for (trackIndex in 0 until group.length) {
                val format = group.getTrackFormat(trackIndex)
                val trackId = "$groupIndex:$trackIndex"
                val language = format.language
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals(C.LANGUAGE_UNDETERMINED, ignoreCase = true) }
                val codec = readableCodecName(format.sampleMimeType, format.codecs)
                val isSelected = if (kind == MediaTrackKind.SUBTITLE && textDisabled) {
                    false
                } else {
                    group.isTrackSelected(trackIndex)
                }
                val isDefault = (format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0
                val isForced = (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0

                val fallbackNumber = if (kind == MediaTrackKind.AUDIO) {
                    audioList.size + 1
                } else {
                    subtitleList.size + 1
                }
                val label = buildReadableTrackLabel(
                    format = format,
                    language = language,
                    codec = codec,
                    kind = kind,
                    fallbackIndex = fallbackNumber,
                )

                val info = MediaTrackInfo(
                    id = trackId,
                    kind = kind,
                    label = label,
                    language = language,
                    codec = codec,
                    isSelected = isSelected,
                    isExternal = false,
                    isForced = isForced,
                    isDefault = isDefault,
                )

                if (kind == MediaTrackKind.AUDIO) {
                    audioList.add(info)
                    if (isSelected) {
                        activeAudioId = trackId
                    }
                } else {
                    subtitleList.add(info)
                    if (isSelected) {
                        activeSubId = trackId
                    }
                }
            }
        }

        val owner = if (!textDisabled && activeSubId != null) {
            SubtitleRenderOwner.ENGINE_RENDERED
        } else {
            SubtitleRenderOwner.COMPOSE_OVERLAY
        }

        _state.update { current ->
            current.copy(
                audioTracks = audioList,
                subtitleTracks = subtitleList,
                activeAudioTrackId = activeAudioId,
                activeSubtitleTrackId = if (owner == SubtitleRenderOwner.ENGINE_RENDERED) activeSubId else null,
                subtitleRenderOwner = owner,
            )
        }
    }

    /**
     * Routes `openlist-crypt://` URIs to [CryptMediaDataSource] and all other URIs (HTTP, HTTPS,
     * HLS, `127.0.0.1` loopback proxy fallback, local files, `content://`) to [DefaultDataSource].
     */
    private class CompositeMedia3DataSourceFactory(
        private val cryptFactory: DataSource.Factory,
        private val fallbackFactory: DataSource.Factory,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = RoutingDataSource(cryptFactory, fallbackFactory)
    }

    private class RoutingDataSource(
        private val cryptFactory: DataSource.Factory,
        private val fallbackFactory: DataSource.Factory,
    ) : DataSource {
        private val transferListeners = ArrayList<TransferListener>()
        private var activeDelegate: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners.add(transferListener)
            activeDelegate?.addTransferListener(transferListener)
        }

        @Throws(IOException::class)
        override fun open(dataSpec: DataSpec): Long {
            activeDelegate?.let { prev ->
                activeDelegate = null
                runCatching { prev.close() }
            }
            val isCryptDirect = dataSpec.uri.scheme.equals(
                CryptDirectSessionRegistry.SCHEME,
                ignoreCase = true,
            )
            val delegate = if (isCryptDirect) {
                cryptFactory.createDataSource()
            } else {
                fallbackFactory.createDataSource()
            }
            for (listener in transferListeners) {
                delegate.addTransferListener(listener)
            }
            activeDelegate = delegate
            return delegate.open(dataSpec)
        }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            return activeDelegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        }

        override fun getUri(): Uri? = activeDelegate?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            activeDelegate?.responseHeaders ?: emptyMap()

        @Throws(IOException::class)
        override fun close() {
            val delegate = activeDelegate
            activeDelegate = null
            delegate?.close()
        }
    }

    companion object {
        private const val PROGRESS_POLL_INTERVAL_MS: Long = 250L
        private val AUTH_EXPIRED_HTTP_CODES: Set<Int> = setOf(401, 403, 410)

        internal fun resizeModeFor(aspectMode: VideoAspectMode): Int = when (aspectMode) {
            VideoAspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            VideoAspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }

        internal fun parseTrackId(trackId: String): Pair<Int, Int>? {
            val colonIdx = trackId.indexOf(':')
            if (colonIdx <= 0 || colonIdx >= trackId.lastIndex) return null
            val groupIdx = trackId.substring(0, colonIdx).toIntOrNull() ?: return null
            val trackIdx = trackId.substring(colonIdx + 1).toIntOrNull() ?: return null
            if (groupIdx < 0 || trackIdx < 0) return null
            return groupIdx to trackIdx
        }

        internal fun classifyPlaybackError(error: PlaybackException): EngineError {
            var cursor: Throwable? = error
            var depth = 0
            while (cursor != null && depth < 8) {
                if (cursor is HttpDataSource.InvalidResponseCodeException) {
                    val code = cursor.responseCode
                    val kind = if (code in AUTH_EXPIRED_HTTP_CODES) {
                        EngineErrorKind.NETWORK_AUTH_EXPIRED
                    } else {
                        EngineErrorKind.NETWORK_IO
                    }
                    return EngineError(
                        kind = kind,
                        message = "HTTP $code (${error.errorCodeName})",
                        httpStatusCode = code,
                        isFatalToEngine = false,
                    )
                }
                if (cursor is HttpDataSource.InvalidContentTypeException) {
                    val ct = cursor.contentType.lowercase(Locale.ROOT)
                    val kind = if (ct.startsWith("text/html")) {
                        EngineErrorKind.NETWORK_AUTH_EXPIRED
                    } else {
                        EngineErrorKind.NETWORK_IO
                    }
                    return EngineError(
                        kind = kind,
                        message = "Invalid media content type: ${cursor.contentType}",
                        httpStatusCode = null,
                        isFatalToEngine = false,
                    )
                }
                cursor = cursor.cause
                depth++
            }

            val code = error.errorCode
            val message = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.errorCodeName
            return when (code) {
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                -> EngineError(
                    kind = EngineErrorKind.NETWORK_IO,
                    message = message,
                    isFatalToEngine = false,
                )

                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                -> EngineError(
                    kind = EngineErrorKind.DECODER_OR_FORMAT,
                    message = message,
                    isFatalToEngine = false,
                )

                else -> {
                    val hasIoCause = generateSequence(error.cause) { it.cause }
                        .take(8)
                        .any { it is IOException || it is HttpDataSource.HttpDataSourceException }
                    EngineError(
                        kind = if (hasIoCause) EngineErrorKind.NETWORK_IO else EngineErrorKind.UNKNOWN,
                        message = message,
                        isFatalToEngine = false,
                    )
                }
            }
        }

        private fun readableCodecName(sampleMimeType: String?, codecs: String?): String? {
            val mime = sampleMimeType?.lowercase(Locale.ROOT)
            return when (mime) {
                MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_MPEG -> "MP3"
                MimeTypes.AUDIO_AC3 -> "AC-3"
                MimeTypes.AUDIO_E_AC3 -> "E-AC-3"
                MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3 Atmos"
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"
                MimeTypes.AUDIO_DTS -> "DTS"
                MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
                MimeTypes.AUDIO_FLAC -> "FLAC"
                MimeTypes.AUDIO_OPUS -> "Opus"
                MimeTypes.AUDIO_VORBIS -> "Vorbis"
                MimeTypes.AUDIO_ALAC -> "ALAC"
                MimeTypes.AUDIO_RAW -> "PCM"
                MimeTypes.APPLICATION_SUBRIP -> "SRT"
                MimeTypes.TEXT_VTT -> "WebVTT"
                MimeTypes.TEXT_SSA -> "ASS/SSA"
                MimeTypes.APPLICATION_PGS -> "PGS"
                MimeTypes.APPLICATION_VOBSUB -> "VobSub"
                MimeTypes.APPLICATION_TTML -> "TTML"
                MimeTypes.APPLICATION_TX3G -> "TX3G"
                MimeTypes.APPLICATION_CEA608 -> "CEA-608"
                MimeTypes.APPLICATION_CEA708 -> "CEA-708"
                else -> {
                    val fromMime = mime?.substringAfter('/', "")?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
                    fromMime ?: codecs?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
                }
            }
        }

        private fun buildReadableTrackLabel(
            format: Format,
            language: String?,
            codec: String?,
            kind: MediaTrackKind,
            fallbackIndex: Int,
        ): String {
            val parts = ArrayList<String>(4)
            val explicitLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
            if (explicitLabel != null) {
                parts.add(explicitLabel)
            }
            if (language != null) {
                val langDisplay = runCatching {
                    Locale.forLanguageTag(language).getDisplayLanguage(Locale.getDefault())
                }.getOrNull()?.takeIf { it.isNotBlank() && !it.equals(language, ignoreCase = true) }
                    ?: language.uppercase(Locale.ROOT)
                if (explicitLabel == null || !explicitLabel.contains(langDisplay, ignoreCase = true)) {
                    parts.add(langDisplay)
                }
            }
            if (codec != null) {
                parts.add(codec)
            }
            if (kind == MediaTrackKind.AUDIO && format.channelCount > 0) {
                val chLabel = when (format.channelCount) {
                    1 -> "Mono"
                    2 -> "Stereo"
                    6 -> "5.1"
                    8 -> "7.1"
                    else -> "${format.channelCount}ch"
                }
                parts.add(chLabel)
            }
            if (parts.isEmpty()) {
                return if (kind == MediaTrackKind.AUDIO) "音轨 #$fallbackIndex" else "内嵌字幕 #$fallbackIndex"
            }
            return parts.joinToString(" · ")
        }
    }
}
