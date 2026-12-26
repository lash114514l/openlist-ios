package com.openlist.android.ui.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * Pure-Kotlin PiP aspect-ratio calculator clamped strictly inside Android's legal
 * PictureInPictureParams bounds ([1/2.39, 2.39] ~= [0.418410, 2.39]).
 *
 * Kept free of `android.*` dependencies so JVM unit tests verify clamping directly.
 */
object PipAspectRatioCalculator {
    const val DEFAULT_WIDTH: Int = 16
    const val DEFAULT_HEIGHT: Int = 9

    const val MAX_RATIO: Double = 2.39
    const val MIN_RATIO: Double = 1.0 / 2.39

    private const val CLAMPED_MAX_WIDTH: Int = 239
    private const val CLAMPED_MAX_HEIGHT: Int = 100

    // 419 / 1000 = 0.419, strictly >= 1/2.39 (0.41841004...) in both Float and Double precision.
    private const val CLAMPED_MIN_WIDTH: Int = 419
    private const val CLAMPED_MIN_HEIGHT: Int = 1000

    fun computeClamped(videoWidth: Int, videoHeight: Int): Pair<Int, Int> {
        if (videoWidth <= 0 || videoHeight <= 0) {
            return DEFAULT_WIDTH to DEFAULT_HEIGHT
        }
        val ratio = videoWidth.toDouble() / videoHeight.toDouble()
        if (!ratio.isFinite() || ratio <= 0.0) {
            return DEFAULT_WIDTH to DEFAULT_HEIGHT
        }
        if (ratio > MAX_RATIO) {
            return CLAMPED_MAX_WIDTH to CLAMPED_MAX_HEIGHT
        }
        if (ratio < MIN_RATIO) {
            return CLAMPED_MIN_WIDTH to CLAMPED_MIN_HEIGHT
        }
        val divisor = gcd(videoWidth, videoHeight).coerceAtLeast(1)
        val reducedW = (videoWidth / divisor).coerceAtLeast(1)
        val reducedH = (videoHeight / divisor).coerceAtLeast(1)
        // Guard against Float rounding edge right on 1/2.39f
        val reducedFloatRatio = reducedW.toFloat() / reducedH.toFloat()
        if (reducedFloatRatio < 0.4184101f) {
            return CLAMPED_MIN_WIDTH to CLAMPED_MIN_HEIGHT
        }
        if (reducedFloatRatio > 2.39f) {
            return CLAMPED_MAX_WIDTH to CLAMPED_MAX_HEIGHT
        }
        return reducedW to reducedH
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val rem = x % y
            x = y
            y = rem
        }
        return x
    }
}

/**
 * Snapshot of player state used to build and dynamically update Android PiP parameters.
 */
data class PipState(
    val isPlaying: Boolean,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val sourceRectHint: Rect? = null,
    val autoEnterAllowed: Boolean = true,
)

/**
 * Package-scoped BroadcastReceiver for Picture-in-Picture RemoteAction transport buttons.
 */
class PipActionReceiver(
    private val onRewind: () -> Unit,
    private val onTogglePlayPause: () -> Unit,
    private val onForward: () -> Unit,
) : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            PipController.ACTION_PIP_REWIND -> onRewind()
            PipController.ACTION_PIP_TOGGLE_PLAY_PAUSE -> onTogglePlayPause()
            PipController.ACTION_PIP_FORWARD -> onForward()
        }
    }
}

/**
 * Manages Android Picture-in-Picture parameters, API 31+ seamless/auto-enter behavior,
 * sourceRectHint geometry, and RemoteAction transport controls.
 */
object PipController {
    const val ACTION_PIP_REWIND: String = "com.openlist.android.action.PIP_REWIND"
    const val ACTION_PIP_TOGGLE_PLAY_PAUSE: String = "com.openlist.android.action.PIP_TOGGLE_PLAY_PAUSE"
    const val ACTION_PIP_FORWARD: String = "com.openlist.android.action.PIP_FORWARD"

    const val PIP_SEEK_DELTA_SECONDS: Double = 10.0

    private const val REQ_CODE_REWIND: Int = 1001
    private const val REQ_CODE_TOGGLE_PLAY_PAUSE: Int = 1002
    private const val REQ_CODE_FORWARD: Int = 1003

    fun isSupported(activity: Activity?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity == null) {
            return false
        }
        return runCatching {
            activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        }.getOrDefault(false)
    }

    fun createIntentFilter(): IntentFilter = IntentFilter().apply {
        addAction(ACTION_PIP_REWIND)
        addAction(ACTION_PIP_TOGGLE_PLAY_PAUSE)
        addAction(ACTION_PIP_FORWARD)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun buildPipParams(
        context: Context,
        state: PipState,
    ): PictureInPictureParams {
        val (clampedW, clampedH) = PipAspectRatioCalculator.computeClamped(
            videoWidth = state.videoWidth,
            videoHeight = state.videoHeight,
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(clampedW, clampedH))
            .setActions(buildRemoteActions(context, state.isPlaying))

        val rect = state.sourceRectHint
        if (rect != null && !rect.isEmpty) {
            builder.setSourceRectHint(rect)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(state.isPlaying && state.autoEnterAllowed)
            builder.setSeamlessResizeEnabled(true)
        }

        return builder.build()
    }

    fun updatePipParams(
        activity: Activity?,
        state: PipState,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!isSupported(activity) || activity == null || activity.isFinishing || activity.isDestroyed) {
            return
        }
        runCatching {
            val params = buildPipParams(activity, state)
            activity.setPictureInPictureParams(params)
        }
    }

    fun enterPip(
        activity: Activity?,
        pipState: PipState,
    ): Result<Unit> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return Result.failure(UnsupportedOperationException("当前系统版本不支持画中画"))
        }
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return Result.failure(IllegalStateException("当前窗口不可用，无法进入画中画"))
        }
        if (!isSupported(activity)) {
            return Result.failure(UnsupportedOperationException("当前设备未启用画中画功能"))
        }
        return runCatching {
            val params = buildPipParams(activity, pipState)
            val entered = activity.enterPictureInPictureMode(params)
            if (!entered) {
                throw IllegalStateException("系统拒绝进入画中画模式")
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildRemoteActions(
        context: Context,
        isPlaying: Boolean,
    ): List<RemoteAction> {
        val rewindAction = RemoteAction(
            Icon.createWithResource("android", android.R.drawable.ic_media_rew),
            "后退 10 秒",
            "后退 10 秒",
            createPendingIntent(context, ACTION_PIP_REWIND, REQ_CODE_REWIND),
        )
        val playPauseAction = if (isPlaying) {
            RemoteAction(
                Icon.createWithResource("android", android.R.drawable.ic_media_pause),
                "暂停",
                "暂停播放",
                createPendingIntent(context, ACTION_PIP_TOGGLE_PLAY_PAUSE, REQ_CODE_TOGGLE_PLAY_PAUSE),
            )
        } else {
            RemoteAction(
                Icon.createWithResource("android", android.R.drawable.ic_media_play),
                "播放",
                "继续播放",
                createPendingIntent(context, ACTION_PIP_TOGGLE_PLAY_PAUSE, REQ_CODE_TOGGLE_PLAY_PAUSE),
            )
        }
        val forwardAction = RemoteAction(
            Icon.createWithResource("android", android.R.drawable.ic_media_ff),
            "快进 10 秒",
            "快进 10 秒",
            createPendingIntent(context, ACTION_PIP_FORWARD, REQ_CODE_FORWARD),
        )
        return listOf(rewindAction, playPauseAction, forwardAction)
    }

    private fun createPendingIntent(
        context: Context,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(action).setPackage(context.packageName)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/**
 * Registers a non-exported [PipActionReceiver] in the Compose lifecycle and cleanly
 * unregisters it when disposed or disabled.
 */
@Composable
fun PipActionEffect(
    enabled: Boolean,
    onRewind: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onForward: () -> Unit,
) {
    val context = LocalContext.current
    val latestOnRewind by rememberUpdatedState(onRewind)
    val latestOnTogglePlayPause by rememberUpdatedState(onTogglePlayPause)
    val latestOnForward by rememberUpdatedState(onForward)

    DisposableEffect(context, enabled) {
        if (!enabled) {
            onDispose {}
        } else {
            val receiver = PipActionReceiver(
                onRewind = { latestOnRewind() },
                onTogglePlayPause = { latestOnTogglePlayPause() },
                onForward = { latestOnForward() },
            )
            val filter = PipController.createIntentFilter()
            val registered = runCatching {
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                true
            }.getOrDefault(false)

            onDispose {
                if (registered) {
                    runCatching { context.unregisterReceiver(receiver) }
                }
            }
        }
    }
}

/**
 * Converts Compose [LayoutCoordinates] of the video surface into an Android window [Rect]
 * suitable for [PictureInPictureParams.Builder.setSourceRectHint].
 */
fun LayoutCoordinates.toAndroidWindowRect(): Rect? {
    if (!isAttached) return null
    val bounds = boundsInWindow()
    if (bounds.isEmpty) return null
    return Rect(
        bounds.left.roundToInt(),
        bounds.top.roundToInt(),
        bounds.right.roundToInt(),
        bounds.bottom.roundToInt(),
    ).takeIf { !it.isEmpty }
}
