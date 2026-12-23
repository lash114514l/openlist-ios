package com.openlist.android.ui.theme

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max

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
 * Reusable Apple iOS 26 Liquid Glass surface modifier combining:
 * 1) Soft ambient elevation shadow
 * 2) Layered translucent frost base fill + vertical top-edge internal sheen
 * 3) Optional semantic glass tint
 * 4) Top-edge inner specular catch-light hairline
 * 5) Directional top-left-to-bottom-right chromatic specular rim border
 */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(16.dp),
    tint: Color? = null,
    clear: Boolean = false,
    elevated: Boolean = false,
    elevation: Dp = Dp.Unspecified,
    borderWidth: Dp = 0.75.dp,
): Modifier = composed {
    val colors = LocalOpenListColors.current
    val baseFill = when {
        clear -> colors.glassClearSurface
        elevated -> colors.glassCapsuleSurface
        else -> colors.glassSurface
    }
    val resolvedElevation = if (elevation != Dp.Unspecified) {
        elevation
    } else if (elevated) {
        if (colors.isDark) 14.dp else 8.dp
    } else {
        if (colors.isDark) 8.dp else 5.dp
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
        .background(sheenBrush)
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
            // Subtle luminous top-edge specular catch-light simulating Liquid Glass bevel refraction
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

/**
 * Subtle ambient radial mesh gradient backdrop matching iOS `AmbientGlassBackground` in LiquidGlass.swift
 * so translucent Liquid Glass surfaces have luminous depth and chromatic light to refract.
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

        val bluePeak = AmbientBlue.copy(alpha = if (isDark) 0.28f else 0.15f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to bluePeak,
                    0.10f to bluePeak,
                    0.55f to bluePeak.copy(alpha = bluePeak.alpha * 0.38f),
                    1.00f to Color.Transparent,
                ),
                center = Offset(0f, 0f),
                radius = baseDim * 0.68f,
            ),
        )

        val cyanPeak = AmbientCyan.copy(alpha = if (isDark) 0.21f else 0.13f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to cyanPeak,
                    0.08f to cyanPeak,
                    0.52f to cyanPeak.copy(alpha = cyanPeak.alpha * 0.36f),
                    1.00f to Color.Transparent,
                ),
                center = Offset(w, 0f),
                radius = baseDim * 0.58f,
            ),
        )

        val indigoPeak = AmbientIndigo.copy(alpha = if (isDark) 0.17f else 0.08f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to indigoPeak,
                    0.10f to indigoPeak,
                    0.56f to indigoPeak.copy(alpha = indigoPeak.alpha * 0.34f),
                    1.00f to Color.Transparent,
                ),
                center = Offset(w * 0.5f, h),
                radius = baseDim * 0.65f,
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
        ),
        contentAlignment = contentAlignment,
        content = content,
    )
}

/**
 * Translucent rounded card with layered frost fill, top inner specular catch-light,
 * directional top-leading-to-bottom-trailing glass rim, and soft ambient elevation,
 * matching iOS `SpecularSurfaceCard` / `adaptiveGlassRect`.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    tint: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Column(
        modifier = modifier.liquidGlass(
            shape = shape,
            tint = tint,
            clear = false,
            elevated = false,
        ),
        content = content,
    )
}

/**
 * Pill-shaped translucent floating control bar or badge, matching iOS `adaptiveGlassCapsule`.
 */
@Composable
fun FloatingGlassCapsule(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .liquidGlass(
                shape = CircleShape,
                tint = tint,
                clear = false,
                elevated = true,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
 * Circular Liquid Glass orb / icon container matching iOS `adaptiveGlassCircle`.
 */
@Composable
fun GlassCircle(
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    tint: Color? = null,
    clear: Boolean = false,
    onClick: (() -> Unit)? = null,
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
 * - `prominent = true`: Luminous accent glass fill with top specular reflection and soft blue ambient glow.
 * - `prominent = false`: Translucent frosted glass pill with specular rim and accent/label content.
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
    content: @Composable RowScope.() -> Unit,
) {
    val colors = LocalOpenListColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && !isLoading && pressed) 0.97f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.75f),
        label = "glass_button_scale",
    )
    val effectiveEnabled = enabled && !isLoading

    val buttonModifier = if (prominent) {
        val fillAlpha = if (effectiveEnabled) 1f else 0.44f
        val topBlue = colors.accent.copy(alpha = fillAlpha)
        val bottomBlue = colors.brandAccent.copy(alpha = fillAlpha)
        val glowColor = colors.accent.copy(alpha = if (effectiveEnabled) (if (colors.isDark) 0.44f else 0.32f) else 0f)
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
 * Translucent Liquid Glass top navigation bar with status-bar inset handling,
 * subtle frosted sheen, and a crisp bottom specular hairline.
 */
@Composable
fun GlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    centerTitle: Boolean = true,
) {
    val colors = LocalOpenListColors.current
    val sheenBrush = rememberGlassSheenBrush(colors)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.glassBarSurface)
            .background(sheenBrush)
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

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.6.dp)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            colors.separator.copy(alpha = 0.25f),
                            colors.glassBorder.copy(alpha = if (colors.isDark) 0.28f else 0.65f),
                            colors.separator.copy(alpha = 0.25f),
                        ),
                    ),
                ),
        )
    }
}

/**
 * Floating Liquid Glass pill bar container for bottom navigation bars and floating action docks.
 */
@Composable
fun GlassFloatingBar(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    contentPadding: PaddingValues = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .liquidGlass(
                shape = shape,
                elevated = true,
                borderWidth = 0.85.dp,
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
) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        GlassCard(
            cornerRadius = 24.dp,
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
                GlassCircle(size = 78.dp, clear = false) {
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
 * iOS `InsetGroupedListStyle` Liquid Glass rounded section container with optional header and footer.
 */
@Composable
fun IosGroupedSection(
    title: String? = null,
    footer: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalOpenListColors.current
    val cardShape = RoundedCornerShape(18.dp)

    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.2.sp,
                ),
                color = colors.secondaryLabel,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
            )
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
        color = colors.separator,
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
 * sliding luminous glass capsule thumb and specular rim border.
 */
@Composable
fun IosSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    val colors = LocalOpenListColors.current
    val safeSelected = selectedIndex.coerceIn(0, items.lastIndex)
    val trackShape = CircleShape
    val thumbShape = CircleShape
    val rimBrush = rememberGlassRimBrush(colors)
    val trackBg = if (colors.isDark) {
        Color.White.copy(alpha = 0.08f)
    } else {
        Color(0x18767680)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(trackShape)
            .background(trackBg)
            .border(
                width = 0.5.dp,
                color = if (colors.isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.55f),
                shape = trackShape,
            )
            .padding(3.dp),
    ) {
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
