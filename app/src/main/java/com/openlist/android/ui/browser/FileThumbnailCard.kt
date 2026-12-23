package com.openlist.android.ui.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.TableChart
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.LocalOpenListColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        obj.category == FilePreviewCategory.PDF -> FormatVisualStyle(Icons.Rounded.PictureAsPdf, colors.danger)
        obj.category == FilePreviewCategory.OFFICE -> when (ext) {
            "xls", "xlsx", "ods", "csv", "tsv", "numbers" -> FormatVisualStyle(Icons.Rounded.TableChart, colors.success)
            "ppt", "pptx", "odp", "key" -> FormatVisualStyle(Icons.Rounded.Slideshow, colors.warning)
            else -> FormatVisualStyle(Icons.Rounded.Description, colors.accent)
        }
        obj.category == FilePreviewCategory.CODE -> FormatVisualStyle(Icons.Rounded.Code, Color(0xFF5856D6))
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
    val style = rememberFormatStyle(obj)
    val shape = RoundedCornerShape(size * 0.24f)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(style.color.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = style.icon,
            contentDescription = null,
            tint = style.color,
            modifier = Modifier.size(size * 0.50f),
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
) {
    val colors = LocalOpenListColors.current
    val settings by container.appState.settings.collectAsState()
    val shape = RoundedCornerShape(cornerRadius)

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

        val memBytes = container.diskImageCache.getMemoryOnly(cacheKey)
        if (memBytes != null && memBytes.isNotEmpty()) {
            val decoded = decodeBytesToImageBitmap(memBytes)
            if (decoded != null) {
                bitmap = decoded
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
                forceRegenerate = false,
            )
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

    Box(
        modifier = modifier
            .clip(shape),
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
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (showBadges && obj.isVideo) {
            VideoThumbnailOverlay(
                obj = obj,
                progressRatio = progressRatio,
                isCompactTile = isCompactTile,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (showBadges && !isCompactTile && !obj.isFolder && !obj.isImage && bitmap == null) {
            val ext = obj.extension.uppercase(Locale.ROOT)
            if (ext.isNotEmpty()) {
                val style = rememberFormatStyle(obj)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                        .clip(CircleShape)
                        .background(style.color.copy(alpha = 0.84f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = ext,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = Color.White,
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
                        .background(colors.accent),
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
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF2980FA).copy(alpha = 0.24f),
                            Color(0xFF1FC7CC).copy(alpha = 0.14f),
                        ),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = Color(0xFF3894FF),
                    modifier = Modifier.size(if (isCompactTile) 28.dp else 38.dp),
                )
            }
        }

        obj.isVideo -> {
            Box(
                modifier = modifier.background(
                    Brush.linearGradient(
                        listOf(Color(0xFF172B4D), Color(0xFF0D1426)),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = Color.White.copy(alpha = 0.72f),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.30f),
                        modifier = Modifier.size(if (isCompactTile) 22.dp else 28.dp),
                    )
                }
            }
        }

        obj.isImage -> {
            Box(
                modifier = modifier.background(
                    Brush.linearGradient(
                        listOf(colors.cardBackground, colors.elevatedSurface),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent.copy(alpha = 0.75f),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = null,
                        tint = colors.secondaryLabel.copy(alpha = 0.55f),
                        modifier = Modifier.size(if (isCompactTile) 20.dp else 26.dp),
                    )
                }
            }
        }

        else -> {
            Box(
                modifier = modifier.background(
                    Brush.linearGradient(
                        listOf(
                            style.color.copy(alpha = 0.20f),
                            style.color.copy(alpha = 0.08f),
                        ),
                    ),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = style.icon,
                    contentDescription = null,
                    tint = style.color,
                    modifier = Modifier.size(if (isCompactTile) 22.dp else 28.dp),
                )
            }
        }
    }
}

@Composable
private fun VideoThumbnailOverlay(
    obj: OpenListObject,
    progressRatio: Double,
    isCompactTile: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(44.dp)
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
                .background(Color.Black.copy(alpha = 0.44f))
                .border(0.6.dp, Color.White.copy(alpha = 0.28f), CircleShape),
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
                            .background(colors.success.copy(alpha = 0.86f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = "已看",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color.White,
                        )
                    }
                } else if (progressRatio > 0.01) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accent.copy(alpha = 0.86f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "${(progressRatio * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color.White,
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                val ext = obj.extension.uppercase(Locale.ROOT)
                if (!isCompactTile && ext.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.54f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = ext,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color.White,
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
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        }.getOrNull()
    }
