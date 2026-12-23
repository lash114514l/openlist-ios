package com.openlist.android.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openlist.android.core.util.Formatters
import com.openlist.android.service.AudioPlayerManager
import com.openlist.android.ui.theme.AmbientBlue
import com.openlist.android.ui.theme.AmbientCyan
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.IosPurpleDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo

/**
 * Floating iOS-style Liquid Glass mini audio bar docked above the bottom navigation bar.
 * Displays artwork badge, title, playback time or server name, play/pause, and close actions.
 */
@Composable
fun MiniAudioPlayerBar(
    audioManager: AudioPlayerManager,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentTrack by audioManager.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by audioManager.isPlaying.collectAsStateWithLifecycle()
    val positionSeconds by audioManager.positionSeconds.collectAsStateWithLifecycle()
    val durationSeconds by audioManager.durationSeconds.collectAsStateWithLifecycle()

    val track = currentTrack ?: return
    val colors = LocalOpenListColors.current
    val capsuleShape = RoundedCornerShape(22.dp)
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (colors.isDark) 12.dp else 8.dp,
                shape = capsuleShape,
                ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.40f else 0.12f),
                spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.40f else 0.12f),
            )
            .clip(capsuleShape)
            .background(colors.glassCapsuleSurface)
            .border(width = 0.75.dp, brush = rimBrush, shape = capsuleShape)
            .clickable(onClick = onExpand),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Artwork gradient tile
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(colors.purple, colors.teal),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
                if (track.isEncrypted) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(2.dp)
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.62f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "加密音频",
                            tint = Color(0xFFFFD60A),
                            modifier = Modifier.size(8.dp),
                        )
                    }
                }
            }

            // Title & elapsed/duration or server name
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = if (durationSeconds > 0.0) {
                    "${Formatters.formatDuration(positionSeconds)} / ${Formatters.formatDuration(durationSeconds)}"
                } else {
                    track.serverName
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = if (durationSeconds > 0.0) FontFamily.Monospace else FontFamily.Default,
                    ),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Play / Pause button
            IconButton(
                onClick = { audioManager.togglePlayPause() },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = colors.label,
                    modifier = Modifier.size(22.dp),
                )
            }

            // Stop & close button
            IconButton(
                onClick = { audioManager.stop() },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "停止音频",
                    tint = colors.secondaryLabel,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (durationSeconds > 0.0) {
            val ratio = (positionSeconds / durationSeconds).coerceIn(0.0, 1.0).toFloat()
            LinearProgressIndicator(
                progress = { ratio },
                color = colors.accent,
                trackColor = colors.separator.copy(alpha = 0.25f),
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .height(2.dp),
            )
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}

/**
 * Expanded iOS-style Liquid Glass audio player modal bottom sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpandedAudioPlayerSheet(
    audioManager: AudioPlayerManager,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val useHorizontalLayout = layoutInfo.isTabletOrWide &&
        (layoutInfo.isLandscape || layoutInfo.widthDp >= 700.dp)

    val currentTrack by audioManager.currentTrack.collectAsStateWithLifecycle()
    val queue by audioManager.queue.collectAsStateWithLifecycle()
    val currentIndex by audioManager.currentIndex.collectAsStateWithLifecycle()
    val isPlaying by audioManager.isPlaying.collectAsStateWithLifecycle()
    val positionSeconds by audioManager.positionSeconds.collectAsStateWithLifecycle()
    val durationSeconds by audioManager.durationSeconds.collectAsStateWithLifecycle()
    val errorMessage by audioManager.errorMessage.collectAsStateWithLifecycle()

    var isDraggingSlider by remember { mutableStateOf(false) }
    var sliderTime by remember { mutableDoubleStateOf(0.0) }

    val serverSub = buildString {
        append(currentTrack?.serverName.orEmpty())
        if (queue.size > 1) {
            if (isNotEmpty()) append(" · ")
            append("${currentIndex + 1} / ${queue.size}")
        }
    }
    val safeDur = durationSeconds.coerceAtLeast(0.0)
    val displayedTime = if (isDraggingSlider) sliderTime else positionSeconds.coerceIn(0.0, maxOf(safeDur, 0.0))
    val canPrev = currentIndex > 0 || positionSeconds > 3.0
    val canNext = currentIndex < queue.lastIndex
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.groupedBackground,
        dragHandle = null,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            AmbientGlassBackground(
                modifier = Modifier.matchParentSize(),
            )

            if (useHorizontalLayout) {
                // Sleek iPadOS horizontal two-column layout centered within 680dp
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 680.dp)
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AudioSheetHeaderBar(
                        onDismiss = onDismiss,
                        onStop = {
                            audioManager.stop()
                            onDismiss()
                        },
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        // Left Column: 184dp artwork card + encrypted badge
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AudioArtworkCard(
                                size = 184.dp,
                                iconSize = 68.dp,
                            )
                            if (currentTrack?.isEncrypted == true) {
                                EncryptedAudioBadge()
                            }
                        }

                        // Right Column: title, server/queue index, error, seek slider, transport controls
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = currentTrack?.title.orEmpty(),
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = colors.label,
                                textAlign = TextAlign.Start,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = serverSub,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondaryLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            if (!errorMessage.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                AudioErrorBanner(errorMessage = errorMessage.orEmpty())
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            AudioSeekSection(
                                displayedTime = displayedTime,
                                safeDur = safeDur,
                                onValueChange = { value ->
                                    isDraggingSlider = true
                                    sliderTime = value.toDouble()
                                },
                                onValueChangeFinished = {
                                    val target = sliderTime
                                    isDraggingSlider = false
                                    audioManager.seekTo(target)
                                },
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            AudioTransportRow(
                                isPlaying = isPlaying,
                                hasTrack = currentTrack != null,
                                canPrev = canPrev,
                                canNext = canNext,
                                rimBrush = rimBrush,
                                onPrevious = { audioManager.previous() },
                                onTogglePlayPause = { audioManager.togglePlayPause() },
                                onNext = { audioManager.next() },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))
                }
            } else {
                // Compact phone / narrow window vertical layout (100% unchanged)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AudioSheetHeaderBar(
                        onDismiss = onDismiss,
                        onStop = {
                            audioManager.stop()
                            onDismiss()
                        },
                    )

                    Spacer(modifier = Modifier.height(22.dp))

                    // Artwork gradient card matching iOS 220x220 rounded-32 gradient card
                    AudioArtworkCard(
                        size = 216.dp,
                        iconSize = 80.dp,
                    )

                    Spacer(modifier = Modifier.height(22.dp))

                    // Encrypted privacy indicator badge
                    if (currentTrack?.isEncrypted == true) {
                        EncryptedAudioBadge()
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    // Title & server name
                    Text(
                        text = currentTrack?.title.orEmpty(),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = colors.label,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = serverSub,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    // Error banner
                    if (!errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AudioErrorBanner(errorMessage = errorMessage.orEmpty())
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Seek slider + time row
                    AudioSeekSection(
                        displayedTime = displayedTime,
                        safeDur = safeDur,
                        onValueChange = { value ->
                            isDraggingSlider = true
                            sliderTime = value.toDouble()
                        },
                        onValueChangeFinished = {
                            val target = sliderTime
                            isDraggingSlider = false
                            audioManager.seekTo(target)
                        },
                    )

                    Spacer(modifier = Modifier.height(22.dp))

                    // Transport buttons row (Prev / Play-Pause / Next)
                    AudioTransportRow(
                        isPlaying = isPlaying,
                        hasTrack = currentTrack != null,
                        canPrev = canPrev,
                        canNext = canNext,
                        rimBrush = rimBrush,
                        onPrevious = { audioManager.previous() },
                        onTogglePlayPause = { audioManager.togglePlayPause() },
                        onNext = { audioManager.next() },
                    )

                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun AudioSheetHeaderBar(
    onDismiss: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = onDismiss) {
            Text(
                text = "收起",
                color = colors.accent,
                style = MaterialTheme.typography.titleSmall,
            )
        }
        Text(
            text = "正在播放",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.label,
        )
        TextButton(onClick = onStop) {
            Text(
                text = "停止",
                color = colors.danger,
                style = MaterialTheme.typography.titleSmall,
            )
        }
    }
}

@Composable
private fun AudioArtworkCard(
    size: Dp,
    iconSize: Dp,
) {
    val artworkShape = RoundedCornerShape(32.dp)
    Box(
        modifier = Modifier
            .size(size)
            .shadow(
                elevation = 20.dp,
                shape = artworkShape,
                ambientColor = IosPurpleDark.copy(alpha = 0.35f),
                spotColor = IosPurpleDark.copy(alpha = 0.35f),
            )
            .clip(artworkShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        IosPurpleDark.copy(alpha = 0.85f),
                        AmbientBlue.copy(alpha = 0.85f),
                        AmbientCyan.copy(alpha = 0.78f),
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.92f),
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun EncryptedAudioBadge() {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(colors.warning.copy(alpha = if (colors.isDark) 0.22f else 0.14f))
            .border(
                width = 0.5.dp,
                color = colors.warning.copy(alpha = 0.45f),
                shape = CircleShape,
            )
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = colors.warning,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = "加密音频 · 锁屏隐私保护已启用",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.warning,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AudioErrorBanner(errorMessage: String) {
    val colors = LocalOpenListColors.current
    Text(
        text = errorMessage,
        style = MaterialTheme.typography.bodySmall,
        color = colors.danger,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.danger.copy(alpha = 0.12f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun AudioSeekSection(
    displayedTime: Double,
    safeDur: Double,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Slider(
        value = if (safeDur > 0.0) displayedTime.toFloat() else 0f,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = 0f..safeDur.toFloat().coerceAtLeast(1f),
        enabled = safeDur > 0.0,
        colors = SliderDefaults.colors(
            thumbColor = IosTealDark,
            activeTrackColor = IosTealDark,
            inactiveTrackColor = colors.separator.copy(alpha = 0.35f),
        ),
        modifier = Modifier.fillMaxWidth(),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = Formatters.formatDuration(displayedTime),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = colors.secondaryLabel,
        )
        Text(
            text = Formatters.formatDuration(safeDur),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = colors.secondaryLabel,
        )
    }
}

@Composable
private fun AudioTransportRow(
    isPlaying: Boolean,
    hasTrack: Boolean,
    canPrev: Boolean,
    canNext: Boolean,
    rimBrush: Brush,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(colors.glassCapsuleSurface)
                .border(0.75.dp, rimBrush, CircleShape)
                .clickable(enabled = canPrev, onClick = onPrevious),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = "上一首",
                tint = colors.label.copy(alpha = if (canPrev) 1f else 0.32f),
                modifier = Modifier.size(28.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(72.dp)
                .shadow(
                    elevation = 10.dp,
                    shape = CircleShape,
                    ambientColor = colors.accent.copy(alpha = 0.35f),
                    spotColor = colors.accent.copy(alpha = 0.35f),
                )
                .clip(CircleShape)
                .background(colors.accent.copy(alpha = if (colors.isDark) 0.42f else 0.22f))
                .background(colors.glassCapsuleSurface.copy(alpha = 0.45f))
                .border(0.75.dp, rimBrush, CircleShape)
                .clickable(enabled = hasTrack, onClick = onTogglePlayPause),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "暂停" else "播放",
                tint = colors.label,
                modifier = Modifier.size(38.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(colors.glassCapsuleSurface)
                .border(0.75.dp, rimBrush, CircleShape)
                .clickable(enabled = canNext, onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = "下一首",
                tint = colors.label.copy(alpha = if (canNext) 1f else 0.32f),
                modifier = Modifier.size(28.dp),
            )
        }
    }
}
