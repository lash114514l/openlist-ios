package com.openlist.android.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max

/**
 * Subtle ambient radial gradient backdrop matching iOS `AmbientGlassBackground` in LiquidGlass.swift.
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

        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    AmbientBlue.copy(alpha = if (isDark) 0.24f else 0.13f),
                    Color.Transparent,
                ),
                center = Offset(0f, 0f),
                radius = baseDim * 0.65f,
            ),
        )

        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    AmbientCyan.copy(alpha = if (isDark) 0.18f else 0.11f),
                    Color.Transparent,
                ),
                center = Offset(w, 0f),
                radius = baseDim * 0.55f,
            ),
        )

        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    AmbientIndigo.copy(alpha = if (isDark) 0.14f else 0.06f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.5f, h),
                radius = baseDim * 0.62f,
            ),
        )
    }
}

/**
 * Translucent rounded card with a crisp 0.5dp specular top-leading-to-bottom-trailing glass border,
 * matching iOS `SpecularSurfaceCard` / `adaptiveGlassRect`.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    tint: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalOpenListColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )

    Column(
        modifier = modifier
            .clip(shape)
            .background(colors.glassSurface)
            .then(
                if (tint != null) {
                    Modifier.background(tint.copy(alpha = if (colors.isDark) 0.18f else 0.12f))
                } else {
                    Modifier
                },
            )
            .border(width = 0.5.dp, brush = rimBrush, shape = shape),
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
    val colors = LocalOpenListColors.current
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )

    Row(
        modifier = modifier
            .shadow(
                elevation = if (colors.isDark) 10.dp else 6.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.35f else 0.10f),
                spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.35f else 0.10f),
            )
            .clip(CircleShape)
            .background(colors.glassCapsuleSurface)
            .then(
                if (tint != null) {
                    Modifier.background(tint.copy(alpha = if (colors.isDark) 0.24f else 0.16f))
                } else {
                    Modifier
                },
            )
            .border(width = 0.75.dp, brush = rimBrush, shape = CircleShape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * iOS `InsetGroupedListStyle` rounded section container with optional uppercase header and footer.
 */
@Composable
fun IosGroupedSection(
    title: String? = null,
    footer: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalOpenListColors.current
    val cardShape = RoundedCornerShape(16.dp)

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
                .clip(cardShape)
                .background(colors.cardBackground)
                .border(
                    width = 0.5.dp,
                    color = if (colors.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
                    shape = cardShape,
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
 * iOS Settings row with rounded-square tinted icon badge, title, optional subtitle,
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
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(iconTint),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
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
 * iOS-style pill segmented control with an elevated selected capsule.
 */
@Composable
fun IosSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val trackShape = RoundedCornerShape(10.dp)
    val thumbShape = RoundedCornerShape(8.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(colors.elevatedSurface)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val bgColor by animateColorAsState(
                targetValue = if (selected) colors.cardBackground else Color.Transparent,
                label = "segment_bg_$index",
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) colors.label else colors.secondaryLabel,
                label = "segment_text_$index",
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (selected) {
                            Modifier.shadow(
                                elevation = if (colors.isDark) 2.dp else 3.dp,
                                shape = thumbShape,
                                ambientColor = Color.Black.copy(alpha = 0.14f),
                                spotColor = Color.Black.copy(alpha = 0.14f),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clip(thumbShape)
                    .background(bgColor)
                    .clickable { onSelect(index) }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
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
