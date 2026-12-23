package com.openlist.android.ui.recent

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.model.FavoriteItem
import com.openlist.android.core.model.OfflineFileRecord
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.model.WatchHistoryItem
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.service.ExternalPlayerLauncher
import com.openlist.android.ui.browser.FileFormatIconBadge
import com.openlist.android.ui.browser.FileThumbnailCard
import com.openlist.android.ui.offline.OfflineSection
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.EmptyStateGlassCard
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.PadFloatingToolbar
import com.openlist.android.ui.theme.SpecularCard
import com.openlist.android.ui.theme.rememberGlassRimBrush
import com.openlist.android.ui.theme.specularCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@Composable
fun RecentScreen(
    container: AppContainer,
    activeServer: ServerConfig,
    bottomContentPadding: Dp = 96.dp,
    onNavigateToFolder: (server: ServerConfig, path: String) -> Unit,
    onOpenVideo: (server: ServerConfig, path: String, obj: OpenListObject, playlist: List<Pair<String, OpenListObject>>, localFile: File?) -> Unit,
    onOpenImages: (server: ServerConfig, images: List<Pair<String, OpenListObject>>, initialIndex: Int, localFile: File?) -> Unit,
    onOpenFilePreview: (server: ServerConfig, path: String, obj: OpenListObject, localFile: File?) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val servers by container.appState.servers.collectAsState()
    val settings by container.appState.settings.collectAsState()
    val history by container.appState.history.collectAsState()
    val favorites by container.appState.favorites.collectAsState()
    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeDownloads by container.offlineManager.activeTasks.collectAsState()
    val pausedDownloads by container.offlineManager.pausedTasks.collectAsState()

    val navBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val effectiveBottomPadding = bottomContentPadding + navBottomInset + 12.dp

    // 0 = 历史, 1 = 收藏, 2 = 离线 (matches iOS RecentView)
    var selectedSegment by remember { mutableIntStateOf(0) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val serverById = remember(servers) { servers.associateBy { it.id } }

    val canClearCurrent = when (selectedSegment) {
        0 -> history.isNotEmpty()
        1 -> favorites.isNotEmpty()
        else -> offlineRecords.isNotEmpty() || activeDownloads.isNotEmpty() || pausedDownloads.isNotEmpty()
    }

    suspend fun resolveDirectMediaUrl(
        targetServer: ServerConfig,
        path: String,
        obj: OpenListObject,
    ): String? {
        val dir = PathUtils.parentPath(path)
        val folderPassword = container.appState.folderPassword(targetServer.id, dir)
        return withContext(Dispatchers.IO) {
            var resolved: String? = null
            try {
                val api = container.appState.api(targetServer)
                val info = try {
                    api.getFile(path = path, password = folderPassword)
                } catch (unauth: OpenListApiError.Unauthorized) {
                    if (container.appState.reauthenticateIfNeeded(targetServer)) {
                        container.appState.api(targetServer).getFile(path = path, password = folderPassword)
                    } else {
                        throw unauth
                    }
                }
                if (info.rawUrl.isNotBlank()) {
                    resolved = PathUtils.resolveMediaUrl(info.rawUrl, targetServer.baseUrlString)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Fall back to directFileUrl below
            }
            resolved ?: PathUtils.directFileUrl(
                serverBase = targetServer.baseUrlString,
                path = path,
                sign = obj.sign,
            ).takeIf { it.isNotBlank() }
        }
    }

    fun openFileItem(
        targetServer: ServerConfig,
        path: String,
        obj: OpenListObject,
        explicitLocalFile: File? = null,
    ) {
        val localFile = (explicitLocalFile ?: container.offlineManager.localFileFast(targetServer.id, path))
            ?.takeIf { it.exists() }
        when {
            obj.isVideo -> {
                val cryptCtx = if (localFile == null) container.appState.cryptContext(targetServer, path) else null
                val preferred = settings.preferredPlayer
                if (localFile == null && cryptCtx == null && preferred != ExternalPlayerApp.SYSTEM) {
                    scope.launch {
                        val streamUrl = resolveDirectMediaUrl(targetServer, path, obj)
                        if (streamUrl == null) {
                            snackbarHostState.showSnackbar("无法获取该视频的直链地址")
                            return@launch
                        }
                        container.appState.recordHistory(
                            server = targetServer,
                            path = path,
                            name = obj.name,
                            size = obj.size,
                            isVideo = obj.isVideo,
                            thumb = obj.thumb,
                            sign = obj.sign,
                        )
                        val launched = ExternalPlayerLauncher.launch(
                            context = context,
                            app = preferred,
                            url = streamUrl,
                            title = obj.name,
                        )
                        launched.onFailure { err ->
                            snackbarHostState.showSnackbar(err.message ?: "无法调起 ${preferred.displayName}")
                        }
                    }
                } else {
                    onOpenVideo(targetServer, path, obj, listOf(path to obj), localFile)
                }
            }
            obj.isImage -> onOpenImages(targetServer, listOf(path to obj), 0, localFile)
            obj.isAudio -> {
                scope.launch {
                    val track = withContext(Dispatchers.IO) {
                        if (localFile != null && localFile.exists()) {
                            AudioTrackItem(
                                id = "${targetServer.id}|$path",
                                serverId = targetServer.id,
                                serverName = targetServer.displayName,
                                path = path,
                                title = obj.name,
                                url = Uri.fromFile(localFile).toString(),
                                headers = emptyMap(),
                                isEncrypted = false,
                            )
                        } else {
                            val cryptCtx = container.appState.cryptContext(targetServer, path)
                            if (cryptCtx != null) {
                                container.cryptProxyServer.registerSession(
                                    context = cryptCtx,
                                    virtualOrRemotePath = path,
                                    fileName = obj.name,
                                )?.let { reg ->
                                    AudioTrackItem(
                                        id = "${targetServer.id}|$path",
                                        serverId = targetServer.id,
                                        serverName = targetServer.displayName,
                                        path = path,
                                        title = obj.name,
                                        url = reg.proxyUrl,
                                        headers = emptyMap(),
                                        isEncrypted = true,
                                    )
                                }
                            } else {
                                val resolvedUrl = resolveDirectMediaUrl(targetServer, path, obj)
                                resolvedUrl?.let { url ->
                                    val api = container.appState.api(targetServer)
                                    AudioTrackItem(
                                        id = "${targetServer.id}|$path",
                                        serverId = targetServer.id,
                                        serverName = targetServer.displayName,
                                        path = path,
                                        title = obj.name,
                                        url = url,
                                        headers = api.authHeadersForUrl(url),
                                        isEncrypted = false,
                                    )
                                }
                            }
                        }
                    }
                    if (track != null) {
                        container.audioPlayerManager.playQueue(listOf(track), 0)
                    } else {
                        snackbarHostState.showSnackbar("无法解析该音频的播放地址")
                    }
                }
            }
            else -> onOpenFilePreview(targetServer, path, obj, localFile)
        }
    }

    val density = LocalDensity.current
    var headerHeightDp by remember(layoutInfo.isTabletOrWide) {
        mutableStateOf(if (layoutInfo.isTabletOrWide) 78.dp else 124.dp)
    }

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            AmbientGlassBackground()

            val topContentPad = headerHeightDp + 6.dp
            when (selectedSegment) {
                0 -> HistorySegmentList(
                    container = container,
                    history = history,
                    serverById = serverById,
                    topContentPadding = topContentPad,
                    bottomContentPadding = effectiveBottomPadding,
                    onOpen = { item, matchedServer, localOfflineFile ->
                        val targetServer = matchedServer ?: activeServer
                        openFileItem(
                            targetServer = targetServer,
                            path = item.path,
                            obj = item.toObject(),
                            explicitLocalFile = localOfflineFile,
                        )
                    },
                    onDelete = { item ->
                        scope.launch { container.appState.removeHistoryItem(item.id) }
                    },
                )
                1 -> FavoritesSegmentList(
                    container = container,
                    favorites = favorites,
                    serverById = serverById,
                    topContentPadding = topContentPad,
                    bottomContentPadding = effectiveBottomPadding,
                    onOpen = { fav, matchedServer, localOfflineFile ->
                        if (fav.isFolder) {
                            if (matchedServer != null) {
                                onNavigateToFolder(matchedServer, fav.path)
                            }
                        } else {
                            val targetServer = matchedServer ?: activeServer
                            openFileItem(
                                targetServer = targetServer,
                                path = fav.path,
                                obj = fav.toObject(),
                                explicitLocalFile = localOfflineFile,
                            )
                        }
                    },
                    onDelete = { fav ->
                        scope.launch { container.appState.removeFavorite(fav.id) }
                    },
                )
                else -> OfflineSection(
                    container = container,
                    topContentPadding = topContentPad,
                    bottomContentPadding = bottomContentPadding,
                    onShowMessage = { msg ->
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                    onOpenLocalRecord = { rec: OfflineFileRecord, localFile: File ->
                        val targetServer = serverById[rec.serverId] ?: activeServer
                        val leaf = PathUtils.lastPathComponent(rec.path)
                        val raw = if (leaf.isNotEmpty() && leaf != rec.name) leaf else null
                        val ext = PathUtils.fileExtension(rec.name)
                        val kind = when {
                            rec.isVideo -> OpenListFileKind.VIDEO.raw
                            rec.isImage -> OpenListFileKind.IMAGE.raw
                            ext in PathUtils.audioExtensions -> OpenListFileKind.AUDIO.raw
                            else -> OpenListFileKind.UNKNOWN.raw
                        }
                        val obj = OpenListObject(
                            name = rec.name,
                            size = rec.sizeBytes,
                            isDir = false,
                            modified = Formatters.formatIsoTimestamp(rec.downloadedAtMs),
                            type = kind,
                            rawName = raw,
                        )
                        openFileItem(
                            targetServer = targetServer,
                            path = rec.path,
                            obj = obj,
                            explicitLocalFile = localFile,
                        )
                    },
                )
            }
        },
        overlay = {
            val offlineBadgeCount = activeDownloads.size + pausedDownloads.size
            val offlineLabel = if (offlineBadgeCount > 0) "离线 ($offlineBadgeCount)" else "离线"
            val segmentItems = listOf("历史", "收藏", offlineLabel)

            if (layoutInfo.isTabletOrWide) {
                val padSubtitle = when (selectedSegment) {
                    0 -> if (history.isNotEmpty()) "共 ${history.size} 条观看记录" else "继续观看与浏览历史"
                    1 -> if (favorites.isNotEmpty()) "已收藏 ${favorites.size} 项" else "个人收藏"
                    else -> when {
                        offlineBadgeCount > 0 -> "已离线 ${offlineRecords.size} 项 · $offlineBadgeCount 进行中"
                        offlineRecords.isNotEmpty() -> "已离线 ${offlineRecords.size} 项"
                        else -> "离线缓存"
                    }
                }
                PadFloatingToolbar(
                    title = "最近",
                    subtitle = padSubtitle,
                    horizontalPadding = layoutInfo.contentHorizontalPadding,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .onSizeChanged { size ->
                            headerHeightDp = with(density) { size.height.toDp() }
                        },
                    centerContent = {
                        IosSegmentedControl(
                            items = segmentItems,
                            selectedIndex = selectedSegment,
                            onSelect = { selectedSegment = it },
                            modifier = Modifier.width(256.dp),
                        )
                    },
                    trailing = if (canClearCurrent) {
                        {
                            GlassPill(
                                tint = colors.danger,
                                chromaticAberration = true,
                                onClick = { showClearConfirm = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "清空",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.danger,
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            } else {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .onSizeChanged { size ->
                            headerHeightDp = with(density) { size.height.toDp() }
                        },
                ) {
                    GlassTopBar(
                        title = "最近与收藏",
                        centerTitle = false,
                        trailing = {
                            if (canClearCurrent) {
                                GlassPill(
                                    tint = colors.danger,
                                    chromaticAberration = true,
                                    onClick = { showClearConfirm = true },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = "清空",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.danger,
                                    )
                                }
                            }
                        },
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        IosSegmentedControl(
                            items = segmentItems,
                            selectedIndex = selectedSegment,
                            onSelect = { selectedSegment = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = effectiveBottomPadding),
            )
        },
    )

    if (showClearConfirm) {
        val (title, body, confirmLabel) = when (selectedSegment) {
            0 -> Triple("清空观看历史", "确定要清空全部播放和浏览历史吗？", "清空记录")
            1 -> Triple("清空收藏", "确定要移除所有收藏项目吗？", "清空收藏")
            else -> Triple("清空全部离线缓存", "确定要取消所有下载并删除全部本地离线文件吗？", "清空离线文件")
        }
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = colors.glassFallbackElevated,
            title = { Text(title, fontWeight = FontWeight.SemiBold, color = colors.label) },
            text = { Text(body, color = colors.secondaryLabel) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        scope.launch {
                            when (selectedSegment) {
                                0 -> container.appState.clearHistory()
                                1 -> container.appState.clearFavorites()
                                else -> container.offlineManager.clearAll()
                            }
                        }
                    },
                ) {
                    Text(confirmLabel, color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }
}

@Composable
private fun HistorySegmentList(
    container: AppContainer,
    history: List<WatchHistoryItem>,
    serverById: Map<String, ServerConfig>,
    topContentPadding: Dp = 4.dp,
    bottomContentPadding: Dp,
    onOpen: (WatchHistoryItem, ServerConfig?, File?) -> Unit,
    onDelete: (WatchHistoryItem) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current

    if (history.isEmpty()) {
        EmptyStateGlassCard(
            icon = Icons.Rounded.History,
            title = "暂无最近记录",
            description = "观看过的视频和查看过的图片会出现在这里，视频会自动记录续播进度。",
            modifier = Modifier.padding(top = topContentPadding, bottom = bottomContentPadding),
        )
        return
    }

    val continueWatching = remember(history, serverById) {
        history.filter { item ->
            item.shouldOfferResume && (
                serverById[item.serverId] != null ||
                    container.offlineManager.localFileFast(item.serverId, item.path)?.exists() == true
                )
        }.take(10)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val cols = AdaptiveLayoutMath.cardListColumns(maxWidth.value.roundToInt())
        val gridSpacing = if (layoutInfo.isTabletOrWide) 16.dp else 12.dp
        val singleColPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp

        if (cols >= 2) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(cols),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = layoutInfo.contentHorizontalPadding,
                    end = layoutInfo.contentHorizontalPadding,
                    top = topContentPadding,
                    bottom = bottomContentPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                verticalArrangement = Arrangement.spacedBy(gridSpacing),
            ) {
                if (continueWatching.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "continue_watching_section") {
                        ContinueWatchingCarousel(
                            container = container,
                            items = continueWatching,
                            serverById = serverById,
                            horizontalPadding = 0.dp,
                            onOpen = onOpen,
                        )
                    }
                    item(span = { GridItemSpan(maxLineSpan) }, key = "all_history_header") {
                        SectionLabelRow(title = "全部记录 (${history.size})")
                    }
                }

                items(items = history, key = { it.id }) { item ->
                    val matchedServer = serverById[item.serverId]
                    val localFile = container.offlineManager.localFileFast(item.serverId, item.path)
                        ?.takeIf { it.exists() }
                    if (layoutInfo.isTabletOrWide) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .specularCard(cornerRadius = 20.dp),
                        ) {
                            HistoryRowContent(
                                container = container,
                                item = item,
                                matchedServer = matchedServer,
                                localOfflineFile = localFile,
                                onOpen = { onOpen(item, matchedServer, localFile) },
                                onDelete = { onDelete(item) },
                            )
                        }
                    } else {
                        GlassCard(
                            cornerRadius = 18.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            HistoryRowContent(
                                container = container,
                                item = item,
                                matchedServer = matchedServer,
                                localOfflineFile = localFile,
                                onOpen = { onOpen(item, matchedServer, localFile) },
                                onDelete = { onDelete(item) },
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = topContentPadding,
                    bottom = bottomContentPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(if (layoutInfo.isTabletOrWide) 16.dp else 14.dp),
            ) {
                if (continueWatching.isNotEmpty()) {
                    item(key = "continue_watching_section") {
                        ContinueWatchingCarousel(
                            container = container,
                            items = continueWatching,
                            serverById = serverById,
                            horizontalPadding = singleColPad,
                            onOpen = onOpen,
                        )
                    }
                }

                item(key = "history_grouped_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = singleColPad),
                    ) {
                        SectionLabelRow(
                            title = if (continueWatching.isNotEmpty()) "全部记录 (${history.size})" else "最近记录 (${history.size})",
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        if (layoutInfo.isTabletOrWide) {
                            SpecularCard(
                                cornerRadius = 20.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                history.forEachIndexed { index, item ->
                                    val matchedServer = serverById[item.serverId]
                                    val localFile = container.offlineManager.localFileFast(item.serverId, item.path)
                                        ?.takeIf { it.exists() }
                                    HistoryRowContent(
                                        container = container,
                                        item = item,
                                        matchedServer = matchedServer,
                                        localOfflineFile = localFile,
                                        onOpen = { onOpen(item, matchedServer, localFile) },
                                        onDelete = { onDelete(item) },
                                    )
                                    if (index < history.lastIndex) {
                                        IosHairlineDivider(startIndent = 100.dp)
                                    }
                                }
                            }
                        } else {
                            GlassCard(
                                cornerRadius = 18.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                history.forEachIndexed { index, item ->
                                    val matchedServer = serverById[item.serverId]
                                    val localFile = container.offlineManager.localFileFast(item.serverId, item.path)
                                        ?.takeIf { it.exists() }
                                    HistoryRowContent(
                                        container = container,
                                        item = item,
                                        matchedServer = matchedServer,
                                        localOfflineFile = localFile,
                                        onOpen = { onOpen(item, matchedServer, localFile) },
                                        onDelete = { onDelete(item) },
                                    )
                                    if (index < history.lastIndex) {
                                        IosHairlineDivider(startIndent = 104.dp)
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

@Composable
private fun ContinueWatchingCarousel(
    container: AppContainer,
    items: List<WatchHistoryItem>,
    serverById: Map<String, ServerConfig>,
    horizontalPadding: Dp,
    onOpen: (WatchHistoryItem, ServerConfig?, File?) -> Unit,
) {
    val layoutInfo = LocalWindowLayoutInfo.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(modifier = Modifier.padding(horizontal = horizontalPadding)) {
            SectionLabelRow(title = "继续观看")
        }
        Spacer(modifier = Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(if (layoutInfo.isTabletOrWide) 16.dp else 12.dp),
        ) {
            items(items = items, key = { "cw_${it.id}" }) { item ->
                val matchedServer = serverById[item.serverId]
                val localFile = container.offlineManager.localFileFast(item.serverId, item.path)
                    ?.takeIf { it.exists() }
                ContinueWatchingCard(
                    container = container,
                    item = item,
                    matchedServer = matchedServer,
                    localOfflineFile = localFile,
                    onClick = { onOpen(item, matchedServer, localFile) },
                )
            }
        }
    }
}

@Composable
private fun ContinueWatchingCard(
    container: AppContainer,
    item: WatchHistoryItem,
    matchedServer: ServerConfig?,
    localOfflineFile: File?,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val obj = remember(item) { item.toObject() }
    val timestampLabel = remember(item.positionSeconds, item.durationSeconds) {
        if (item.durationSeconds > 1.0) {
            "${Formatters.formatDuration(item.positionSeconds)} / ${Formatters.formatDuration(item.durationSeconds)}"
        } else {
            Formatters.formatDuration(item.positionSeconds)
        }
    }

    val mediaPreview: @Composable (Modifier, Dp) -> Unit = { previewModifier, innerCorner ->
        Box(modifier = previewModifier) {
            if (matchedServer != null) {
                FileThumbnailCard(
                    container = container,
                    server = matchedServer,
                    path = item.path,
                    obj = obj,
                    cornerRadius = innerCorner,
                    showBadges = false,
                    progressRatio = 0.0,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(colors.glassSurface, colors.glassClearSurface),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    FileFormatIconBadge(obj = obj, size = 44.dp)
                }
            }

            // Frosted bottom gradient scrim
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        ),
                    ),
            )

            // Centered translucent Liquid Glass play orb
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.42f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "继续播放",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }

            // Offline ready badge if cached locally
            if (localOfflineFile != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDone,
                        contentDescription = null,
                        tint = colors.success,
                        modifier = Modifier.size(11.dp),
                    )
                    Text(
                        text = "已离线",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = Color.White,
                    )
                }
            }

            // Frosted resume timestamp capsule & sleek progress bar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "继续播放",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = Color.White.copy(alpha = 0.92f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.42f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = timestampLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = Color.White,
                            maxLines = 1,
                        )
                    }
                }
                LinearProgressIndicator(
                    progress = { item.progressRatio.toFloat().coerceIn(0.02f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .clip(CircleShape),
                    color = colors.accent,
                    trackColor = Color.White.copy(alpha = 0.28f),
                )
            }
        }
    }

    if (layoutInfo.isTabletOrWide) {
        Column(
            modifier = Modifier
                .width(240.dp)
                .specularCard(cornerRadius = 20.dp)
                .clickable(onClick = onClick)
                .padding(8.dp),
        ) {
            mediaPreview(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp)),
                12.dp,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    ),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${item.serverName} · ${Formatters.formatRelativeDate(item.lastOpenedAtMs)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        GlassCard(
            cornerRadius = 18.dp,
            modifier = Modifier
                .width(228.dp)
                .clickable(onClick = onClick),
        ) {
            mediaPreview(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)),
                0.dp,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    ),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${item.serverName} · ${Formatters.formatRelativeDate(item.lastOpenedAtMs)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HistoryRowContent(
    container: AppContainer,
    item: WatchHistoryItem,
    matchedServer: ServerConfig?,
    localOfflineFile: File?,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val obj = remember(item) { item.toObject() }
    val canOpen = matchedServer != null || localOfflineFile != null
    val isFinished = item.isVideo && item.progressRatio >= 0.90
    val thumbCorner = if (layoutInfo.isTabletOrWide) 12.dp else 10.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (canOpen) Modifier.clickable(onClick = onOpen) else Modifier)
            .alpha(if (canOpen) 1f else 0.52f)
            .padding(
                start = if (layoutInfo.isTabletOrWide) 8.dp else 12.dp,
                end = 6.dp,
                top = if (layoutInfo.isTabletOrWide) 8.dp else 10.dp,
                bottom = if (layoutInfo.isTabletOrWide) 8.dp else 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RecentThumbnailCell(
            container = container,
            matchedServer = matchedServer,
            path = item.path,
            obj = obj,
            progressRatio = item.progressRatio,
            width = 80.dp,
            height = 48.dp,
            cornerRadius = thumbCorner,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (localOfflineFile != null) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDone,
                        contentDescription = null,
                        tint = colors.success,
                        modifier = Modifier.size(12.dp),
                    )
                }
                Text(
                    text = item.serverName,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (matchedServer == null) {
                    Text(
                        text = if (localOfflineFile != null) "· 仅离线可用" else "· 服务器已删除",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (localOfflineFile != null) colors.success else colors.warning,
                        maxLines = 1,
                    )
                } else {
                    Text(
                        text = "· ${Formatters.formatRelativeDate(item.lastOpenedAtMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tertiaryLabel,
                        maxLines = 1,
                    )
                }
            }

            if (item.isVideo && (item.positionSeconds >= 5.0 || item.progressRatio > 0.01)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LinearProgressIndicator(
                        progress = { item.progressRatio.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(CircleShape),
                        color = if (isFinished) colors.success else colors.accent,
                        trackColor = colors.separator.copy(alpha = if (colors.isDark) 0.45f else 0.25f),
                    )
                    if (isFinished) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = colors.success,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = "已看完",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = colors.success,
                                maxLines = 1,
                            )
                        }
                    } else {
                        val timeText = if (item.durationSeconds > 1.0) {
                            "${Formatters.formatDuration(item.positionSeconds)} / ${Formatters.formatDuration(item.durationSeconds)}"
                        } else {
                            Formatters.formatDuration(item.positionSeconds)
                        }
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = colors.accent,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "删除历史",
                tint = colors.tertiaryLabel,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun FavoritesSegmentList(
    container: AppContainer,
    favorites: List<FavoriteItem>,
    serverById: Map<String, ServerConfig>,
    topContentPadding: Dp = 4.dp,
    bottomContentPadding: Dp,
    onOpen: (FavoriteItem, ServerConfig?, File?) -> Unit,
    onDelete: (FavoriteItem) -> Unit,
) {
    val layoutInfo = LocalWindowLayoutInfo.current

    if (favorites.isEmpty()) {
        EmptyStateGlassCard(
            icon = Icons.Rounded.StarOutline,
            title = "暂无收藏",
            description = "长按文件或在目录菜单、播放器、画廊中点击星标即可收藏视频、图片或常用目录。",
            modifier = Modifier.padding(top = topContentPadding, bottom = bottomContentPadding),
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val cols = AdaptiveLayoutMath.cardListColumns(maxWidth.value.roundToInt())
        val gridSpacing = if (layoutInfo.isTabletOrWide) 16.dp else 12.dp
        val singleColPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp

        if (cols >= 2) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(cols),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = layoutInfo.contentHorizontalPadding,
                    end = layoutInfo.contentHorizontalPadding,
                    top = topContentPadding,
                    bottom = bottomContentPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                verticalArrangement = Arrangement.spacedBy(gridSpacing),
            ) {
                items(items = favorites, key = { it.id }) { fav ->
                    val matchedServer = serverById[fav.serverId]
                    val localFile = if (!fav.isFolder) {
                        container.offlineManager.localFileFast(fav.serverId, fav.path)?.takeIf { it.exists() }
                    } else {
                        null
                    }
                    if (layoutInfo.isTabletOrWide) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .specularCard(cornerRadius = 20.dp),
                        ) {
                            FavoriteRowContent(
                                container = container,
                                fav = fav,
                                matchedServer = matchedServer,
                                localOfflineFile = localFile,
                                onOpen = { onOpen(fav, matchedServer, localFile) },
                                onDelete = { onDelete(fav) },
                            )
                        }
                    } else {
                        GlassCard(
                            cornerRadius = 18.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            FavoriteRowContent(
                                container = container,
                                fav = fav,
                                matchedServer = matchedServer,
                                localOfflineFile = localFile,
                                onOpen = { onOpen(fav, matchedServer, localFile) },
                                onDelete = { onDelete(fav) },
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = singleColPad,
                    end = singleColPad,
                    top = topContentPadding,
                    bottom = bottomContentPadding,
                ),
            ) {
                item(key = "favorites_grouped_card") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SectionLabelRow(title = "已收藏 (${favorites.size})")
                        Spacer(modifier = Modifier.height(6.dp))
                        if (layoutInfo.isTabletOrWide) {
                            SpecularCard(
                                cornerRadius = 20.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                favorites.forEachIndexed { index, fav ->
                                    val matchedServer = serverById[fav.serverId]
                                    val localFile = if (!fav.isFolder) {
                                        container.offlineManager.localFileFast(fav.serverId, fav.path)
                                            ?.takeIf { it.exists() }
                                    } else {
                                        null
                                    }
                                    FavoriteRowContent(
                                        container = container,
                                        fav = fav,
                                        matchedServer = matchedServer,
                                        localOfflineFile = localFile,
                                        onOpen = { onOpen(fav, matchedServer, localFile) },
                                        onDelete = { onDelete(fav) },
                                    )
                                    if (index < favorites.lastIndex) {
                                        IosHairlineDivider(startIndent = 96.dp)
                                    }
                                }
                            }
                        } else {
                            GlassCard(
                                cornerRadius = 18.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                favorites.forEachIndexed { index, fav ->
                                    val matchedServer = serverById[fav.serverId]
                                    val localFile = if (!fav.isFolder) {
                                        container.offlineManager.localFileFast(fav.serverId, fav.path)
                                            ?.takeIf { it.exists() }
                                    } else {
                                        null
                                    }
                                    FavoriteRowContent(
                                        container = container,
                                        fav = fav,
                                        matchedServer = matchedServer,
                                        localOfflineFile = localFile,
                                        onOpen = { onOpen(fav, matchedServer, localFile) },
                                        onDelete = { onDelete(fav) },
                                    )
                                    if (index < favorites.lastIndex) {
                                        IosHairlineDivider(startIndent = 100.dp)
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

@Composable
private fun FavoriteRowContent(
    container: AppContainer,
    fav: FavoriteItem,
    matchedServer: ServerConfig?,
    localOfflineFile: File?,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val obj = remember(fav) { fav.toObject() }
    val canOpen = if (fav.isFolder) matchedServer != null else (matchedServer != null || localOfflineFile != null)
    val thumbCorner = if (layoutInfo.isTabletOrWide) 12.dp else 10.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (canOpen) Modifier.clickable(onClick = onOpen) else Modifier)
            .alpha(if (canOpen) 1f else 0.52f)
            .padding(
                start = if (layoutInfo.isTabletOrWide) 8.dp else 12.dp,
                end = 6.dp,
                top = if (layoutInfo.isTabletOrWide) 8.dp else 10.dp,
                bottom = if (layoutInfo.isTabletOrWide) 8.dp else 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (fav.isFolder) {
            Box(
                modifier = Modifier.size(width = 76.dp, height = 46.dp),
                contentAlignment = Alignment.Center,
            ) {
                FileFormatIconBadge(obj = obj, size = 42.dp)
            }
        } else {
            RecentThumbnailCell(
                container = container,
                matchedServer = matchedServer,
                path = fav.path,
                obj = obj,
                progressRatio = 0.0,
                width = 76.dp,
                height = 46.dp,
                cornerRadius = thumbCorner,
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = colors.warning,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = fav.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = fav.path,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                ),
                color = colors.secondaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = fav.serverName,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.tertiaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (matchedServer == null) {
                    Text(
                        text = if (localOfflineFile != null) "· 仅离线可用" else "· 服务器已删除",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (localOfflineFile != null) colors.success else colors.warning,
                        maxLines = 1,
                    )
                } else if (!fav.isFolder && fav.size > 0L) {
                    Text(
                        text = "· ${Formatters.formatBytes(fav.size)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tertiaryLabel,
                        maxLines = 1,
                    )
                } else {
                    Text(
                        text = "· ${Formatters.formatRelativeDate(fav.addedAtMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tertiaryLabel,
                        maxLines = 1,
                    )
                }
            }
        }

        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "移除收藏",
                tint = colors.tertiaryLabel,
                modifier = Modifier.size(18.dp),
            )
        }

        if (fav.isFolder && matchedServer != null) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.tertiaryLabel,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(18.dp),
            )
        }
    }
}

@Composable
private fun RecentThumbnailCell(
    container: AppContainer,
    matchedServer: ServerConfig?,
    path: String,
    obj: OpenListObject,
    progressRatio: Double,
    width: Dp,
    height: Dp,
    cornerRadius: Dp = 10.dp,
) {
    val colors = LocalOpenListColors.current
    val shape = RoundedCornerShape(cornerRadius)
    if (matchedServer != null) {
        FileThumbnailCard(
            container = container,
            server = matchedServer,
            path = path,
            obj = obj,
            cornerRadius = cornerRadius,
            showBadges = false,
            progressRatio = progressRatio,
            modifier = Modifier.size(width = width, height = height),
        )
    } else {
        val rimBrush = rememberGlassRimBrush(colors)
        Box(
            modifier = Modifier
                .size(width = width, height = height)
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        listOf(colors.glassSurface, colors.glassClearSurface),
                    ),
                )
                .border(0.6.dp, rimBrush, shape),
            contentAlignment = Alignment.Center,
        ) {
            FileFormatIconBadge(obj = obj, size = 30.dp)
        }
    }
}

@Composable
private fun SectionLabelRow(title: String) {
    val colors = LocalOpenListColors.current
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
        ),
        color = colors.secondaryLabel,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}
