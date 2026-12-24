package com.openlist.android.ui.player

import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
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
    val registeredCryptSession: RegisteredCryptSession? = null,
    val archivePasswordStripped: Boolean = false,
)

private data class DiscoveredSubtitleCandidate(
    val id: String,
    val name: String,
    val path: String,
    val obj: OpenListObject,
)

@OptIn(UnstableApi::class)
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

@OptIn(UnstableApi::class)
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
    var attemptedAutoTranscodeForKey by remember { mutableStateOf<String?>(null) }

    // Player runtime metrics
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var currentSeconds by remember { mutableDoubleStateOf(0.0) }
    var durationSeconds by remember { mutableDoubleStateOf(0.0) }
    var bufferedRatio by remember { mutableFloatStateOf(0f) }
    var playbackRate by remember { mutableFloatStateOf(1.0f) }
    var aspectMode by remember { mutableStateOf(VideoAspectMode.FIT) }
    var isFullscreen by remember { mutableStateOf(false) }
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
    var showSubtitleSheet by remember { mutableStateOf(false) }
    var showExternalPlayerSheet by remember { mutableStateOf(false) }
    var isSavingToGallery by remember { mutableStateOf(false) }
    var isPreparingShare by remember { mutableStateOf(false) }
    var hasLoadedCurrentTrack by remember { mutableStateOf(false) }

    // Storyboard state
    val storyboardFrames = remember { mutableStateListOf<StoryboardFrame>() }
    var isLoadingStoryboard by remember { mutableStateOf(false) }

    // Subtitle state
    var subtitleCandidates by remember { mutableStateOf<List<DiscoveredSubtitleCandidate>>(emptyList()) }
    var selectedSubtitleId by remember { mutableStateOf<String?>(null) }
    var activeSubtitleTrack by remember { mutableStateOf<SubtitleTrack?>(null) }
    var isLoadingSubtitle by remember { mutableStateOf(false) }
    var subtitleError by remember { mutableStateOf<String?>(null) }
    var subtitleOffsetSeconds by remember { mutableDoubleStateOf(0.0) }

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

    // Build same-origin OkHttpClient for Media3:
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
                    builder.header("User-Agent", "OpenList-Android/1.9.3")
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

    val exoPlayer = remember(context, mediaOkHttpClient) {
        val httpFactory = OkHttpDataSource.Factory(mediaOkHttpClient)
            .setUserAgent("OpenList-Android/1.9.3")
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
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
        val dur = (exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L) / 1000.0
        val pos = (overridePositionSeconds ?: (exoPlayer.currentPosition.coerceAtLeast(0L) / 1000.0))
            .coerceAtLeast(0.0)
        val effectiveDur = if (dur > 0.0) dur else durationSeconds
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
        if (nextIdx !in effectivePlaylist.indices || nextIdx == currentIndex) return
        if (saveBeforeSwitch) {
            saveWatchProgress(forceImmediate = true)
        }
        currentIndex = nextIdx
        attemptedAutoTranscodeForKey = null
        forceTranscodeNonce = 0
        resumeBannerSeconds = null
    }

    val ephemeralExportFiles = remember { mutableListOf<File>() }

    fun isInsideCryptTemp(file: File): Boolean = runCatching {
        val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
        val filePath = file.canonicalFile.path
        filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }.getOrDefault(false)

    // ExoPlayer state listener & deterministic release
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) {
                    saveWatchProgress(forceImmediate = true)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                val durMs = exoPlayer.duration
                if (durMs != C.TIME_UNSET && durMs > 0L) {
                    durationSeconds = durMs / 1000.0
                }
                if (playbackState == Player.STATE_ENDED) {
                    val endPos = (durMs.takeIf { it != C.TIME_UNSET && it > 0L } ?: exoPlayer.currentPosition) / 1000.0
                    saveWatchProgress(forceImmediate = true, overridePositionSeconds = endPos)
                    if (latestSettings.autoPlayNext && latestCurrentIndex + 1 < latestPlaylist.size) {
                        switchToIndex(latestCurrentIndex + 1, saveBeforeSwitch = false)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val src = latestResolvedSource
                AppLogger.w("VideoPlayer", "ExoPlayer error (${error.errorCodeName}): ${error.message}")
                val key = "${latestCurrentPath}|${src?.playbackUrl.orEmpty()}"
                val canAutoTranscode = latestSettings.autoTryTranscode &&
                    src != null &&
                    !src.isLocalFile &&
                    !src.isCrypt &&
                    !src.isHlsTranscode &&
                    attemptedAutoTranscodeForKey != key

                if (canAutoTranscode) {
                    attemptedAutoTranscodeForKey = key
                    scope.launch {
                        snackbarHostState.showSnackbar("解码异常，正在自动尝试服务端 HLS 转码…")
                    }
                    triggerTranscodeFallback(manual = false)
                } else {
                    errorMessage = "播放失败：${error.localizedMessage ?: error.errorCodeName}"
                    isBuffering = false
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            saveWatchProgress(forceImmediate = true)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            latestResolvedSource?.registeredCryptSession?.session?.invalidate()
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
    DisposableEffect(lifecycleOwner, exoPlayer) {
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
                    if (!inPip && exoPlayer.isPlaying) {
                        exoPlayer.pause()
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

    // Unconditionally restore orientation, system bars, keep-screen-on, and brightness on screen exit
    DisposableEffect(activity, view) {
        onDispose {
            restoreWindowState()
        }
    }

    BackHandler {
        when {
            showSubtitleSheet -> showSubtitleSheet = false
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
        val previousCryptSession = resolvedSource?.registeredCryptSession?.session
        hasLoadedCurrentTrack = false
        isLoadingSource = true
        errorMessage = null
        resolvedSource = null
        subtitleCandidates = emptyList()
        selectedSubtitleId = null
        activeSubtitleTrack = null
        subtitleError = null
        subtitleOffsetSeconds = 0.0
        storyboardFrames.clear()
        isLoadingStoryboard = false
        resumeBannerSeconds = null
        currentSeconds = 0.0
        durationSeconds = 0.0
        bufferedRatio = 0f

        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        previousCryptSession?.invalidate()

        val wantTranscode = forceTranscodeNonce > 0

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
                )
            }

            resolvedSource = resolved
            container.appLockManager.setEncryptedContentActive(resolved.isCrypt, cryptLockToken)

            // Discover external subtitles (.srt / .vtt) from related files
            val parentDir = PathUtils.parentPath(currentPath)
            val discoveredSubs = resolved.relatedFiles
                .filter { rel ->
                    !rel.isDir && PathUtils.fileExtension(rel.name) in setOf("srt", "vtt")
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
            subtitleCandidates = discoveredSubs
            if (settings.autoLoadSubtitles && discoveredSubs.isNotEmpty()) {
                val videoStem = PathUtils.fileStem(currentObj.name).lowercase(Locale.ROOT)
                val preferred = discoveredSubs.firstOrNull {
                    PathUtils.fileStem(it.name).lowercase(Locale.ROOT).startsWith(videoStem)
                } ?: discoveredSubs.first()
                selectedSubtitleId = preferred.id
            }

            // Prepare ExoPlayer MediaItem
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(resolved.playbackUrl))
                .build()
            exoPlayer.setMediaItem(mediaItem)
            exoPlayer.playbackParameters = PlaybackParameters(playbackRate)

            // Check auto-resume watch history
            val savedHistory = container.appState.historyItem(server.id, currentPath)
            val savedPos = savedHistory?.positionSeconds ?: 0.0
            val savedDur = savedHistory?.durationSeconds ?: 0.0
            val shouldResume = settings.autoResumePlayback &&
                savedPos >= 3.0 &&
                (savedDur <= 0.0 || (savedDur - savedPos > 5.0 && savedPos / savedDur < 0.96))

            if (shouldResume) {
                exoPlayer.seekTo((savedPos * 1000.0).toLong())
                currentSeconds = savedPos
                resumeBannerSeconds = savedPos
            }

            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
            hasLoadedCurrentTrack = true
            isLoadingSource = false

            if (resolved.isHlsTranscode) {
                val label = resolved.transcodeProfile.ifBlank { "HLS" }
                snackbarHostState.showSnackbar("已切换至服务端转码播放 ($label)")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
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

    // Periodic UI time update (250ms) and watch-history persistence (~3.5s)
    LaunchedEffect(exoPlayer, resolvedSource) {
        var lastHistorySaveMs = System.currentTimeMillis()
        while (isActive) {
            val posMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val durMs = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            val bufMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)

            currentSeconds = posMs / 1000.0
            if (durMs > 0L) {
                durationSeconds = durMs / 1000.0
                bufferedRatio = (bufMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
            } else {
                bufferedRatio = 0f
            }

            val now = System.currentTimeMillis()
            if (exoPlayer.isPlaying && now - lastHistorySaveMs >= 3_500L) {
                lastHistorySaveMs = now
                saveWatchProgress(forceImmediate = false)
            }
            delay(250L)
        }
    }

    // Async Storyboard keyframe extraction (skipped for HLS & loopback proxy)
    LaunchedEffect(resolvedSource, durationSeconds > 1.0) {
        val src = resolvedSource ?: return@LaunchedEffect
        if (storyboardFrames.isNotEmpty() || isLoadingStoryboard) return@LaunchedEffect
        if (src.isHlsTranscode || src.isCrypt || shouldSkipStoryboardExtraction(src.playbackUrl)) {
            return@LaunchedEffect
        }
        val api = container.appState.api(server)
        val headers = if (src.isLocalFile) emptyMap() else api.authHeadersForUrl(src.playbackUrl)
        isLoadingStoryboard = true
        try {
            extractStoryboardFrames(
                url = src.playbackUrl,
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

    // Load & parse selected external subtitle track
    LaunchedEffect(selectedSubtitleId, subtitleCandidates) {
        val targetId = selectedSubtitleId
        if (targetId == null) {
            activeSubtitleTrack = null
            subtitleError = null
            isLoadingSubtitle = false
            return@LaunchedEffect
        }
        val candidate = subtitleCandidates.firstOrNull { it.id == targetId } ?: return@LaunchedEffect
        isLoadingSubtitle = true
        subtitleError = null
        try {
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
    val canEnterPiP = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity != null

    fun enterPiPMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity != null) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                activity.enterPictureInPictureMode(params)
                isInPiPMode = true
            }.onFailure { err ->
                scope.launch { snackbarHostState.showSnackbar("无法进入画中画：${err.message}") }
            }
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
                        ?: if (src.isLocalFile) parseLocalFileFromUri(src.playbackUrl)?.takeIf { it.exists() && it.isFile } else null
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
                            url = src.playbackUrl,
                            headers = api.authHeadersForUrl(src.playbackUrl),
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
                    ?: if (src.isLocalFile) parseLocalFileFromUri(src.playbackUrl)?.takeIf { it.exists() && it.isFile } else null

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
                } else if (!src.externalUrl.isNullOrBlank() &&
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
        val rawUrl = latestResolvedSource?.externalUrl
        val urlToLaunch = rawUrl?.let { PathUtils.sanitizedShareUrl(it) }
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
            if (exoPlayer.isPlaying) {
                exoPlayer.pause()
            }
        }.onFailure { err ->
            scope.launch {
                snackbarHostState.showSnackbar(err.message ?: "无法唤起外部播放器")
            }
        }
    }

    val latestCanEnterPiP by rememberUpdatedState(canEnterPiP)

    // Single hoisted PlayerView theater surface so layout transitions (phone/tablet/two-pane/fullscreen)
    // never recreate or flicker the underlying Media3 SurfaceView.
    // Wrapped in LiquidGlassBackdropHost so every floating clear glass control, HUD pill, subtitle,
    // and error card refracts the theater backdrop with zero self-sampling recursion.
    val theaterSurface = remember(exoPlayer) {
        movableContentOf<Modifier> { surfaceModifier ->
            val surfaceColors = LocalOpenListColors.current
            LiquidGlassBackdropHost(
                modifier = surfaceModifier.background(Color.Black),
                content = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    player = exoPlayer
                                    useController = false
                                    resizeMode = aspectMode.resizeMode
                                    layoutParams = FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                }
                            },
                            update = { playerView ->
                                if (playerView.player !== exoPlayer) {
                                    playerView.player = exoPlayer
                                }
                                if (playerView.resizeMode != aspectMode.resizeMode) {
                                    playerView.resizeMode = aspectMode.resizeMode
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )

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
                    // Gesture & HUD overlay (automatically hides chrome in PiP)
                    TheaterGestureOverlay(
                        title = latestCurrentObj.name,
                        isPlaying = isPlaying,
                        currentSeconds = currentSeconds,
                        durationSeconds = durationSeconds,
                        bufferedRatio = bufferedRatio,
                        playbackRate = playbackRate,
                        aspectMode = aspectMode,
                        isFullscreen = isFullscreen,
                        isUsingTranscode = resolvedSource?.isHlsTranscode == true,
                        transcodeProfile = resolvedSource?.transcodeProfile.orEmpty(),
                        canEnterPiP = latestCanEnterPiP,
                        isInPiPMode = isInPiPMode,
                        onTogglePlayPause = {
                            if (exoPlayer.isPlaying) {
                                exoPlayer.pause()
                            } else {
                                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                    exoPlayer.seekTo(0L)
                                }
                                exoPlayer.play()
                            }
                        },
                        onSeekTo = { sec ->
                            val ms = (sec * 1000.0).toLong().coerceAtLeast(0L)
                            exoPlayer.seekTo(ms)
                            currentSeconds = sec
                            saveWatchProgress(forceImmediate = true, overridePositionSeconds = sec)
                        },
                        onChangeRate = { rate ->
                            playbackRate = rate
                            exoPlayer.playbackParameters = PlaybackParameters(rate)
                        },
                        onToggleAspectMode = {
                            aspectMode = aspectMode.toggled()
                        },
                        onEnterPiP = { enterPiPMode() },
                        onRequestTranscode = { triggerTranscodeFallback(manual = true) },
                        onToggleFullscreen = { isFullscreen = !isFullscreen },
                        subtitleSlot = { controlsVisible, isLocked ->
                            SubtitleOverlay(
                                track = activeSubtitleTrack,
                                currentSeconds = currentSeconds,
                                offsetSeconds = subtitleOffsetSeconds,
                                fontScale = settings.subtitleFontScale,
                                bottomPadding = if (!isInPiPMode && controlsVisible && !isLocked) 78.dp else 18.dp,
                            )
                        },
                        storyboardFrames = storyboardFrames,
                        hasSubtitles = subtitleCandidates.isNotEmpty(),
                        subtitleActive = selectedSubtitleId != null,
                        hasPlaylist = effectivePlaylist.size > 1,
                        hasPreviousEpisode = currentIndex > 0,
                        hasNextEpisode = currentIndex + 1 < effectivePlaylist.size,
                        canOpenExternalPlayer = !resolvedSource?.externalUrl.isNullOrBlank(),
                        onBack = {
                            saveWatchProgress(forceImmediate = true)
                            restoreWindowState()
                            onDismiss()
                        },
                        onOpenSubtitles = { showSubtitleSheet = true },
                        onOpenPlaylist = { showPlaylistSheet = true },
                        onOpenExternalPlayer = { showExternalPlayerSheet = true },
                        onPreviousEpisode = { switchToIndex(currentIndex - 1) },
                        onNextEpisode = { switchToIndex(currentIndex + 1) },
                    )

                    // Clear Liquid Glass loading / buffering orb
                    if ((isLoadingSource || isBuffering) && errorMessage == null) {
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
                    androidx.compose.animation.AnimatedVisibility(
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
                                    exoPlayer.seekTo(0L)
                                    currentSeconds = 0.0
                                    resumeBannerSeconds = null
                                    saveWatchProgress(forceImmediate = true, overridePositionSeconds = 0.0)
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
                                        if (resolvedSource?.isLocalFile != true &&
                                            resolvedSource?.isCrypt != true &&
                                            resolvedSource?.isHlsTranscode != true
                                        ) {
                                            GlassButton(
                                                onClick = {
                                                    errorMessage = null
                                                    triggerTranscodeFallback(manual = true)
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
                    exoPlayer.seekTo((targetSec * 1000.0).toLong().coerceAtLeast(0L))
                    currentSeconds = targetSec
                    saveWatchProgress(forceImmediate = true, overridePositionSeconds = targetSec)
                },
            )
        }

        // 4. External Subtitle Card (.srt / .vtt tracks + ±0.5s offset controls)
        if (subtitleCandidates.isNotEmpty()) {
            ExternalSubtitleCard(
                candidates = subtitleCandidates,
                selectedId = selectedSubtitleId,
                isLoading = isLoadingSubtitle,
                errorMessage = subtitleError,
                offsetSeconds = subtitleOffsetSeconds,
                onSelectSubtitle = { id -> selectedSubtitleId = id },
                onAdjustOffset = { delta ->
                    subtitleOffsetSeconds = (subtitleOffsetSeconds + delta).coerceIn(-30.0, 30.0)
                },
                onResetOffset = { subtitleOffsetSeconds = 0.0 },
            )
        }

        // 5. External Player Launcher Card
        ExternalPlayerCard(
            externalUrl = resolvedSource?.externalUrl,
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
                                                exoPlayer.seekTo((targetSec * 1000.0).toLong().coerceAtLeast(0L))
                                                currentSeconds = targetSec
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

    // Fullscreen Subtitle Selector Liquid Glass Sheet
    if (showSubtitleSheet && subtitleCandidates.isNotEmpty()) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ModalBottomSheet(
            onDismissRequest = { showSubtitleSheet = false },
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
                    ExternalSubtitleCard(
                        candidates = subtitleCandidates,
                        selectedId = selectedSubtitleId,
                        isLoading = isLoadingSubtitle,
                        errorMessage = subtitleError,
                        offsetSeconds = subtitleOffsetSeconds,
                        onSelectSubtitle = { id -> selectedSubtitleId = id },
                        onAdjustOffset = { delta ->
                            subtitleOffsetSeconds = (subtitleOffsetSeconds + delta).coerceIn(-30.0, 30.0)
                        },
                        onResetOffset = { subtitleOffsetSeconds = 0.0 },
                    )
                }
            }
        }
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
                        externalUrl = resolvedSource?.externalUrl,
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
        return ResolvedVideoSource(
            playbackUrl = Uri.fromFile(offlineFile).toString(),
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
        return ResolvedVideoSource(
            playbackUrl = resolvedOverride,
            externalUrl = safeExternalUrl,
            isLocalFile = false,
            isCrypt = false,
            isHlsTranscode = false,
            provider = "直链播放",
            effectiveSize = obj.size,
            effectiveSign = obj.sign,
            effectiveThumb = obj.thumb,
            archivePasswordStripped = strippedPass,
        )
    }

    // 3. Rclone Crypt local loopback streaming proxy
    val cryptCtx = container.appState.cryptContext(server, normalizedPath)
    if (cryptCtx != null) {
        val registered = container.cryptProxyServer.registerSession(
            context = cryptCtx,
            virtualOrRemotePath = normalizedPath,
            fileName = obj.name,
            allowTailPrefetch = true,
        ) ?: throw IllegalStateException("无法启动加密视频本地解密代理")
        return ResolvedVideoSource(
            playbackUrl = registered.proxyUrl,
            externalUrl = null,
            isLocalFile = false,
            isCrypt = true,
            isHlsTranscode = false,
            provider = "Rclone Crypt",
            effectiveSize = obj.size,
            effectiveSign = obj.sign,
            effectiveThumb = obj.thumb,
            registeredCryptSession = registered,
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
        return ResolvedVideoSource(
            playbackUrl = masterUrl,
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
        )
    }

    // Best-effort byte-range warmup for OpenList storage drivers
    runCatching { api.warmUpByteRangeIfNeeded(directUrl, maxAttempts = 2) }

    return ResolvedVideoSource(
        playbackUrl = directUrl,
        externalUrl = directUrl,
        isLocalFile = false,
        isCrypt = false,
        isHlsTranscode = false,
        provider = fsInfo?.provider.orEmpty(),
        effectiveSize = fsInfo?.size?.takeIf { it > 0L } ?: obj.size,
        effectiveSign = effectiveSign,
        effectiveThumb = fsInfo?.thumb?.ifEmpty { obj.thumb } ?: obj.thumb,
        relatedFiles = fsInfo?.safeRelated.orEmpty(),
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

            // Timing offset controls when a track is selected
            if (selectedId != null) {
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
