package com.openlist.android.ui.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.ArchiveContentNode
import com.openlist.android.core.model.ArchiveMetaResponse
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
import com.openlist.android.ui.theme.FloatingGlassCapsule
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private data class NestedArchivePreview(
    val innerPath: String,
    val obj: OpenListObject,
    val extractUrl: String,
)

data class ComicPageItem(
    val name: String,
    val innerPath: String,
    val url: String,
)

private object ComicPageBitmapCache {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun get(url: String): Bitmap? = cache.get(url)?.takeIf { !it.isRecycled }

    fun put(url: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(url, bitmap)
        }
    }
}

@Composable
internal fun ArchiveBrowserScreen(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    onOpenVideo: (path: String, obj: OpenListObject, directUrl: String?) -> Unit,
    onOpenImages: (images: List<Pair<String, OpenListObject>>, index: Int, directUrls: Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val api = remember(server.id, server.baseUrlString) { container.appState.api(server) }
    val normalizedArchivePath = remember(path) { PathUtils.normalizePath(path) }
    val folderPassword = remember(server.id, normalizedArchivePath) {
        container.appState.folderPassword(server.id, normalizedArchivePath)
    }

    var archiveMeta by remember(normalizedArchivePath) { mutableStateOf<ArchiveMetaResponse?>(null) }
    var innerPathStack by remember(normalizedArchivePath) { mutableStateOf(listOf("/")) }
    val currentInnerPath = innerPathStack.lastOrNull() ?: "/"

    var entries by remember { mutableStateOf<List<OpenListObject>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var archivePass by remember(normalizedArchivePath) { mutableStateOf("") }
    var showPasswordDialog by remember { mutableStateOf(false) }
    var passwordInput by remember { mutableStateOf("") }
    var passwordHint by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var forceRefresh by remember { mutableStateOf(false) }

    var nestedPreview by remember { mutableStateOf<NestedArchivePreview?>(null) }
    var comicModePages by remember { mutableStateOf<List<ComicPageItem>?>(null) }
    var comicStartIndex by remember { mutableIntStateOf(0) }
    var autoComicTriggered by remember(normalizedArchivePath) { mutableStateOf(false) }

    // Nested back navigation
    BackHandler(enabled = nestedPreview != null || comicModePages != null || innerPathStack.size > 1) {
        when {
            nestedPreview != null -> nestedPreview = null
            comicModePages != null -> comicModePages = null
            innerPathStack.size > 1 -> innerPathStack = innerPathStack.dropLast(1)
        }
    }

    // Load archive metadata + current directory entries
    LaunchedEffect(normalizedArchivePath, currentInnerPath, archivePass, refreshNonce) {
        isLoading = true
        errorMessage = null
        try {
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
                    if (treeFallback.isNotEmpty() || meta.safeContent.isNotEmpty()) {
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
                sorted.all { it.isImage }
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
        } catch (ex: OpenListApiError.ArchivePasswordRequired) {
            isLoading = false
            forceRefresh = false
            passwordHint = ex.message
            showPasswordDialog = true
        } catch (ex: Exception) {
            AppLogger.e("Archive", "Failed loading archive $normalizedArchivePath ($currentInnerPath): ${ex.message}")
            isLoading = false
            forceRefresh = false
            errorMessage = ex.message ?: "压缩包加载失败"
        }
    }

    val currentImages = remember(entries) { entries.filter { it.isImage } }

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

    // Nested FilePreviewRouter overlay for inner documents/text/pdf/web
    val activeNested = nestedPreview
    if (activeNested != null) {
        FilePreviewRouter(
            container = container,
            server = server,
            path = "$normalizedArchivePath!${activeNested.innerPath}",
            obj = activeNested.obj,
            localFile = null,
            directUrlOverride = activeNested.extractUrl,
            onOpenVideo = onOpenVideo,
            onOpenImages = onOpenImages,
            onDismiss = { nestedPreview = null },
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        Column(modifier = Modifier.fillMaxSize()) {
            PreviewTopBar(
                title = if (currentInnerPath == "/") obj.name else PathUtils.lastPathComponent(currentInnerPath),
                subtitle = if (currentInnerPath == "/") {
                    "压缩包在线浏览 · 共 ${entries.size} 项"
                } else {
                    currentInnerPath
                },
                onDismiss = {
                    if (innerPathStack.size > 1) {
                        innerPathStack = innerPathStack.dropLast(1)
                    } else {
                        onDismiss()
                    }
                },
            ) {
                if (currentImages.isNotEmpty() && !isLoading) {
                    TextButton(
                        onClick = {
                            comicStartIndex = 0
                            comicModePages = buildComicPages(
                                api = api,
                                archivePath = normalizedArchivePath,
                                innerDir = currentInnerPath,
                                images = currentImages,
                                archivePass = archivePass,
                                meta = archiveMeta,
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoStories,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = " 漫画模式阅读",
                            color = colors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                IconButton(
                    onClick = {
                        forceRefresh = true
                        refreshNonce += 1
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "刷新",
                        tint = colors.accent,
                    )
                }
            }

            // Inner directory breadcrumb bar when navigated deeper than root
            if (innerPathStack.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.cardBackground.copy(alpha = 0.85f))
                        .clickable { innerPathStack = innerPathStack.dropLast(1) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回上一级",
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "返回上一级",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.accent,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = currentInnerPath,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
            }

            // Optional archive comment header
            val comment = archiveMeta?.comment?.trim().orEmpty()
            if (comment.isNotEmpty() && currentInnerPath == "/" && !isLoading) {
                Text(
                    text = comment,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryLabel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.cardBackground.copy(alpha = 0.72f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars),
            ) {
                when {
                    isLoading -> {
                        PreviewLoadingView(message = "正在读取压缩包目录…")
                    }

                    errorMessage != null -> {
                        PreviewErrorView(
                            title = "无法在线浏览压缩包",
                            message = errorMessage ?: "未知错误",
                            onRetry = {
                                forceRefresh = true
                                refreshNonce += 1
                            },
                            secondaryActionLabel = if (archiveMeta?.encrypted == true) "输入解压密码" else null,
                            onSecondaryAction = if (archiveMeta?.encrypted == true) {
                                { showPasswordDialog = true }
                            } else {
                                null
                            },
                        )
                    }

                    entries.isEmpty() -> {
                        PreviewErrorView(
                            title = "目录为空",
                            message = "该压缩包路径下没有文件。",
                            onRetry = {
                                forceRefresh = true
                                refreshNonce += 1
                            },
                        )
                    }

                    else -> {
                        val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
                        val readableMaxWidth = if (layoutInfo.isTabletOrWide) 860.dp else Dp.Unspecified

                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 14.dp),
                        ) {
                            item {
                                ReadableContentContainer(maxWidth = readableMaxWidth) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(colors.cardBackground),
                                    ) {
                                        entries.forEachIndexed { index, item ->
                                            val itemInnerPath = PathUtils.join(currentInnerPath, item.name)
                                            ArchiveEntryRow(
                                                item = item,
                                                onClick = {
                                                    if (item.isFolder) {
                                                        innerPathStack = innerPathStack + itemInnerPath
                                                    } else {
                                                        val effectiveSign = item.sign.ifEmpty { archiveMeta?.sign.orEmpty() }
                                                        val extractUrl = api.archiveExtractUrl(
                                                            archivePath = normalizedArchivePath,
                                                            innerPath = itemInnerPath,
                                                            archivePass = archivePass,
                                                            sign = effectiveSign,
                                                            baseRawUrl = archiveMeta?.rawUrl,
                                                        )
                                                        val virtualPath = "$normalizedArchivePath!$itemInnerPath"

                                                        when (item.category) {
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
                                                                val audioItems = entries.filter { it.isAudio }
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

                                                            else -> {
                                                                nestedPreview = NestedArchivePreview(
                                                                    innerPath = itemInnerPath,
                                                                    obj = item,
                                                                    extractUrl = extractUrl,
                                                                )
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                            if (index < entries.lastIndex) {
                                                IosHairlineDivider(startIndent = 56.dp)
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

    if (showPasswordDialog) {
        AlertDialog(
            onDismissRequest = { showPasswordDialog = false },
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
                .clip(RoundedCornerShape(8.dp))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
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
): Pair<ImageVector, Color> = when (item.category) {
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
        val next = currentNodes.firstOrNull { it.name == seg } ?: return emptyList()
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
                                url = page.url,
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
                    url = pages[idx].url,
                    zoomable = true,
                    onSingleTap = { showHud = !showHud },
                )
            }
        }

        // Top HUD
        AnimatedVisibility(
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
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }

                FloatingGlassCapsule(
                    tint = Color.Black,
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

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .clickable { verticalMode = !verticalMode },
                    contentAlignment = Alignment.Center,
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

        // Bottom HUD with page jump slider
        AnimatedVisibility(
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (verticalMode) "条漫模式" else "翻页模式",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.78f),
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
                            inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun ComicPageView(
    container: AppContainer,
    server: ServerConfig,
    url: String,
    zoomable: Boolean,
    onSingleTap: () -> Unit,
) {
    var bitmap by remember(url) { mutableStateOf(ComicPageBitmapCache.get(url)) }
    var failed by remember(url) { mutableStateOf(false) }
    var reloadNonce by remember(url) { mutableIntStateOf(0) }

    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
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
    }

    LaunchedEffect(url, reloadNonce) {
        if (bitmap != null && !bitmap!!.isRecycled) return@LaunchedEffect
        failed = false
        try {
            val api = container.appState.api(server)
            val data = api.downloadData(url, maxBytes = 32L * 1024L * 1024L)
            val decoded = withContext(Dispatchers.Default) {
                decodeDownsampledBitmap(data, maxDimension = 2200)
            }
            if (decoded != null) {
                ComicPageBitmapCache.put(url, decoded)
                bitmap = decoded
            } else {
                failed = true
            }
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
                        .pointerInput(url) {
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
                        .then(
                            if (scale > 1.02f) {
                                Modifier.transformable(state = transformState)
                            } else {
                                Modifier
                            },
                        ),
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
                    Button(
                        onClick = {
                            failed = false
                            reloadNonce += 1
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White.copy(alpha = 0.18f),
                            contentColor = Color.White,
                        ),
                    ) {
                        Text("重试")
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
