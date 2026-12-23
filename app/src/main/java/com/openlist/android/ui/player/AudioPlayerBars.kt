package com.openlist.android.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.ui.theme.AmbientBlue
import com.openlist.android.ui.theme.AmbientCyan
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosOrangeDark
import com.openlist.android.ui.theme.IosPurpleDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.max

private val SLEEP_TIMER_PRESETS_MIN = listOf(0, 15, 30, 45, 60)

/**
 * Floating iOS 26 Liquid Glass mini audio bar docked above the bottom navigation bar.
 * Displays artwork tile, title, artist/time, play/pause, next track, and close actions
 * framed by a luminous directional specular rim.
 */
@Composable
fun MiniAudioPlayerBar(
    audioManager: AudioPlayerManager,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentTrack by audioManager.currentTrack.collectAsStateWithLifecycle()
    val queue by audioManager.queue.collectAsStateWithLifecycle()
    val currentIndex by audioManager.currentIndex.collectAsStateWithLifecycle()
    val isPlaying by audioManager.isPlaying.collectAsStateWithLifecycle()
    val positionSeconds by audioManager.positionSeconds.collectAsStateWithLifecycle()
    val durationSeconds by audioManager.durationSeconds.collectAsStateWithLifecycle()

    val track = currentTrack ?: return
    val colors = LocalOpenListColors.current
    val haptic = LocalHapticFeedback.current
    val capsuleShape = RoundedCornerShape(26.dp)
    val canNext = currentIndex < queue.lastIndex

    val rimBrush = remember(colors.isDark) {
        Brush.linearGradient(
            colors = if (colors.isDark) {
                listOf(
                    Color.White.copy(alpha = 0.44f),
                    Color.White.copy(alpha = 0.16f),
                    Color.White.copy(alpha = 0.08f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.92f),
                    Color.White.copy(alpha = 0.45f),
                    Color.Black.copy(alpha = 0.06f),
                )
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (colors.isDark) 16.dp else 10.dp,
                shape = capsuleShape,
                ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.14f),
                spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.14f),
            )
            .clip(capsuleShape)
            .background(colors.glassCapsuleSurface)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        colors.purple.copy(alpha = if (colors.isDark) 0.10f else 0.05f),
                        Color.Transparent,
                        colors.teal.copy(alpha = if (colors.isDark) 0.08f else 0.04f),
                    ),
                ),
            )
            .border(width = 0.85.dp, brush = rimBrush, shape = capsuleShape)
            .clickable(onClick = onExpand),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = if (durationSeconds > 0.0) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Artwork gradient tile with specular rim & shadow
            val thumbShape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .shadow(
                        elevation = 6.dp,
                        shape = thumbShape,
                        ambientColor = colors.purple.copy(alpha = 0.35f),
                        spotColor = colors.purple.copy(alpha = 0.35f),
                    )
                    .clip(thumbShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(colors.purple, AmbientBlue, colors.teal),
                        ),
                    )
                    .border(
                        width = 0.6.dp,
                        color = Color.White.copy(alpha = 0.34f),
                        shape = thumbShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
                if (track.isEncrypted) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(2.dp)
                            .size(13.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.68f)),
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

            // Title & artist/server + time metadata
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildString {
                    if (track.serverName.isNotBlank()) {
                        append(track.serverName)
                    }
                    if (durationSeconds > 0.0) {
                        if (isNotEmpty()) append(" · ")
                        append("${Formatters.formatDuration(positionSeconds)} / ${Formatters.formatDuration(durationSeconds)}")
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = if (durationSeconds > 0.0) FontFamily.Monospace else FontFamily.Default,
                        fontSize = 11.sp,
                    ),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Play / Pause button
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    audioManager.togglePlayPause()
                },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = colors.label,
                    modifier = Modifier.size(22.dp),
                )
            }

            // Next track button (when queue has multiple tracks)
            if (queue.size > 1) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        audioManager.next()
                    },
                    enabled = canNext,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = colors.label.copy(alpha = if (canNext) 0.92f else 0.30f),
                        modifier = Modifier.size(20.dp),
                    )
                }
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
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        if (durationSeconds > 0.0) {
            val ratio = (positionSeconds / durationSeconds).coerceIn(0.0, 1.0).toFloat()
            LinearProgressIndicator(
                progress = { ratio },
                color = colors.accent,
                trackColor = colors.separator.copy(alpha = 0.22f),
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(2.5.dp),
            )
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

/**
 * Expanded iOS 26 Liquid Glass audio player modal bottom sheet with ambient artwork glow,
 * jump-free scrub slider, transport controls, sleep timer, and interactive queue selector.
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
    val haptic = LocalHapticFeedback.current
    val useHorizontalLayout = layoutInfo.isTabletOrWide &&
        (layoutInfo.isLandscape || layoutInfo.widthDp >= 700.dp)

    val currentTrack by audioManager.currentTrack.collectAsStateWithLifecycle()
    val queue by audioManager.queue.collectAsStateWithLifecycle()
    val currentIndex by audioManager.currentIndex.collectAsStateWithLifecycle()
    val isPlaying by audioManager.isPlaying.collectAsStateWithLifecycle()
    val positionSeconds by audioManager.positionSeconds.collectAsStateWithLifecycle()
    val durationSeconds by audioManager.durationSeconds.collectAsStateWithLifecycle()
    val errorMessage by audioManager.errorMessage.collectAsStateWithLifecycle()

    // Jump-free scrubbing state: track active drag + brief post-seek hold window
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubTime by remember { mutableDoubleStateOf(0.0) }
    var pendingSeekTarget by remember { mutableStateOf<Double?>(null) }

    // Secondary Liquid Glass pill controls (Sleep Timer & Queue drawer)
    var sleepRemainingSeconds by remember { mutableIntStateOf(0) }
    var showSleepMenu by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }

    // Reset scrub state whenever track switches
    LaunchedEffect(currentTrack?.id) {
        isScrubbing = false
        pendingSeekTarget = null
        scrubTime = 0.0
    }

    // Clear pending seek hold once player position catches up or after 900ms
    LaunchedEffect(pendingSeekTarget) {
        val target = pendingSeekTarget ?: return@LaunchedEffect
        delay(900L)
        if (pendingSeekTarget == target) {
            pendingSeekTarget = null
        }
    }
    LaunchedEffect(positionSeconds, pendingSeekTarget) {
        val target = pendingSeekTarget ?: return@LaunchedEffect
        if (abs(positionSeconds - target) < 1.2) {
            pendingSeekTarget = null
        }
    }

    // Active Sleep Timer countdown
    LaunchedEffect(sleepRemainingSeconds > 0) {
        if (sleepRemainingSeconds <= 0) return@LaunchedEffect
        while (isActive && sleepRemainingSeconds > 0) {
            delay(1_000L)
            sleepRemainingSeconds = (sleepRemainingSeconds - 1).coerceAtLeast(0)
            if (sleepRemainingSeconds == 0) {
                if (audioManager.isPlaying.value) {
                    audioManager.togglePlayPause()
                }
                break
            }
        }
    }

    val serverSub = buildString {
        append(currentTrack?.serverName.orEmpty())
        if (queue.size > 1) {
            if (isNotEmpty()) append(" · ")
            append("${currentIndex + 1} / ${queue.size}")
        }
    }
    val safeDur = durationSeconds.coerceAtLeast(0.0)
    val displayedTime = when {
        isScrubbing -> scrubTime.coerceIn(0.0, maxOf(safeDur, 0.0))
        pendingSeekTarget != null -> pendingSeekTarget!!.coerceIn(0.0, maxOf(safeDur, 0.0))
        else -> positionSeconds.coerceIn(0.0, maxOf(safeDur, 0.0))
    }
    val canPrev = currentIndex > 0 || positionSeconds > 3.0
    val canNext = currentIndex < queue.lastIndex

    val rimBrush = remember(colors.isDark) {
        Brush.linearGradient(
            colors = if (colors.isDark) {
                listOf(
                    Color.White.copy(alpha = 0.44f),
                    Color.White.copy(alpha = 0.16f),
                    Color.White.copy(alpha = 0.06f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.90f),
                    Color.White.copy(alpha = 0.42f),
                    Color.Black.copy(alpha = 0.06f),
                )
            },
        )
    }

    fun commitSeek(target: Double) {
        val clamped = if (safeDur > 0.0) target.coerceIn(0.0, safeDur) else target.coerceAtLeast(0.0)
        pendingSeekTarget = clamped
        audioManager.seekTo(clamped)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.groupedBackground,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        dragHandle = null,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            // Layered ambient artwork glow backdrop
            AmbientGlassBackground(
                modifier = Modifier.matchParentSize(),
            )
            AudioArtworkAmbientGlow(
                isDark = colors.isDark,
                isPlaying = isPlaying,
                modifier = Modifier.matchParentSize(),
            )

            if (useHorizontalLayout) {
                // Sleek iPadOS horizontal two-column layout (.widthIn BEFORE .fillMaxWidth)
                Column(
                    modifier = Modifier
                        .widthIn(max = 720.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AudioGlassDragHandle()

                    AudioSheetHeaderBar(
                        onDismiss = onDismiss,
                        onStop = {
                            audioManager.stop()
                            onDismiss()
                        },
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        // Left Column: artwork card + encrypted badge
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AudioArtworkCard(
                                size = 196.dp,
                                iconSize = 72.dp,
                                isPlaying = isPlaying,
                            )
                            if (currentTrack?.isEncrypted == true) {
                                EncryptedAudioBadge()
                            }
                        }

                        // Right Column: title, server/queue index, error, glass scrub bar, transport, utility pills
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

                            Spacer(modifier = Modifier.height(14.dp))

                            AudioSeekSection(
                                displayedTime = displayedTime,
                                safeDur = safeDur,
                                rimBrush = rimBrush,
                                onValueChange = { value ->
                                    isScrubbing = true
                                    scrubTime = value.toDouble()
                                },
                                onValueChangeFinished = {
                                    if (isScrubbing) {
                                        val target = scrubTime
                                        isScrubbing = false
                                        commitSeek(target)
                                    }
                                },
                            )

                            Spacer(modifier = Modifier.height(14.dp))

                            AudioTransportRow(
                                isPlaying = isPlaying,
                                hasTrack = currentTrack != null,
                                canPrev = canPrev,
                                canNext = canNext,
                                rimBrush = rimBrush,
                                onPrevious = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    audioManager.previous()
                                },
                                onTogglePlayPause = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    audioManager.togglePlayPause()
                                },
                                onNext = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    audioManager.next()
                                },
                            )

                            Spacer(modifier = Modifier.height(14.dp))

                            AudioSecondaryUtilityRow(
                                hasDuration = safeDur > 0.0,
                                queueSize = queue.size,
                                sleepRemainingSeconds = sleepRemainingSeconds,
                                showSleepMenu = showSleepMenu,
                                rimBrush = rimBrush,
                                onSkipBack = { commitSeek(displayedTime - 15.0) },
                                onSkipForward = { commitSeek(displayedTime + 15.0) },
                                onToggleSleepMenu = { showSleepMenu = !showSleepMenu },
                                onDismissSleepMenu = { showSleepMenu = false },
                                onSelectSleepMinutes = { mins ->
                                    showSleepMenu = false
                                    sleepRemainingSeconds = mins * 60
                                },
                                onOpenQueue = { showQueueSheet = true },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                }
            } else {
                // Compact phone / narrow window vertical layout
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AudioGlassDragHandle()

                    AudioSheetHeaderBar(
                        onDismiss = onDismiss,
                        onStop = {
                            audioManager.stop()
                            onDismiss()
                        },
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    AudioArtworkCard(
                        size = 224.dp,
                        iconSize = 82.dp,
                        isPlaying = isPlaying,
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    if (currentTrack?.isEncrypted == true) {
                        EncryptedAudioBadge()
                        Spacer(modifier = Modifier.height(10.dp))
                    }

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

                    if (!errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AudioErrorBanner(errorMessage = errorMessage.orEmpty())
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    AudioSeekSection(
                        displayedTime = displayedTime,
                        safeDur = safeDur,
                        rimBrush = rimBrush,
                        onValueChange = { value ->
                            isScrubbing = true
                            scrubTime = value.toDouble()
                        },
                        onValueChangeFinished = {
                            if (isScrubbing) {
                                val target = scrubTime
                                isScrubbing = false
                                commitSeek(target)
                            }
                        },
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    AudioTransportRow(
                        isPlaying = isPlaying,
                        hasTrack = currentTrack != null,
                        canPrev = canPrev,
                        canNext = canNext,
                        rimBrush = rimBrush,
                        onPrevious = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            audioManager.previous()
                        },
                        onTogglePlayPause = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            audioManager.togglePlayPause()
                        },
                        onNext = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            audioManager.next()
                        },
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    AudioSecondaryUtilityRow(
                        hasDuration = safeDur > 0.0,
                        queueSize = queue.size,
                        sleepRemainingSeconds = sleepRemainingSeconds,
                        showSleepMenu = showSleepMenu,
                        rimBrush = rimBrush,
                        onSkipBack = { commitSeek(displayedTime - 15.0) },
                        onSkipForward = { commitSeek(displayedTime + 15.0) },
                        onToggleSleepMenu = { showSleepMenu = !showSleepMenu },
                        onDismissSleepMenu = { showSleepMenu = false },
                        onSelectSleepMinutes = { mins ->
                            showSleepMenu = false
                            sleepRemainingSeconds = mins * 60
                        },
                        onOpenQueue = { showQueueSheet = true },
                    )

                    Spacer(modifier = Modifier.height(18.dp))
                }
            }
        }
    }

    // Queue Selector ModalBottomSheet
    if (showQueueSheet && queue.isNotEmpty()) {
        AudioQueueSheet(
            queue = queue,
            currentIndex = currentIndex,
            onSelectTrack = { idx ->
                showQueueSheet = false
                if (idx != currentIndex) {
                    audioManager.playQueue(queue, idx)
                }
            },
            onDismiss = { showQueueSheet = false },
        )
    }
}

@Composable
private fun AudioGlassDragHandle() {
    val colors = LocalOpenListColors.current
    Box(
        modifier = Modifier
            .padding(top = 2.dp, bottom = 6.dp)
            .width(38.dp)
            .height(4.dp)
            .clip(CircleShape)
            .background(
                if (colors.isDark) Color.White.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.16f),
            ),
    )
}

@Composable
private fun AudioArtworkAmbientGlow(
    isDark: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val glowStrength by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.55f,
        animationSpec = spring(stiffness = 180f, dampingRatio = 0.9f),
        label = "audioAmbientGlow",
    )
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val baseDim = max(w, h).coerceAtLeast(1f)
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    IosPurpleDark.copy(alpha = (if (isDark) 0.24f else 0.11f) * glowStrength),
                    Color.Transparent,
                ),
                center = Offset(w * 0.35f, h * 0.24f),
                radius = baseDim * 0.58f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    AmbientCyan.copy(alpha = (if (isDark) 0.18f else 0.08f) * glowStrength),
                    Color.Transparent,
                ),
                center = Offset(w * 0.75f, h * 0.38f),
                radius = baseDim * 0.52f,
            ),
        )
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
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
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
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
            )
        }
    }
}

@Composable
private fun AudioArtworkCard(
    size: Dp,
    iconSize: Dp,
    isPlaying: Boolean,
) {
    val scale by animateFloatAsState(
        targetValue = if (isPlaying) 1.0f else 0.94f,
        animationSpec = spring(stiffness = 320f, dampingRatio = 0.78f),
        label = "audioArtworkScale",
    )
    val artworkShape = RoundedCornerShape(32.dp)
    val specularRim = remember {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.50f),
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.05f),
            ),
        )
    }
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (isPlaying) 24.dp else 14.dp,
                shape = artworkShape,
                ambientColor = IosPurpleDark.copy(alpha = 0.42f),
                spotColor = AmbientBlue.copy(alpha = 0.36f),
            )
            .clip(artworkShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        IosPurpleDark.copy(alpha = 0.90f),
                        AmbientBlue.copy(alpha = 0.88f),
                        AmbientCyan.copy(alpha = 0.80f),
                    ),
                ),
            )
            .border(width = 1.dp, brush = specularRim, shape = artworkShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.94f),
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
            .border(0.5.dp, colors.danger.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun AudioSeekSection(
    displayedTime: Double,
    safeDur: Double,
    rimBrush: Brush,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val containerShape = RoundedCornerShape(18.dp)
    val remaining = (safeDur - displayedTime).coerceAtLeast(0.0)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(colors.glassSurface)
            .border(0.65.dp, rimBrush, containerShape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Slider(
            value = if (safeDur > 0.0) displayedTime.toFloat().coerceIn(0f, safeDur.toFloat()) else 0f,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = 0f..safeDur.toFloat().coerceAtLeast(1f),
            enabled = safeDur > 0.0,
            colors = SliderDefaults.colors(
                thumbColor = if (colors.isDark) Color.White else colors.accent,
                activeTrackColor = IosTealDark,
                inactiveTrackColor = colors.separator.copy(alpha = 0.35f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = Formatters.formatDuration(displayedTime),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.secondaryLabel,
            )
            Text(
                text = if (safeDur > 0.0) "-${Formatters.formatDuration(remaining)}" else Formatters.formatDuration(safeDur),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.secondaryLabel,
            )
        }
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
        horizontalArrangement = Arrangement.spacedBy(26.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .shadow(
                    elevation = if (colors.isDark) 8.dp else 4.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.24f),
                    spotColor = Color.Black.copy(alpha = 0.24f),
                )
                .clip(CircleShape)
                .background(colors.glassCapsuleSurface)
                .border(0.8.dp, rimBrush, CircleShape)
                .clickable(enabled = canPrev, onClick = onPrevious),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = "上一首",
                tint = colors.label.copy(alpha = if (canPrev) 1f else 0.30f),
                modifier = Modifier.size(28.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(72.dp)
                .shadow(
                    elevation = 14.dp,
                    shape = CircleShape,
                    ambientColor = colors.accent.copy(alpha = 0.42f),
                    spotColor = colors.accent.copy(alpha = 0.42f),
                )
                .clip(CircleShape)
                .background(colors.accent.copy(alpha = if (colors.isDark) 0.46f else 0.24f))
                .background(colors.glassCapsuleSurface.copy(alpha = 0.40f))
                .border(1.dp, rimBrush, CircleShape)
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
                .shadow(
                    elevation = if (colors.isDark) 8.dp else 4.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.24f),
                    spotColor = Color.Black.copy(alpha = 0.24f),
                )
                .clip(CircleShape)
                .background(colors.glassCapsuleSurface)
                .border(0.8.dp, rimBrush, CircleShape)
                .clickable(enabled = canNext, onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = "下一首",
                tint = colors.label.copy(alpha = if (canNext) 1f else 0.30f),
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun AudioSecondaryUtilityRow(
    hasDuration: Boolean,
    queueSize: Int,
    sleepRemainingSeconds: Int,
    showSleepMenu: Boolean,
    rimBrush: Brush,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onToggleSleepMenu: () -> Unit,
    onDismissSleepMenu: () -> Unit,
    onSelectSleepMinutes: (Int) -> Unit,
    onOpenQueue: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AudioUtilityGlassPill(
            icon = Icons.Rounded.Replay10,
            label = "-15s",
            enabled = hasDuration,
            highlighted = false,
            rimBrush = rimBrush,
            onClick = onSkipBack,
        )

        AudioUtilityGlassPill(
            icon = Icons.Rounded.Forward10,
            label = "+15s",
            enabled = hasDuration,
            highlighted = false,
            rimBrush = rimBrush,
            onClick = onSkipForward,
        )

        // Sleep timer pill with dropdown menu
        Box {
            val sleepLabel = if (sleepRemainingSeconds > 0) {
                Formatters.formatDuration(sleepRemainingSeconds.toDouble())
            } else {
                "定时"
            }
            AudioUtilityGlassPill(
                icon = Icons.Rounded.Bedtime,
                label = sleepLabel,
                enabled = true,
                highlighted = sleepRemainingSeconds > 0,
                highlightColor = IosOrangeDark,
                rimBrush = rimBrush,
                onClick = onToggleSleepMenu,
            )

            DropdownMenu(
                expanded = showSleepMenu,
                onDismissRequest = onDismissSleepMenu,
                modifier = Modifier.background(if (colors.isDark) Color(0xF21C1D24) else colors.cardBackground),
            ) {
                SLEEP_TIMER_PRESETS_MIN.forEach { mins ->
                    val label = if (mins == 0) "关闭定时停止" else "${mins} 分钟后暂停"
                    val selected = (mins == 0 && sleepRemainingSeconds == 0) ||
                        (mins > 0 && sleepRemainingSeconds in ((mins - 1) * 60 + 1)..(mins * 60))
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = label,
                                color = if (selected) IosOrangeDark else colors.label,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        trailingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = IosOrangeDark,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = { onSelectSleepMinutes(mins) },
                    )
                }
            }
        }

        if (queueSize > 1) {
            AudioUtilityGlassPill(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                label = "队列 ($queueSize)",
                enabled = true,
                highlighted = false,
                rimBrush = rimBrush,
                onClick = onOpenQueue,
            )
        }
    }
}

@Composable
private fun AudioUtilityGlassPill(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    highlighted: Boolean,
    rimBrush: Brush,
    highlightColor: Color = LocalOpenListColors.current.accent,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val fg = when {
        !enabled -> colors.tertiaryLabel
        highlighted -> highlightColor
        else -> colors.label
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(
                if (highlighted) {
                    highlightColor.copy(alpha = if (colors.isDark) 0.22f else 0.14f)
                } else {
                    colors.glassCapsuleSurface
                },
            )
            .border(
                width = 0.7.dp,
                brush = if (highlighted) {
                    Brush.linearGradient(listOf(highlightColor.copy(alpha = 0.55f), highlightColor.copy(alpha = 0.18f)))
                } else {
                    rimBrush
                },
                shape = CircleShape,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontFamily = if (label.contains(":") || label.endsWith("s")) FontFamily.Monospace else FontFamily.Default,
            ),
            color = fg,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioQueueSheet(
    queue: List<AudioTrackItem>,
    currentIndex: Int,
    onSelectTrack: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()

    LaunchedEffect(currentIndex) {
        if (currentIndex in queue.indices) {
            runCatching { listState.scrollToItem((currentIndex - 1).coerceAtLeast(0)) }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = if (colors.isDark) Color(0xF215161D) else colors.cardBackground,
        contentColor = colors.label,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "播放队列 (${queue.size})",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.label,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${currentIndex + 1} / ${queue.size}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = colors.secondaryLabel,
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = queue,
                    key = { idx, item -> "$idx|${item.id}" },
                ) { idx, track ->
                    val selected = idx == currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) colors.accent.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { onSelectTrack(idx) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "${idx + 1}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = if (selected) colors.accent else colors.secondaryLabel,
                            modifier = Modifier.width(24.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (selected) colors.accent else colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = track.serverName,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.secondaryLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = "正在播放",
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (idx < queue.lastIndex) {
                        IosHairlineDivider(startIndent = 34.dp)
                    }
                }
            }
        }
    }
}
