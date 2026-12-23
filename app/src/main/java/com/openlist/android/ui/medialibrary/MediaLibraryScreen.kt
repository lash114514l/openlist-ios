package com.openlist.android.ui.medialibrary

import android.graphics.BitmapFactory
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.MediaEpisodeInfo
import com.openlist.android.core.model.MediaLibraryItem
import com.openlist.android.core.model.MediaLibraryStatus
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private const val MEDIA_PAGE_SIZE = 40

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
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // 0 = 视频 ("video"), 1 = 图片 ("image")
    var selectedTab by remember { mutableIntStateOf(0) }
    val mediaType = if (selectedTab == 0) "video" else "image"

    var keyword by remember { mutableStateOf("") }
    var mediaStatus by remember(server.id) { mutableStateOf<MediaLibraryStatus?>(null) }

    var items by remember(server.id) { mutableStateOf<List<MediaLibraryItem>>(emptyList()) }
    var totalCount by remember(server.id) { mutableLongStateOf(0L) }
    var currentPage by remember(server.id) { mutableIntStateOf(1) }
    var isLoading by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    var selectedItem by remember { mutableStateOf<MediaLibraryItem?>(null) }

    // Fetch media status once per server
    LaunchedEffect(server.id) {
        runCatching {
            container.appState.api(server).getMediaStatus()
        }.onSuccess { status ->
            mediaStatus = status
        }
    }

    // Load page 1 whenever mediaType or debounced keyword changes
    LaunchedEffect(server.id, mediaType, keyword, reloadNonce) {
        if (keyword.isNotEmpty()) {
            delay(300L)
        }
        isLoading = true
        errorMessage = null
        currentPage = 1
        try {
            val api = container.appState.api(server)
            val resp = api.listMedia(
                mediaType = mediaType,
                page = 1,
                pageSize = MEDIA_PAGE_SIZE,
                keyword = keyword.trim(),
            )
            items = resp.safeContent
            totalCount = resp.total
        } catch (e: Exception) {
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "无法加载媒体库"
            items = emptyList()
            totalCount = 0L
        } finally {
            isLoading = false
        }
    }

    val hasMore = items.size < totalCount && !isLoading

    fun loadNextPage() {
        if (isLoadingMore || !hasMore) return
        val nextPage = currentPage + 1
        scope.launch {
            isLoadingMore = true
            try {
                val api = container.appState.api(server)
                val resp = api.listMedia(
                    mediaType = mediaType,
                    page = nextPage,
                    pageSize = MEDIA_PAGE_SIZE,
                    keyword = keyword.trim(),
                )
                val existingIds = items.map { it.id }.toHashSet()
                val appended = resp.safeContent.filter { existingIds.add(it.id) }
                items = items + appended
                totalCount = resp.total
                currentPage = nextPage
            } catch (e: Exception) {
                snackbarHostState.showSnackbar("加载更多失败：${e.message ?: "未知错误"}")
            } finally {
                isLoadingMore = false
            }
        }
    }

    fun playMediaItem(item: MediaLibraryItem, episodeIndex: Int = 0, episodeLabel: String? = null) {
        scope.launch {
            try {
                val api = container.appState.api(server)
                val streamResp = api.getMediaStreamUrl(id = item.id, episode = episodeIndex)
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
                    onOpenVideo(targetPath, obj, resolvedUrl)
                }
            } catch (e: Exception) {
                snackbarHostState.showSnackbar("获取媒体播放地址失败：${e.message ?: "未知错误"}")
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colors.cardBackground.copy(alpha = 0.88f),
                        titleContentColor = colors.label,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = colors.accent,
                            )
                        }
                    },
                    title = {
                        Text(
                            text = "媒体库",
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IosSegmentedControl(
                            items = listOf("视频", "图片"),
                            selectedIndex = selectedTab,
                            onSelect = {
                                selectedTab = it
                                selectedItem = null
                            },
                            modifier = Modifier.widthIn(max = 260.dp),
                        )
                        MediaLibrarySearchBar(
                            keyword = keyword,
                            onKeywordChange = { keyword = it },
                            selectedTab = selectedTab,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    IosSegmentedControl(
                        items = listOf("视频", "图片"),
                        selectedIndex = selectedTab,
                        onSelect = {
                            selectedTab = it
                            selectedItem = null
                        },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )

                    MediaLibrarySearchBar(
                        keyword = keyword,
                        onKeywordChange = { keyword = it },
                        selectedTab = selectedTab,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }

                val showDockedInspector = layoutInfo.useTwoPaneDetailLayout && selectedItem != null

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        when {
                            isLoading && items.isEmpty() -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(color = colors.accent)
                                }
                            }
                            errorMessage != null && items.isEmpty() -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = errorMessage.orEmpty(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.secondaryLabel,
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        TextButton(onClick = { reloadNonce++ }) {
                                            Text("重试", color = colors.accent)
                                        }
                                    }
                                }
                            }
                            items.isEmpty() -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "媒体库暂无内容",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.secondaryLabel,
                                    )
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
                                            top = 8.dp,
                                            bottom = 32.dp,
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(if (layoutInfo.isTabletOrWide) 14.dp else 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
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
                                                isSelected = layoutInfo.useTwoPaneDetailLayout && selectedItem?.id == item.id,
                                                onClick = { selectedItem = item },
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

                    if (showDockedInspector) {
                        val activeItem = selectedItem!!
                        Row(
                            modifier = Modifier
                                .width(360.dp)
                                .fillMaxHeight()
                                .background(colors.cardBackground.copy(alpha = 0.88f))
                                .background(colors.glassSurface),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .width(0.5.dp)
                                    .background(colors.separator),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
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
                                    IconButton(onClick = { selectedItem = null }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "关闭详情",
                                            tint = colors.secondaryLabel,
                                        )
                                    }
                                }
                                IosHairlineDivider(startIndent = 0.dp)
                                MediaItemDetailContent(
                                    container = container,
                                    server = server,
                                    item = activeItem,
                                    status = mediaStatus,
                                    onPlay = { epIdx, epLabel -> playMediaItem(activeItem, epIdx, epLabel) },
                                    onShowMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (!layoutInfo.useTwoPaneDetailLayout) {
        selectedItem?.let { item ->
            MediaItemDetailSheet(
                container = container,
                server = server,
                item = item,
                status = mediaStatus,
                onDismiss = { selectedItem = null },
                onPlay = { epIdx, epLabel -> playMediaItem(item, epIdx, epLabel) },
                onShowMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
            )
        }
    }
}

@Composable
private fun MediaLibrarySearchBar(
    keyword: String,
    onKeywordChange: (String) -> Unit,
    selectedTab: Int,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.cardBackground)
            .border(0.5.dp, colors.separator, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.secondaryLabel,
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
                        text = if (selectedTab == 0) "搜索影片或剧集..." else "搜索媒体库图片...",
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.cardBackground)
                .border(
                    width = if (isSelected) 2.dp else 0.5.dp,
                    color = if (isSelected) colors.accent else colors.separator,
                    shape = RoundedCornerShape(12.dp),
                ),
        ) {
            AuthenticatedPosterImage(
                container = container,
                server = server,
                item = item,
                status = status,
                modifier = Modifier.fillMaxSize(),
            )

            if (item.rating > 0.0) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.68f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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
            }
        }

        Text(
            text = item.displayTitle,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 15.sp,
            ),
            color = colors.label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (item.displayYear.isNotEmpty()) {
            Text(
                text = item.displayYear,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = colors.secondaryLabel,
                maxLines = 1,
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
        val bytes = runCatching {
            container.appState.api(server).downloadData(coverUrl, maxBytes = 10L * 1024L * 1024L)
        }.getOrNull()
        if (bytes != null && bytes.isNotEmpty()) {
            container.diskImageCache.put(cacheKey, bytes)
            posterBitmap = decodePosterBytes(bytes)
        }
    }

    Box(
        modifier = modifier.background(colors.elevatedSurface),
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
    onDismiss: () -> Unit,
    onPlay: (episodeIndex: Int, episodeLabel: String?) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val colors = LocalOpenListColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.cardBackground,
    ) {
        MediaItemDetailContent(
            container = container,
            server = server,
            item = item,
            status = status,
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
    onPlay: (episodeIndex: Int, episodeLabel: String?) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val scope = rememberCoroutineScope()
    val episodes = remember(item) { item.parsedEpisodes() }
    val scrollState = rememberScrollState()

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
        runCatching {
            container.appState.api(server).getMediaProgress(item.id, currentEpIndex)
        }.onSuccess { fav ->
            isServerFavorite = fav
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .padding(bottom = 14.dp),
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
                    .clip(RoundedCornerShape(12.dp)),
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
                                Surface(
                                    shape = CircleShape,
                                    color = colors.accent.copy(alpha = 0.12f),
                                ) {
                                    Text(
                                        text = tag,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accent,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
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
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (item.mediaType.equals("image", ignoreCase = true)) "查看图片" else "立即播放",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = colors.elevatedSurface,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(enabled = !togglingFavorite) {
                                val targetFav = !isServerFavorite
                                togglingFavorite = true
                                scope.launch {
                                    runCatching {
                                        container.appState.api(server).setMediaFavorite(
                                            itemId = item.id,
                                            episodeIndex = currentEpIndex,
                                            favorite = targetFav,
                                        )
                                    }.onSuccess {
                                        isServerFavorite = targetFav
                                        onShowMessage(if (targetFav) "已添加到服务端收藏" else "已取消服务端收藏")
                                    }.onFailure { err ->
                                        onShowMessage("收藏操作失败：${err.message ?: "未知错误"}")
                                    }
                                    togglingFavorite = false
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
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
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) colors.accent else colors.elevatedSurface,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    selectedEpisode = ep
                                    val epLabel = ep.title.ifBlank { ep.fileName.ifBlank { label } }
                                    onPlay(ep.index, epLabel)
                                },
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (isSelected) Color.White else colors.label,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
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
