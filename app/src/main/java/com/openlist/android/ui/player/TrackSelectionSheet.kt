package com.openlist.android.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.openlist.android.player.engine.MediaTrackInfo
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.player.engine.SubtitleRenderOwner
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosOrangeDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.LocalAmbientBackdrop
import com.openlist.android.ui.theme.LocalContentBackdrop
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.liquidGlass
import java.util.Locale
import kotlin.math.abs

data class ExternalSubtitleOption(
    val id: String,
    val name: String,
    val extension: String,
    val isSelected: Boolean,
)

private val SUBTITLE_FONT_SCALE_PRESETS = listOf(
    0.85 to "小 0.85×",
    1.0 to "标准 1.0×",
    1.2 to "大 1.2×",
    1.4 to "超大 1.4×",
    1.8 to "巨幕 1.8×",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackSelectionSheet(
    activeEngineType: PlayerEngineType,
    canSwitchEngine: Boolean,
    subtitleRenderOwner: SubtitleRenderOwner,
    audioTracks: List<MediaTrackInfo>,
    embeddedSubtitleTracks: List<MediaTrackInfo>,
    externalSubtitles: List<ExternalSubtitleOption>,
    isLoadingExternalSubtitle: Boolean,
    subtitleError: String?,
    subtitleOffsetSeconds: Double,
    subtitleFontScale: Double,
    onSelectAudioTrack: (String) -> Unit,
    onSelectEmbeddedSubtitle: (String?) -> Unit,
    onSelectExternalSubtitle: (String?) -> Unit,
    onChangeSubtitleOffset: (Double) -> Unit,
    onChangeSubtitleFontScale: (Double) -> Unit,
    onSwitchEngine: (PlayerEngineType) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    val noSubtitleSelected = embeddedSubtitleTracks.none { it.isSelected } &&
        externalSubtitles.none { it.isSelected }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = Color.White,
        shape = sheetShape,
        dragHandle = null,
    ) {
        TrackLiquidGlassSheetContainer(sheetShape = sheetShape) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 580.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = IosTealDark,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "音轨与字幕",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // 1. Engine quick-switcher
                if (canSwitchEngine) {
                    EngineQuickSwitcherCard(
                        activeEngineType = activeEngineType,
                        onSwitchEngine = onSwitchEngine,
                    )
                }

                // 2. Audio Tracks section
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    useBackdrop = true,
                    elevated = false,
                    blurRadius = 16.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Audiotrack,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = "音轨 (${audioTracks.size})",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        if (audioTracks.isEmpty()) {
                            Text(
                                text = "当前媒体未检测到可选内嵌音轨",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.62f),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            )
                        } else {
                            audioTracks.forEachIndexed { idx, track ->
                                val codecBadge = formatAudioCodecPill(track.codec)
                                TrackOptionRow(
                                    title = track.label.ifBlank { "音轨 #${track.id}" },
                                    subtitle = track.language?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT),
                                    badges = buildList {
                                        if (codecBadge != null) {
                                            val highlight = codecBadge in setOf("EAC3", "DTS", "TRUEHD", "AC3", "FLAC")
                                            add(TrackBadgeSpec(codecBadge, if (highlight) IosTealDark else colors.accent))
                                        }
                                        if (track.isDefault) {
                                            add(TrackBadgeSpec("默认", Color.White.copy(alpha = 0.72f)))
                                        }
                                    },
                                    selected = track.isSelected,
                                    onClick = { onSelectAudioTrack(track.id) },
                                )
                                if (idx < audioTracks.lastIndex) {
                                    IosHairlineDivider(startIndent = 14.dp)
                                }
                            }
                        }
                    }
                }

                // 3. Subtitles section (Off + Embedded + External + Overlay Tuning)
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    useBackdrop = true,
                    elevated = false,
                    blurRadius = 16.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // Subtitles Header + Render Owner Badge
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ClosedCaption,
                                contentDescription = null,
                                tint = IosTealDark,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = "字幕",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                            )
                            if (isLoadingExternalSubtitle) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = IosTealDark,
                                )
                            }
                            SubtitleRenderOwnerBadge(owner = subtitleRenderOwner)
                        }

                        // Disable Subtitles Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (noSubtitleSelected) colors.accent.copy(alpha = 0.22f) else Color.Transparent,
                                )
                                .clickable {
                                    onSelectEmbeddedSubtitle(null)
                                    onSelectExternalSubtitle(null)
                                }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SubtitlesOff,
                                contentDescription = null,
                                tint = if (noSubtitleSelected) colors.accent else Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = "关闭字幕",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (noSubtitleSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (noSubtitleSelected) colors.accent else Color.White,
                                modifier = Modifier.weight(1f),
                            )
                            if (noSubtitleSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        // Embedded Subtitle Tracks
                        if (embeddedSubtitleTracks.isNotEmpty()) {
                            SectionSubHeader(text = "内嵌字幕 (${embeddedSubtitleTracks.size})")
                            embeddedSubtitleTracks.forEachIndexed { idx, track ->
                                val subBadge = formatSubtitleCodecPill(track.codec)
                                TrackOptionRow(
                                    title = track.label.ifBlank { "字幕 #${track.id}" },
                                    subtitle = track.language?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT),
                                    badges = buildList {
                                        if (subBadge != null) {
                                            val badgeColor = when (subBadge) {
                                                "ASS", "SSA" -> IosTealDark
                                                "PGS", "SUP" -> IosOrangeDark
                                                else -> colors.accent
                                            }
                                            add(TrackBadgeSpec(subBadge, badgeColor))
                                        }
                                        if (track.isForced) {
                                            add(TrackBadgeSpec("强制", IosOrangeDark))
                                        }
                                        if (track.isDefault) {
                                            add(TrackBadgeSpec("默认", Color.White.copy(alpha = 0.72f)))
                                        }
                                    },
                                    selected = track.isSelected,
                                    onClick = { onSelectEmbeddedSubtitle(track.id) },
                                )
                                if (idx < embeddedSubtitleTracks.lastIndex) {
                                    IosHairlineDivider(startIndent = 14.dp)
                                }
                            }
                        }

                        // External Sibling Subtitles
                        if (externalSubtitles.isNotEmpty()) {
                            SectionSubHeader(text = "同目录外挂字幕 (${externalSubtitles.size})")
                            externalSubtitles.forEachIndexed { idx, ext ->
                                val extTag = ext.extension.trim().trimStart('.').uppercase(Locale.ROOT)
                                val badgeColor = when (extTag) {
                                    "ASS", "SSA" -> IosTealDark
                                    "SUP" -> IosOrangeDark
                                    else -> colors.accent
                                }
                                TrackOptionRow(
                                    title = ext.name,
                                    subtitle = if (extTag == "SUP" && activeEngineType == PlayerEngineType.MEDIA3) {
                                        "PGS 位图字幕需切换 libmpv 内核渲染"
                                    } else {
                                        null
                                    },
                                    badges = buildList {
                                        if (extTag.isNotEmpty()) {
                                            add(TrackBadgeSpec(extTag, badgeColor))
                                        }
                                        add(TrackBadgeSpec("外挂", Color.White.copy(alpha = 0.72f)))
                                    },
                                    selected = ext.isSelected,
                                    onClick = { onSelectExternalSubtitle(ext.id) },
                                )
                                if (idx < externalSubtitles.lastIndex) {
                                    IosHairlineDivider(startIndent = 14.dp)
                                }
                            }
                        }

                        if (embeddedSubtitleTracks.isEmpty() && externalSubtitles.isEmpty()) {
                            Text(
                                text = "未发现内嵌或同目录外挂字幕（支持 .ass / .ssa / .srt / .vtt / .sup）",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.62f),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            )
                        }

                        if (!subtitleError.isNullOrBlank()) {
                            Text(
                                text = subtitleError,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.danger,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                            )
                        }

                        // Compose Overlay Timing Offset & Font Scale Controls
                        if (subtitleRenderOwner == SubtitleRenderOwner.COMPOSE_OVERLAY) {
                            IosHairlineDivider(startIndent = 14.dp)
                            ComposeSubtitleTuningSection(
                                subtitleOffsetSeconds = subtitleOffsetSeconds,
                                subtitleFontScale = subtitleFontScale,
                                onChangeSubtitleOffset = onChangeSubtitleOffset,
                                onChangeSubtitleFontScale = onChangeSubtitleFontScale,
                            )
                        } else {
                            IosHairlineDivider(startIndent = 14.dp)
                            Text(
                                text = "当前由 libmpv 引擎原生渲染字幕，完整保留 ASS/SSA 样式动画与 PGS 位图效果。",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.66f),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineQuickSwitcherCard(
    activeEngineType: PlayerEngineType,
    onSwitchEngine: (PlayerEngineType) -> Unit,
) {
    val colors = LocalOpenListColors.current
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        useBackdrop = true,
        elevated = false,
        blurRadius = 16.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = null,
                    tint = IosTealDark,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    text = "播放内核快速切换",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlayerEngineType.entries.forEach { engine ->
                    val selected = engine == activeEngineType
                    val accent = if (engine == PlayerEngineType.MPV) IosTealDark else colors.accent
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (selected) accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.06f),
                            )
                            .border(
                                width = if (selected) 1.dp else 0.6.dp,
                                color = if (selected) accent.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(14.dp),
                            )
                            .clickable(enabled = !selected) { onSwitchEngine(engine) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = engine.displayName,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = if (selected) accent else Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "当前内核",
                                    tint = accent,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                        Text(
                            text = if (engine == PlayerEngineType.MEDIA3) {
                                "低功耗硬解 · 设备认证杜比视界"
                            } else {
                                "ASS/PGS 字幕 · DTS/TrueHD 音轨"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private data class TrackBadgeSpec(
    val text: String,
    val tint: Color,
)

@Composable
private fun TrackOptionRow(
    title: String,
    subtitle: String?,
    badges: List<TrackBadgeSpec>,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) colors.accent.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (selected) colors.accent else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank() || badges.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = Color.White.copy(alpha = 0.66f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    badges.forEach { badge ->
                        Text(
                            text = badge.text,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                            ),
                            color = badge.tint,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(badge.tint.copy(alpha = 0.18f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已选中",
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SubtitleRenderOwnerBadge(owner: SubtitleRenderOwner) {
    val colors = LocalOpenListColors.current
    val (label, tint) = when (owner) {
        SubtitleRenderOwner.ENGINE_RENDERED -> "libmpv 引擎原生渲染" to IosTealDark
        SubtitleRenderOwner.COMPOSE_OVERLAY -> "叠加层文本渲染" to colors.accent
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
        ),
        color = tint,
        modifier = Modifier
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.18f))
            .border(
                width = 0.5.dp,
                color = tint.copy(alpha = 0.45f),
                shape = CircleShape,
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun SectionSubHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = Color.White.copy(alpha = 0.58f),
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp),
    )
}

@Composable
private fun ComposeSubtitleTuningSection(
    subtitleOffsetSeconds: Double,
    subtitleFontScale: Double,
    onChangeSubtitleOffset: (Double) -> Unit,
    onChangeSubtitleFontScale: (Double) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val normalizedOffset = if (subtitleOffsetSeconds == -0.0) 0.0 else subtitleOffsetSeconds
    val offsetLabel = String.format(Locale.US, "%+.1fs", normalizedOffset)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Timing offset row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "时间偏移",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.78f),
            )
            Text(
                text = offsetLabel,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ),
                color = IosTealDark,
            )
            Spacer(modifier = Modifier.weight(1f))
            SheetActionPill(
                label = "-0.5s",
                onClick = { onChangeSubtitleOffset((normalizedOffset - 0.5).coerceIn(-30.0, 30.0)) },
            )
            SheetActionPill(
                label = "重置",
                onClick = { onChangeSubtitleOffset(0.0) },
            )
            SheetActionPill(
                label = "+0.5s",
                onClick = { onChangeSubtitleOffset((normalizedOffset + 0.5).coerceIn(-30.0, 30.0)) },
            )
        }

        // Font scale row
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "叠加层字号",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.78f),
                )
                Text(
                    text = String.format(Locale.US, "%.2f×", subtitleFontScale),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = colors.accent,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SUBTITLE_FONT_SCALE_PRESETS.forEach { (scale, label) ->
                    val selected = abs(subtitleFontScale - scale) < 0.05
                    GlassPill(
                        tint = if (selected) colors.accent else null,
                        clear = !selected,
                        onClick = { onChangeSubtitleFontScale(scale) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetActionPill(
    label: String,
    onClick: () -> Unit,
) {
    GlassPill(
        clear = true,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
        )
    }
}

@Composable
private fun TrackLiquidGlassSheetContainer(
    sheetShape: RoundedCornerShape,
    content: @Composable () -> Unit,
) {
    val sheetBackdrop = rememberLayerBackdrop()
    val topRim = remember {
        Brush.horizontalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.08f),
                Color.White.copy(alpha = 0.38f),
                Color.White.copy(alpha = 0.08f),
            ),
        )
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(sheetShape),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .layerBackdrop(sheetBackdrop),
        ) {
            CompositionLocalProvider(LocalContentBackdrop provides null) {
                AmbientGlassBackground()
            }
        }

        CompositionLocalProvider(
            LocalContentBackdrop provides sheetBackdrop,
            LocalAmbientBackdrop provides sheetBackdrop,
        ) {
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
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.75.dp)
                            .background(topRim),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .width(38.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.34f)),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                content()
            }
        }
    }
}

private fun formatAudioCodecPill(rawCodec: String?): String? {
    val normalized = rawCodec?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        normalized.contains("truehd") || normalized.contains("mlp") -> "TRUEHD"
        normalized.contains("eac3") || normalized.contains("ec-3") || normalized.contains("e-ac-3") -> "EAC3"
        normalized.contains("ac3") || normalized.contains("ac-3") -> "AC3"
        normalized.contains("dts") -> "DTS"
        normalized.contains("flac") -> "FLAC"
        normalized.contains("opus") -> "OPUS"
        normalized.contains("aac") || normalized.contains("mp4a") -> "AAC"
        normalized.contains("vorbis") -> "VORBIS"
        normalized.contains("pcm") -> "PCM"
        normalized.contains("mp3") -> "MP3"
        else -> normalized.substringAfter('/').uppercase(Locale.ROOT).take(10)
    }
}

private fun formatSubtitleCodecPill(rawCodec: String?): String? {
    val normalized = rawCodec?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        normalized.contains("pgs") -> "PGS"
        normalized.contains("ass") -> "ASS"
        normalized.contains("ssa") -> "SSA"
        normalized.contains("subrip") || normalized.contains("srt") -> "SRT"
        normalized.contains("webvtt") || normalized.contains("vtt") -> "VTT"
        normalized.contains("dvd_subtitle") || normalized.contains("vobsub") -> "VOBSUB"
        normalized.contains("mov_text") || normalized.contains("tx3g") -> "TX3G"
        else -> normalized.substringAfter('/').uppercase(Locale.ROOT).take(10)
    }
}
