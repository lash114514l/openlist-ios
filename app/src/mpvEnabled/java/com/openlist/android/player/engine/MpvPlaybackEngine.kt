package com.openlist.android.player.engine

import android.content.Context
import android.os.Looper
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.openlist.android.core.util.AppLogger
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class MpvPlaybackEngine(
    context: Context,
    private val launchOptions: MpvLaunchOptions,
) : VideoPlaybackEngine {

    override val engineType: PlayerEngineType = PlayerEngineType.MPV

    override val capabilities: EngineCapabilities = EngineCapabilities(
        supportsEmbeddedAudioTracks = true,
        supportsEmbeddedSubtitles = true,
        supportsAssEffects = true,
        supportsPgsBitmaps = true,
        supportsExternalSubtitleAttachments = true,
        supportsDirectCryptDataSource = false,
        supportsPipSurfaceView = true,
    )

    private val _state = MutableStateFlow(
        PlaybackSnapshot(
            engineType = PlayerEngineType.MPV,
            subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
        ),
    )
    override val state: StateFlow<PlaybackSnapshot> = _state.asStateFlow()

    private val appContext: Context = context.applicationContext
    private val preferredVo: String = if (launchOptions.useGpuNext) "gpu-next" else "gpu"
    private val surfaceHolder = MpvSurfaceHolder(preferredVo = preferredVo)

    private val eventDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val ioDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val engineScope = CoroutineScope(SupervisorJob() + eventDispatcher)
    private val mpvOpLock = Any()

    private val destroyed = AtomicBoolean(false)
    private val loadGeneration = AtomicLong(0L)

    @Volatile
    private var mpv: MPVLib? = null

    @Volatile
    private var initError: EngineError? = null

    @Volatile
    private var currentIsCrypt: Boolean = launchOptions.isCrypt

    @Volatile
    private var currentConstrainedMode: Boolean = launchOptions.isConstrainedMode

    // Mutable playback tracking confined to eventDispatcher
    private var isPaused: Boolean = false
    private var isPausedForCache: Boolean = false
    private var isEofReached: Boolean = false
    private var hasActiveOrLoadingFile: Boolean = false
    private var hasLoadedCurrentFile: Boolean = false
    private var replacingFile: Boolean = false
    private var lastDemuxerCacheTime: Double = 0.0
    private var currentAid: String? = null
    private var currentSid: String? = null
    private var recentClassifiedError: ClassifiedMpvLogError? = null
    private var lastRedactedErrorMessage: String? = null

    val isInitialized: Boolean
        get() = mpv != null && initError == null && !destroyed.get()

    private val logObserver = object : MPVLib.LogObserver {
        override fun logMessage(prefix: String, level: Int, text: String) {
            if (destroyed.get()) return
            val isErrorOrFatal = level == MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR ||
                level == MPVLib.MpvLogLevel.MPV_LOG_LEVEL_FATAL
            val isWarn = level == MPVLib.MpvLogLevel.MPV_LOG_LEVEL_WARN
            if (!isErrorOrFatal && !isWarn) return

            val redacted = MpvLogErrorClassifier.redactSensitiveUrls(text.trim())
            if (redacted.isEmpty()) return
            val classified = MpvLogErrorClassifier.classify(redacted)

            // Only forward ERROR/FATAL to AppLogger after URL redaction; inspect WARN solely for HTTP auth-expiry capture.
            if (!isErrorOrFatal && classified?.kind != EngineErrorKind.NETWORK_AUTH_EXPIRED) {
                return
            }

            val gen = loadGeneration.get()
            engineScope.launch {
                if (gen == loadGeneration.get()) {
                    if (isErrorOrFatal) {
                        lastRedactedErrorMessage = redacted
                    }
                    if (classified != null && shouldReplaceClassifiedError(recentClassifiedError, classified)) {
                        recentClassifiedError = classified
                    }
                }
                if (isErrorOrFatal) {
                    AppLogger.e(LOG_CATEGORY, "[$prefix] $redacted")
                }
            }
        }
    }

    private val eventObserver = object : MPVLib.EventObserver {
        override fun eventProperty(property: String) {
            if (destroyed.get()) return
            engineScope.launch {
                when (property) {
                    "aid" -> currentAid = null
                    "sid" -> currentSid = null
                }
            }
        }

        override fun eventProperty(property: String, value: Long) {
            if (destroyed.get()) return
            engineScope.launch {
                when (property) {
                    "video-params/w" -> {
                        val width = value.toInt().coerceAtLeast(0)
                        _state.update { current ->
                            val loadedFrame = current.hasLoadedFirstFrame ||
                                (hasLoadedCurrentFile && width > 0 && current.videoHeight > 0)
                            current.copy(
                                videoWidth = width,
                                hasLoadedFirstFrame = loadedFrame,
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    "video-params/h" -> {
                        val height = value.toInt().coerceAtLeast(0)
                        _state.update { current ->
                            val loadedFrame = current.hasLoadedFirstFrame ||
                                (hasLoadedCurrentFile && current.videoWidth > 0 && height > 0)
                            current.copy(
                                videoHeight = height,
                                hasLoadedFirstFrame = loadedFrame,
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    "track-list/count" -> {
                        scheduleTrackListRefresh(loadGeneration.get())
                    }
                }
            }
        }

        override fun eventProperty(property: String, value: Double) {
            if (destroyed.get()) return
            if (!value.isFinite()) return
            engineScope.launch {
                when (property) {
                    "time-pos" -> {
                        val pos = value.coerceAtLeast(0.0)
                        _state.update { current ->
                            current.copy(
                                positionSeconds = pos,
                                hasLoadedFirstFrame = current.hasLoadedFirstFrame || (hasLoadedCurrentFile && pos > 0.0),
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    "duration" -> {
                        val dur = value.coerceAtLeast(0.0)
                        _state.update { current ->
                            current.copy(
                                durationSeconds = dur,
                                bufferedRatio = computeBufferedRatio(lastDemuxerCacheTime, dur),
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    "demuxer-cache-time" -> {
                        lastDemuxerCacheTime = value.coerceAtLeast(0.0)
                        _state.update { current ->
                            current.copy(
                                bufferedRatio = computeBufferedRatio(lastDemuxerCacheTime, current.durationSeconds),
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    "speed" -> {
                        if (value > 0.0) {
                            _state.update { current ->
                                current.copy(
                                    playbackRate = value.toFloat(),
                                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                                )
                            }
                        }
                    }
                }
            }
        }

        override fun eventProperty(property: String, value: Boolean) {
            if (destroyed.get()) return
            engineScope.launch {
                when (property) {
                    "pause" -> {
                        isPaused = value
                        _state.update { current ->
                            current.copy(
                                isPlaying = !isPaused && !isPausedForCache && !isEofReached && hasLoadedCurrentFile && current.error == null,
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    "paused-for-cache" -> {
                        isPausedForCache = value
                        _state.update { current ->
                            current.copy(
                                isBuffering = isPausedForCache || (!hasLoadedCurrentFile && hasActiveOrLoadingFile),
                                isPlaying = !isPaused && !isPausedForCache && !isEofReached && hasLoadedCurrentFile && current.error == null,
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    "eof-reached" -> {
                        isEofReached = value
                        _state.update { current ->
                            if (value) {
                                current.copy(
                                    hasEnded = true,
                                    isPlaying = false,
                                    isBuffering = false,
                                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                                )
                            } else {
                                current.copy(
                                    hasEnded = false,
                                    isPlaying = !isPaused && !isPausedForCache && hasLoadedCurrentFile && current.error == null,
                                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                                )
                            }
                        }
                    }
                }
            }
        }

        override fun eventProperty(property: String, value: String) {
            if (destroyed.get()) return
            engineScope.launch {
                when (property) {
                    "aid" -> {
                        currentAid = value
                        scheduleTrackListRefresh(loadGeneration.get())
                    }
                    "sid" -> {
                        currentSid = value
                        scheduleTrackListRefresh(loadGeneration.get())
                    }
                }
            }
        }

        override fun event(eventId: Int) {
            if (destroyed.get()) return
            val gen = loadGeneration.get()
            engineScope.launch {
                when (eventId) {
                    MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
                        replacingFile = false
                        hasActiveOrLoadingFile = true
                        hasLoadedCurrentFile = false
                        isEofReached = false
                        _state.update { current ->
                            current.copy(
                                isBuffering = true,
                                hasEnded = false,
                                error = null,
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                    MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                        hasLoadedCurrentFile = true
                        _state.update { current ->
                            current.copy(
                                isBuffering = isPausedForCache,
                                isPlaying = !isPaused && !isPausedForCache && !isEofReached,
                                error = null,
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                        scheduleTrackListRefresh(gen)
                    }
                    MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                        if (hasLoadedCurrentFile) {
                            _state.update { current ->
                                current.copy(
                                    hasLoadedFirstFrame = true,
                                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                                )
                            }
                        }
                    }
                    MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                        if (hasLoadedCurrentFile) {
                            _state.update { current ->
                                current.copy(
                                    hasLoadedFirstFrame = true,
                                    isBuffering = isPausedForCache,
                                    isPlaying = !isPaused && !isPausedForCache && !isEofReached && current.error == null,
                                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                                )
                            }
                        }
                    }
                    MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                        handleEndFileOnEventThread(gen)
                    }
                    MPVLib.MpvEvent.MPV_EVENT_SHUTDOWN -> {
                        hasActiveOrLoadingFile = false
                        _state.update { current ->
                            current.copy(
                                isPlaying = false,
                                isBuffering = false,
                                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                            )
                        }
                    }
                }
            }
        }
    }

    init {
        var createdInstance: MPVLib? = null
        try {
            val instance = MPVLib.create(appContext)
            if (instance == null) {
                recordInitFailure("MPVLib.create(context) returned null")
            } else {
                createdInstance = instance
                // CRITICAL: Iterate List<Pair<String, String>> directly (never .toMap()) to preserve repeated http-header-fields-append entries.
                for ((key, value) in MpvConfigBuilder.buildPreInitOptions(launchOptions)) {
                    instance.setOptionString(key, value)
                }
                instance.init()
                instance.addLogObserver(logObserver)
                instance.addObserver(eventObserver)
                observeCoreProperties(instance)
                mpv = instance
                surfaceHolder.bindMpv(instance)
            }
        } catch (t: Throwable) {
            if (createdInstance != null) {
                runCatching { createdInstance.removeObserver(eventObserver) }
                runCatching { createdInstance.removeLogObserver(logObserver) }
                runCatching { createdInstance.destroy() }
            }
            recordInitFailure("libmpv init failed (${t::class.java.simpleName}: ${t.message ?: "unknown error"})")
        }
    }

    override fun prepare(source: PlaybackSource) {
        if (destroyed.get()) return
        val instance = mpv
        if (instance == null || initError != null) {
            val failure = initError ?: EngineError(
                kind = EngineErrorKind.ENGINE_INIT_FAILED,
                message = "libmpv engine is not initialized",
                isFatalToEngine = true,
            )
            _state.update { current ->
                current.copy(
                    isPlaying = false,
                    isBuffering = false,
                    hasEnded = false,
                    error = failure,
                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                )
            }
            return
        }

        val gen = loadGeneration.incrementAndGet()
        val safeInitialPosition = if (source.initialPositionSeconds.isFinite() && source.initialPositionSeconds > 0.0) {
            source.initialPositionSeconds
        } else {
            0.0
        }
        val safeInitialRate = if (source.initialPlaybackRate.isFinite() && source.initialPlaybackRate > 0f) {
            source.initialPlaybackRate.coerceIn(0.25f, 4.0f)
        } else {
            1.0f
        }

        engineScope.launch {
            if (destroyed.get() || gen != loadGeneration.get()) return@launch
            replacingFile = hasActiveOrLoadingFile
            hasActiveOrLoadingFile = true
            hasLoadedCurrentFile = false
            isPaused = false
            isPausedForCache = false
            isEofReached = false
            lastDemuxerCacheTime = 0.0
            currentAid = null
            currentSid = null
            recentClassifiedError = null
            lastRedactedErrorMessage = null
            _state.value = PlaybackSnapshot(
                engineType = PlayerEngineType.MPV,
                isPlaying = false,
                isBuffering = true,
                hasEnded = false,
                hasLoadedFirstFrame = false,
                positionSeconds = safeInitialPosition,
                durationSeconds = 0.0,
                bufferedRatio = 0f,
                playbackRate = safeInitialRate,
                videoWidth = 0,
                videoHeight = 0,
                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                activeAudioTrackId = null,
                activeSubtitleTrackId = null,
                error = null,
            )

            engineScope.launch(ioDispatcher) {
                if (destroyed.get() || gen != loadGeneration.get()) return@launch
                withMpvLocked(instance) {
                    currentIsCrypt = source.isCrypt
                    for ((key, value) in MpvConfigBuilder.buildRuntimeCacheProperties(
                        isCrypt = source.isCrypt,
                        isConstrainedMode = currentConstrainedMode,
                    )) {
                        instance.setPropertyString(key, value)
                    }

                    // Clear any previous HTTP headers before applying per-source headers.
                    instance.setPropertyString("http-header-fields", "")
                    if (source.isCrypt) {
                        instance.setPropertyString("http-proxy", "")
                    } else if (!source.isLocalFile) {
                        val sourceUserAgent = source.headers.entries
                            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                            ?.value
                            ?.takeIf { it.isNotBlank() }
                            ?: launchOptions.userAgent
                        val sanitizedOptions = MpvConfigBuilder.buildPreInitOptions(
                            MpvLaunchOptions(
                                isCrypt = false,
                                isConstrainedMode = currentConstrainedMode,
                                userAgent = sourceUserAgent,
                                sameOriginHeaders = source.headers,
                            ),
                        )
                        for ((optKey, optVal) in sanitizedOptions) {
                            when (optKey) {
                                "user-agent" -> instance.setPropertyString("user-agent", optVal)
                                "http-header-fields-append" ->
                                    instance.command(arrayOf("change-list", "http-header-fields", "append", optVal))
                            }
                        }
                    }

                    if (safeInitialPosition > 0.0) {
                        instance.setPropertyString("start", "+%.3f".format(Locale.US, safeInitialPosition))
                    } else {
                        instance.setPropertyString("start", "none")
                    }

                    instance.setPropertyDouble("speed", safeInitialRate.toDouble())
                    instance.setPropertyBoolean("pause", false)
                    instance.command(arrayOf("loadfile", source.playbackUrl, "replace"))
                }
            }
        }
    }

    override fun play() {
        val instance = mpv ?: return
        if (destroyed.get()) return
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                val atEof = runCatching { instance.getPropertyBoolean("eof-reached") == true }.getOrDefault(false)
                if (atEof) {
                    instance.command(arrayOf("seek", "0", "absolute"))
                }
                instance.setPropertyBoolean("pause", false)
            }
        }
    }

    override fun pause() {
        val instance = mpv ?: return
        if (destroyed.get()) return
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                instance.setPropertyBoolean("pause", true)
            }
        }
    }

    override fun seekTo(positionSeconds: Double) {
        val instance = mpv ?: return
        if (destroyed.get() || !positionSeconds.isFinite()) return
        val safePos = positionSeconds.coerceAtLeast(0.0)
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                instance.command(arrayOf("seek", "%.3f".format(Locale.US, safePos), "absolute"))
            }
        }
    }

    override fun setPlaybackRate(rate: Float) {
        val instance = mpv ?: return
        if (destroyed.get() || !rate.isFinite() || rate <= 0f) return
        val safeRate = rate.coerceIn(0.25f, 4.0f)
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                instance.setPropertyDouble("speed", safeRate.toDouble())
            }
        }
    }

    override fun setAspectMode(mode: VideoAspectMode) {
        val instance = mpv ?: return
        if (destroyed.get()) return
        val props = MpvConfigBuilder.aspectModeProperties(mode)
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                for ((key, value) in props) {
                    instance.setPropertyString(key, value)
                }
            }
        }
    }

    override fun selectAudioTrack(trackId: String) {
        val instance = mpv ?: return
        if (destroyed.get()) return
        val target = trackId.trim().ifEmpty { "auto" }
        val gen = loadGeneration.get()
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                instance.setPropertyString("aid", target)
                refreshTrackListLocked(instance, gen)
            }
        }
    }

    override fun selectSubtitleTrack(trackId: String?) {
        val instance = mpv ?: return
        if (destroyed.get()) return
        val target = trackId?.trim()?.takeIf { it.isNotEmpty() } ?: "no"
        val gen = loadGeneration.get()
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                instance.setPropertyString("sid", target)
                refreshTrackListLocked(instance, gen)
            }
        }
    }

    override fun attachExternalSubtitle(urlOrPath: String, title: String?) {
        val instance = mpv ?: return
        if (destroyed.get() || urlOrPath.isBlank()) return
        val gen = loadGeneration.get()
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                val cmd = if (!title.isNullOrBlank()) {
                    arrayOf("sub-add", urlOrPath, "select", title.trim())
                } else {
                    arrayOf("sub-add", urlOrPath, "select")
                }
                instance.command(cmd)
                refreshTrackListLocked(instance, gen)
            }
        }
    }

    override fun clearExternalSubtitles() {
        val instance = mpv ?: return
        if (destroyed.get()) return
        val gen = loadGeneration.get()
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                val currentTracks = MpvTrackListParser.parse(instance.getPropertyString("track-list"))
                for (sub in currentTracks.subtitleTracks) {
                    if (sub.isExternal) {
                        instance.command(arrayOf("sub-remove", sub.id))
                    }
                }
                instance.setPropertyString("sid", "no")
                refreshTrackListLocked(instance, gen)
            }
        }
    }

    override fun updateCacheBudget(isCrypt: Boolean, isConstrainedMode: Boolean) {
        currentIsCrypt = isCrypt
        currentConstrainedMode = isConstrainedMode
        val instance = mpv ?: return
        if (destroyed.get()) return
        val props = MpvConfigBuilder.buildRuntimeCacheProperties(
            isCrypt = isCrypt,
            isConstrainedMode = isConstrainedMode,
        )
        engineScope.launch(ioDispatcher) {
            withMpvLocked(instance) {
                for ((key, value) in props) {
                    instance.setPropertyString(key, value)
                }
            }
        }
    }

    override fun release() {
        if (!destroyed.compareAndSet(false, true)) return
        engineScope.cancel()
        val instance = mpv
        mpv = null
        surfaceHolder.detachAndRelease()
        if (instance != null) {
            runCatching { instance.removeObserver(eventObserver) }
            runCatching { instance.removeLogObserver(logObserver) }
            val teardown = Runnable {
                synchronized(mpvOpLock) {
                    runCatching { instance.destroy() }
                }
            }
            val isMainThread = runCatching {
                Looper.getMainLooper() != null && Looper.myLooper() == Looper.getMainLooper()
            }.getOrDefault(false)
            if (isMainThread) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    teardown.run()
                }
            } else {
                teardown.run()
            }
        }
    }

    @Composable
    override fun VideoSurface(aspectMode: VideoAspectMode, modifier: Modifier) {
        LaunchedEffect(aspectMode) {
            setAspectMode(aspectMode)
        }
        AndroidView(
            modifier = modifier,
            factory = { viewContext ->
                SurfaceView(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    keepScreenOn = true
                    surfaceHolder.bindSurfaceView(this)
                }
            },
            update = { surfaceView ->
                surfaceHolder.bindSurfaceView(surfaceView)
            },
            onRelease = { surfaceView ->
                surfaceHolder.unbindSurfaceView(surfaceView)
            },
        )
    }

    private fun observeCoreProperties(instance: MPVLib) {
        instance.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("demuxer-cache-time", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("speed", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("video-params/w", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-params/h", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("track-list/count", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("aid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("sid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
    }

    private fun scheduleTrackListRefresh(generation: Long) {
        val instance = mpv ?: return
        if (destroyed.get()) return
        engineScope.launch(ioDispatcher) {
            if (destroyed.get() || generation != loadGeneration.get()) return@launch
            withMpvLocked(instance) {
                refreshTrackListLocked(instance, generation)
            }
        }
    }

    private fun refreshTrackListLocked(instance: MPVLib, generation: Long) {
        if (destroyed.get() || generation != loadGeneration.get()) return
        val trackJson = runCatching { instance.getPropertyString("track-list") }.getOrNull()
        val aid = runCatching { instance.getPropertyString("aid") }.getOrNull()
        val sid = runCatching { instance.getPropertyString("sid") }.getOrNull()
        val parsed = MpvTrackListParser.parse(
            trackListJson = trackJson,
            currentAid = aid,
            currentSid = sid,
        )
        engineScope.launch {
            if (destroyed.get() || generation != loadGeneration.get()) return@launch
            currentAid = aid
            currentSid = sid
            _state.update { current ->
                current.copy(
                    audioTracks = parsed.audioTracks,
                    subtitleTracks = parsed.subtitleTracks,
                    activeAudioTrackId = parsed.activeAudioTrackId,
                    activeSubtitleTrackId = parsed.activeSubtitleTrackId,
                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                )
            }
        }
    }

    private fun handleEndFileOnEventThread(generation: Long) {
        if (destroyed.get() || generation != loadGeneration.get()) return
        if (replacingFile) {
            replacingFile = false
            return
        }
        hasActiveOrLoadingFile = false

        val snapshot = _state.value
        val classified = recentClassifiedError
        val redactedError = lastRedactedErrorMessage
        val reachedNaturalEnd = isEofReached ||
            (hasLoadedCurrentFile && snapshot.durationSeconds > 0.0 &&
                snapshot.positionSeconds >= snapshot.durationSeconds - 1.5 &&
                classified == null)

        if (reachedNaturalEnd) {
            isEofReached = true
            _state.update { current ->
                current.copy(
                    hasEnded = true,
                    isPlaying = false,
                    isBuffering = false,
                    subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
                )
            }
            return
        }

        val engineError = when {
            classified != null -> EngineError(
                kind = classified.kind,
                message = classified.redactedMessage,
                httpStatusCode = classified.httpStatusCode,
                isFatalToEngine = false,
            )
            !hasLoadedCurrentFile -> EngineError(
                kind = EngineErrorKind.UNKNOWN,
                message = redactedError ?: "libmpv failed to open media",
                isFatalToEngine = false,
            )
            else -> EngineError(
                kind = EngineErrorKind.NETWORK_IO,
                message = redactedError ?: "Playback terminated before end of stream",
                isFatalToEngine = false,
            )
        }

        _state.update { current ->
            current.copy(
                isPlaying = false,
                isBuffering = false,
                hasEnded = false,
                error = engineError,
                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
            )
        }
    }

    private fun recordInitFailure(message: String) {
        val failure = EngineError(
            kind = EngineErrorKind.ENGINE_INIT_FAILED,
            message = message,
            isFatalToEngine = true,
        )
        initError = failure
        mpv = null
        AppLogger.e(LOG_CATEGORY, message)
        _state.update { current ->
            current.copy(
                isPlaying = false,
                isBuffering = false,
                error = failure,
                subtitleRenderOwner = SubtitleRenderOwner.ENGINE_RENDERED,
            )
        }
    }

    private inline fun withMpvLocked(instance: MPVLib, block: () -> Unit) {
        synchronized(mpvOpLock) {
            if (destroyed.get() || mpv !== instance) return
            runCatching(block).onFailure { err ->
                val redacted = MpvLogErrorClassifier.redactSensitiveUrls(err.message ?: err::class.java.simpleName)
                AppLogger.e(LOG_CATEGORY, "libmpv operation failed: $redacted")
            }
        }
    }

    private fun computeBufferedRatio(cacheTimeSeconds: Double, durationSeconds: Double): Float {
        if (!cacheTimeSeconds.isFinite() || !durationSeconds.isFinite() || durationSeconds <= 0.0) {
            return 0f
        }
        return (cacheTimeSeconds / durationSeconds).toFloat().coerceIn(0f, 1f)
    }

    private fun shouldReplaceClassifiedError(
        existing: ClassifiedMpvLogError?,
        candidate: ClassifiedMpvLogError,
    ): Boolean {
        if (existing == null) return true
        return errorPriority(candidate) >= errorPriority(existing)
    }

    private fun errorPriority(error: ClassifiedMpvLogError): Int = when (error.kind) {
        EngineErrorKind.NETWORK_AUTH_EXPIRED -> 4
        EngineErrorKind.DECODER_OR_FORMAT -> 3
        EngineErrorKind.NETWORK_IO -> if (error.httpStatusCode != null) 2 else 1
        EngineErrorKind.ENGINE_INIT_FAILED -> 5
        EngineErrorKind.UNKNOWN -> 0
    }

    private companion object {
        private const val LOG_CATEGORY = "MpvPlaybackEngine"
    }
}
