package com.openlist.android.ui.gallery

import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.request.ImageRequest
import coil3.size.Size
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.ImageExifInfo
import com.openlist.android.core.util.ImageMetadataParser
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.player.findActivity
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCapsule
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.IosOrangeDark
import com.openlist.android.ui.theme.IosPurpleDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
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
import java.util.UUID
import kotlin.math.abs

private const val MAX_CRYPT_IMAGE_BYTES = 40L * 1024L * 1024L
private const val MAX_PLAIN_IMAGE_BYTES = 50L * 1024L * 1024L
private const val MAX_FULL_CACHE_ENTRIES = 5
private const val DOUBLE_TAP_ZOOM_SCALE = 2.5f
private val GALLERY_INSPECTOR_WIDTH = 348.dp

private class GalleryLoadedImage(
    val path: String,
    val bytes: ByteArray?,
    val localFile: File?,
    val exif: ImageExifInfo,
    val pixelWidth: Int?,
    val pixelHeight: Int?,
    val directUrl: String?,
    val isCrypt: Boolean,
    val archivePasswordStripped: Boolean = false,
    val version: Long = System.nanoTime(),
) {
    val coilModel: Any?
        get() = localFile?.takeIf { it.exists() } ?: bytes

    val dimensions: Pair<Int, Int>?
        get() {
            val w = pixelWidth ?: exif.width
            val h = pixelHeight ?: exif.height
            return if (w != null && h != null && w > 0 && h > 0) w to h else null
        }
}

private sealed interface GalleryPageState {
    data object Loading : GalleryPageState
    data class Ready(val image: GalleryLoadedImage) : GalleryPageState
    data class Error(val message: String) : GalleryPageState
}

@Composable
fun ImageGalleryScreen(
    container: AppContainer,
    server: ServerConfig,
    images: List<Pair<String, OpenListObject>>,
    initialIndex: Int,
    localFile: File? = null,
    directUrlOverrides: Map<String, String> = emptyMap(),
    onDismiss: () -> Unit,
) {
    OpenListTheme(darkTheme = true) {
        ImageGalleryContent(
            container = container,
            server = server,
            images = images,
            initialIndex = initialIndex,
            localFile = localFile,
            directUrlOverrides = directUrlOverrides,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun ImageGalleryContent(
    container: AppContainer,
    server: ServerConfig,
    images: List<Pair<String, OpenListObject>>,
    initialIndex: Int,
    localFile: File?,
    directUrlOverrides: Map<String, String>,
    onDismiss: () -> Unit,
) {
    if (images.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember(context) { context.findActivity() }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val layoutInfo = LocalWindowLayoutInfo.current

    val settings by container.appState.settings.collectAsState()
    val favorites by container.appState.favorites.collectAsState()

    val normalizedImages = remember(images) {
        images.map { (path, obj) -> PathUtils.normalizePath(path) to obj }
    }
    val safeInitialIndex = initialIndex.coerceIn(0, normalizedImages.lastIndex)
    val pagerState = rememberPagerState(
        initialPage = safeInitialIndex,
        pageCount = { normalizedImages.size },
    )

    val normalizedOverrides = remember(directUrlOverrides) {
        buildMap {
            directUrlOverrides.forEach { (k, v) ->
                put(k, v)
                put(PathUtils.normalizePath(k), v)
            }
        }
    }

    // Reuse shared Coil 3 ImageLoader (authenticated same-origin OkHttp + GIF/WebP decoders)
    val coilImageLoader = container.imageLoader

    val cryptLockToken = remember { "image-gallery-${UUID.randomUUID()}" }

    // HUD & Sheet state
    var showChrome by remember { mutableStateOf(true) }
    var showFilmstrip by remember { mutableStateOf(normalizedImages.size > 1) }
    var showExifSheet by remember { mutableStateOf(false) }
    var isSlideshowRunning by remember { mutableStateOf(false) }
    var isSavingToGallery by remember { mutableStateOf(false) }
    var isPreparingShare by remember { mutableStateOf(false) }

    // Zoom & vertical pull-down dismiss state for active page
    var currentPageZoom by remember { mutableFloatStateOf(1f) }
    var dismissDragOffsetY by remember { mutableFloatStateOf(0f) }
    var isDraggingToDismiss by remember { mutableStateOf(false) }
    val animatedDismissOffsetY by animateFloatAsState(
        targetValue = dismissDragOffsetY,
        animationSpec = spring(stiffness = 500f, dampingRatio = 0.85f),
        label = "galleryDismissOffset",
    )
    val effectiveDismissY = if (isDraggingToDismiss) dismissDragOffsetY else animatedDismissOffsetY
    val dismissThresholdPx = with(density) { 140.dp.toPx() }
    val backdropAlpha = (1f - (effectiveDismissY / (dismissThresholdPx * 2.4f)).coerceIn(0f, 0.88f))
    val dismissScale = (1f - (effectiveDismissY / (dismissThresholdPx * 5.2f)).coerceIn(0f, 0.22f))

    // Bounded in-memory caches for full images and decoded thumbnails
    val pageStates = remember { mutableStateMapOf<String, GalleryPageState>() }
    val lruOrder = remember { ArrayList<String>() }
    val thumbBitmaps = remember { mutableStateMapOf<String, ImageBitmap>() }

    val currentPage = pagerState.currentPage.coerceIn(0, normalizedImages.lastIndex)
    val currentEntry = normalizedImages[currentPage]
    val currentPath = currentEntry.first
    val currentItem = currentEntry.second
    val currentPageState = pageStates[currentPath]
    val currentLoaded = (currentPageState as? GalleryPageState.Ready)?.image

    val isCurrentFavorite = remember(favorites, server.id, currentPath) {
        container.appState.isFavorite(server.id, isFolder = false, path = currentPath)
    }
    val isCurrentCrypt = remember(server.id, currentPath, currentLoaded) {
        currentLoaded?.isCrypt ?: (container.appState.cryptContext(server, currentPath) != null)
    }

    val ephemeralExportFiles = remember { mutableListOf<File>() }

    fun isInsideCryptTemp(file: File): Boolean = runCatching {
        val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
        val filePath = file.canonicalFile.path
        filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }.getOrDefault(false)

    // Track encrypted viewing privacy flag and clean up ephemeral share exports on exit
    LaunchedEffect(isCurrentCrypt) {
        container.appLockManager.setEncryptedContentActive(isCurrentCrypt, cryptLockToken)
    }
    DisposableEffect(Unit) {
        onDispose {
            container.appLockManager.setEncryptedContentActive(false, cryptLockToken)
            val exportsToDelete = ephemeralExportFiles.toList()
            ephemeralExportFiles.clear()
            if (exportsToDelete.isNotEmpty()) {
                container.appScope.launch(Dispatchers.IO) {
                    exportsToDelete.forEach { container.previewFileCache.deleteEphemeralFile(it) }
                }
            }
        }
    }

    // Sync system bars with chrome visibility and unconditionally restore on exit
    DisposableEffect(activity, view, showChrome) {
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (showChrome) {
                controller.show(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {}
    }
    DisposableEffect(activity, view) {
        onDispose {
            val window = activity?.window ?: return@onDispose
            WindowCompat.getInsetsController(window, view)
                .show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Keep screen awake during active slideshow
    DisposableEffect(activity, isSlideshowRunning) {
        val window = activity?.window
        if (isSlideshowRunning) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Slideshow auto-advance loop
    LaunchedEffect(isSlideshowRunning, settings.slideshowIntervalSeconds, normalizedImages.size) {
        if (!isSlideshowRunning || normalizedImages.size <= 1) return@LaunchedEffect
        val intervalMs = (settings.slideshowIntervalSeconds.coerceAtLeast(1.0) * 1000.0).toLong()
        while (isActive && isSlideshowRunning) {
            delay(intervalMs)
            val nextPage = (pagerState.currentPage + 1) % normalizedImages.size
            pagerState.animateScrollToPage(nextPage)
        }
    }

    // Reset active zoom & record recent view history when switching pages
    LaunchedEffect(currentPage) {
        currentPageZoom = 1f
        dismissDragOffsetY = 0f
        isDraggingToDismiss = false
        container.appState.recordHistory(
            server = server,
            path = currentPath,
            name = currentItem.name,
            size = currentItem.size,
            isVideo = false,
            thumb = currentItem.thumb,
            sign = currentItem.sign,
            positionSeconds = 0.0,
            durationSeconds = 0.0,
            forceImmediatePersist = false,
        )
    }

    // Record cache entry with bounded LRU eviction to keep RAM usage healthy
    fun recordLoadedImage(path: String, loaded: GalleryLoadedImage) {
        pageStates[path] = GalleryPageState.Ready(loaded)
        lruOrder.remove(path)
        lruOrder.add(path)
        while (lruOrder.size > MAX_FULL_CACHE_ENTRIES) {
            val evictKey = lruOrder.firstOrNull { it != currentPath } ?: break
            lruOrder.remove(evictKey)
            pageStates.remove(evictKey)
        }
    }

    suspend fun ensureImageLoaded(index: Int, forceReload: Boolean = false) {
        if (index !in normalizedImages.indices) return
        val (path, obj) = normalizedImages[index]
        val existing = pageStates[path]
        if (!forceReload && (existing is GalleryPageState.Ready || existing is GalleryPageState.Loading)) {
            return
        }
        pageStates[path] = GalleryPageState.Loading
        try {
            val explicitFile = if (index == safeInitialIndex) localFile else null
            val overrideUrl = normalizedOverrides[path]
            val loaded = withContext(Dispatchers.IO) {
                loadFullGalleryImage(
                    container = container,
                    server = server,
                    path = path,
                    item = obj,
                    explicitLocalFile = explicitFile,
                    directUrlOverride = overrideUrl,
                )
            }
            recordLoadedImage(path, loaded)
        } catch (ce: CancellationException) {
            if (pageStates[path] is GalleryPageState.Loading) {
                pageStates.remove(path)
            }
            throw ce
        } catch (t: Throwable) {
            val safePath = if (container.appState.cryptContext(server, path) != null) "<crypt>" else path
            AppLogger.w("ImageGallery", "Failed to load image $safePath: ${t.message}")
            pageStates[path] = GalleryPageState.Error(t.message ?: "图片加载失败")
        }
    }

    suspend fun ensureThumbnailLoaded(index: Int) {
        if (index !in normalizedImages.indices) return
        val (path, obj) = normalizedImages[index]
        if (thumbBitmaps.containsKey(path)) return

        val thumbKey = container.thumbnailLoader.cacheKey(server.id, path, obj)
        val memBytes = container.diskImageCache.getMemoryOnly(thumbKey)
        if (memBytes != null && memBytes.isNotEmpty()) {
            val bmp = withContext(Dispatchers.IO) { decodeSampledBitmap(memBytes, maxDim = 360) }
            if (bmp != null) {
                thumbBitmaps[path] = bmp
                return
            }
        }

        val bytes = withContext(Dispatchers.IO) {
            container.diskImageCache.get(thumbKey)?.takeIf { it.isNotEmpty() }
                ?: runCatching {
                    container.thumbnailLoader.loadThumbnail(
                        server = server,
                        api = container.appState.api(server),
                        path = path,
                        item = obj,
                        cryptContext = container.appState.cryptContext(server, path),
                        settings = settings,
                    )
                }.getOrNull()
        }
        if (bytes != null && bytes.isNotEmpty()) {
            val bmp = withContext(Dispatchers.IO) { decodeSampledBitmap(bytes, maxDim = 360) }
            if (bmp != null) {
                thumbBitmaps[path] = bmp
            }
        }
    }

    // Load current image + prefetch adjacent (current ± 1)
    LaunchedEffect(currentPage) {
        launch { ensureThumbnailLoaded(currentPage) }
        ensureImageLoaded(currentPage, forceReload = false)

        val prev = currentPage - 1
        val next = currentPage + 1
        if (prev >= 0) {
            launch { ensureThumbnailLoaded(prev) }
            launch { ensureImageLoaded(prev, forceReload = false) }
        }
        if (next < normalizedImages.size) {
            launch { ensureThumbnailLoaded(next) }
            launch { ensureImageLoaded(next, forceReload = false) }
        }
    }

    // Filmstrip auto-centering list state
    val filmstripListState = rememberLazyListState()
    LaunchedEffect(currentPage, showFilmstrip) {
        if (showFilmstrip && normalizedImages.size > 1) {
            val targetIdx = (currentPage - 2).coerceAtLeast(0)
            runCatching { filmstripListState.animateScrollToItem(targetIdx) }
        }
    }

    suspend fun materializeFileForExportOrShare(
        loaded: GalleryLoadedImage,
        item: OpenListObject,
        forExternalShare: Boolean,
    ): Pair<File, Boolean> {
        loaded.localFile?.takeIf { it.exists() }?.let { local ->
            if (forExternalShare && isInsideCryptTemp(local)) {
                val exportCopy = withContext(Dispatchers.IO) {
                    container.previewFileCache.createShareExportFile(item.name).also { dst ->
                        local.copyTo(dst, overwrite = true)
                    }
                }
                return exportCopy to true
            }
            return local to false
        }
        val bytes = loaded.bytes ?: throw IllegalStateException("原图尚未加载完成")
        if (loaded.isCrypt) {
            val staged = withContext(Dispatchers.IO) {
                val dst = if (forExternalShare) {
                    container.previewFileCache.createShareExportFile(item.name)
                } else {
                    container.previewFileCache.createEphemeralCryptFile(item.name)
                }
                dst.writeBytes(bytes)
                dst
            }
            return staged to true
        }
        val ext = PathUtils.fileExtension(item.name).ifEmpty { "jpg" }
        val cached = container.previewFileCache.saveBytes(
            key = "gallery-export|${server.id}|${loaded.path}|${item.size}|${item.modified}",
            extension = ext,
            bytes = bytes,
        )
        return cached to false
    }

    fun saveCurrentToGallery() {
        if (isSavingToGallery) return
        val loaded = currentLoaded
        if (loaded == null) {
            scope.launch { snackbarHostState.showSnackbar("请等待原图加载完成") }
            return
        }
        isSavingToGallery = true
        scope.launch {
            var ephemeralTemp: File? = null
            try {
                val (file, isEphemeral) = materializeFileForExportOrShare(
                    loaded = loaded,
                    item = currentItem,
                    forExternalShare = false,
                )
                if (isEphemeral) {
                    ephemeralTemp = file
                }
                val result = container.offlineManager.saveFileToGallery(
                    file = file,
                    displayName = currentItem.name,
                    isVideo = false,
                )
                result.onSuccess {
                    snackbarHostState.showSnackbar("已保存至系统相册")
                }.onFailure { err ->
                    snackbarHostState.showSnackbar("保存失败：${err.message ?: "未知错误"}")
                }
            } catch (t: Throwable) {
                snackbarHostState.showSnackbar("保存失败：${t.message ?: "未知错误"}")
            } finally {
                ephemeralTemp?.let { temp ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        container.previewFileCache.deleteEphemeralFile(temp)
                    }
                }
                isSavingToGallery = false
            }
        }
    }

    fun shareCurrentImage() {
        if (isPreparingShare) return
        val loaded = currentLoaded
        if (loaded == null) {
            scope.launch { snackbarHostState.showSnackbar("请等待原图加载完成") }
            return
        }
        isPreparingShare = true
        scope.launch {
            try {
                val (file, isEphemeral) = materializeFileForExportOrShare(
                    loaded = loaded,
                    item = currentItem,
                    forExternalShare = true,
                )
                if (isEphemeral) {
                    ephemeralExportFiles.add(file)
                }
                val contentUri = container.previewFileCache.contentUri(context, file)
                val mime = PathUtils.mimeTypeForName(currentItem.name)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = if (mime.startsWith("image/")) mime else "image/*"
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    putExtra(Intent.EXTRA_SUBJECT, currentItem.name)
                    clipData = ClipData.newRawUri(currentItem.name, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(intent, "分享图片").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
            } catch (t: Throwable) {
                snackbarHostState.showSnackbar("分享失败：${t.message ?: "未知错误"}")
            } finally {
                isPreparingShare = false
            }
        }
    }

    BackHandler {
        if (showExifSheet) {
            showExifSheet = false
        } else {
            onDismiss()
        }
    }

    val showDockedInspector = showExifSheet && layoutInfo.useTwoPaneDetailLayout
    val animatedInspectorEndPadding by animateDpAsState(
        targetValue = if (showDockedInspector) GALLERY_INSPECTOR_WIDTH else 0.dp,
        animationSpec = spring(stiffness = 460f, dampingRatio = 0.88f),
        label = "galleryInspectorEndPadding",
    )

    // Real GPU Liquid Glass Showcase:
    // content = live zoomable/pannable photo canvas captured into layerBackdrop
    // overlay = floating iOS 26 clear Liquid Glass top/bottom bars, filmstrip & docked tablet EXIF inspector
    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = backdropAlpha))
                    .padding(end = animatedInspectorEndPadding),
            ) {
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = currentPageZoom <= 1.02f && !isDraggingToDismiss,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationY = effectiveDismissY
                            scaleX = dismissScale
                            scaleY = dismissScale
                        },
                ) { pageIdx ->
                    val (pagePath, pageObj) = normalizedImages[pageIdx]
                    val pageState = pageStates[pagePath] ?: GalleryPageState.Loading
                    val thumbBitmap = thumbBitmaps[pagePath]

                    ZoomableGalleryPage(
                        path = pagePath,
                        item = pageObj,
                        pageState = pageState,
                        thumbnailBitmap = thumbBitmap,
                        coilImageLoader = coilImageLoader,
                        isActivePage = pageIdx == currentPage,
                        onZoomChanged = { zoom ->
                            if (pageIdx == currentPage) {
                                currentPageZoom = zoom
                            }
                        },
                        onSingleTap = {
                            if (isSlideshowRunning) {
                                isSlideshowRunning = false
                            }
                            showChrome = !showChrome
                        },
                        onPullDownDrag = { dy ->
                            isDraggingToDismiss = true
                            dismissDragOffsetY = dy.coerceAtLeast(0f)
                        },
                        onPullDownEnd = { finalDy ->
                            isDraggingToDismiss = false
                            if (finalDy >= dismissThresholdPx) {
                                onDismiss()
                            } else {
                                dismissDragOffsetY = 0f
                            }
                        },
                        onRetry = {
                            scope.launch { ensureImageLoaded(pageIdx, forceReload = true) }
                        },
                    )
                }
            }
        },
        overlay = {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    // Floating iOS 26 Clear Liquid Glass Top Bar (Close orb + Title/Counter capsule + Grouped Action capsule)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showChrome && !isDraggingToDismiss,
                        enter = fadeIn() + slideInVertically { -it / 2 },
                        exit = fadeOut() + slideOutVertically { -it / 2 },
                        modifier = Modifier.align(Alignment.TopCenter),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Black.copy(alpha = 0.44f),
                                            Color.Black.copy(alpha = 0.14f),
                                            Color.Transparent,
                                        ),
                                    ),
                                )
                                .statusBarsPadding()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // Clear Liquid Glass circular close orb refracting live photo pixels
                                GalleryGlassCircleButton(
                                    icon = Icons.Rounded.Close,
                                    contentDescription = "关闭",
                                    size = 42.dp,
                                    onClick = onDismiss,
                                )

                                // Clear Liquid Glass title + counter capsule
                                GlassCapsule(
                                    modifier = Modifier.weight(1f),
                                    clear = true,
                                    chromaticAberration = true,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = currentItem.name,
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "${currentPage + 1} / ${normalizedImages.size}",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Medium,
                                                    fontSize = 11.sp,
                                                ),
                                                color = Color.White.copy(alpha = 0.80f),
                                            )
                                            if (isCurrentCrypt) {
                                                Row(
                                                    modifier = Modifier
                                                        .clip(CircleShape)
                                                        .background(IosPurpleDark.copy(alpha = 0.25f))
                                                        .padding(horizontal = 6.dp, vertical = 1.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Lock,
                                                        contentDescription = null,
                                                        tint = IosPurpleDark,
                                                        modifier = Modifier.size(10.dp),
                                                    )
                                                    Text(
                                                        text = "加密",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                        color = IosPurpleDark,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Grouped floating clear Liquid Glass action cluster (Star, EXIF, Save, Share)
                                GalleryGlassCapsuleGroup {
                                    GalleryGroupedActionIcon(
                                        icon = if (isCurrentFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                        contentDescription = if (isCurrentFavorite) "取消收藏" else "收藏",
                                        tint = if (isCurrentFavorite) IosOrangeDark else Color.White,
                                        onClick = {
                                            scope.launch {
                                                val nowFav = container.appState.toggleFavorite(server, currentPath, currentItem)
                                                snackbarHostState.showSnackbar(if (nowFav) "已加入收藏" else "已取消收藏")
                                            }
                                        },
                                    )
                                    GalleryCapsuleHairline()
                                    GalleryGroupedActionIcon(
                                        icon = Icons.Rounded.Info,
                                        contentDescription = "EXIF 信息",
                                        tint = if (showExifSheet) IosTealDark else Color.White,
                                        onClick = { showExifSheet = !showExifSheet },
                                    )
                                    GalleryCapsuleHairline()
                                    GalleryGroupedActionIcon(
                                        icon = Icons.Rounded.PhotoLibrary,
                                        contentDescription = "保存到相册",
                                        isBusy = isSavingToGallery,
                                        onClick = { saveCurrentToGallery() },
                                    )
                                    GalleryCapsuleHairline()
                                    GalleryGroupedActionIcon(
                                        icon = Icons.Rounded.Share,
                                        contentDescription = "分享",
                                        isBusy = isPreparingShare,
                                        onClick = { shareCurrentImage() },
                                    )
                                }
                            }
                        }
                    }

                    // Floating iOS 26 Clear Liquid Glass Bottom Filmstrip + Navigation Capsule
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showChrome && !isDraggingToDismiss,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.Black.copy(alpha = 0.24f),
                                            Color.Black.copy(alpha = 0.56f),
                                        ),
                                    ),
                                )
                                .navigationBarsPadding()
                                .padding(bottom = 12.dp, top = 14.dp, start = 14.dp, end = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Column(
                                modifier = if (layoutInfo.isTabletOrWide) {
                                    Modifier
                                        .widthIn(max = 760.dp)
                                        .fillMaxWidth()
                                } else {
                                    Modifier.fillMaxWidth()
                                },
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                // Collapsible floating real GPU clear Liquid Glass filmstrip tray
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = showFilmstrip && normalizedImages.size > 1,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                ) {
                                    val stripShape = RoundedCornerShape(18.dp)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .liquidGlass(
                                                shape = stripShape,
                                                clear = true,
                                                elevated = true,
                                                blurRadius = 14.dp,
                                                chromaticAberration = true,
                                            )
                                            .padding(vertical = 8.dp),
                                    ) {
                                        LazyRow(
                                            state = filmstripListState,
                                            contentPadding = PaddingValues(horizontal = 10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            itemsIndexed(
                                                items = normalizedImages,
                                                key = { idx, pair -> "$idx|${pair.first}" },
                                            ) { idx, (thumbPath, _) ->
                                                val isSelected = idx == currentPage
                                                val bmp = thumbBitmaps[thumbPath]

                                                LaunchedEffect(thumbPath) {
                                                    if (bmp == null) {
                                                        ensureThumbnailLoaded(idx)
                                                    }
                                                }

                                                val tileShape = RoundedCornerShape(8.dp)
                                                Box(
                                                    modifier = Modifier
                                                        .width(if (isSelected) 48.dp else 38.dp)
                                                        .height(44.dp)
                                                        .alpha(if (isSelected) 1f else 0.72f)
                                                        .clip(tileShape)
                                                        .background(Color.White.copy(alpha = 0.10f))
                                                        .border(
                                                            width = if (isSelected) 2.dp else 0.5.dp,
                                                            color = if (isSelected) IosTealDark else Color.White.copy(alpha = 0.24f),
                                                            shape = tileShape,
                                                        )
                                                        .clickable {
                                                            scope.launch { pagerState.animateScrollToPage(idx) }
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    if (bmp != null) {
                                                        Image(
                                                            bitmap = bmp,
                                                            contentDescription = null,
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxSize(),
                                                        )
                                                    } else {
                                                        Text(
                                                            text = "${idx + 1}",
                                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                            color = Color.White.copy(alpha = 0.58f),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Bottom Floating Clear Liquid Glass Controls Row matching iOS 26 `ImageGalleryView`
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    if (normalizedImages.size > 1) {
                                        GalleryGlassCircleButton(
                                            icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                            contentDescription = "上一张",
                                            enabled = currentPage > 0,
                                            size = 42.dp,
                                            onClick = {
                                                if (currentPage > 0) {
                                                    scope.launch { pagerState.animateScrollToPage(currentPage - 1) }
                                                }
                                            },
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.width(42.dp))
                                    }

                                    // Center floating clear Liquid Glass capsule (slideshow + filmstrip + file size/resolution)
                                    val dims = currentLoaded?.dimensions
                                    val metaText = buildString {
                                        if (currentItem.size > 0L) {
                                            append(Formatters.formatBytes(currentItem.size))
                                        }
                                        if (dims != null) {
                                            if (isNotEmpty()) append(" · ")
                                            append("${dims.first}×${dims.second}")
                                        }
                                    }

                                    GalleryGlassCapsuleGroup {
                                        if (normalizedImages.size > 1) {
                                            GalleryGroupedActionIcon(
                                                icon = if (isSlideshowRunning) Icons.Rounded.Pause else Icons.Rounded.Slideshow,
                                                contentDescription = if (isSlideshowRunning) "停止幻灯片" else "幻灯片播放",
                                                tint = if (isSlideshowRunning) IosTealDark else Color.White,
                                                onClick = {
                                                    isSlideshowRunning = !isSlideshowRunning
                                                    scope.launch {
                                                        snackbarHostState.showSnackbar(
                                                            if (isSlideshowRunning) {
                                                                "幻灯片已开始（每 ${settings.slideshowIntervalSeconds.toInt().coerceAtLeast(1)} 秒）"
                                                            } else {
                                                                "幻灯片已暂停"
                                                            },
                                                        )
                                                    }
                                                },
                                            )
                                            GalleryCapsuleHairline()
                                            GalleryGroupedActionIcon(
                                                icon = Icons.Rounded.Collections,
                                                contentDescription = "胶片缩略图条",
                                                tint = if (showFilmstrip) IosTealDark else Color.White,
                                                onClick = { showFilmstrip = !showFilmstrip },
                                            )
                                        }

                                        if (metaText.isNotEmpty()) {
                                            if (normalizedImages.size > 1) {
                                                GalleryCapsuleHairline()
                                            }
                                            Text(
                                                text = metaText,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Medium,
                                                    fontSize = 11.sp,
                                                ),
                                                color = Color.White.copy(alpha = 0.90f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            )
                                        }
                                    }

                                    if (normalizedImages.size > 1) {
                                        GalleryGlassCircleButton(
                                            icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                            contentDescription = "下一张",
                                            enabled = currentPage < normalizedImages.lastIndex,
                                            size = 42.dp,
                                            onClick = {
                                                if (currentPage < normalizedImages.lastIndex) {
                                                    scope.launch { pagerState.animateScrollToPage(currentPage + 1) }
                                                }
                                            },
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.width(42.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Snackbar Host
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = if (showChrome) 96.dp else 18.dp),
                    )
                }

                // Docked right-side EXIF inspector panel on expanded tablet windows (inherits gallery backdrop)
                androidx.compose.animation.AnimatedVisibility(
                    visible = showDockedInspector,
                    enter = fadeIn() + expandHorizontally(expandFrom = Alignment.End),
                    exit = fadeOut() + shrinkHorizontally(shrinkTowards = Alignment.End),
                ) {
                    ExifInspectorPanel(
                        filePath = currentPath,
                        item = currentItem,
                        exif = currentLoaded?.exif,
                        decodedDimensions = currentLoaded?.dimensions,
                        directUrl = currentLoaded?.directUrl?.let { PathUtils.sanitizedShareUrl(it) },
                        isCrypt = isCurrentCrypt,
                        onFeedback = { msg ->
                            val finalMsg = if (currentLoaded?.archivePasswordStripped == true && msg.contains("图片直链")) {
                                "$msg（已自动移除压缩包密码）"
                            } else {
                                msg
                            }
                            scope.launch { snackbarHostState.showSnackbar(finalMsg) }
                        },
                        onDismiss = { showExifSheet = false },
                    )
                }
            }
        },
    )

    // EXIF & Metadata Detail Sheet (compact / medium windows)
    if (showExifSheet && !layoutInfo.useTwoPaneDetailLayout) {
        ExifDetailSheet(
            filePath = currentPath,
            item = currentItem,
            exif = currentLoaded?.exif,
            decodedDimensions = currentLoaded?.dimensions,
            directUrl = currentLoaded?.directUrl?.let { PathUtils.sanitizedShareUrl(it) },
            isCrypt = isCurrentCrypt,
            onFeedback = { msg ->
                val finalMsg = if (currentLoaded?.archivePasswordStripped == true && msg.contains("图片直链")) {
                    "$msg（已自动移除压缩包密码）"
                } else {
                    msg
                }
                scope.launch { snackbarHostState.showSnackbar(finalMsg) }
            },
            onDismiss = { showExifSheet = false },
        )
    }
}

@Composable
private fun ZoomableGalleryPage(
    path: String,
    item: OpenListObject,
    pageState: GalleryPageState,
    thumbnailBitmap: ImageBitmap?,
    coilImageLoader: ImageLoader,
    isActivePage: Boolean,
    onZoomChanged: (Float) -> Unit,
    onSingleTap: () -> Unit,
    onPullDownDrag: (Float) -> Unit,
    onPullDownEnd: (Float) -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val loaded = (pageState as? GalleryPageState.Ready)?.image
    val imageDimensions = loaded?.dimensions

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var targetZoom by remember(path) { mutableFloatStateOf(1f) }
    var targetPan by remember(path) { mutableStateOf(Offset.Zero) }
    var isGestureActive by remember(path) { mutableStateOf(false) }

    // Smooth spring animation for double-tap (1f <-> 2.5f) and settle-back; 1:1 immediate tracking during active pinch/pan
    val animatedZoom by animateFloatAsState(
        targetValue = targetZoom,
        animationSpec = spring(stiffness = 420f, dampingRatio = 0.84f),
        label = "galleryZoomAnim",
    )
    val animatedPan by animateOffsetAsState(
        targetValue = targetPan,
        animationSpec = spring(stiffness = 420f, dampingRatio = 0.84f),
        label = "galleryPanAnim",
    )
    val effectiveZoom = if (isGestureActive) targetZoom else animatedZoom
    val effectivePan = if (isGestureActive) targetPan else animatedPan

    val latestZoom by rememberUpdatedState(targetZoom)
    val latestPan by rememberUpdatedState(targetPan)
    val latestContainerSize by rememberUpdatedState(containerSize)
    val latestDimensions by rememberUpdatedState(imageDimensions)
    val latestOnZoomChanged by rememberUpdatedState(onZoomChanged)
    val latestOnSingleTap by rememberUpdatedState(onSingleTap)
    val latestOnPullDownDrag by rememberUpdatedState(onPullDownDrag)
    val latestOnPullDownEnd by rememberUpdatedState(onPullDownEnd)

    LaunchedEffect(isActivePage) {
        if (!isActivePage && targetZoom != 1f) {
            isGestureActive = false
            targetZoom = 1f
            targetPan = Offset.Zero
        }
    }

    // Clamp strictly to actual ContentScale.Fit rendered image bounds so image never flies off-screen
    fun clampPan(offset: Offset, zoomScale: Float, size: IntSize, dims: Pair<Int, Int>?): Offset {
        if (zoomScale <= 1.01f || size.width <= 0 || size.height <= 0) return Offset.Zero
        val boxW = size.width.toFloat()
        val boxH = size.height.toFloat()
        val contentW: Float
        val contentH: Float
        if (dims != null && dims.first > 0 && dims.second > 0) {
            val imgAspect = dims.first.toFloat() / dims.second.toFloat()
            val boxAspect = boxW / boxH
            if (imgAspect > boxAspect) {
                contentW = boxW
                contentH = boxW / imgAspect
            } else {
                contentH = boxH
                contentW = boxH * imgAspect
            }
        } else {
            contentW = boxW
            contentH = boxH
        }
        val maxX = ((contentW * zoomScale - boxW) / 2f).coerceAtLeast(0f)
        val maxY = ((contentH * zoomScale - boxH) / 2f).coerceAtLeast(0f)
        return Offset(
            x = offset.x.coerceIn(-maxX, maxX),
            y = offset.y.coerceIn(-maxY, maxY),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(path) {
                detectTapGestures(
                    onTap = { latestOnSingleTap() },
                    onDoubleTap = { tapOffset ->
                        isGestureActive = false
                        val curZoom = latestZoom
                        val nextZoom = if (curZoom > 1.05f) 1f else DOUBLE_TAP_ZOOM_SCALE
                        val size = latestContainerSize
                        val nextPan = if (nextZoom > 1f && size.width > 0 && size.height > 0) {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val delta = (center - tapOffset) * (nextZoom - 1f)
                            clampPan(delta, nextZoom, size, latestDimensions)
                        } else {
                            Offset.Zero
                        }
                        targetZoom = nextZoom
                        targetPan = nextPan
                        latestOnZoomChanged(nextZoom)
                    },
                )
            }
            .pointerInput(path) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var pullingDown = false
                    var lockedHorizontal = false
                    var usedMultiTouch = false
                    var accumDx = 0f
                    var accumDy = 0f

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedChanges = event.changes.filter { it.pressed }
                        if (pressedChanges.isEmpty()) {
                            isGestureActive = false
                            if (pullingDown) {
                                latestOnPullDownEnd(accumDy)
                            }
                            if (usedMultiTouch && latestZoom <= 1.02f) {
                                targetZoom = 1f
                                targetPan = Offset.Zero
                                latestOnZoomChanged(1f)
                            }
                            break
                        }

                        if (pressedChanges.size >= 2) {
                            // Multi-touch pinch-to-zoom (1f..5f)
                            usedMultiTouch = true
                            isGestureActive = true
                            if (pullingDown) {
                                pullingDown = false
                                latestOnPullDownEnd(0f)
                            }
                            val zoomFactor = event.calculateZoom()
                            val panDelta = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = false)
                            val curZoom = latestZoom
                            val nextZoom = (curZoom * zoomFactor).coerceIn(1f, 5f)
                            val size = latestContainerSize
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val centroidAdjust = if (centroid != Offset.Unspecified && curZoom > 0f) {
                                (centroid - center) * (1f - nextZoom / curZoom)
                            } else {
                                Offset.Zero
                            }
                            val nextPan = clampPan(
                                latestPan + panDelta + centroidAdjust,
                                nextZoom,
                                size,
                                latestDimensions,
                            )
                            targetZoom = nextZoom
                            targetPan = nextPan
                            latestOnZoomChanged(nextZoom)
                            pressedChanges.forEach { if (it.positionChanged()) it.consume() }
                        } else {
                            val change = pressedChanges.first()
                            val delta = change.position - change.previousPosition
                            if (latestZoom > 1.02f) {
                                // Zoomed panning strictly clamped to actual image bounds
                                isGestureActive = true
                                val nextPan = clampPan(
                                    latestPan + delta,
                                    latestZoom,
                                    latestContainerSize,
                                    latestDimensions,
                                )
                                targetPan = nextPan
                                if (change.positionChanged()) change.consume()
                            } else {
                                // At scale == 1f: NEVER consume horizontal pan so HorizontalPager swipes effortlessly
                                accumDx += delta.x
                                accumDy += delta.y
                                if (!pullingDown && !lockedHorizontal) {
                                    val absX = abs(accumDx)
                                    val absY = abs(accumDy)
                                    if (absY > touchSlop && accumDy > 0f && absY > absX * 1.25f) {
                                        pullingDown = true
                                    } else if (absX > touchSlop && absX >= absY) {
                                        lockedHorizontal = true
                                    }
                                }
                                if (pullingDown) {
                                    latestOnPullDownDrag(accumDy)
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val model = loaded?.coilModel

        // Instant thumbnail placeholder while full image is downloading
        if (thumbnailBitmap != null && model == null) {
            Image(
                bitmap = thumbnailBitmap,
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = effectiveZoom
                        scaleY = effectiveZoom
                        translationX = effectivePan.x
                        translationY = effectivePan.y
                    },
            )
        }

        // Full resolution image (with native animated GIF / WebP support via Coil 3)
        if (model != null) {
            val request = remember(path, loaded.version) {
                ImageRequest.Builder(context)
                    .data(model)
                    .size(Size.ORIGINAL)
                    .build()
            }
            AsyncImage(
                model = request,
                imageLoader = coilImageLoader,
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = effectiveZoom
                        scaleY = effectiveZoom
                        translationX = effectivePan.x
                        translationY = effectivePan.y
                    },
            )
        }

        // Clear Liquid Glass loading orb overlay
        if (pageState is GalleryPageState.Loading) {
            Box(
                modifier = Modifier
                    .liquidGlass(
                        shape = CircleShape,
                        clear = true,
                        elevated = true,
                        blurRadius = 16.dp,
                        chromaticAberration = true,
                    )
                    .padding(14.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    color = Color.White,
                    strokeWidth = 2.4.dp,
                )
            }
        }

        // Liquid Glass error overlay with retry
        if (pageState is GalleryPageState.Error) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(22.dp),
                        tint = Color(0xFF12141C),
                        elevated = true,
                        blurRadius = 20.dp,
                    )
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.BrokenImage,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier.size(34.dp),
                )
                Text(
                    text = pageState.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                GlassButton(
                    onClick = onRetry,
                    prominent = true,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("重新加载", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun GalleryGlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color = Color.White,
    enabled: Boolean = true,
    isBusy: Boolean = false,
    size: Dp = 40.dp,
    onClick: () -> Unit,
) {
    GlassCircle(
        size = size,
        clear = true,
        chromaticAberration = true,
        onClick = if (enabled && !isBusy) onClick else null,
        modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = Color.White,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) tint else Color.White.copy(alpha = 0.40f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun GalleryGlassCapsuleGroup(
    content: @Composable RowScope.() -> Unit,
) {
    GlassCapsule(
        clear = true,
        chromaticAberration = true,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        content = content,
    )
}

@Composable
private fun GalleryGroupedActionIcon(
    icon: ImageVector,
    contentDescription: String,
    tint: Color = Color.White,
    isBusy: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable(enabled = !isBusy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = Color.White,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun GalleryCapsuleHairline() {
    Box(
        modifier = Modifier
            .width(0.6.dp)
            .height(16.dp)
            .background(Color.White.copy(alpha = 0.18f)),
    )
}

private suspend fun loadFullGalleryImage(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    item: OpenListObject,
    explicitLocalFile: File?,
    directUrlOverride: String?,
): GalleryLoadedImage {
    val normalizedPath = PathUtils.normalizePath(path)
    val serverBase = server.normalizedBaseUrl ?: server.baseUrlString

    // 1. Offline / explicit local file
    val local = explicitLocalFile?.takeIf { it.exists() && it.isFile }
        ?: container.offlineManager.localFile(server.id, normalizedPath)
    if (local != null) {
        val bytes = runCatching {
            if (local.length() <= MAX_PLAIN_IMAGE_BYTES) local.readBytes() else null
        }.getOrNull()
        val exif = bytes?.let { ImageMetadataParser.parseFromBytes(it) } ?: ImageExifInfo()
        val dims = readFileImageDimensions(local)
        return GalleryLoadedImage(
            path = normalizedPath,
            bytes = bytes,
            localFile = local,
            exif = exif,
            pixelWidth = dims?.first ?: exif.width,
            pixelHeight = dims?.second ?: exif.height,
            directUrl = null,
            isCrypt = false,
        )
    }

    // 2. Direct URL override (with 401 reauth retry)
    if (!directUrlOverride.isNullOrBlank()) {
        val resolvedUrl = PathUtils.resolveMediaUrl(directUrlOverride, serverBase)
            ?: directUrlOverride.trim()
        var api = container.appState.api(server)
        val bytes = try {
            api.downloadData(resolvedUrl, maxBytes = MAX_PLAIN_IMAGE_BYTES)
        } catch (_: OpenListApiError.Unauthorized) {
            if (container.appState.reauthenticateIfNeeded(server)) {
                api = container.appState.api(server)
                api.downloadData(resolvedUrl, maxBytes = MAX_PLAIN_IMAGE_BYTES)
            } else {
                throw OpenListApiError.Unauthorized("登录已过期，无法加载图片")
            }
        }
        val exif = ImageMetadataParser.parseFromBytes(bytes)
        val dims = readBytesImageDimensions(bytes)
        return GalleryLoadedImage(
            path = normalizedPath,
            bytes = bytes,
            localFile = null,
            exif = exif,
            pixelWidth = dims?.first ?: exif.width,
            pixelHeight = dims?.second ?: exif.height,
            directUrl = PathUtils.sanitizedShareUrl(resolvedUrl),
            isCrypt = false,
            archivePasswordStripped = PathUtils.containsArchivePassword(resolvedUrl),
        )
    }

    // 3. Rclone Crypt decryption (40 MiB cap)
    val cryptCtx = container.appState.cryptContext(server, normalizedPath)
    if (cryptCtx != null) {
        val session = container.cryptProxyServer.createDirectSession(
            context = cryptCtx,
            virtualOrRemotePath = normalizedPath,
            fileName = item.name,
            allowTailPrefetch = false,
        ) ?: throw IllegalStateException("无法创建加密图片解密会话")
        val bytes = try {
            session.fetchDecryptedData(maxBytes = MAX_CRYPT_IMAGE_BYTES)
        } finally {
            session.invalidate()
        }
        val exif = ImageMetadataParser.parseFromBytes(bytes)
        val dims = readBytesImageDimensions(bytes)
        return GalleryLoadedImage(
            path = normalizedPath,
            bytes = bytes,
            localFile = null,
            exif = exif,
            pixelWidth = dims?.first ?: exif.width,
            pixelHeight = dims?.second ?: exif.height,
            directUrl = null,
            isCrypt = true,
        )
    }

    // 4. Plaintext OpenList download (50 MiB cap) with 401 reauth retry
    var api = container.appState.api(server)
    val password = container.appState.folderPassword(server.id, normalizedPath)
    val info = try {
        api.getFile(normalizedPath, password = password)
    } catch (_: OpenListApiError.Unauthorized) {
        if (container.appState.reauthenticateIfNeeded(server)) {
            api = container.appState.api(server)
            runCatching { api.getFile(normalizedPath, password = password) }.getOrNull()
        } else {
            null
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    }

    val effectiveSign = info?.sign?.takeIf { it.isNotEmpty() } ?: item.sign
    val downloadUrl = info?.rawUrl
        ?.takeIf { it.isNotBlank() }
        ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) }
        ?: PathUtils.directFileUrl(serverBase, normalizedPath, sign = effectiveSign)

    val bytes = try {
        api.downloadData(downloadUrl, maxBytes = MAX_PLAIN_IMAGE_BYTES)
    } catch (_: OpenListApiError.Unauthorized) {
        if (container.appState.reauthenticateIfNeeded(server)) {
            api = container.appState.api(server)
            api.downloadData(downloadUrl, maxBytes = MAX_PLAIN_IMAGE_BYTES)
        } else {
            throw OpenListApiError.Unauthorized("登录已过期，无法加载图片")
        }
    }

    val exif = ImageMetadataParser.parseFromBytes(bytes)
    val dims = readBytesImageDimensions(bytes)
    return GalleryLoadedImage(
        path = normalizedPath,
        bytes = bytes,
        localFile = null,
        exif = exif,
        pixelWidth = dims?.first ?: exif.width,
        pixelHeight = dims?.second ?: exif.height,
        directUrl = downloadUrl,
        isCrypt = false,
    )
}

private fun readBytesImageDimensions(bytes: ByteArray): Pair<Int, Int>? {
    if (bytes.isEmpty()) return null
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    return if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
}

private fun readFileImageDimensions(file: File): Pair<Int, Int>? {
    if (!file.exists()) return null
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, opts)
    return if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
}

private fun decodeSampledBitmap(bytes: ByteArray, maxDim: Int): ImageBitmap? {
    if (bytes.isEmpty()) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while ((w / sample) > maxDim * 2 || (h / sample) > maxDim * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
    }.getOrNull()
}
