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
import androidx.compose.ui.graphics.Color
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
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.LocalOpenListColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.Locale

data class StoryboardFrame(
    val timestampSeconds: Double,
    val bitmap: Bitmap,
)

private val STORYBOARD_FRACTIONS = doubleArrayOf(0.10, 0.28, 0.48, 0.68, 0.86)
private const val STORYBOARD_MAX_WIDTH = 320
private const val STORYBOARD_MAX_HEIGHT = 180

internal fun shouldSkipStoryboardExtraction(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return true
    val lowered = trimmed.lowercase(Locale.ROOT)
    val pathPart = lowered.substringBefore('?').substringBefore('#')
    if (pathPart.endsWith(".m3u8")) return true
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
 * Automatically skipped for HLS manifests and local loopback proxy streams.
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
                retriever.setDataSource(trimmed, headers)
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
                frames.add(frame)
                onFrameReady(frame)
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
 * Horizontal storyboard keyframe strip matching iOS `storyboardSection` card styling.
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
    val imageBitmap = remember(frame.bitmap) { frame.bitmap.asImageBitmap() }
    val tileShape = RoundedCornerShape(10.dp)

    Box(
        modifier = Modifier
            .width(126.dp)
            .height(74.dp)
            .clip(tileShape)
            .background(Color.Black)
            .border(
                width = 0.6.dp,
                color = Color.White.copy(alpha = 0.22f),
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
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.64f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Renders the active external SRT/VTT cue inside a high-contrast translucent dark pill
 * matching iOS subtitle styling.
 */
@Composable
fun SubtitleOverlay(
    track: SubtitleTrack?,
    currentSeconds: Double,
    offsetSeconds: Double,
    fontScale: Double,
    bottomPadding: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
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
        bottomPadding = bottomPadding,
        modifier = modifier,
    )
}

@Composable
fun SubtitleOverlay(
    text: String?,
    fontScale: Double,
    bottomPadding: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    if (text.isNullOrBlank()) return

    val clampedScale = fontScale.coerceIn(0.6, 2.0)
    val fontSizeSp = (16.0 * clampedScale).sp
    val lineHeightSp = (22.0 * clampedScale).sp

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp)
            .padding(bottom = bottomPadding),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = fontSizeSp,
                lineHeight = lineHeightSp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black.copy(alpha = 0.70f))
                .padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}
