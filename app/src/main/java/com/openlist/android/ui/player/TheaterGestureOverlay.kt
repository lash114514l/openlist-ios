package com.openlist.android.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ClosedCaption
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
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.util.Formatters
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.player.engine.VideoAspectMode
import com.openlist.android.ui.theme.GlassCapsule
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.IosOrangeDark
import com.openlist.android.ui.theme.IosTealDark
import com.openlist.android.ui.theme.liquidGlass
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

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

private val PLAYBACK_RATES = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f)

/**
 * Full-featured iOS 26 Liquid Glass theater gesture & HUD overlay over the active video playback surface.
 *
 * Gesture layer sits strictly *underneath* the interactive transport controls so taps on buttons
 * or slider drags are never swallowed by double-tap seek or long-press speed boost, and edge
 * margins are excluded so Android system edge-back and system-bar swipes work effortlessly.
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
    storyboardFrames: List<StoryboardFrame> = emptyList(),
    hasSubtitles: Boolean = false,
    subtitleActive: Boolean = false,
    hasPlaylist: Boolean = false,
    hasPreviousEpisode: Boolean = false,
    hasNextEpisode: Boolean = false,
    canOpenExternalPlayer: Boolean = false,
    activeEngineType: PlayerEngineType = PlayerEngineType.MEDIA3,
    canSwitchEngine: Boolean = false,
    hasAudioTracks: Boolean = false,
    onBack: (() -> Unit)? = null,
    onOpenSubtitles: (() -> Unit)? = null,
    onOpenPlaylist: (() -> Unit)? = null,
    onOpenExternalPlayer: (() -> Unit)? = null,
    onPreviousEpisode: (() -> Unit)? = null,
    onNextEpisode: (() -> Unit)? = null,
    onSwitchEngine: (() -> Unit)? = null,
    onOpenTrackSheet: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val density = LocalDensity.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val horizontalEdgeMarginPx = with(density) { 28.dp.toPx() }
    val verticalEdgeMarginPx = with(density) { 24.dp.toPx() }

    var showControls by remember { mutableStateOf(true) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var isLocked by remember { mutableStateOf(false) }
    var activeHud by remember { mutableStateOf<TheaterGestureHud?>(null) }
    var hudDismissJob by remember { mutableStateOf<Job?>(null) }
    var showRateMenu by remember { mutableStateOf(false) }
    var didAdjustBrightness by remember { mutableStateOf(false) }

    var surfaceSize by remember { mutableStateOf(IntSize.Zero) }
    var dragMode by remember { mutableStateOf(TheaterDragMode.UNDECIDED) }
    var dragIgnoredEdge by remember { mutableStateOf(false) }
    var dragInitialValue by remember { mutableDoubleStateOf(0.0) }
    var dragTotalDelta by remember { mutableStateOf(Offset.Zero) }
    var dragStartOffset by remember { mutableStateOf(Offset.Zero) }
    var lastSeekTarget by remember { mutableStateOf<Double?>(null) }

    // Jump-free scrubber state
    var isDraggingSlider by remember { mutableStateOf(false) }
    var sliderTime by remember { mutableDoubleStateOf(0.0) }
    var pendingSeekTarget by remember { mutableStateOf<Double?>(null) }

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

    fun bumpControlsTimer() {
        interactionNonce += 1
    }

    // Reset scrub states on track change
    LaunchedEffect(title) {
        isDraggingSlider = false
        pendingSeekTarget = null
        sliderTime = 0.0
    }

    LaunchedEffect(pendingSeekTarget) {
        val target = pendingSeekTarget ?: return@LaunchedEffect
        delay(800L)
        if (pendingSeekTarget == target) {
            pendingSeekTarget = null
        }
    }
    LaunchedEffect(currentSeconds, pendingSeekTarget) {
        val target = pendingSeekTarget ?: return@LaunchedEffect
        if (abs(currentSeconds - target) < 1.2) {
            pendingSeekTarget = null
        }
    }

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

    fun commitSeek(target: Double) {
        val dur = latestDurationSec
        val clamped = if (dur > 0.0) target.coerceIn(0.0, dur) else target.coerceAtLeast(0.0)
        pendingSeekTarget = clamped
        latestOnSeekTo(clamped)
    }

    fun skipBy(deltaSec: Int) {
        val dur = latestDurationSec
        val rawTarget = latestCurrentSec + deltaSec.toDouble()
        val target = if (dur > 0.0) rawTarget.coerceIn(0.0, dur) else rawTarget.coerceAtLeast(0.0)
        commitSeek(target)
        bumpControlsTimer()
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        showTransientHud(TheaterGestureHud.Skip(deltaSec), autoDismiss = true)
    }

    fun beginSpeedBoost() {
        if (isSpeedBoosting || latestIsLocked || !latestIsPlaying) return
        rateBeforeBoost = latestPlaybackRate
        val boostRate = if (latestPlaybackRate >= 2.0f) 3.0f else 2.0f
        isSpeedBoosting = true
        latestOnChangeRate(boostRate)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        showTransientHud(TheaterGestureHud.SpeedBoost(boostRate), autoDismiss = false)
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

    // Always restore playback speed & window screen brightness override on exit
    DisposableEffect(activity) {
        onDispose {
            hudDismissJob?.cancel()
            if (isSpeedBoosting) {
                isSpeedBoosting = false
                latestOnChangeRate(rateBeforeBoost)
            }
            if (didAdjustBrightness) {
                resetWindowBrightness(activity)
            }
        }
    }

    // Auto-hide controls after 4s while playing (resets on any control interaction)
    LaunchedEffect(
        showControls,
        isPlaying,
        isDraggingSlider,
        dragMode,
        showRateMenu,
        isLocked,
        interactionNonce,
    ) {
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
            .onSizeChanged { surfaceSize = it },
    ) {
        // 1. Dedicated background gesture capture layer UNDERNEATH all transport controls
        //    so buttons and slider drags are never swallowed or hijacked by tap/drag detectors.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(horizontalEdgeMarginPx, verticalEdgeMarginPx) {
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
                                bumpControlsTimer()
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
                                    bumpControlsTimer()
                                }
                            }
                        },
                        onTap = {
                            showControls = !showControls
                            if (showControls) bumpControlsTimer()
                        },
                    )
                }
                .pointerInput(horizontalEdgeMarginPx, verticalEdgeMarginPx) {
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            dragMode = TheaterDragMode.UNDECIDED
                            dragStartOffset = startOffset
                            dragTotalDelta = Offset.Zero
                            lastSeekTarget = null
                            val w = surfaceSize.width.toFloat()
                            val h = surfaceSize.height.toFloat()
                            // Exclude Android system edge-back & status/nav bar gesture zones
                            dragIgnoredEdge = w > horizontalEdgeMarginPx * 3f && (
                                startOffset.x < horizontalEdgeMarginPx ||
                                    startOffset.x > w - horizontalEdgeMarginPx ||
                                    startOffset.y < verticalEdgeMarginPx ||
                                    (h > verticalEdgeMarginPx * 3f && startOffset.y > h - verticalEdgeMarginPx)
                                )
                        },
                        onDragCancel = {
                            val endedMode = dragMode
                            dragMode = TheaterDragMode.UNDECIDED
                            dragIgnoredEdge = false
                            lastSeekTarget = null
                            if (endedMode != TheaterDragMode.UNDECIDED) {
                                activeHud?.let { showTransientHud(it, autoDismiss = true) }
                            }
                        },
                        onDragEnd = {
                            val endedMode = dragMode
                            val target = lastSeekTarget
                            dragMode = TheaterDragMode.UNDECIDED
                            dragIgnoredEdge = false
                            lastSeekTarget = null
                            if (endedMode == TheaterDragMode.SEEK && target != null) {
                                commitSeek(target)
                            }
                            if (endedMode != TheaterDragMode.UNDECIDED) {
                                activeHud?.let { showTransientHud(it, autoDismiss = true) }
                            }
                        },
                        onDrag = { change, dragAmount ->
                            if (dragIgnoredEdge || latestIsLocked || latestIsSpeedBoosting) {
                                return@detectDragGestures
                            }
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

                            // Consume only once a valid non-edge gesture axis is locked
                            change.consume()

                            when (dragMode) {
                                TheaterDragMode.BRIGHTNESS -> {
                                    val delta = (-dragTotalDelta.y / maxOf(220f, height * 0.75f)).toDouble()
                                    val target = (dragInitialValue + delta).coerceIn(0.01, 1.0).toFloat()
                                    didAdjustBrightness = true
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
        )

        // 2. Top & bottom subtle gradient scrims (lightened to keep real Liquid Glass refraction vivid)
        androidx.compose.animation.AnimatedVisibility(
            visible = showControls && !isLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isFullscreen) 92.dp else 56.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.56f), Color.Transparent),
                            ),
                        ),
                )
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isFullscreen) 110.dp else 70.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.64f)),
                            ),
                        ),
                )
            }
        }

        // 3. Subtitle slot sits cleanly above scrims & below interactive chrome
        subtitleSlot(showControls, isLocked)

        // 4. Screen-lock unlock pill
        androidx.compose.animation.AnimatedVisibility(
            visible = showControls && isLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = if (isFullscreen) 22.dp else 14.dp),
        ) {
            TheaterGlassCircleButton(
                size = 44.dp,
                onClick = {
                    isLocked = false
                    bumpControlsTimer()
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

        // 5. Floating Real GPU Liquid Glass Theater Chrome
        androidx.compose.animation.AnimatedVisibility(
            visible = showControls && !isLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isFullscreen) {
                            Modifier
                                .statusBarsPadding()
                                .navigationBarsPadding()
                        } else {
                            Modifier
                        },
                    ),
            ) {
                // Top floating clear Liquid Glass capsule bar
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
                        // Back / exit fullscreen clear Liquid Glass orb
                        TheaterGlassCircleButton(
                            size = 38.dp,
                            onClick = {
                                bumpControlsTimer()
                                onToggleFullscreen()
                            },
                        ) {
                            Icon(
                                imageVector = if (onBack != null) {
                                    Icons.Rounded.KeyboardArrowDown
                                } else {
                                    Icons.AutoMirrored.Rounded.ArrowBack
                                },
                                contentDescription = "退出全屏",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        // Floating clear Liquid Glass title + quality/transcode capsule
                        GlassCapsule(
                            modifier = Modifier.weight(1f),
                            clear = true,
                            chromaticAberration = true,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isUsingTranscode) {
                                Text(
                                    text = transcodeProfile.ifBlank { "HLS" },
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                    ),
                                    color = IosTealDark,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(IosTealDark.copy(alpha = 0.22f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    } else {
                        if (canSwitchEngine && onSwitchEngine != null) {
                            TheaterEngineBadgePill(
                                activeEngineType = activeEngineType,
                                onClick = {
                                    bumpControlsTimer()
                                    onSwitchEngine()
                                },
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    if (isFullscreen && canSwitchEngine && onSwitchEngine != null) {
                        TheaterEngineBadgePill(
                            activeEngineType = activeEngineType,
                            onClick = {
                                bumpControlsTimer()
                                onSwitchEngine()
                            },
                        )
                    }

                    // Grouped top-right clear Liquid Glass action pills
                    TheaterGlassPillGroup {
                        // HLS Transcode pill
                        TheaterInlineGlassAction(
                            onClick = {
                                bumpControlsTimer()
                                onRequestTranscode()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = "HLS 转码",
                                tint = if (isUsingTranscode) IosTealDark else Color.White,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = if (isUsingTranscode) {
                                    transcodeProfile.ifBlank { "HLS" }
                                } else {
                                    "转码"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (isUsingTranscode) IosTealDark else Color.White,
                            )
                        }

                        // Audio & subtitle track selector pill
                        if ((hasAudioTracks || hasSubtitles) && onOpenTrackSheet != null) {
                            TheaterGlassHairlineDivider()
                            TheaterInlineGlassAction(
                                onClick = {
                                    bumpControlsTimer()
                                    onOpenTrackSheet()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Audiotrack,
                                    contentDescription = "音轨与字幕",
                                    tint = if (subtitleActive) IosTealDark else Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                                if (isFullscreen) {
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "音轨",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (subtitleActive) IosTealDark else Color.White,
                                    )
                                }
                            }
                        }

                        // Subtitle selector pill (when subtitles exist or handler supplied)
                        if (hasSubtitles && onOpenSubtitles != null) {
                            TheaterGlassHairlineDivider()
                            TheaterInlineGlassAction(
                                onClick = {
                                    bumpControlsTimer()
                                    onOpenSubtitles()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ClosedCaption,
                                    contentDescription = "字幕",
                                    tint = if (subtitleActive) IosTealDark else Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        // Fit / Fill aspect toggle
                        TheaterGlassHairlineDivider()
                        TheaterInlineGlassAction(
                            onClick = {
                                bumpControlsTimer()
                                onToggleAspectMode()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AspectRatio,
                                contentDescription = "画面比例",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp),
                            )
                            if (isFullscreen) {
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = aspectMode.label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                )
                            }
                        }

                        // Playback speed dropdown selector (0.5x – 3.0x)
                        TheaterGlassHairlineDivider()
                        Box {
                            TheaterInlineGlassAction(
                                onClick = {
                                    bumpControlsTimer()
                                    showRateMenu = true
                                },
                            ) {
                                Text(
                                    text = formatRateLabel(playbackRate),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = if (abs(playbackRate - 1.0f) > 0.01f) IosTealDark else Color.White,
                                )
                            }

                            DropdownMenu(
                                expanded = showRateMenu,
                                onDismissRequest = {
                                    showRateMenu = false
                                    bumpControlsTimer()
                                },
                                modifier = Modifier.liquidGlass(
                                    shape = RoundedCornerShape(16.dp),
                                    tint = Color(0xFF14161E),
                                    elevated = true,
                                    blurRadius = 18.dp,
                                    disableAutoBackdrop = true,
                                ),
                            ) {
                                PLAYBACK_RATES.forEach { rate ->
                                    val selected = abs(playbackRate - rate) < 0.01f
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = formatRateLabel(rate),
                                                color = if (selected) IosTealDark else Color.White,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                fontFamily = FontFamily.Monospace,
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
                                            bumpControlsTimer()
                                            onChangeRate(rate)
                                        },
                                    )
                                }
                            }
                        }

                        // External player quick launch (fullscreen)
                        if (isFullscreen && canOpenExternalPlayer && onOpenExternalPlayer != null) {
                            TheaterGlassHairlineDivider()
                            TheaterInlineGlassAction(
                                onClick = {
                                    bumpControlsTimer()
                                    onOpenExternalPlayer()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = "外部播放器",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }

                        // Playlist drawer quick launch (fullscreen or multi-episode)
                        if (isFullscreen && hasPlaylist && onOpenPlaylist != null) {
                            TheaterGlassHairlineDivider()
                            TheaterInlineGlassAction(
                                onClick = {
                                    bumpControlsTimer()
                                    onOpenPlaylist()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.List,
                                    contentDescription = "选集",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        // Picture-in-Picture button
                        if (canEnterPiP) {
                            TheaterGlassHairlineDivider()
                            TheaterInlineGlassAction(
                                onClick = {
                                    bumpControlsTimer()
                                    onEnterPiP()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PictureInPictureAlt,
                                    contentDescription = "画中画",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // Center translucent circular clear Liquid Glass transport orbs
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (isFullscreen) 26.dp else 22.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isFullscreen && hasPlaylist && onPreviousEpisode != null) {
                        TheaterGlassCircleButton(
                            size = 40.dp,
                            enabled = hasPreviousEpisode,
                            onClick = {
                                bumpControlsTimer()
                                onPreviousEpisode()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = "上一集",
                                tint = Color.White.copy(alpha = if (hasPreviousEpisode) 0.95f else 0.35f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    TheaterGlassCircleButton(
                        size = 46.dp,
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
                        size = 64.dp,
                        tint = Color(0xFF161A24),
                        onClick = {
                            onTogglePlayPause()
                            bumpControlsTimer()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(34.dp),
                        )
                    }

                    TheaterGlassCircleButton(
                        size = 46.dp,
                        onClick = { skipBy(10) },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Forward10,
                            contentDescription = "快进 10 秒",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    if (isFullscreen && hasPlaylist && onNextEpisode != null) {
                        TheaterGlassCircleButton(
                            size = 40.dp,
                            enabled = hasNextEpisode,
                            onClick = {
                                bumpControlsTimer()
                                onNextEpisode()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = "下一集",
                                tint = Color.White.copy(alpha = if (hasNextEpisode) 0.95f else 0.35f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // Live Storyboard preview bubble while dragging the scrub bar
                val safeDur = durationSeconds.coerceAtLeast(0.0)
                val displayedPos = when {
                    isDraggingSlider -> sliderTime.coerceIn(0.0, maxOf(safeDur, 0.0))
                    pendingSeekTarget != null -> pendingSeekTarget!!.coerceIn(0.0, maxOf(safeDur, 0.0))
                    else -> currentSeconds.coerceIn(0.0, maxOf(safeDur, 0.0))
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = isDraggingSlider && safeDur > 0.0,
                    enter = fadeIn() + scaleIn(initialScale = 0.92f),
                    exit = fadeOut() + scaleOut(targetScale = 0.92f),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(bottom = 8.dp),
                ) {
                    val previewFrame = remember(storyboardFrames.size, sliderTime) {
                        nearestStoryboardFrame(storyboardFrames, sliderTime)
                    }
                    ScrubStoryboardBubble(
                        targetSeconds = sliderTime,
                        durationSeconds = safeDur,
                        frame = previewFrame,
                    )
                }

                // Bottom sleek floating clear Liquid Glass theater transport dock
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isFullscreen) 16.dp else 10.dp,
                            vertical = if (isFullscreen) 10.dp else 7.dp,
                        )
                        .liquidGlass(
                            shape = CircleShape,
                            clear = true,
                            elevated = true,
                            blurRadius = 16.dp,
                            chromaticAberration = true,
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { bumpControlsTimer() },
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable {
                                isLocked = true
                                bumpControlsTimer()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = "锁定手势",
                            tint = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier.size(17.dp),
                        )
                    }

                    Text(
                        text = Formatters.formatDuration(displayedPos),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.sp,
                        ),
                        color = Color.White,
                        modifier = Modifier.widthIn(min = 38.dp),
                    )

                    // Slim scrub track with buffered progress + Slider
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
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
                                    .background(Color.White.copy(alpha = 0.48f)),
                            )
                        }

                        val sliderPos = if (safeDur > 0.0) {
                            displayedPos.toFloat().coerceIn(0f, safeDur.toFloat())
                        } else {
                            0f
                        }

                        Slider(
                            value = sliderPos,
                            onValueChange = { newVal ->
                                isDraggingSlider = true
                                sliderTime = newVal.toDouble()
                                bumpControlsTimer()
                            },
                            onValueChangeFinished = {
                                if (isDraggingSlider) {
                                    val target = sliderTime
                                    isDraggingSlider = false
                                    commitSeek(target)
                                    bumpControlsTimer()
                                }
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
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.sp,
                        ),
                        color = Color.White.copy(alpha = 0.84f),
                        modifier = Modifier.widthIn(min = 38.dp),
                    )

                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable {
                                bumpControlsTimer()
                                onToggleFullscreen()
                            },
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
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }

        // 6. Transient gesture HUDs (brightness, volume, seek + storyboard frame, skip, speed boost)
        androidx.compose.animation.AnimatedVisibility(
            visible = activeHud != null,
            enter = fadeIn() + scaleIn(initialScale = 0.94f),
            exit = fadeOut() + scaleOut(targetScale = 0.94f),
            modifier = Modifier.fillMaxSize(),
        ) {
            activeHud?.let { hud ->
                val seekPreviewFrame = if (hud is TheaterGestureHud.Seek) {
                    nearestStoryboardFrame(storyboardFrames, hud.targetSeconds)
                } else {
                    null
                }
                TheaterGestureHudView(
                    hud = hud,
                    seekPreviewFrame = seekPreviewFrame,
                )
            }
        }
    }
}

@Composable
private fun ScrubStoryboardBubble(
    targetSeconds: Double,
    durationSeconds: Double,
    frame: StoryboardFrame?,
) {
    Column(
        modifier = Modifier
            .liquidGlass(
                shape = RoundedCornerShape(18.dp),
                clear = true,
                elevated = true,
                blurRadius = 16.dp,
                chromaticAberration = true,
            )
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (frame != null && !frame.bitmap.isRecycled) {
            val img = remember(frame.bitmap) { frame.bitmap.asImageBitmap() }
            Image(
                bitmap = img,
                contentDescription = Formatters.formatDuration(targetSeconds),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(148.dp)
                    .height(84.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
            )
        }
        Text(
            text = "${Formatters.formatDuration(targetSeconds)} / ${Formatters.formatDuration(durationSeconds)}",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
            ),
            color = Color.White,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun TheaterGestureHudView(
    hud: TheaterGestureHud,
    seekPreviewFrame: StoryboardFrame? = null,
) {
    val boxAlignment = if (hud is TheaterGestureHud.SpeedBoost) {
        Alignment.TopCenter
    } else {
        Alignment.Center
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = if (hud is TheaterGestureHud.SpeedBoost) 20.dp else 0.dp),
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
                Column(
                    modifier = Modifier
                        .liquidGlass(
                            shape = RoundedCornerShape(22.dp),
                            clear = true,
                            elevated = true,
                            blurRadius = 16.dp,
                            chromaticAberration = true,
                        )
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (seekPreviewFrame != null && !seekPreviewFrame.bitmap.isRecycled) {
                        val img = remember(seekPreviewFrame.bitmap) { seekPreviewFrame.bitmap.asImageBitmap() }
                        Image(
                            bitmap = img,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(140.dp)
                                .height(80.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black),
                        )
                    }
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
                        .liquidGlass(
                            shape = CircleShape,
                            clear = true,
                            elevated = true,
                            blurRadius = 16.dp,
                            chromaticAberration = true,
                        )
                        .padding(horizontal = 18.dp, vertical = 10.dp),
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
                        .liquidGlass(
                            shape = CircleShape,
                            clear = true,
                            elevated = true,
                            blurRadius = 16.dp,
                            chromaticAberration = true,
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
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
    Column(
        modifier = Modifier
            .liquidGlass(
                shape = RoundedCornerShape(22.dp),
                clear = true,
                elevated = true,
                blurRadius = 16.dp,
                chromaticAberration = true,
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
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
            trackColor = Color.White.copy(alpha = 0.24f),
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
            color = Color.White.copy(alpha = 0.90f),
        )
    }
}

@Composable
private fun TheaterEngineBadgePill(
    activeEngineType: PlayerEngineType,
    onClick: () -> Unit,
) {
    val isMpv = activeEngineType == PlayerEngineType.MPV
    val accent = if (isMpv) IosTealDark else Color.White
    val label = if (isMpv) "MPV" else "Media3"
    TheaterGlassCapsuleButton(
        onClick = onClick,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (isMpv) IosTealDark else Color.White.copy(alpha = 0.72f)),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
            ),
            color = accent,
        )
    }
}

@Composable
private fun TheaterGlassPillGroup(
    content: @Composable RowScope.() -> Unit,
) {
    GlassCapsule(
        clear = true,
        chromaticAberration = true,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        content = content,
    )
}

@Composable
private fun TheaterInlineGlassAction(
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun TheaterGlassHairlineDivider() {
    Box(
        modifier = Modifier
            .width(0.6.dp)
            .height(14.dp)
            .background(Color.White.copy(alpha = 0.22f)),
    )
}

@Composable
internal fun TheaterGlassCircleButton(
    size: Dp,
    tint: Color? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    GlassCircle(
        size = size,
        tint = tint,
        clear = true,
        chromaticAberration = true,
        onClick = if (enabled) onClick else null,
        modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
        content = { content() },
    )
}

@Composable
internal fun TheaterGlassCapsuleButton(
    tint: Color? = null,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    GlassCapsule(
        tint = tint,
        clear = true,
        chromaticAberration = true,
        contentPadding = PaddingValues(0.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            content()
        }
    }
}

internal fun formatRateLabel(rate: Float): String = when {
    abs(rate - 0.5f) < 0.01f -> "0.5×"
    abs(rate - 1.0f) < 0.01f -> "1.0×"
    abs(rate - 1.5f) < 0.01f -> "1.5×"
    abs(rate - 2.0f) < 0.01f -> "2.0×"
    abs(rate - 2.5f) < 0.01f -> "2.5×"
    abs(rate - 3.0f) < 0.01f -> "3.0×"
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

internal fun resetWindowBrightness(activity: Activity?) {
    val window = activity?.window ?: return
    val lp = window.attributes
    if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }
}

private fun currentMediaVolumeFraction(audioManager: AudioManager?): Float {
    if (audioManager == null) return 0.5f
    return runCatching {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        curVol.toFloat() / maxVol.toFloat()
    }.getOrDefault(0.5f)
}

private fun setMediaVolumeFraction(audioManager: AudioManager?, fraction: Float) {
    if (audioManager == null) return
    runCatching {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (fraction.coerceIn(0f, 1f) * maxVol.toFloat()).roundToInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    }
}
