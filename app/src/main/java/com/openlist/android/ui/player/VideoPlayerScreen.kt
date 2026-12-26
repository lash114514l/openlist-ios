package com.openlist.android.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.model.FsGetResponse
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.ucdp.RegisteredCryptSession
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.core.util.SubtitleParser
import com.openlist.android.core.util.SubtitleTrack
import com.openlist.android.core.util.TextEncodingDetector
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.player.engine.EngineError
import com.openlist.android.player.engine.ExternalSubtitleFormats
import com.openlist.android.player.engine.MpvConfigBuilder
import com.openlist.android.player.engine.PlaybackEngineFactory
import com.openlist.android.player.engine.PlaybackSource
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.player.engine.RefreshAttemptResult
import com.openlist.android.player.engine.SubtitleRenderOwner
import com.openlist.android.player.engine.VideoAspectMode
import com.openlist.android.service.AppContainer
import com.openlist.android.service.ExternalPlayerLauncher
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.FloatingGlassCapsule
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.IosGreenDark
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosOrangeDark
import com.openlist.android.ui.theme.IosPurpleDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalAmbientBackdrop
import com.openlist.android.ui.theme.LocalContentBackdrop
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.OpenListTheme
import com.openlist.android.ui.theme.liquidGlass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

private data class ResolvedVideoSource(
    val playbackUrl: String,
    val rawPlaybackUrl: String = playbackUrl,
    val externalUrl: String?,
    val isLocalFile: Boolean,
    val isCrypt: Boolean,
    val isHlsTranscode: Boolean,
    val transcodeProfile: String = "",
    val provider: String = "",
    val effectiveSize: Long = 0L,
    val effectiveSign: String = "",
    val effectiveThumb: String = "",
    val relatedFiles: List<OpenListObject> = emptyList(),
    val cryptSessionKey: String? = null,
    val loopbackCryptSession: RegisteredCryptSession? = null,
    val sameOriginHeaders: Map<String, String> = emptyMap(),
    val archivePasswordStripped: Boolean = false,
)

private data class DiscoveredSubtitleCandidate(
    val id: String,
    val name: String,
    val path: String,
    val obj: OpenListObject,
)

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoPlayerScreen(
    container: AppContainer,
    server: ServerConfig,
    initialPath: String,
    initialObject: OpenListObject,
    playlist: List<Pair<String, OpenListObject>>,
    localFile: File? = null,
    directUrlOverride: String? = null,
    onDismiss: () -> Unit,
) {
    OpenListTheme(darkTheme = true) {
        VideoPlayerContent(
            container = container,
            server = server,
            initialPath = initialPath,
            initialObject = initialObject,
            playlist = playlist,
            localFile = localFile,
            directUrlOverride = directUrlOverride,
            onDismiss = onDismiss,
        )
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoPlayerContent(
    container: AppContainer,
    server: ServerConfig,
    initialPath: String,
    initialObject: OpenListObject,
    playlist: List<Pair<String, OpenListObject>>,
    localFile: File?,
    directUrlOverride: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by container.appState.settings.collectAsState()
    val favorites by container.appState.favorites.collectAsState()
    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeDownloads by container.offlineManager.activeTasks.collectAsState()

    val normalizedInitialPath = remember(initialPath) { PathUtils.normalizePath(initialPath) }
    val effectivePlaylist = remember(playlist, normalizedInitialPath, initialObject) {
        val cleaned = playlist.map { (p, obj) -> PathUtils.normalizePath(p) to obj }
        if (cleaned.isEmpty()) {
            listOf(normalizedInitialPath to initialObject)
        } else if (cleaned.none { it.first == normalizedInitialPath }) {
            listOf(normalizedInitialPath to initialObject) + cleaned
        } else {
            cleaned
        }
    }

    val initialIdx = remember(effectivePlaylist, normalizedInitialPath) {
        effectivePlaylist.indexOfFirst { it.first == normalizedInitialPath }.coerceAtLeast(0)
    }

    var currentIndex by remember(effectivePlaylist, initialIdx) { mutableIntStateOf(initialIdx) }
    val currentEntry = effectivePlaylist.getOrElse(currentIndex) { normalizedInitialPath to initialObject }
    val currentPath = currentEntry.first
    val currentObj = currentEntry.second

    val cryptLockToken = remember { "video-player-${UUID.randomUUID()}" }

    // Playback & resolution state
    var resolvedSource by remember { mutableStateOf<ResolvedVideoSource?>(null) }
    var isLoadingSource by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var forceTranscodeNonce by remember { mutableIntStateOf(0) }
    var isSwitchingEngine by remember { mutableStateOf(false) }

    // Player UI & layout state
    var playbackRate by remember { mutableFloatStateOf(1.0f) }
    var aspectMode by remember { mutableStateOf(VideoAspectMode.FIT) }
    var isFullscreen by remember { mutableStateOf(false) }
    var pipSourceRectHint by remember { mutableStateOf<Rect?>(null) }
    var isInPiPMode by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activity?.isInPictureInPictureMode == true
            } else {
                false
            },
        )
    }

    // Auto-resume banner
    var resumeBannerSeconds by remember { mutableStateOf<Double?>(null) }

    // Modal sheets & action busy states
    var showPlaylistSheet by remember { mutableStateOf(false) }
    var showTrackSheet by remember { mutableStateOf(false) }
    var showExternalPlayerSheet by remember { mutableStateOf(false) }
    var isSavingToGallery by remember { mutableStateOf(false) }
    var isPreparingShare by remember { mutableStateOf(false) }
    var hasLoadedCurrentTrack by remember { mutableStateOf(false) }

    // Storyboard state
    val storyboardFrames = remember { mutableStateListOf<StoryboardFrame>() }
    var isLoadingStoryboard by remember { mutableStateOf(false) }

    // Subtitle state
    var selectedSubtitleId by remember { mutableStateOf<String?>(null) }
    var activeSubtitleTrack by remember { mutableStateOf<SubtitleTrack?>(null) }
    var isLoadingSubtitle by remember { mutableStateOf(false) }
    var subtitleError by remember { mutableStateOf<String?>(null) }
    var subtitleOffsetSeconds by remember { mutableDoubleStateOf(0.0) }

    // Error / end-of-track deduplication guards
    var handledErrorRef by remember { mutableStateOf<EngineError?>(null) }
    var handledEndedKey by remember { mutableStateOf<String?>(null) }

    // Keep PiP state synced with Activity configuration changes
    LaunchedEffect(configuration, activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            isInPiPMode = activity?.isInPictureInPictureMode == true
        }
    }

    // Suspend background audio player on entry
    LaunchedEffect(Unit) {
        container.audioPlayerManager.suspendForExternalPlayback()
    }

    // Keep updated references for network interceptor, listeners & disposal
    val latestServer by rememberUpdatedState(server)
    val latestCurrentPath by rememberUpdatedState(currentPath)
    val latestCurrentObj by rememberUpdatedState(currentObj)
    val latestResolvedSource by rememberUpdatedState(resolvedSource)
    val latestIsLoadingSource by rememberUpdatedState(isLoadingSource)
    val latestHasLoadedCurrentTrack by rememberUpdatedState(hasLoadedCurrentTrack)
    val latestSettings by rememberUpdatedState(settings)
    val latestCurrentIndex by rememberUpdatedState(currentIndex)
    val latestPlaylist by rememberUpdatedState(effectivePlaylist)

    // Build same-origin OkHttpClient for Media3 & SignedUrlRefreshCoordinator:
    // - Attaches raw Authorization header ONLY for non-crypt same-origin server requests
    // - Strips Authorization on any cross-origin redirect or 127.0.0.1 local Crypt proxy hop
    // - Ensures a sensible User-Agent header is present
    val serverBase = remember(server) { server.normalizedBaseUrl ?: server.baseUrlString }
    val mediaOkHttpClient = remember(server.id, serverBase) {
        OpenListApi.transferClient.newBuilder()
            .addNetworkInterceptor { chain ->
                val original = chain.request()
                val reqUrl = original.url.toString()
                val isLoopbackCrypt = latestResolvedSource?.isCrypt == true &&
                    PathUtils.isLoopbackHost(original.url.host)
                val token = container.appState.tokenFor(latestServer.id)
                val builder = original.newBuilder()
                if (original.header("User-Agent").isNullOrBlank()) {
                    builder.header("User-Agent", MpvConfigBuilder.DEFAULT_USER_AGENT)
                }
                if (!isLoopbackCrypt && token.isNotEmpty() && PathUtils.isSameOrigin(reqUrl, serverBase)) {
                    builder.header("Authorization", token)
                } else {
                    builder.removeHeader("Authorization")
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    val initialEngineType = remember(server.id) {
        val preferred = PlayerEngineType.fromId(container.appState.settings.value.preferredVideoEngineId)
        if (preferred == PlayerEngineType.MPV && PlaybackEngineFactory.isMpvAvailable()) {
            PlayerEngineType.MPV
        } else {
            PlayerEngineType.MEDIA3
        }
    }

    val playerViewModel = remember(context, server.id, mediaOkHttpClient) {
        VideoPlayerViewModel(
            context = context,
            container = container,
            server = server,
            mediaOkHttpClient = mediaOkHttpClient,
            initialEngineType = initialEngineType,
        )
    }

    val activeEngineType by playerViewModel.activeEngineType.collectAsState()
    val activeEngine by playerViewModel.activeEngineFlow.collectAsState()
    val snapshot by playerViewModel.snapshot.collectAsState()

    val isPlaying = snapshot.isPlaying
    val isBuffering = snapshot.isBuffering || isSwitchingEngine
    val currentSeconds = snapshot.positionSeconds
    val durationSeconds = snapshot.durationSeconds
    val bufferedRatio = snapshot.bufferedRatio
    val videoWidth = snapshot.videoWidth
    val videoHeight = snapshot.videoHeight

    val latestCurrentSeconds by rememberUpdatedState(currentSeconds)
    val latestDurationSeconds by rememberUpdatedState(durationSeconds)
    val latestPlaybackRate by rememberUpdatedState(playbackRate)

    // External sibling subtitle candidates filtered dynamically by active engine capabilities
    // (Media3: .srt/.vtt/.ass/.ssa; libmpv: adds .sup PGS bitmap subtitles).
    val subtitleCandidates = remember(resolvedSource, currentPath, activeEngineType) {
        val parentDir = PathUtils.parentPath(currentPath)
        resolvedSource?.relatedFiles.orEmpty()
            .filter { rel ->
                !rel.isDir && ExternalSubtitleFormats.isSupported(rel.name, activeEngineType)
            }
            .map { rel ->
                val subPath = PathUtils.join(parentDir, rel.name)
                DiscoveredSubtitleCandidate(
                    id = subPath,
                    name = rel.name,
                    path = subPath,
                    obj = rel,
                )
            }
    }

    // Surface coordinator status notices as Snackbars
    LaunchedEffect(playerViewModel) {
        playerViewModel.statusNotice.collect { notice ->
            snackbarHostState.showSnackbar(notice)
        }
    }

    fun restoreWindowState() {
        val act = activity ?: return
        val window = act.window ?: return
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        resetWindowBrightness(act)
        WindowCompat.getInsetsController(window, view)
            .show(WindowInsetsCompat.Type.systemBars())
    }

    fun saveWatchProgress(
        forceImmediate: Boolean,
        overridePositionSeconds: Double? = null,
    ) {
        val source = latestResolvedSource ?: return
        if (!latestHasLoadedCurrentTrack || latestIsLoadingSource) return
        val snap = playerViewModel.snapshot.value
        val dur = snap.durationSeconds.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val pos = (overridePositionSeconds ?: snap.positionSeconds)
            .takeIf { it.isFinite() }
            ?.coerceAtLeast(0.0)
            ?: 0.0
        val effectiveDur = if (dur > 0.0) dur else latestDurationSeconds
        if (pos <= 0.0 && effectiveDur <= 0.0) return
        container.appState.recordHistory(
            server = server,
            path = latestCurrentPath,
            name = latestCurrentObj.name,
            size = source.effectiveSize.takeIf { it > 0L } ?: latestCurrentObj.size,
            isVideo = true,
            thumb = source.effectiveThumb.ifEmpty { latestCurrentObj.thumb },
            sign = source.effectiveSign.ifEmpty { latestCurrentObj.sign },
            positionSeconds = pos,
            durationSeconds = effectiveDur,
            forceImmediatePersist = forceImmediate,
        )
    }

    fun triggerTranscodeFallback(manual: Boolean) {
        val source = latestResolvedSource
        if (source?.isLocalFile == true) {
            if (manual) {
                scope.launch { snackbarHostState.showSnackbar("当前正在播放离线本地文件，无需转码") }
            }
            return
        }
        if (source?.isCrypt == true) {
            if (manual) {
                scope.launch { snackbarHostState.showSnackbar("端到端加密文件不支持服务端 HLS 转码") }
            }
            return
        }
        if (source?.isHlsTranscode == true) {
            if (manual) {
                scope.launch { snackbarHostState.showSnackbar("当前已在使用 HLS 转码流") }
            }
            return
        }
        forceTranscodeNonce += 1
    }

    fun switchToIndex(nextIdx: Int, saveBeforeSwitch: Boolean = true) {
        if (nextIdx !in latestPlaylist.indices || nextIdx == currentIndex) return
        if (saveBeforeSwitch) {
            saveWatchProgress(forceImmediate = true)
        }
        currentIndex = nextIdx
        forceTranscodeNonce = 0
        resumeBannerSeconds = null
        handledErrorRef = null
        handledEndedKey = null
    }

    fun selectExternalSubtitle(subId: String?) {
        selectedSubtitleId = subId
        val liveEngineType = playerViewModel.activeEngineType.value
        if (subId == null) {
            activeSubtitleTrack = null
            subtitleError = null
            if (liveEngineType == PlayerEngineType.MPV) {
                playerViewModel.clearExternalSubtitlesOnEngine()
            } else {
                playerViewModel.selectSubtitleTrack(null)
            }
        } else if (liveEngineType == PlayerEngineType.MEDIA3) {
            // Ensure Media3 embedded text track is off so Compose overlay owns subtitle rendering.
            playerViewModel.selectSubtitleTrack(null)
        } else {
            // On libmpv, libass / PGS owns rendering; keep Compose overlay empty.
            activeSubtitleTrack = null
        }
    }

    fun selectEmbeddedSubtitle(trackId: String?) {
        selectedSubtitleId = null
        activeSubtitleTrack = null
        subtitleError = null
        if (trackId == null && playerViewModel.activeEngineType.value == PlayerEngineType.MPV) {
            playerViewModel.clearExternalSubtitlesOnEngine()
        }
        playerViewModel.selectSubtitleTrack(trackId)
    }

    suspend fun fetchFreshRemoteUrlForCurrent(): Result<String> = withContext(Dispatchers.IO) {
        try {
            var api = container.appState.api(server)
            val folderPwd = container.appState.folderPassword(server.id, latestCurrentPath)
            val info = try {
                api.getFile(latestCurrentPath, password = folderPwd)
            } catch (_: OpenListApiError.Unauthorized) {
                if (container.appState.reauthenticateIfNeeded(server)) {
                    api = container.appState.api(server)
                    api.getFile(latestCurrentPath, password = folderPwd)
                } else {
                    throw OpenListApiError.Unauthorized("登录已过期，无法刷新播放地址")
                }
            }
            val sign = info.sign.takeIf { it.isNotEmpty() } ?: latestCurrentObj.sign
            val freshUrl = info.rawUrl
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) }
                ?: PathUtils.directFileUrl(serverBase, latestCurrentPath, sign = sign)
            Result.success(freshUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun switchPlaybackEngine(target: PlayerEngineType) {
        if (isSwitchingEngine) return
        if (target == playerViewModel.activeEngineType.value) return
        if (target == PlayerEngineType.MPV && !PlaybackEngineFactory.isMpvAvailable()) {
            scope.launch { snackbarHostState.showSnackbar("当前构建未启用 libmpv 播放内核") }
            return
        }
        val src = latestResolvedSource ?: return
        val priorSnapshot = playerViewModel.snapshot.value
        val capturedPos = priorSnapshot.positionSeconds.coerceAtLeast(0.0)
        val capturedRate = latestPlaybackRate
        val wasPlaying = priorSnapshot.isPlaying
        saveWatchProgress(forceImmediate = true, overridePositionSeconds = capturedPos)

        isSwitchingEngine = true
        errorMessage = null
        handledErrorRef = null
        scope.launch {
            try {
                val result = playerViewModel.switchEngine(
                    target = target,
                    currentPath = latestCurrentPath,
                    currentObj = latestCurrentObj,
                    basePlaybackUrl = src.rawPlaybackUrl,
                    isCrypt = src.isCrypt,
                    isLocalFile = src.isLocalFile,
                    isHlsTranscode = src.isHlsTranscode,
                    currentPositionSeconds = capturedPos,
                    currentPlaybackRate = capturedRate,
                    resumePlaying = wasPlaying,
                    refreshUrlBlock = if (!src.isCrypt && !src.isLocalFile && !src.isHlsTranscode) {
                        { fetchFreshRemoteUrlForCurrent() }
                    } else {
                        null
                    },
                )
                playerViewModel.engineController.currentSource?.let { updatedPlaybackSource ->
                    resolvedSource = src.copy(
                        playbackUrl = updatedPlaybackSource.playbackUrl,
                        cryptSessionKey = updatedPlaybackSource.cryptSessionKey,
                        loopbackCryptSession = null,
                        sameOriginHeaders = updatedPlaybackSource.headers,
                    )
                }
                if (result.fallbackReason == null) {
                    snackbarHostState.showSnackbar("已切换至 ${result.actualType.displayName}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val safePath = if (src.isCrypt) "<crypt>" else latestCurrentPath
                AppLogger.w("VideoPlayer", "Engine switch failed for $safePath: ${t.message}")
                snackbarHostState.showSnackbar("切换播放内核失败：${t.message ?: "未知错误"}")
            } finally {
                isSwitchingEngine = false
            }
        }
    }

    val ephemeralExportFiles = remember { mutableListOf<File>() }

    fun isInsideCryptTemp(file: File): Boolean = runCatching {
        val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
        val filePath = file.canonicalFile.path
        filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }.getOrDefault(false)

    // Save watch progress immediately on Playing -> Paused transitions
    var wasPlaying by remember { mutableStateOf(false) }
    LaunchedEffect(isPlaying) {
        if (wasPlaying && !isPlaying && hasLoadedCurrentTrack) {
            saveWatchProgress(forceImmediate = true)
        }
        wasPlaying = isPlaying
    }

    // Handle natural playback completion & auto-play next episode
    LaunchedEffect(snapshot.hasEnded, currentPath, reloadNonce) {
        val endKey = "$currentPath|$reloadNonce"
        if (snapshot.hasEnded && hasLoadedCurrentTrack && handledEndedKey != endKey) {
            handledEndedKey = endKey
            val endPos = snapshot.durationSeconds.takeIf { it > 0.0 } ?: snapshot.positionSeconds
            saveWatchProgress(forceImmediate = true, overridePositionSeconds = endPos)
            if (latestSettings.autoPlayNext && latestCurrentIndex + 1 < latestPlaylist.size) {
                switchToIndex(latestCurrentIndex + 1, saveBeforeSwitch = false)
            }
        }
    }

    // Observe engine errors: signed URL auto-refresh, MPV -> Media3 auto-downgrade, Media3 -> HLS transcode
    LaunchedEffect(snapshot.error, activeEngine, currentPath) {
        val err = snapshot.error ?: return@LaunchedEffect
        if (err === handledErrorRef || isSwitchingEngine) return@LaunchedEffect
        handledErrorRef = err

        val src = latestResolvedSource
        val decision = playerViewModel.engineController.evaluateEngineError(
            error = err,
            source = playerViewModel.engineController.currentSource,
            autoTryTranscodeEnabled = latestSettings.autoTryTranscode,
        )

        when (decision.action) {
            PlaybackFailureAction.REFRESH_SIGNED_URL -> {
                val refreshPos = snapshot.positionSeconds.coerceAtLeast(0.0)
                val refreshResult = playerViewModel.attemptSignedUrlRefresh(
                    normalizedPath = latestCurrentPath,
                    obj = latestCurrentObj,
                    currentPositionSeconds = refreshPos,
                    currentPlaybackRate = latestPlaybackRate,
                )
                when (refreshResult) {
                    is RefreshAttemptResult.Refreshed -> {
                        errorMessage = null
                        handledErrorRef = null
                        playerViewModel.engineController.currentSource?.let { refreshedSource ->
                            resolvedSource = src?.copy(
                                playbackUrl = refreshedSource.playbackUrl,
                                rawPlaybackUrl = refreshResult.newUrl,
                                externalUrl = if (src.isCrypt || src.isLocalFile) null else refreshResult.newUrl,
                                isHlsTranscode = false,
                                sameOriginHeaders = refreshedSource.headers,
                            )
                        }
                    }
                    is RefreshAttemptResult.CooldownActive -> {
                        errorMessage = "播放链接已失效，请稍后重试（${(refreshResult.remainingMillis / 1000L).coerceAtLeast(1L)}s）"
                    }
                    is RefreshAttemptResult.Exhausted -> {
                        errorMessage = "播放链接自动刷新次数已达上限，请点击重试"
                    }
                    is RefreshAttemptResult.Failed -> {
                        errorMessage = "播放链接刷新失败：${refreshResult.reason}"
                    }
                }
            }

            PlaybackFailureAction.AUTO_DOWNGRADE_TO_MEDIA3 -> {
                if (src != null) {
                    val resumePos = snapshot.positionSeconds.coerceAtLeast(0.0)
                    val resumeRate = latestPlaybackRate
                    isSwitchingEngine = true
                    errorMessage = null
                    try {
                        playerViewModel.switchEngine(
                            target = PlayerEngineType.MEDIA3,
                            currentPath = latestCurrentPath,
                            currentObj = latestCurrentObj,
                            basePlaybackUrl = src.rawPlaybackUrl,
                            isCrypt = src.isCrypt,
                            isLocalFile = src.isLocalFile,
                            isHlsTranscode = src.isHlsTranscode,
                            currentPositionSeconds = resumePos,
                            currentPlaybackRate = resumeRate,
                            resumePlaying = true,
                        )
                        handledErrorRef = null
                        playerViewModel.engineController.currentSource?.let { downgradedSource ->
                            resolvedSource = src.copy(
                                playbackUrl = downgradedSource.playbackUrl,
                                cryptSessionKey = downgradedSource.cryptSessionKey,
                                loopbackCryptSession = null,
                                sameOriginHeaders = downgradedSource.headers,
                            )
                        }
                        decision.notice?.let { playerViewModel.engineController.emitNotice(it) }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        errorMessage = "自动切换 Media3 失败：${t.message ?: err.message}"
                    } finally {
                        isSwitchingEngine = false
                    }
                } else {
                    errorMessage = "播放失败：${err.message}"
                }
            }

            PlaybackFailureAction.AUTO_TRY_HLS_TRANSCODE -> {
                decision.notice?.let { snackbarHostState.showSnackbar(it) }
                triggerTranscodeFallback(manual = false)
            }

            PlaybackFailureAction.SHOW_ERROR -> {
                errorMessage = decision.errorMessage ?: "播放失败：${err.message}"
            }
        }
    }

    // Deterministic engine, Crypt session, ephemeral temp file, and history cleanup on screen exit
    DisposableEffect(playerViewModel) {
        onDispose {
            saveWatchProgress(forceImmediate = true)
            playerViewModel.dispose()
            container.appLockManager.setEncryptedContentActive(false, cryptLockToken)
            val exportsToDelete = ephemeralExportFiles.toList()
            ephemeralExportFiles.clear()
            if (exportsToDelete.isNotEmpty()) {
                container.appScope.launch(Dispatchers.IO) {
                    exportsToDelete.forEach { container.previewFileCache.deleteEphemeralFile(it) }
                }
            }
            container.appScope.launch { container.appState.flushHistoryNow() }
        }
    }

    // Pause on lifecycle ON_STOP unless in Picture-in-Picture mode
    DisposableEffect(lifecycleOwner, playerViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        isInPiPMode = activity?.isInPictureInPictureMode == true
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        activity?.isInPictureInPictureMode == true
                    isInPiPMode = inPip
                    if (!inPip && playerViewModel.snapshot.value.isPlaying) {
                        playerViewModel.pause()
                    }
                    saveWatchProgress(forceImmediate = true)
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        isInPiPMode = activity?.isInPictureInPictureMode == true
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Keep screen on while actively playing
    DisposableEffect(activity, isPlaying) {
        val window = activity?.window
        if (isPlaying) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Fullscreen landscape orientation (phones only) + immersive system bars
    DisposableEffect(activity, view, isFullscreen, layoutInfo.isTabletDevice) {
        val window = activity?.window
        if (window != null) {
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isFullscreen) {
                if (!layoutInfo.isTabletDevice) {
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {}
    }

    // Unconditionally restore orientation, system bars, keep-screen-on, brightness, and PiP auto-enter on exit
    DisposableEffect(activity, view) {
        onDispose {
            PipController.updatePipParams(
                activity = activity,
                state = PipState(isPlaying = false, autoEnterAllowed = false),
            )
            restoreWindowState()
        }
    }

    // Picture-in-Picture RemoteAction transport receiver & dynamic params sync
    val canEnterPiP = remember(activity) { PipController.isSupported(activity) }

    PipActionEffect(
        enabled = canEnterPiP,
        onRewind = {
            val target = (latestCurrentSeconds - PipController.PIP_SEEK_DELTA_SECONDS).coerceAtLeast(0.0)
            playerViewModel.seekTo(target)
            saveWatchProgress(forceImmediate = true, overridePositionSeconds = target)
        },
        onTogglePlayPause = {
            playerViewModel.togglePlayPause()
        },
        onForward = {
            val dur = latestDurationSeconds
            val rawTarget = latestCurrentSeconds + PipController.PIP_SEEK_DELTA_SECONDS
            val target = if (dur > 0.0) rawTarget.coerceAtMost(dur) else rawTarget
            playerViewModel.seekTo(target)
            saveWatchProgress(forceImmediate = true, overridePositionSeconds = target)
        },
    )

    LaunchedEffect(activity, isPlaying, videoWidth, videoHeight, pipSourceRectHint, hasLoadedCurrentTrack) {
        PipController.updatePipParams(
            activity = activity,
            state = PipState(
                isPlaying = isPlaying,
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                sourceRectHint = pipSourceRectHint,
                autoEnterAllowed = hasLoadedCurrentTrack,
            ),
        )
    }

    BackHandler {
        when {
            showTrackSheet -> showTrackSheet = false
            showExternalPlayerSheet -> showExternalPlayerSheet = false
            showPlaylistSheet -> showPlaylistSheet = false
            isFullscreen -> isFullscreen = false
            else -> {
                saveWatchProgress(forceImmediate = true)
                restoreWindowState()
                onDismiss()
            }
        }
    }

    // Resolve playback source on track change / reload / manual or auto HLS transcode
    LaunchedEffect(currentPath, reloadNonce, forceTranscodeNonce) {
        hasLoadedCurrentTrack = false
        isLoadingSource = true
        errorMessage = null
        resolvedSource = null
        selectedSubtitleId = null
        activeSubtitleTrack = null
        subtitleError = null
        subtitleOffsetSeconds = 0.0
        storyboardFrames.clear()
        isLoadingStoryboard = false
        resumeBannerSeconds = null
        handledErrorRef = null
        handledEndedKey = null

        playerViewModel.resetForNewItem()

        val wantTranscode = forceTranscodeNonce > 0
        val targetEngine = playerViewModel.activeEngineType.value
        var uncommittedResolved: ResolvedVideoSource? = null

        try {
            val resolved = withContext(Dispatchers.IO) {
                resolvePlaybackSource(
                    container = container,
                    server = server,
                    path = currentPath,
                    obj = currentObj,
                    explicitLocalFile = if (currentPath == normalizedInitialPath) localFile else null,
                    explicitDirectUrl = if (currentPath == normalizedInitialPath) directUrlOverride else null,
                    preferTranscode = wantTranscode,
                    engineType = targetEngine,
                    playerViewModel = playerViewModel,
                )
            }
            uncommittedResolved = resolved

            resolvedSource = resolved
            container.appLockManager.setEncryptedContentActive(resolved.isCrypt, cryptLockToken)

            // Auto-select preferred external sibling subtitle when enabled
            val parentDir = PathUtils.parentPath(currentPath)
            val discoveredSubs = resolved.relatedFiles
                .filter { rel ->
                    !rel.isDir && ExternalSubtitleFormats.isSupported(rel.name, targetEngine)
                }
                .map { rel ->
                    val subPath = PathUtils.join(parentDir, rel.name)
                    DiscoveredSubtitleCandidate(
                        id = subPath,
                        name = rel.name,
                        path = subPath,
                        obj = rel,
                    )
                }
            if (settings.autoLoadSubtitles && discoveredSubs.isNotEmpty()) {
                val videoStem = PathUtils.fileStem(currentObj.name).lowercase(Locale.ROOT)
                val preferred = discoveredSubs.firstOrNull {
                    PathUtils.fileStem(it.name).lowercase(Locale.ROOT).startsWith(videoStem)
                } ?: discoveredSubs.first()
                selectedSubtitleId = preferred.id
            }

            // Check auto-resume watch history
            val savedHistory = container.appState.historyItem(server.id, currentPath)
            val savedPos = savedHistory?.positionSeconds ?: 0.0
            val savedDur = savedHistory?.durationSeconds ?: 0.0
            val shouldResume = settings.autoResumePlayback &&
                savedPos >= 3.0 &&
                (savedDur <= 0.0 || (savedDur - savedPos > 5.0 && savedPos / savedDur < 0.96))
            val initialPosSeconds = if (shouldResume) savedPos else 0.0
            if (shouldResume) {
                resumeBannerSeconds = savedPos
            }

            val playbackSource = PlaybackSource(
                playbackUrl = resolved.playbackUrl,
                title = currentObj.name,
                isCrypt = resolved.isCrypt,
                isLocalFile = resolved.isLocalFile,
                isHlsTranscode = resolved.isHlsTranscode,
                headers = resolved.sameOriginHeaders,
                cryptSessionKey = resolved.cryptSessionKey,
                initialPositionSeconds = initialPosSeconds,
                initialPlaybackRate = playbackRate,
            )

            playerViewModel.preparePlayback(
                itemKey = currentPath,
                source = playbackSource,
                requestedEngineType = targetEngine,
                resetItemGuards = true,
                loopbackCryptSession = resolved.loopbackCryptSession,
            )
            uncommittedResolved = null
            hasLoadedCurrentTrack = true
            isLoadingSource = false

            if (resolved.isHlsTranscode) {
                val label = resolved.transcodeProfile.ifBlank { "HLS" }
                snackbarHostState.showSnackbar("已切换至服务端转码播放 ($label)")
            }
        } catch (ce: CancellationException) {
            uncommittedResolved?.let {
                playerViewModel.releaseUncommittedCryptTransport(it.cryptSessionKey, it.loopbackCryptSession)
            }
            throw ce
        } catch (t: Throwable) {
            uncommittedResolved?.let {
                playerViewModel.releaseUncommittedCryptTransport(it.cryptSessionKey, it.loopbackCryptSession)
            }
            val safePath = if (container.appState.cryptContext(server, currentPath) != null) "<crypt>" else currentPath
            AppLogger.w("VideoPlayer", "Failed to resolve video source for $safePath: ${t.message}")
            isLoadingSource = false
            errorMessage = t.message ?: "无法加载视频播放地址"
        }
    }

    // Auto-dismiss 5-second resume pill
    LaunchedEffect(resumeBannerSeconds) {
        if (resumeBannerSeconds != null) {
            delay(5_000L)
            resumeBannerSeconds = null
        }
    }

    // Periodic watch-history persistence (~3.5s while playing)
    LaunchedEffect(activeEngine, resolvedSource) {
        while (isActive) {
            delay(3_500L)
            if (playerViewModel.snapshot.value.isPlaying) {
                saveWatchProgress(forceImmediate = false)
            }
        }
    }

    // Async Storyboard keyframe extraction (skipped for HLS, Crypt, & loopback proxy)
    LaunchedEffect(resolvedSource, durationSeconds > 1.0) {
        val src = resolvedSource ?: return@LaunchedEffect
        if (storyboardFrames.isNotEmpty() || isLoadingStoryboard) return@LaunchedEffect
        if (src.isHlsTranscode || src.isCrypt || shouldSkipStoryboardExtraction(src.rawPlaybackUrl)) {
            return@LaunchedEffect
        }
        val api = container.appState.api(server)
        val headers = if (src.isLocalFile) emptyMap() else api.authHeadersForUrl(src.rawPlaybackUrl)
        isLoadingStoryboard = true
        try {
            extractStoryboardFrames(
                url = src.rawPlaybackUrl,
                headers = headers,
                durationHintSeconds = durationSeconds,
                onFrameReady = { frame ->
                    withContext(Dispatchers.Main) {
                        storyboardFrames.add(frame)
                    }
                },
            )
        } finally {
            isLoadingStoryboard = false
        }
    }

    // Gate libmpv external subtitle attachment (`sub-add`) until media has loaded so it never
    // races with async `loadfile`.
    val isMpvMediaReady = activeEngineType != PlayerEngineType.MPV ||
        snapshot.hasLoadedFirstFrame ||
        snapshot.durationSeconds > 0.0 ||
        snapshot.videoWidth > 0 ||
        snapshot.isPlaying ||
        snapshot.audioTracks.isNotEmpty() ||
        snapshot.subtitleTracks.isNotEmpty()

    // Load external subtitle:
    // - On libmpv: attach directly to libmpv so libass / PGS renders full effects (Compose overlay stays null)
    // - On Media3: disable embedded text track (SubtitleRenderOwner.COMPOSE_OVERLAY) and parse into Compose SubtitleOverlay
    LaunchedEffect(selectedSubtitleId, subtitleCandidates, activeEngine, activeEngineType, isMpvMediaReady) {
        val targetId = selectedSubtitleId
        if (targetId == null) {
            activeSubtitleTrack = null
            subtitleError = null
            isLoadingSubtitle = false
            return@LaunchedEffect
        }
        val candidate = subtitleCandidates.firstOrNull { it.id == targetId }
        if (candidate == null) {
            selectedSubtitleId = null
            activeSubtitleTrack = null
            subtitleError = null
            isLoadingSubtitle = false
            return@LaunchedEffect
        }
        if (activeEngineType == PlayerEngineType.MPV && !isMpvMediaReady) {
            return@LaunchedEffect
        }

        isLoadingSubtitle = true
        subtitleError = null
        try {
            if (activeEngineType == PlayerEngineType.MPV) {
                activeSubtitleTrack = null
                playerViewModel.attachExternalSubtitleOnMpv(
                    candidatePath = candidate.path,
                    candidateName = candidate.name,
                    candidateObj = candidate.obj,
                )
                subtitleError = null
            } else {
                playerViewModel.selectSubtitleTrack(null)
                val parsedTrack = withContext(Dispatchers.IO) {
                    val cryptCtx = container.appState.cryptContext(server, candidate.path)
                    val bytes = if (cryptCtx != null) {
                        val session = container.cryptProxyServer.createDirectSession(
                            context = cryptCtx,
                            virtualOrRemotePath = candidate.path,
                            fileName = candidate.name,
                            allowTailPrefetch = false,
                        ) ?: throw IllegalStateException("无法创建加密字幕解密会话")
                        try {
                            session.fetchDecryptedData(maxBytes = 5L * 1024L * 1024L)
                        } finally {
                            session.invalidate()
                        }
                    } else {
                        val api = container.appState.api(server)
                        val password = container.appState.folderPassword(server.id, candidate.path)
                        val info = runCatching { api.getFile(candidate.path, password = password) }.getOrNull()
                        val sign = info?.sign?.takeIf { it.isNotEmpty() } ?: candidate.obj.sign
                        val url = info?.rawUrl?.takeIf { it.isNotBlank() }
                            ?.let { PathUtils.resolveMediaUrl(it, serverBase) }
                            ?: PathUtils.directFileUrl(serverBase, candidate.path, sign = sign)
                        api.downloadData(url, maxBytes = 5L * 1024L * 1024L)
                    }
                    val decoded = TextEncodingDetector.decode(bytes)
                    if (decoded.isBinary) {
                        SubtitleTrack.EMPTY
                    } else {
                        SubtitleParser.parse(decoded.text)
                    }
                }
                if (parsedTrack.isEmpty) {
                    activeSubtitleTrack = null
                    subtitleError = "未解析出有效字幕条目"
                } else {
                    activeSubtitleTrack = parsedTrack
                    subtitleError = null
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val safeSubName = if (container.appState.cryptContext(server, candidate.path) != null) "<crypt>" else candidate.name
            AppLogger.w("VideoPlayer", "Subtitle load failed for $safeSubName: ${t.message}")
            activeSubtitleTrack = null
            subtitleError = "字幕加载失败：${t.message ?: "未知错误"}"
        } finally {
            isLoadingSubtitle = false
        }
    }

    // Derived UI state
    val isFavorite = remember(favorites, server.id, currentPath) {
        container.appState.isFavorite(server.id, isFolder = false, path = currentPath)
    }
    val isOfflineDownloaded = remember(offlineRecords, server.id, currentPath, localFile) {
        (currentPath == normalizedInitialPath && localFile?.exists() == true) ||
            container.offlineManager.isDownloaded(server.id, currentPath)
    }
    val isOfflineDownloading = remember(activeDownloads, server.id, currentPath) {
        container.offlineManager.isDownloading(server.id, currentPath)
    }

    fun enterPiPMode() {
        val snap = playerViewModel.snapshot.value
        val pipState = PipState(
            isPlaying = snap.isPlaying,
            videoWidth = snap.videoWidth,
            videoHeight = snap.videoHeight,
            sourceRectHint = pipSourceRectHint,
            autoEnterAllowed = hasLoadedCurrentTrack,
        )
        PipController.enterPip(activity, pipState)
            .onSuccess {
                isInPiPMode = true
            }
            .onFailure { err ->
                scope.launch { snackbarHostState.showSnackbar("无法进入画中画：${err.message}") }
            }
    }

    fun copyDirectLink(
        url: String?,
        label: String = "直链",
        archivePasswordAlreadyStripped: Boolean = false,
    ) {
        if (url.isNullOrBlank() || ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl(url)) {
            scope.launch {
                snackbarHostState.showSnackbar("本地/加密代理流无法复制外部直链")
            }
            return
        }
        val strippedPass = archivePasswordAlreadyStripped || PathUtils.containsArchivePassword(url)
        val safeUrl = PathUtils.sanitizedShareUrl(url)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, safeUrl))
        scope.launch {
            val msg = if (strippedPass) {
                "已复制$label（已自动移除压缩包密码）"
            } else {
                "已复制$label"
            }
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun saveVideoToGallery() {
        if (isSavingToGallery) return
        val src = resolvedSource ?: return
        isSavingToGallery = true
        scope.launch {
            var ephemeralCryptTemp: File? = null
            try {
                val localSourceFile: File = withContext(Dispatchers.IO) {
                    val existingLocal = (if (currentPath == normalizedInitialPath) localFile else null)
                        ?.takeIf { it.exists() }
                        ?: container.offlineManager.localFile(server.id, currentPath)
                        ?: if (src.isLocalFile) parseLocalFileFromUri(src.rawPlaybackUrl)?.takeIf { it.exists() && it.isFile } else null
                    if (existingLocal != null) {
                        existingLocal
                    } else if (src.isCrypt) {
                        val cryptCtx = container.appState.cryptContext(server, currentPath)
                            ?: throw IllegalStateException("未找到加密配置")
                        val session = container.cryptProxyServer.createDirectSession(
                            context = cryptCtx,
                            virtualOrRemotePath = currentPath,
                            fileName = currentObj.name,
                            allowTailPrefetch = false,
                        ) ?: throw IllegalStateException("无法创建解密会话")
                        val target = container.previewFileCache.createEphemeralCryptFile(currentObj.name)
                        ephemeralCryptTemp = target
                        try {
                            session.downloadDecryptedToFile(target)
                            target
                        } finally {
                            session.invalidate()
                        }
                    } else if (src.isHlsTranscode) {
                        throw IllegalStateException("HLS 转码流无法直接保存至相册，请切换原画或离线下载")
                    } else {
                        val api = container.appState.api(server)
                        val ext = PathUtils.fileExtension(currentObj.name).ifEmpty { "mp4" }
                        container.previewFileCache.downloadToCache(
                            key = "gallery-video|${server.id}|$currentPath|${currentObj.size}",
                            extension = ext,
                            url = src.rawPlaybackUrl,
                            headers = api.authHeadersForUrl(src.rawPlaybackUrl),
                        )
                    }
                }
                val result = container.offlineManager.saveFileToGallery(
                    file = localSourceFile,
                    displayName = currentObj.name,
                    isVideo = true,
                )
                result.onSuccess {
                    snackbarHostState.showSnackbar("已保存至系统相册")
                }.onFailure { err ->
                    snackbarHostState.showSnackbar("保存失败：${err.message ?: "未知错误"}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                snackbarHostState.showSnackbar("保存失败：${t.message ?: "未知错误"}")
            } finally {
                ephemeralCryptTemp?.let { tempFile ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        container.previewFileCache.deleteEphemeralFile(tempFile)
                    }
                }
                isSavingToGallery = false
            }
        }
    }

    fun shareCurrentVideo() {
        if (isPreparingShare) return
        val src = resolvedSource ?: return
        isPreparingShare = true
        scope.launch {
            try {
                val existingLocal = (if (currentPath == normalizedInitialPath) localFile else null)
                    ?.takeIf { it.exists() }
                    ?: container.offlineManager.localFile(server.id, currentPath)
                    ?: if (src.isLocalFile) parseLocalFileFromUri(src.rawPlaybackUrl)?.takeIf { it.exists() && it.isFile } else null

                if (existingLocal != null) {
                    val shareFile = if (isInsideCryptTemp(existingLocal)) {
                        withContext(Dispatchers.IO) {
                            container.previewFileCache.createShareExportFile(currentObj.name).also { dst ->
                                existingLocal.copyTo(dst, overwrite = true)
                            }
                        }.also { ephemeralExportFiles.add(it) }
                    } else {
                        existingLocal
                    }
                    val uri = container.previewFileCache.contentUri(context, shareFile)
                    val mime = PathUtils.mimeTypeForName(currentObj.name)
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = if (mime.startsWith("video/")) mime else "video/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, currentObj.name)
                        clipData = ClipData.newRawUri(currentObj.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(shareIntent, "分享视频").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(chooser)
                } else if (!src.isCrypt &&
                    !src.externalUrl.isNullOrBlank() &&
                    !ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl(src.externalUrl)
                ) {
                    val strippedPass = src.archivePasswordStripped || PathUtils.containsArchivePassword(src.externalUrl)
                    val safeShareUrl = PathUtils.sanitizedShareUrl(src.externalUrl)
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, currentObj.name)
                        putExtra(Intent.EXTRA_TEXT, "${currentObj.name}\n$safeShareUrl")
                    }
                    val chooser = Intent.createChooser(shareIntent, "分享视频链接").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(chooser)
                    if (strippedPass) {
                        snackbarHostState.showSnackbar("分享链接已自动移除压缩包密码")
                    }
                } else {
                    snackbarHostState.showSnackbar("加密流请先离线下载后再分享")
                }
            } catch (t: Throwable) {
                snackbarHostState.showSnackbar("分享失败：${t.message ?: "未知错误"}")
            } finally {
                isPreparingShare = false
            }
        }
    }

    fun launchExternalVideoPlayer(app: ExternalPlayerApp) {
        val src = latestResolvedSource
        val allowed = VideoPlayerPolicy.canAllowExternalPlayerExport(
            isLocalFile = src?.isLocalFile == true,
            isCrypt = src?.isCrypt == true,
            externalUrl = src?.externalUrl,
        )
        val urlToLaunch = if (allowed) src?.externalUrl?.let { PathUtils.sanitizedShareUrl(it) } else null
        if (urlToLaunch.isNullOrBlank() || ExternalPlayerLauncher.isBlockedLocalOrLoopbackUrl(urlToLaunch)) {
            scope.launch {
                snackbarHostState.showSnackbar("离线/加密代理流不支持直接唤起外部播放器")
            }
            return
        }
        val res = ExternalPlayerLauncher.launch(
            context = context,
            app = app,
            url = urlToLaunch,
            title = latestCurrentObj.name,
        )
        res.onSuccess {
            if (playerViewModel.snapshot.value.isPlaying) {
                playerViewModel.pause()
            }
        }.onFailure { err ->
            scope.launch {
                snackbarHostState.showSnackbar(err.message ?: "无法唤起外部播放器")
            }
        }
    }

    val latestCanEnterPiP by rememberUpdatedState(canEnterPiP)
    val latestSubtitleCandidates by rememberUpdatedState(subtitleCandidates)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestRestoreWindowState by rememberUpdatedState { restoreWindowState() }
    val latestSaveWatchProgress by rememberUpdatedState { forceImmediate: Boolean, overridePos: Double? ->
        saveWatchProgress(forceImmediate = forceImmediate, overridePositionSeconds = overridePos)
    }
    val latestEnterPiPMode by rememberUpdatedState { enterPiPMode() }
    val latestTriggerTranscodeFallback by rememberUpdatedState { manual: Boolean ->
        triggerTranscodeFallback(manual = manual)
    }
    val latestSwitchToIndex by rememberUpdatedState { idx: Int -> switchToIndex(idx) }
    val latestSwitchPlaybackEngine by rememberUpdatedState { target: PlayerEngineType ->
        switchPlaybackEngine(target)
    }
    val canSwitchEngine = remember { PlaybackEngineFactory.isMpvAvailable() }

    // Single hoisted theater surface so layout transitions (phone/tablet/two-pane/fullscreen/PiP)
    // never recreate or flicker the active engine SurfaceView / PlayerView.
    // All StateFlows and MutableState/rememberUpdatedState delegates are read INSIDE the
    // movableContentOf lambda so HUD, scrubber, buffering spinner, and SubtitleOverlay recompose live.
    val theaterSurface = remember(playerViewModel) {
        movableContentOf<Modifier> { surfaceModifier ->
            val surfaceColors = LocalOpenListColors.current
            val liveEngine by playerViewModel.activeEngineFlow.collectAsState()
            val liveEngineType by playerViewModel.activeEngineType.collectAsState()
            val liveSnapshot by playerViewModel.snapshot.collectAsState()
            val liveSettings by container.appState.settings.collectAsState()
            val liveIsPlaying = liveSnapshot.isPlaying
            val liveIsBuffering = liveSnapshot.isBuffering || isSwitchingEngine
            val liveCurrentSeconds = liveSnapshot.positionSeconds
            val liveDurationSeconds = liveSnapshot.durationSeconds
            val liveBufferedRatio = liveSnapshot.bufferedRatio
            val liveResolved = resolvedSource
            val livePlaylist = latestPlaylist
            val liveSubtitleCandidates = latestSubtitleCandidates

            LiquidGlassBackdropHost(
                modifier = surfaceModifier.background(Color.Black),
                content = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (liveEngine != null) {
                            key(liveEngine) {
                                liveEngine!!.VideoSurface(
                                    aspectMode = aspectMode,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .onGloballyPositioned { coords ->
                                            pipSourceRectHint = coords.toAndroidWindowRect()
                                        },
                                )
                            }
                        }

                        // Subtle ambient top & bottom edge vignettes for luminous glass contrast
                        Column(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Black.copy(alpha = 0.28f), Color.Transparent),
                                        ),
                                    ),
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(60.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.34f)),
                                        ),
                                    ),
                            )
                        }
                    }
                },
                overlay = {
                    val canOpenExternal = VideoPlayerPolicy.canAllowExternalPlayerExport(
                        isLocalFile = liveResolved?.isLocalFile == true,
                        isCrypt = liveResolved?.isCrypt == true,
                        externalUrl = liveResolved?.externalUrl,
                    )
                    // Gesture & HUD overlay (automatically hides chrome in PiP)
                    TheaterGestureOverlay(
                        title = latestCurrentObj.name,
                        isPlaying = liveIsPlaying,
                        currentSeconds = liveCurrentSeconds,
                        durationSeconds = liveDurationSeconds,
                        bufferedRatio = liveBufferedRatio,
                        playbackRate = playbackRate,
                        aspectMode = aspectMode,
                        isFullscreen = isFullscreen,
                        isUsingTranscode = liveResolved?.isHlsTranscode == true,
                        transcodeProfile = liveResolved?.transcodeProfile.orEmpty(),
                        canEnterPiP = latestCanEnterPiP,
                        isInPiPMode = isInPiPMode,
                        onTogglePlayPause = { playerViewModel.togglePlayPause() },
                        onSeekTo = { sec ->
                            playerViewModel.seekTo(sec)
                            latestSaveWatchProgress(true, sec)
                        },
                        onChangeRate = { rate ->
                            playbackRate = rate
                            playerViewModel.setPlaybackRate(rate)
                        },
                        onToggleAspectMode = {
                            val next = aspectMode.toggled()
                            aspectMode = next
                            playerViewModel.setAspectMode(next)
                        },
                        onEnterPiP = { latestEnterPiPMode() },
                        onRequestTranscode = { latestTriggerTranscodeFallback(true) },
                        onToggleFullscreen = { isFullscreen = !isFullscreen },
                        subtitleSlot = { controlsVisible, isLocked ->
                            SubtitleOverlay(
                                track = activeSubtitleTrack,
                                currentSeconds = liveCurrentSeconds,
                                offsetSeconds = subtitleOffsetSeconds,
                                fontScale = liveSettings.subtitleFontScale,
                                renderOwner = liveSnapshot.subtitleRenderOwner,
                                bottomPadding = if (!isInPiPMode && controlsVisible && !isLocked) 78.dp else 18.dp,
                            )
                        },
                        storyboardFrames = storyboardFrames,
                        hasSubtitles = liveSnapshot.subtitleTracks.isNotEmpty() || liveSubtitleCandidates.isNotEmpty(),
                        subtitleActive = selectedSubtitleId != null || liveSnapshot.activeSubtitleTrackId != null,
                        hasPlaylist = livePlaylist.size > 1,
                        hasPreviousEpisode = currentIndex > 0,
                        hasNextEpisode = currentIndex + 1 < livePlaylist.size,
                        canOpenExternalPlayer = canOpenExternal,
                        activeEngineType = liveEngineType,
                        canSwitchEngine = canSwitchEngine,
                        hasAudioTracks = liveSnapshot.audioTracks.isNotEmpty(),
                        onBack = {
                            latestSaveWatchProgress(true, null)
                            latestRestoreWindowState()
                            latestOnDismiss()
                        },
                        onOpenSubtitles = { showTrackSheet = true },
                        onOpenPlaylist = { showPlaylistSheet = true },
                        onOpenExternalPlayer = { showExternalPlayerSheet = true },
                        onPreviousEpisode = { latestSwitchToIndex(currentIndex - 1) },
                        onNextEpisode = { latestSwitchToIndex(currentIndex + 1) },
                        onSwitchEngine = {
                            val next = if (liveEngineType == PlayerEngineType.MEDIA3) {
                                PlayerEngineType.MPV
                            } else {
                                PlayerEngineType.MEDIA3
                            }
                            latestSwitchPlaybackEngine(next)
                        },
                        onOpenTrackSheet = { showTrackSheet = true },
                    )

                    // Clear Liquid Glass loading / buffering orb
                    if ((isLoadingSource || liveIsBuffering) && errorMessage == null) {
                        GlassCircle(
                            size = 56.dp,
                            clear = true,
                            chromaticAberration = true,
                            modifier = Modifier.align(Alignment.Center),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                color = Color.White,
                                strokeWidth = 2.6.dp,
                            )
                        }
                    }

                    // 5s dismissible Clear Liquid Glass Auto-Resume floating pill
                    AnimatedVisibility(
                        visible = resumeBannerSeconds != null && !isInPiPMode && errorMessage == null,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 12.dp, bottom = 68.dp),
                    ) {
                        val resumedAt = resumeBannerSeconds ?: 0.0
                        FloatingGlassCapsule(
                            clear = true,
                            chromaticAberration = true,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Replay,
                                contentDescription = null,
                                tint = IosTealDark,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "已续播至 ${Formatters.formatDuration(resumedAt)}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = Color.White,
                            )
                            Text(
                                text = "·",
                                color = Color.White.copy(alpha = 0.45f),
                            )
                            Text(
                                text = "从头播放",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = IosTealDark,
                                modifier = Modifier.clickable {
                                    playerViewModel.seekTo(0.0)
                                    resumeBannerSeconds = null
                                    latestSaveWatchProgress(true, 0.0)
                                },
                            )
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭提示",
                                tint = Color.White.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { resumeBannerSeconds = null },
                            )
                        }
                    }

                    // Real GPU Liquid Glass Error overlay with Retry & HLS Transcode fallback
                    if (errorMessage != null && !isInPiPMode) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.64f))
                                .padding(20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            GlassCard(
                                modifier = Modifier
                                    .widthIn(max = 360.dp)
                                    .fillMaxWidth(),
                                cornerRadius = 22.dp,
                                useBackdrop = true,
                                elevated = true,
                                blurRadius = 20.dp,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 22.dp, vertical = 20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ErrorOutline,
                                        contentDescription = null,
                                        tint = surfaceColors.danger,
                                        modifier = Modifier.size(34.dp),
                                    )
                                    Text(
                                        text = errorMessage.orEmpty(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        GlassButton(
                                            onClick = {
                                                errorMessage = null
                                                handledErrorRef = null
                                                reloadNonce += 1
                                            },
                                            prominent = true,
                                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Refresh,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("重试", fontWeight = FontWeight.SemiBold)
                                        }
                                        if (liveResolved?.isLocalFile != true &&
                                            liveResolved?.isCrypt != true &&
                                            liveResolved?.isHlsTranscode != true
                                        ) {
                                            GlassButton(
                                                onClick = {
                                                    errorMessage = null
                                                    handledErrorRef = null
                                                    latestTriggerTranscodeFallback(true)
                                                },
                                                prominent = false,
                                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.AutoAwesome,
                                                    contentDescription = null,
                                                    tint = IosOrangeDark,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("尝试转码", color = Color.White)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
    }

    val renderVideoDetailCards: @Composable (includeStoryboard: Boolean, includeInlinePlaylist: Boolean) -> Unit = { includeStoryboard, includeInlinePlaylist ->
        // 1. Metadata & Actions Card
        VideoInfoAndActionsCard(
            title = currentObj.name,
            fileSize = resolvedSource?.effectiveSize?.takeIf { it > 0L } ?: currentObj.size,
            provider = resolvedSource?.provider.orEmpty(),
            isHlsTranscode = resolvedSource?.isHlsTranscode == true,
            transcodeProfile = resolvedSource?.transcodeProfile.orEmpty(),
            isCrypt = resolvedSource?.isCrypt == true,
            isLocalFile = resolvedSource?.isLocalFile == true,
            playlistIndex = currentIndex,
            playlistCount = effectivePlaylist.size,
            isFavorite = isFavorite,
            isOfflineDownloaded = isOfflineDownloaded,
            isOfflineDownloading = isOfflineDownloading,
            isSavingToGallery = isSavingToGallery,
            isPreparingShare = isPreparingShare,
            onToggleFavorite = {
                scope.launch {
                    val nowFav = container.appState.toggleFavorite(server, currentPath, currentObj)
                    snackbarHostState.showSnackbar(if (nowFav) "已加入收藏" else "已取消收藏")
                }
            },
            onDownloadOffline = {
                if (isOfflineDownloaded) {
                    scope.launch { snackbarHostState.showSnackbar("该视频已离线缓存") }
                } else if (isOfflineDownloading) {
                    scope.launch { snackbarHostState.showSnackbar("正在后台离线下载中") }
                } else {
                    val folderPwd = container.appState.folderPassword(server.id, currentPath)
                    container.offlineManager.enqueue(server, currentPath, currentObj, folderPwd)
                    scope.launch { snackbarHostState.showSnackbar("已加入离线下载队列") }
                }
            },
            onSaveToGallery = { saveVideoToGallery() },
            onCopyLink = {
                copyDirectLink(
                    url = resolvedSource?.externalUrl,
                    label = "视频直链",
                    archivePasswordAlreadyStripped = resolvedSource?.archivePasswordStripped == true,
                )
            },
            onShare = { shareCurrentVideo() },
        )

        // 2. Prev / Next Episode + Playlist Card (with inline list in two-pane right inspector)
        if (effectivePlaylist.size > 1) {
            EpisodeNavigationCard(
                currentIndex = currentIndex,
                totalCount = effectivePlaylist.size,
                onPrevious = { switchToIndex(currentIndex - 1) },
                onNext = { switchToIndex(currentIndex + 1) },
                onOpenPlaylist = { showPlaylistSheet = true },
            )
            if (includeInlinePlaylist) {
                InlinePlaylistCard(
                    playlist = effectivePlaylist,
                    currentIndex = currentIndex,
                    onSelectIndex = { idx -> switchToIndex(idx) },
                )
            }
        }

        // 3. Storyboard Keyframe Strip (5 frames @ 10/28/48/68/86%)
        if (includeStoryboard) {
            StoryboardStrip(
                frames = storyboardFrames,
                isLoading = isLoadingStoryboard,
                onSeekTo = { targetSec ->
                    playerViewModel.seekTo(targetSec)
                    saveWatchProgress(forceImmediate = true, overridePositionSeconds = targetSec)
                },
            )
        }

        // 4. External Subtitle Card (.srt / .vtt / .ass / .ssa / .sup tracks + Compose ±0.5s offset controls)
        if (subtitleCandidates.isNotEmpty()) {
            ExternalSubtitleCard(
                candidates = subtitleCandidates,
                selectedId = selectedSubtitleId,
                renderOwner = snapshot.subtitleRenderOwner,
                isLoading = isLoadingSubtitle,
                errorMessage = subtitleError,
                offsetSeconds = subtitleOffsetSeconds,
                onSelectSubtitle = { id -> selectExternalSubtitle(id) },
                onAdjustOffset = { delta ->
                    if (snapshot.subtitleRenderOwner == SubtitleRenderOwner.COMPOSE_OVERLAY) {
                        subtitleOffsetSeconds = (subtitleOffsetSeconds + delta).coerceIn(-30.0, 30.0)
                    }
                },
                onResetOffset = {
                    if (snapshot.subtitleRenderOwner == SubtitleRenderOwner.COMPOSE_OVERLAY) {
                        subtitleOffsetSeconds = 0.0
                    }
                },
            )
        }

        // 5. External Player Launcher Card
        ExternalPlayerCard(
            externalUrl = if (resolvedSource?.isCrypt == true) null else resolvedSource?.externalUrl,
            title = currentObj.name,
            onLaunchPlayer = { app -> launchExternalVideoPlayer(app) },
        )

        // 6. Related Files Card
        val relatedFiles = resolvedSource?.relatedFiles.orEmpty()
        if (relatedFiles.isNotEmpty()) {
            RelatedFilesCard(
                related = relatedFiles,
                serverBase = serverBase,
                parentDir = PathUtils.parentPath(currentPath),
                isCryptDirectory = resolvedSource?.isCrypt == true,
                onCopyRelatedLink = { rel ->
                    if (resolvedSource?.isCrypt == true) {
                        scope.launch { snackbarHostState.showSnackbar("加密目录文件不支持复制外部直链") }
                    } else {
                        val relPath = PathUtils.join(PathUtils.parentPath(currentPath), rel.name)
                        val url = PathUtils.directFileUrl(serverBase, relPath, sign = rel.sign)
                        copyDirectLink(url, "文件直链")
                    }
                },
            )
        }
    }

    val useTwoPaneVideo = layoutInfo.useTwoPaneVideoLayout && !isFullscreen && !isInPiPMode
    val isTabletPortrait = layoutInfo.isTabletOrWide && !layoutInfo.useTwoPaneVideoLayout && !isFullscreen && !isInPiPMode

    // Main root UI wrapped in LiquidGlassBackdropHost so every floating header orb, storyboard strip,
    // and detail GlassCard refracts the live ambient background with zero self-sampling recursion.
    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            AmbientGlassBackground()
        },
        overlay = { rootBackdrop ->
            CompositionLocalProvider(LocalAmbientBackdrop provides rootBackdrop) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Top navigation header (hidden in fullscreen and PiP)
                        if (!isFullscreen && !isInPiPMode) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(
                                        horizontal = if (layoutInfo.isTabletOrWide) 16.dp else 12.dp,
                                        vertical = 8.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TheaterGlassCircleButton(
                                    size = 38.dp,
                                    onClick = {
                                        saveWatchProgress(forceImmediate = true)
                                        restoreWindowState()
                                        onDismiss()
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "返回",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = currentObj.name,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (effectivePlaylist.size > 1) {
                                            "${server.displayName} · 第 ${currentIndex + 1} / ${effectivePlaylist.size} 集"
                                        } else {
                                            server.displayName
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.secondaryLabel,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (activeEngineType == PlayerEngineType.MPV) {
                                    PlayerStatusBadge(
                                        text = "libmpv",
                                        tint = IosTealDark,
                                        icon = Icons.Rounded.Memory,
                                    )
                                }
                                if (resolvedSource?.isHlsTranscode == true) {
                                    val profileText = resolvedSource?.transcodeProfile?.ifBlank { "HLS" } ?: "HLS"
                                    PlayerStatusBadge(
                                        text = "HLS · $profileText",
                                        tint = IosOrangeDark,
                                        icon = Icons.Rounded.AutoAwesome,
                                    )
                                } else if (resolvedSource?.isCrypt == true) {
                                    PlayerStatusBadge(
                                        text = "加密直连",
                                        tint = IosPurpleDark,
                                        icon = Icons.Rounded.Lock,
                                    )
                                } else if (resolvedSource?.isLocalFile == true) {
                                    PlayerStatusBadge(
                                        text = "离线本地",
                                        tint = IosGreenDark,
                                        icon = Icons.Rounded.OfflinePin,
                                    )
                                }
                            }
                        }

                        when {
                            isFullscreen || isInPiPMode -> {
                                theaterSurface(Modifier.fillMaxSize())
                            }

                            useTwoPaneVideo -> {
                                // iPadOS Landscape Two-Pane Theater: Left theater + storyboard, Right scrollable inspector
                                val inspectorWidth = when {
                                    layoutInfo.widthDp >= 1160.dp -> 400.dp
                                    layoutInfo.widthDp >= 980.dp -> 368.dp
                                    else -> 340.dp
                                }
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .navigationBarsPadding(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .padding(start = 16.dp, end = 12.dp, bottom = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(Color.Black),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            theaterSurface(Modifier.fillMaxSize())
                                        }

                                        StoryboardStrip(
                                            frames = storyboardFrames,
                                            isLoading = isLoadingStoryboard,
                                            onSeekTo = { targetSec ->
                                                playerViewModel.seekTo(targetSec)
                                                saveWatchProgress(forceImmediate = true, overridePositionSeconds = targetSec)
                                            },
                                        )
                                    }

                                    Column(
                                        modifier = Modifier
                                            .width(inspectorWidth)
                                            .fillMaxHeight()
                                            .verticalScroll(rememberScrollState())
                                            .padding(end = 16.dp, bottom = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        renderVideoDetailCards(false, true)
                                        Spacer(modifier = Modifier.height(8.dp))
                                    }
                                }
                            }

                            isTabletPortrait -> {
                                // Tablet Portrait: height-constrained 16:9 theater + centered 760dp detail cards
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color.Black),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    theaterSurface(
                                        Modifier
                                            .heightIn(max = layoutInfo.heightDp * 0.46f)
                                            .aspectRatio(16f / 9f, matchHeightConstraintsFirst = false),
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .navigationBarsPadding(),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .widthIn(max = 760.dp)
                                            .fillMaxWidth()
                                            .padding(horizontal = 20.dp, vertical = 16.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        renderVideoDetailCards(true, false)
                                        Spacer(modifier = Modifier.height(12.dp))
                                    }
                                }
                            }

                            else -> {
                                // Compact Phone Portrait (100% unchanged geometry)
                                theaterSurface(
                                    Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f),
                                )

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = 14.dp, vertical = 14.dp)
                                        .navigationBarsPadding(),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    renderVideoDetailCards(true, false)
                                    Spacer(modifier = Modifier.height(12.dp))
                                }
                            }
                        }
                    }

                    // Snackbar notifications
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 12.dp),
                    )
                }
            }
        },
    )

    // Playlist Selector Liquid Glass Sheet
    if (showPlaylistSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ModalBottomSheet(
            onDismissRequest = { showPlaylistSheet = false },
            sheetState = sheetState,
            containerColor = Color.Transparent,
            contentColor = Color.White,
            shape = sheetShape,
            dragHandle = null,
        ) {
            PlayerLiquidGlassSheetContainer(sheetShape = sheetShape) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.List,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "播放列表 (${effectivePlaylist.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 18.dp,
                        useBackdrop = true,
                        elevated = false,
                        blurRadius = 16.dp,
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .padding(vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(effectivePlaylist) { idx, (_, epObj) ->
                                val selected = idx == currentIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            if (selected) colors.accent.copy(alpha = 0.22f) else Color.Transparent,
                                        )
                                        .clickable {
                                            showPlaylistSheet = false
                                            switchToIndex(idx)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "${idx + 1}",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = if (selected) colors.accent else colors.secondaryLabel,
                                        modifier = Modifier.width(26.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = epObj.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            ),
                                            color = if (selected) colors.accent else Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (epObj.size > 0L) {
                                            Text(
                                                text = Formatters.formatBytes(epObj.size),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.secondaryLabel,
                                            )
                                        }
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = "当前播放",
                                            tint = colors.accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                if (idx < effectivePlaylist.lastIndex) {
                                    IosHairlineDivider(startIndent = 44.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Unified Audio Track, Embedded/External Subtitle, & Engine Switcher Liquid Glass Sheet
    if (showTrackSheet) {
        val externalOptions = remember(subtitleCandidates, selectedSubtitleId) {
            subtitleCandidates.map { candidate ->
                ExternalSubtitleOption(
                    id = candidate.id,
                    name = candidate.name,
                    extension = ExternalSubtitleFormats.extensionOf(candidate.name),
                    isSelected = selectedSubtitleId == candidate.id,
                )
            }
        }
        val embeddedSubtitles = remember(snapshot.subtitleTracks) {
            snapshot.subtitleTracks.filter { !it.isExternal }
        }
        TrackSelectionSheet(
            activeEngineType = activeEngineType,
            canSwitchEngine = canSwitchEngine,
            subtitleRenderOwner = snapshot.subtitleRenderOwner,
            audioTracks = snapshot.audioTracks,
            embeddedSubtitleTracks = embeddedSubtitles,
            externalSubtitles = externalOptions,
            isLoadingExternalSubtitle = isLoadingSubtitle,
            subtitleError = subtitleError,
            subtitleOffsetSeconds = subtitleOffsetSeconds,
            subtitleFontScale = settings.subtitleFontScale,
            onSelectAudioTrack = { trackId ->
                playerViewModel.selectAudioTrack(trackId)
            },
            onSelectEmbeddedSubtitle = { trackId ->
                selectEmbeddedSubtitle(trackId)
            },
            onSelectExternalSubtitle = { subId ->
                selectExternalSubtitle(subId)
            },
            onChangeSubtitleOffset = { newOffset ->
                if (snapshot.subtitleRenderOwner == SubtitleRenderOwner.COMPOSE_OVERLAY) {
                    subtitleOffsetSeconds = newOffset.coerceIn(-30.0, 30.0)
                }
            },
            onChangeSubtitleFontScale = { scale ->
                container.appState.updateSettings { it.copy(subtitleFontScale = scale) }
            },
            onSwitchEngine = { targetEngine ->
                showTrackSheet = false
                switchPlaybackEngine(targetEngine)
            },
            onDismiss = { showTrackSheet = false },
        )
    }

    // Fullscreen External Player Liquid Glass Sheet
    if (showExternalPlayerSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ModalBottomSheet(
            onDismissRequest = { showExternalPlayerSheet = false },
            sheetState = sheetState,
            containerColor = Color.Transparent,
            contentColor = Color.White,
            shape = sheetShape,
            dragHandle = null,
        ) {
            PlayerLiquidGlassSheetContainer(sheetShape = sheetShape) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp),
                ) {
                    ExternalPlayerCard(
                        externalUrl = if (resolvedSource?.isCrypt == true) null else resolvedSource?.externalUrl,
                        title = currentObj.name,
                        onLaunchPlayer = { app ->
                            showExternalPlayerSheet = false
                            launchExternalVideoPlayer(app)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerLiquidGlassSheetContainer(
    sheetShape: RoundedCornerShape,
    content: @Composable () -> Unit,
) {
    val sheetBackdrop = rememberLayerBackdrop()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(sheetShape),
    ) {
        // Non-recursive sibling ambient backdrop for real GPU Liquid Glass refraction
        Box(
            modifier = Modifier
                .matchParentSize()
                .layerBackdrop(sheetBackdrop),
        ) {
            CompositionLocalProvider(LocalContentBackdrop provides null) {
                AmbientGlassBackground()
            }
        }

        CompositionLocalProvider(
            LocalContentBackdrop provides sheetBackdrop,
            LocalAmbientBackdrop provides sheetBackdrop,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(
                        shape = sheetShape,
                        elevated = true,
                        blurRadius = 22.dp,
                        chromaticAberration = false,
                    )
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerDarkGlassDragHandle()
                content()
            }
        }
    }
}

@Composable
private fun PlayerDarkGlassDragHandle() {
    val topRim = remember {
        Brush.horizontalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.08f),
                Color.White.copy(alpha = 0.38f),
                Color.White.copy(alpha = 0.08f),
            ),
        )
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.75.dp)
                .background(topRim),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .width(38.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.34f)),
        )
        Spacer(modifier = Modifier.height(10.dp))
    }
}

private fun parseLocalFileFromUri(rawUri: String): File? = runCatching {
    if (rawUri.startsWith("file:", ignoreCase = true)) {
        runCatching { File(java.net.URI(rawUri)) }.getOrNull()
            ?: Uri.parse(rawUri).path?.takeIf { it.isNotBlank() }?.let { File(it) }
    } else {
        null
    }
}.getOrNull()

private fun isInsideCryptTempDir(container: AppContainer, file: File): Boolean = runCatching {
    val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
    val filePath = file.canonicalFile.path
    filePath == dirPath || filePath.startsWith(dirPath + File.separator)
}.getOrDefault(false)

private suspend fun resolvePlaybackSource(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    explicitLocalFile: File?,
    explicitDirectUrl: String?,
    preferTranscode: Boolean,
    engineType: PlayerEngineType,
    playerViewModel: VideoPlayerViewModel,
): ResolvedVideoSource {
    val normalizedPath = PathUtils.normalizePath(path)
    val serverBase = server.normalizedBaseUrl ?: server.baseUrlString

    // 1. Offline local file (zero-network)
    val offlineFile = explicitLocalFile?.takeIf { it.exists() && it.isFile }
        ?: container.offlineManager.localFile(server.id, normalizedPath)
    if (offlineFile != null) {
        val archiveOuterPath = normalizedPath.substringBefore('!').ifBlank { normalizedPath }
        val isCryptLocal = isInsideCryptTempDir(container, offlineFile) ||
            container.appState.cryptContext(server, normalizedPath) != null ||
            container.appState.cryptContext(server, archiveOuterPath) != null
        val localUri = Uri.fromFile(offlineFile).toString()
        return ResolvedVideoSource(
            playbackUrl = localUri,
            rawPlaybackUrl = localUri,
            externalUrl = null,
            isLocalFile = true,
            isCrypt = isCryptLocal,
            isHlsTranscode = false,
            provider = if (isCryptLocal) "加密本地文件" else "离线缓存",
            effectiveSize = offlineFile.length().takeIf { it > 0L } ?: obj.size,
            effectiveSign = obj.sign,
            effectiveThumb = obj.thumb,
        )
    }

    // 2. Direct URL override (e.g., archive extract or media library pre-resolved URL)
    if (!preferTranscode && !explicitDirectUrl.isNullOrBlank()) {
        val trimmedOverride = explicitDirectUrl.trim()
        if (trimmedOverride.startsWith("file:", ignoreCase = true)) {
            val localUriFile = parseLocalFileFromUri(trimmedOverride)
            val isCryptTempFile = localUriFile != null && isInsideCryptTempDir(container, localUriFile)
            val archiveOuterPath = normalizedPath.substringBefore('!').ifBlank { normalizedPath }
            val hasCryptContext = container.appState.cryptContext(server, normalizedPath) != null ||
                container.appState.cryptContext(server, archiveOuterPath) != null
            val isCryptFile = isCryptTempFile || hasCryptContext
            return ResolvedVideoSource(
                playbackUrl = trimmedOverride,
                rawPlaybackUrl = trimmedOverride,
                externalUrl = null,
                isLocalFile = true,
                isCrypt = isCryptFile,
                isHlsTranscode = false,
                provider = if (isCryptFile) "加密本地文件" else "本地文件",
                effectiveSize = localUriFile?.takeIf { it.exists() && it.isFile }?.length()?.takeIf { it > 0L } ?: obj.size,
                effectiveSign = obj.sign,
                effectiveThumb = obj.thumb,
            )
        }
        val resolvedOverride = PathUtils.resolveMediaUrl(trimmedOverride, serverBase)
            ?: trimmedOverride
        val strippedPass = PathUtils.containsArchivePassword(resolvedOverride)
        val safeExternalUrl = PathUtils.sanitizedShareUrl(resolvedOverride)
        val (engineUrl, sameOriginHeaders) = playerViewModel.resolveHttpUrlForEngine(
            initialUrl = resolvedOverride,
            engineType = engineType,
            isCrypt = false,
            isLocalFile = false,
        )
        return ResolvedVideoSource(
            playbackUrl = engineUrl,
            rawPlaybackUrl = resolvedOverride,
            externalUrl = safeExternalUrl,
            isLocalFile = false,
            isCrypt = false,
            isHlsTranscode = false,
            provider = "直链播放",
            effectiveSize = obj.size,
            effectiveSign = obj.sign,
            effectiveThumb = obj.thumb,
            sameOriginHeaders = sameOriginHeaders,
            archivePasswordStripped = strippedPass,
        )
    }

    // 3. Rclone Crypt dual-path streaming transport
    //    - Media3: zero-loopback openlist-crypt:// direct DataSource (with loopback fallback)
    //    - libmpv: 127.0.0.1 HTTP/1.1 Range loopback proxy (zero auth headers)
    val cryptCtx = container.appState.cryptContext(server, normalizedPath)
    if (cryptCtx != null) {
        val transport = playerViewModel.createCryptTransport(
            cryptCtx = cryptCtx,
            normalizedPath = normalizedPath,
            fileName = obj.name,
            engineType = engineType,
        )
        return ResolvedVideoSource(
            playbackUrl = transport.playbackUrl,
            rawPlaybackUrl = transport.playbackUrl,
            externalUrl = null,
            isLocalFile = false,
            isCrypt = true,
            isHlsTranscode = false,
            provider = if (transport.isDirectCrypt) "Rclone Crypt (直连)" else "Rclone Crypt",
            effectiveSize = obj.size,
            effectiveSign = obj.sign,
            effectiveThumb = obj.thumb,
            cryptSessionKey = transport.cryptSessionKey,
            loopbackCryptSession = transport.registeredLoopbackSession,
            sameOriginHeaders = emptyMap(),
        )
    }

    // 4. Remote OpenList file metadata (with automatic 401 re-auth retry)
    var api = container.appState.api(server)
    val folderPassword = container.appState.folderPassword(server.id, normalizedPath)

    val fsInfo: FsGetResponse? = try {
        api.getFile(normalizedPath, password = folderPassword)
    } catch (_: OpenListApiError.Unauthorized) {
        if (container.appState.reauthenticateIfNeeded(server)) {
            api = container.appState.api(server)
            runCatching { api.getFile(normalizedPath, password = folderPassword) }.getOrNull()
        } else {
            null
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        AppLogger.w("VideoPlayer", "getFile failed for $normalizedPath: ${t.message}")
        null
    }

    val effectiveSign = fsInfo?.sign?.takeIf { it.isNotEmpty() } ?: obj.sign
    val directUrl = fsInfo?.rawUrl
        ?.takeIf { it.isNotBlank() }
        ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) }
        ?: PathUtils.directFileUrl(serverBase, normalizedPath, sign = effectiveSign)

    // 5. HLS Server Transcode (when requested via auto-fallback or manual button)
    if (preferTranscode) {
        val transcodeResp = try {
            api.requestTranscode(normalizedPath)
        } catch (_: OpenListApiError.Unauthorized) {
            if (container.appState.reauthenticateIfNeeded(server)) {
                api = container.appState.api(server)
                api.requestTranscode(normalizedPath)
            } else {
                throw OpenListApiError.Unauthorized("登录已过期，无法请求转码")
            }
        }
        val masterUrl = transcodeResp.masterUrl
            .takeIf { transcodeResp.transcode && it.isNotBlank() }
            ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) ?: raw }
            ?: throw IllegalStateException(
                transcodeResp.reason.ifBlank { "服务端未启用或不支持该视频的 HLS 转码" },
            )
        val (engineUrl, sameOriginHeaders) = playerViewModel.resolveHttpUrlForEngine(
            initialUrl = masterUrl,
            engineType = engineType,
            isCrypt = false,
            isLocalFile = false,
        )
        return ResolvedVideoSource(
            playbackUrl = engineUrl,
            rawPlaybackUrl = masterUrl,
            externalUrl = directUrl,
            isLocalFile = false,
            isCrypt = false,
            isHlsTranscode = true,
            transcodeProfile = transcodeResp.profile.ifBlank { "HLS" },
            provider = fsInfo?.provider.orEmpty(),
            effectiveSize = fsInfo?.size?.takeIf { it > 0L } ?: obj.size,
            effectiveSign = effectiveSign,
            effectiveThumb = fsInfo?.thumb?.ifEmpty { obj.thumb } ?: obj.thumb,
            relatedFiles = fsInfo?.safeRelated.orEmpty(),
            sameOriginHeaders = sameOriginHeaders,
        )
    }

    // Best-effort byte-range warmup for OpenList storage drivers
    runCatching { api.warmUpByteRangeIfNeeded(directUrl, maxAttempts = 2) }

    // Pre-resolve 302 redirect chain off main thread for libmpv so Authorization never leaks cross-origin
    val (engineUrl, sameOriginHeaders) = playerViewModel.resolveHttpUrlForEngine(
        initialUrl = directUrl,
        engineType = engineType,
        isCrypt = false,
        isLocalFile = false,
        refreshUrlBlock = {
            try {
                var refreshApi = container.appState.api(server)
                val refreshed = try {
                    refreshApi.getFile(normalizedPath, password = folderPassword)
                } catch (_: OpenListApiError.Unauthorized) {
                    if (container.appState.reauthenticateIfNeeded(server)) {
                        refreshApi = container.appState.api(server)
                        refreshApi.getFile(normalizedPath, password = folderPassword)
                    } else {
                        throw OpenListApiError.Unauthorized("登录已过期，无法刷新播放链接")
                    }
                }
                val refreshedSign = refreshed.sign.takeIf { it.isNotEmpty() } ?: effectiveSign
                val refreshedUrl = refreshed.rawUrl
                    ?.takeIf { it.isNotBlank() }
                    ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) }
                    ?: PathUtils.directFileUrl(serverBase, normalizedPath, sign = refreshedSign)
                Result.success(refreshedUrl)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        },
    )

    return ResolvedVideoSource(
        playbackUrl = engineUrl,
        rawPlaybackUrl = directUrl,
        externalUrl = directUrl,
        isLocalFile = false,
        isCrypt = false,
        isHlsTranscode = false,
        provider = fsInfo?.provider.orEmpty(),
        effectiveSize = fsInfo?.size?.takeIf { it > 0L } ?: obj.size,
        effectiveSign = effectiveSign,
        effectiveThumb = fsInfo?.thumb?.ifEmpty { obj.thumb } ?: obj.thumb,
        relatedFiles = fsInfo?.safeRelated.orEmpty(),
        sameOriginHeaders = sameOriginHeaders,
    )
}

@Composable
private fun PlayerStatusBadge(
    text: String,
    tint: Color,
    icon: ImageVector,
) {
    GlassPill(
        tint = tint,
        clear = true,
        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
            ),
            color = tint,
            maxLines = 1,
        )
    }
}

@Composable
private fun VideoInfoAndActionsCard(
    title: String,
    fileSize: Long,
    provider: String,
    isHlsTranscode: Boolean,
    transcodeProfile: String,
    isCrypt: Boolean,
    isLocalFile: Boolean,
    playlistIndex: Int,
    playlistCount: Int,
    isFavorite: Boolean,
    isOfflineDownloaded: Boolean,
    isOfflineDownloading: Boolean,
    isSavingToGallery: Boolean,
    isPreparingShare: Boolean,
    onToggleFavorite: () -> Unit,
    onDownloadOffline: () -> Unit,
    onSaveToGallery: () -> Unit,
    onCopyLink: () -> Unit,
    onShare: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        useBackdrop = true,
        elevated = true,
        blurRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = colors.label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            // Meta badges row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (fileSize > 0L) {
                    MetaTagChip(text = Formatters.formatBytes(fileSize))
                }
                if (playlistCount > 1) {
                    MetaTagChip(text = "${playlistIndex + 1} / $playlistCount")
                }
                if (isHlsTranscode) {
                    PlayerStatusBadge(
                        text = "HLS · ${transcodeProfile.ifBlank { "转码" }}",
                        tint = IosOrangeDark,
                        icon = Icons.Rounded.AutoAwesome,
                    )
                }
                if (isCrypt) {
                    PlayerStatusBadge(
                        text = "Crypt 加密",
                        tint = IosPurpleDark,
                        icon = Icons.Rounded.Lock,
                    )
                }
                if (isLocalFile) {
                    PlayerStatusBadge(
                        text = "离线本地",
                        tint = IosGreenDark,
                        icon = Icons.Rounded.OfflinePin,
                    )
                }
                if (provider.isNotBlank() && !isCrypt && !isLocalFile) {
                    MetaTagChip(text = provider)
                }
            }

            IosHairlineDivider(startIndent = 0.dp)

            // Action row matching iOS action bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                VideoActionButton(
                    icon = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    label = if (isFavorite) "已收藏" else "收藏",
                    tint = if (isFavorite) IosOrangeDark else colors.label,
                    onClick = onToggleFavorite,
                    modifier = Modifier.weight(1f),
                )
                VideoActionButton(
                    icon = when {
                        isOfflineDownloaded -> Icons.Rounded.CheckCircle
                        isOfflineDownloading -> Icons.Rounded.Downloading
                        else -> Icons.Rounded.Download
                    },
                    label = when {
                        isOfflineDownloaded -> "已离线"
                        isOfflineDownloading -> "下载中"
                        else -> "离线"
                    },
                    tint = if (isOfflineDownloaded) IosGreenDark else colors.label,
                    onClick = onDownloadOffline,
                    modifier = Modifier.weight(1f),
                )
                VideoActionButton(
                    icon = Icons.Rounded.PhotoLibrary,
                    label = if (isSavingToGallery) "保存中" else "存相册",
                    tint = colors.label,
                    isBusy = isSavingToGallery,
                    onClick = onSaveToGallery,
                    modifier = Modifier.weight(1f),
                )
                VideoActionButton(
                    icon = Icons.Rounded.Link,
                    label = "复制链接",
                    tint = colors.label,
                    onClick = onCopyLink,
                    modifier = Modifier.weight(1f),
                )
                VideoActionButton(
                    icon = Icons.Rounded.Share,
                    label = if (isPreparingShare) "准备中" else "分享",
                    tint = colors.label,
                    isBusy = isPreparingShare,
                    onClick = onShare,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MetaTagChip(text: String) {
    val colors = LocalOpenListColors.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
        ),
        color = colors.secondaryLabel,
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.09f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}

@Composable
private fun VideoActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    isBusy: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = !isBusy, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = colors.accent,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(21.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = colors.secondaryLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EpisodeNavigationCard(
    currentIndex: Int,
    totalCount: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenPlaylist: () -> Unit,
) {
    val hasPrev = currentIndex > 0
    val hasNext = currentIndex + 1 < totalCount

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        useBackdrop = true,
        elevated = true,
        blurRadius = 18.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EpisodePillButton(
                icon = Icons.Rounded.SkipPrevious,
                label = "上一集",
                enabled = hasPrev,
                onClick = onPrevious,
                modifier = Modifier.weight(1f),
            )
            EpisodePillButton(
                icon = Icons.AutoMirrored.Rounded.List,
                label = "选集 (${currentIndex + 1}/$totalCount)",
                enabled = true,
                highlighted = true,
                onClick = onOpenPlaylist,
                modifier = Modifier.weight(1.3f),
            )
            EpisodePillButton(
                icon = Icons.Rounded.SkipNext,
                label = "下一集",
                enabled = hasNext,
                onClick = onNext,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun InlinePlaylistCard(
    playlist: List<Pair<String, OpenListObject>>,
    currentIndex: Int,
    onSelectIndex: (Int) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val listState = rememberLazyListState()

    LaunchedEffect(currentIndex) {
        if (currentIndex in playlist.indices) {
            runCatching {
                listState.animateScrollToItem((currentIndex - 1).coerceAtLeast(0))
            }
        }
    }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        useBackdrop = true,
        elevated = true,
        blurRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.List,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    text = "剧集列表 (${playlist.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${currentIndex + 1} / ${playlist.size}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colors.secondaryLabel,
                )
            }

            IosHairlineDivider(startIndent = 0.dp)

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = playlist,
                    key = { idx, pair -> "$idx|${pair.first}" },
                ) { idx, (_, epObj) ->
                    val selected = idx == currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) colors.accent.copy(alpha = 0.18f) else Color.Transparent,
                            )
                            .clickable { onSelectIndex(idx) }
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${idx + 1}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = if (selected) colors.accent else colors.secondaryLabel,
                            modifier = Modifier.width(24.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = epObj.name,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (selected) colors.accent else colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (epObj.size > 0L) {
                                Text(
                                    text = Formatters.formatBytes(epObj.size),
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = colors.secondaryLabel,
                                )
                            }
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "当前播放",
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (idx < playlist.lastIndex) {
                        IosHairlineDivider(startIndent = 32.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodePillButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    highlighted: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val bg = when {
        highlighted -> colors.accent.copy(alpha = 0.22f)
        enabled -> Color.White.copy(alpha = 0.08f)
        else -> Color.White.copy(alpha = 0.03f)
    }
    val fg = when {
        highlighted -> colors.accent
        enabled -> colors.label
        else -> colors.tertiaryLabel
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(
                width = 0.6.dp,
                color = if (highlighted) colors.accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(17.dp),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ExternalSubtitleCard(
    candidates: List<DiscoveredSubtitleCandidate>,
    selectedId: String?,
    renderOwner: SubtitleRenderOwner,
    isLoading: Boolean,
    errorMessage: String?,
    offsetSeconds: Double,
    onSelectSubtitle: (String?) -> Unit,
    onAdjustOffset: (Double) -> Unit,
    onResetOffset: () -> Unit,
) {
    val colors = LocalOpenListColors.current

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        useBackdrop = true,
        elevated = true,
        blurRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ClosedCaption,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "外挂字幕 (${candidates.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    modifier = Modifier.weight(1f),
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                }
            }

            // Track selector chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectableChip(
                    label = "关闭",
                    selected = selectedId == null,
                    onClick = { onSelectSubtitle(null) },
                )
                candidates.forEach { candidate ->
                    SelectableChip(
                        label = candidate.name,
                        selected = selectedId == candidate.id,
                        onClick = { onSelectSubtitle(candidate.id) },
                    )
                }
            }

            // Timing offset controls apply only to Compose SubtitleOverlay (Media3 external text);
            // hide no-op controls when the playback engine renders subtitles natively (libmpv / embedded).
            if (selectedId != null) {
                if (renderOwner == SubtitleRenderOwner.COMPOSE_OVERLAY) {
                    val offsetLabel = String.format(
                        Locale.US,
                        "%+.1fs",
                        if (offsetSeconds == -0.0) 0.0 else offsetSeconds,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "时间偏移",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.secondaryLabel,
                        )
                        Text(
                            text = offsetLabel,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = colors.teal,
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        SmallGlassButton(label = "-0.5s", onClick = { onAdjustOffset(-0.5) })
                        SmallGlassButton(label = "重置", onClick = onResetOffset)
                        SmallGlassButton(label = "+0.5s", onClick = { onAdjustOffset(0.5) })
                    }
                } else {
                    Text(
                        text = "当前由播放内核原生渲染字幕，Compose 时间偏移调节不生效。",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryLabel,
                    )
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.danger,
                )
            }
        }
    }
}

@Composable
private fun SelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    GlassPill(
        tint = if (selected) colors.accent else null,
        clear = !selected,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (selected) Color.White else colors.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SmallGlassButton(
    label: String,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    GlassPill(
        clear = true,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.label,
        )
    }
}

@Composable
private fun ExternalPlayerCard(
    externalUrl: String?,
    title: String,
    onLaunchPlayer: (ExternalPlayerApp) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val players = remember {
        listOf(
            ExternalPlayerApp.MX_PRO,
            ExternalPlayerApp.MX_AD,
            ExternalPlayerApp.VLC,
            ExternalPlayerApp.NOVA,
            ExternalPlayerApp.MPV,
            ExternalPlayerApp.KODI,
            ExternalPlayerApp.SYSTEM,
        )
    }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        useBackdrop = true,
        elevated = true,
        blurRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = colors.warning,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "外部播放器",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    modifier = Modifier.weight(1f),
                )
                if (externalUrl.isNullOrBlank()) {
                    Text(
                        text = "本地/加密受限",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryLabel,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                players.forEach { app ->
                    GlassPill(
                        clear = true,
                        onClick = { onLaunchPlayer(app) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = colors.warning,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = app.displayName,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.label,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RelatedFilesCard(
    related: List<OpenListObject>,
    serverBase: String,
    parentDir: String,
    isCryptDirectory: Boolean,
    onCopyRelatedLink: (OpenListObject) -> Unit,
) {
    val colors = LocalOpenListColors.current

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        useBackdrop = true,
        elevated = true,
        blurRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = colors.teal,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "同目录相关文件 (${related.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                )
            }

            related.forEachIndexed { idx, rel ->
                val icon = when {
                    rel.isSubtitle -> Icons.Rounded.Subtitles
                    rel.isVideo -> Icons.Rounded.Movie
                    rel.isTextLike -> Icons.Rounded.Description
                    else -> Icons.Rounded.InsertDriveFile
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = colors.secondaryLabel,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = rel.name,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (rel.size > 0L) {
                            Text(
                                text = Formatters.formatBytes(rel.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.secondaryLabel,
                            )
                        }
                    }
                    if (!isCryptDirectory) {
                        IconButton(
                            onClick = { onCopyRelatedLink(rel) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "复制直链",
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
                if (idx < related.lastIndex) {
                    IosHairlineDivider(startIndent = 28.dp)
                }
            }
        }
    }
}
