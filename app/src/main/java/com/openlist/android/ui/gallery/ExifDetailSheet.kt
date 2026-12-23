package com.openlist.android.ui.gallery

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.ImageExifInfo
import com.openlist.android.ui.theme.AmbientBlue
import com.openlist.android.ui.theme.AmbientCyan
import com.openlist.android.ui.theme.AmbientIndigo
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.IosGreenDark
import com.openlist.android.ui.theme.IosSystemBlueDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.LocalContentBackdrop
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.OpenListTheme
import com.openlist.android.ui.theme.liquidGlass
import java.util.Locale
import kotlin.math.max

private val DarkGlassHairline = Color(0x24FFFFFF)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExifDetailSheet(
    filePath: String,
    item: OpenListObject,
    exif: ImageExifInfo?,
    decodedDimensions: Pair<Int, Int>? = null,
    directUrl: String? = null,
    isCrypt: Boolean = false,
    onFeedback: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    OpenListTheme(darkTheme = true) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        val sheetBackdrop = rememberLayerBackdrop()
        val topRimBrush = remember {
            Brush.horizontalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.08f),
                    Color.White.copy(alpha = 0.40f),
                    Color.White.copy(alpha = 0.08f),
                ),
            )
        }

        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = Color.Transparent,
            contentColor = Color.White,
            shape = sheetShape,
            dragHandle = null,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(sheetShape),
            ) {
                // Non-recursive sibling luminous dark obsidian backdrop for real GPU glass refraction
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .layerBackdrop(sheetBackdrop),
                ) {
                    CompositionLocalProvider(LocalContentBackdrop provides null) {
                        ExifAmbientObsidianBackdrop(modifier = Modifier.fillMaxSize())
                    }
                }

                CompositionLocalProvider(LocalContentBackdrop provides sheetBackdrop) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(
                                shape = sheetShape,
                                elevated = true,
                                blurRadius = 22.dp,
                                chromaticAberration = false,
                            )
                            .navigationBarsPadding(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(0.75.dp)
                                .background(topRimBrush),
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .width(40.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.36f)),
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        ExifDetailContent(
                            filePath = filePath,
                            item = item,
                            exif = exif,
                            decodedDimensions = decodedDimensions,
                            directUrl = directUrl,
                            isCrypt = isCrypt,
                            onFeedback = onFeedback,
                            includeHeader = true,
                            onDismissAction = onDismiss,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Docked right-side iPadOS 26 Photos-style translucent Liquid Glass inspector panel
 * used on expanded tablet windows alongside the zoomable image canvas.
 * Automatically inherits [LocalContentBackdrop] from [ImageGalleryScreen]'s
 * [com.openlist.android.ui.theme.LiquidGlassBackdropHost] so the inspector refracts
 * the live gallery surface behind its leading edge.
 */
@Composable
fun ExifInspectorPanel(
    filePath: String,
    item: OpenListObject,
    exif: ImageExifInfo?,
    decodedDimensions: Pair<Int, Int>? = null,
    directUrl: String? = null,
    isCrypt: Boolean = false,
    onFeedback: (String) -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OpenListTheme(darkTheme = true) {
        val panelShape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
        val rimBrush = remember {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.42f),
                    Color.White.copy(alpha = 0.16f),
                    Color.White.copy(alpha = 0.06f),
                ),
            )
        }

        Row(
            modifier = modifier
                .width(348.dp)
                .fillMaxHeight()
                .liquidGlass(
                    shape = panelShape,
                    tint = Color(0xFF0A0C12),
                    elevated = true,
                    blurRadius = 22.dp,
                    chromaticAberration = false,
                ),
        ) {
            // Leading specular hairline divider separating the docked inspector from the canvas
            Box(
                modifier = Modifier
                    .width(0.8.dp)
                    .fillMaxHeight()
                    .background(rimBrush),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                // Sticky Inspector Header with Liquid Glass close orb
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = IosSystemBlueDark,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "图片信息与 EXIF",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.70f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassCircle(
                        size = 34.dp,
                        clear = true,
                        chromaticAberration = false,
                        onClick = onDismiss,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭检查器",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = DarkGlassHairline)

                ExifDetailContent(
                    filePath = filePath,
                    item = item,
                    exif = exif,
                    decodedDimensions = decodedDimensions,
                    directUrl = directUrl,
                    isCrypt = isCrypt,
                    onFeedback = onFeedback,
                    includeHeader = false,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                )
            }
        }
    }
}

@Composable
private fun ExifAmbientObsidianBackdrop(modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier.background(Color(0xEC0C0E14)),
    ) {
        val w = size.width
        val h = size.height
        val baseDim = max(w, h).coerceAtLeast(1f)
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(AmbientBlue.copy(alpha = 0.24f), Color.Transparent),
                center = Offset(w * 0.16f, h * 0.12f),
                radius = baseDim * 0.65f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(AmbientCyan.copy(alpha = 0.18f), Color.Transparent),
                center = Offset(w * 0.88f, h * 0.30f),
                radius = baseDim * 0.58f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(AmbientIndigo.copy(alpha = 0.20f), Color.Transparent),
                center = Offset(w * 0.52f, h * 0.90f),
                radius = baseDim * 0.62f,
            ),
        )
    }
}

@Composable
fun ExifDetailContent(
    filePath: String,
    item: OpenListObject,
    exif: ImageExifInfo?,
    decodedDimensions: Pair<Int, Int>? = null,
    directUrl: String? = null,
    isCrypt: Boolean = false,
    onFeedback: (String) -> Unit = {},
    includeHeader: Boolean = true,
    modifier: Modifier = Modifier,
    onDismissAction: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = LocalOpenListColors.current
    val primaryText = Color.White
    val secondaryText = Color.White.copy(alpha = 0.72f)

    fun copyToClipboard(label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        onFeedback("已复制$label")
    }

    val effectiveWidth = exif?.width ?: decodedDimensions?.first
    val effectiveHeight = exif?.height ?: decodedDimensions?.second
    val resolutionText = if (effectiveWidth != null && effectiveHeight != null && effectiveWidth > 0 && effectiveHeight > 0) {
        "$effectiveWidth × $effectiveHeight px"
    } else {
        null
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = if (includeHeader) 2.dp else 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (includeHeader) {
            // Sheet Header matching iOS 26 `ImageGalleryView` info sheet header + 完成 glass pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "图片信息与 EXIF",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = primaryText,
                    )
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onDismissAction != null) {
                    GlassPill(
                        clear = true,
                        onClick = onDismissAction,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        chromaticAberration = false,
                    ) {
                        Text(
                            text = "完成",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
            }
        }

        // 1. File Metadata Section
        ExifSectionCard(
            title = "文件信息",
            icon = Icons.Rounded.Image,
            iconTint = IosTealDark,
        ) {
            val rows = buildList {
                add("文件名" to item.name)
                add("路径" to filePath)
                if (resolutionText != null) {
                    add("分辨率" to resolutionText)
                }
                if (item.size > 0L) {
                    add("文件大小" to Formatters.formatBytes(item.size))
                }
                val modifiedMs = item.modifiedEpochMs
                if (modifiedMs > 0L) {
                    add("修改时间" to Formatters.formatDate(modifiedMs))
                }
                if (isCrypt) {
                    add("传输方式" to "Rclone Crypt 端到端加密")
                }
            }
            rows.forEachIndexed { idx, (label, value) ->
                val isCopyable = label == "路径" || label == "文件名"
                ExifKeyValueRow(
                    label = label,
                    value = value,
                    onClick = if (isCopyable) {
                        { copyToClipboard(label, value) }
                    } else {
                        null
                    },
                )
                if (idx < rows.lastIndex) {
                    HorizontalDivider(thickness = 0.5.dp, color = DarkGlassHairline)
                }
            }

            if (!directUrl.isNullOrBlank() && !isCrypt) {
                HorizontalDivider(thickness = 0.5.dp, color = DarkGlassHairline)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { copyToClipboard("图片直链", directUrl) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "复制直链地址",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                    )
                }
            }
        }

        // 2. Camera & Shooting EXIF Details
        val cameraRows = buildList {
            if (exif != null) {
                exif.camera?.let { add("相机型号" to it) }
                exif.lens?.let { add("镜头" to it) }
                exif.aperture?.let { add("光圈" to it) }
                exif.shutter?.let { add("快门速度" to it) }
                exif.iso?.let { add("ISO 感光度" to it) }
                exif.focalLength?.let { add("焦距" to it) }
                exif.dateTime?.let { add("拍摄时间" to it) }
            }
        }

        if (cameraRows.isNotEmpty()) {
            ExifSectionCard(
                title = "拍摄参数",
                icon = Icons.Rounded.CameraAlt,
                iconTint = IosSystemBlueDark,
            ) {
                cameraRows.forEachIndexed { idx, (label, value) ->
                    ExifKeyValueRow(
                        label = label,
                        value = value,
                        monospaceValue = label in setOf("光圈", "快门速度", "ISO 感光度", "焦距", "拍摄时间"),
                    )
                    if (idx < cameraRows.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = DarkGlassHairline)
                    }
                }
            }
        } else {
            ExifGlassContainer(cornerRadius = 16.dp) {
                Text(
                    text = "未检测到相机 EXIF 拍摄信息",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        // 3. GPS Coordinates Card + Open in Maps Liquid Glass button
        if (exif != null && exif.hasCoordinates) {
            val lat = exif.latitude ?: 0.0
            val lon = exif.longitude ?: 0.0
            val coordsText = String.format(Locale.US, "%.6f, %.6f", lat, lon)

            ExifSectionCard(
                title = "拍摄地点",
                icon = Icons.Rounded.LocationOn,
                iconTint = IosGreenDark,
            ) {
                ExifKeyValueRow(
                    label = "GPS 坐标",
                    value = coordsText,
                    monospaceValue = true,
                    onClick = { copyToClipboard("GPS 坐标", coordsText) },
                )
                Spacer(modifier = Modifier.height(10.dp))
                GlassButton(
                    onClick = {
                        val geoUri = Uri.parse("geo:$lat,$lon?q=$lat,$lon")
                        val mapIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching {
                            context.startActivity(mapIntent)
                        }.onFailure {
                            onFeedback("未找到可打开地图的应用")
                        }
                    },
                    prominent = true,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Map,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "在地图中查看",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExifGlassContainer(
    cornerRadius: Dp = 18.dp,
    content: @Composable () -> Unit,
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = cornerRadius,
        useBackdrop = true,
        elevated = false,
        blurRadius = 16.dp,
        chromaticAberration = false,
    ) {
        content()
    }
}

@Composable
private fun ExifSectionCard(
    title: String,
    icon: ImageVector,
    iconTint: Color,
    content: @Composable () -> Unit,
) {
    ExifGlassContainer(cornerRadius = 18.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
            }
            content()
        }
    }
}

@Composable
private fun ExifKeyValueRow(
    label: String,
    value: String,
    monospaceValue: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val clickModifier = if (onClick != null) {
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(clickModifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.68f),
            modifier = Modifier.width(78.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = FontWeight.Medium,
                fontFamily = if (monospaceValue) FontFamily.Monospace else FontFamily.Default,
            ),
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
    }
}
