package com.openlist.android.ui.search

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.BrowserFilter
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.SearchResultNode
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.ui.browser.FileFormatIconBadge
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private const val SEARCH_DEBOUNCE_MS = 320L
private const val SEARCH_PAGE_SIZE = 60

private fun matchesSearchMediaFilter(node: SearchResultNode, filter: BrowserFilter): Boolean {
    if (filter == BrowserFilter.ALL) return true
    val obj = node.toObject()
    return when (filter) {
        BrowserFilter.ALL -> true
        BrowserFilter.VIDEO -> obj.isVideo
        BrowserFilter.IMAGE -> obj.isImage
        BrowserFilter.AUDIO -> obj.isAudio
        BrowserFilter.DOCUMENT -> obj.isDocumentLike
        BrowserFilter.ARCHIVE -> obj.isArchive
        BrowserFilter.FOLDER -> obj.isFolder
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun GlobalSearchScreen(
    container: AppContainer,
    server: ServerConfig,
    initialScopePath: String? = null,
    showBackButton: Boolean = false,
    onBack: (() -> Unit)? = null,
    bottomContentPadding: Dp = 96.dp,
    onNavigateToFolder: (String) -> Unit,
    onOpenVideo: (path: String, obj: OpenListObject, playlist: List<Pair<String, OpenListObject>>, localFile: File?) -> Unit,
    onOpenImages: (images: List<Pair<String, OpenListObject>>, initialIndex: Int, localFile: File?) -> Unit,
    onOpenFilePreview: (path: String, obj: OpenListObject, localFile: File?) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by container.appState.settings.collectAsState()
    val favorites by container.appState.favorites.collectAsState()
    val offlineRecords by container.offlineManager.records.collectAsState()

    val rootPath = remember(server.rootPath) { PathUtils.normalizePath(server.rootPath) }
    val normalizedInitialScope = remember(initialScopePath, rootPath) {
        initialScopePath?.takeIf { it.isNotBlank() }?.let { PathUtils.normalizePath(it) }
    }
    val hasSubtreeOption = normalizedInitialScope != null && normalizedInitialScope != rootPath && normalizedInitialScope != "/"

    var query by remember { mutableStateOf("") }
    // 0 = 全部, 1 = 文件夹, 2 = 文件 (matches OpenList /api/fs/search scope)
    var serverScope by remember { mutableIntStateOf(0) }
    var mediaFilter by remember { mutableStateOf(BrowserFilter.ALL) }
    var restrictToSubtree by remember(normalizedInitialScope) { mutableStateOf(hasSubtreeOption) }

    var remoteResults by remember(server.id) { mutableStateOf<List<SearchResultNode>>(emptyList()) }
    var vaultResults by remember(server.id) { mutableStateOf<List<SearchResultNode>>(emptyList()) }
    var remoteTotal by remember(server.id) { mutableLongStateOf(0L) }
    var currentPage by remember(server.id) { mutableIntStateOf(1) }

    var isSearching by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var remoteError by remember { mutableStateOf<String?>(null) }

    var actionTarget by remember { mutableStateOf<SearchResultNode?>(null) }

    val activeSearchParent = remember(restrictToSubtree, normalizedInitialScope, rootPath) {
        if (restrictToSubtree && normalizedInitialScope != null) normalizedInitialScope else rootPath
    }

    val offlinePathSet = remember(offlineRecords, server.id) {
        offlineRecords.filter { it.serverId == server.id }.map { it.path }.toSet()
    }
    val favoriteKeySet = remember(favorites, server.id) {
        favorites.filter { it.serverId == server.id }.map { it.id }.toSet()
    }

    // 320ms debounced concurrent search across remote /api/fs/search + local EncryptedVaultIndex
    LaunchedEffect(server.id, query, serverScope, activeSearchParent, mediaFilter, settings.enableEncryptedVaultIndex) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            remoteResults = emptyList()
            vaultResults = emptyList()
            remoteTotal = 0L
            currentPage = 1
            remoteError = null
            isSearching = false
            return@LaunchedEffect
        }

        delay(SEARCH_DEBOUNCE_MS)
        isSearching = true
        remoteError = null
        currentPage = 1

        try {
            coroutineScope {
                val remoteDeferred = async(Dispatchers.IO) {
                    runCatching {
                        val api = container.appState.api(server)
                        val pwd = container.appState.folderPassword(server.id, activeSearchParent)
                        api.search(
                            parent = activeSearchParent,
                            keywords = trimmed,
                            scope = serverScope,
                            page = 1,
                            perPage = SEARCH_PAGE_SIZE,
                            password = pwd,
                        )
                    }
                }
                val vaultDeferred = async(Dispatchers.IO) {
                    if (!settings.enableEncryptedVaultIndex) {
                        emptyList()
                    } else {
                        val profilesWithSecrets = container.appState.allEnabledCryptProfilesWithSecrets(server.id)
                        if (profilesWithSecrets.isEmpty()) {
                            emptyList()
                        } else {
                            val rawVault = container.vaultIndex.search(
                                serverId = server.id,
                                profilesWithSecrets = profilesWithSecrets,
                                query = trimmed,
                                subtreePrefix = if (activeSearchParent == "/") null else activeSearchParent,
                                filter = mediaFilter,
                                limit = 200,
                            )
                            rawVault.filter { node ->
                                when (serverScope) {
                                    1 -> node.isDir
                                    2 -> !node.isDir
                                    else -> true
                                }
                            }
                        }
                    }
                }

                val remoteOutcome = remoteDeferred.await()
                val vaultHits = vaultDeferred.await()

                vaultResults = vaultHits
                remoteOutcome.onSuccess { pageResp ->
                    remoteResults = pageResp.safeContent
                    remoteTotal = pageResp.total
                }.onFailure { err ->
                    remoteResults = emptyList()
                    remoteTotal = 0L
                    remoteError = err.message?.takeIf { it.isNotBlank() } ?: "服务端搜索不可用"
                }
            }
        } finally {
            isSearching = false
        }
    }

    // Merge vault results first (deduplicated by fullPath) + remote results filtered by client media chips
    val mergedResults = remember(vaultResults, remoteResults, mediaFilter) {
        val seen = HashSet<String>()
        val list = ArrayList<SearchResultNode>(vaultResults.size + remoteResults.size)
        for (node in vaultResults) {
            if (matchesSearchMediaFilter(node, mediaFilter) && seen.add(node.id)) {
                list.add(node)
            }
        }
        for (node in remoteResults) {
            if (matchesSearchMediaFilter(node, mediaFilter) && seen.add(node.id)) {
                list.add(node)
            }
        }
        list
    }

    val hasMoreRemote = remoteResults.size < remoteTotal && remoteResults.isNotEmpty() && remoteError == null

    fun loadMoreRemote() {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || isLoadingMore || !hasMoreRemote) return
        val nextPage = currentPage + 1
        scope.launch {
            isLoadingMore = true
            try {
                val api = container.appState.api(server)
                val pwd = container.appState.folderPassword(server.id, activeSearchParent)
                val resp = api.search(
                    parent = activeSearchParent,
                    keywords = trimmed,
                    scope = serverScope,
                    page = nextPage,
                    perPage = SEARCH_PAGE_SIZE,
                    password = pwd,
                )
                val existingIds = remoteResults.map { it.id }.toHashSet()
                val appended = resp.safeContent.filter { existingIds.add(it.id) }
                remoteResults = remoteResults + appended
                remoteTotal = resp.total
                currentPage = nextPage
            } catch (e: Exception) {
                snackbarHostState.showSnackbar("加载更多失败：${e.message ?: "未知错误"}")
            } finally {
                isLoadingMore = false
            }
        }
    }

    fun openNode(node: SearchResultNode) {
        val path = node.fullPath
        if (node.isDir) {
            onNavigateToFolder(path)
            return
        }
        val obj = node.toObject()
        val localFile = container.offlineManager.localFileFast(server.id, path)
        when {
            obj.isVideo -> onOpenVideo(path, obj, listOf(path to obj), localFile)
            obj.isImage -> onOpenImages(listOf(path to obj), 0, localFile)
            obj.isAudio -> {
                scope.launch {
                    val api = container.appState.api(server)
                    val track = withContext(Dispatchers.IO) {
                        if (localFile != null && localFile.exists()) {
                            AudioTrackItem(
                                id = "${server.id}|$path",
                                serverId = server.id,
                                serverName = server.displayName,
                                path = path,
                                title = obj.name,
                                url = Uri.fromFile(localFile).toString(),
                                headers = emptyMap(),
                                isEncrypted = false,
                            )
                        } else {
                            val cryptCtx = container.appState.cryptContext(server, path)
                            if (cryptCtx != null) {
                                container.cryptProxyServer.registerSession(
                                    context = cryptCtx,
                                    virtualOrRemotePath = path,
                                    fileName = obj.name,
                                )?.let { reg ->
                                    AudioTrackItem(
                                        id = "${server.id}|$path",
                                        serverId = server.id,
                                        serverName = server.displayName,
                                        path = path,
                                        title = obj.name,
                                        url = reg.proxyUrl,
                                        headers = emptyMap(),
                                        isEncrypted = true,
                                    )
                                }
                            } else {
                                PathUtils.directFileUrl(server.baseUrlString, path, obj.sign)?.let { url ->
                                    AudioTrackItem(
                                        id = "${server.id}|$path",
                                        serverId = server.id,
                                        serverName = server.displayName,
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
            else -> onOpenFilePreview(path, obj, localFile)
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
                    navigationIcon = {
                        if (showBackButton && onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "返回",
                                    tint = colors.accent,
                                )
                            }
                        }
                    },
                    title = {
                        Text(
                            text = "搜索",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
            ) {
                if (layoutInfo.isTabletOrWide) {
                    ReadableContentContainer(maxWidth = 960.dp) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                GlobalSearchInputBar(
                                    query = query,
                                    onQueryChange = { query = it },
                                    isSearching = isSearching,
                                    modifier = Modifier.weight(1f),
                                )
                                IosSegmentedControl(
                                    items = listOf("全部", "文件夹", "文件"),
                                    selectedIndex = serverScope,
                                    onSelect = { serverScope = it },
                                    modifier = Modifier.widthIn(max = 280.dp),
                                )
                            }

                            if (hasSubtreeOption && normalizedInitialScope != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilterChip(
                                        selected = restrictToSubtree,
                                        onClick = { restrictToSubtree = !restrictToSubtree },
                                        label = {
                                            Text(
                                                text = if (restrictToSubtree) {
                                                    "当前目录：${PathUtils.lastPathComponent(normalizedInitialScope)}"
                                                } else {
                                                    "范围：全站搜索"
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.FolderOpen,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                    )
                                }
                            }

                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = layoutInfo.contentHorizontalPadding, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(BrowserFilter.entries) { filter ->
                                    val selected = mediaFilter == filter
                                    Surface(
                                        shape = CircleShape,
                                        color = if (selected) colors.accent else colors.cardBackground,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .border(
                                                width = 0.5.dp,
                                                color = if (selected) colors.accent else colors.separator,
                                                shape = CircleShape,
                                            )
                                            .clickable { mediaFilter = filter },
                                    ) {
                                        Text(
                                            text = filter.label,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            ),
                                            color = if (selected) Color.White else colors.label,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }

                            if (remoteError != null && query.isNotBlank()) {
                                Text(
                                    text = "服务端搜索提示：$remoteError（已同时检索本地加密索引）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.warning,
                                    modifier = Modifier.padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp),
                                )
                            }
                        }
                    }
                } else {
                    // Search input field
                    GlobalSearchInputBar(
                        query = query,
                        onQueryChange = { query = it },
                        isSearching = isSearching,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )

                    // Scope segmented control (全部 / 文件夹 / 文件)
                    IosSegmentedControl(
                        items = listOf("全部", "文件夹", "文件"),
                        selectedIndex = serverScope,
                        onSelect = { serverScope = it },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                    )

                    // Subtree scope toggle when opened from a specific directory
                    if (hasSubtreeOption && normalizedInitialScope != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = restrictToSubtree,
                                onClick = { restrictToSubtree = !restrictToSubtree },
                                label = {
                                    Text(
                                        text = if (restrictToSubtree) {
                                            "当前目录：${PathUtils.lastPathComponent(normalizedInitialScope)}"
                                        } else {
                                            "范围：全站搜索"
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.FolderOpen,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }
                    }

                    // Client media filter chips
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(BrowserFilter.entries) { filter ->
                            val selected = mediaFilter == filter
                            Surface(
                                shape = CircleShape,
                                color = if (selected) colors.accent else colors.cardBackground,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .border(
                                        width = 0.5.dp,
                                        color = if (selected) colors.accent else colors.separator,
                                        shape = CircleShape,
                                    )
                                    .clickable { mediaFilter = filter },
                            ) {
                                Text(
                                    text = filter.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (selected) Color.White else colors.label,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }

                    if (remoteError != null && query.isNotBlank()) {
                        Text(
                            text = "服务端搜索提示：$remoteError（已同时检索本地加密索引）",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warning,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }

                // Results list / adaptive grid
                when {
                    query.trim().isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .weight(1f)
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = colors.tertiaryLabel,
                                    modifier = Modifier.size(44.dp),
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "输入关键词开始搜索",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.secondaryLabel,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "同时检索 OpenList 全站索引与本地 Rclone Crypt 加密目录索引",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.tertiaryLabel,
                                )
                            }
                        }
                    }
                    mergedResults.isEmpty() && !isSearching -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .weight(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "未找到匹配的文件或文件夹",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.secondaryLabel,
                            )
                        }
                    }
                    else -> {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxSize()
                                .weight(1f),
                        ) {
                            val availableWidthDp = maxWidth.value.roundToInt()
                            val cols = AdaptiveLayoutMath.cardListColumns(availableWidthDp)
                            val vaultCount = remember(mergedResults) { mergedResults.count { it.isFromVaultIndex } }

                            if (cols >= 2) {
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(cols),
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(
                                        start = layoutInfo.contentHorizontalPadding,
                                        end = layoutInfo.contentHorizontalPadding,
                                        top = 6.dp,
                                        bottom = bottomContentPadding,
                                    ),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    item(span = { GridItemSpan(maxLineSpan) }, key = "search_count") {
                                        SearchResultCountBanner(
                                            totalResults = mergedResults.size,
                                            vaultCount = vaultCount,
                                        )
                                    }

                                    items(items = mergedResults, key = { it.id }) { node ->
                                        val isOffline = node.fullPath in offlinePathSet
                                        val isFav = com.openlist.android.core.model.FavoriteItem.makeId(
                                            server.id,
                                            node.isDir,
                                            node.fullPath,
                                        ) in favoriteKeySet
                                        SearchResultCard(
                                            node = node,
                                            isFavorite = isFav,
                                            isOffline = isOffline,
                                            onClick = { openNode(node) },
                                            onLongClick = { actionTarget = node },
                                        )
                                    }

                                    if (hasMoreRemote) {
                                        item(span = { GridItemSpan(maxLineSpan) }, key = "load_more") {
                                            SearchLoadMoreFooter(
                                                isLoadingMore = isLoadingMore,
                                                shownCount = remoteResults.size,
                                                totalCount = remoteTotal,
                                                onLoadMore = { loadMoreRemote() },
                                            )
                                        }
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
                                    item(key = "search_count") {
                                        SearchResultCountBanner(
                                            totalResults = mergedResults.size,
                                            vaultCount = vaultCount,
                                        )
                                    }

                                    items(items = mergedResults, key = { it.id }) { node ->
                                        val isOffline = node.fullPath in offlinePathSet
                                        val isFav = com.openlist.android.core.model.FavoriteItem.makeId(
                                            server.id,
                                            node.isDir,
                                            node.fullPath,
                                        ) in favoriteKeySet
                                        SearchResultCard(
                                            node = node,
                                            isFavorite = isFav,
                                            isOffline = isOffline,
                                            onClick = { openNode(node) },
                                            onLongClick = { actionTarget = node },
                                        )
                                    }

                                    if (hasMoreRemote) {
                                        item(key = "load_more") {
                                            SearchLoadMoreFooter(
                                                isLoadingMore = isLoadingMore,
                                                shownCount = remoteResults.size,
                                                totalCount = remoteTotal,
                                                onLoadMore = { loadMoreRemote() },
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

    // Long-press action sheet for search result
    actionTarget?.let { node ->
        val obj = node.toObject()
        val isFav = com.openlist.android.core.model.FavoriteItem.makeId(
            server.id,
            node.isDir,
            node.fullPath,
        ) in favoriteKeySet
        val isOffline = node.fullPath in offlinePathSet

        ModalBottomSheet(
            onDismissRequest = { actionTarget = null },
            containerColor = colors.cardBackground,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
                IosHairlineDivider(startIndent = 16.dp)

                SearchActionRow(
                    icon = Icons.Rounded.PlayArrow,
                    tint = colors.accent,
                    label = if (node.isDir) "进入目录" else "打开",
                    onClick = {
                        actionTarget = null
                        openNode(node)
                    },
                )
                SearchActionRow(
                    icon = Icons.Rounded.FolderOpen,
                    tint = colors.teal,
                    label = "定位所在目录",
                    onClick = {
                        actionTarget = null
                        onNavigateToFolder(node.parent)
                    },
                )
                if (!node.isDir && !isOffline) {
                    SearchActionRow(
                        icon = Icons.Rounded.Download,
                        tint = colors.accent,
                        label = "下载到本地离线",
                        onClick = {
                            actionTarget = null
                            val cryptCtx = container.appState.cryptContext(server, node.fullPath)
                            if (cryptCtx != null) {
                                container.offlineManager.enqueueCryptDirect(cryptCtx, node.fullPath, obj)
                            } else {
                                val pwd = container.appState.folderPassword(server.id, node.parent)
                                container.offlineManager.enqueue(server, node.fullPath, obj, folderPassword = pwd)
                            }
                            scope.launch {
                                snackbarHostState.showSnackbar("已加入离线下载：${node.name}")
                            }
                        },
                    )
                }
                SearchActionRow(
                    icon = if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    tint = colors.warning,
                    label = if (isFav) "取消收藏" else "加入收藏",
                    onClick = {
                        actionTarget = null
                        scope.launch {
                            val nowFav = container.appState.toggleFavorite(server, node.fullPath, obj)
                            snackbarHostState.showSnackbar(if (nowFav) "已收藏" else "已取消收藏")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun GlobalSearchInputBar(
    query: String,
    onQueryChange: (String) -> Unit,
    isSearching: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.cardBackground)
            .border(0.5.dp, colors.separator, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.secondaryLabel,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.label),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (query.isEmpty()) {
                    Text(
                        text = "搜索全站文件与加密索引...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.tertiaryLabel,
                    )
                }
                inner()
            },
        )
        if (isSearching) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = colors.accent,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "清除",
                tint = colors.secondaryLabel,
                modifier = Modifier
                    .size(18.dp)
                    .clickable { onQueryChange("") },
            )
        }
    }
}

@Composable
private fun SearchResultCountBanner(
    totalResults: Int,
    vaultCount: Int,
) {
    val colors = LocalOpenListColors.current
    val summary = if (vaultCount > 0) {
        "共 $totalResults 条结果（含 $vaultCount 条加密索引）"
    } else {
        "共 $totalResults 条结果"
    }
    Text(
        text = summary,
        style = MaterialTheme.typography.labelSmall,
        color = colors.secondaryLabel,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResultCard(
    node: SearchResultNode,
    isFavorite: Boolean,
    isOffline: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val obj = remember(node) { node.toObject() }

    GlassCard(
        cornerRadius = 14.dp,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileFormatIconBadge(obj = obj, size = 40.dp)

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = node.name,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.label,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (node.isFromVaultIndex) {
                        Surface(
                            shape = CircleShape,
                            color = colors.success.copy(alpha = 0.16f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = colors.success,
                                    modifier = Modifier.size(10.dp),
                                )
                                Text(
                                    text = "加密索引",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = colors.success,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = node.parent,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!node.isDir && node.size > 0L) {
                    Text(
                        text = Formatters.formatBytes(node.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tertiaryLabel,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isFavorite) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = "已收藏",
                        tint = colors.warning,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (isOffline) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDone,
                        contentDescription = "已离线",
                        tint = colors.success,
                        modifier = Modifier.size(16.dp),
                    )
                }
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

@Composable
private fun SearchLoadMoreFooter(
    isLoadingMore: Boolean,
    shownCount: Int,
    totalCount: Long,
    onLoadMore: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (isLoadingMore) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = colors.accent,
            )
        } else {
            TextButton(onClick = onLoadMore) {
                Text(
                    text = "加载更多（已显示 $shownCount/$totalCount）",
                    color = colors.accent,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun SearchActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    label: String,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.label,
        )
    }
}
