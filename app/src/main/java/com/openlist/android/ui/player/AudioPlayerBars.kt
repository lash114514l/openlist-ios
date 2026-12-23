package com.openlist.android.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.media3.common.Player
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.openlist.android.core.util.Formatters
import com.openlist.android.service.AudioPlayerManager
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.ui.theme.AmbientBlue
import com.openlist.android.ui.theme.AmbientCyan
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.AmbientIndigo
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassFloatingBar
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosOrangeDark
import com.openlist.android.ui.theme.IosPurpleDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalContentBackdrop
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.liquidGlass
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.max

private val SLEEP_TIMER_PRESETS_MIN = listOf(0, 15, 30, 45, 60)

/**
 * Floating iOS 26 Liquid Glass mini audio capsule docked above the bottom navigation bar.
 * Automatically inherits [LocalContentBackdrop] from the root shell so live scrolling file lists
 * and media posters refract smoothly through the capsule with chromatic lens highlights.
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
    val capsuleShape = RoundedCornerShape(24.dp)
    val canNext = currentIndex < queue.lastIndex

    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = capsuleShape,
                elevated = true,
                blurRadius = 18.dp,
                chromaticAberration = true,
            )
            .clickable(onClick = onExpand),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 10.dp,
                    end = 10.dp,
                    top = 8.dp,
                    bottom = if (durationSeconds > 0.0) 6.dp else 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            // Artwork gradient tile with specular rim & shadow
            val thumbShape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .shadow(
                        elevation = 6.dp,
                        shape = thumbShape,
                        ambientColor = colors.purple.copy(alpha = 0.36f),
                        spotColor = colors.purple.copy(alpha = 0.36f),
                    )
                    .clip(thumbShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(colors.purple, AmbientBlue, colors.teal),
                        ),
                    )
                    .border(
                        width = 0.65.dp,
                        color = Color.White.copy(alpha = 0.38f),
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

            // Circular Liquid Glass Play / Pause orb
            GlassCircle(
                size = 34.dp,
                clear = true,
                tint = if (isPlaying) colors.accent else null,
                chromaticAberration = false,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    audioManager.togglePlayPause()
                },
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = if (isPlaying) Color.White else colors.label,
                    modifier = Modifier.size(20.dp),
                )
            }

            // Circular Liquid Glass Next track orb (when queue has multiple tracks)
            if (queue.size > 1) {
                GlassCircle(
                    size = 32.dp,
                    clear = true,
                    chromaticAberration = false,
                    onClick = if (canNext) {
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            audioManager.next()
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.graphicsLayer { alpha = if (canNext) 1f else 0.42f },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = colors.label,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Subtle circular stop & close orb
            GlassCircle(
                size = 28.dp,
                clear = true,
                chromaticAberration = false,
                onClick = { audioManager.stop() },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "停止音频",
                    tint = colors.secondaryLabel,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        // Luminous Apple Music hairline progress bar
        if (durationSeconds > 0.0) {
            val ratio = (positionSeconds / durationSeconds).coerceIn(0.0, 1.0).toFloat()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(
                        if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f),
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(ratio)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(colors.accent, IosTealDark),
                            ),
                        ),
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
        }
    }
}

/**
 * Expanded iOS 26 Liquid Glass audio player modal bottom sheet hosted inside a
 * [LiquidGlassBackdropHost] so floating transport docks, scrub controls, and utility pills
 * refract the live ambient artwork wash beneath them with zero self-sampling recursion.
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
    val shuffleEnabled by audioManager.shuffleModeEnabled.collectAsStateWithLifecycle()
    val repeatMode by audioManager.repeatMode.collectAsStateWithLifecycle()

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
    val canNext = currentIndex < queue.lastIndex ||
        repeatMode == Player.REPEAT_MODE_ALL ||
        shuffleEnabled

    fun commitSeek(target: Double) {
        val clamped = if (safeDur > 0.0) target.coerceIn(0.0, safeDur) else target.coerceAtLeast(0.0)
        pendingSeekTarget = clamped
        audioManager.seekTo(clamped)
    }

    val sheetShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.groupedBackground,
        shape = sheetShape,
        dragHandle = null,
    ) {
        val hostModifier = if (useHorizontalLayout) {
            Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .clip(sheetShape)
        } else {
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .clip(sheetShape)
        }

        LiquidGlassBackdropHost(
            modifier = hostModifier,
            content = {
                // Full-bleed ambient artwork color wash & atmospheric scrim captured into layerBackdrop
                Box(modifier = Modifier.fillMaxSize()) {
                    AmbientGlassBackground(modifier = Modifier.fillMaxSize())
                    AudioArtworkAmbientGlow(
                        isDark = colors.isDark,
                        isPlaying = isPlaying,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = if (colors.isDark) {
                                        listOf(
                                            Color.Black.copy(alpha = 0.16f),
                                            Color.Black.copy(alpha = 0.28f),
                                            Color.Black.copy(alpha = 0.44f),
                                        )
                                    } else {
                                        listOf(
                                            Color.White.copy(alpha = 0.14f),
                                            Color.White.copy(alpha = 0.08f),
                                            Color.White.copy(alpha = 0.22f),
                                        )
                                    },
                                ),
                            ),
                    )
                }
            },
            overlay = {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    if (useHorizontalLayout) {
                        // Sleek iPadOS horizontal two-column layout (.widthIn BEFORE .fillMaxWidth)
                        Column(
                            modifier = Modifier
                                .widthIn(max = 760.dp)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp, vertical = 12.dp),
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

                            Spacer(modifier = Modifier.height(16.dp))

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
                                        size = 204.dp,
                                        iconSize = 74.dp,
                                        isPlaying = isPlaying,
                                    )
                                    if (currentTrack?.isEncrypted == true) {
                                        EncryptedAudioBadge()
                                    }
                                }

                                // Right Column: title, server/queue index, error, glass scrub bar, transport dock, utility pills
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

                                    Spacer(modifier = Modifier.height(16.dp))

                                    AudioTransportDock(
                                        isPlaying = isPlaying,
                                        hasTrack = currentTrack != null,
                                        canPrev = canPrev,
                                        canNext = canNext,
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

                                    Spacer(modifier = Modifier.height(16.dp))

                                    AudioSecondaryUtilityRow(
                                        hasDuration = safeDur > 0.0,
                                        queueSize = queue.size,
                                        shuffleEnabled = shuffleEnabled,
                                        repeatMode = repeatMode,
                                        sleepRemainingSeconds = sleepRemainingSeconds,
                                        showSleepMenu = showSleepMenu,
                                        onToggleShuffle = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            audioManager.toggleShuffle()
                                        },
                                        onCycleRepeat = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            audioManager.cycleRepeatMode()
                                        },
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
                        // Compact phone / narrow window vertical Apple Music iOS 26 layout
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp, vertical = 12.dp),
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

                            Spacer(modifier = Modifier.height(20.dp))

                            AudioArtworkCard(
                                size = 236.dp,
                                iconSize = 86.dp,
                                isPlaying = isPlaying,
                            )

                            Spacer(modifier = Modifier.height(22.dp))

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

                            Spacer(modifier = Modifier.height(20.dp))

                            AudioSeekSection(
                                displayedTime = displayedTime,
                                safeDur = safeDur,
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

                            Spacer(modifier = Modifier.height(22.dp))

                            AudioTransportDock(
                                isPlaying = isPlaying,
                                hasTrack = currentTrack != null,
                                canPrev = canPrev,
                                canNext = canNext,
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

                            Spacer(modifier = Modifier.height(20.dp))

                            AudioSecondaryUtilityRow(
                                hasDuration = safeDur > 0.0,
                                queueSize = queue.size,
                                shuffleEnabled = shuffleEnabled,
                                repeatMode = repeatMode,
                                sleepRemainingSeconds = sleepRemainingSeconds,
                                showSleepMenu = showSleepMenu,
                                onToggleShuffle = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    audioManager.toggleShuffle()
                                },
                                onCycleRepeat = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    audioManager.cycleRepeatMode()
                                },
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

                            Spacer(modifier = Modifier.height(20.dp))
                        }
                    }
                }
            },
        )
    }

    // Frosted Liquid Glass Queue Selector ModalBottomSheet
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
            .padding(top = 2.dp, bottom = 10.dp)
            .width(42.dp)
            .height(4.5.dp)
            .clip(CircleShape)
            .background(
                if (colors.isDark) Color.White.copy(alpha = 0.34f) else Color.Black.copy(alpha = 0.18f),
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
        targetValue = if (isPlaying) 1f else 0.60f,
        animationSpec = spring(stiffness = 180f, dampingRatio = 0.9f),
        label = "audioAmbientGlow",
    )
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val baseDim = max(w, h).coerceAtLeast(1f)
        // Upper-left vibrant violet/purple artwork bloom
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    IosPurpleDark.copy(alpha = (if (isDark) 0.42f else 0.22f) * glowStrength),
                    IosPurpleDark.copy(alpha = (if (isDark) 0.16f else 0.08f) * glowStrength),
                    Color.Transparent,
                ),
                center = Offset(w * 0.28f, h * 0.20f),
                radius = baseDim * 0.68f,
            ),
        )
        // Mid-right luminous cyan/teal bloom for transport dock refraction
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    AmbientCyan.copy(alpha = (if (isDark) 0.34f else 0.18f) * glowStrength),
                    IosTealDark.copy(alpha = (if (isDark) 0.14f else 0.06f) * glowStrength),
                    Color.Transparent,
                ),
                center = Offset(w * 0.78f, h * 0.46f),
                radius = baseDim * 0.62f,
            ),
        )
        // Lower luminous indigo/blue bloom beneath transport dock & utility pills
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    AmbientIndigo.copy(alpha = (if (isDark) 0.32f else 0.16f) * glowStrength),
                    AmbientBlue.copy(alpha = (if (isDark) 0.15f else 0.07f) * glowStrength),
                    Color.Transparent,
                ),
                center = Offset(w * 0.44f, h * 0.84f),
                radius = baseDim * 0.64f,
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
        GlassPill(
            clear = true,
            onClick = onDismiss,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
            chromaticAberration = true,
        ) {
            Text(
                text = "收起",
                color = colors.accent,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        }
        Text(
            text = "正在播放",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.label,
        )
        GlassPill(
            clear = true,
            tint = colors.danger,
            onClick = onStop,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
            chromaticAberration = false,
        ) {
            Text(
                text = "停止",
                color = colors.danger,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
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
                Color.White.copy(alpha = 0.56f),
                Color.White.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.06f),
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
                elevation = if (isPlaying) 28.dp else 16.dp,
                shape = artworkShape,
                ambientColor = IosPurpleDark.copy(alpha = 0.46f),
                spotColor = AmbientBlue.copy(alpha = 0.40f),
            )
            .clip(artworkShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        IosPurpleDark.copy(alpha = 0.92f),
                        AmbientBlue.copy(alpha = 0.90f),
                        AmbientCyan.copy(alpha = 0.84f),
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
    GlassPill(
        clear = true,
        tint = colors.warning,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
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
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(14.dp),
                tint = colors.danger,
                clear = true,
                elevated = false,
                blurRadius = 12.dp,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = colors.danger,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AudioSeekSection(
    displayedTime: Double,
    safeDur: Double,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val remaining = (safeDur - displayedTime).coerceAtLeast(0.0)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(20.dp),
                elevated = true,
                blurRadius = 18.dp,
                chromaticAberration = false,
            )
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
private fun AudioTransportDock(
    isPlaying: Boolean,
    hasTrack: Boolean,
    canPrev: Boolean,
    canNext: Boolean,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    GlassFloatingBar(
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        blurRadius = 20.dp,
        chromaticAberration = true,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassCircle(
                size = 52.dp,
                clear = true,
                chromaticAberration = true,
                onClick = if (canPrev) onPrevious else null,
                modifier = Modifier.graphicsLayer { alpha = if (canPrev) 1f else 0.38f },
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "上一首",
                    tint = colors.label,
                    modifier = Modifier.size(28.dp),
                )
            }

            GlassCircle(
                size = 70.dp,
                tint = colors.accent,
                clear = false,
                chromaticAberration = true,
                onClick = if (hasTrack) onTogglePlayPause else null,
                modifier = Modifier.graphicsLayer { alpha = if (hasTrack) 1f else 0.45f },
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(38.dp),
                )
            }

            GlassCircle(
                size = 52.dp,
                clear = true,
                chromaticAberration = true,
                onClick = if (canNext) onNext else null,
                modifier = Modifier.graphicsLayer { alpha = if (canNext) 1f else 0.38f },
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "下一首",
                    tint = colors.label,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

@Composable
private fun AudioSecondaryUtilityRow(
    hasDuration: Boolean,
    queueSize: Int,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    sleepRemainingSeconds: Int,
    showSleepMenu: Boolean,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onToggleSleepMenu: () -> Unit,
    onDismissSleepMenu: () -> Unit,
    onSelectSleepMinutes: (Int) -> Unit,
    onOpenQueue: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val repeatIcon = if (repeatMode == Player.REPEAT_MODE_ONE) {
        Icons.Rounded.RepeatOne
    } else {
        Icons.Rounded.Repeat
    }
    val repeatLabel = when (repeatMode) {
        Player.REPEAT_MODE_ONE -> "单曲"
        Player.REPEAT_MODE_ALL -> "循环"
        else -> "顺序"
    }
    val repeatActive = repeatMode != Player.REPEAT_MODE_OFF

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AudioUtilityGlassPill(
            icon = Icons.Rounded.Shuffle,
            label = if (shuffleEnabled) "随机" else "随机",
            enabled = true,
            highlighted = shuffleEnabled,
            highlightColor = IosTealDark,
            onClick = onToggleShuffle,
        )

        AudioUtilityGlassPill(
            icon = repeatIcon,
            label = repeatLabel,
            enabled = true,
            highlighted = repeatActive,
            highlightColor = IosTealDark,
            onClick = onCycleRepeat,
        )

        AudioUtilityGlassPill(
            icon = Icons.Rounded.Replay10,
            label = "-15s",
            enabled = hasDuration,
            highlighted = false,
            onClick = onSkipBack,
        )

        AudioUtilityGlassPill(
            icon = Icons.Rounded.Forward10,
            label = "+15s",
            enabled = hasDuration,
            highlighted = false,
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
                onClick = onToggleSleepMenu,
            )

            DropdownMenu(
                expanded = showSleepMenu,
                onDismissRequest = onDismissSleepMenu,
                modifier = Modifier.liquidGlass(
                    shape = RoundedCornerShape(14.dp),
                    elevated = true,
                    blurRadius = 18.dp,
                    disableAutoBackdrop = true,
                ),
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
    highlightColor: Color = LocalOpenListColors.current.accent,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val fg = when {
        !enabled -> colors.tertiaryLabel
        highlighted -> highlightColor
        else -> colors.label
    }
    GlassPill(
        clear = !highlighted,
        tint = if (highlighted) highlightColor else null,
        onClick = if (enabled) onClick else null,
        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 7.dp),
        chromaticAberration = highlighted,
        modifier = Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.45f },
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
    val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val sheetBackdrop = rememberLayerBackdrop()

    LaunchedEffect(currentIndex) {
        if (currentIndex in queue.indices) {
            runCatching { listState.scrollToItem((currentIndex - 1).coerceAtLeast(0)) }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = colors.label,
        shape = sheetShape,
        dragHandle = null,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sheetShape),
        ) {
            // Non-recursive sibling ambient backdrop layer for real GPU glass refraction
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .layerBackdrop(sheetBackdrop),
            ) {
                CompositionLocalProvider(LocalContentBackdrop provides null) {
                    AmbientGlassBackground(modifier = Modifier.fillMaxSize())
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
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp)
                        .padding(top = 10.dp, bottom = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AudioGlassDragHandle()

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

                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 20.dp,
                        useBackdrop = true,
                        elevated = true,
                        blurRadius = 18.dp,
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp)
                                .padding(vertical = 6.dp, horizontal = 6.dp),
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
                                        .background(if (selected) colors.accent.copy(alpha = 0.18f) else Color.Transparent)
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
        }
    }
}
