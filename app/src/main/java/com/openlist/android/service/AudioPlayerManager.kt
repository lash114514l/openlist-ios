package com.openlist.android.service

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.openlist.android.core.util.AppLogger
import com.openlist.android.data.storage.AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Future

data class AudioTrackItem(
    val id: String,
    val serverId: String,
    val serverName: String,
    val path: String,
    val title: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val isEncrypted: Boolean = false,
)

/**
 * Application-wide audio queue and playback coordinator backed by [OpenListAudioService]
 * via [MediaController], with an automatic direct [ExoPlayer] fallback before service binding
 * completes and lock-screen metadata redaction for encrypted tracks.
 */
@OptIn(UnstableApi::class)
class AudioPlayerManager(
    private val context: Context,
    private val appState: AppState,
    private val scope: CoroutineScope,
) {
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _queue = MutableStateFlow<List<AudioTrackItem>>(emptyList())
    val queue: StateFlow<List<AudioTrackItem>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _currentTrack = MutableStateFlow<AudioTrackItem?>(null)
    val currentTrack: StateFlow<AudioTrackItem?> = _currentTrack.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _positionSeconds = MutableStateFlow(0.0)
    val positionSeconds: StateFlow<Double> = _positionSeconds.asStateFlow()

    private val _durationSeconds = MutableStateFlow(0.0)
    val durationSeconds: StateFlow<Double> = _durationSeconds.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _shuffleModeEnabled = MutableStateFlow(false)
    val shuffleModeEnabled: StateFlow<Boolean> = _shuffleModeEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private var mediaController: MediaController? = null
    private var controllerFuture: Future<MediaController>? = null
    private var fallbackPlayer: ExoPlayer? = null
    private var isConnectingController: Boolean = false
    @Volatile
    private var isReleased: Boolean = false
    private var positionTickerJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            _isPlaying.value = playing
            if (playing) {
                startPositionTicker()
            } else {
                stopPositionTicker()
                syncProgressFromActivePlayer()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val active = activePlayer() ?: return
            val idx = active.currentMediaItemIndex
            val tracks = _queue.value
            if (idx in tracks.indices) {
                _currentIndex.value = idx
                _currentTrack.value = tracks[idx]
            }
            syncProgressFromActivePlayer()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _shuffleModeEnabled.value = shuffleModeEnabled
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _repeatMode.value = repeatMode
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                _errorMessage.value = null
                syncProgressFromActivePlayer()
            } else if (playbackState == Player.STATE_ENDED) {
                _isPlaying.value = false
                stopPositionTicker()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _isPlaying.value = false
            stopPositionTicker()
            val msg = error.localizedMessage?.takeIf { it.isNotBlank() } ?: "音频播放失败"
            _errorMessage.value = msg
            AppLogger.e("Audio", "Playback error: $msg (code=${error.errorCode})")
        }
    }

    fun playQueue(tracks: List<AudioTrackItem>, startIndex: Int) {
        if (tracks.isEmpty() || isReleased) return
        val snapshot = tracks.toList()
        val safeIndex = startIndex.coerceIn(0, snapshot.lastIndex)

        runOnMain {
            if (isReleased) return@runOnMain
            _queue.value = snapshot
            _currentIndex.value = safeIndex
            _currentTrack.value = snapshot[safeIndex]
            _positionSeconds.value = 0.0
            _durationSeconds.value = 0.0
            _errorMessage.value = null

            for (track in snapshot) {
                OpenListAudioService.registerHeaders(track.url, track.headers)
            }

            ensureControllerConnecting()
            val player = activePlayer() ?: obtainFallbackPlayer()
            val items = snapshot.map { buildMediaItem(it) }
            player.shuffleModeEnabled = _shuffleModeEnabled.value
            player.repeatMode = _repeatMode.value
            player.setMediaItems(items, safeIndex, 0L)
            player.prepare()
            player.play()
            _isPlaying.value = true
            startPositionTicker()
            AppLogger.i("Audio", "Playing queue size=${snapshot.size} index=$safeIndex")
        }
    }

    fun playIndex(index: Int) {
        runOnMain {
            if (isReleased) return@runOnMain
            val tracks = _queue.value
            if (index !in tracks.indices) return@runOnMain
            val player = activePlayer()
            if (player == null || index >= player.mediaItemCount) {
                playQueue(tracks, index)
                return@runOnMain
            }
            _currentIndex.value = index
            _currentTrack.value = tracks[index]
            _positionSeconds.value = 0.0
            _errorMessage.value = null
            if (player.playbackState == Player.STATE_IDLE) {
                player.prepare()
            }
            player.seekTo(index, 0L)
            player.play()
            startPositionTicker()
        }
    }

    fun togglePlayPause() {
        runOnMain {
            if (isReleased) return@runOnMain
            val player = activePlayer()
            if (player == null) {
                val tracks = _queue.value
                if (tracks.isNotEmpty()) {
                    playQueue(tracks, _currentIndex.value)
                }
                return@runOnMain
            }
            if (player.isPlaying) {
                player.pause()
                _isPlaying.value = false
            } else {
                _errorMessage.value = null
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0L)
                }
                if (player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
                player.play()
                _isPlaying.value = true
                startPositionTicker()
            }
        }
    }

    fun seekTo(seconds: Double) {
        val safeSec = if (seconds.isFinite() && seconds >= 0.0) seconds else 0.0
        runOnMain {
            if (isReleased) return@runOnMain
            val dur = _durationSeconds.value
            val clamped = if (dur > 0.0) safeSec.coerceAtMost(dur) else safeSec
            _positionSeconds.value = clamped
            activePlayer()?.seekTo((clamped * 1000.0).toLong())
        }
    }

    fun next() {
        runOnMain {
            if (isReleased) return@runOnMain
            val tracks = _queue.value
            if (tracks.isEmpty()) return@runOnMain
            val player = activePlayer() ?: return@runOnMain
            if (player.mediaItemCount == 0) return@runOnMain

            _errorMessage.value = null
            if (player.playbackState == Player.STATE_IDLE) {
                player.prepare()
            }

            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.play()
                val idx = player.currentMediaItemIndex
                if (idx in tracks.indices) {
                    _currentIndex.value = idx
                    _currentTrack.value = tracks[idx]
                }
                _positionSeconds.value = 0.0
                startPositionTicker()
            } else {
                val nextIdx = _currentIndex.value + 1
                if (nextIdx in tracks.indices && nextIdx < player.mediaItemCount) {
                    _currentIndex.value = nextIdx
                    _currentTrack.value = tracks[nextIdx]
                    _positionSeconds.value = 0.0
                    player.seekTo(nextIdx, 0L)
                    player.play()
                    startPositionTicker()
                }
            }
        }
    }

    fun previous() {
        runOnMain {
            if (isReleased) return@runOnMain
            val player = activePlayer()
            val currentPosMs = player?.currentPosition?.coerceAtLeast(0L)
                ?: (_positionSeconds.value * 1000.0).toLong()
            if (currentPosMs > 3000L) {
                _positionSeconds.value = 0.0
                player?.seekTo(0L)
                return@runOnMain
            }

            val tracks = _queue.value
            if (tracks.isEmpty() || player == null || player.mediaItemCount == 0) return@runOnMain

            _errorMessage.value = null
            if (player.playbackState == Player.STATE_IDLE) {
                player.prepare()
            }

            if (player.hasPreviousMediaItem()) {
                player.seekToPreviousMediaItem()
                player.play()
                val idx = player.currentMediaItemIndex
                if (idx in tracks.indices) {
                    _currentIndex.value = idx
                    _currentTrack.value = tracks[idx]
                }
                _positionSeconds.value = 0.0
                startPositionTicker()
            } else {
                val prevIdx = _currentIndex.value - 1
                if (prevIdx in tracks.indices && prevIdx < player.mediaItemCount) {
                    _currentIndex.value = prevIdx
                    _currentTrack.value = tracks[prevIdx]
                    _positionSeconds.value = 0.0
                    player.seekTo(prevIdx, 0L)
                    player.play()
                    startPositionTicker()
                }
            }
        }
    }

    fun toggleShuffle() {
        setShuffleModeEnabled(!_shuffleModeEnabled.value)
    }

    fun setShuffleModeEnabled(enabled: Boolean) {
        runOnMain {
            if (isReleased) return@runOnMain
            _shuffleModeEnabled.value = enabled
            activePlayer()?.shuffleModeEnabled = enabled
        }
    }

    fun cycleRepeatMode() {
        val nextMode = when (_repeatMode.value) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        setRepeatMode(nextMode)
    }

    fun setRepeatMode(mode: Int) {
        val safeMode = when (mode) {
            Player.REPEAT_MODE_ONE,
            Player.REPEAT_MODE_ALL,
            -> mode
            else -> Player.REPEAT_MODE_OFF
        }
        runOnMain {
            if (isReleased) return@runOnMain
            _repeatMode.value = safeMode
            activePlayer()?.repeatMode = safeMode
        }
    }

    fun stop() {
        runOnMain {
            stopPositionTicker()
            _queue.value = emptyList()
            _currentIndex.value = 0
            _currentTrack.value = null
            _isPlaying.value = false
            _positionSeconds.value = 0.0
            _durationSeconds.value = 0.0
            _errorMessage.value = null
            OpenListAudioService.clearHeaders()
            activePlayer()?.let { player ->
                player.stop()
                player.clearMediaItems()
            }
        }
    }

    fun suspendForExternalPlayback() {
        runOnMain {
            stopPositionTicker()
            _isPlaying.value = false
            activePlayer()?.pause()
        }
    }

    fun refreshNowPlayingPrivacy() {
        runOnMain {
            if (isReleased) return@runOnMain
            val tracks = _queue.value
            if (tracks.isEmpty()) return@runOnMain
            val player = activePlayer() ?: return@runOnMain
            val count = minOf(tracks.size, player.mediaItemCount)
            for (idx in 0 until count) {
                val track = tracks[idx]
                if (!track.isEncrypted) continue
                val updated = buildMediaItem(track)
                val existing = runCatching { player.getMediaItemAt(idx) }.getOrNull()
                if (existing != null &&
                    existing.mediaId == updated.mediaId &&
                    existing.mediaMetadata.title == updated.mediaMetadata.title &&
                    existing.mediaMetadata.artist == updated.mediaMetadata.artist
                ) {
                    continue
                }
                runCatching { player.replaceMediaItem(idx, updated) }
            }
        }
    }

    fun release() {
        isReleased = true
        runOnMain {
            stopPositionTicker()
            OpenListAudioService.clearHeaders()
            isConnectingController = false
            controllerFuture?.let { future ->
                runCatching { MediaController.releaseFuture(future) }
            }
            controllerFuture = null
            mediaController?.let { controller ->
                controller.removeListener(playerListener)
                controller.release()
            }
            mediaController = null
            fallbackPlayer?.let { exo ->
                exo.removeListener(playerListener)
                exo.release()
            }
            fallbackPlayer = null
        }
    }

    private fun buildMediaItem(track: AudioTrackItem): MediaItem {
        val redact = track.isEncrypted && appState.settings.value.redactEncryptedNowPlaying
        val displayTitle = if (redact) "加密音频" else track.title
        val displayArtist = if (redact) "OpenList 加密盘" else track.serverName
        val safeMediaId = resolveMediaId(track)
        val metadata = MediaMetadata.Builder()
            .setTitle(displayTitle)
            .setArtist(displayArtist)
            .build()
        return MediaItem.Builder()
            .setMediaId(safeMediaId)
            .setUri(track.url)
            .setMediaMetadata(metadata)
            .build()
    }

    internal fun resolveMediaId(track: AudioTrackItem): String =
        if (track.isEncrypted) {
            "crypt:${DiskImageCache.sha256Hex("${track.serverId}|${track.path}")}"
        } else {
            track.id
        }

    private fun activePlayer(): Player? = mediaController ?: fallbackPlayer

    private fun obtainFallbackPlayer(): ExoPlayer {
        fallbackPlayer?.let { return it }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val httpFactory = OkHttpDataSource.Factory(OpenListAudioService.buildHeaderInjectingClient())
        val dsFactory = DefaultDataSource.Factory(appContext, httpFactory)
        val created = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        created.shuffleModeEnabled = _shuffleModeEnabled.value
        created.repeatMode = _repeatMode.value
        created.addListener(playerListener)
        fallbackPlayer = created
        return created
    }

    private fun ensureControllerConnecting() {
        if (isReleased || mediaController != null || isConnectingController) return
        isConnectingController = true
        try {
            val sessionToken = SessionToken(
                appContext,
                ComponentName(appContext, OpenListAudioService::class.java),
            )
            val future = MediaController.Builder(appContext, sessionToken).buildAsync()
            controllerFuture = future
            future.addListener(
                {
                    isConnectingController = false
                    if (controllerFuture === future) {
                        controllerFuture = null
                    }
                    val controller = runCatching { future.get() }.getOrNull() ?: return@addListener
                    if (isReleased) {
                        runCatching { controller.release() }
                        return@addListener
                    }
                    adoptMediaController(controller)
                },
                ContextCompat.getMainExecutor(appContext),
            )
        } catch (ex: Exception) {
            isConnectingController = false
            controllerFuture = null
            AppLogger.w("Audio", "MediaController connection setup failed: ${ex.message}")
        }
    }

    private fun adoptMediaController(controller: MediaController) {
        if (isReleased) {
            runCatching { controller.release() }
            return
        }
        val oldFallback = fallbackPlayer
        mediaController = controller
        controller.addListener(playerListener)
        controller.shuffleModeEnabled = _shuffleModeEnabled.value
        controller.repeatMode = _repeatMode.value

        if (oldFallback != null) {
            val tracks = _queue.value
            val wasPlaying = oldFallback.isPlaying || oldFallback.playWhenReady
            val index = oldFallback.currentMediaItemIndex.coerceIn(0, maxOf(0, tracks.lastIndex))
            val posMs = oldFallback.currentPosition.coerceAtLeast(0L)

            oldFallback.removeListener(playerListener)
            oldFallback.stop()
            oldFallback.release()
            fallbackPlayer = null

            if (tracks.isNotEmpty()) {
                val items = tracks.map { buildMediaItem(it) }
                controller.setMediaItems(items, index, posMs)
                controller.prepare()
                if (wasPlaying) {
                    controller.play()
                    startPositionTicker()
                }
            }
        }
    }

    private fun startPositionTicker() {
        if (isReleased || positionTickerJob?.isActive == true) return
        positionTickerJob = scope.launch(Dispatchers.Main.immediate) {
            while (isActive && !isReleased) {
                syncProgressFromActivePlayer()
                delay(500L)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    private fun syncProgressFromActivePlayer() {
        val player = activePlayer() ?: return
        val posMs = player.currentPosition
        if (posMs >= 0L) {
            _positionSeconds.value = posMs.toDouble() / 1000.0
        }
        val durMs = player.duration
        if (durMs != C.TIME_UNSET && durMs > 0L) {
            _durationSeconds.value = durMs.toDouble() / 1000.0
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
