package com.openlist.android.ui.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.ArchiveContentNode
import com.openlist.android.core.model.ArchiveMetaResponse
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCapsule
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassFloatingBar
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private const val MAX_LOCAL_ZIP_ENTRIES = 20_000
private const val MAX_LOCAL_ZIP_COMIC_PAGE_BYTES = 32L * 1024L * 1024L
private const val MAX_LOCAL_ZIP_EXTRACT_BYTES = 128L * 1024L * 1024L
private const val MAX_AUTO_LOCAL_DOWNLOAD_BYTES = 80L * 1024L * 1024L

private data class NestedArchivePreview(
    val innerPath: String,
    val obj: OpenListObject,
    val extractUrl: String?,
    val extractedLocalFile: File? = null,
    val forceFallbackDetail: Boolean = false,
)

private data class LocalZipIndex(
    val file: File,
    val charset: Charset,
    val dirs: Map<String, List<OpenListObject>>,
    val entryNameByInnerPath: Map<String, String>,
    val skippedUnsafeCount: Int,
)

data class ComicPageItem(
    val name: String,
    val innerPath: String,
    val url: String,
    val localZipFile: File? = null,
    val localEntryName: String? = null,
    val localCharset: Charset? = null,
)

private object ComicPageBitmapCache {
    private val cache = object : LruCache<String, Bitmap>(28 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun get(key: String): Bitmap? = cache.get(key)?.takeIf { !it.isRecycled }

    fun put(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(key, bitmap)
        }
    }

    fun trimHalf() {
        cache.trimToSize(cache.maxSize() / 2)
    }
}

@Composable
internal fun ArchiveBrowserScreen(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    localFile: File? = null,
    cryptContext: CryptDirectContext? = null,
    onOpenVideo: (path: String, obj: OpenListObject, directUrl: String?) -> Unit,
    onOpenImages: (images: List<Pair<String, OpenListObject>>, index: Int, directUrls: Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember(server.id, server.baseUrlString) { container.appState.api(server) }
    val normalizedArchivePath = remember(path) { PathUtils.normalizePath(path) }
    val folderPassword = remember(server.id, normalizedArchivePath) {
        container.appState.folderPassword(server.id, normalizedArchivePath)
    }
    val ext = remember(obj.name) { PathUtils.fileExtension(obj.name).lowercase(Locale.ROOT) }
    val isZipLikeExt = remember(ext) { ext in setOf("zip", "cbz", "jar", "apk", "epub") }

    var archiveMeta by remember(normalizedArchivePath) { mutableStateOf<ArchiveMetaResponse?>(null) }
    var localZipIndex by remember(normalizedArchivePath, localFile) { mutableStateOf<LocalZipIndex?>(null) }
    var innerPathStack by remember(normalizedArchivePath) { mutableStateOf(listOf("/")) }
    val currentInnerPath = innerPathStack.lastOrNull() ?: "/"

    var entries by remember { mutableStateOf<List<OpenListObject>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadingMessage by remember { mutableStateOf("正在读取压缩包目录…") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var archivePass by remember(normalizedArchivePath) { mutableStateOf("") }
    var showPasswordDialog by remember { mutableStateOf(false) }
    var passwordInput by remember { mutableStateOf("") }
    var passwordHint by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var forceRefresh by remember { mutableStateOf(false) }
    var preferLocalDownload by remember(normalizedArchivePath) { mutableStateOf(false) }

    var nestedPreview by remember { mutableStateOf<NestedArchivePreview?>(null) }
    var comicModePages by remember { mutableStateOf<List<ComicPageItem>?>(null) }
    var comicStartIndex by remember { mutableIntStateOf(0) }
    var autoComicTriggered by remember(normalizedArchivePath) { mutableStateOf(false) }
    var isExtractingInner by remember { mutableStateOf(false) }
    var activeAuxJob by remember { mutableStateOf<Job?>(null) }
    val ephemeralCryptFiles = remember { mutableListOf<File>() }
    val ephemeralExportFiles = remember { mutableListOf<File>() }

    fun isInsideCryptTemp(file: File): Boolean = runCatching {
        val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
        val filePath = file.canonicalFile.path
        filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }.getOrDefault(false)

    DisposableEffect(Unit) {
        onDispose {
            activeAuxJob?.cancel()
            activeAuxJob = null
            val toDelete = ephemeralCryptFiles.toList() + ephemeralExportFiles.toList()
            ephemeralCryptFiles.clear()
            ephemeralExportFiles.clear()
            if (toDelete.isNotEmpty()) {
                container.appScope.launch(Dispatchers.IO) {
                    toDelete.forEach { container.previewFileCache.deleteEphemeralFile(it) }
                }
            }
        }
    }

    // Nested back navigation
    BackHandler(enabled = nestedPreview != null || comicModePages != null || innerPathStack.size > 1) {
        when {
            nestedPreview != null -> nestedPreview = null
            comicModePages != null -> comicModePages = null
            innerPathStack.size > 1 -> innerPathStack = innerPathStack.dropLast(1)
        }
    }

    suspend fun downloadArchiveToLocalCache(forExternalExport: Boolean = false): File {
        localFile?.takeIf { it.exists() && it.isFile }?.let { existing ->
            if (forExternalExport && isInsideCryptTemp(existing)) {
                val exportCopy = withContext(Dispatchers.IO) {
                    container.previewFileCache.createShareExportFile(obj.name).also { dst ->
                        existing.copyTo(dst, overwrite = true)
                    }
                }
                ephemeralExportFiles.add(exportCopy)
                return exportCopy
            }
            return existing
        }
        val offlineFile = container.offlineManager.localFile(server.id, normalizedArchivePath)
        if (offlineFile != null && offlineFile.exists() && offlineFile.isFile) return offlineFile

        if (cryptContext != null) {
            if (!forExternalExport && obj.size > MAX_AUTO_LOCAL_DOWNLOAD_BYTES) {
                throw IllegalStateException(
                    "加密压缩包超过 ${Formatters.formatBytes(MAX_AUTO_LOCAL_DOWNLOAD_BYTES)} 本地预览上限，请加入离线下载后再查看",
                )
            }
            val session = container.cryptProxyServer.createDirectSession(
                context = cryptContext,
                virtualOrRemotePath = normalizedArchivePath,
                fileName = obj.name,
                allowTailPrefetch = false,
            ) ?: throw IllegalStateException("无法初始化加密直连会话")
            var target: File? = null
            try {
                if (!forExternalExport) {
                    val meta = session.ensureMetadata()
                    if (meta.plaintextSize > MAX_AUTO_LOCAL_DOWNLOAD_BYTES) {
                        throw IllegalStateException(
                            "加密压缩包超过 ${Formatters.formatBytes(MAX_AUTO_LOCAL_DOWNLOAD_BYTES)} 本地预览上限，请加入离线下载后再查看",
                        )
                    }
                }
                val allocated = withContext(Dispatchers.IO) {
                    if (forExternalExport) {
                        container.previewFileCache.createShareExportFile(obj.name)
                    } else {
                        container.previewFileCache.createEphemeralCryptFile(obj.name)
                    }
                }
                target = allocated
                session.downloadDecryptedToFile(allocated)
                if (forExternalExport) {
                    ephemeralExportFiles.add(allocated)
                } else {
                    ephemeralCryptFiles.add(allocated)
                }
                return allocated
            } catch (ex: Throwable) {
                target?.let { failed ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        container.previewFileCache.deleteEphemeralFile(failed)
                    }
                }
                throw ex
            } finally {
                session.invalidate()
            }
        }

        val cacheKey = previewCacheKey(server, normalizedArchivePath, obj, null)
        val cached = withContext(Dispatchers.IO) {
            container.previewFileCache.existingFile(cacheKey, ext.ifBlank { "zip" })
        }
        if (cached != null) return cached

        val remote = resolveRemoteFileTarget(container, server, normalizedArchivePath, obj, null)
        return container.previewFileCache.downloadToCache(
            key = cacheKey,
            extension = ext.ifBlank { "zip" },
            url = remote.url,
            headers = remote.headers,
        )
    }

    // Load archive metadata + current directory entries (local ZipFile or OpenList Archive API)
    LaunchedEffect(normalizedArchivePath, currentInnerPath, archivePass, refreshNonce, preferLocalDownload, localFile) {
        isLoading = true
        errorMessage = null
        loadingMessage = "正在读取压缩包目录…"

        try {
            val existingLocal = localFile?.takeIf { it.exists() && it.isFile }
                ?: if (preferLocalDownload) null else null

            // Branch A: Local ZIP/CBZ index already built or offline local file supplied
            if (localZipIndex != null && !forceRefresh) {
                val idx = localZipIndex!!
                val list = idx.dirs[PathUtils.normalizePath(currentInnerPath)].orEmpty()
                entries = list
                isLoading = false
                if (!autoComicTriggered &&
                    currentInnerPath == "/" &&
                    PathUtils.isComicArchive(obj.name) &&
                    list.isNotEmpty() &&
                    list.all { resolvePreviewCategory(it) == FilePreviewCategory.IMAGE }
                ) {
                    autoComicTriggered = true
                    comicStartIndex = 0
                    comicModePages = buildLocalComicPages(idx, currentInnerPath, list)
                }
                return@LaunchedEffect
            }

            val shouldParseLocal = existingLocal != null || preferLocalDownload
            if (shouldParseLocal) {
                val targetFile = existingLocal ?: run {
                    loadingMessage = if (cryptContext != null) "正在解密并缓存压缩包…" else "正在下载压缩包到本地解析…"
                    downloadArchiveToLocalCache()
                }
                if (!isZipMagic(targetFile)) {
                    isLoading = false
                    forceRefresh = false
                    errorMessage = "当前文件（.${ext.uppercase(Locale.ROOT)}）暂不支持客户端本地解析（仅支持 ZIP / CBZ 格式），请使用外部解压应用打开。"
                    return@LaunchedEffect
                }
                loadingMessage = "正在解析 ZIP 目录结构…"
                val builtIndex = withContext(Dispatchers.IO) {
                    parseLocalZipIndex(targetFile)
                }
                localZipIndex = builtIndex
                val list = builtIndex.dirs[PathUtils.normalizePath(currentInnerPath)].orEmpty()
                entries = list
                forceRefresh = false
                isLoading = false

                if (!autoComicTriggered &&
                    currentInnerPath == "/" &&
                    PathUtils.isComicArchive(obj.name) &&
                    list.isNotEmpty() &&
                    list.all { resolvePreviewCategory(it) == FilePreviewCategory.IMAGE }
                ) {
                    autoComicTriggered = true
                    comicStartIndex = 0
                    comicModePages = buildLocalComicPages(builtIndex, currentInnerPath, list)
                }
                return@LaunchedEffect
            }

            // Branch B: Online OpenList Archive API
            var meta = archiveMeta
            if (meta == null || forceRefresh) {
                meta = api.fetchArchiveMeta(
                    path = normalizedArchivePath,
                    password = folderPassword,
                    refresh = forceRefresh,
                    archivePass = archivePass,
                )
                archiveMeta = meta
            }

            val listResp = runCatching {
                api.fetchArchiveList(
                    path = normalizedArchivePath,
                    innerPath = currentInnerPath,
                    password = folderPassword,
                    refresh = forceRefresh,
                    archivePass = archivePass,
                )
            }

            val resolvedEntries: List<OpenListObject> = listResp.fold(
                onSuccess = { resp ->
                    val content = resp.safeContent
                    if (content.isNotEmpty()) {
                        content
                    } else {
                        extractNodesFromMetaTree(meta.safeContent, currentInnerPath)
                    }
                },
                onFailure = { err ->
                    if (err is OpenListApiError.ArchivePasswordRequired) {
                        throw err
                    }
                    val treeFallback = extractNodesFromMetaTree(meta.safeContent, currentInnerPath)
                    if (treeFallback.isNotEmpty() || (currentInnerPath == "/" && meta.safeContent.isNotEmpty())) {
                        treeFallback
                    } else {
                        throw err
                    }
                },
            )

            val sorted = resolvedEntries.sortedWith(
                compareByDescending<OpenListObject> { it.isFolder }
                    .thenBy { naturalSortKey(it.name) },
            )
            entries = sorted
            forceRefresh = false
            isLoading = false

            // Auto-launch Comic Mode for .cbz/.cbr when root contains only images
            if (!autoComicTriggered &&
                currentInnerPath == "/" &&
                PathUtils.isComicArchive(obj.name) &&
                sorted.isNotEmpty() &&
                sorted.all { resolvePreviewCategory(it) == FilePreviewCategory.IMAGE }
            ) {
                autoComicTriggered = true
                comicStartIndex = 0
                comicModePages = buildComicPages(
                    api = api,
                    archivePath = normalizedArchivePath,
                    innerDir = currentInnerPath,
                    images = sorted,
                    archivePass = archivePass,
                    meta = meta,
                )
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: OpenListApiError.ArchivePasswordRequired) {
            isLoading = false
            forceRefresh = false
            passwordHint = ex.message
            showPasswordDialog = true
            if (entries.isEmpty()) {
                errorMessage = "该压缩包已加密，请输入解压密码。"
            }
        } catch (ex: Exception) {
            // Auto-fallback to local ZIP/CBZ parser for bounded files (<= 80 MiB, including Crypt)
            val canAutoFallbackLocal = !preferLocalDownload &&
                localZipIndex == null &&
                isZipLikeExt &&
                obj.size in 1L..MAX_AUTO_LOCAL_DOWNLOAD_BYTES
            if (canAutoFallbackLocal) {
                AppLogger.i("Archive", "Server archive API failed (${ex.message}); falling back to local ZIP parser")
                preferLocalDownload = true
                return@LaunchedEffect
            }
            val safePath = if (cryptContext != null) "<crypt>" else "$normalizedArchivePath ($currentInnerPath)"
            AppLogger.e("Archive", "Failed loading archive $safePath: ${ex.message}")
            isLoading = false
            forceRefresh = false
            errorMessage = buildString {
                append(ex.message ?: "压缩包加载失败")
                if (isZipLikeExt && obj.size > MAX_AUTO_LOCAL_DOWNLOAD_BYTES) {
                    append("\n\n该压缩包超过 ${Formatters.formatBytes(MAX_AUTO_LOCAL_DOWNLOAD_BYTES)} 本地自动解析上限，请加入离线下载后再查看。")
                } else if (!isZipLikeExt) {
                    append("\n\n服务端未开启在线解压或当前格式（.")
                    append(ext.uppercase(Locale.ROOT).ifBlank { "ARCHIVE" })
                    append("）暂不支持在线解析，可下载后用外部解压应用打开。")
                }
            }
        }
    }

    val currentImages = remember(entries) {
        entries.filter { resolvePreviewCategory(it) == FilePreviewCategory.IMAGE }
    }

    // Comic Reader full-screen overlay
    val activeComicPages = comicModePages
    if (activeComicPages != null && activeComicPages.isNotEmpty()) {
        ArchiveComicReaderScreen(
            container = container,
            server = server,
            title = if (currentInnerPath == "/") obj.name else PathUtils.lastPathComponent(currentInnerPath),
            pages = activeComicPages,
            startIndex = comicStartIndex,
            onDismiss = { comicModePages = null },
        )
        return
    }

    // Nested preview overlay for inner documents/text/pdf/web/fallback
    val activeNested = nestedPreview
    if (activeNested != null) {
        if (activeNested.forceFallbackDetail) {
            FileDetailFallbackScreen(
                container = container,
                server = server,
                path = "$normalizedArchivePath!${activeNested.innerPath}",
                obj = activeNested.obj,
                localFile = activeNested.extractedLocalFile,
                directUrlOverride = activeNested.extractUrl,
                cryptContext = cryptContext,
                onOpenAsText = {
                    nestedPreview = activeNested.copy(forceFallbackDetail = false)
                },
                onDismiss = { nestedPreview = null },
            )
        } else {
            FilePreviewRouter(
                container = container,
                server = server,
                path = "$normalizedArchivePath!${activeNested.innerPath}",
                obj = activeNested.obj,
                localFile = activeNested.extractedLocalFile,
                directUrlOverride = activeNested.extractUrl,
                onOpenVideo = onOpenVideo,
                onOpenImages = onOpenImages,
                onDismiss = { nestedPreview = null },
            )
        }
        return
    }

    fun openInnerEntry(item: OpenListObject) {
        val itemInnerPath = PathUtils.join(currentInnerPath, item.name)
        if (item.isFolder) {
            innerPathStack = innerPathStack + itemInnerPath
            return
        }

        val itemCategory = resolvePreviewCategory(item)
        val localIdx = localZipIndex
        if (localIdx != null) {
            val rawEntryName = localIdx.entryNameByInnerPath[PathUtils.normalizePath(itemInnerPath)]
            if (rawEntryName == null) {
                Toast.makeText(context, "找不到压缩包内条目：${item.name}", Toast.LENGTH_SHORT).show()
                return
            }
            if (itemCategory == FilePreviewCategory.IMAGE) {
                val pages = buildLocalComicPages(localIdx, currentInnerPath, currentImages)
                val idx = currentImages.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                if (pages.isNotEmpty()) {
                    comicStartIndex = idx
                    comicModePages = pages
                }
                return
            }
            if (isExtractingInner) return
            isExtractingInner = true
            activeAuxJob?.cancel()
            activeAuxJob = scope.launch {
                try {
                    val isCryptZip = cryptContext != null || isInsideCryptTemp(localIdx.file)
                    val extracted = withContext(Dispatchers.IO) {
                        extractLocalZipEntryToCache(
                            container = container,
                            zipIndex = localIdx,
                            rawEntryName = rawEntryName,
                            itemName = item.name,
                            cacheKey = "zip|${localIdx.file.absolutePath}|${localIdx.file.lastModified()}|$itemInnerPath",
                            isCrypt = isCryptZip,
                        )
                    }
                    if (isCryptZip) {
                        ephemeralCryptFiles.add(extracted)
                    }
                    isExtractingInner = false
                    val virtualPath = "$normalizedArchivePath!$itemInnerPath"
                    when (itemCategory) {
                        FilePreviewCategory.VIDEO -> {
                            onOpenVideo(virtualPath, item, extracted.toURI().toString())
                        }

                        FilePreviewCategory.AUDIO -> {
                            val track = AudioTrackItem(
                                id = "${server.id}|$virtualPath",
                                serverId = server.id,
                                serverName = server.displayName,
                                path = virtualPath,
                                title = item.name,
                                url = extracted.toURI().toString(),
                                headers = emptyMap(),
                                isEncrypted = cryptContext != null,
                            )
                            container.audioPlayerManager.playQueue(listOf(track), 0)
                            Toast.makeText(context, "开始播放：${item.name}", Toast.LENGTH_SHORT).show()
                        }

                        else -> {
                            nestedPreview = NestedArchivePreview(
                                innerPath = itemInnerPath,
                                obj = item,
                                extractUrl = null,
                                extractedLocalFile = extracted,
                            )
                        }
                    }
                } catch (_: CancellationException) {
                    isExtractingInner = false
                } catch (ex: Exception) {
                    isExtractingInner = false
                    val safeEntry = if (cryptContext != null) "<crypt>" else itemInnerPath
                    AppLogger.e("Archive", "Local zip extract failed for $safeEntry: ${ex.message}")
                    Toast.makeText(context, "解压条目失败：${ex.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        // Online OpenList archive entry
        val effectiveSign = item.sign.ifEmpty { archiveMeta?.sign.orEmpty() }
        val extractUrl = api.archiveExtractUrl(
            archivePath = normalizedArchivePath,
            innerPath = itemInnerPath,
            archivePass = archivePass,
            sign = effectiveSign,
            baseRawUrl = archiveMeta?.rawUrl,
        )
        val virtualPath = "$normalizedArchivePath!$itemInnerPath"

        when (itemCategory) {
            FilePreviewCategory.VIDEO -> {
                onOpenVideo(virtualPath, item, extractUrl)
            }

            FilePreviewCategory.IMAGE -> {
                val imagePairs = currentImages.map { img ->
                    val p = PathUtils.join(currentInnerPath, img.name)
                    "$normalizedArchivePath!$p" to img
                }
                val directUrls = currentImages.associate { img ->
                    val p = PathUtils.join(currentInnerPath, img.name)
                    val u = api.archiveExtractUrl(
                        archivePath = normalizedArchivePath,
                        innerPath = p,
                        archivePass = archivePass,
                        sign = img.sign.ifEmpty { archiveMeta?.sign.orEmpty() },
                        baseRawUrl = archiveMeta?.rawUrl,
                    )
                    "$normalizedArchivePath!$p" to u
                }
                val idx = currentImages.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                onOpenImages(imagePairs, idx, directUrls)
            }

            FilePreviewCategory.AUDIO -> {
                val audioItems = entries.filter { resolvePreviewCategory(it) == FilePreviewCategory.AUDIO }
                val tracks = audioItems.map { audio ->
                    val p = PathUtils.join(currentInnerPath, audio.name)
                    val u = api.archiveExtractUrl(
                        archivePath = normalizedArchivePath,
                        innerPath = p,
                        archivePass = archivePass,
                        sign = audio.sign.ifEmpty { archiveMeta?.sign.orEmpty() },
                        baseRawUrl = archiveMeta?.rawUrl,
                    )
                    AudioTrackItem(
                        id = "${server.id}|$normalizedArchivePath!$p",
                        serverId = server.id,
                        serverName = server.displayName,
                        path = "$normalizedArchivePath!$p",
                        title = audio.name,
                        url = u,
                        headers = api.authHeadersForUrl(u),
                        isEncrypted = false,
                    )
                }
                val startIdx = audioItems.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                container.audioPlayerManager.playQueue(tracks, startIdx)
                Toast.makeText(context, "开始播放：${item.name}", Toast.LENGTH_SHORT).show()
            }

            FilePreviewCategory.ARCHIVE -> {
                // Match iOS ArchiveBrowserView.swift:377 — OpenList cannot recursively browse archive-in-archive
                nestedPreview = NestedArchivePreview(
                    innerPath = itemInnerPath,
                    obj = item,
                    extractUrl = extractUrl,
                    forceFallbackDetail = true,
                )
            }

            else -> {
                nestedPreview = NestedArchivePreview(
                    innerPath = itemInnerPath,
                    obj = item,
                    extractUrl = extractUrl,
                )
            }
        }
    }

    val density = LocalDensity.current
    var topChromeHeightPx by remember { mutableIntStateOf(0) }
    val topChromeDp = with(density) {
        if (topChromeHeightPx > 0) topChromeHeightPx.toDp() else 104.dp
    }
    val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
    val readableMaxWidth = if (layoutInfo.isTabletOrWide) 860.dp else Dp.Unspecified
    val modeLabel = if (localZipIndex != null) "本地 ZIP 解析" else "压缩包在线浏览"
    val showFloatingBreadcrumb = !isLoading && errorMessage == null && entries.isNotEmpty()

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box(modifier = Modifier.fillMaxSize()) {
                AmbientGlassBackground()

                when {
                    isLoading -> {
                        PreviewLoadingView(
                            message = loadingMessage,
                            topPadding = topChromeDp,
                        )
                    }

                    errorMessage != null -> {
                        PreviewErrorView(
                            title = "无法浏览压缩包",
                            message = errorMessage ?: "未知错误",
                            topPadding = topChromeDp,
                            onRetry = {
                                forceRefresh = true
                                refreshNonce += 1
                            },
                            secondaryActionLabel = when {
                                archiveMeta?.encrypted == true -> "输入解压密码"
                                isZipLikeExt && localZipIndex == null && !preferLocalDownload -> "下载并本地解析"
                                else -> "用外部应用打开"
                            },
                            onSecondaryAction = when {
                                archiveMeta?.encrypted == true -> {
                                    {
                                        passwordInput = archivePass
                                        showPasswordDialog = true
                                    }
                                }

                                isZipLikeExt && localZipIndex == null && !preferLocalDownload -> {
                                    { preferLocalDownload = true }
                                }

                                else -> {
                                    {
                                        activeAuxJob?.cancel()
                                        activeAuxJob = scope.launch {
                                            try {
                                                Toast.makeText(context, "正在准备外部打开…", Toast.LENGTH_SHORT).show()
                                                val file = downloadArchiveToLocalCache(forExternalExport = true)
                                                openLocalFileExternally(context, container, file, obj.name)
                                            } catch (_: CancellationException) {
                                                // User cancelled
                                            } catch (ex: Exception) {
                                                Toast.makeText(
                                                    context,
                                                    "准备文件失败：${ex.message ?: "未知错误"}",
                                                    Toast.LENGTH_LONG,
                                                ).show()
                                            }
                                        }
                                    }
                                }
                            },
                            tertiaryActionLabel = if (localFile == null) "加入离线下载" else null,
                            onTertiaryAction = if (localFile == null) {
                                {
                                    container.offlineManager.enqueue(server, normalizedArchivePath, obj)
                                    Toast.makeText(context, "已加入离线下载队列", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                null
                            },
                        )
                    }

                    entries.isEmpty() -> {
                        PreviewErrorView(
                            title = "目录为空",
                            message = "该压缩包路径下没有文件。",
                            topPadding = topChromeDp,
                            onRetry = {
                                forceRefresh = true
                                refreshNonce += 1
                            },
                        )
                    }

                    else -> {
                        val comment = archiveMeta?.comment?.trim().orEmpty()
                        val localIdx = localZipIndex
                        val hasMetaCard = (comment.isNotEmpty() && currentInnerPath == "/") ||
                            (localIdx != null && localIdx.skippedUnsafeCount > 0 && currentInnerPath == "/") ||
                            currentImages.isNotEmpty()

                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = horizontalPad,
                                end = horizontalPad,
                                top = topChromeDp + 10.dp,
                                bottom = 28.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            // Comment, Zip Slip notice, or Comic Mode launch card
                            if (hasMetaCard) {
                                item(key = "archive_meta") {
                                    ReadableContentContainer(maxWidth = readableMaxWidth) {
                                        GlassCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 18.dp,
                                        ) {
                                            Column(modifier = Modifier.fillMaxWidth()) {
                                                if (comment.isNotEmpty() && currentInnerPath == "/") {
                                                    Text(
                                                        text = comment,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = colors.secondaryLabel,
                                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                                    )
                                                }

                                                if (localIdx != null && localIdx.skippedUnsafeCount > 0 && currentInnerPath == "/") {
                                                    if (comment.isNotEmpty()) {
                                                        IosHairlineDivider(startIndent = 14.dp)
                                                    }
                                                    Text(
                                                        text = "安全提示：已自动拦截 ${localIdx.skippedUnsafeCount} 个含非法越界路径（Zip Slip）的条目。",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.warning,
                                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                                    )
                                                }

                                                if (currentImages.isNotEmpty()) {
                                                    if ((comment.isNotEmpty() || (localIdx != null && localIdx.skippedUnsafeCount > 0)) && currentInnerPath == "/") {
                                                        IosHairlineDivider(startIndent = 14.dp)
                                                    }
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clickable {
                                                                comicStartIndex = 0
                                                                comicModePages = if (localIdx != null) {
                                                                    buildLocalComicPages(localIdx, currentInnerPath, currentImages)
                                                                } else {
                                                                    buildComicPages(
                                                                        api = api,
                                                                        archivePath = normalizedArchivePath,
                                                                        innerDir = currentInnerPath,
                                                                        images = currentImages,
                                                                        archivePass = archivePass,
                                                                        meta = archiveMeta,
                                                                    )
                                                                }
                                                            }
                                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.AutoStories,
                                                            contentDescription = null,
                                                            tint = colors.accent,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                        Text(
                                                            text = "漫画模式阅读（共 ${currentImages.size} 张图片）",
                                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                            color = colors.accent,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                        Icon(
                                                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                                            contentDescription = null,
                                                            tint = colors.accent.copy(alpha = 0.7f),
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Translucent Liquid Glass Inset-Grouped entries list
                            item(key = "archive_entries") {
                                ReadableContentContainer(maxWidth = readableMaxWidth) {
                                    IosGroupedSection(title = "压缩包内容（${entries.size} 项）") {
                                        entries.forEachIndexed { index, item ->
                                            ArchiveEntryRow(
                                                item = item,
                                                onClick = { openInnerEntry(item) },
                                            )
                                            if (index < entries.lastIndex) {
                                                IosHairlineDivider(startIndent = 58.dp)
                                            }
                                        }
                                    }
                                }
                            }

                            item(key = "archive_nav_spacer") {
                                Spacer(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars))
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
                    .onSizeChanged { size -> topChromeHeightPx = size.height },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PreviewTopBar(
                    title = if (currentInnerPath == "/") obj.name else PathUtils.lastPathComponent(currentInnerPath),
                    subtitle = if (currentInnerPath == "/") {
                        "$modeLabel · 共 ${entries.size} 项"
                    } else {
                        currentInnerPath
                    },
                    isEncrypted = cryptContext != null || archiveMeta?.encrypted == true,
                    onDismiss = {
                        if (innerPathStack.size > 1) {
                            innerPathStack = innerPathStack.dropLast(1)
                        } else {
                            activeAuxJob?.cancel()
                            onDismiss()
                        }
                    },
                ) {
                    if ((archiveMeta?.encrypted == true || archivePass.isNotEmpty()) && localZipIndex == null) {
                        IconButton(
                            onClick = {
                                passwordInput = archivePass
                                showPasswordDialog = true
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = "输入或修改解压密码",
                                tint = colors.warning,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            forceRefresh = true
                            if (localZipIndex != null) localZipIndex = null
                            refreshNonce += 1
                        },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新",
                            tint = colors.accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                // Floating Liquid Glass breadcrumb & charset capsule refracting scrolling entries
                if (showFloatingBreadcrumb) {
                    val localIdx = localZipIndex
                    ReadableContentContainer(
                        maxWidth = readableMaxWidth,
                        modifier = Modifier.padding(horizontal = horizontalPad, vertical = 8.dp),
                    ) {
                        GlassCapsule(
                            modifier = Modifier.fillMaxWidth(),
                            chromaticAberration = true,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderZip,
                                contentDescription = null,
                                tint = colors.warning,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = currentInnerPath,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (localIdx != null) {
                                Text(
                                    text = localIdx.charset.name(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = colors.teal,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.teal.copy(alpha = 0.14f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                            if (innerPathStack.size > 1) {
                                GlassPill(
                                    onClick = { innerPathStack = innerPathStack.dropLast(1) },
                                    tint = colors.accent,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = "返回上级",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.accent,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Extraction overlay when extracting a single file from a local ZIP
            androidx.compose.animation.AnimatedVisibility(
                visible = isExtractingInner,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center),
            ) {
                GlassCapsule(chromaticAberration = true) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "正在解压所选文件…",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.label,
                    )
                }
            }
        },
    )

    if (showPasswordDialog) {
        AlertDialog(
            onDismissRequest = { showPasswordDialog = false },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.accent,
                )
            },
            title = { Text("输入压缩包解压密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!passwordHint.isNullOrBlank()) {
                        Text(
                            text = passwordHint ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryLabel,
                        )
                    }
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text("解压密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        archivePass = passwordInput
                        showPasswordDialog = false
                        archiveMeta = null
                        forceRefresh = true
                        refreshNonce += 1
                    },
                ) {
                    Text("确定", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showPasswordDialog = false
                        if (entries.isEmpty()) {
                            onDismiss()
                        }
                    },
                ) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }
}

@Composable
private fun ArchiveEntryRow(
    item: OpenListObject,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val (icon, tint) = archiveItemIconAndTint(item, colors)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val metaText = buildString {
                if (!item.isFolder && item.size > 0L) {
                    append(Formatters.formatBytes(item.size))
                } else if (item.isFolder) {
                    append("文件夹")
                }
                val ts = item.modifiedEpochMs
                if (ts > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append(Formatters.formatDate(ts))
                }
            }
            if (metaText.isNotEmpty()) {
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (item.isFolder) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.tertiaryLabel,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun archiveItemIconAndTint(
    item: OpenListObject,
    colors: com.openlist.android.ui.theme.OpenListColors,
): Pair<ImageVector, Color> = when (resolvePreviewCategory(item)) {
    FilePreviewCategory.FOLDER -> Icons.Rounded.Folder to colors.accent
    FilePreviewCategory.VIDEO -> Icons.Rounded.Movie to colors.purple
    FilePreviewCategory.IMAGE -> Icons.Rounded.Image to colors.success
    FilePreviewCategory.AUDIO -> Icons.Rounded.MusicNote to colors.warning
    FilePreviewCategory.PDF -> Icons.Rounded.PictureAsPdf to colors.danger
    FilePreviewCategory.CODE -> Icons.Rounded.Code to colors.teal
    FilePreviewCategory.TEXT -> Icons.Rounded.Description to colors.accent
    FilePreviewCategory.WEB -> Icons.Rounded.Language to colors.teal
    FilePreviewCategory.ARCHIVE -> Icons.Rounded.FolderZip to colors.warning
    else -> Icons.Rounded.InsertDriveFile to colors.secondaryLabel
}

private fun buildComicPages(
    api: com.openlist.android.data.network.OpenListApi,
    archivePath: String,
    innerDir: String,
    images: List<OpenListObject>,
    archivePass: String,
    meta: ArchiveMetaResponse?,
): List<ComicPageItem> = images.map { img ->
    val innerPath = PathUtils.join(innerDir, img.name)
    val url = api.archiveExtractUrl(
        archivePath = archivePath,
        innerPath = innerPath,
        archivePass = archivePass,
        sign = img.sign.ifEmpty { meta?.sign.orEmpty() },
        baseRawUrl = meta?.rawUrl,
    )
    ComicPageItem(name = img.name, innerPath = innerPath, url = url)
}

private fun buildLocalComicPages(
    zipIndex: LocalZipIndex,
    innerDir: String,
    images: List<OpenListObject>,
): List<ComicPageItem> = images.mapNotNull { img ->
    val innerPath = PathUtils.normalizePath(PathUtils.join(innerDir, img.name))
    val rawEntry = zipIndex.entryNameByInnerPath[innerPath] ?: return@mapNotNull null
    ComicPageItem(
        name = img.name,
        innerPath = innerPath,
        url = "zip://${zipIndex.file.absolutePath}!$innerPath",
        localZipFile = zipIndex.file,
        localEntryName = rawEntry,
        localCharset = zipIndex.charset,
    )
}

private fun extractNodesFromMetaTree(
    roots: List<ArchiveContentNode>,
    innerPath: String,
): List<OpenListObject> {
    val normalized = PathUtils.normalizePath(innerPath)
    if (normalized == "/") {
        return roots.map { it.toObject() }
    }
    val segments = normalized.removePrefix("/").split('/').filter { it.isNotEmpty() }
    var currentNodes = roots
    for (seg in segments) {
        val next = currentNodes.firstOrNull { it.isDir && it.name == seg } ?: return emptyList()
        currentNodes = next.safeChildren
    }
    return currentNodes.map { it.toObject() }
}

private fun naturalSortKey(name: String): String {
    val regex = Regex("\\d+")
    return regex.replace(name.lowercase(Locale.ROOT)) { match ->
        match.value.padStart(10, '0')
    }
}

// -----------------------------------------------------------------------------
// Local ZIP / CBZ Parser (UTF-8 + GB18030/GBK fallback, Zip Slip protection)
// -----------------------------------------------------------------------------

private fun isZipMagic(file: File): Boolean {
    if (!file.exists() || !file.isFile || file.length() < 4L) return false
    return runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(4)
            val read = input.read(header)
            read == 4 &&
                header[0] == 0x50.toByte() && // 'P'
                header[1] == 0x4B.toByte() && // 'K'
                (header[2] == 0x03.toByte() || header[2] == 0x05.toByte() || header[2] == 0x07.toByte())
        }
    }.getOrDefault(false)
}

private fun openZipWithCharset(file: File, charset: Charset): ZipFile {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        ZipFile(file, charset)
    } else {
        ZipFile(file)
    }
}

/**
 * Sanitizes a raw ZIP entry path against Zip Slip (`../`, drive letters, null bytes, backslashes).
 * Returns null if the entry is unsafe or macOS resource-fork metadata.
 */
private fun sanitizeZipEntryPath(rawName: String): Pair<List<String>, Boolean>? {
    if (rawName.isEmpty() || rawName.indexOf('\u0000') >= 0) return null
    val unified = rawName.replace('\\', '/')
    if (unified.startsWith("/") || (unified.length >= 2 && unified[1] == ':')) return null
    val isExplicitDir = unified.endsWith("/")
    val parts = unified.split('/').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null
    for (seg in parts) {
        if (seg == ".." || seg == "." || seg.contains('\u0000')) return null
    }
    // Hide macOS Finder resource forks
    if (parts.first() == "__MACOSX" || parts.last() == ".DS_Store" || parts.last().startsWith("._")) {
        return null
    }
    return parts to isExplicitDir
}

private fun parseLocalZipIndex(file: File): LocalZipIndex {
    val gbkCharset = runCatching { Charset.forName("GB18030") }
        .getOrElse { runCatching { Charset.forName("GBK") }.getOrDefault(StandardCharsets.UTF_8) }

    var selectedCharset: Charset = StandardCharsets.UTF_8
    var zip: ZipFile = try {
        val utf8Zip = openZipWithCharset(file, StandardCharsets.UTF_8)
        val hasReplacement = runCatching {
            val en = utf8Zip.entries()
            var bad = false
            var checked = 0
            while (en.hasMoreElements() && checked < 500) {
                val e = en.nextElement()
                if (e.name.contains('\uFFFD')) {
                    bad = true
                    break
                }
                checked++
            }
            bad
        }.getOrDefault(true)
        if (hasReplacement && gbkCharset != StandardCharsets.UTF_8) {
            runCatching { utf8Zip.close() }
            selectedCharset = gbkCharset
            openZipWithCharset(file, gbkCharset)
        } else {
            utf8Zip
        }
    } catch (_: IllegalArgumentException) {
        selectedCharset = gbkCharset
        openZipWithCharset(file, gbkCharset)
    }

    val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    val dirChildren = LinkedHashMap<String, LinkedHashMap<String, OpenListObject>>()
    val entryMap = HashMap<String, String>()
    var skippedUnsafe = 0
    var entryCount = 0

    zip.use { zf ->
        val enumeration = zf.entries()
        while (enumeration.hasMoreElements() && entryCount < MAX_LOCAL_ZIP_ENTRIES) {
            val entry: ZipEntry = enumeration.nextElement()
            entryCount++
            val rawName = entry.name
            val sanitized = sanitizeZipEntryPath(rawName)
            if (sanitized == null) {
                if (rawName.contains("..") || rawName.startsWith("/") || rawName.startsWith("\\")) {
                    skippedUnsafe++
                }
                continue
            }
            val (segments, isExplicitDir) = sanitized
            val isDir = entry.isDirectory || isExplicitDir

            // Ensure all parent directory nodes exist in the virtual directory tree
            var currentDir = "/"
            for (i in 0 until segments.lastIndex) {
                val dirName = segments[i]
                val bucket = dirChildren.getOrPut(currentDir) { LinkedHashMap() }
                if (!bucket.containsKey("D|$dirName")) {
                    bucket["D|$dirName"] = OpenListObject(
                        name = dirName,
                        size = 0L,
                        isDir = true,
                        type = 1,
                    )
                }
                currentDir = PathUtils.join(currentDir, dirName)
            }

            val leafName = segments.last()
            val modifiedStr = if (entry.time > 0L) isoFmt.format(Date(entry.time)) else ""
            val leafBucket = dirChildren.getOrPut(currentDir) { LinkedHashMap() }
            if (isDir) {
                if (!leafBucket.containsKey("D|$leafName")) {
                    leafBucket["D|$leafName"] = OpenListObject(
                        name = leafName,
                        size = 0L,
                        isDir = true,
                        modified = modifiedStr,
                        type = 1,
                    )
                }
                dirChildren.getOrPut(PathUtils.join(currentDir, leafName)) { LinkedHashMap() }
            } else {
                val safeSize = entry.size.coerceAtLeast(0L)
                leafBucket["F|$leafName"] = OpenListObject(
                    name = leafName,
                    size = safeSize,
                    isDir = false,
                    modified = modifiedStr,
                    type = 0,
                )
                val innerPath = PathUtils.normalizePath(PathUtils.join(currentDir, leafName))
                entryMap[innerPath] = rawName
            }
        }
    }

    val sortedDirs = dirChildren.mapValues { (_, childMap) ->
        childMap.values.sortedWith(
            compareByDescending<OpenListObject> { it.isFolder }
                .thenBy { naturalSortKey(it.name) },
        )
    }

    return LocalZipIndex(
        file = file,
        charset = selectedCharset,
        dirs = sortedDirs,
        entryNameByInnerPath = entryMap,
        skippedUnsafeCount = skippedUnsafe,
    )
}

private fun readBoundedStream(input: InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        total += n
        if (total > maxBytes) {
            throw IllegalStateException("压缩包内单文件超过安全大小限制（${Formatters.formatBytes(maxBytes)}）")
        }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private fun extractLocalZipEntryToCache(
    container: AppContainer,
    zipIndex: LocalZipIndex,
    rawEntryName: String,
    itemName: String,
    cacheKey: String,
    isCrypt: Boolean = false,
): File {
    val sanitized = sanitizeZipEntryPath(rawEntryName)
        ?: throw SecurityException("拦截到不安全的压缩包路径：$rawEntryName")
    if (sanitized.second) {
        throw IllegalArgumentException("无法解压目录条目")
    }
    val ext = PathUtils.fileExtension(itemName).lowercase(Locale.ROOT)
    if (!isCrypt) {
        container.previewFileCache.existingFile(cacheKey, ext)?.let { return it }
    }

    val target = if (isCrypt) {
        container.previewFileCache.createEphemeralCryptFile(itemName)
    } else {
        container.previewFileCache.targetFile(cacheKey, ext)
    }
    val parentCanon = target.parentFile?.canonicalFile
        ?: throw IllegalStateException("无效缓存目录")
    if (!target.canonicalFile.path.startsWith(parentCanon.path + File.separator)) {
        throw SecurityException("目标缓存路径越界")
    }

    val tmp = File(parentCanon, "${target.name}.part")
    openZipWithCharset(zipIndex.file, zipIndex.charset).use { zf ->
        val entry = zf.getEntry(rawEntryName)
            ?: throw IllegalStateException("压缩包中找不到条目：$itemName")
        if (entry.size > MAX_LOCAL_ZIP_EXTRACT_BYTES) {
            throw IllegalStateException("单文件过大（超过 ${Formatters.formatBytes(MAX_LOCAL_ZIP_EXTRACT_BYTES)}）")
        }
        try {
            zf.getInputStream(entry).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_LOCAL_ZIP_EXTRACT_BYTES) {
                            throw IllegalStateException("解压内容超过安全上限（${Formatters.formatBytes(MAX_LOCAL_ZIP_EXTRACT_BYTES)}）")
                        }
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (ex: Throwable) {
            runCatching { tmp.delete() }
            if (isCrypt) {
                container.previewFileCache.deleteEphemeralFile(target)
            }
            throw ex
        }
    }
    return target
}

// -----------------------------------------------------------------------------
// Comic Mode Reader (Horizontal Paged Zoomable <-> Vertical Webtoon Scroll)
// -----------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ArchiveComicReaderScreen(
    container: AppContainer,
    server: ServerConfig,
    title: String,
    pages: List<ComicPageItem>,
    startIndex: Int = 0,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val scope = rememberCoroutineScope()
    val safeStart = startIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))

    var currentIndex by remember(pages) { mutableIntStateOf(safeStart) }
    var showHud by remember { mutableStateOf(true) }
    var verticalMode by remember { mutableStateOf(false) }

    BackHandler(onBack = onDismiss)

    val pagerState = rememberPagerState(
        initialPage = safeStart,
        pageCount = { pages.size },
    )
    val webtoonListState = rememberLazyListState(initialFirstVisibleItemIndex = safeStart)

    if (!verticalMode) {
        LaunchedEffect(pagerState.currentPage) {
            currentIndex = pagerState.currentPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        }
    } else {
        val visibleIdx by remember {
            derivedStateOf {
                webtoonListState.firstVisibleItemIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
            }
        }
        LaunchedEffect(visibleIdx) {
            currentIndex = visibleIdx
        }
    }

    LaunchedEffect(verticalMode) {
        val target = currentIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        if (verticalMode) {
            webtoonListState.scrollToItem(target)
        } else {
            pagerState.scrollToPage(target)
        }
    }

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                if (verticalMode) {
                    val comicMaxPageWidth = if (layoutInfo.isTabletOrWide) 840.dp else Dp.Unspecified
                    LazyColumn(
                        state = webtoonListState,
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(pages, key = { idx, item -> "${idx}_${item.url}" }) { _, page ->
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = if (comicMaxPageWidth != Dp.Unspecified) {
                                        Modifier
                                            .widthIn(max = comicMaxPageWidth)
                                            .fillMaxWidth()
                                    } else {
                                        Modifier.fillMaxWidth()
                                    },
                                ) {
                                    ComicPageView(
                                        container = container,
                                        server = server,
                                        page = page,
                                        zoomable = false,
                                        onSingleTap = { showHud = !showHud },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        beyondViewportPageCount = 1,
                    ) { idx ->
                        ComicPageView(
                            container = container,
                            server = server,
                            page = pages[idx],
                            zoomable = true,
                            onSingleTap = { showHud = !showHud },
                        )
                    }
                }
            }
        },
        overlay = {
            // Top Liquid Glass HUD matching iOS ArchiveComicReaderView
            androidx.compose.animation.AnimatedVisibility(
                visible = showHud,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassCircle(
                        size = 40.dp,
                        tint = Color.Black,
                        clear = true,
                        onClick = onDismiss,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    GlassCapsule(
                        tint = Color.Black,
                        clear = true,
                        chromaticAberration = true,
                        modifier = Modifier.weight(1f, fill = false),
                    ) {
                        Text(
                            text = "$title · ${currentIndex + 1}/${pages.size}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    GlassCircle(
                        size = 40.dp,
                        tint = Color.Black,
                        clear = true,
                        onClick = { verticalMode = !verticalMode },
                    ) {
                        Icon(
                            imageVector = if (verticalMode) Icons.Rounded.ViewCarousel else Icons.Rounded.ViewAgenda,
                            contentDescription = if (verticalMode) "横向翻页模式" else "条漫竖向滚动",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Bottom Liquid Glass HUD with page jump slider
            androidx.compose.animation.AnimatedVisibility(
                visible = showHud && pages.size > 1,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                ReadableContentContainer(
                    maxWidth = if (layoutInfo.isTabletOrWide) 640.dp else Dp.Unspecified,
                ) {
                    GlassFloatingBar(
                        shape = RoundedCornerShape(22.dp),
                        tint = Color.Black,
                        chromaticAberration = true,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (verticalMode) "条漫模式" else "翻页模式",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.82f),
                                )
                                Text(
                                    text = "第 ${currentIndex + 1} / ${pages.size} 页",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = Color.White,
                                )
                            }
                            Slider(
                                value = currentIndex.toFloat(),
                                onValueChange = { raw ->
                                    val target = raw.toInt().coerceIn(0, pages.lastIndex)
                                    if (target != currentIndex) {
                                        currentIndex = target
                                        scope.launch {
                                            if (verticalMode) {
                                                webtoonListState.scrollToItem(target)
                                            } else {
                                                pagerState.scrollToPage(target)
                                            }
                                        }
                                    }
                                },
                                valueRange = 0f..pages.lastIndex.toFloat().coerceAtLeast(1f),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = colors.accent,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                                ),
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun ComicPageView(
    container: AppContainer,
    server: ServerConfig,
    page: ComicPageItem,
    zoomable: Boolean,
    onSingleTap: () -> Unit,
) {
    val cacheKey = page.url
    var bitmap by remember(cacheKey) { mutableStateOf(ComicPageBitmapCache.get(cacheKey)) }
    var failed by remember(cacheKey) { mutableStateOf(false) }
    var reloadNonce by remember(cacheKey) { mutableIntStateOf(0) }

    var scale by remember(cacheKey) { mutableFloatStateOf(1f) }
    var offset by remember(cacheKey) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(cacheKey, reloadNonce) {
        if (bitmap != null && !bitmap!!.isRecycled) return@LaunchedEffect
        failed = false
        try {
            val data: ByteArray = if (page.localZipFile != null && page.localEntryName != null) {
                withContext(Dispatchers.IO) {
                    val charset = page.localCharset ?: StandardCharsets.UTF_8
                    openZipWithCharset(page.localZipFile, charset).use { zf ->
                        val entry = zf.getEntry(page.localEntryName)
                            ?: throw IllegalStateException("找不到页面条目")
                        zf.getInputStream(entry).use { input ->
                            readBoundedStream(input, MAX_LOCAL_ZIP_COMIC_PAGE_BYTES)
                        }
                    }
                }
            } else {
                val api = container.appState.api(server)
                api.downloadData(page.url, maxBytes = MAX_LOCAL_ZIP_COMIC_PAGE_BYTES)
            }
            val decoded = withContext(Dispatchers.Default) {
                try {
                    decodeDownsampledBitmap(data, maxDimension = 2200)
                } catch (_: OutOfMemoryError) {
                    ComicPageBitmapCache.trimHalf()
                    decodeDownsampledBitmap(data, maxDimension = 1400)
                }
            }
            if (decoded != null) {
                ComicPageBitmapCache.put(cacheKey, decoded)
                bitmap = decoded
            } else {
                failed = true
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            AppLogger.w("Comic", "Failed loading comic page: ${ex.message}")
            failed = true
        }
    }

    val bmp = bitmap
    when {
        bmp != null && !bmp.isRecycled -> {
            if (zoomable) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(cacheKey) {
                            detectTapGestures(
                                onTap = { onSingleTap() },
                                onDoubleTap = {
                                    if (scale > 1.2f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.4f
                                    }
                                },
                            )
                        }
                        .pointerInput(cacheKey) {
                            // Supports 2-finger pinch-to-zoom starting from 1.0x while leaving
                            // 1-finger horizontal swipes unconsumed for HorizontalPager at 1.0x
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                do {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    val isPinching = pressedCount >= 2 && kotlin.math.abs(zoomChange - 1f) > 0.002f
                                    if (isPinching || scale > 1.02f) {
                                        val nextScale = (scale * zoomChange).coerceIn(1f, 4.5f)
                                        scale = nextScale
                                        offset = if (nextScale > 1.02f) {
                                            Offset(
                                                x = (offset.x + panChange.x).coerceIn(-1600f, 1600f),
                                                y = (offset.y + panChange.y).coerceIn(-2200f, 2200f),
                                            )
                                        } else {
                                            Offset.Zero
                                        }
                                        event.changes.forEach { change ->
                                            if (change.positionChanged()) {
                                                change.consume()
                                            }
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                }
            } else {
                val ratio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.25f, 4f)
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio)
                        .clickable(onClick = onSingleTap),
                )
            }
        }

        failed -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clickable(onClick = onSingleTap),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = Color(0xFFFFD60A),
                    )
                    Text(
                        text = "页面加载失败",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                    GlassButton(
                        onClick = {
                            failed = false
                            reloadNonce += 1
                        },
                        prominent = false,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "重试",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
            }
        }

        else -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .clickable(onClick = onSingleTap),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}

private fun decodeDownsampledBitmap(bytes: ByteArray, maxDimension: Int): Bitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    while (bounds.outWidth / sampleSize > maxDimension || bounds.outHeight / sampleSize > maxDimension) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
}
