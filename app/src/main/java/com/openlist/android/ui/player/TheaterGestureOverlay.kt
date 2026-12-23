package com.openlist.android.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.openlist.android.core.util.Formatters
import com.openlist.android.ui.theme.IosOrangeDark
import com.openlist.android.ui.theme.IosTealDark
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
enum class VideoAspectMode(
    val label: String,
    val resizeMode: Int,
) {
    FIT("适应", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    FILL("填充", AspectRatioFrameLayout.RESIZE_MODE_ZOOM);

    fun toggled(): VideoAspectMode = if (this == FIT) FILL else FIT
}

sealed interface TheaterGestureHud {
    data class Brightness(val value: Float) : TheaterGestureHud
    data class Volume(val value: Float) : TheaterGestureHud
    data class Seek(val targetSeconds: Double, val deltaSeconds: Double) : TheaterGestureHud
    data class Skip(val deltaSeconds: Int) : TheaterGestureHud
    data class SpeedBoost(val rate: Float) : TheaterGestureHud
}

private enum class TheaterDragMode {
    UNDECIDED,
    BRIGHTNESS,
    VOLUME,
    SEEK,
}

private val PLAYBACK_RATES = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/**
 * Full-featured iOS-parity theater gesture & HUD overlay over the ExoPlayer surface.
 *
 * Supports:
 * - Single tap: toggle HUD (auto-hides after 4s while playing)
 * - Double tap: left `<33%` seek `-10s`, right `>67%` seek `+10s`, center toggle play/pause
 * - Horizontal drag: relative seek with floating target-time and `±Δs` glass HUD
 * - Left vertical drag: window screen brightness with `%` HUD
 * - Right vertical drag: `STREAM_MUSIC` media volume with `%` HUD
 * - Long press while playing: temporary `2.0×` speed boost pill, restores rate on release
 * - Screen gesture lock button locking all gestures except the unlock pill
 */
@Composable
fun TheaterGestureOverlay(
    title: String,
    isPlaying: Boolean,
    currentSeconds: Double,
    durationSeconds: Double,
    bufferedRatio: Float,
    playbackRate: Float,
    aspectMode: VideoAspectMode,
    isFullscreen: Boolean,
    isUsingTranscode: Boolean,
    transcodeProfile: String,
    canEnterPiP: Boolean,
    isInPiPMode: Boolean = false,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Double) -> Unit,
    onChangeRate: (Float) -> Unit,
    onToggleAspectMode: () -> Unit,
    onEnterPiP: () -> Unit,
    onRequestTranscode: () -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    subtitleSlot: @Composable (controlsVisible: Boolean, isLocked: Boolean) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var showControls by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var activeHud by remember { mutableStateOf<TheaterGestureHud?>(null) }
    var hudDismissJob by remember { mutableStateOf<Job?>(null) }
    var showRateMenu by remember { mutableStateOf(false) }

    var surfaceSize by remember { mutableStateOf(IntSize.Zero) }
    var dragMode by remember { mutableStateOf(TheaterDragMode.UNDECIDED) }
    var dragInitialValue by remember { mutableDoubleStateOf(0.0) }
    var dragTotalDelta by remember { mutableStateOf(Offset.Zero) }
    var dragStartOffset by remember { mutableStateOf(Offset.Zero) }
    var lastSeekTarget by remember { mutableStateOf<Double?>(null) }

    var isDraggingSlider by remember { mutableStateOf(false) }
    var sliderTime by remember { mutableDoubleStateOf(0.0) }

    var isSpeedBoosting by remember { mutableStateOf(false) }
    var rateBeforeBoost by remember { mutableFloatStateOf(1.0f) }

    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestCurrentSec by rememberUpdatedState(currentSeconds)
    val latestDurationSec by rememberUpdatedState(durationSeconds)
    val latestPlaybackRate by rememberUpdatedState(playbackRate)
    val latestIsLocked by rememberUpdatedState(isLocked)
    val latestIsSpeedBoosting by rememberUpdatedState(isSpeedBoosting)
    val latestOnTogglePlayPause by rememberUpdatedState(onTogglePlayPause)
    val latestOnSeekTo by rememberUpdatedState(onSeekTo)
    val latestOnChangeRate by rememberUpdatedState(onChangeRate)

    fun showTransientHud(hud: TheaterGestureHud, autoDismiss: Boolean) {
        hudDismissJob?.cancel()
        activeHud = hud
        if (autoDismiss) {
            hudDismissJob = scope.launch {
                delay(900L)
                if (activeHud == hud) {
                    activeHud = null
                }
            }
        }
    }

    fun skipBy(deltaSec: Int) {
        val dur = latestDurationSec
        val rawTarget = latestCurrentSec + deltaSec.toDouble()
        val target = if (dur > 0.0) rawTarget.coerceIn(0.0, dur) else rawTarget.coerceAtLeast(0.0)
        latestOnSeekTo(target)
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        showTransientHud(TheaterGestureHud.Skip(deltaSec), autoDismiss = true)
    }

    fun beginSpeedBoost() {
        if (isSpeedBoosting || latestIsLocked || !latestIsPlaying) return
        rateBeforeBoost = latestPlaybackRate
        isSpeedBoosting = true
        latestOnChangeRate(2.0f)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        showTransientHud(TheaterGestureHud.SpeedBoost(2.0f), autoDismiss = false)
    }

    fun endSpeedBoost() {
        if (!isSpeedBoosting) return
        isSpeedBoosting = false
        latestOnChangeRate(rateBeforeBoost)
        hudDismissJob?.cancel()
        if (activeHud is TheaterGestureHud.SpeedBoost) {
            activeHud = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            hudDismissJob?.cancel()
            if (isSpeedBoosting) {
                isSpeedBoosting = false
                latestOnChangeRate(rateBeforeBoost)
            }
        }
    }

    // Auto-hide controls after 4s while playing
    LaunchedEffect(showControls, isPlaying, isDraggingSlider, dragMode, showRateMenu, isLocked) {
        if (showControls && isPlaying && !isDraggingSlider && dragMode == TheaterDragMode.UNDECIDED && !showRateMenu) {
            delay(4_000L)
            showControls = false
        }
    }

    if (isInPiPMode) {
        Box(modifier = modifier.fillMaxSize()) {
            subtitleSlot(false, true)
        }
        return
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { surfaceSize = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        try {
                            tryAwaitRelease()
                        } finally {
                            if (latestIsSpeedBoosting) {
                                endSpeedBoost()
                            }
                        }
                    },
                    onLongPress = {
                        if (!latestIsLocked && latestIsPlaying && dragMode == TheaterDragMode.UNDECIDED) {
                            beginSpeedBoost()
                        }
                    },
                    onDoubleTap = { offset ->
                        if (latestIsLocked) {
                            showControls = true
                            return@detectTapGestures
                        }
                        val width = surfaceSize.width.coerceAtLeast(1).toFloat()
                        val relX = offset.x / width
                        when {
                            relX < 0.33f -> skipBy(-10)
                            relX > 0.67f -> skipBy(10)
                            else -> {
                                latestOnTogglePlayPause()
                                showControls = true
                            }
                        }
                    },
                    onTap = {
                        showControls = !showControls
                    },
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { startOffset ->
                        dragMode = TheaterDragMode.UNDECIDED
                        dragStartOffset = startOffset
                        dragTotalDelta = Offset.Zero
                        lastSeekTarget = null
                    },
                    onDragCancel = {
                        val endedMode = dragMode
                        dragMode = TheaterDragMode.UNDECIDED
                        lastSeekTarget = null
                        if (endedMode != TheaterDragMode.UNDECIDED) {
                            activeHud?.let { showTransientHud(it, autoDismiss = true) }
                        }
                    },
                    onDragEnd = {
                        val endedMode = dragMode
                        val target = lastSeekTarget
                        dragMode = TheaterDragMode.UNDECIDED
                        lastSeekTarget = null
                        if (endedMode == TheaterDragMode.SEEK && target != null) {
                            latestOnSeekTo(target)
                        }
                        if (endedMode != TheaterDragMode.UNDECIDED) {
                            activeHud?.let { showTransientHud(it, autoDismiss = true) }
                        }
                    },
                    onDrag = { change, dragAmount ->
                        if (latestIsLocked || latestIsSpeedBoosting) return@detectDragGestures
                        change.consume()
                        dragTotalDelta += dragAmount

                        val width = surfaceSize.width.coerceAtLeast(1).toFloat()
                        val height = surfaceSize.height.coerceAtLeast(1).toFloat()

                        if (dragMode == TheaterDragMode.UNDECIDED) {
                            val absX = abs(dragTotalDelta.x)
                            val absY = abs(dragTotalDelta.y)
                            if (maxOf(absX, absY) < 18f) return@detectDragGestures
                            dragMode = when {
                                absX > absY -> {
                                    dragInitialValue = latestCurrentSec
                                    TheaterDragMode.SEEK
                                }
                                dragStartOffset.x < width * 0.5f -> {
                                    dragInitialValue = currentWindowBrightness(activity, context).toDouble()
                                    TheaterDragMode.BRIGHTNESS
                                }
                                else -> {
                                    dragInitialValue = currentMediaVolumeFraction(audioManager).toDouble()
                                    TheaterDragMode.VOLUME
                                }
                            }
                        }

                        when (dragMode) {
                            TheaterDragMode.BRIGHTNESS -> {
                                val delta = (-dragTotalDelta.y / maxOf(220f, height * 0.75f)).toDouble()
                                val target = (dragInitialValue + delta).coerceIn(0.01, 1.0).toFloat()
                                setWindowBrightness(activity, target)
                                showTransientHud(TheaterGestureHud.Brightness(target), autoDismiss = false)
                            }
                            TheaterDragMode.VOLUME -> {
                                val delta = (-dragTotalDelta.y / maxOf(220f, height * 0.75f)).toDouble()
                                val target = (dragInitialValue + delta).coerceIn(0.0, 1.0).toFloat()
                                setMediaVolumeFraction(audioManager, target)
                                showTransientHud(TheaterGestureHud.Volume(target), autoDismiss = false)
                            }
                            TheaterDragMode.SEEK -> {
                                val dur = latestDurationSec
                                if (dur <= 1.0) return@detectDragGestures
                                val range = minOf(dur, 180.0)
                                val delta = (dragTotalDelta.x / maxOf(240f, width)).toDouble() * range
                                val target = (dragInitialValue + delta).coerceIn(0.0, dur)
                                lastSeekTarget = target
                                showTransientHud(
                                    TheaterGestureHud.Seek(
                                        targetSeconds = target,
                                        deltaSeconds = target - dragInitialValue,
                                    ),
                                    autoDismiss = false,
                                )
                            }
                            TheaterDragMode.UNDECIDED -> Unit
                        }
                    },
                )
            },
    ) {
        // Top and bottom gradient scrims
        AnimatedVisibility(
            visible = showControls && !isLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isFullscreen) 88.dp else 56.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.70f), Color.Transparent),
                            ),
                        ),
                )
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isFullscreen) 96.dp else 66.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                            ),
                        ),
                )
            }
        }

        // Subtitle slot sits above scrims & below HUD pills
        subtitleSlot(showControls, isLocked)

        // Lock-only unlock button or full controls chrome
        AnimatedVisibility(
            visible = showControls && isLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = if (isFullscreen) 20.dp else 14.dp),
        ) {
            TheaterGlassCircleButton(
                size = 42.dp,
                onClick = {
                    isLocked = false
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "解锁屏幕手势",
                    tint = Color(0xFFFFD60A),
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = showControls && !isLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (isFullscreen) Modifier.statusBarsPadding() else Modifier),
            ) {
                // Top controls bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isFullscreen) 16.dp else 10.dp,
                            vertical = if (isFullscreen) 10.dp else 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isFullscreen) {
                        TheaterGlassCircleButton(
                            size = 34.dp,
                            onClick = onToggleFullscreen,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "退出全屏",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    // HLS Transcode trigger / badge
                    TheaterGlassCapsuleButton(
                        tint = if (isUsingTranscode) IosTealDark.copy(alpha = 0.45f) else Color.Black.copy(alpha = 0.36f),
                        onClick = onRequestTranscode,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "HLS 转码",
                            tint = if (isUsingTranscode) IosTealDark else Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = when {
                                isUsingTranscode && transcodeProfile.isNotBlank() -> "HLS · $transcodeProfile"
                                isUsingTranscode -> "HLS"
                                else -> "转码"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                        )
                    }

                    // Fit / Fill aspect toggle
                    TheaterGlassCapsuleButton(
                        onClick = onToggleAspectMode,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AspectRatio,
                            contentDescription = "画面比例",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = aspectMode.label,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }

                    // Picture-in-Picture button
                    if (canEnterPiP) {
                        TheaterGlassCircleButton(
                            size = 32.dp,
                            onClick = onEnterPiP,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PictureInPictureAlt,
                                contentDescription = "画中画",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    // Playback speed dropdown selector
                    Box {
                        TheaterGlassCapsuleButton(
                            onClick = { showRateMenu = true },
                        ) {
                            Text(
                                text = formatRateLabel(playbackRate),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = Color.White,
                            )
                        }

                        DropdownMenu(
                            expanded = showRateMenu,
                            onDismissRequest = { showRateMenu = false },
                            modifier = Modifier.background(Color(0xEE1C1C1E)),
                        ) {
                            PLAYBACK_RATES.forEach { rate ->
                                val selected = abs(playbackRate - rate) < 0.01f
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = formatRateLabel(rate),
                                            color = if (selected) IosTealDark else Color.White,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    },
                                    trailingIcon = if (selected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = IosTealDark,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        showRateMenu = false
                                        onChangeRate(rate)
                                    },
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // Center transport controls (-10s, Play/Pause, +10s)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TheaterGlassCircleButton(
                        size = 44.dp,
                        onClick = { skipBy(-10) },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Replay10,
                            contentDescription = "后退 10 秒",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    TheaterGlassCircleButton(
                        size = 56.dp,
                        onClick = {
                            onTogglePlayPause()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }

                    TheaterGlassCircleButton(
                        size = 44.dp,
                        onClick = { skipBy(10) },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Forward10,
                            contentDescription = "快进 10 秒",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // Bottom scrubber bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isFullscreen) 16.dp else 10.dp,
                            vertical = if (isFullscreen) 8.dp else 6.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable {
                                isLocked = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = "锁定手势",
                            tint = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    val displayedPos = if (isDraggingSlider) sliderTime else currentSeconds
                    Text(
                        text = Formatters.formatDuration(displayedPos),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        ),
                        color = Color.White,
                        modifier = Modifier.widthIn(min = 40.dp),
                    )

                    // Scrubber with buffered progress track
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val safeDur = durationSeconds.coerceAtLeast(0.0)
                        val clampedBuf = bufferedRatio.coerceIn(0f, 1f)

                        // Buffered track behind slider
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.22f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(clampedBuf)
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.45f)),
                            )
                        }

                        val sliderPos = if (safeDur > 0.0) {
                            (if (isDraggingSlider) sliderTime else currentSeconds.coerceIn(0.0, safeDur)).toFloat()
                        } else {
                            0f
                        }

                        Slider(
                            value = sliderPos,
                            onValueChange = { newVal ->
                                isDraggingSlider = true
                                sliderTime = newVal.toDouble()
                            },
                            onValueChangeFinished = {
                                val target = sliderTime
                                isDraggingSlider = false
                                onSeekTo(target)
                            },
                            valueRange = 0f..safeDur.toFloat().coerceAtLeast(1f),
                            enabled = safeDur > 0.0,
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = IosTealDark,
                                inactiveTrackColor = Color.Transparent,
                                disabledActiveTrackColor = Color.White.copy(alpha = 0.25f),
                                disabledInactiveTrackColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Text(
                        text = Formatters.formatDuration(durationSeconds),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        ),
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.widthIn(min = 40.dp),
                    )

                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onToggleFullscreen),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isFullscreen) {
                                Icons.Rounded.FullscreenExit
                            } else {
                                Icons.Rounded.Fullscreen
                            },
                            contentDescription = if (isFullscreen) "退出全屏" else "全屏",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }

        // Transient gesture HUDs (brightness, volume, seek, skip, 2x speed hold)
        AnimatedVisibility(
            visible = activeHud != null,
            enter = fadeIn() + scaleIn(initialScale = 0.94f),
            exit = fadeOut() + scaleOut(targetScale = 0.94f),
            modifier = Modifier.fillMaxSize(),
        ) {
            activeHud?.let { hud ->
                TheaterGestureHudView(hud = hud)
            }
        }
    }
}

@Composable
private fun TheaterGestureHudView(hud: TheaterGestureHud) {
    val boxAlignment = if (hud is TheaterGestureHud.SpeedBoost) {
        Alignment.TopCenter
    } else {
        Alignment.Center
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = if (hud is TheaterGestureHud.SpeedBoost) 18.dp else 0.dp),
        contentAlignment = boxAlignment,
    ) {
        when (hud) {
            is TheaterGestureHud.Brightness -> {
                VerticalMeterHud(
                    icon = Icons.Rounded.WbSunny,
                    fraction = hud.value,
                )
            }
            is TheaterGestureHud.Volume -> {
                val icon = when {
                    hud.value <= 0.01f -> Icons.AutoMirrored.Rounded.VolumeOff
                    hud.value < 0.5f -> Icons.AutoMirrored.Rounded.VolumeDown
                    else -> Icons.AutoMirrored.Rounded.VolumeUp
                }
                VerticalMeterHud(
                    icon = icon,
                    fraction = hud.value,
                )
            }
            is TheaterGestureHud.Seek -> {
                val cardShape = RoundedCornerShape(18.dp)
                Column(
                    modifier = Modifier
                        .clip(cardShape)
                        .background(Color.Black.copy(alpha = 0.62f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.22f), cardShape)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = Formatters.formatDuration(hud.targetSeconds),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = Color.White,
                    )
                    Text(
                        text = String.format(Locale.US, "%+.0fs", hud.deltaSeconds),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = if (hud.deltaSeconds >= 0.0) IosTealDark else IosOrangeDark,
                    )
                }
            }
            is TheaterGestureHud.Skip -> {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.62f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (hud.deltaSeconds > 0) Icons.Rounded.Forward10 else Icons.Rounded.Replay10,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = if (hud.deltaSeconds > 0) "+${hud.deltaSeconds}s" else "${hud.deltaSeconds}s",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = Color.White,
                    )
                }
            }
            is TheaterGestureHud.SpeedBoost -> {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.64f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FastForward,
                        contentDescription = null,
                        tint = IosTealDark,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "${formatRateLabel(hud.rate)} 快进中",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun VerticalMeterHud(
    icon: ImageVector,
    fraction: Float,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val cardShape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .clip(cardShape)
            .background(Color.Black.copy(alpha = 0.62f))
            .border(0.75.dp, Color.White.copy(alpha = 0.22f), cardShape)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(24.dp),
        )
        LinearProgressIndicator(
            progress = { clamped },
            color = IosTealDark,
            trackColor = Color.White.copy(alpha = 0.22f),
            strokeCap = StrokeCap.Round,
            modifier = Modifier
                .width(96.dp)
                .height(4.dp),
        )
        Text(
            text = "${(clamped * 100f).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            ),
            color = Color.White.copy(alpha = 0.88f),
        )
    }
}

@Composable
internal fun TheaterGlassCircleButton(
    size: androidx.compose.ui.unit.Dp,
    tint: Color = Color.Black.copy(alpha = 0.38f),
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(tint)
            .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
internal fun TheaterGlassCapsuleButton(
    tint: Color = Color.Black.copy(alpha = 0.38f),
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(tint)
            .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

internal fun formatRateLabel(rate: Float): String = when {
    abs(rate - 1.0f) < 0.01f -> "1.0×"
    abs(rate - 2.0f) < 0.01f -> "2.0×"
    abs(rate - 0.5f) < 0.01f -> "0.5×"
    abs(rate - 1.5f) < 0.01f -> "1.5×"
    else -> String.format(Locale.US, "%.2f×", rate)
}

internal fun Context.findActivity(): Activity? {
    var cursor: Context? = this
    while (cursor is ContextWrapper) {
        if (cursor is Activity) return cursor
        cursor = cursor.baseContext
    }
    return null
}

private fun currentWindowBrightness(activity: Activity?, context: Context): Float {
    val lpBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
    if (lpBrightness in 0f..1f) return lpBrightness
    val sysVal = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull()
    return if (sysVal != null && sysVal >= 0) {
        (sysVal.toFloat() / 255f).coerceIn(0.05f, 1.0f)
    } else {
        0.5f
    }
}

private fun setWindowBrightness(activity: Activity?, value: Float) {
    val window = activity?.window ?: return
    val lp = window.attributes
    lp.screenBrightness = value.coerceIn(0.01f, 1.0f)
    window.attributes = lp
}

private fun currentMediaVolumeFraction(audioManager: AudioManager?): Float {
    if (audioManager == null) return 0.5f
    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
    return curVol.toFloat() / maxVol.toFloat()
}

private fun setMediaVolumeFraction(audioManager: AudioManager?, fraction: Float) {
    if (audioManager == null) return
    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val target = (fraction.coerceIn(0f, 1f) * maxVol.toFloat()).roundToInt().coerceIn(0, maxVol)
    runCatching {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    }
}
