package com.openlist.android.ui.recent

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openlist.android.core.model.FavoriteItem
import com.openlist.android.core.model.OfflineFileRecord
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.model.WatchHistoryItem
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.ui.browser.FileFormatIconBadge
import com.openlist.android.ui.browser.FileThumbnailCard
import com.openlist.android.ui.offline.OfflineSection
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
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
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val servers by container.appState.servers.collectAsState()
    val history by container.appState.history.collectAsState()
    val favorites by container.appState.favorites.collectAsState()
    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeDownloads by container.offlineManager.activeTasks.collectAsState()
    val pausedDownloads by container.offlineManager.pausedTasks.collectAsState()

    // 0 = 历史, 1 = 收藏, 2 = 离线 (matches iOS RecentView)
    var selectedSegment by remember { mutableIntStateOf(0) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val serverById = remember(servers) { servers.associateBy { it.id } }

    val canClearCurrent = when (selectedSegment) {
        0 -> history.isNotEmpty()
        1 -> favorites.isNotEmpty()
        else -> offlineRecords.isNotEmpty() || activeDownloads.isNotEmpty() || pausedDownloads.isNotEmpty()
    }

    fun openFileItem(
        targetServer: ServerConfig,
        path: String,
        obj: OpenListObject,
        explicitLocalFile: File? = null,
    ) {
        val localFile = explicitLocalFile ?: container.offlineManager.localFileFast(targetServer.id, path)
        when {
            obj.isVideo -> onOpenVideo(targetServer, path, obj, listOf(path to obj), localFile)
            obj.isImage -> onOpenImages(targetServer, listOf(path to obj), 0, localFile)
            obj.isAudio -> {
                scope.launch {
                    val api = container.appState.api(targetServer)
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
                                PathUtils.directFileUrl(targetServer.baseUrlString, path, obj.sign)?.let { url ->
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
                        snackbarHostState.showSnackbar("无法播放该音频文件")
                    }
                }
            }
            else -> onOpenFilePreview(targetServer, path, obj, localFile)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(bottom = bottomContentPadding),
                )
            },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colors.cardBackground.copy(alpha = 0.88f),
                        titleContentColor = colors.label,
                    ),
                    title = {
                        Text(
                            text = "最近",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    actions = {
                        if (canClearCurrent) {
                            TextButton(onClick = { showClearConfirm = true }) {
                                Text("清空", color = colors.danger)
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    IosSegmentedControl(
                        items = listOf("历史", "收藏", "离线"),
                        selectedIndex = selectedSegment,
                        onSelect = { selectedSegment = it },
                        modifier = if (layoutInfo.isTabletOrWide) {
                            Modifier.widthIn(max = 420.dp)
                        } else {
                            Modifier
                        },
                    )
                }

                when (selectedSegment) {
                    0 -> HistorySegmentList(
                        container = container,
                        history = history,
                        serverById = serverById,
                        fallbackServer = activeServer,
                        bottomContentPadding = bottomContentPadding,
                        onOpen = { item ->
                            val targetServer = serverById[item.serverId] ?: activeServer
                            openFileItem(targetServer, item.path, item.toObject())
                        },
                        onDelete = { item ->
                            scope.launch { container.appState.removeHistoryItem(item.id) }
                        },
                    )
                    1 -> FavoritesSegmentList(
                        container = container,
                        favorites = favorites,
                        serverById = serverById,
                        fallbackServer = activeServer,
                        bottomContentPadding = bottomContentPadding,
                        onOpen = { fav ->
                            val targetServer = serverById[fav.serverId] ?: activeServer
                            if (fav.isFolder) {
                                onNavigateToFolder(targetServer, fav.path)
                            } else {
                                openFileItem(targetServer, fav.path, fav.toObject())
                            }
                        },
                        onDelete = { fav ->
                            scope.launch { container.appState.removeFavorite(fav.id) }
                        },
                    )
                    else -> OfflineSection(
                        container = container,
                        bottomContentPadding = bottomContentPadding,
                        onShowMessage = { msg ->
                            scope.launch { snackbarHostState.showSnackbar(msg) }
                        },
                        onOpenLocalRecord = { rec: OfflineFileRecord, localFile: File ->
                            val targetServer = serverById[rec.serverId] ?: activeServer
                            val obj = OpenListObject(
                                name = rec.name,
                                size = rec.sizeBytes,
                                isDir = false,
                                type = when {
                                    rec.isVideo -> OpenListFileKind.VIDEO.raw
                                    rec.isImage -> OpenListFileKind.IMAGE.raw
                                    else -> OpenListFileKind.UNKNOWN.raw
                                },
                            )
                            openFileItem(targetServer, rec.path, obj, explicitLocalFile = localFile)
                        },
                    )
                }
            }
        }
    }

    if (showClearConfirm) {
        val (title, body) = when (selectedSegment) {
            0 -> "清空观看历史" to "确定要清空全部播放和浏览历史吗？"
            1 -> "清空收藏" to "确定要移除所有收藏项目吗？"
            else -> "清空全部离线缓存" to "确定要取消所有下载并删除全部本地离线文件吗？"
        }
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(title) },
            text = { Text(body) },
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
                    Text("清空", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消")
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
    fallbackServer: ServerConfig,
    bottomContentPadding: Dp,
    onOpen: (WatchHistoryItem) -> Unit,
    onDelete: (WatchHistoryItem) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    if (history.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    tint = colors.tertiaryLabel,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "暂无观看历史",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.secondaryLabel,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "播放视频或浏览图片后，进度将自动保存在这里",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.tertiaryLabel,
                )
            }
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val cols = AdaptiveLayoutMath.cardListColumns(maxWidth.value.roundToInt())

        if (cols >= 2) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(cols),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = layoutInfo.contentHorizontalPadding,
                    end = layoutInfo.contentHorizontalPadding,
                    top = 4.dp,
                    bottom = bottomContentPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items = history, key = { it.id }) { item ->
                    HistoryItemCard(
                        container = container,
                        item = item,
                        targetServer = serverById[item.serverId] ?: fallbackServer,
                        onOpen = { onOpen(item) },
                        onDelete = { onDelete(item) },
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 14.dp,
                    end = 14.dp,
                    top = 4.dp,
                    bottom = bottomContentPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = history, key = { it.id }) { item ->
                    HistoryItemCard(
                        container = container,
                        item = item,
                        targetServer = serverById[item.serverId] ?: fallbackServer,
                        onOpen = { onOpen(item) },
                        onDelete = { onDelete(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryItemCard(
    container: AppContainer,
    item: WatchHistoryItem,
    targetServer: ServerConfig,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val obj = remember(item) { item.toObject() }

    GlassCard(
        cornerRadius = 14.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileThumbnailCard(
                container = container,
                server = targetServer,
                path = item.path,
                obj = obj,
                cornerRadius = 10.dp,
                showBadges = true,
                progressRatio = item.progressRatio,
                modifier = Modifier.size(width = 84.dp, height = 50.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val resumeText = when {
                    item.isVideo && item.progressRatio >= 0.90 -> "已看完"
                    item.shouldOfferResume && item.durationSeconds > 1.0 ->
                        "上次看到 ${Formatters.formatDuration(item.positionSeconds)} / ${Formatters.formatDuration(item.durationSeconds)}"
                    item.shouldOfferResume ->
                        "上次看到 ${Formatters.formatDuration(item.positionSeconds)}"
                    else -> "${item.serverName} · ${Formatters.formatRelativeDate(item.lastOpenedAtMs)}"
                }
                Text(
                    text = resumeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.shouldOfferResume) colors.accent else colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.isVideo && item.progressRatio > 0.01) {
                    LinearProgressIndicator(
                        progress = { item.progressRatio.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape),
                        color = if (item.progressRatio >= 0.90) colors.success else colors.accent,
                        trackColor = colors.separator,
                    )
                }
            }

            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除历史",
                    tint = colors.secondaryLabel,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun FavoritesSegmentList(
    container: AppContainer,
    favorites: List<FavoriteItem>,
    serverById: Map<String, ServerConfig>,
    fallbackServer: ServerConfig,
    bottomContentPadding: Dp,
    onOpen: (FavoriteItem) -> Unit,
    onDelete: (FavoriteItem) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    if (favorites.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.StarOutline,
                    contentDescription = null,
                    tint = colors.tertiaryLabel,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "暂无收藏内容",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.secondaryLabel,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "长按文件或使用目录菜单即可将常用目录与媒体加入收藏",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.tertiaryLabel,
                )
            }
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val cols = AdaptiveLayoutMath.cardListColumns(maxWidth.value.roundToInt())

        if (cols >= 2) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(cols),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = layoutInfo.contentHorizontalPadding,
                    end = layoutInfo.contentHorizontalPadding,
                    top = 4.dp,
                    bottom = bottomContentPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items = favorites, key = { it.id }) { fav ->
                    FavoriteItemCard(
                        container = container,
                        fav = fav,
                        targetServer = serverById[fav.serverId] ?: fallbackServer,
                        onOpen = { onOpen(fav) },
                        onDelete = { onDelete(fav) },
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 14.dp,
                    end = 14.dp,
                    top = 4.dp,
                    bottom = bottomContentPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = favorites, key = { it.id }) { fav ->
                    FavoriteItemCard(
                        container = container,
                        fav = fav,
                        targetServer = serverById[fav.serverId] ?: fallbackServer,
                        onOpen = { onOpen(fav) },
                        onDelete = { onDelete(fav) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteItemCard(
    container: AppContainer,
    fav: FavoriteItem,
    targetServer: ServerConfig,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val obj = remember(fav) { fav.toObject() }

    GlassCard(
        cornerRadius = 14.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (fav.isFolder) {
                FileFormatIconBadge(obj = obj, size = 40.dp)
            } else {
                FileThumbnailCard(
                    container = container,
                    server = targetServer,
                    path = fav.path,
                    obj = obj,
                    cornerRadius = 10.dp,
                    showBadges = true,
                    modifier = Modifier.size(width = 76.dp, height = 46.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = colors.warning,
                        modifier = Modifier.size(14.dp),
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
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${fav.serverName} · ${Formatters.formatRelativeDate(fav.addedAtMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.tertiaryLabel,
                )
            }

            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "移除收藏",
                    tint = colors.secondaryLabel,
                    modifier = Modifier.size(20.dp),
                )
            }

            if (fav.isFolder) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.tertiaryLabel,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
