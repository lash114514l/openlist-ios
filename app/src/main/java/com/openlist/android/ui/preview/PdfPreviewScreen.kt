package com.openlist.android.ui.preview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.FloatingGlassCapsule
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Strictly serialized [PdfRenderer] wrapper with byte-bounded LRU bitmap caches.
 * Android's [PdfRenderer] throws `IllegalStateException: Current page not closed` if two
 * coroutines open pages concurrently; every [PdfRenderer] call and close is guarded by [mutex].
 */
private class PdfRenderEngine(
    private val fileDescriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    val pageCount: Int = renderer.pageCount
    private val mutex = Mutex()
    private val closed = AtomicBoolean(false)

    // Byte-bounded (in KiB) LRU caches so large high-DPI PDFs never trigger OOM.
    private val pageCache = object : LruCache<String, Bitmap>(MAX_PAGE_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    private val thumbCache = object : LruCache<Int, Bitmap>(MAX_THUMB_CACHE_KB) {
        override fun sizeOf(key: Int, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        if (closed.get() || pageIndex !in 0 until pageCount) return null
        val clampedWidth = targetWidthPx.coerceIn(400, 2200)
        val cacheKey = "$pageIndex@$clampedWidth"
        pageCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        return withContext(Dispatchers.IO) {
            mutex.withLock {
                if (closed.get()) return@withLock null
                pageCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@withLock it }
                renderLocked(pageIndex, clampedWidth)?.also { bmp ->
                    pageCache.put(cacheKey, bmp)
                }
            }
        }
    }

    suspend fun renderThumbnail(pageIndex: Int, targetWidthPx: Int = 140): Bitmap? {
        if (closed.get() || pageIndex !in 0 until pageCount) return null
        thumbCache.get(pageIndex)?.takeIf { !it.isRecycled }?.let { return it }

        return withContext(Dispatchers.IO) {
            mutex.withLock {
                if (closed.get()) return@withLock null
                thumbCache.get(pageIndex)?.takeIf { !it.isRecycled }?.let { return@withLock it }
                renderLocked(pageIndex, targetWidthPx.coerceIn(96, 200))?.also { bmp ->
                    thumbCache.put(pageIndex, bmp)
                }
            }
        }
    }

    private fun renderLocked(pageIndex: Int, widthPx: Int): Bitmap? {
        return try {
            renderer.openPage(pageIndex).use { page ->
                val aspect = if (page.width > 0) page.height.toFloat() / page.width.toFloat() else 1.414f
                val heightPx = (widthPx * aspect).toInt().coerceIn(64, 3840)
                val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                // Always paint white paper background so transparent PDFs remain readable in Dark Mode.
                canvas.drawColor(AndroidColor.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        } catch (ex: OutOfMemoryError) {
            AppLogger.w("PDF", "OOM rendering page $pageIndex; trimming cache")
            pageCache.trimToSize(MAX_PAGE_CACHE_KB / 3)
            null
        } catch (ex: Exception) {
            AppLogger.w("PDF", "Render page $pageIndex failed: ${ex.message}")
            null
        }
    }

    suspend fun closeSafely() {
        if (!closed.compareAndSet(false, true)) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                pageCache.evictAll()
                thumbCache.evictAll()
                runCatching { renderer.close() }
                runCatching { fileDescriptor.close() }
            }
        }
    }

    companion object {
        private const val MAX_PAGE_CACHE_KB: Int = 36 * 1024 // 36 MiB
        private const val MAX_THUMB_CACHE_KB: Int = 8 * 1024 // 8 MiB
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PdfPreviewScreen(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    localFile: File?,
    directUrlOverride: String?,
    cryptContext: CryptDirectContext?,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val targetPageWidthPx = remember(layoutInfo.widthDp, density.density) {
        AdaptiveLayoutMath.pdfTargetWidthPx(layoutInfo.widthDp.value.toInt(), density.density)
    }

    var resolvedPdfFile by remember(localFile, path, directUrlOverride) {
        mutableStateOf<File?>(localFile?.takeIf { it.exists() && it.isFile })
    }
    var isLoading by remember { mutableStateOf(resolvedPdfFile == null) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(obj.size) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var activeDownloadJob by remember { mutableStateOf<Job?>(null) }

    var renderEngine by remember { mutableStateOf<PdfRenderEngine?>(null) }
    var isSinglePageMode by remember { mutableStateOf(false) }
    var showThumbnailStrip by remember(layoutInfo.isExpanded) { mutableStateOf(layoutInfo.isExpanded) }
    var showChrome by remember { mutableStateOf(true) }
    var currentPage by remember { mutableIntStateOf(0) }

    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeOfflineTasks by container.offlineManager.activeTasks.collectAsState()
    val isOfflineDownloaded = remember(offlineRecords, server.id, path) {
        directUrlOverride == null && container.offlineManager.isDownloaded(server.id, path)
    }
    val isOfflineDownloading = remember(activeOfflineTasks, server.id, path) {
        directUrlOverride == null && container.offlineManager.isDownloading(server.id, path)
    }

    // Cancel active download cleanly on system Back or view disposal
    BackHandler {
        activeDownloadJob?.cancel()
        onDismiss()
    }

    DisposableEffect(Unit) {
        onDispose {
            activeDownloadJob?.cancel()
        }
    }

    // Download or decrypt PDF into preview cache
    LaunchedEffect(localFile, server.id, path, directUrlOverride, reloadNonce) {
        if (localFile != null && localFile.exists() && localFile.isFile) {
            resolvedPdfFile = localFile
            isLoading = false
            errorMessage = null
            return@LaunchedEffect
        }

        val cacheKey = previewCacheKey(server, path, obj, directUrlOverride)
        val cached = withContext(Dispatchers.IO) {
            container.previewFileCache.existingFile(cacheKey, "pdf")
        }
        if (cached != null) {
            resolvedPdfFile = cached
            isLoading = false
            errorMessage = null
            return@LaunchedEffect
        }

        isLoading = true
        errorMessage = null
        downloadedBytes = 0L
        totalBytes = obj.size

        val job = scope.launch {
            try {
                val downloadedFile = if (directUrlOverride == null && cryptContext != null) {
                    val session = container.cryptProxyServer.createDirectSession(
                        context = cryptContext,
                        virtualOrRemotePath = path,
                        fileName = obj.name,
                        allowTailPrefetch = false,
                    ) ?: throw IllegalStateException("无法初始化加密直连会话")
                    val target = container.previewFileCache.targetFile(cacheKey, "pdf")
                    try {
                        session.downloadDecryptedToFile(target) { written, total ->
                            downloadedBytes = written
                            if (total > 0L) totalBytes = total
                        }
                        target
                    } finally {
                        session.invalidate()
                    }
                } else {
                    val remote = resolveRemoteFileTarget(container, server, path, obj, directUrlOverride)
                    if (remote.size > 0L) totalBytes = remote.size
                    container.previewFileCache.downloadToCache(
                        key = cacheKey,
                        extension = "pdf",
                        url = remote.url,
                        headers = remote.headers,
                        onProgress = { written, total ->
                            downloadedBytes = written
                            if (total > 0L) totalBytes = total
                        },
                    )
                }
                resolvedPdfFile = downloadedFile
                isLoading = false
            } catch (_: CancellationException) {
                isLoading = false
                if (resolvedPdfFile == null) {
                    errorMessage = "已取消下载"
                }
            } catch (ex: Exception) {
                AppLogger.e("PDF", "Failed preparing PDF ${obj.name}: ${ex.message}")
                isLoading = false
                errorMessage = ex.message ?: "PDF 加载失败"
            }
        }
        activeDownloadJob = job
        job.join()
        activeDownloadJob = null
    }

    // Open PdfRenderer off main thread when file is ready
    LaunchedEffect(resolvedPdfFile) {
        val file = resolvedPdfFile
        if (file == null) {
            renderEngine = null
            return@LaunchedEffect
        }
        val opened = withContext(Dispatchers.IO) {
            var pfd: ParcelFileDescriptor? = null
            runCatching {
                pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(pfd!!)
                PdfRenderEngine(pfd!!, renderer)
            }.onFailure {
                runCatching { pfd?.close() }
            }
        }
        opened.onSuccess { engine ->
            if (engine.pageCount <= 0) {
                engine.closeSafely()
                renderEngine = null
                errorMessage = "该 PDF 文件不包含有效页面"
            } else {
                renderEngine = engine
                currentPage = 0
                errorMessage = null
            }
        }.onFailure { ex ->
            renderEngine = null
            AppLogger.e("PDF", "PdfRenderer open failed for ${obj.name}: ${ex.message}")
            errorMessage = "PDF 解析失败（可能已损坏或受密码保护）：${ex.message ?: "未知错误"}"
        }
    }

    DisposableEffect(renderEngine) {
        val currentEngine = renderEngine
        onDispose {
            if (currentEngine != null) {
                container.appScope.launch(Dispatchers.IO) {
                    currentEngine.closeSafely()
                }
            }
        }
    }

    val engine = renderEngine
    val totalPages = engine?.pageCount ?: 0

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        // Main PDF content canvas
        Box(modifier = Modifier.fillMaxSize()) {
            when {
                isLoading -> {
                    val progressFraction = if (totalBytes > 0L) {
                        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        null
                    }
                    val detailText = when {
                        totalBytes > 0L && downloadedBytes > 0L ->
                            "${Formatters.formatBytes(downloadedBytes)} / ${Formatters.formatBytes(totalBytes)}"
                        downloadedBytes > 0L -> Formatters.formatBytes(downloadedBytes)
                        else -> if (cryptContext != null) "正在解密并缓存 PDF…" else "正在下载 PDF…"
                    }
                    PreviewLoadingView(
                        message = if (cryptContext != null) "正在本地解密 PDF" else "正在准备 PDF 文档",
                        progress = progressFraction,
                        detail = detailText,
                        onCancel = {
                            activeDownloadJob?.cancel()
                            onDismiss()
                        },
                    )
                }

                errorMessage != null -> {
                    PreviewErrorView(
                        title = "PDF 加载失败",
                        message = errorMessage ?: "未知错误",
                        onRetry = {
                            errorMessage = null
                            renderEngine = null
                            resolvedPdfFile = null
                            reloadNonce += 1
                        },
                        secondaryActionLabel = if (resolvedPdfFile != null) "用外部应用打开" else null,
                        onSecondaryAction = if (resolvedPdfFile != null) {
                            {
                                resolvedPdfFile?.let { openLocalFileExternally(context, container, it, obj.name) }
                            }
                        } else {
                            null
                        },
                    )
                }

                engine != null && totalPages > 0 -> {
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage.coerceIn(0, totalPages - 1))
                    val pagerState = rememberPagerState(
                        initialPage = currentPage.coerceIn(0, totalPages - 1),
                        pageCount = { totalPages },
                    )
                    val thumbListState = rememberLazyListState()

                    if (!isSinglePageMode) {
                        val visiblePage by remember {
                            derivedStateOf { listState.firstVisibleItemIndex.coerceIn(0, totalPages - 1) }
                        }
                        LaunchedEffect(visiblePage) {
                            currentPage = visiblePage
                        }
                    } else {
                        LaunchedEffect(pagerState.currentPage) {
                            currentPage = pagerState.currentPage.coerceIn(0, totalPages - 1)
                        }
                    }

                    // Keep scroll position synchronized when toggling single-page vs continuous mode
                    LaunchedEffect(isSinglePageMode) {
                        val target = currentPage.coerceIn(0, totalPages - 1)
                        if (isSinglePageMode) {
                            pagerState.scrollToPage(target)
                        } else {
                            listState.scrollToItem(target)
                        }
                    }

                    LaunchedEffect(currentPage, showThumbnailStrip) {
                        if (showThumbnailStrip && currentPage in 0 until totalPages) {
                            thumbListState.animateScrollToItem(currentPage)
                        }
                    }

                    val pdfMaxPageWidth = if (layoutInfo.isTabletOrWide) 880.dp else Dp.Unspecified
                    val pdfHorizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 12.dp
                    val topClearance = if (showChrome) 86.dp else 16.dp
                    val bottomClearance = when {
                        showChrome && showThumbnailStrip -> 212.dp
                        showChrome && totalPages > 1 -> 124.dp
                        showChrome -> 78.dp
                        else -> 20.dp
                    }

                    if (isSinglePageMode) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .windowInsetsPadding(WindowInsets.navigationBars),
                            beyondViewportPageCount = 1,
                        ) { pageIndex ->
                            PdfZoomablePageView(
                                engine = engine,
                                pageIndex = pageIndex,
                                targetWidthPx = targetPageWidthPx,
                                maxPageWidth = pdfMaxPageWidth,
                                onSingleTap = { showChrome = !showChrome },
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .windowInsetsPadding(WindowInsets.navigationBars),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            contentPadding = PaddingValues(
                                start = pdfHorizontalPad,
                                end = pdfHorizontalPad,
                                top = topClearance,
                                bottom = bottomClearance,
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(
                                count = totalPages,
                                key = { it },
                            ) { pageIndex ->
                                PdfContinuousPageItem(
                                    engine = engine,
                                    pageIndex = pageIndex,
                                    targetWidthPx = targetPageWidthPx,
                                    maxPageWidth = pdfMaxPageWidth,
                                    onTap = { showChrome = !showChrome },
                                )
                            }
                        }
                    }

                    // Bottom Liquid Glass floating scrubber + thumbnail pill
                    AnimatedVisibility(
                        visible = showChrome,
                        enter = slideInVertically { it / 2 } + fadeIn(),
                        exit = slideOutVertically { it / 2 } + fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // Expandable Liquid Glass thumbnail strip
                            AnimatedVisibility(
                                visible = showThumbnailStrip,
                                enter = slideInVertically { it / 2 } + fadeIn(),
                                exit = slideOutVertically { it / 2 } + fadeOut(),
                            ) {
                                GlassCard(
                                    modifier = Modifier
                                        .widthIn(max = 760.dp)
                                        .fillMaxWidth(),
                                    cornerRadius = 20.dp,
                                ) {
                                    LazyRow(
                                        state = thumbListState,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        items(count = totalPages, key = { "thumb_$it" }) { idx ->
                                            PdfThumbnailCell(
                                                engine = engine,
                                                pageIndex = idx,
                                                selected = idx == currentPage,
                                                onClick = {
                                                    currentPage = idx
                                                    scope.launch {
                                                        if (isSinglePageMode) {
                                                            pagerState.animateScrollToPage(idx)
                                                        } else {
                                                            listState.animateScrollToItem(idx)
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            // Floating Liquid Glass page scrubber pill
                            if (totalPages > 1) {
                                FloatingGlassCapsule(
                                    modifier = Modifier
                                        .widthIn(max = 520.dp)
                                        .fillMaxWidth(),
                                ) {
                                    Text(
                                        text = "${currentPage + 1} / $totalPages",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = colors.label,
                                        modifier = Modifier
                                            .clickable { showThumbnailStrip = !showThumbnailStrip }
                                            .padding(horizontal = 4.dp),
                                    )

                                    Slider(
                                        value = currentPage.toFloat(),
                                        onValueChange = { raw ->
                                            val target = raw.toInt().coerceIn(0, totalPages - 1)
                                            if (target != currentPage) {
                                                currentPage = target
                                                scope.launch {
                                                    if (isSinglePageMode) {
                                                        pagerState.scrollToPage(target)
                                                    } else {
                                                        listState.scrollToItem(target)
                                                    }
                                                }
                                            }
                                        },
                                        valueRange = 0f..(totalPages - 1).toFloat().coerceAtLeast(1f),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(28.dp),
                                        colors = SliderDefaults.colors(
                                            thumbColor = colors.accent,
                                            activeTrackColor = colors.accent,
                                            inactiveTrackColor = colors.separator,
                                        ),
                                    )

                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (showThumbnailStrip) {
                                                    colors.accent.copy(alpha = if (colors.isDark) 0.28f else 0.16f)
                                                } else {
                                                    Color.Transparent
                                                },
                                            )
                                            .clickable { showThumbnailStrip = !showThumbnailStrip },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ViewModule,
                                            contentDescription = "页面缩略图",
                                            tint = if (showThumbnailStrip) colors.accent else colors.secondaryLabel,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            } else {
                                FloatingGlassCapsule(
                                    modifier = Modifier.clickable { showThumbnailStrip = !showThumbnailStrip },
                                ) {
                                    Text(
                                        text = "1 / 1",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = colors.label,
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.accent)
                    }
                }
            }
        }

        // Floating Liquid Glass top pill bar
        AnimatedVisibility(
            visible = showChrome || isLoading || errorMessage != null,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            val rimBrush = Brush.linearGradient(
                colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 960.dp)
                        .fillMaxWidth()
                        .shadow(
                            elevation = if (colors.isDark) 12.dp else 6.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.36f else 0.10f),
                            spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.36f else 0.10f),
                        )
                        .clip(CircleShape)
                        .background(colors.glassCapsuleSurface)
                        .border(width = 0.75.dp, brush = rimBrush, shape = CircleShape)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.glassSurface)
                            .border(width = 0.5.dp, brush = rimBrush, shape = CircleShape)
                            .clickable {
                                activeDownloadJob?.cancel()
                                onDismiss()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = colors.label,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (cryptContext != null) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "加密盘内容",
                                    tint = colors.success,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                            Text(
                                text = obj.name,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val sub = when {
                            totalPages > 0 -> "共 $totalPages 页 · ${Formatters.formatBytes(resolvedPdfFile?.length() ?: obj.size)}"
                            obj.size > 0L -> Formatters.formatBytes(obj.size)
                            else -> "PDF 文档"
                        }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = colors.secondaryLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (totalPages > 0) {
                        IconButton(
                            onClick = { isSinglePageMode = !isSinglePageMode },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = if (isSinglePageMode) Icons.Rounded.ViewAgenda else Icons.Rounded.ViewCarousel,
                                contentDescription = if (isSinglePageMode) "连续垂直滚动" else "单页翻页模式",
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    if (directUrlOverride == null) {
                        IconButton(
                            onClick = {
                                if (!isOfflineDownloaded && !isOfflineDownloading) {
                                    container.offlineManager.enqueue(server, path, obj)
                                    Toast.makeText(context, "已加入离线下载队列", Toast.LENGTH_SHORT).show()
                                } else if (isOfflineDownloaded) {
                                    Toast.makeText(context, "该文件已保存在离线存储", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = if (isOfflineDownloaded) Icons.Rounded.CloudDone else Icons.Rounded.CloudDownload,
                                contentDescription = "离线下载",
                                tint = if (isOfflineDownloaded) colors.success else colors.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    if (resolvedPdfFile != null) {
                        IconButton(
                            onClick = {
                                resolvedPdfFile?.let { openLocalFileExternally(context, container, it, obj.name) }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.OpenInNew,
                                contentDescription = "用外部应用打开",
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                resolvedPdfFile?.let { shareLocalFile(context, container, it, obj.name) }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "分享",
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                if (isLoading && totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .widthIn(max = 920.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(CircleShape),
                        color = colors.accent,
                        trackColor = colors.elevatedSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfContinuousPageItem(
    engine: PdfRenderEngine,
    pageIndex: Int,
    targetWidthPx: Int,
    maxPageWidth: Dp = Dp.Unspecified,
    onTap: () -> Unit = {},
) {
    val colors = LocalOpenListColors.current
    var bitmap by remember(engine, pageIndex, targetWidthPx) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(engine, pageIndex, targetWidthPx) {
        bitmap = engine.renderPage(pageIndex, targetWidthPx)
    }

    val bmp = bitmap
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        val pageModifier = if (maxPageWidth != Dp.Unspecified) {
            Modifier
                .widthIn(max = maxPageWidth)
                .fillMaxWidth()
        } else {
            Modifier.fillMaxWidth()
        }
        Box(
            modifier = pageModifier
                .shadow(elevation = 4.dp, shape = RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null && !bmp.isRecycled) {
                val ratio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.4f, 2.5f)
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "第 ${pageIndex + 1} 页",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.707f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfZoomablePageView(
    engine: PdfRenderEngine,
    pageIndex: Int,
    targetWidthPx: Int,
    maxPageWidth: Dp = Dp.Unspecified,
    onSingleTap: () -> Unit = {},
) {
    val colors = LocalOpenListColors.current
    var bitmap by remember(engine, pageIndex, targetWidthPx) { mutableStateOf<Bitmap?>(null) }
    var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
    var offset by remember(pageIndex) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(engine, pageIndex, targetWidthPx) {
        bitmap = engine.renderPage(pageIndex, targetWidthPx)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
            .pointerInput(pageIndex) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = {
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.2f
                        }
                    },
                )
            }
            // Supports 2-finger pinch-to-zoom starting at 1.0x while preserving 1-finger swipe for HorizontalPager
            .pointerInput(pageIndex) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2 || scale > 1.01f) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                            val zooming = abs(zoomChange - 1f) > 0.005f
                            if (pressedCount >= 2 || zooming || nextScale > 1.01f) {
                                scale = nextScale
                                offset = if (nextScale > 1.01f) {
                                    Offset(
                                        x = (offset.x + panChange.x).coerceIn(-1200f, 1200f),
                                        y = (offset.y + panChange.y).coerceIn(-1600f, 1600f),
                                    )
                                } else {
                                    Offset.Zero
                                }
                                event.changes.forEach { change ->
                                    if (change.position != change.previousPosition) {
                                        change.consume()
                                    }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            val imageSizeModifier = if (maxPageWidth != Dp.Unspecified) {
                Modifier
                    .widthIn(max = maxPageWidth)
                    .fillMaxSize()
            } else {
                Modifier.fillMaxSize()
            }
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "第 ${pageIndex + 1} 页",
                contentScale = ContentScale.Fit,
                modifier = imageSizeModifier
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
        } else {
            CircularProgressIndicator(color = colors.accent)
        }
    }
}

@Composable
private fun PdfThumbnailCell(
    engine: PdfRenderEngine,
    pageIndex: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    var thumb by remember(engine, pageIndex) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(engine, pageIndex) {
        thumb = engine.renderThumbnail(pageIndex, targetWidthPx = 140)
    }

    Column(
        modifier = Modifier
            .width(58.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .width(54.dp)
                .height(74.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
                .border(
                    width = if (selected) 2.dp else 0.75.dp,
                    color = if (selected) colors.accent else colors.separator,
                    shape = RoundedCornerShape(8.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = thumb
            if (bmp != null && !bmp.isRecycled) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "缩略图 ${pageIndex + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                CircularProgressIndicator(
                    color = colors.accent,
                    strokeWidth = 1.5.dp,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Text(
            text = "${pageIndex + 1}",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            ),
            color = if (selected) colors.accent else colors.secondaryLabel,
        )
    }
}
