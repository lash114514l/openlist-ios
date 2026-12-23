package com.openlist.android.ui.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.Formatters
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.preview.previewCacheKey
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.rememberGlassRimBrush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class FormatVisualStyle(
    val icon: ImageVector,
    val color: Color,
)

@Composable
private fun rememberFormatStyle(obj: OpenListObject): FormatVisualStyle {
    val colors = LocalOpenListColors.current
    val ext = obj.extension.lowercase(Locale.ROOT)
    return when {
        obj.isFolder -> FormatVisualStyle(Icons.Rounded.Folder, colors.accent)
        obj.isVideo -> FormatVisualStyle(Icons.Rounded.Movie, colors.brandAccent)
        obj.isImage -> FormatVisualStyle(Icons.Rounded.Image, colors.teal)
        obj.isAudio -> FormatVisualStyle(Icons.Rounded.MusicNote, colors.purple)
        obj.isSubtitle -> FormatVisualStyle(Icons.Rounded.Subtitles, colors.warning)
        ext == "usdz" || ext == "reality" -> FormatVisualStyle(Icons.Rounded.ViewInAr, colors.purple)
        ext == "epub" || ext == "mobi" -> FormatVisualStyle(Icons.Rounded.MenuBook, Color(0xFFA2845E))
        obj.category == FilePreviewCategory.PDF -> FormatVisualStyle(Icons.Rounded.PictureAsPdf, colors.danger)
        obj.category == FilePreviewCategory.OFFICE -> when (ext) {
            "xls", "xlsx", "ods", "csv", "tsv", "numbers" -> FormatVisualStyle(Icons.Rounded.TableChart, colors.success)
            "ppt", "pptx", "odp", "key" -> FormatVisualStyle(Icons.Rounded.Slideshow, colors.warning)
            else -> FormatVisualStyle(Icons.Rounded.Description, colors.accent)
        }
        obj.category == FilePreviewCategory.CODE -> FormatVisualStyle(Icons.Rounded.Code, Color(0xFF5856D6))
        obj.isMarkdown -> FormatVisualStyle(Icons.Rounded.Article, colors.teal)
        obj.category == FilePreviewCategory.TEXT -> FormatVisualStyle(Icons.Rounded.Description, colors.teal)
        obj.category == FilePreviewCategory.WEB -> FormatVisualStyle(Icons.Rounded.Language, Color(0xFF32ADE6))
        obj.category == FilePreviewCategory.ARCHIVE -> FormatVisualStyle(Icons.Rounded.FolderZip, colors.warning)
        else -> FormatVisualStyle(Icons.Rounded.InsertDriveFile, colors.secondaryLabel)
    }
}

@Composable
fun FileFormatIconBadge(
    obj: OpenListObject,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val style = rememberFormatStyle(obj)
    val shape = RoundedCornerShape(size * 0.25f)
    val rimBrush = Brush.linearGradient(
        colors = listOf(
            style.color.copy(alpha = if (colors.isDark) 0.28f else 0.18f),
            style.color.copy(alpha = if (colors.isDark) 0.10f else 0.06f),
        ),
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        style.color.copy(alpha = if (colors.isDark) 0.22f else 0.14f),
                        style.color.copy(alpha = if (colors.isDark) 0.11f else 0.07f),
                    ),
                ),
            )
            .border(width = 0.5.dp, brush = rimBrush, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = style.icon,
            contentDescription = null,
            tint = style.color,
            modifier = Modifier.size(size * 0.56f),
        )
    }
}

@Composable
fun FileThumbnailCard(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    cornerRadius: Dp = 14.dp,
    showBadges: Boolean = true,
    progressRatio: Double = 0.0,
    siblingCoverPath: String? = null,
    isCompactTile: Boolean = false,
    refreshNonce: Int = 0,
    modifier: Modifier = Modifier,
    isEncrypted: Boolean = obj.rawName != null,
    durationText: String? = null,
    showSizePill: Boolean = false,
    showBorder: Boolean = true,
) {
    val colors = LocalOpenListColors.current
    val settings by container.appState.settings.collectAsState()
    val shape = RoundedCornerShape(cornerRadius)
    val rimBrush = rememberGlassRimBrush(colors)

    val cacheKey = remember(server.id, path, obj.modified, obj.size) {
        container.thumbnailLoader.cacheKey(server.id, path, obj)
    }
    var bitmap by remember(cacheKey, refreshNonce) {
        mutableStateOf<ImageBitmap?>(null)
    }
    var isLoading by remember(cacheKey, refreshNonce) {
        mutableStateOf(false)
    }

    val shouldAttemptThumb = obj.isImage ||
        obj.isVideo ||
        obj.isAudio ||
        obj.isPdf ||
        obj.thumb.isNotBlank() ||
        !siblingCoverPath.isNullOrBlank()

    LaunchedEffect(
        cacheKey,
        siblingCoverPath,
        settings.autoExtractVideoCover,
        settings.pairSiblingVideoCovers,
        settings.videoThumbFraction,
        refreshNonce,
    ) {
        if (!shouldAttemptThumb || obj.isFolder) {
            bitmap = null
            isLoading = false
            return@LaunchedEffect
        }

        val forceRefresh = refreshNonce > 0

        if (!forceRefresh) {
            val memBytes = container.diskImageCache.getMemoryOnly(cacheKey)
            if (memBytes != null && memBytes.isNotEmpty()) {
                val decoded = decodeBytesToImageBitmap(memBytes)
                if (decoded != null) {
                    bitmap = decoded
                    isLoading = false
                    return@LaunchedEffect
                }
            }
        }

        // Local PDF first-page cover rendering from offline or preview cache (matches iOS FileThumbnailView)
        if (obj.isPdf && obj.thumb.isBlank() && siblingCoverPath.isNullOrBlank()) {
            val localPdf = withContext(Dispatchers.IO) {
                container.offlineManager.localFileFast(server.id, path)
                    ?: container.previewFileCache.existingFile(
                        previewCacheKey(server, path, obj, null),
                        "pdf",
                    )
            }
            if (localPdf != null) {
                isLoading = true
                val pdfImg = try {
                    renderPdfFirstPageThumbnail(localPdf, targetWidthPx = if (isCompactTile) 220 else 360)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (pdfImg != null) {
                    bitmap = pdfImg
                    isLoading = false
                    return@LaunchedEffect
                }
            } else {
                bitmap = null
                isLoading = false
                return@LaunchedEffect
            }
        }

        isLoading = true
        val bytes = try {
            val api = container.appState.api(server)
            val cryptCtx = container.appState.cryptContext(server, path)
            container.thumbnailLoader.loadThumbnail(
                server = server,
                api = api,
                path = path,
                item = obj,
                siblingCoverPath = siblingCoverPath,
                cryptContext = cryptCtx,
                settings = settings,
                forceRegenerate = forceRefresh,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val decoded = if (bytes != null && bytes.isNotEmpty()) {
            decodeBytesToImageBitmap(bytes)
        } else {
            null
        }
        bitmap = decoded
        isLoading = false
    }

    val imageAlpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "thumb_fade",
    )

    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (showBorder) {
                    Modifier.border(width = 0.5.dp, brush = rimBrush, shape = shape)
                } else {
                    Modifier
                },
            ),
    ) {
        ThumbnailPlaceholder(
            obj = obj,
            isLoading = isLoading,
            isCompactTile = isCompactTile,
            modifier = Modifier.fillMaxSize(),
        )

        bitmap?.let { img ->
            Image(
                bitmap = img,
                contentDescription = obj.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(imageAlpha),
            )
        }

        // Subtle translucent glass crypt indicator pill in top-leading corner on full tiles
        if (showBadges && isEncrypted && !isCompactTile) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.42f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape)
                    .padding(horizontal = 5.dp, vertical = 3.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "已加密",
                    tint = Color.White.copy(alpha = 0.94f),
                    modifier = Modifier.size(10.dp),
                )
            }
        }

        if (showBadges && obj.isVideo) {
            VideoThumbnailOverlay(
                obj = obj,
                progressRatio = progressRatio,
                isCompactTile = isCompactTile,
                durationText = durationText,
                showSizePill = showSizePill,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (showBadges && !isCompactTile && !obj.isFolder && (!obj.isImage || showSizePill)) {
            val pillText = when {
                !durationText.isNullOrBlank() -> durationText
                showSizePill && obj.size > 0L -> Formatters.formatBytes(obj.size)
                bitmap == null -> obj.extension.uppercase(Locale.ROOT)
                obj.isPdf -> "PDF"
                else -> ""
            }
            if (pillText.isNotEmpty()) {
                val style = rememberFormatStyle(obj)
                val pillBg = if (bitmap != null) {
                    Color.Black.copy(alpha = 0.42f)
                } else {
                    style.color.copy(alpha = 0.84f)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                        .clip(CircleShape)
                        .background(pillBg)
                        .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = pillText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = Color.White,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        } else if (!showBadges && obj.isVideo && progressRatio > 0.01) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 3.dp)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.28f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progressRatio.toFloat().coerceIn(0f, 1f))
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0xFF40A6FF), Color(0xFF24DBDB)),
                            ),
                        ),
                )
            }
        }
    }
}

@Composable
private fun ThumbnailPlaceholder(
    obj: OpenListObject,
    isLoading: Boolean,
    isCompactTile: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val style = rememberFormatStyle(obj)

    when {
        obj.isFolder -> {
            Box(
                modifier = modifier.background(
                    Brush.verticalGradient(
                        listOf(
                            colors.accent.copy(alpha = if (colors.isDark) 0.18f else 0.10f),
                            colors.accent.copy(alpha = if (colors.isDark) 0.08f else 0.04f),
                        ),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (isCompactTile) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(24.dp),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(58.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.accent.copy(alpha = if (colors.isDark) 0.18f else 0.12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
            }
        }

        obj.isVideo -> {
            Box(
                modifier = modifier.background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF1A2F54).copy(alpha = 0.90f),
                            Color(0xFF0C1324).copy(alpha = 0.94f),
                        ),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(if (isCompactTile) 16.dp else 20.dp),
                        strokeWidth = 2.dp,
                        color = Color.White.copy(alpha = 0.72f),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.34f),
                        modifier = Modifier.size(if (isCompactTile) 20.dp else 28.dp),
                    )
                }
            }
        }

        obj.isImage -> {
            Box(
                modifier = modifier.background(
                    Brush.linearGradient(
                        listOf(
                            colors.glassSurface,
                            colors.glassClearSurface,
                        ),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(if (isCompactTile) 14.dp else 18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent.copy(alpha = 0.75f),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = null,
                        tint = colors.secondaryLabel.copy(alpha = 0.55f),
                        modifier = Modifier.size(if (isCompactTile) 18.dp else 26.dp),
                    )
                }
            }
        }

        else -> {
            Box(
                modifier = modifier.background(
                    Brush.linearGradient(
                        listOf(
                            style.color.copy(alpha = if (colors.isDark) 0.24f else 0.18f),
                            style.color.copy(alpha = if (colors.isDark) 0.10f else 0.06f),
                        ),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(if (isCompactTile) 14.dp else 18.dp),
                        strokeWidth = 2.dp,
                        color = style.color.copy(alpha = 0.80f),
                    )
                } else {
                    Icon(
                        imageVector = style.icon,
                        contentDescription = null,
                        tint = style.color,
                        modifier = Modifier.size(if (isCompactTile) 20.dp else 28.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoThumbnailOverlay(
    obj: OpenListObject,
    progressRatio: Double,
    isCompactTile: Boolean,
    durationText: String?,
    showSizePill: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val playRim = Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.52f), Color.White.copy(alpha = 0.16f)),
    )

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(if (isCompactTile) 30.dp else 46.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.58f)),
                    ),
                ),
        )

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(if (isCompactTile) 26.dp else 40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.42f))
                .border(0.6.dp, playRim, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(if (isCompactTile) 16.dp else 24.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 7.dp, vertical = if (progressRatio > 0.01) 4.dp else 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (progressRatio >= 0.90) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.success.copy(alpha = 0.84f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.36f), CircleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(10.dp),
                        )
                        Text(
                            text = "已看",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else if (progressRatio > 0.01) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accent.copy(alpha = 0.84f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.36f), CircleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "${(progressRatio * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                val trailingBadge = when {
                    !durationText.isNullOrBlank() -> durationText
                    showSizePill && obj.size > 0L -> Formatters.formatBytes(obj.size)
                    !isCompactTile -> obj.extension.uppercase(Locale.ROOT)
                    else -> ""
                }
                if (trailingBadge.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.42f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = trailingBadge,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
            }

            if (progressRatio > 0.01) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.28f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progressRatio.toFloat().coerceIn(0f, 1f))
                            .clip(CircleShape)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color(0xFF40A6FF), Color(0xFF24DBDB)),
                                ),
                            ),
                    )
                }
            }
        }
    }
}

private suspend fun decodeBytesToImageBitmap(bytes: ByteArray): ImageBitmap? =
    withContext(Dispatchers.Default) {
        runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        }.getOrNull()
    }

private suspend fun renderPdfFirstPageThumbnail(file: File, targetWidthPx: Int): ImageBitmap? =
    withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return@withContext null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            if (renderer.pageCount <= 0) return@withContext null
            renderer.openPage(0).use { page ->
                val pageW = page.width.coerceAtLeast(1)
                val pageH = page.height.coerceAtLeast(1)
                val scale = (targetWidthPx.toFloat() / pageW.toFloat()).coerceIn(0.25f, 2.0f)
                val outW = (pageW * scale).toInt().coerceIn(64, 600)
                val outH = (pageH * scale).toInt().coerceIn(64, 800)
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                Canvas(bmp).drawColor(AndroidColor.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp.asImageBitmap()
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }
