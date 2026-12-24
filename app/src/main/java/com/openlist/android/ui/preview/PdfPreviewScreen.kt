package com.openlist.android.ui.preview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassFloatingBar
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
    var ephemeralCryptFile by remember { mutableStateOf<File?>(null) }
    val ephemeralExportFiles = remember { mutableListOf<File>() }

    var renderEngine by remember { mutableStateOf<PdfRenderEngine?>(null) }
    var isSinglePageMode by remember { mutableStateOf(false) }
    var showThumbnailStrip by remember(layoutInfo.isExpanded) { mutableStateOf(layoutInfo.isExpanded) }
    var showChrome by remember { mutableStateOf(true) }
    var currentPage by remember { mutableIntStateOf(0) }
    var pageZoomStep by remember { mutableFloatStateOf(1f) }
    var showJumpDialog by remember { mutableStateOf(false) }
    var jumpPageInput by remember { mutableStateOf("") }

    var topChromeHeightPx by remember { mutableIntStateOf(0) }
    var bottomChromeHeightPx by remember { mutableIntStateOf(0) }

    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeOfflineTasks by container.offlineManager.activeTasks.collectAsState()
    val isOfflineDownloaded = remember(offlineRecords, server.id, path) {
        directUrlOverride == null && container.offlineManager.isDownloaded(server.id, path)
    }
    val isOfflineDownloading = remember(activeOfflineTasks, server.id, path) {
        directUrlOverride == null && container.offlineManager.isDownloading(server.id, path)
    }

    fun isInsideCryptTemp(file: File): Boolean = runCatching {
        val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
        val filePath = file.canonicalFile.path
        filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }.getOrDefault(false)

    fun launchExternalPdfAction(file: File, openExternally: Boolean) {
        if (cryptContext != null || isInsideCryptTemp(file)) {
            scope.launch {
                try {
                    val exportFile = withContext(Dispatchers.IO) {
                        container.previewFileCache.createShareExportFile(obj.name).also { dst ->
                            file.copyTo(dst, overwrite = true)
                        }
                    }
                    ephemeralExportFiles.add(exportFile)
                    if (openExternally) {
                        openLocalFileExternally(context, container, exportFile, obj.name)
                    } else {
                        shareLocalFile(context, container, exportFile, obj.name)
                    }
                } catch (ex: Exception) {
                    AppLogger.w("PDF", "Prepare external PDF export failed: ${ex.message}")
                    Toast.makeText(
                        context,
                        if (openExternally) "外部打开失败" else "准备分享文件失败",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        } else if (openExternally) {
            openLocalFileExternally(context, container, file, obj.name)
        } else {
            shareLocalFile(context, container, file, obj.name)
        }
    }

    // Cancel active download cleanly on system Back or view disposal
    BackHandler {
        activeDownloadJob?.cancel()
        onDismiss()
    }

    DisposableEffect(Unit) {
        onDispose {
            activeDownloadJob?.cancel()
            val engineToClose = renderEngine
            val cryptFileToDelete = ephemeralCryptFile
            val exportsToDelete = ephemeralExportFiles.toList()
            ephemeralCryptFile = null
            ephemeralExportFiles.clear()
            if (engineToClose != null || cryptFileToDelete != null || exportsToDelete.isNotEmpty()) {
                container.appScope.launch(Dispatchers.IO) {
                    engineToClose?.closeSafely()
                    container.previewFileCache.deleteEphemeralFile(cryptFileToDelete)
                    exportsToDelete.forEach { container.previewFileCache.deleteEphemeralFile(it) }
                }
            }
        }
    }

    // Download or decrypt PDF into preview cache (ephemeral crypt-tmp for Crypt files)
    LaunchedEffect(localFile, server.id, path, directUrlOverride, reloadNonce) {
        if (localFile != null && localFile.exists() && localFile.isFile) {
            resolvedPdfFile = localFile
            isLoading = false
            errorMessage = null
            return@LaunchedEffect
        }

        val isCryptDirect = directUrlOverride == null && cryptContext != null
        val cacheKey = previewCacheKey(server, path, obj, directUrlOverride)
        if (!isCryptDirect) {
            val cached = withContext(Dispatchers.IO) {
                container.previewFileCache.existingFile(cacheKey, "pdf")
            }
            if (cached != null) {
                resolvedPdfFile = cached
                isLoading = false
                errorMessage = null
                return@LaunchedEffect
            }
        } else {
            val previous = ephemeralCryptFile
            ephemeralCryptFile = null
            if (previous != null) {
                withContext(NonCancellable + Dispatchers.IO) {
                    container.previewFileCache.deleteEphemeralFile(previous)
                }
            }
        }

        isLoading = true
        errorMessage = null
        downloadedBytes = 0L
        totalBytes = obj.size

        val job = scope.launch {
            try {
                val downloadedFile = if (isCryptDirect) {
                    val session = container.cryptProxyServer.createDirectSession(
                        context = cryptContext!!,
                        virtualOrRemotePath = path,
                        fileName = obj.name,
                        allowTailPrefetch = false,
                    ) ?: throw IllegalStateException("无法初始化加密直连会话")
                    val target = withContext(Dispatchers.IO) {
                        container.previewFileCache.createEphemeralCryptFile(obj.name)
                    }
                    try {
                        session.downloadDecryptedToFile(target) { written, total ->
                            downloadedBytes = written
                            if (total > 0L) totalBytes = total
                        }
                        ephemeralCryptFile = target
                        target
                    } catch (ex: Throwable) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            container.previewFileCache.deleteEphemeralFile(target)
                        }
                        throw ex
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
                val safeName = if (cryptContext != null) "<crypt>" else obj.name
                AppLogger.e("PDF", "Failed preparing PDF $safeName: ${ex.message}")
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
            val safeName = if (cryptContext != null) "<crypt>" else obj.name
            AppLogger.e("PDF", "PdfRenderer open failed for $safeName: ${ex.message}")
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

    val listState = rememberLazyListState()
    val thumbListState = rememberLazyListState()
    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { totalPages.coerceAtLeast(1) },
    )

    if (totalPages > 0) {
        if (!isSinglePageMode) {
            val visiblePage by remember(totalPages) {
                derivedStateOf { listState.firstVisibleItemIndex.coerceIn(0, totalPages - 1) }
            }
            LaunchedEffect(visiblePage) {
                currentPage = visiblePage
            }
        } else {
            LaunchedEffect(pagerState.currentPage, totalPages) {
                currentPage = pagerState.currentPage.coerceIn(0, totalPages - 1)
            }
        }

        // Keep scroll position synchronized when toggling single-page vs continuous mode
        LaunchedEffect(isSinglePageMode, totalPages) {
            val target = currentPage.coerceIn(0, totalPages - 1)
            if (isSinglePageMode) {
                pagerState.scrollToPage(target)
            } else {
                listState.scrollToItem(target)
            }
        }

        LaunchedEffect(currentPage, showThumbnailStrip, totalPages) {
            if (showThumbnailStrip && currentPage in 0 until totalPages) {
                thumbListState.animateScrollToItem(currentPage)
            }
        }
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topChromeDp = with(density) { topChromeHeightPx.toDp() }
    val bottomChromeDp = with(density) { bottomChromeHeightPx.toDp() }
    val resolvedTopPadding = if (topChromeDp > 0.dp) topChromeDp + 10.dp else statusBarTop + 72.dp
    val resolvedBottomPadding = if (bottomChromeDp > 0.dp) bottomChromeDp + 14.dp else navBarBottom + 116.dp
    val effectiveRenderWidthPx = remember(targetPageWidthPx, pageZoomStep) {
        (targetPageWidthPx * pageZoomStep.coerceIn(1f, 2f)).toInt().coerceIn(400, 2200)
    }

    LiquidGlassBackdropHost(
        content = {
            AmbientGlassBackground()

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
                            topPadding = resolvedTopPadding,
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
                            topPadding = resolvedTopPadding,
                            onRetry = {
                                val oldCrypt = ephemeralCryptFile
                                ephemeralCryptFile = null
                                if (oldCrypt != null) {
                                    container.appScope.launch(Dispatchers.IO) {
                                        container.previewFileCache.deleteEphemeralFile(oldCrypt)
                                    }
                                }
                                errorMessage = null
                                renderEngine = null
                                resolvedPdfFile = null
                                reloadNonce += 1
                            },
                            secondaryActionLabel = if (resolvedPdfFile != null) "用外部应用打开" else null,
                            onSecondaryAction = if (resolvedPdfFile != null) {
                                {
                                    resolvedPdfFile?.let { launchExternalPdfAction(it, openExternally = true) }
                                }
                            } else {
                                null
                            },
                        )
                    }

                    engine != null && totalPages > 0 -> {
                        val pdfMaxPageWidth = if (layoutInfo.isTabletOrWide) 880.dp else Dp.Unspecified
                        val pdfHorizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 12.dp

                        if (isSinglePageMode) {
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier.fillMaxSize(),
                                beyondViewportPageCount = 1,
                            ) { pageIndex ->
                                PdfZoomablePageView(
                                    engine = engine,
                                    pageIndex = pageIndex,
                                    targetWidthPx = effectiveRenderWidthPx,
                                    maxPageWidth = pdfMaxPageWidth,
                                    externalZoomStep = pageZoomStep,
                                    topClearance = resolvedTopPadding,
                                    bottomClearance = resolvedBottomPadding,
                                    onSingleTap = { showChrome = !showChrome },
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                contentPadding = PaddingValues(
                                    start = pdfHorizontalPad,
                                    end = pdfHorizontalPad,
                                    top = resolvedTopPadding,
                                    bottom = resolvedBottomPadding,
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
                                        targetWidthPx = effectiveRenderWidthPx,
                                        maxPageWidth = pdfMaxPageWidth,
                                        zoomScale = pageZoomStep,
                                        onTap = { showChrome = !showChrome },
                                    )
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
        },
        overlay = {
            // Floating GPU-refracting GlassTopBar
            androidx.compose.animation.AnimatedVisibility(
                visible = showChrome || isLoading || errorMessage != null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { topChromeHeightPx = it.height },
            ) {
                val sub = buildString {
                    if (cryptContext != null) append("加密盘 · ")
                    when {
                        totalPages > 0 -> append("共 $totalPages 页 · ${Formatters.formatBytes(resolvedPdfFile?.length() ?: obj.size)}")
                        obj.size > 0L -> append(Formatters.formatBytes(obj.size))
                        else -> append("PDF 文档")
                    }
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    GlassTopBar(
                        title = obj.name,
                        subtitle = sub,
                        centerTitle = true,
                        leading = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                GlassCircle(
                                    size = 34.dp,
                                    clear = true,
                                    onClick = {
                                        activeDownloadJob?.cancel()
                                        onDismiss()
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "关闭",
                                        tint = colors.label,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                if (cryptContext != null) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = "加密盘内容",
                                        tint = colors.success,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        },
                        trailing = {
                            if (resolvedPdfFile != null) {
                                IconButton(
                                    onClick = {
                                        resolvedPdfFile?.let { launchExternalPdfAction(it, openExternally = true) }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.OpenInNew,
                                        contentDescription = "用外部应用打开",
                                        tint = colors.accent,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        resolvedPdfFile?.let { launchExternalPdfAction(it, openExternally = false) }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Share,
                                        contentDescription = "分享",
                                        tint = colors.accent,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            } else if (directUrlOverride == null) {
                                IconButton(
                                    onClick = {
                                        if (!isOfflineDownloaded && !isOfflineDownloading) {
                                            container.offlineManager.enqueue(server, path, obj)
                                            Toast.makeText(context, "已加入离线下载队列", Toast.LENGTH_SHORT).show()
                                        } else if (isOfflineDownloaded) {
                                            Toast.makeText(context, "该文件已保存在离线存储", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isOfflineDownloaded) Icons.Rounded.CloudDone else Icons.Rounded.CloudDownload,
                                        contentDescription = "离线下载",
                                        tint = if (isOfflineDownloaded) colors.success else colors.accent,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                        },
                    )

                    if (isLoading && totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp),
                            color = colors.accent,
                            trackColor = Color.Transparent,
                        )
                    }
                }
            }

            // Floating Liquid Glass bottom page-counter / zoom / jump-to-page pill & thumbnail strip
            if (engine != null && totalPages > 0) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = showChrome,
                    enter = slideInVertically { it / 2 } + fadeIn(),
                    exit = slideOutVertically { it / 2 } + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .onSizeChanged { bottomChromeHeightPx = it.height },
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Expandable GPU-refracting Liquid Glass thumbnail strip
                        androidx.compose.animation.AnimatedVisibility(
                            visible = showThumbnailStrip,
                            enter = slideInVertically { it / 2 } + fadeIn(),
                            exit = slideOutVertically { it / 2 } + fadeOut(),
                        ) {
                            GlassCard(
                                modifier = Modifier
                                    .widthIn(max = 760.dp)
                                    .fillMaxWidth(),
                                cornerRadius = 20.dp,
                                useBackdrop = true,
                                elevated = true,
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

                        // Floating chromatic Liquid Glass bottom control bar (page counter + jump + zoom + mode + thumbnails)
                        GlassFloatingBar(
                            modifier = Modifier
                                .widthIn(max = 600.dp)
                                .fillMaxWidth(),
                            chromaticAberration = true,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                // Page counter chip (tap to jump to page)
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.accent.copy(alpha = if (colors.isDark) 0.22f else 0.12f))
                                        .clickable {
                                            if (totalPages > 1) {
                                                jumpPageInput = "${currentPage + 1}"
                                                showJumpDialog = true
                                            }
                                        }
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${currentPage + 1} / $totalPages",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = colors.accent,
                                    )
                                }

                                if (totalPages > 1) {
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
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }

                                // Zoom step pill (1.0x -> 1.25x -> 1.5x -> 2.0x -> 1.0x)
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(
                                            if (pageZoomStep > 1.01f) {
                                                colors.accent.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
                                            } else {
                                                Color.Transparent
                                            },
                                        )
                                        .clickable {
                                            pageZoomStep = when {
                                                pageZoomStep < 1.15f -> 1.25f
                                                pageZoomStep < 1.40f -> 1.5f
                                                pageZoomStep < 1.85f -> 2.0f
                                                else -> 1.0f
                                            }
                                        }
                                        .padding(horizontal = 7.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ZoomIn,
                                        contentDescription = "缩放倍率",
                                        tint = if (pageZoomStep > 1.01f) colors.accent else colors.secondaryLabel,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "${(pageZoomStep * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = if (pageZoomStep > 1.01f) colors.accent else colors.secondaryLabel,
                                    )
                                }

                                // Single-page vs continuous scroll toggle
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .clickable { isSinglePageMode = !isSinglePageMode },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (isSinglePageMode) Icons.Rounded.ViewAgenda else Icons.Rounded.ViewCarousel,
                                        contentDescription = if (isSinglePageMode) "连续垂直滚动" else "单页翻页模式",
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                // Offline download action
                                if (directUrlOverride == null) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                if (!isOfflineDownloaded && !isOfflineDownloading) {
                                                    container.offlineManager.enqueue(server, path, obj)
                                                    Toast.makeText(context, "已加入离线下载队列", Toast.LENGTH_SHORT).show()
                                                } else if (isOfflineDownloaded) {
                                                    Toast.makeText(context, "该文件已保存在离线存储", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (isOfflineDownloaded) Icons.Rounded.CloudDone else Icons.Rounded.CloudDownload,
                                            contentDescription = "离线下载",
                                            tint = if (isOfflineDownloaded) colors.success else colors.secondaryLabel,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                // Thumbnail strip toggle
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
                        }
                    }
                }
            }
        },
    )

    // Jump-to-page modal dialog
    if (showJumpDialog && totalPages > 1) {
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            containerColor = colors.glassCapsuleSurface,
            shape = RoundedCornerShape(24.dp),
            title = { Text("跳转到指定页码", color = colors.label) },
            text = {
                OutlinedTextField(
                    value = jumpPageInput,
                    onValueChange = { raw -> jumpPageInput = raw.filter { it.isDigit() } },
                    label = { Text("页码（1 - $totalPages）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = jumpPageInput.toIntOrNull()
                        if (parsed != null && parsed in 1..totalPages) {
                            val target = parsed - 1
                            currentPage = target
                            showJumpDialog = false
                            scope.launch {
                                if (isSinglePageMode) {
                                    pagerState.animateScrollToPage(target)
                                } else {
                                    listState.animateScrollToItem(target)
                                }
                            }
                        } else {
                            Toast.makeText(context, "请输入 1 到 $totalPages 之间的页码", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("跳转", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }
}

@Composable
private fun PdfContinuousPageItem(
    engine: PdfRenderEngine,
    pageIndex: Int,
    targetWidthPx: Int,
    maxPageWidth: Dp = Dp.Unspecified,
    zoomScale: Float = 1f,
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
                .graphicsLayer(
                    scaleX = zoomScale.coerceIn(1f, 2f),
                    scaleY = zoomScale.coerceIn(1f, 2f),
                )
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
    externalZoomStep: Float = 1f,
    topClearance: Dp = 12.dp,
    bottomClearance: Dp = 12.dp,
    onSingleTap: () -> Unit = {},
) {
    val colors = LocalOpenListColors.current
    var bitmap by remember(engine, pageIndex, targetWidthPx) { mutableStateOf<Bitmap?>(null) }
    var scale by remember(pageIndex, externalZoomStep) { mutableFloatStateOf(externalZoomStep.coerceIn(1f, 4f)) }
    var offset by remember(pageIndex, externalZoomStep) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(engine, pageIndex, targetWidthPx) {
        bitmap = engine.renderPage(pageIndex, targetWidthPx)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = 12.dp,
                end = 12.dp,
                top = topClearance,
                bottom = bottomClearance,
            )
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
