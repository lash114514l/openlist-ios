package com.openlist.android.ui.player

import android.content.Context
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.ucdp.CryptDirectSessionRegistry
import com.openlist.android.core.ucdp.RegisteredCryptSession
import com.openlist.android.core.ucdp.ResourcePolicySnapshot
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.player.engine.EngineCreationResult
import com.openlist.android.player.engine.EngineError
import com.openlist.android.player.engine.EngineErrorKind
import com.openlist.android.player.engine.ExternalSubtitleFormats
import com.openlist.android.player.engine.Media3PlaybackEngine
import com.openlist.android.player.engine.MpvConfigBuilder
import com.openlist.android.player.engine.MpvEngineFactory
import com.openlist.android.player.engine.PlaybackEngineFactory
import com.openlist.android.player.engine.PlaybackSnapshot
import com.openlist.android.player.engine.PlaybackSource
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.player.engine.RefreshAttemptResult
import com.openlist.android.player.engine.ResolvedPlaybackUrl
import com.openlist.android.player.engine.SignedUrlRefreshCoordinator
import com.openlist.android.player.engine.SubtitleRenderOwner
import com.openlist.android.player.engine.VideoAspectMode
import com.openlist.android.player.engine.VideoPlaybackEngine
import com.openlist.android.service.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Pure-Kotlin playback, fallback, Crypt security, and subtitle-ownership policies.
 * Kept free of Android framework dependencies so JVM unit tests verify invariants directly.
 */
object VideoPlayerPolicy {
    const val MPV_AUTO_DOWNGRADE_NOTICE: String =
        "libmpv 解码异常，已自动切换至 Media3 继续播放"
    const val AUTO_HLS_TRANSCODE_NOTICE: String =
        "解码异常，正在自动尝试服务端 HLS 转码…"
    const val SIGNED_URL_REFRESHED_NOTICE: String =
        "播放链接已自动刷新，正在续播…"

    fun isComposeSubtitleOverlayActive(renderOwner: SubtitleRenderOwner): Boolean =
        renderOwner == SubtitleRenderOwner.COMPOSE_OVERLAY

    fun canAutoTryHlsTranscode(
        isLocalFile: Boolean,
        isCrypt: Boolean,
        isHlsTranscode: Boolean,
        autoTryTranscodeEnabled: Boolean,
    ): Boolean = autoTryTranscodeEnabled && !isLocalFile && !isCrypt && !isHlsTranscode

    fun canAllowExternalPlayerExport(
        isLocalFile: Boolean,
        isCrypt: Boolean,
        externalUrl: String?,
    ): Boolean = !isLocalFile && !isCrypt && !externalUrl.isNullOrBlank()

    fun shouldAutoDowngradeMpv(
        activeEngine: PlayerEngineType,
        error: EngineError,
        alreadyAttemptedForItem: Boolean,
    ): Boolean {
        if (activeEngine != PlayerEngineType.MPV || alreadyAttemptedForItem) {
            return false
        }
        return error.isFatalToEngine ||
            error.kind == EngineErrorKind.ENGINE_INIT_FAILED ||
            error.kind == EngineErrorKind.DECODER_OR_FORMAT
    }

    fun filterExternalSubtitleNames(
        fileNames: List<String>,
        engineType: PlayerEngineType,
    ): List<String> = fileNames.filter { ExternalSubtitleFormats.isSupported(it, engineType) }

    fun isConstrainedResourcePolicy(policy: ResourcePolicySnapshot): Boolean =
        policy.isThrottled || policy.isExpensiveNetwork
}

enum class PlaybackFailureAction {
    AUTO_DOWNGRADE_TO_MEDIA3,
    REFRESH_SIGNED_URL,
    AUTO_TRY_HLS_TRANSCODE,
    SHOW_ERROR,
}

data class PlaybackFailureDecision(
    val action: PlaybackFailureAction,
    val notice: String? = null,
    val errorMessage: String? = null,
)

/**
 * Unit-testable playback engine coordinator managing active engine lifecycle, 0-second
 * Media3 <-> libmpv switching with exact position/rate carry-over, fault-level automatic
 * downgrade chains, and Crypt direct-session cleanup hooks.
 */
class VideoPlayerEngineController(
    initialEngineType: PlayerEngineType = PlayerEngineType.MEDIA3,
    private val engineProvider: (PlayerEngineType) -> EngineCreationResult,
    private val scope: CoroutineScope,
    private val onReleaseCryptDirectKey: (String) -> Unit = {},
) {
    private val _activeEngineType = MutableStateFlow(initialEngineType)
    val activeEngineType: StateFlow<PlayerEngineType> = _activeEngineType.asStateFlow()

    private val _activeEngineFlow = MutableStateFlow<VideoPlaybackEngine?>(null)
    val activeEngineFlow: StateFlow<VideoPlaybackEngine?> = _activeEngineFlow.asStateFlow()

    val activeEngine: VideoPlaybackEngine?
        get() = _activeEngineFlow.value

    private val _snapshot = MutableStateFlow(
        PlaybackSnapshot(
            engineType = initialEngineType,
            subtitleRenderOwner = if (initialEngineType == PlayerEngineType.MPV) {
                SubtitleRenderOwner.ENGINE_RENDERED
            } else {
                SubtitleRenderOwner.COMPOSE_OVERLAY
            },
        ),
    )
    val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

    private val _statusNotice = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val statusNotice: SharedFlow<String> = _statusNotice.asSharedFlow()

    private var stateCollectJob: Job? = null
    private var currentAspectMode: VideoAspectMode = VideoAspectMode.FIT
    private var lastConstrainedMode: Boolean = false
    private var activeCryptDirectKey: String? = null
    private var attemptedMpvFallbackForKey: String? = null
    private var attemptedAutoTranscodeForKey: String? = null
    private var released: Boolean = false

    var currentSource: PlaybackSource? = null
        private set

    var currentItemKey: String? = null
        private set

    fun emitNotice(message: String) {
        if (message.isNotBlank()) {
            _statusNotice.tryEmit(message)
        }
    }

    fun ensureEngine(requestedType: PlayerEngineType = _activeEngineType.value): EngineCreationResult {
        val existing = activeEngine
        if (!released && existing != null && _activeEngineType.value == requestedType) {
            return EngineCreationResult(
                engine = existing,
                actualType = _activeEngineType.value,
                fallbackReason = null,
            )
        }

        releaseActiveEngineOnly(releaseDirectCryptKey = false)
        val created = engineProvider(requestedType)
        attachEngine(created.engine, created.actualType)
        created.fallbackReason?.takeIf { it.isNotBlank() }?.let { _statusNotice.tryEmit(it) }
        return created
    }

    fun prepareSource(
        itemKey: String,
        source: PlaybackSource,
        requestedEngineType: PlayerEngineType = _activeEngineType.value,
        resetItemGuards: Boolean = true,
    ): EngineCreationResult {
        if (released) {
            source.cryptSessionKey?.let { onReleaseCryptDirectKey(it) }
            return ensureEngine(requestedEngineType)
        }
        if (resetItemGuards || itemKey != currentItemKey) {
            attemptedMpvFallbackForKey = null
            attemptedAutoTranscodeForKey = null
        }

        val previousDirectKey = activeCryptDirectKey
        if (previousDirectKey != null && previousDirectKey != source.cryptSessionKey) {
            activeCryptDirectKey = null
            onReleaseCryptDirectKey(previousDirectKey)
        }

        val created = try {
            ensureEngine(requestedEngineType)
        } catch (t: Throwable) {
            source.cryptSessionKey?.let { onReleaseCryptDirectKey(it) }
            throw t
        }
        currentItemKey = itemKey
        currentSource = source
        activeCryptDirectKey = source.cryptSessionKey

        created.engine.setAspectMode(currentAspectMode)
        created.engine.updateCacheBudget(
            isCrypt = source.isCrypt,
            isConstrainedMode = lastConstrainedMode,
        )
        created.engine.prepare(source)
        return created
    }

    fun switchEngine(
        target: PlayerEngineType,
        currentPositionSeconds: Double,
        currentPlaybackRate: Float,
        resumePlaying: Boolean = _snapshot.value.isPlaying,
        sourceTransform: ((PlaybackSource, PlayerEngineType) -> PlaybackSource)? = null,
    ): EngineCreationResult {
        val safePosition = if (currentPositionSeconds.isFinite() && currentPositionSeconds >= 0.0) {
            currentPositionSeconds
        } else {
            _snapshot.value.positionSeconds.coerceAtLeast(0.0)
        }
        val safeRate = if (currentPlaybackRate.isFinite() && currentPlaybackRate > 0f) {
            currentPlaybackRate.coerceIn(0.25f, 4.0f)
        } else {
            _snapshot.value.playbackRate.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.25f, 4.0f) ?: 1.0f
        }
        val shouldResumePlaying = resumePlaying

        val existingSource = currentSource
        releaseActiveEngineOnly(releaseDirectCryptKey = true)

        val created = engineProvider(target)
        attachEngine(created.engine, created.actualType)
        created.fallbackReason?.takeIf { it.isNotBlank() }?.let { _statusNotice.tryEmit(it) }

        if (existingSource != null) {
            val transformed = (sourceTransform?.invoke(existingSource, created.actualType) ?: existingSource)
                .copy(
                    initialPositionSeconds = safePosition,
                    initialPlaybackRate = safeRate,
                )
            currentSource = transformed
            activeCryptDirectKey = transformed.cryptSessionKey
            created.engine.setAspectMode(currentAspectMode)
            created.engine.updateCacheBudget(
                isCrypt = transformed.isCrypt,
                isConstrainedMode = lastConstrainedMode,
            )
            created.engine.prepare(transformed)
            if (!shouldResumePlaying) {
                created.engine.pause()
                _snapshot.value = _snapshot.value.copy(isPlaying = false)
            }
        }

        return created
    }

    fun evaluateEngineError(
        error: EngineError,
        source: PlaybackSource? = currentSource,
        autoTryTranscodeEnabled: Boolean = true,
    ): PlaybackFailureDecision {
        val active = _activeEngineType.value
        val itemKey = currentItemKey ?: source?.playbackUrl.orEmpty()

        if (error.kind == EngineErrorKind.NETWORK_AUTH_EXPIRED &&
            source != null &&
            !source.isCrypt &&
            !source.isLocalFile &&
            !source.isHlsTranscode
        ) {
            return PlaybackFailureDecision(action = PlaybackFailureAction.REFRESH_SIGNED_URL)
        }

        val alreadyDowngradedMpv = itemKey.isNotEmpty() && attemptedMpvFallbackForKey == itemKey
        if (VideoPlayerPolicy.shouldAutoDowngradeMpv(active, error, alreadyDowngradedMpv)) {
            if (itemKey.isNotEmpty()) {
                attemptedMpvFallbackForKey = itemKey
            }
            return PlaybackFailureDecision(
                action = PlaybackFailureAction.AUTO_DOWNGRADE_TO_MEDIA3,
                notice = VideoPlayerPolicy.MPV_AUTO_DOWNGRADE_NOTICE,
            )
        }

        val transcodeKey = "$itemKey|${source?.playbackUrl.orEmpty()}"
        if (active == PlayerEngineType.MEDIA3 &&
            source != null &&
            VideoPlayerPolicy.canAutoTryHlsTranscode(
                isLocalFile = source.isLocalFile,
                isCrypt = source.isCrypt,
                isHlsTranscode = source.isHlsTranscode,
                autoTryTranscodeEnabled = autoTryTranscodeEnabled,
            ) &&
            attemptedAutoTranscodeForKey != transcodeKey
        ) {
            attemptedAutoTranscodeForKey = transcodeKey
            return PlaybackFailureDecision(
                action = PlaybackFailureAction.AUTO_TRY_HLS_TRANSCODE,
                notice = VideoPlayerPolicy.AUTO_HLS_TRANSCODE_NOTICE,
            )
        }

        return PlaybackFailureDecision(
            action = PlaybackFailureAction.SHOW_ERROR,
            errorMessage = "播放失败：${error.message}",
        )
    }

    fun handleEngineErrorWithAutoDowngrade(
        error: EngineError,
        currentPositionSeconds: Double = _snapshot.value.positionSeconds,
        currentPlaybackRate: Float = _snapshot.value.playbackRate,
        resumePlaying: Boolean = true,
        autoTryTranscodeEnabled: Boolean = true,
        sourceTransformForMedia3: ((PlaybackSource) -> PlaybackSource)? = null,
    ): PlaybackFailureDecision {
        val decision = evaluateEngineError(
            error = error,
            source = currentSource,
            autoTryTranscodeEnabled = autoTryTranscodeEnabled,
        )
        if (decision.action == PlaybackFailureAction.AUTO_DOWNGRADE_TO_MEDIA3) {
            switchEngine(
                target = PlayerEngineType.MEDIA3,
                currentPositionSeconds = currentPositionSeconds,
                currentPlaybackRate = currentPlaybackRate,
                resumePlaying = resumePlaying,
                sourceTransform = if (sourceTransformForMedia3 != null) {
                    { src, _ -> sourceTransformForMedia3(src) }
                } else {
                    null
                },
            )
            decision.notice?.let { _statusNotice.tryEmit(it) }
        } else if (decision.action == PlaybackFailureAction.AUTO_TRY_HLS_TRANSCODE) {
            decision.notice?.let { _statusNotice.tryEmit(it) }
        }
        return decision
    }

    fun stopAndResetForItemChange() {
        val previousDirectKey = activeCryptDirectKey
        activeCryptDirectKey = null
        currentSource = null
        attemptedMpvFallbackForKey = null
        attemptedAutoTranscodeForKey = null
        activeEngine?.pause()
        if (previousDirectKey != null) {
            onReleaseCryptDirectKey(previousDirectKey)
        }
    }

    fun play() {
        activeEngine?.play()
    }

    fun pause() {
        activeEngine?.pause()
    }

    fun togglePlayPause() {
        val engine = activeEngine ?: return
        if (_snapshot.value.isPlaying) {
            engine.pause()
        } else {
            engine.play()
        }
    }

    fun seekTo(positionSeconds: Double) {
        if (!positionSeconds.isFinite()) return
        activeEngine?.seekTo(positionSeconds.coerceAtLeast(0.0))
    }

    fun setPlaybackRate(rate: Float) {
        if (!rate.isFinite() || rate <= 0f) return
        activeEngine?.setPlaybackRate(rate.coerceIn(0.25f, 4.0f))
    }

    fun setAspectMode(mode: VideoAspectMode) {
        currentAspectMode = mode
        activeEngine?.setAspectMode(mode)
    }

    fun selectAudioTrack(trackId: String) {
        activeEngine?.selectAudioTrack(trackId)
    }

    fun selectSubtitleTrack(trackId: String?) {
        activeEngine?.selectSubtitleTrack(trackId)
    }

    fun attachExternalSubtitle(urlOrPath: String, title: String? = null) {
        activeEngine?.attachExternalSubtitle(urlOrPath, title)
    }

    fun clearExternalSubtitles() {
        activeEngine?.clearExternalSubtitles()
    }

    fun updateCacheBudget(isConstrainedMode: Boolean) {
        lastConstrainedMode = isConstrainedMode
        activeEngine?.updateCacheBudget(
            isCrypt = currentSource?.isCrypt == true,
            isConstrainedMode = isConstrainedMode,
        )
    }

    fun release() {
        if (released) return
        released = true
        currentSource = null
        currentItemKey = null
        releaseActiveEngineOnly(releaseDirectCryptKey = true)
    }

    private fun attachEngine(engine: VideoPlaybackEngine, actualType: PlayerEngineType) {
        stateCollectJob?.cancel()
        _activeEngineType.value = actualType
        _activeEngineFlow.value = engine
        _snapshot.value = engine.state.value
        stateCollectJob = scope.launch {
            engine.state.collect { snap ->
                _snapshot.value = snap
            }
        }
    }

    private fun releaseActiveEngineOnly(releaseDirectCryptKey: Boolean) {
        stateCollectJob?.cancel()
        stateCollectJob = null
        val priorEngine = _activeEngineFlow.value
        _activeEngineFlow.value = null
        priorEngine?.let { runCatching { it.release() } }
        if (releaseDirectCryptKey) {
            val priorKey = activeCryptDirectKey
            activeCryptDirectKey = null
            if (priorKey != null) {
                onReleaseCryptDirectKey(priorKey)
            }
        }
    }
}

data class ResolvedCryptTransport(
    val playbackUrl: String,
    val cryptSessionKey: String? = null,
    val registeredLoopbackSession: RegisteredCryptSession? = null,
    val isDirectCrypt: Boolean = false,
)

/**
 * Android playback coordinator bridging [VideoPlayerEngineController],
 * [SignedUrlRefreshCoordinator], dual-path Crypt transport (zero-loopback `openlist-crypt://`
 * on Media3 vs `127.0.0.1` loopback proxy on libmpv), [com.openlist.android.core.ucdp.ResourceGuardrailMonitor]
 * cache budgets, and external subtitle attachment/cleanup.
 */
class VideoPlayerViewModel(
    context: Context,
    private val container: AppContainer,
    private val server: ServerConfig,
    private val mediaOkHttpClient: OkHttpClient,
    initialEngineType: PlayerEngineType,
) {
    private val appContext: Context = context.applicationContext ?: context
    private val controllerScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val signedUrlCoordinator: SignedUrlRefreshCoordinator = SignedUrlRefreshCoordinator(
        baseClient = mediaOkHttpClient,
        userAgent = MpvConfigBuilder.DEFAULT_USER_AGENT,
    )

    private var activeLoopbackCryptSession: RegisteredCryptSession? = null
    private var activeLoopbackSubtitleSession: RegisteredCryptSession? = null
    private var pendingMpvLaunchHeaders: Map<String, String> = emptyMap()
    private var pendingMpvLaunchIsCrypt: Boolean = false
    private var pendingMpvLaunchStartPosition: Double = 0.0
    private var guardrailJob: Job? = null
    private var disposed: Boolean = false

    val engineController: VideoPlayerEngineController = VideoPlayerEngineController(
        initialEngineType = initialEngineType,
        engineProvider = { requested -> createPlaybackEngine(requested) },
        scope = controllerScope,
        onReleaseCryptDirectKey = { key -> CryptDirectSessionRegistry.unregisterKey(key) },
    )

    val activeEngineType: StateFlow<PlayerEngineType>
        get() = engineController.activeEngineType

    val activeEngineFlow: StateFlow<VideoPlaybackEngine?>
        get() = engineController.activeEngineFlow

    val activeEngine: VideoPlaybackEngine?
        get() = engineController.activeEngine

    val snapshot: StateFlow<PlaybackSnapshot>
        get() = engineController.snapshot

    val statusNotice: SharedFlow<String>
        get() = engineController.statusNotice

    init {
        val initialConstrained = VideoPlayerPolicy.isConstrainedResourcePolicy(
            container.guardrailMonitor.currentPolicy(),
        )
        engineController.updateCacheBudget(initialConstrained)
        guardrailJob = controllerScope.launch {
            container.guardrailMonitor.policy.collect { policy ->
                engineController.updateCacheBudget(
                    VideoPlayerPolicy.isConstrainedResourcePolicy(policy),
                )
            }
        }
    }

    private fun createPlaybackEngine(requestedType: PlayerEngineType): EngineCreationResult {
        val currentSettings = container.appState.settings.value
        val isConstrained = VideoPlayerPolicy.isConstrainedResourcePolicy(
            container.guardrailMonitor.currentPolicy(),
        )
        val isCrypt = pendingMpvLaunchIsCrypt || (engineController.currentSource?.isCrypt == true)
        val headers = if (isCrypt) emptyMap() else pendingMpvLaunchHeaders
        val startPos = pendingMpvLaunchStartPosition

        return PlaybackEngineFactory.create(
            requestedType = requestedType,
            createMpv = {
                MpvEngineFactory.create(
                    context = appContext,
                    hardwareDecoding = currentSettings.mpvHardwareDecoding,
                    useGpuNext = currentSettings.mpvGpuNextEnabled,
                    isCrypt = isCrypt,
                    isConstrainedMode = isConstrained,
                    subtitleFontScale = currentSettings.subtitleFontScale,
                    userAgent = MpvConfigBuilder.DEFAULT_USER_AGENT,
                    sameOriginHeaders = headers,
                    startPositionSeconds = startPos,
                )
            },
            createMedia3 = {
                Media3PlaybackEngine(
                    context = appContext,
                    okHttpClient = mediaOkHttpClient,
                    userAgent = MpvConfigBuilder.DEFAULT_USER_AGENT,
                    coroutineScope = controllerScope,
                )
            },
        )
    }

    fun resetForNewItem() {
        signedUrlCoordinator.resetForNewItem()
        invalidateLoopbackCryptSession()
        invalidateLoopbackSubtitleSession()
        engineController.stopAndResetForItemChange()
    }

    /**
     * Builds the optimal Crypt transport for [engineType] without mutating active sessions
     * until [commitCryptTransport] or [switchEngine] commits:
     * - On `MEDIA3`: prefers zero-loopback [CryptDirectSessionRegistry] (`openlist-crypt://<key>`)
     *   with automatic fallback to `CryptLocalProxyServer` if direct session creation returns null.
     * - On `MPV`: registers a `127.0.0.1` HTTP/1.1 Range loopback session on `CryptLocalProxyServer`.
     */
    fun createCryptTransport(
        cryptCtx: CryptDirectContext,
        normalizedPath: String,
        fileName: String,
        engineType: PlayerEngineType,
    ): ResolvedCryptTransport {
        val effectiveEngine = if (engineType == PlayerEngineType.MPV && !PlaybackEngineFactory.isMpvAvailable()) {
            PlayerEngineType.MEDIA3
        } else {
            engineType
        }
        if (effectiveEngine == PlayerEngineType.MEDIA3) {
            val directSession = container.cryptProxyServer.createDirectSession(
                context = cryptCtx,
                virtualOrRemotePath = normalizedPath,
                fileName = fileName,
                allowTailPrefetch = true,
            )
            if (directSession != null) {
                val sessionKey = CryptDirectSessionRegistry.registerKey(directSession)
                val uriString = CryptDirectSessionRegistry.buildUriString(sessionKey)
                return ResolvedCryptTransport(
                    playbackUrl = uriString,
                    cryptSessionKey = sessionKey,
                    registeredLoopbackSession = null,
                    isDirectCrypt = true,
                )
            }
        }

        val registered = container.cryptProxyServer.registerSession(
            context = cryptCtx,
            virtualOrRemotePath = normalizedPath,
            fileName = fileName,
            allowTailPrefetch = true,
        ) ?: throw IllegalStateException("无法启动加密视频本地解密代理")
        return ResolvedCryptTransport(
            playbackUrl = registered.proxyUrl,
            cryptSessionKey = null,
            registeredLoopbackSession = registered,
            isDirectCrypt = false,
        )
    }

    /**
     * Commits a newly resolved [ResolvedCryptTransport]'s loopback handle (if any) and releases
     * any superseded loopback session.
     */
    fun commitLoopbackCryptSession(newSession: RegisteredCryptSession?) {
        val prior = activeLoopbackCryptSession
        if (prior != null && prior !== newSession) {
            unregisterLoopbackSession(prior)
        }
        activeLoopbackCryptSession = newSession
    }

    /**
     * Releases an uncommitted [ResolvedCryptTransport] (e.g. on cancellation or failure before
     * engine preparation commits).
     */
    fun releaseUncommittedCryptTransport(
        cryptSessionKey: String?,
        loopbackSession: RegisteredCryptSession?,
    ) {
        if (cryptSessionKey != null) {
            CryptDirectSessionRegistry.unregisterKey(cryptSessionKey)
        }
        if (loopbackSession != null && loopbackSession !== activeLoopbackCryptSession) {
            unregisterLoopbackSession(loopbackSession)
        }
    }

    /**
     * Pre-resolves redirects for non-Crypt, non-local HTTP(S) streams on `libmpv` off the main
     * thread to enforce strict same-origin `Authorization` isolation before libmpv opens the URL.
     */
    suspend fun resolveHttpUrlForEngine(
        initialUrl: String,
        engineType: PlayerEngineType,
        isCrypt: Boolean,
        isLocalFile: Boolean,
        refreshUrlBlock: (suspend () -> Result<String>)? = null,
    ): Pair<String, Map<String, String>> {
        if (isCrypt || isLocalFile || engineType != PlayerEngineType.MPV) {
            return initialUrl to emptyMap()
        }

        val serverBase = server.normalizedBaseUrl ?: server.baseUrlString
        val token = container.appState.tokenFor(server.id)
        var resolved: ResolvedPlaybackUrl = signedUrlCoordinator.resolvePlaybackUrl(
            initialUrl = initialUrl,
            serverBaseUrl = serverBase,
            authToken = token,
        )

        if (resolved.isAuthOrLinkExpired && refreshUrlBlock != null) {
            when (val refresh = signedUrlCoordinator.tryRefresh(refreshUrlBlock)) {
                is RefreshAttemptResult.Refreshed -> {
                    resolved = signedUrlCoordinator.resolvePlaybackUrl(
                        initialUrl = refresh.newUrl,
                        serverBaseUrl = serverBase,
                        authToken = token,
                    )
                }
                else -> Unit
            }
        }

        return resolved.finalUrl to resolved.sameOriginHeaders
    }

    fun preparePlayback(
        itemKey: String,
        source: PlaybackSource,
        requestedEngineType: PlayerEngineType = activeEngineType.value,
        resetItemGuards: Boolean = true,
        loopbackCryptSession: RegisteredCryptSession? = null,
    ): EngineCreationResult {
        pendingMpvLaunchIsCrypt = source.isCrypt
        pendingMpvLaunchHeaders = if (source.isCrypt) emptyMap() else source.headers
        pendingMpvLaunchStartPosition = source.initialPositionSeconds
        return try {
            val result = engineController.prepareSource(
                itemKey = itemKey,
                source = source,
                requestedEngineType = requestedEngineType,
                resetItemGuards = resetItemGuards,
            )
            commitLoopbackCryptSession(loopbackCryptSession)
            result
        } catch (t: Throwable) {
            releaseUncommittedCryptTransport(source.cryptSessionKey, loopbackCryptSession)
            throw t
        }
    }

    suspend fun switchEngine(
        target: PlayerEngineType,
        currentPath: String,
        currentObj: OpenListObject,
        basePlaybackUrl: String,
        isCrypt: Boolean,
        isLocalFile: Boolean,
        isHlsTranscode: Boolean,
        currentPositionSeconds: Double,
        currentPlaybackRate: Float,
        resumePlaying: Boolean = snapshot.value.isPlaying,
        refreshUrlBlock: (suspend () -> Result<String>)? = null,
    ): EngineCreationResult {
        if (target == activeEngineType.value && activeEngine != null) {
            return EngineCreationResult(
                engine = activeEngine!!,
                actualType = target,
                fallbackReason = null,
            )
        }
        val safePath = if (isCrypt) "<crypt>" else currentPath
        AppLogger.i("VideoPlayer", "Switching playback engine ${activeEngineType.value.id} -> ${target.id} for $safePath")

        val safePos = currentPositionSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeRate = currentPlaybackRate.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.25f, 4.0f) ?: 1.0f

        var preparedUrl = basePlaybackUrl
        var preparedHeaders: Map<String, String> = emptyMap()
        var preparedCryptTransport: ResolvedCryptTransport? = null

        if (isCrypt && !isLocalFile) {
            val cryptCtx = container.appState.cryptContext(server, currentPath)
                ?: throw IllegalStateException("未找到加密配置")
            val transport = withContext(Dispatchers.IO) {
                createCryptTransport(
                    cryptCtx = cryptCtx,
                    normalizedPath = currentPath,
                    fileName = currentObj.name,
                    engineType = target,
                )
            }
            preparedCryptTransport = transport
            preparedUrl = transport.playbackUrl
            preparedHeaders = emptyMap()
        } else if (!isCrypt && !isLocalFile && target == PlayerEngineType.MPV) {
            val (finalUrl, sameOriginHeaders) = resolveHttpUrlForEngine(
                initialUrl = basePlaybackUrl,
                engineType = PlayerEngineType.MPV,
                isCrypt = false,
                isLocalFile = false,
                refreshUrlBlock = refreshUrlBlock,
            )
            preparedUrl = finalUrl
            preparedHeaders = sameOriginHeaders
        }

        // Release any active MPV loopback subtitle session before switching engines.
        invalidateLoopbackSubtitleSession()

        pendingMpvLaunchIsCrypt = isCrypt
        pendingMpvLaunchHeaders = preparedHeaders
        pendingMpvLaunchStartPosition = safePos

        return try {
            val result = engineController.switchEngine(
                target = target,
                currentPositionSeconds = safePos,
                currentPlaybackRate = safeRate,
                resumePlaying = resumePlaying,
                sourceTransform = { prev, actualEngine ->
                    // Zero blocking/IO work on Main: if MPV fell back to Media3 at runtime,
                    // the pre-allocated 127.0.0.1 CryptLocalProxyServer URL plays natively on Media3.
                    val directKeyForActual = if (actualEngine == PlayerEngineType.MEDIA3) {
                        preparedCryptTransport?.cryptSessionKey
                    } else {
                        preparedCryptTransport?.cryptSessionKey?.let { CryptDirectSessionRegistry.unregisterKey(it) }
                        null
                    }
                    prev.copy(
                        playbackUrl = preparedUrl,
                        headers = if (actualEngine == PlayerEngineType.MPV && !isCrypt) preparedHeaders else emptyMap(),
                        cryptSessionKey = directKeyForActual,
                        isHlsTranscode = isHlsTranscode,
                    )
                },
            )
            if (isCrypt && !isLocalFile) {
                commitLoopbackCryptSession(preparedCryptTransport?.registeredLoopbackSession)
            } else {
                commitLoopbackCryptSession(null)
            }
            result
        } catch (t: Throwable) {
            releaseUncommittedCryptTransport(
                cryptSessionKey = preparedCryptTransport?.cryptSessionKey,
                loopbackSession = preparedCryptTransport?.registeredLoopbackSession,
            )
            throw t
        }
    }

    /**
     * Re-fetches `/api/fs/get` via [SignedUrlRefreshCoordinator] (15s cooldown, max 2 refreshes
     * per item) and reloads the active engine at the exact current position & playback rate.
     */
    suspend fun attemptSignedUrlRefresh(
        normalizedPath: String,
        obj: OpenListObject,
        currentPositionSeconds: Double,
        currentPlaybackRate: Float,
    ): RefreshAttemptResult {
        val existingSource = engineController.currentSource
        if (existingSource?.isHlsTranscode == true) {
            return RefreshAttemptResult.Failed("HLS 转码流不支持直链刷新，请重新加载")
        }

        val serverBase = server.normalizedBaseUrl ?: server.baseUrlString
        val refreshResult = signedUrlCoordinator.tryRefresh {
            withContext(Dispatchers.IO) {
                try {
                    var api = container.appState.api(server)
                    val folderPwd = container.appState.folderPassword(server.id, normalizedPath)
                    val info = try {
                        api.getFile(normalizedPath, password = folderPwd)
                    } catch (_: OpenListApiError.Unauthorized) {
                        if (container.appState.reauthenticateIfNeeded(server)) {
                            api = container.appState.api(server)
                            api.getFile(normalizedPath, password = folderPwd)
                        } else {
                            throw OpenListApiError.Unauthorized("登录已过期，无法刷新播放链接")
                        }
                    }
                    val sign = info.sign.takeIf { it.isNotEmpty() } ?: obj.sign
                    val url = info.rawUrl
                        ?.takeIf { it.isNotBlank() }
                        ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) }
                        ?: PathUtils.directFileUrl(serverBase, normalizedPath, sign = sign)
                    Result.success(url)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
        }

        if (refreshResult is RefreshAttemptResult.Refreshed) {
            val activeType = activeEngineType.value
            val (finalUrl, sameOriginHeaders) = resolveHttpUrlForEngine(
                initialUrl = refreshResult.newUrl,
                engineType = activeType,
                isCrypt = false,
                isLocalFile = false,
            )
            val prevSource = engineController.currentSource
            val refreshedSource = (prevSource ?: PlaybackSource(
                playbackUrl = finalUrl,
                title = obj.name,
            )).copy(
                playbackUrl = finalUrl,
                headers = sameOriginHeaders,
                isHlsTranscode = false,
                initialPositionSeconds = currentPositionSeconds.coerceAtLeast(0.0),
                initialPlaybackRate = currentPlaybackRate.coerceIn(0.25f, 4.0f),
            )
            engineController.prepareSource(
                itemKey = normalizedPath,
                source = refreshedSource,
                requestedEngineType = activeType,
                resetItemGuards = false,
            )
            engineController.emitNotice(VideoPlayerPolicy.SIGNED_URL_REFRESHED_NOTICE)
        }

        return refreshResult
    }

    /**
     * Attaches an external sibling subtitle file directly to `libmpv` so `libass` / PGS bitmap
     * rendering handles full effects without Compose double-subtitles.
     *
     * - For Crypt subtitles: registers an ephemeral `127.0.0.1` loopback session on
     *   [com.openlist.android.core.ucdp.CryptLocalProxyServer] (`allowTailPrefetch = false`) so
     *   ZERO decrypted plaintext bytes ever touch disk; session is revoked on track switch,
     *   subtitle clear, engine switch, or screen disposal.
     * - For non-Crypt subtitles: resolves the redirect chain; passes the final URL directly when
     *   no auth header is required, or caches locally when same-origin auth is needed.
     */
    suspend fun attachExternalSubtitleOnMpv(
        candidatePath: String,
        candidateName: String,
        candidateObj: OpenListObject,
    ) {
        val engine = activeEngine ?: return
        if (disposed || engine.engineType != PlayerEngineType.MPV) return

        var newLoopbackSubSession: RegisteredCryptSession? = null
        val urlOrLocalPath = try {
            withContext(Dispatchers.IO) {
                val cryptCtx = container.appState.cryptContext(server, candidatePath)
                if (cryptCtx != null) {
                    val registered = container.cryptProxyServer.registerSession(
                        context = cryptCtx,
                        virtualOrRemotePath = candidatePath,
                        fileName = candidateName,
                        allowTailPrefetch = false,
                    ) ?: throw IllegalStateException("无法启动加密字幕本地解密代理")
                    newLoopbackSubSession = registered
                    registered.proxyUrl
                } else {
                    val serverBase = server.normalizedBaseUrl ?: server.baseUrlString
                    val api = container.appState.api(server)
                    val password = container.appState.folderPassword(server.id, candidatePath)
                    val info = runCatching { api.getFile(candidatePath, password = password) }.getOrNull()
                    val sign = info?.sign?.takeIf { it.isNotEmpty() } ?: candidateObj.sign
                    val rawUrl = info?.rawUrl?.takeIf { it.isNotBlank() }
                        ?.let { PathUtils.resolveMediaUrl(it, serverBase) }
                        ?: PathUtils.directFileUrl(serverBase, candidatePath, sign = sign)

                    val token = container.appState.tokenFor(server.id)
                    val resolved = signedUrlCoordinator.resolvePlaybackUrl(
                        initialUrl = rawUrl,
                        serverBaseUrl = serverBase,
                        authToken = token,
                    )
                    if (resolved.sameOriginHeaders.isEmpty()) {
                        resolved.finalUrl
                    } else {
                        val ext = PathUtils.fileExtension(candidateName).ifEmpty { "srt" }
                        val cachedFile = container.previewFileCache.downloadToCache(
                            key = "mpv-sub|${server.id}|$candidatePath|${candidateObj.size}",
                            extension = ext,
                            url = resolved.finalUrl,
                            headers = resolved.sameOriginHeaders,
                        )
                        cachedFile.absolutePath
                    }
                }
            }
        } catch (t: Throwable) {
            newLoopbackSubSession?.let { unregisterLoopbackSession(it) }
            throw t
        }

        // Re-verify engine identity & lifecycle after IO hop before mutating libmpv
        if (disposed || activeEngine !== engine || activeEngineType.value != PlayerEngineType.MPV) {
            newLoopbackSubSession?.let { unregisterLoopbackSession(it) }
            return
        }

        val priorSubSession = activeLoopbackSubtitleSession
        activeLoopbackSubtitleSession = newLoopbackSubSession
        if (priorSubSession != null && priorSubSession !== newLoopbackSubSession) {
            unregisterLoopbackSession(priorSubSession)
        }

        engine.clearExternalSubtitles()
        engine.attachExternalSubtitle(urlOrLocalPath, candidateName)
    }

    fun clearExternalSubtitlesOnEngine() {
        invalidateLoopbackSubtitleSession()
        engineController.clearExternalSubtitles()
    }

    fun play() = engineController.play()
    fun pause() = engineController.pause()
    fun togglePlayPause() = engineController.togglePlayPause()
    fun seekTo(positionSeconds: Double) = engineController.seekTo(positionSeconds)
    fun setPlaybackRate(rate: Float) = engineController.setPlaybackRate(rate)
    fun setAspectMode(mode: VideoAspectMode) = engineController.setAspectMode(mode)
    fun selectAudioTrack(trackId: String) = engineController.selectAudioTrack(trackId)
    fun selectSubtitleTrack(trackId: String?) = engineController.selectSubtitleTrack(trackId)

    fun dispose() {
        if (disposed) return
        disposed = true
        guardrailJob?.cancel()
        guardrailJob = null
        engineController.release()
        invalidateLoopbackCryptSession()
        invalidateLoopbackSubtitleSession()
        controllerScope.cancel()
    }

    private fun unregisterLoopbackSession(reg: RegisteredCryptSession) {
        runCatching { container.cryptProxyServer.unregisterSession(reg.sessionId) }
        runCatching { reg.session.invalidate() }
    }

    private fun invalidateLoopbackCryptSession() {
        val prior = activeLoopbackCryptSession
        activeLoopbackCryptSession = null
        prior?.let { unregisterLoopbackSession(it) }
    }

    private fun invalidateLoopbackSubtitleSession() {
        val prior = activeLoopbackSubtitleSession
        activeLoopbackSubtitleSession = null
        prior?.let { unregisterLoopbackSession(it) }
    }
}
