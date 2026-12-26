package com.openlist.android.ui.player

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.core.util.SubtitleParser
import com.openlist.android.core.util.SubtitleTrack
import com.openlist.android.player.engine.SubtitleRenderOwner
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.liquidGlass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.Locale
import kotlin.math.abs

data class StoryboardFrame(
    val timestampSeconds: Double,
    val bitmap: Bitmap,
)

private val STORYBOARD_FRACTIONS = doubleArrayOf(0.10, 0.28, 0.48, 0.68, 0.86)
private const val STORYBOARD_MAX_WIDTH = 320
private const val STORYBOARD_MAX_HEIGHT = 180
private const val STORYBOARD_USER_AGENT = "OpenList-Android/1.9.3"

/**
 * Returns the closest pre-extracted storyboard keyframe to [targetSeconds], or `null` if none exist.
 */
fun nearestStoryboardFrame(
    frames: List<StoryboardFrame>,
    targetSeconds: Double,
): StoryboardFrame? {
    if (frames.isEmpty() || !targetSeconds.isFinite()) return null
    return frames.minByOrNull { abs(it.timestampSeconds - targetSeconds) }
}

internal fun shouldSkipStoryboardExtraction(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return true
    val lowered = trimmed.lowercase(Locale.ROOT)
    val pathPart = lowered.substringBefore('?').substringBefore('#')
    if (pathPart.endsWith(".m3u8") || pathPart.endsWith(".mpd")) return true
    if (lowered.startsWith("rtsp://") || lowered.startsWith("rtmp://")) return true
    if (lowered.startsWith("openlist-crypt://")) return true
    if (lowered.startsWith("file://") || lowered.startsWith("/")) return false

    val host = runCatching { URI(trimmed).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
    if (host.isNotEmpty() && PathUtils.isLoopbackHost(host)) return true
    if (lowered.contains("://127.0.0.1") ||
        lowered.contains("://localhost") ||
        lowered.contains("://[::1]") ||
        lowered.contains("://0.0.0.0")
    ) {
        return true
    }
    return false
}

/**
 * Extracts 5 keyframe previews at `[10%, 28%, 48%, 68%, 86%]` via [MediaMetadataRetriever].
 * Automatically skipped for HLS/DASH manifests, live streams, and local loopback proxy streams.
 */
suspend fun extractStoryboardFrames(
    url: String,
    headers: Map<String, String> = emptyMap(),
    durationHintSeconds: Double = 0.0,
    onFrameReady: suspend (StoryboardFrame) -> Unit = {},
): List<StoryboardFrame> {
    if (Build.FINGERPRINT == null) return emptyList()
    if (shouldSkipStoryboardExtraction(url)) return emptyList()

    return withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        val frames = ArrayList<StoryboardFrame>(STORYBOARD_FRACTIONS.size)
        try {
            val trimmed = url.trim()
            if (trimmed.startsWith("file://", ignoreCase = true)) {
                val filePath = Uri.parse(trimmed).path
                    ?: return@withContext emptyList()
                retriever.setDataSource(filePath)
            } else if (trimmed.startsWith("/")) {
                retriever.setDataSource(trimmed)
            } else {
                val effectiveHeaders = LinkedHashMap<String, String>(headers.size + 1).apply {
                    putAll(headers)
                    if (keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                        put("User-Agent", STORYBOARD_USER_AGENT)
                    }
                }
                retriever.setDataSource(trimmed, effectiveHeaders)
            }

            val metaDurationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L

            val durationMs = when {
                metaDurationMs > 1_000L -> metaDurationMs
                durationHintSeconds.isFinite() && durationHintSeconds > 1.0 ->
                    (durationHintSeconds * 1_000.0).toLong()
                else -> 0L
            }
            if (durationMs <= 1_000L) return@withContext emptyList()

            for (fraction in STORYBOARD_FRACTIONS) {
                currentCoroutineContext().ensureActive()
                val timeUs = (durationMs * fraction * 1_000.0).toLong().coerceAtLeast(0L)
                val bitmap = extractScaledFrame(retriever, timeUs) ?: continue
                val frame = StoryboardFrame(
                    timestampSeconds = (durationMs * fraction) / 1_000.0,
                    bitmap = bitmap,
                )
                try {
                    currentCoroutineContext().ensureActive()
                    onFrameReady(frame)
                    frames.add(frame)
                } catch (ce: CancellationException) {
                    if (!bitmap.isRecycled) {
                        runCatching { bitmap.recycle() }
                    }
                    throw ce
                }
            }
            frames
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.d(
                "Storyboard",
                "Keyframe extraction skipped for ${AppLogger.safeUrlString(url)}: ${t.message}",
            )
            frames
        } finally {
            runCatching { retriever.release() }
        }
    }
}

private fun extractScaledFrame(retriever: MediaMetadataRetriever, timeUs: Long): Bitmap? {
    val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        runCatching {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                STORYBOARD_MAX_WIDTH,
                STORYBOARD_MAX_HEIGHT,
            )
        }.getOrNull() ?: runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
    } else {
        runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
    } ?: return null

    if (raw.width <= STORYBOARD_MAX_WIDTH && raw.height <= STORYBOARD_MAX_HEIGHT) {
        return raw
    }
    val scale = minOf(
        STORYBOARD_MAX_WIDTH.toFloat() / raw.width.coerceAtLeast(1).toFloat(),
        STORYBOARD_MAX_HEIGHT.toFloat() / raw.height.coerceAtLeast(1).toFloat(),
    )
    val targetW = (raw.width * scale).toInt().coerceAtLeast(1)
    val targetH = (raw.height * scale).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
    if (scaled !== raw) {
        runCatching { raw.recycle() }
    }
    return scaled
}

/**
 * Horizontal storyboard keyframe strip matching iOS 26 `storyboardSection` real GPU Liquid Glass styling.
 */
@Composable
fun StoryboardStrip(
    frames: List<StoryboardFrame>,
    isLoading: Boolean,
    onSeekTo: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!isLoading && frames.isEmpty()) return
    val colors = LocalOpenListColors.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        useBackdrop = true,
        elevated = true,
        blurRadius = 18.dp,
        chromaticAberration = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.BurstMode,
                    contentDescription = null,
                    tint = colors.teal,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "关键帧预览（点击跳转）",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    modifier = Modifier.weight(1f),
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.teal,
                    )
                }
            }

            if (frames.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(
                        items = frames,
                        key = { it.timestampSeconds },
                    ) { frame ->
                        StoryboardFrameTile(
                            frame = frame,
                            onClick = { onSeekTo(frame.timestampSeconds) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryboardFrameTile(
    frame: StoryboardFrame,
    onClick: () -> Unit,
) {
    if (frame.bitmap.isRecycled) return
    val imageBitmap = remember(frame.bitmap) { frame.bitmap.asImageBitmap() }
    val tileShape = RoundedCornerShape(12.dp)
    val rimBrush = remember {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.46f),
                Color.White.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.06f),
            ),
        )
    }

    Box(
        modifier = Modifier
            .width(132.dp)
            .height(76.dp)
            .shadow(
                elevation = 8.dp,
                shape = tileShape,
                ambientColor = Color.Black.copy(alpha = 0.40f),
                spotColor = Color.Black.copy(alpha = 0.40f),
            )
            .clip(tileShape)
            .background(Color.Black)
            .border(
                width = 0.8.dp,
                brush = rimBrush,
                shape = tileShape,
            )
            .clickable(onClick = onClick),
    ) {
        Image(
            bitmap = imageBitmap,
            contentDescription = Formatters.formatDuration(frame.timestampSeconds),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            text = Formatters.formatDuration(frame.timestampSeconds),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
            ),
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(5.dp)
                .liquidGlass(
                    shape = CircleShape,
                    tint = Color.Black,
                    clear = true,
                    elevated = false,
                    elevation = 0.dp,
                    borderWidth = 0.6.dp,
                    disableAutoBackdrop = true,
                )
                .padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

/**
 * Renders the active external SRT/VTT cue inside a high-contrast translucent Liquid Glass pill
 * matching iOS 26 `AetherSubtitleOverlay` styling.
 */
@Composable
fun SubtitleOverlay(
    track: SubtitleTrack?,
    currentSeconds: Double,
    offsetSeconds: Double,
    fontScale: Double,
    renderOwner: SubtitleRenderOwner = SubtitleRenderOwner.COMPOSE_OVERLAY,
    bottomPadding: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    if (renderOwner == SubtitleRenderOwner.ENGINE_RENDERED) return
    val cueText = remember(track, currentSeconds, offsetSeconds) {
        if (track == null || track.isEmpty) {
            null
        } else {
            SubtitleParser.activeCue(track, currentSeconds - offsetSeconds)
        }
    }
    SubtitleOverlay(
        text = cueText,
        fontScale = fontScale,
        renderOwner = renderOwner,
        bottomPadding = bottomPadding,
        modifier = modifier,
    )
}

@Composable
fun SubtitleOverlay(
    text: String?,
    fontScale: Double,
    renderOwner: SubtitleRenderOwner = SubtitleRenderOwner.COMPOSE_OVERLAY,
    bottomPadding: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    if (renderOwner == SubtitleRenderOwner.ENGINE_RENDERED) return
    if (text.isNullOrBlank()) return

    val clampedScale = fontScale.coerceIn(0.6, 2.0)
    val fontSizeSp = (16.0 * clampedScale).sp
    val lineHeightSp = (22.0 * clampedScale).sp
    val pillShape = RoundedCornerShape(12.dp)

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(bottom = bottomPadding),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = fontSizeSp,
                lineHeight = lineHeightSp,
                fontWeight = FontWeight.SemiBold,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.85f),
                    offset = Offset(0f, 1.5f),
                    blurRadius = 4f,
                ),
            ),
            color = Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .liquidGlass(
                    shape = pillShape,
                    tint = Color.Black,
                    clear = true,
                    elevated = false,
                    elevation = 4.dp,
                    borderWidth = 0.65.dp,
                    blurRadius = 12.dp,
                    chromaticAberration = false,
                )
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}
