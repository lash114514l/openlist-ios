package com.openlist.android.ui.medialibrary

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.model.MediaEpisodeInfo
import com.openlist.android.core.model.MediaLibraryItem
import com.openlist.android.core.model.MediaListPageResponse
import com.openlist.android.core.model.MediaLibraryStatus
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.service.ExternalPlayerLauncher
import com.openlist.android.ui.browser.FileThumbnailCard
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.PadFloatingToolbar
import com.openlist.android.ui.theme.SpecularCard
import com.openlist.android.ui.theme.liquidGlass
import com.openlist.android.ui.theme.rememberGlassRimBrush
import com.openlist.android.ui.theme.specularCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.roundToInt

private const val MEDIA_PAGE_SIZE = 40
private const val SCAN_MAX_DIRS = 120
private const val SCAN_MAX_ITEMS = 400

private enum class MediaLibraryTab(val label: String) {
    ALL("全部"),
    MOVIES("影视"),
    VIDEOS("视频"),
    IMAGES("图片"),
    AUDIO("音频"),
}

private data class ScannedMediaEntry(
    val path: String,
    val obj: OpenListObject,
) {
    val id: String get() = "scan|$path"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaLibraryScreen(
    container: AppContainer,
    server: ServerConfig,
    onBack: () -> Unit,
    onOpenVideo: (path: String, obj: OpenListObject, directUrl: String?) -> Unit,
    onOpenImages: (images: List<Pair<String, OpenListObject>>, index: Int, directUrls: Map<String, String>) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val settings by container.appState.settings.collectAsState()

    var selectedTab by remember { mutableStateOf(MediaLibraryTab.MOVIES) }
    var keyword by remember { mutableStateOf("") }
    var mediaStatus by remember(server.id) { mutableStateOf<MediaLibraryStatus?>(null) }

    // Server-indexed media library state
    var items by remember(server.id) { mutableStateOf<List<MediaLibraryItem>>(emptyList()) }
    var totalCount by remember(server.id) { mutableLongStateOf(0L) }
    var currentPage by remember(server.id) { mutableIntStateOf(1) }
    var isLoading by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var loadGeneration by remember(server.id) { mutableIntStateOf(0) }
    var loadMoreJob by remember(server.id) { mutableStateOf<Job?>(null) }

    // Recursive directory scan state (used for All / Videos / Images / Audio or fallback)
    var useDirectoryScanMode by remember(server.id) { mutableStateOf(false) }
    var scannedEntries by remember(server.id) { mutableStateOf<List<ScannedMediaEntry>>(emptyList()) }
    var isScanning by remember { mutableStateOf(false) }
    var scannedDirsCount by remember { mutableIntStateOf(0) }
    var scanCurrentPath by remember { mutableStateOf("") }
    var scanJob by remember(server.id) { mutableStateOf<Job?>(null) }

    // Detail inspector & playback launch guard
    var selectedItem by remember { mutableStateOf<MediaLibraryItem?>(null) }
    var selectedScannedItem by remember { mutableStateOf<ScannedMediaEntry?>(null) }
    var isLaunchingPlayback by remember { mutableStateOf(false) }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    // Dismiss docked tablet inspector or detail sheet first on Android Back
    BackHandler(enabled = selectedItem != null || selectedScannedItem != null) {
        selectedItem = null
        selectedScannedItem = null
    }

    DisposableEffect(server.id) {
        onDispose {
            scanJob?.cancel()
            loadMoreJob?.cancel()
        }
    }

    fun startDirectoryScan() {
        scanJob?.cancel()
        useDirectoryScanMode = true
        isScanning = true
        scannedDirsCount = 0
        scannedEntries = emptyList()
        scanCurrentPath = PathUtils.normalizePath(server.rootPath)
        scanJob = scope.launch {
            try {
                val root = PathUtils.normalizePath(server.rootPath)
                val queue = ArrayDeque<String>()
                val visited = HashSet<String>()
                val found = ArrayList<ScannedMediaEntry>()
                queue.add(root)
                visited.add(root)

                val api = container.appState.api(server)
                while (queue.isNotEmpty() && scannedDirsCount < SCAN_MAX_DIRS && found.size < SCAN_MAX_ITEMS) {
                    ensureActive()
                    val dir = queue.removeFirst()
                    scanCurrentPath = dir
                    scannedDirsCount++
                    val pwd = container.appState.folderPassword(server.id, dir)
                    val listResp = withContext(Dispatchers.IO) {
                        try {
                            api.listDirectory(path = dir, password = pwd, refresh = false)
                        } catch (e: OpenListApiError.Unauthorized) {
                            if (container.appState.reauthenticateIfNeeded(server)) {
                                api.listDirectory(path = dir, password = pwd, refresh = false)
                            } else {
                                null
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    } ?: continue

                    var addedInDir = false
                    for (obj in listResp.safeContent) {
                        val childPath = PathUtils.join(dir, obj.wireName)
                        if (obj.isFolder) {
                            if (visited.add(childPath) && queue.size + scannedDirsCount < SCAN_MAX_DIRS) {
                                queue.addLast(childPath)
                            }
                        } else if (obj.isVideo || obj.isImage || obj.isAudio) {
                            if (found.size < SCAN_MAX_ITEMS) {
                                found.add(ScannedMediaEntry(path = childPath, obj = obj))
                                addedInDir = true
                            }
                        }
                    }
                    if (addedInDir) {
                        scannedEntries = found.toList()
                    }
                }
                scannedEntries = found.toList()
                if (found.isEmpty()) {
                    snackbarHostState.showSnackbar("目录扫描完成，未发现媒体文件")
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                isScanning = false
                scanCurrentPath = ""
            }
        }
    }

    fun cancelDirectoryScan() {
        scanJob?.cancel()
        scanJob = null
        isScanning = false
        scanCurrentPath = ""
    }

    // Fetch media status once per server
    LaunchedEffect(server.id) {
        try {
            val status = try {
                container.appState.api(server).getMediaStatus()
            } catch (e: OpenListApiError.Unauthorized) {
                if (container.appState.reauthenticateIfNeeded(server)) {
                    container.appState.api(server).getMediaStatus()
                } else {
                    throw e
                }
            }
            mediaStatus = status
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            mediaStatus = null
        }
    }

    val isServerLibraryTab = !useDirectoryScanMode && (
        selectedTab == MediaLibraryTab.MOVIES ||
            selectedTab == MediaLibraryTab.VIDEOS ||
            selectedTab == MediaLibraryTab.IMAGES
        )
    val serverMediaType = if (selectedTab == MediaLibraryTab.IMAGES) "image" else "video"

    // Automatically trigger directory scan when switching to All/Audio if nothing scanned yet
    LaunchedEffect(selectedTab, useDirectoryScanMode) {
        if ((selectedTab == MediaLibraryTab.ALL || selectedTab == MediaLibraryTab.AUDIO) &&
            scannedEntries.isEmpty() && !isScanning
        ) {
            startDirectoryScan()
        }
    }

    // Load page 1 from server media library API whenever server tab or debounced keyword changes
    LaunchedEffect(server.id, isServerLibraryTab, serverMediaType, keyword, reloadNonce) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        isLoadingMore = false
        val gen = ++loadGeneration

        if (!isServerLibraryTab) {
            isLoading = false
            return@LaunchedEffect
        }

        if (keyword.isNotEmpty()) {
            delay(300L)
        }
        isLoading = true
        errorMessage = null
        currentPage = 1
        try {
            suspend fun fetchPage1(): MediaListPageResponse {
                return container.appState.api(server).listMedia(
                    mediaType = serverMediaType,
                    page = 1,
                    pageSize = MEDIA_PAGE_SIZE,
                    keyword = keyword.trim(),
                )
            }
            val resp = try {
                fetchPage1()
            } catch (e: OpenListApiError.Unauthorized) {
                if (container.appState.reauthenticateIfNeeded(server)) fetchPage1() else throw e
            }
            if (gen != loadGeneration) return@LaunchedEffect
            items = resp.safeContent
            totalCount = resp.total
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen == loadGeneration) {
                errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "无法加载服务端媒体库"
                items = emptyList()
                totalCount = 0L
            }
        } finally {
            if (gen == loadGeneration) {
                isLoading = false
            }
        }
    }

    val hasMore = isServerLibraryTab && items.size < totalCount && !isLoading

    fun loadNextPage() {
        if (!isServerLibraryTab || isLoadingMore || !hasMore) return
        val nextPage = currentPage + 1
        val capturedGen = loadGeneration
        val capturedType = serverMediaType
        val capturedKeyword = keyword.trim()
        loadMoreJob?.cancel()
        loadMoreJob = scope.launch {
            isLoadingMore = true
            try {
                suspend fun fetchNext(): MediaListPageResponse {
                    return container.appState.api(server).listMedia(
                        mediaType = capturedType,
                        page = nextPage,
                        pageSize = MEDIA_PAGE_SIZE,
                        keyword = capturedKeyword,
                    )
                }
                val resp = try {
                    fetchNext()
                } catch (e: OpenListApiError.Unauthorized) {
                    if (container.appState.reauthenticateIfNeeded(server)) fetchNext() else throw e
                }
                if (capturedGen != loadGeneration) return@launch
                val existingIds = items.map { it.id }.toHashSet()
                val appended = resp.safeContent.filter { existingIds.add(it.id) }
                items = items + appended
                totalCount = resp.total
                currentPage = nextPage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (capturedGen == loadGeneration) {
                    snackbarHostState.showSnackbar("加载更多失败：${e.message ?: "未知错误"}")
                }
            } finally {
                if (capturedGen == loadGeneration) {
                    isLoadingMore = false
                }
            }
        }
    }

    // Filtered scanned entries for scan mode / All / Audio tabs
    val filteredScannedEntries = remember(scannedEntries, selectedTab, keyword) {
        val q = keyword.trim().lowercase(Locale.ROOT)
        scannedEntries.filter { entry ->
            val typeOk = when (selectedTab) {
                MediaLibraryTab.ALL -> true
                MediaLibraryTab.MOVIES, MediaLibraryTab.VIDEOS -> entry.obj.isVideo
                MediaLibraryTab.IMAGES -> entry.obj.isImage
                MediaLibraryTab.AUDIO -> entry.obj.isAudio
            }
            val queryOk = q.isEmpty() || entry.obj.name.lowercase(Locale.ROOT).contains(q)
            typeOk && queryOk
        }
    }

    fun playMediaItem(item: MediaLibraryItem, episodeIndex: Int = 0, episodeLabel: String? = null) {
        if (isLaunchingPlayback) return
        scope.launch {
            isLaunchingPlayback = true
            try {
                val api = container.appState.api(server)
                val streamResp = try {
                    api.getMediaStreamUrl(id = item.id, episode = episodeIndex)
                } catch (e: OpenListApiError.Unauthorized) {
                    if (container.appState.reauthenticateIfNeeded(server)) {
                        api.getMediaStreamUrl(id = item.id, episode = episodeIndex)
                    } else {
                        throw e
                    }
                }
                val resolvedUrl = streamResp.url.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                    PathUtils.resolveMediaUrl(raw, server.baseUrlString) ?: raw
                }
                val targetPath = streamResp.path.trim().ifEmpty { item.fullPath }
                val targetName = episodeLabel?.takeIf { it.isNotBlank() }
                    ?: streamResp.name.trim().ifEmpty { item.fileName.ifEmpty { item.displayTitle } }
                val isImage = item.mediaType.equals("image", ignoreCase = true)
                val obj = OpenListObject(
                    name = targetName,
                    size = item.fileSize,
                    isDir = false,
                    type = if (isImage) OpenListFileKind.IMAGE.raw else OpenListFileKind.VIDEO.raw,
                )
                selectedItem = null
                if (isImage) {
                    val urlMap = if (!resolvedUrl.isNullOrBlank()) mapOf(targetPath to resolvedUrl) else emptyMap()
                    onOpenImages(listOf(targetPath to obj), 0, urlMap)
                } else {
                    val preferred = settings.preferredPlayer
                    if (!resolvedUrl.isNullOrBlank() &&
                        preferred != ExternalPlayerApp.SYSTEM &&
                        ExternalPlayerLauncher.isInstalled(context, preferred)
                    ) {
                        val res = ExternalPlayerLauncher.launch(context, preferred, resolvedUrl, targetName)
                        if (res.isFailure) {
                            onOpenVideo(targetPath, obj, resolvedUrl)
                        }
                    } else {
                        onOpenVideo(targetPath, obj, resolvedUrl)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbarHostState.showSnackbar("获取媒体播放地址失败：${e.message ?: "未知错误"}")
            } finally {
                isLaunchingPlayback = false
            }
        }
    }

    fun playScannedEntry(entry: ScannedMediaEntry) {
        if (isLaunchingPlayback) return
        val obj = entry.obj
        when {
            obj.isImage -> {
                val imgList = filteredScannedEntries.filter { it.obj.isImage }.map { it.path to it.obj }
                val idx = imgList.indexOfFirst { it.first == entry.path }.coerceAtLeast(0)
                val finalList = if (imgList.isNotEmpty()) imgList else listOf(entry.path to obj)
                onOpenImages(finalList, idx, emptyMap())
            }
            obj.isVideo -> {
                val preferred = settings.preferredPlayer
                val isCrypt = container.appState.cryptContext(server, entry.path) != null
                if (!isCrypt &&
                    preferred != ExternalPlayerApp.SYSTEM &&
                    ExternalPlayerLauncher.isInstalled(context, preferred)
                ) {
                    scope.launch {
                        isLaunchingPlayback = true
                        try {
                            val api = container.appState.api(server)
                            val pwd = container.appState.folderPassword(server.id, PathUtils.parentPath(entry.path))
                            val url = runCatching {
                                val info = api.getFile(entry.path, password = pwd)
                                val raw = info.rawUrl.trim()
                                if (raw.isNotEmpty()) {
                                    PathUtils.resolveMediaUrl(raw, server.baseUrlString) ?: raw
                                } else {
                                    PathUtils.directFileUrl(server.baseUrlString, entry.path, info.sign.ifEmpty { obj.sign })
                                }
                            }.getOrNull() ?: PathUtils.directFileUrl(server.baseUrlString, entry.path, obj.sign)
                            val launched = if (!url.isNullOrBlank()) {
                                ExternalPlayerLauncher.launch(context, preferred, url, obj.name).isSuccess
                            } else {
                                false
                            }
                            if (!launched) {
                                onOpenVideo(entry.path, obj, null)
                            }
                        } finally {
                            isLaunchingPlayback = false
                        }
                    }
                } else {
                    onOpenVideo(entry.path, obj, null)
                }
            }
            obj.isAudio -> {
                scope.launch {
                    isLaunchingPlayback = true
                    try {
                        val api = container.appState.api(server)
                        val pwd = container.appState.folderPassword(server.id, PathUtils.parentPath(entry.path))
                        val localFile = container.offlineManager.localFileFast(server.id, entry.path)
                        val track = withContext(Dispatchers.IO) {
                            if (localFile != null && localFile.exists()) {
                                AudioTrackItem(
                                    id = "${server.id}|${entry.path}",
                                    serverId = server.id,
                                    serverName = server.displayName,
                                    path = entry.path,
                                    title = obj.name,
                                    url = Uri.fromFile(localFile).toString(),
                                    headers = emptyMap(),
                                    isEncrypted = false,
                                )
                            } else {
                                val url = runCatching {
                                    val info = api.getFile(entry.path, password = pwd)
                                    val raw = info.rawUrl.trim()
                                    if (raw.isNotEmpty()) {
                                        PathUtils.resolveMediaUrl(raw, server.baseUrlString) ?: raw
                                    } else {
                                        PathUtils.directFileUrl(server.baseUrlString, entry.path, info.sign.ifEmpty { obj.sign })
                                    }
                                }.getOrNull() ?: PathUtils.directFileUrl(server.baseUrlString, entry.path, obj.sign)
                                url?.takeIf { it.isNotBlank() }?.let { resolved ->
                                    AudioTrackItem(
                                        id = "${server.id}|${entry.path}",
                                        serverId = server.id,
                                        serverName = server.displayName,
                                        path = entry.path,
                                        title = obj.name,
                                        url = resolved,
                                        headers = api.authHeadersForUrl(resolved),
                                        isEncrypted = false,
                                    )
                                }
                            }
                        }
                        if (track != null) {
                            container.audioPlayerManager.playQueue(listOf(track), 0)
                        } else {
                            snackbarHostState.showSnackbar("无法播放该音频")
                        }
                    } finally {
                        isLaunchingPlayback = false
                    }
                }
            }
        }
    }

    val density = LocalDensity.current
    var headerHeightDp by remember(layoutInfo.isTabletOrWide) {
        mutableStateOf(if (layoutInfo.isTabletOrWide) 128.dp else 164.dp)
    }
    val tabLabels = remember { MediaLibraryTab.entries.map { it.label } }
    val onSelectTab: (Int) -> Unit = { idx ->
        val nextTab = MediaLibraryTab.entries[idx]
        selectedTab = nextTab
        selectedItem = null
        selectedScannedItem = null
        if (nextTab == MediaLibraryTab.MOVIES || nextTab == MediaLibraryTab.VIDEOS || nextTab == MediaLibraryTab.IMAGES) {
            if (scannedEntries.isEmpty() && !isScanning) {
                useDirectoryScanMode = false
            }
        } else {
            useDirectoryScanMode = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val paneWidth = maxWidth
        val canDockInspector = layoutInfo.useTwoPaneDetailLayout && paneWidth >= 720.dp
        val showDockedInspector = canDockInspector && (selectedItem != null || selectedScannedItem != null)
        val inlineTabsInToolbar = layoutInfo.isTabletOrWide && paneWidth >= 560.dp
        val gridHorizontalSpacing = if (layoutInfo.isTabletOrWide) 16.dp else 10.dp
        val scannedVerticalSpacing = if (layoutInfo.isTabletOrWide) 16.dp else 12.dp
        val posterVerticalSpacing = if (layoutInfo.isTabletOrWide) 16.dp else 14.dp

        LiquidGlassBackdropHost(
            modifier = Modifier.fillMaxSize(),
            content = {
                AmbientGlassBackground()

                Row(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        if (!isServerLibraryTab) {
                            // Recursive directory scan grid
                            when {
                                filteredScannedEntries.isEmpty() && !isScanning -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(
                                                top = headerHeightDp,
                                                bottom = navBarBottom + 24.dp,
                                                start = 24.dp,
                                                end = 24.dp,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val emptyScanContent: @Composable () -> Unit = {
                                            Column(
                                                modifier = Modifier.padding(24.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = "暂无匹配媒体文件",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = colors.secondaryLabel,
                                                )
                                                TextButton(onClick = { startDirectoryScan() }) {
                                                    Text("重新扫描目录", color = colors.accent, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }
                                        if (layoutInfo.isTabletOrWide) {
                                            SpecularCard(cornerRadius = 20.dp) { emptyScanContent() }
                                        } else {
                                            GlassCard(cornerRadius = 20.dp) { emptyScanContent() }
                                        }
                                    }
                                }
                                else -> {
                                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                        val paneWidthDp = maxWidth.value.roundToInt()
                                        val cols = AdaptiveLayoutMath.mediaLibraryColumns(paneWidthDp)
                                        LazyVerticalGrid(
                                            columns = GridCells.Fixed(cols),
                                            contentPadding = PaddingValues(
                                                start = layoutInfo.contentHorizontalPadding,
                                                end = layoutInfo.contentHorizontalPadding,
                                                top = headerHeightDp + 8.dp,
                                                bottom = navBarBottom + 36.dp,
                                            ),
                                            horizontalArrangement = Arrangement.spacedBy(gridHorizontalSpacing),
                                            verticalArrangement = Arrangement.spacedBy(scannedVerticalSpacing),
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            itemsIndexed(
                                                items = filteredScannedEntries,
                                                key = { _, e -> e.id },
                                            ) { _, entry ->
                                                ScannedMediaCard(
                                                    container = container,
                                                    server = server,
                                                    entry = entry,
                                                    isSelected = canDockInspector && selectedScannedItem?.id == entry.id,
                                                    onClick = {
                                                        if (canDockInspector) {
                                                            selectedItem = null
                                                            selectedScannedItem = entry
                                                        } else {
                                                            playScannedEntry(entry)
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            // Server Media Library API poster grid
                            when {
                                isLoading && items.isEmpty() -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(top = headerHeightDp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(color = colors.accent)
                                    }
                                }
                                errorMessage != null && items.isEmpty() -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(
                                                top = headerHeightDp,
                                                bottom = navBarBottom + 24.dp,
                                                start = 24.dp,
                                                end = 24.dp,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val errorContent: @Composable () -> Unit = {
                                            Column(
                                                modifier = Modifier.padding(22.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = errorMessage.orEmpty(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = colors.secondaryLabel,
                                                    textAlign = TextAlign.Center,
                                                )
                                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    TextButton(onClick = { reloadNonce++ }) {
                                                        Text("重试", color = colors.accent, fontWeight = FontWeight.SemiBold)
                                                    }
                                                    TextButton(onClick = { startDirectoryScan() }) {
                                                        Text("改用目录扫描", color = colors.teal, fontWeight = FontWeight.SemiBold)
                                                    }
                                                }
                                            }
                                        }
                                        if (layoutInfo.isTabletOrWide) {
                                            SpecularCard(
                                                modifier = Modifier
                                                    .widthIn(max = 440.dp)
                                                    .fillMaxWidth(),
                                                cornerRadius = 20.dp,
                                            ) { errorContent() }
                                        } else {
                                            GlassCard(
                                                modifier = Modifier
                                                    .widthIn(max = 440.dp)
                                                    .fillMaxWidth(),
                                                cornerRadius = 20.dp,
                                            ) { errorContent() }
                                        }
                                    }
                                }
                                items.isEmpty() -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(
                                                top = headerHeightDp,
                                                bottom = navBarBottom + 24.dp,
                                                start = 24.dp,
                                                end = 24.dp,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val emptyServerContent: @Composable () -> Unit = {
                                            Column(
                                                modifier = Modifier.padding(24.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = "服务端媒体库暂无内容",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = colors.secondaryLabel,
                                                )
                                                TextButton(onClick = { startDirectoryScan() }) {
                                                    Text("扫描目录文件", color = colors.accent, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }
                                        if (layoutInfo.isTabletOrWide) {
                                            SpecularCard(cornerRadius = 20.dp) { emptyServerContent() }
                                        } else {
                                            GlassCard(cornerRadius = 20.dp) { emptyServerContent() }
                                        }
                                    }
                                }
                                else -> {
                                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                        val paneWidthDp = maxWidth.value.roundToInt()
                                        val cols = AdaptiveLayoutMath.mediaLibraryColumns(paneWidthDp)

                                        LazyVerticalGrid(
                                            columns = GridCells.Fixed(cols),
                                            contentPadding = PaddingValues(
                                                start = layoutInfo.contentHorizontalPadding,
                                                end = layoutInfo.contentHorizontalPadding,
                                                top = headerHeightDp + 8.dp,
                                                bottom = navBarBottom + 36.dp,
                                            ),
                                            horizontalArrangement = Arrangement.spacedBy(gridHorizontalSpacing),
                                            verticalArrangement = Arrangement.spacedBy(posterVerticalSpacing),
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            itemsIndexed(
                                                items = items,
                                                key = { _, item -> "${item.mediaType}_${item.id}" },
                                            ) { index, item ->
                                                if (index >= items.lastIndex - 6 && hasMore && !isLoadingMore) {
                                                    LaunchedEffect(items.size) { loadNextPage() }
                                                }

                                                MediaPosterCard(
                                                    container = container,
                                                    server = server,
                                                    item = item,
                                                    status = mediaStatus,
                                                    isSelected = canDockInspector && selectedItem?.id == item.id,
                                                    onClick = {
                                                        selectedScannedItem = null
                                                        selectedItem = item
                                                    },
                                                )
                                            }

                                            if (hasMore || isLoadingMore) {
                                                item(span = { GridItemSpan(maxLineSpan) }, key = "media_footer") {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 12.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        if (isLoadingMore) {
                                                            CircularProgressIndicator(
                                                                modifier = Modifier.size(22.dp),
                                                                strokeWidth = 2.dp,
                                                                color = colors.accent,
                                                            )
                                                        } else {
                                                            TextButton(onClick = { loadNextPage() }) {
                                                                Text(
                                                                    text = "加载更多（${items.size}/$totalCount）",
                                                                    color = colors.accent,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Pad docked right SpecularCard Inspector (padded cleanly below floating header)
                    if (showDockedInspector) {
                        Box(
                            modifier = Modifier
                                .width(376.dp)
                                .fillMaxHeight()
                                .padding(
                                    top = headerHeightDp + 8.dp,
                                    end = layoutInfo.contentHorizontalPadding,
                                    bottom = navBarBottom + 16.dp,
                                ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .specularCard(cornerRadius = 20.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "媒体详情",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.label,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = {
                                            selectedItem = null
                                            selectedScannedItem = null
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "关闭详情",
                                            tint = colors.secondaryLabel,
                                        )
                                    }
                                }
                                IosHairlineDivider(startIndent = 0.dp)
                                selectedItem?.let { activeItem ->
                                    MediaItemDetailContent(
                                        container = container,
                                        server = server,
                                        item = activeItem,
                                        status = mediaStatus,
                                        isLaunchingPlayback = isLaunchingPlayback,
                                        onPlay = { epIdx, epLabel -> playMediaItem(activeItem, epIdx, epLabel) },
                                        onShowMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                    )
                                }
                                selectedScannedItem?.let { activeEntry ->
                                    ScannedMediaInspectorContent(
                                        container = container,
                                        server = server,
                                        entry = activeEntry,
                                        isLaunchingPlayback = isLaunchingPlayback,
                                        onOpen = { playScannedEntry(activeEntry) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            },
            overlay = {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .onSizeChanged { size ->
                            headerHeightDp = with(density) { size.height.toDp() }
                        },
                ) {
                    if (layoutInfo.isTabletOrWide) {
                        val mediaSubtitle = when {
                            isScanning -> "正在扫描 ($scannedDirsCount 目录 · ${scannedEntries.size} 项)"
                            !isServerLibraryTab -> "目录扫描 · ${filteredScannedEntries.size} 项"
                            totalCount > 0L -> "共 $totalCount 项 · ${server.displayName}"
                            else -> server.displayName
                        }
                        PadFloatingToolbar(
                            title = "媒体库",
                            subtitle = mediaSubtitle,
                            horizontalPadding = layoutInfo.contentHorizontalPadding,
                            leading = null,
                            centerContent = if (inlineTabsInToolbar) {
                                {
                                    IosSegmentedControl(
                                        items = tabLabels,
                                        selectedIndex = selectedTab.ordinal,
                                        onSelect = onSelectTab,
                                        modifier = Modifier.width(if (paneWidth >= 760.dp) 292.dp else 252.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            trailing = {
                                GlassCircle(
                                    size = 36.dp,
                                    clear = true,
                                    onClick = {
                                        if (isServerLibraryTab) {
                                            reloadNonce++
                                        } else {
                                            startDirectoryScan()
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "刷新媒体库",
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                GlassPill(
                                    tint = if (isScanning) colors.danger else null,
                                    chromaticAberration = true,
                                    onClick = {
                                        if (isScanning) {
                                            cancelDirectoryScan()
                                        } else {
                                            startDirectoryScan()
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isScanning) Icons.Rounded.Stop else Icons.Rounded.FolderCopy,
                                        contentDescription = null,
                                        tint = if (isScanning) colors.danger else colors.accent,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = if (isScanning) "停止扫描" else "目录扫描",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (isScanning) colors.danger else colors.accent,
                                    )
                                }
                            },
                        )

                        if (inlineTabsInToolbar) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MediaLibraryGlassSearchBar(
                                    keyword = keyword,
                                    onKeywordChange = { keyword = it },
                                    tab = selectedTab,
                                    modifier = Modifier
                                        .widthIn(max = 460.dp)
                                        .fillMaxWidth(),
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                IosSegmentedControl(
                                    items = tabLabels,
                                    selectedIndex = selectedTab.ordinal,
                                    onSelect = onSelectTab,
                                    modifier = Modifier.widthIn(max = 320.dp),
                                )
                                MediaLibraryGlassSearchBar(
                                    keyword = keyword,
                                    onKeywordChange = { keyword = it },
                                    tab = selectedTab,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    } else {
                        GlassTopBar(
                            title = "媒体库",
                            centerTitle = true,
                            leading = {
                                GlassCircle(
                                    size = 38.dp,
                                    onClick = onBack,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "返回",
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                            trailing = {
                                GlassPill(
                                    tint = if (isScanning) colors.danger else null,
                                    chromaticAberration = true,
                                    onClick = {
                                        if (isScanning) {
                                            cancelDirectoryScan()
                                        } else {
                                            startDirectoryScan()
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isScanning) Icons.Rounded.Stop else Icons.Rounded.FolderCopy,
                                        contentDescription = null,
                                        tint = if (isScanning) colors.danger else colors.accent,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = if (isScanning) "停止扫描" else "目录扫描",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (isScanning) colors.danger else colors.accent,
                                    )
                                }
                            },
                        )

                        IosSegmentedControl(
                            items = tabLabels,
                            selectedIndex = selectedTab.ordinal,
                            onSelect = onSelectTab,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                        MediaLibraryGlassSearchBar(
                            keyword = keyword,
                            onKeywordChange = { keyword = it },
                            tab = selectedTab,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                        )
                    }

                    // Live directory scan progress floating glass card
                    androidx.compose.animation.AnimatedVisibility(visible = isScanning) {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp),
                            cornerRadius = if (layoutInfo.isTabletOrWide) 20.dp else 16.dp,
                            tint = colors.accent,
                            useBackdrop = true,
                            elevated = true,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "正在扫描媒体目录（已扫描 $scannedDirsCount 个目录，发现 ${scannedEntries.size} 项）",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                        color = colors.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "取消",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.danger,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable { cancelDirectoryScan() }
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                                if (scanCurrentPath.isNotEmpty()) {
                                    Text(
                                        text = scanCurrentPath,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.secondaryLabel,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.5.dp)
                                        .clip(CircleShape),
                                    color = colors.accent,
                                    trackColor = colors.separator.copy(alpha = if (colors.isDark) 0.45f else 0.25f),
                                )
                            }
                        }
                    }
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = navBarBottom + 12.dp),
                )
            },
        )

        if (!canDockInspector) {
            selectedItem?.let { item ->
                MediaItemDetailSheet(
                    container = container,
                    server = server,
                    item = item,
                    status = mediaStatus,
                    isLaunchingPlayback = isLaunchingPlayback,
                    onDismiss = { selectedItem = null },
                    onPlay = { epIdx, epLabel -> playMediaItem(item, epIdx, epLabel) },
                    onShowMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                )
            }
        }
    }
}

@Composable
private fun MediaLibraryGlassSearchBar(
    keyword: String,
    onKeywordChange: (String) -> Unit,
    tab: MediaLibraryTab,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val placeholder = when (tab) {
        MediaLibraryTab.ALL -> "搜索全部媒体..."
        MediaLibraryTab.MOVIES -> "搜索影视或剧集..."
        MediaLibraryTab.VIDEOS -> "搜索视频..."
        MediaLibraryTab.IMAGES -> "搜索图片..."
        MediaLibraryTab.AUDIO -> "搜索音频..."
    }
    Row(
        modifier = modifier
            .liquidGlass(
                shape = CircleShape,
                elevated = true,
                chromaticAberration = true,
            )
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        BasicTextField(
            value = keyword,
            onValueChange = onKeywordChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.label),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (keyword.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.tertiaryLabel,
                    )
                }
                inner()
            },
        )
        if (keyword.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "清除",
                tint = colors.secondaryLabel,
                modifier = Modifier
                    .size(18.dp)
                    .clickable { onKeywordChange("") },
            )
        }
    }
}

@Composable
private fun MediaPosterCard(
    container: AppContainer,
    server: ServerConfig,
    item: MediaLibraryItem,
    status: MediaLibraryStatus?,
    isSelected: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val selectionBrush = Brush.linearGradient(listOf(colors.accent, colors.teal))

    val posterInner: @Composable () -> Unit = {
        Box(modifier = Modifier.fillMaxSize()) {
            AuthenticatedPosterImage(
                container = container,
                server = server,
                item = item,
                status = status,
                modifier = Modifier.fillMaxSize(),
            )

            // Rating frosted pill in top-trailing corner
            if (item.rating > 0.0) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = Color(0xFFFFD60A),
                        modifier = Modifier.size(11.dp),
                    )
                    Text(
                        text = String.format(Locale.US, "%.1f", item.rating),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = Color.White,
                    )
                }
            }

            // Frosted bottom gradient metadata overlay
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.56f),
                                Color.Black.copy(alpha = 0.84f),
                            ),
                        ),
                    )
                    .padding(horizontal = 9.dp, vertical = 8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = item.displayTitle,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                        ),
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val sub = buildString {
                        if (item.displayYear.isNotEmpty()) append(item.displayYear)
                        if (item.fileSize > 0L) {
                            if (isNotEmpty()) append(" · ")
                            append(Formatters.formatBytes(item.fileSize))
                        }
                    }
                    if (sub.isNotEmpty()) {
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    if (layoutInfo.isTabletOrWide) {
        val outerShape = RoundedCornerShape(20.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .specularCard(cornerRadius = 20.dp)
                .then(
                    if (isSelected) {
                        Modifier.border(width = 2.dp, brush = selectionBrush, shape = outerShape)
                    } else {
                        Modifier
                    },
                )
                .clickable(onClick = onClick)
                .padding(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(14.dp)),
            ) {
                posterInner()
            }
        }
    } else {
        val shape = RoundedCornerShape(16.dp)
        val defaultRimBrush = rememberGlassRimBrush(colors)
        val rimBrush = if (isSelected) selectionBrush else defaultRimBrush
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .shadow(
                    elevation = if (colors.isDark) 8.dp else 4.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.32f else 0.10f),
                    spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.32f else 0.10f),
                )
                .clip(shape)
                .background(colors.glassSurface)
                .border(width = if (isSelected) 2.dp else 0.65.dp, brush = rimBrush, shape = shape)
                .clickable(onClick = onClick),
        ) {
            posterInner()
        }
    }
}

@Composable
private fun ScannedMediaCard(
    container: AppContainer,
    server: ServerConfig,
    entry: ScannedMediaEntry,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val selectionBrush = Brush.linearGradient(listOf(colors.accent, colors.teal))

    val cardInner: @Composable (Dp) -> Unit = { innerCorner ->
        Box(modifier = Modifier.fillMaxSize()) {
            FileThumbnailCard(
                container = container,
                server = server,
                path = entry.path,
                obj = entry.obj,
                cornerRadius = innerCorner,
                showBadges = false,
                modifier = Modifier.fillMaxSize(),
            )

            // Media kind badge top-end
            val kindIcon = when {
                entry.obj.isVideo -> Icons.Rounded.Movie
                entry.obj.isImage -> Icons.Rounded.Image
                else -> Icons.Rounded.MusicNote
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.42f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape)
                    .padding(5.dp),
            ) {
                Icon(
                    imageVector = kindIcon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
            }

            // Frosted metadata footer overlay
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.86f)),
                        ),
                    )
                    .padding(horizontal = 9.dp, vertical = 8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = entry.obj.name,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                        ),
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = Formatters.formatBytes(entry.obj.size),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                    )
                }
            }
        }
    }

    if (layoutInfo.isTabletOrWide) {
        val outerShape = RoundedCornerShape(20.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .specularCard(cornerRadius = 20.dp)
                .then(
                    if (isSelected) {
                        Modifier.border(width = 2.dp, brush = selectionBrush, shape = outerShape)
                    } else {
                        Modifier
                    },
                )
                .clickable(onClick = onClick)
                .padding(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(14.dp)),
            ) {
                cardInner(14.dp)
            }
        }
    } else {
        val shape = RoundedCornerShape(16.dp)
        val defaultRimBrush = rememberGlassRimBrush(colors)
        val rimBrush = if (isSelected) selectionBrush else defaultRimBrush
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(shape)
                .background(colors.glassSurface)
                .border(width = if (isSelected) 2.dp else 0.65.dp, brush = rimBrush, shape = shape)
                .clickable(onClick = onClick),
        ) {
            cardInner(16.dp)
        }
    }
}

@Composable
private fun ScannedMediaInspectorContent(
    container: AppContainer,
    server: ServerConfig,
    entry: ScannedMediaEntry,
    isLaunchingPlayback: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FileThumbnailCard(
            container = container,
            server = server,
            path = entry.path,
            obj = entry.obj,
            cornerRadius = 14.dp,
            showBadges = true,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f),
        )
        Text(
            text = entry.obj.name,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = colors.label,
        )
        Text(
            text = PathUtils.parentPath(entry.path),
            style = MaterialTheme.typography.bodySmall,
            color = colors.secondaryLabel,
        )
        Text(
            text = Formatters.formatBytes(entry.obj.size),
            style = MaterialTheme.typography.labelMedium,
            color = colors.tertiaryLabel,
        )
        Button(
            onClick = onOpen,
            enabled = !isLaunchingPlayback,
            colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (entry.obj.isImage) "查看图片" else "立即播放",
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun AuthenticatedPosterImage(
    container: AppContainer,
    server: ServerConfig,
    item: MediaLibraryItem,
    status: MediaLibraryStatus?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val coverUrl = remember(server.id, item.id, item.cover, status) {
        container.appState.api(server).mediaCoverUrl(item, status)
    }
    val cacheKey = remember(server.id, item.id, coverUrl) {
        "media_cover|${server.id}|${item.id}|${coverUrl.orEmpty()}"
    }
    var posterBitmap by remember(cacheKey) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(cacheKey, coverUrl) {
        if (coverUrl.isNullOrBlank()) {
            posterBitmap = null
            return@LaunchedEffect
        }
        val cached = withContext(Dispatchers.IO) {
            container.diskImageCache.get(cacheKey)
        }
        if (cached != null && cached.isNotEmpty()) {
            posterBitmap = decodePosterBytes(cached)
            return@LaunchedEffect
        }
        val bytes = try {
            container.appState.api(server).downloadData(coverUrl, maxBytes = 10L * 1024L * 1024L)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (bytes != null && bytes.isNotEmpty()) {
            container.diskImageCache.put(cacheKey, bytes)
            posterBitmap = decodePosterBytes(bytes)
        }
    }

    Box(
        modifier = modifier.background(
            Brush.verticalGradient(
                listOf(colors.glassSurface, colors.glassClearSurface),
            ),
        ),
        contentAlignment = Alignment.Center,
    ) {
        val img = posterBitmap
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = item.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = if (item.mediaType.equals("image", ignoreCase = true)) Icons.Rounded.Image else Icons.Rounded.Movie,
                contentDescription = null,
                tint = colors.tertiaryLabel,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaItemDetailSheet(
    container: AppContainer,
    server: ServerConfig,
    item: MediaLibraryItem,
    status: MediaLibraryStatus?,
    isLaunchingPlayback: Boolean,
    onDismiss: () -> Unit,
    onPlay: (episodeIndex: Int, episodeLabel: String?) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val colors = LocalOpenListColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.glassCapsuleSurface,
    ) {
        MediaItemDetailContent(
            container = container,
            server = server,
            item = item,
            status = status,
            isLaunchingPlayback = isLaunchingPlayback,
            onPlay = onPlay,
            onShowMessage = onShowMessage,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaItemDetailContent(
    container: AppContainer,
    server: ServerConfig,
    item: MediaLibraryItem,
    status: MediaLibraryStatus?,
    isLaunchingPlayback: Boolean,
    onPlay: (episodeIndex: Int, episodeLabel: String?) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val scope = rememberCoroutineScope()
    val episodes = remember(item) { item.parsedEpisodes() }
    val scrollState = rememberScrollState()
    val rimBrush = rememberGlassRimBrush(colors)

    var selectedEpisode by remember(item.id) {
        mutableStateOf<MediaEpisodeInfo?>(episodes.firstOrNull())
    }
    val currentEpIndex = selectedEpisode?.index ?: 0
    var isServerFavorite by remember(item.id, currentEpIndex) { mutableStateOf(false) }
    var togglingFavorite by remember(item.id) { mutableStateOf(false) }

    LaunchedEffect(item.id) {
        scrollState.scrollTo(0)
    }

    LaunchedEffect(server.id, item.id, currentEpIndex) {
        try {
            val fav = container.appState.api(server).getMediaProgress(item.id, currentEpIndex)
            isServerFavorite = fav
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep default
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .padding(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AuthenticatedPosterImage(
                container = container,
                server = server,
                item = item,
                status = status,
                modifier = Modifier
                    .width(104.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(14.dp))
                    .border(0.6.dp, rimBrush, RoundedCornerShape(14.dp)),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.displayTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.label,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (item.rating > 0.0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = Color(0xFFFFD60A),
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f", item.rating),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = colors.label,
                            )
                        }
                    }
                    if (item.displayYear.isNotEmpty()) {
                        Text(
                            text = item.displayYear,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.secondaryLabel,
                        )
                    }
                    if (item.fileSize > 0L) {
                        Text(
                            text = Formatters.formatBytes(item.fileSize),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.secondaryLabel,
                        )
                    }
                }

                if (item.genre.isNotBlank()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item.genre.split(",", "、", "/", " ")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .take(6)
                            .forEach { tag ->
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.accent.copy(alpha = 0.14f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = tag,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accent,
                                    )
                                }
                            }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        enabled = !isLaunchingPlayback,
                        onClick = {
                            val ep = selectedEpisode
                            val epLabel = ep?.let {
                                it.title.ifBlank { it.fileName.ifBlank { "${item.displayTitle} E${it.index + 1}" } }
                            }
                            onPlay(currentEpIndex, epLabel)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        if (isLaunchingPlayback) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (item.mediaType.equals("image", ignoreCase = true)) "查看图片" else "立即播放",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.glassSurface)
                            .border(0.6.dp, rimBrush, CircleShape)
                            .clickable(enabled = !togglingFavorite) {
                                val targetFav = !isServerFavorite
                                togglingFavorite = true
                                scope.launch {
                                    try {
                                        container.appState.api(server).setMediaFavorite(
                                            itemId = item.id,
                                            episodeIndex = currentEpIndex,
                                            favorite = targetFav,
                                        )
                                        isServerFavorite = targetFav
                                        onShowMessage(if (targetFav) "已添加到服务端收藏" else "已取消服务端收藏")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (err: Exception) {
                                        onShowMessage("收藏操作失败：${err.message ?: "未知错误"}")
                                    } finally {
                                        togglingFavorite = false
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (isServerFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = "收藏",
                            tint = if (isServerFavorite) colors.warning else colors.secondaryLabel,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (isServerFavorite) "已收藏" else "收藏",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.label,
                        )
                    }
                }
            }
        }

        val plotText = item.plot.ifBlank { item.description }.trim()
        if (plotText.isNotEmpty()) {
            IosHairlineDivider(startIndent = 0.dp)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "简介",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                )
                Text(
                    text = plotText,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                    color = colors.secondaryLabel,
                )
            }
        }

        if (episodes.isNotEmpty()) {
            IosHairlineDivider(startIndent = 0.dp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "选集 (${episodes.size})",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    episodes.forEach { ep ->
                        val isSelected = selectedEpisode?.id == ep.id
                        val label = ep.title.ifBlank {
                            if (ep.season != null) "S${ep.season}E${ep.index + 1}" else "第 ${ep.index + 1} 集"
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) colors.accent else colors.glassSurface)
                                .border(0.6.dp, rimBrush, RoundedCornerShape(10.dp))
                                .clickable(enabled = !isLaunchingPlayback) {
                                    selectedEpisode = ep
                                    val epLabel = ep.title.ifBlank { ep.fileName.ifBlank { label } }
                                    onPlay(ep.index, epLabel)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (isSelected) Color.White else colors.label,
                            )
                        }
                    }
                }
            }
        }
    }
}

private suspend fun decodePosterBytes(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        val maxSide = maxOf(opts.outWidth, opts.outHeight)
        while (maxSide / (sample * 2) >= 480) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
    }.getOrNull()
}
