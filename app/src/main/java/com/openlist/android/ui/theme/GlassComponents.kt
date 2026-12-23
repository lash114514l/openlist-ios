package com.openlist.android.ui.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.max

/**
 * Non-recursive [Backdrop] provided exclusively to floating Liquid Glass chrome overlays
 * (TabBars, TopBars, floating action pills, mini players, lock overlays).
 *
 * Any subtree that attaches `Modifier.layerBackdrop(backdrop)` MUST clear
 * `LocalContentBackdrop provides null` inside that subtree so no descendant can ever
 * self-sample its own recorded ancestor layer.
 */
val LocalContentBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * Captured [AmbientGlassBackground] radial mesh backdrop so floating panels (sidebars,
 * navigation rails, setup forms, or opt-in [GlassCard] surfaces) can refract live luminous
 * ambient light without depending on scrolling content behind them.
 */
val LocalAmbientBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * Non-recursive Liquid Glass backdrop host splitting a screen into two strict sibling layers:
 * 1) `content`: recorded into [backdrop] via `Modifier.layerBackdrop(backdrop)` with
 *    [LocalContentBackdrop] explicitly cleared to `null` (zero self-sampling possible).
 * 2) `overlay`: sibling above `content` receiving `LocalContentBackdrop provides backdrop` so
 *    floating glass chrome automatically refracts live content beneath it.
 */
@Composable
fun LiquidGlassBackdropHost(
    modifier: Modifier = Modifier,
    backdrop: LayerBackdrop = rememberLayerBackdrop(),
    content: @Composable BoxScope.(Backdrop) -> Unit,
    overlay: @Composable BoxScope.(Backdrop) -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop),
        ) {
            CompositionLocalProvider(LocalContentBackdrop provides null) {
                content(backdrop)
            }
        }
        CompositionLocalProvider(LocalContentBackdrop provides backdrop) {
            overlay(backdrop)
        }
    }
}

/**
 * Shared directional top-leading to bottom-trailing Liquid Glass specular rim brush.
 */
@Composable
fun rememberGlassRimBrush(colors: OpenListColors = LocalOpenListColors.current): Brush =
    remember(colors.glassBorder, colors.glassBorderMid, colors.glassBorderTrailing) {
        Brush.linearGradient(
            colorStops = arrayOf(
                0.00f to colors.glassBorder,
                0.42f to colors.glassBorderMid,
                0.78f to colors.glassBorderTrailing.copy(alpha = colors.glassBorderTrailing.alpha * 0.65f),
                1.00f to colors.glassBorderTrailing,
            ),
            start = Offset.Zero,
            end = Offset.Infinite,
        )
    }

/**
 * Shared vertical internal glass frost sheen simulating luminous curved-edge refraction.
 */
@Composable
fun rememberGlassSheenBrush(colors: OpenListColors = LocalOpenListColors.current): Brush =
    remember(colors.glassSheenTop, colors.glassSheenBottom) {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to colors.glassSheenTop,
                0.38f to colors.glassSheenTop.copy(alpha = colors.glassSheenTop.alpha * 0.30f),
                1.00f to colors.glassSheenBottom,
            ),
        )
    }

/**
 * Reusable Apple iOS 26 / iPadOS 26 Liquid Glass surface modifier.
 *
 * - When an active [Backdrop] is available (explicit [backdrop] or sibling [LocalContentBackdrop]),
 *   uses real GPU `drawBackdrop` (`vibrancy()` + `blur(px)` + corner-guarded AGSL `lens()` edge
 *   refraction + directional `Highlight` + `Shadow` + optional `InnerShadow`) with low-alpha
 *   translucent surface washes on API 31+ (and crisp high-alpha frost fallback on API 26-30).
 * - When no [Backdrop] is active (content-layer `SpecularSurfaceCard` inside scrollable lists/grids),
 *   paints a lightweight iOS `LiquidGlass.swift` specular translucent surface so the underlying
 *   [AmbientGlassBackground] mesh glows cleanly through without GPU self-sampling overhead.
 */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(16.dp),
    tint: Color? = null,
    clear: Boolean = false,
    elevated: Boolean = false,
    elevation: Dp = Dp.Unspecified,
    borderWidth: Dp = 0.75.dp,
    backdrop: Backdrop? = null,
    blurRadius: Dp = Dp.Unspecified,
    refractionHeight: Dp = Dp.Unspecified,
    refractionAmount: Dp = Dp.Unspecified,
    chromaticAberration: Boolean = false,
    disableAutoBackdrop: Boolean = false,
): Modifier = composed {
    val colors = LocalOpenListColors.current
    val activeBackdrop = backdrop ?: if (disableAutoBackdrop) null else LocalContentBackdrop.current
    val resolvedElevation = if (elevation != Dp.Unspecified) {
        elevation
    } else if (elevated) {
        if (colors.isDark) 14.dp else 9.dp
    } else {
        if (colors.isDark) 8.dp else 5.dp
    }

    if (activeBackdrop != null) {
        val supportsGpuBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val resolvedBlur = when {
            blurRadius != Dp.Unspecified -> blurRadius
            clear -> 10.dp
            elevated -> 18.dp
            else -> 14.dp
        }
        val resolvedRefractionHeight = when {
            refractionHeight != Dp.Unspecified -> refractionHeight
            clear -> 8.dp
            elevated -> 14.dp
            else -> 10.dp
        }
        val resolvedRefractionAmount = when {
            refractionAmount != Dp.Unspecified -> refractionAmount
            clear -> 16.dp
            elevated -> 28.dp
            else -> 20.dp
        }
        val surfaceFill = if (supportsGpuBlur) {
            when {
                clear -> colors.glassLiveClear
                elevated -> colors.glassLiveElevated
                else -> colors.glassLiveRegular
            }
        } else {
            when {
                clear -> colors.glassFallbackClear
                elevated -> colors.glassFallbackElevated
                else -> colors.glassFallbackRegular
            }
        }
        val topSheenColor = Color.White.copy(alpha = if (colors.isDark) 0.07f else 0.16f)
        val semanticTintColor = tint?.copy(alpha = if (colors.isDark) 0.22f else 0.16f)
        val highlightWidth = borderWidth.coerceAtLeast(0.75.dp)
        val highlightBlur = if (elevated) 1.25.dp else 0.75.dp
        val highlightAlpha = if (colors.isDark) 0.78f else 0.94f
        val highlightColor = Color.White.copy(alpha = if (colors.isDark) 0.56f else 0.88f)
        val shadowColor = colors.glassShadow
        val innerShadowColor = if (colors.isDark) {
            Color.White.copy(alpha = 0.08f)
        } else {
            Color.White.copy(alpha = 0.24f)
        }

        this
            .drawBackdrop(
                backdrop = activeBackdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    if (resolvedBlur > 0.dp) {
                        blur(resolvedBlur.toPx())
                    }
                    if (shape is CornerBasedShape &&
                        resolvedRefractionHeight > 0.dp &&
                        resolvedRefractionAmount > 0.dp
                    ) {
                        lens(
                            refractionHeight = resolvedRefractionHeight.toPx(),
                            refractionAmount = resolvedRefractionAmount.toPx(),
                            depthEffect = elevated,
                            chromaticAberration = chromaticAberration,
                        )
                    }
                },
                highlight = {
                    Highlight(
                        width = highlightWidth,
                        blurRadius = highlightBlur,
                        alpha = highlightAlpha,
                        style = HighlightStyle.Default(
                            color = highlightColor,
                            blendMode = BlendMode.Plus,
                            angle = 45f,
                            falloff = 1.0f,
                        ),
                    )
                },
                shadow = {
                    if (resolvedElevation > 0.dp) {
                        Shadow(
                            radius = (resolvedElevation * 2.4f).coerceIn(12.dp, 26.dp),
                            offset = DpOffset(0.dp, (resolvedElevation * 0.4f).coerceIn(2.dp, 8.dp)),
                            color = shadowColor,
                        )
                    } else {
                        null
                    }
                },
                innerShadow = {
                    if (elevated) {
                        InnerShadow(
                            radius = 8.dp,
                            offset = DpOffset(0.dp, 1.dp),
                            color = innerShadowColor,
                            alpha = 1f,
                            blendMode = BlendMode.SrcOver,
                        )
                    } else {
                        null
                    }
                },
                onDrawSurface = {
                    drawRect(surfaceFill)
                    drawRect(
                        brush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.00f to topSheenColor,
                                0.48f to topSheenColor.copy(alpha = topSheenColor.alpha * 0.25f),
                                1.00f to Color.Transparent,
                            ),
                        ),
                    )
                    if (semanticTintColor != null) {
                        drawRect(semanticTintColor)
                    }
                },
            )
            .clip(shape)
    } else {
        // Content-layer SpecularSurfaceCard (matched to iOS LiquidGlass.swift SpecularSurfaceCard)
        val baseFill = when {
            clear -> colors.glassClearSurface
            elevated -> colors.glassCapsuleSurface
            else -> colors.glassSurface
        }
        val rimBrush = rememberGlassRimBrush(colors)
        val sheenBrush = rememberGlassSheenBrush(colors)
        val specularLineColor = colors.glassSpecularLine

        this
            .then(
                if (resolvedElevation > 0.dp) {
                    Modifier.shadow(
                        elevation = resolvedElevation,
                        shape = shape,
                        clip = false,
                        ambientColor = colors.glassShadow,
                        spotColor = colors.glassShadow,
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(baseFill)
            .background(
                if (colors.isDark) {
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.00f to Color.White.copy(alpha = 0.08f),
                            0.45f to Color.White.copy(alpha = 0.02f),
                            1.00f to Color.Transparent,
                        ),
                    )
                } else {
                    sheenBrush
                },
            )
            .then(
                if (tint != null) {
                    Modifier.background(
                        tint.copy(
                            alpha = when {
                                elevated -> if (colors.isDark) 0.24f else 0.16f
                                clear -> if (colors.isDark) 0.20f else 0.14f
                                else -> if (colors.isDark) 0.18f else 0.12f
                            },
                        ),
                    )
                } else {
                    Modifier
                },
            )
            .drawWithContent {
                drawContent()
                val inset = (size.width * 0.08f).coerceAtMost(24.dp.toPx())
                if (size.width > inset * 2f) {
                    val y = 0.85.dp.toPx()
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.22f to specularLineColor.copy(alpha = specularLineColor.alpha * 0.75f),
                                0.50f to specularLineColor,
                                0.78f to specularLineColor.copy(alpha = specularLineColor.alpha * 0.75f),
                                1.0f to Color.Transparent,
                            ),
                            startX = inset,
                            endX = size.width - inset,
                        ),
                        start = Offset(inset, y),
                        end = Offset(size.width - inset, y),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
            .border(width = borderWidth, brush = rimBrush, shape = shape)
    }
}

/**
 * Apple iOS 26 specular content-layer card modifier matching `SpecularSurfaceCard` in
 * `LiquidGlass.swift` 1:1: whisper-soft ambient shadow, pure luminous translucent white fill
 * in light mode (obsidian glass in dark mode), subtle top-to-bottom internal sheen, and a
 * directional luminous white specular rim (never a dark-gray wireframe border).
 */
fun Modifier.specularCard(
    cornerRadius: Dp = 20.dp,
    fillColor: Color? = null,
    elevation: Dp = 10.dp,
): Modifier = composed {
    val colors = LocalOpenListColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val resolvedFill = fillColor ?: if (colors.isDark) {
        Color(0xB31C1E26)
    } else {
        Color.White.copy(alpha = 0.78f)
    }
    val sheenBrush = remember(colors.isDark) {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to Color.White.copy(alpha = if (colors.isDark) 0.06f else 0.14f),
                0.48f to Color.White.copy(alpha = if (colors.isDark) 0.02f else 0.04f),
                1.00f to Color.Transparent,
            ),
        )
    }
    val specularRimBrush = remember(colors.isDark) {
        Brush.linearGradient(
            colors = if (colors.isDark) {
                listOf(
                    Color.White.copy(alpha = 0.22f),
                    Color.White.copy(alpha = 0.05f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.85f),
                    Color.White.copy(alpha = 0.18f),
                )
            },
            start = Offset.Zero,
            end = Offset.Infinite,
        )
    }

    this
        .then(
            if (elevation > 0.dp) {
                Modifier.shadow(
                    elevation = elevation,
                    shape = shape,
                    clip = false,
                    ambientColor = colors.glassShadow,
                    spotColor = colors.glassShadow,
                )
            } else {
                Modifier
            },
        )
        .clip(shape)
        .background(resolvedFill)
        .background(sheenBrush)
        .border(width = 0.75.dp, brush = specularRimBrush, shape = shape)
}

/**
 * Convenience container wrapping [Modifier.specularCard] around a [Column] with optional
 * [contentPadding], matching iOS `SpecularSurfaceCard`.
 */
@Composable
fun SpecularCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .specularCard(cornerRadius = cornerRadius)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Clean ambient radial mesh gradient backdrop matching iOS `AmbientGlassBackground` in
 * `LiquidGlass.swift` on the `#F2F2F7` (`groupedBackground`) canvas so white specular cards
 * and floating Liquid Glass chrome pop with crisp Apple contrast in light and dark themes.
 */
@Composable
fun AmbientGlassBackground(modifier: Modifier = Modifier) {
    val colors = LocalOpenListColors.current
    val isDark = colors.isDark

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
    ) {
        val w = size.width
        val h = size.height
        val baseDim = max(w, h).coerceAtLeast(1f)

        // Top-leading luminous Apple blue bloom
        val bluePeak = AmbientBlue.copy(alpha = if (isDark) 0.32f else 0.11f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to bluePeak,
                    0.12f to bluePeak,
                    0.56f to bluePeak.copy(alpha = bluePeak.alpha * 0.38f),
                    1.00f to Color.Transparent,
                ),
                center = Offset(w * 0.06f, h * 0.04f),
                radius = baseDim * 0.70f,
            ),
        )

        // Top-trailing luminous cyan bloom
        val cyanPeak = AmbientCyan.copy(alpha = if (isDark) 0.26f else 0.09f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to cyanPeak,
                    0.10f to cyanPeak,
                    0.54f to cyanPeak.copy(alpha = cyanPeak.alpha * 0.36f),
                    1.00f to Color.Transparent,
                ),
                center = Offset(w * 0.96f, h * 0.08f),
                radius = baseDim * 0.60f,
            ),
        )

        // Mid-leading ultra-subtle atmospheric drift behind sidebars
        val midPeak = AmbientBlue.copy(alpha = if (isDark) 0.14f else 0.035f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to midPeak,
                    0.48f to midPeak.copy(alpha = midPeak.alpha * 0.32f),
                    1.00f to Color.Transparent,
                ),
                center = Offset(w * 0.16f, h * 0.56f),
                radius = baseDim * 0.48f,
            ),
        )

        // Bottom luminous indigo bloom giving bottom floating chrome soft refraction
        val indigoPeak = AmbientIndigo.copy(alpha = if (isDark) 0.24f else 0.05f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to indigoPeak,
                    0.12f to indigoPeak,
                    0.58f to indigoPeak.copy(alpha = indigoPeak.alpha * 0.34f),
                    1.00f to Color.Transparent,
                ),
                center = Offset(w * 0.56f, h * 0.96f),
                radius = baseDim * 0.66f,
            ),
        )
    }
}

/**
 * General-purpose translucent Liquid Glass surface container matching iOS `adaptiveGlassRect`.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    tint: Color? = null,
    clear: Boolean = false,
    elevated: Boolean = false,
    elevation: Dp = Dp.Unspecified,
    backdrop: Backdrop? = null,
    blurRadius: Dp = Dp.Unspecified,
    chromaticAberration: Boolean = false,
    disableAutoBackdrop: Boolean = false,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.liquidGlass(
            shape = shape,
            tint = tint,
            clear = clear,
            elevated = elevated,
            elevation = elevation,
            backdrop = backdrop,
            blurRadius = blurRadius,
            chromaticAberration = chromaticAberration,
            disableAutoBackdrop = disableAutoBackdrop,
        ),
        contentAlignment = contentAlignment,
        content = content,
    )
}

/**
 * Translucent rounded card matching iOS `SpecularSurfaceCard` / `adaptiveGlassRect`.
 *
 * By default (`useBackdrop = false`, `backdrop = null`), renders as a lightweight content-layer
 * specular card that never auto-samples [LocalContentBackdrop] (preventing self-sampling or
 * expensive per-row GPU blur inside scrollable lists). Pass `useBackdrop = true` or an explicit
 * [backdrop] (such as `LocalAmbientBackdrop.current` or a sibling `LiquidGlassBackdropHost`
 * backdrop) to enable live GPU blur, vibrancy, and lens refraction.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    tint: Color? = null,
    backdrop: Backdrop? = null,
    useBackdrop: Boolean = false,
    elevated: Boolean = false,
    blurRadius: Dp = Dp.Unspecified,
    chromaticAberration: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val resolvedBackdrop = backdrop ?: if (useBackdrop) {
        LocalContentBackdrop.current ?: LocalAmbientBackdrop.current
    } else {
        null
    }
    Column(
        modifier = modifier.liquidGlass(
            shape = shape,
            tint = tint,
            clear = false,
            elevated = elevated,
            backdrop = resolvedBackdrop,
            blurRadius = blurRadius,
            chromaticAberration = chromaticAberration,
            disableAutoBackdrop = true,
        ),
        content = content,
    )
}

/**
 * Pill-shaped translucent floating control bar or badge, matching iOS `adaptiveGlassCapsule`.
 * Automatically inherits [LocalContentBackdrop] for real GPU blur, vibrancy, and chromatic lens
 * refraction when hosted inside a sibling overlay.
 */
@Composable
fun FloatingGlassCapsule(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    clear: Boolean = false,
    backdrop: Backdrop? = null,
    chromaticAberration: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .liquidGlass(
                shape = CircleShape,
                tint = tint,
                clear = clear,
                elevated = true,
                backdrop = backdrop,
                chromaticAberration = chromaticAberration,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * Alias for [FloatingGlassCapsule] matching Wave 0/Wave 1 naming conventions.
 */
@Composable
fun GlassCapsule(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    clear: Boolean = false,
    backdrop: Backdrop? = null,
    chromaticAberration: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    FloatingGlassCapsule(
        modifier = modifier,
        tint = tint,
        clear = clear,
        backdrop = backdrop,
        chromaticAberration = chromaticAberration,
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Interactive or static Liquid Glass capsule pill matching iOS `adaptiveGlassCapsule(interactive:)`.
 */
@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    clear: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    backdrop: Backdrop? = null,
    chromaticAberration: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (onClick != null && pressed) 0.96f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.75f),
        label = "glass_pill_scale",
    )

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .liquidGlass(
                shape = CircleShape,
                tint = tint,
                clear = clear,
                elevated = true,
                backdrop = backdrop,
                chromaticAberration = chromaticAberration,
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

/**
 * Compact Liquid Glass pill badge for counters, file tags, and status chips.
 */
@Composable
fun GlassBadge(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    contentColor: Color = tint ?: LocalOpenListColors.current.accent,
    backdrop: Backdrop? = null,
) {
    Box(
        modifier = modifier
            .liquidGlass(
                shape = CircleShape,
                tint = tint,
                clear = true,
                elevated = false,
                elevation = 0.dp,
                borderWidth = 0.75.dp,
                backdrop = backdrop,
                blurRadius = 10.dp,
                refractionHeight = 6.dp,
                refractionAmount = 12.dp,
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Circular Liquid Glass orb / icon container matching iOS `adaptiveGlassCircle`.
 * Automatically inherits [LocalContentBackdrop] with real GPU blur, vibrancy, and chromatic edge lens.
 */
@Composable
fun GlassCircle(
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    tint: Color? = null,
    clear: Boolean = false,
    onClick: (() -> Unit)? = null,
    backdrop: Backdrop? = null,
    chromaticAberration: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (onClick != null && pressed) 0.94f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.72f),
        label = "glass_circle_scale",
    )

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .liquidGlass(
                shape = CircleShape,
                tint = tint,
                clear = clear,
                elevated = true,
                backdrop = backdrop,
                chromaticAberration = chromaticAberration,
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * Apple iOS 26 Liquid Glass capsule button matching `adaptiveGlassButton(prominent:)`.
 * - `prominent = true`: Luminous blue-tinted Liquid Glass with live GPU edge refraction when a
 *   [Backdrop] is present (or vibrant specular gradient fallback when none is active).
 * - `prominent = false`: Translucent frosted Liquid Glass pill inheriting [LocalContentBackdrop].
 */
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    shape: Shape = CircleShape,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 13.dp),
    backdrop: Backdrop? = null,
    chromaticAberration: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = LocalOpenListColors.current
    val activeBackdrop = backdrop ?: LocalContentBackdrop.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && !isLoading && pressed) 0.97f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.75f),
        label = "glass_button_scale",
    )
    val effectiveEnabled = enabled && !isLoading

    val buttonModifier = if (prominent) {
        val supportsGpuBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val fillAlpha = if (effectiveEnabled) {
            if (activeBackdrop != null && supportsGpuBlur) 0.80f else 1f
        } else {
            0.44f
        }
        val topBlue = colors.accent.copy(alpha = fillAlpha)
        val bottomBlue = colors.brandAccent.copy(alpha = (fillAlpha + 0.06f).coerceAtMost(1f))
        val glowColor = colors.accent.copy(
            alpha = if (effectiveEnabled) (if (colors.isDark) 0.44f else 0.30f) else 0f,
        )

        if (activeBackdrop != null) {
            modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .drawBackdrop(
                    backdrop = activeBackdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(14.dp.toPx())
                        if (shape is CornerBasedShape) {
                            lens(
                                refractionHeight = 12.dp.toPx(),
                                refractionAmount = 22.dp.toPx(),
                                depthEffect = true,
                                chromaticAberration = chromaticAberration,
                            )
                        }
                    },
                    highlight = {
                        Highlight(
                            width = 0.85.dp,
                            blurRadius = 1.dp,
                            alpha = if (effectiveEnabled) 0.92f else 0.40f,
                            style = HighlightStyle.Default(
                                color = Color.White.copy(alpha = if (effectiveEnabled) 0.72f else 0.30f),
                                blendMode = BlendMode.Plus,
                                angle = 45f,
                                falloff = 1.0f,
                            ),
                        )
                    },
                    shadow = {
                        if (effectiveEnabled) {
                            Shadow(
                                radius = 18.dp,
                                offset = DpOffset(0.dp, 6.dp),
                                color = glowColor,
                            )
                        } else {
                            null
                        }
                    },
                    innerShadow = {
                        InnerShadow(
                            radius = 6.dp,
                            offset = DpOffset(0.dp, 1.dp),
                            color = Color.White.copy(alpha = if (effectiveEnabled) 0.24f else 0.08f),
                            alpha = 1f,
                            blendMode = BlendMode.SrcOver,
                        )
                    },
                    onDrawSurface = {
                        drawRect(Brush.verticalGradient(colors = listOf(topBlue, bottomBlue)))
                        drawRect(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.White.copy(alpha = if (effectiveEnabled) 0.26f else 0.08f),
                                    0.45f to Color.White.copy(alpha = 0.04f),
                                    1.0f to Color.Transparent,
                                ),
                            ),
                        )
                    },
                )
                .clip(shape)
        } else {
            val prominentRim = Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = if (effectiveEnabled) 0.62f else 0.25f),
                    Color.White.copy(alpha = if (effectiveEnabled) 0.16f else 0.08f),
                    Color.White.copy(alpha = if (effectiveEnabled) 0.26f else 0.10f),
                ),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
            modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .shadow(
                    elevation = if (effectiveEnabled) 12.dp else 0.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = glowColor,
                    spotColor = glowColor,
                )
                .clip(shape)
                .background(Brush.verticalGradient(colors = listOf(topBlue, bottomBlue)))
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.White.copy(alpha = if (effectiveEnabled) 0.28f else 0.10f),
                            0.45f to Color.White.copy(alpha = 0.04f),
                            1.0f to Color.Transparent,
                        ),
                    ),
                )
                .border(width = 0.85.dp, brush = prominentRim, shape = shape)
        }
    } else {
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (effectiveEnabled) 1f else 0.50f
            }
            .liquidGlass(
                shape = shape,
                elevated = true,
                borderWidth = 0.75.dp,
                backdrop = backdrop,
                chromaticAberration = chromaticAberration,
            )
    }

    Row(
        modifier = buttonModifier
            .clickable(
                enabled = effectiveEnabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = if (prominent) Color.White else colors.accent,
            )
        }
        content()
    }
}

/**
 * Translucent Liquid Glass top navigation bar with live GPU backdrop vibrancy & blur when hosted
 * in a sibling overlay, status-bar inset handling, and a crisp bottom specular hairline.
 */
@Composable
fun GlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    centerTitle: Boolean = true,
    backdrop: Backdrop? = null,
    blurRadius: Dp = 18.dp,
    showBottomDivider: Boolean = true,
) {
    val colors = LocalOpenListColors.current
    val sheenBrush = rememberGlassSheenBrush(colors)
    val activeBackdrop = backdrop ?: LocalContentBackdrop.current
    val supportsGpuBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val barSurfaceModifier = if (activeBackdrop != null) {
        val liveFill = if (supportsGpuBlur) colors.glassLiveBar else colors.glassBarSurface
        val topSheen = Color.White.copy(alpha = if (colors.isDark) 0.06f else 0.14f)
        Modifier.drawBackdrop(
            backdrop = activeBackdrop,
            shape = { RectangleShape },
            effects = {
                vibrancy()
                if (blurRadius > 0.dp) {
                    blur(blurRadius.toPx())
                }
            },
            highlight = null,
            shadow = null,
            onDrawSurface = {
                drawRect(liveFill)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(topSheen, Color.Transparent),
                    ),
                )
            },
        )
    } else {
        Modifier
            .background(colors.glassBarSurface)
            .background(sheenBrush)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(barSurfaceModifier)
            .statusBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            if (leading != null) {
                Box(modifier = Modifier.align(Alignment.CenterStart)) {
                    leading()
                }
            }

            Column(
                modifier = Modifier
                    .align(if (centerTitle) Alignment.Center else Alignment.CenterStart)
                    .padding(horizontal = if (centerTitle) 68.dp else 4.dp),
                horizontalAlignment = if (centerTitle) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (trailing != null) {
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = trailing,
                )
            }
        }

        if (showBottomDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.6.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                colors.separator.copy(alpha = 0.25f),
                                colors.glassBorder.copy(alpha = if (colors.isDark) 0.34f else 0.72f),
                                colors.separator.copy(alpha = 0.25f),
                            ),
                        ),
                    ),
            )
        }
    }
}

/**
 * Apple iPadOS 26 frameless floating detail toolbar.
 *
 * Renders with NO opaque boxed header and NO horizontal full-width divider seam next to the
 * floating sidebar—only a feathered top ambient scrim behind status-bar-padded typography and
 * floating Liquid Glass controls aligned strictly to [WindowLayoutInfo.contentHorizontalPadding].
 */
@Composable
fun PadFloatingToolbar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    horizontalPadding: Dp = LocalWindowLayoutInfo.current.contentHorizontalPadding,
    leading: (@Composable RowScope.() -> Unit)? = null,
    titleContent: (@Composable RowScope.() -> Unit)? = null,
    centerContent: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = LocalOpenListColors.current
    val sidebarState = LocalPadSidebarState.current
    val topScrim = remember(colors.groupedBackground, colors.isDark) {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to colors.groupedBackground.copy(alpha = if (colors.isDark) 0.68f else 0.42f),
                0.62f to colors.groupedBackground.copy(alpha = if (colors.isDark) 0.28f else 0.16f),
                1.00f to Color.Transparent,
            ),
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(topScrim),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = horizontalPadding, end = horizontalPadding, top = 16.dp, bottom = 10.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (leading != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = leading,
                )
            } else if (sidebarState.hasPersistentSidebar && !sidebarState.isSidebarExpanded) {
                PadSidebarToggleButton()
            }

            if (titleContent != null) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        content = titleContent,
                    )
                }
            } else {
                val subtitleText = subtitle?.takeIf { it.isNotBlank() }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = if (subtitleText != null) 24.sp else 28.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = if (subtitleText != null) (-0.4).sp else (-0.5).sp,
                        ),
                        color = colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitleText != null) {
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = colors.secondaryLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (centerContent != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = centerContent,
                )
            }

            if (trailing != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = trailing,
                )
            }
        }
    }
}

/**
 * Circular Liquid Glass sidebar toggle button bound to [LocalPadSidebarState].
 * Renders only on layouts with a persistent sidebar (`EXPANDED` tablets).
 */
@Composable
fun PadSidebarToggleButton(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    val sidebarState = LocalPadSidebarState.current
    if (!sidebarState.hasPersistentSidebar) return
    val colors = LocalOpenListColors.current

    GlassCircle(
        modifier = modifier,
        size = size,
        clear = false,
        chromaticAberration = false,
        onClick = sidebarState.onToggleSidebar,
    ) {
        Icon(
            imageVector = Icons.Rounded.ViewSidebar,
            contentDescription = if (sidebarState.isSidebarExpanded) "收起侧边栏" else "展开侧边栏",
            tint = if (sidebarState.isSidebarExpanded) colors.secondaryLabel else colors.accent,
            modifier = Modifier.size((size * 0.50f).coerceIn(16.dp, 22.dp)),
        )
    }
}

/**
 * Floating Liquid Glass pill bar container for bottom navigation bars and floating action docks.
 * Automatically inherits [LocalContentBackdrop] with real GPU vibrancy, blur, and chromatic edge lens.
 */
@Composable
fun GlassFloatingBar(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    contentPadding: PaddingValues = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
    tint: Color? = null,
    backdrop: Backdrop? = null,
    blurRadius: Dp = 18.dp,
    chromaticAberration: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .liquidGlass(
                shape = shape,
                tint = tint,
                elevated = true,
                borderWidth = 0.85.dp,
                backdrop = backdrop,
                blurRadius = blurRadius,
                chromaticAberration = chromaticAberration,
            )
            .padding(contentPadding),
        content = content,
    )
}

/**
 * iOS `EmptyStateView` Liquid Glass card parity (glass circle icon + title + description + optional action).
 */
@Composable
fun EmptyStateGlassCard(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionTitle: String? = null,
    onAction: (() -> Unit)? = null,
    backdrop: Backdrop? = null,
    useBackdrop: Boolean = false,
) {
    val colors = LocalOpenListColors.current
    val resolvedBackdrop = backdrop ?: if (useBackdrop) {
        LocalContentBackdrop.current ?: LocalAmbientBackdrop.current
    } else {
        null
    }
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        GlassCard(
            cornerRadius = 24.dp,
            backdrop = resolvedBackdrop,
            useBackdrop = useBackdrop,
            modifier = Modifier
                .padding(horizontal = 28.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                GlassCircle(size = 78.dp, clear = false, backdrop = resolvedBackdrop) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(36.dp),
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.label,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryLabel,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }

                if (!actionTitle.isNullOrBlank() && onAction != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    GlassButton(
                        onClick = onAction,
                        prominent = true,
                        backdrop = resolvedBackdrop,
                    ) {
                        Text(
                            text = actionTitle,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Alias for [EmptyStateGlassCard] matching Wave 0/Wave 1 naming conventions.
 */
@Composable
fun GlassEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionTitle: String? = null,
    onAction: (() -> Unit)? = null,
    backdrop: Backdrop? = null,
    useBackdrop: Boolean = false,
) {
    EmptyStateGlassCard(
        icon = icon,
        title = title,
        description = description,
        modifier = modifier,
        actionTitle = actionTitle,
        onAction = onAction,
        backdrop = backdrop,
        useBackdrop = useBackdrop,
    )
}

/**
 * Section header label matching iOS inset-grouped list typography.
 */
@Composable
fun GlassSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
        ),
        color = colors.secondaryLabel,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
    )
}

/**
 * iOS `InsetGroupedListStyle` Liquid Glass rounded section container with optional header and footer.
 * Defaults to lightweight content-layer specular glass; pass `useBackdrop = true` or [backdrop]
 * to refract live ambient mesh (e.g. on setup or modal forms).
 */
@Composable
fun IosGroupedSection(
    title: String? = null,
    footer: String? = null,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    useBackdrop: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalOpenListColors.current
    val cardShape = RoundedCornerShape(18.dp)
    val resolvedBackdrop = backdrop ?: if (useBackdrop) {
        LocalContentBackdrop.current ?: LocalAmbientBackdrop.current
    } else {
        null
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            GlassSectionHeader(title = title)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = cardShape,
                    clear = false,
                    elevated = false,
                    elevation = if (colors.isDark) 6.dp else 4.dp,
                    borderWidth = 0.75.dp,
                    backdrop = resolvedBackdrop,
                    disableAutoBackdrop = true,
                ),
            content = content,
        )

        if (!footer.isNullOrBlank()) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = colors.secondaryLabel,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
            )
        }
    }
}

/**
 * Alias for [IosGroupedSection] matching Wave 0/Wave 1 naming conventions.
 */
@Composable
fun GlassGroupedSection(
    title: String? = null,
    footer: String? = null,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    useBackdrop: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    IosGroupedSection(
        title = title,
        footer = footer,
        modifier = modifier,
        backdrop = backdrop,
        useBackdrop = useBackdrop,
        content = content,
    )
}

/**
 * Subtle hairline divider aligned to iOS Settings row text inset.
 */
@Composable
fun IosHairlineDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 56.dp,
) {
    val colors = LocalOpenListColors.current
    HorizontalDivider(
        modifier = modifier.padding(start = startIndent),
        thickness = 0.5.dp,
        color = colors.separator.copy(alpha = if (colors.isDark) 0.28f else 0.16f),
    )
}

/**
 * Alias for [IosHairlineDivider] matching Wave 0/Wave 1 naming conventions.
 */
@Composable
fun GlassListDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 56.dp,
) {
    IosHairlineDivider(
        modifier = modifier,
        startIndent = startIndent,
    )
}

/**
 * iOS Settings row with luminous rounded-square tinted icon badge, title, optional subtitle,
 * trailing value text or custom trailing composable, and optional disclosure chevron.
 */
@Composable
fun IosSettingsRow(
    icon: ImageVector? = null,
    iconTint: Color = LocalOpenListColors.current.accent,
    title: String,
    subtitle: String? = null,
    value: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    showChevron: Boolean = onClick != null && trailing == null,
) {
    val colors = LocalOpenListColors.current
    val clickableModifier = if (onClick != null) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickableModifier)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            val badgeShape = RoundedCornerShape(8.dp)
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(badgeShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                iconTint.copy(alpha = 0.96f),
                                iconTint,
                            ),
                        ),
                    )
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.24f),
                                Color.Transparent,
                            ),
                        ),
                    )
                    .border(
                        width = 0.5.dp,
                        color = Color.White.copy(alpha = 0.28f),
                        shape = badgeShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = colors.secondaryLabel,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!value.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                color = colors.secondaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        } else if (showChevron) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.tertiaryLabel,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Apple iOS 26 Liquid Glass capsule segmented picker with a smooth spring-animated
 * sliding luminous glass capsule thumb and live GPU backdrop refraction when hosted
 * over a sibling [Backdrop].
 */
@Composable
fun IosSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
) {
    if (items.isEmpty()) return

    val colors = LocalOpenListColors.current
    val activeBackdrop = backdrop ?: LocalContentBackdrop.current
    val safeSelected = selectedIndex.coerceIn(0, items.lastIndex)
    val trackShape = CircleShape
    val thumbShape = CircleShape
    val rimBrush = rememberGlassRimBrush(colors)
    val trackBg = if (colors.isDark) {
        Color.White.copy(alpha = 0.08f)
    } else {
        Color(0x18767680)
    }

    val trackModifier = if (activeBackdrop != null) {
        modifier
            .fillMaxWidth()
            .height(38.dp)
            .liquidGlass(
                shape = trackShape,
                clear = true,
                elevated = false,
                elevation = 0.dp,
                borderWidth = 0.75.dp,
                backdrop = activeBackdrop,
                blurRadius = 12.dp,
                refractionHeight = 6.dp,
                refractionAmount = 14.dp,
            )
            .background(trackBg)
            .padding(3.dp)
    } else {
        modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(trackShape)
            .background(trackBg)
            .border(
                width = 0.5.dp,
                color = if (colors.isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.55f),
                shape = trackShape,
            )
            .padding(3.dp)
    }

    BoxWithConstraints(modifier = trackModifier) {
        val segmentWidth = maxWidth / items.size
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * safeSelected,
            animationSpec = spring(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = 0.82f,
            ),
            label = "segmented_thumb_offset",
        )

        // Sliding luminous Liquid Glass capsule thumb
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .shadow(
                    elevation = if (colors.isDark) 4.dp else 3.dp,
                    shape = thumbShape,
                    clip = false,
                    ambientColor = colors.glassShadow,
                    spotColor = colors.glassShadow,
                )
                .clip(thumbShape)
                .background(colors.glassActivePill)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (colors.isDark) 0.16f else 0.45f),
                            Color.Transparent,
                        ),
                    ),
                )
                .border(width = 0.75.dp, brush = rimBrush, shape = thumbShape),
        )

        // Interactive segment labels
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, label ->
                val selected = index == safeSelected
                val textColor by animateColorAsState(
                    targetValue = if (selected) colors.label else colors.secondaryLabel,
                    label = "segment_text_$index",
                )
                val interactionSource = remember { MutableInteractionSource() }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(thumbShape)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { onSelect(index) },
                        )
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Alias for [IosSegmentedControl] matching Wave 0/Wave 1 naming conventions.
 */
@Composable
fun GlassSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
) {
    IosSegmentedControl(
        items = items,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        backdrop = backdrop,
    )
}
