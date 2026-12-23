package com.openlist.android.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Material 3 / iPadOS-aligned horizontal window width classification.
 * - COMPACT: < 600dp (phones in portrait, narrow split-screen panes)
 * - MEDIUM: 600dp..839dp (7-8" tablets, portrait pads, unfolded foldables, 50/50 split-screen)
 * - EXPANDED: >= 840dp (10-13" tablets in landscape/portrait, desktop/DeX freeform windows)
 */
enum class WindowWidthTier {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

@Immutable
data class WindowLayoutInfo(
    val widthDp: Dp = 412.dp,
    val heightDp: Dp = 915.dp,
    val smallestWidthDp: Int = 412,
    val widthTier: WindowWidthTier = WindowWidthTier.COMPACT,
) {
    val isCompact: Boolean get() = widthTier == WindowWidthTier.COMPACT
    val isMedium: Boolean get() = widthTier == WindowWidthTier.MEDIUM
    val isExpanded: Boolean get() = widthTier == WindowWidthTier.EXPANDED
    val isTabletOrWide: Boolean get() = widthTier != WindowWidthTier.COMPACT
    val isLandscape: Boolean get() = widthDp > heightDp
    val isTabletDevice: Boolean get() = smallestWidthDp >= 600

    /** Medium screens use a sleek floating left glass Navigation Rail. */
    val useNavigationRail: Boolean get() = widthTier == WindowWidthTier.MEDIUM

    /** Expanded screens use an iPadOS-style permanent Liquid Glass sidebar. */
    val useNavigationSidebar: Boolean get() = widthTier == WindowWidthTier.EXPANDED

    /** Wide landscape windows render a two-pane video theater + right inspector column. */
    val useTwoPaneVideoLayout: Boolean get() = AdaptiveLayoutMath.shouldUseTwoPaneVideo(
        widthDp = widthDp.value.roundToInt(),
        heightDp = heightDp.value.roundToInt(),
    )

    /** Expanded tablets show a docked right-hand inspector for Gallery EXIF, MediaLibrary, and Settings. */
    val useTwoPaneDetailLayout: Boolean get() = widthTier == WindowWidthTier.EXPANDED

    val contentHorizontalPadding: Dp
        get() = when (widthTier) {
            WindowWidthTier.COMPACT -> 14.dp
            WindowWidthTier.MEDIUM -> 20.dp
            WindowWidthTier.EXPANDED -> 24.dp
        }

    val readableFormMaxWidth: Dp
        get() = when (widthTier) {
            WindowWidthTier.COMPACT -> Dp.Unspecified
            WindowWidthTier.MEDIUM -> 620.dp
            WindowWidthTier.EXPANDED -> 680.dp
        }

    val readableListMaxWidth: Dp
        get() = when (widthTier) {
            WindowWidthTier.COMPACT -> Dp.Unspecified
            WindowWidthTier.MEDIUM -> 720.dp
            WindowWidthTier.EXPANDED -> 960.dp
        }
}

val LocalWindowLayoutInfo = compositionLocalOf { WindowLayoutInfo() }

/**
 * Shared iPadOS 26 persistent sidebar visibility & toggle contract exposed by the root shell
 * so detail screens and [PadFloatingToolbar] can display a collapse/expand toggle seamlessly.
 */
@Immutable
data class PadSidebarState(
    val hasPersistentSidebar: Boolean = false,
    val isSidebarExpanded: Boolean = true,
    val onToggleSidebar: () -> Unit = {},
)

val LocalPadSidebarState = staticCompositionLocalOf { PadSidebarState() }

/**
 * Pure JVM-testable responsive sizing math shared by Browser, MediaLibrary, Recent, Search, Video, and PDF views.
 */
object AdaptiveLayoutMath {
    const val MEDIUM_BREAKPOINT_DP = 600
    const val EXPANDED_BREAKPOINT_DP = 840

    fun classifyWidth(widthDp: Int): WindowWidthTier = when {
        widthDp >= EXPANDED_BREAKPOINT_DP -> WindowWidthTier.EXPANDED
        widthDp >= MEDIUM_BREAKPOINT_DP -> WindowWidthTier.MEDIUM
        else -> WindowWidthTier.COMPACT
    }

    fun shouldUseTwoPaneVideo(widthDp: Int, heightDp: Int): Boolean {
        return widthDp >= EXPANDED_BREAKPOINT_DP && widthDp > heightDp && heightDp >= 480
    }

    /**
     * Scales browser grid columns smoothly from phones (exact 2..4 user preference) to tablets/foldables.
     * On wide windows, userColumns acts as density tier:
     *   2 = Large cards (~220dp), 3 = Standard (~170dp), 4 = Dense (~132dp).
     */
    fun browserGridColumns(
        availableWidthDp: Int,
        userColumns: Int,
        compactWall: Boolean,
    ): Int {
        val clampedUser = userColumns.coerceIn(2, 4)
        if (availableWidthDp < MEDIUM_BREAKPOINT_DP) {
            return clampedUser
        }
        val targetTileDp = when (clampedUser) {
            2 -> if (compactWall) 190 else 220
            3 -> if (compactWall) 148 else 172
            else -> if (compactWall) 118 else 136
        }
        val computed = (availableWidthDp / targetTileDp).coerceAtLeast(clampedUser + 1)
        val maxCols = if (compactWall) 8 else 7
        return computed.coerceIn(3, maxCols)
    }

    /**
     * Responsive poster grid columns for Media Library (3 on phones, 4..7 on tablets).
     */
    fun mediaLibraryColumns(availableWidthDp: Int): Int = when {
        availableWidthDp < 560 -> 3
        availableWidthDp < 760 -> 4
        availableWidthDp < 980 -> 5
        availableWidthDp < 1220 -> 6
        else -> 7
    }

    /**
     * Responsive card grid columns for Recent / History / Favorites / Offline / Global Search.
     */
    fun cardListColumns(availableWidthDp: Int): Int = when {
        availableWidthDp < 700 -> 1
        availableWidthDp < 1180 -> 2
        else -> 3
    }

    /**
     * Computes crisp PDF page bitmap render width capped safely for tablet memory budgets.
     */
    fun pdfTargetWidthPx(availableWidthDp: Int, density: Float): Int {
        val effectiveDp = availableWidthDp.coerceAtMost(900)
        val rawPx = (effectiveDp * density * 1.5f).roundToInt()
        return rawPx.coerceIn(720, 2400)
    }
}

/**
 * Measures the active Compose window bounds dynamically (responding to rotation, foldable hinges,
 * split-screen resizing, and desktop freeform windows) and provides [LocalWindowLayoutInfo].
 */
@Composable
fun ProvideWindowLayoutInfo(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val configuration = LocalConfiguration.current
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthInt = maxWidth.value.roundToInt().coerceAtLeast(1)
        val heightInt = maxHeight.value.roundToInt().coerceAtLeast(1)
        val smallestWidth = configuration.smallestScreenWidthDp.takeIf { it > 0 }
            ?: minOf(widthInt, heightInt)
        val info = androidx.compose.runtime.remember(maxWidth, maxHeight, smallestWidth) {
            WindowLayoutInfo(
                widthDp = maxWidth,
                heightDp = maxHeight,
                smallestWidthDp = smallestWidth,
                widthTier = AdaptiveLayoutMath.classifyWidth(widthInt),
            )
        }
        CompositionLocalProvider(LocalWindowLayoutInfo provides info) {
            content()
        }
    }
}

/**
 * Centers content within a readable maximum width on tablets while staying full-width on phones.
 */
@Composable
fun ReadableContentContainer(
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopCenter,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = contentAlignment,
    ) {
        val innerModifier = if (maxWidth != Dp.Unspecified) {
            Modifier
                .widthIn(max = maxWidth)
                .fillMaxWidth()
        } else {
            Modifier.fillMaxWidth()
        }
        Box(modifier = innerModifier, content = content)
    }
}
