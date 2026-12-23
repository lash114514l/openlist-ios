package com.openlist.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class OpenListColors(
    val groupedBackground: Color,
    val cardBackground: Color,
    val elevatedSurface: Color,
    val separator: Color,
    val glassSurface: Color,
    val glassCapsuleSurface: Color,
    val glassBorder: Color,
    val glassBorderTrailing: Color,
    val accent: Color,
    val brandAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val purple: Color,
    val teal: Color,
    val label: Color,
    val secondaryLabel: Color,
    val tertiaryLabel: Color,
    val isDark: Boolean,
    val glassBorderMid: Color = if (isDark) GlassBorderMidDark else GlassBorderMidLight,
    val glassSheenTop: Color = if (isDark) GlassInnerSheenTopDark else GlassInnerSheenTopLight,
    val glassSheenBottom: Color = if (isDark) GlassInnerSheenBottomDark else GlassInnerSheenBottomLight,
    val glassBarSurface: Color = if (isDark) GlassBarSurfaceDark else GlassBarSurfaceLight,
    val glassClearSurface: Color = if (isDark) GlassClearSurfaceDark else GlassClearSurfaceLight,
    val glassActivePill: Color = if (isDark) GlassActivePillDark else GlassActivePillLight,
    val glassShadow: Color = if (isDark) GlassShadowDark else GlassShadowLight,
    val glassSpecularLine: Color = if (isDark) GlassSpecularLineDark else GlassSpecularLineLight,
    val glassLiveClear: Color = if (isDark) GlassLiveClearDark else GlassLiveClearLight,
    val glassLiveRegular: Color = if (isDark) GlassLiveRegularDark else GlassLiveRegularLight,
    val glassLiveElevated: Color = if (isDark) GlassLiveElevatedDark else GlassLiveElevatedLight,
    val glassLiveBar: Color = if (isDark) GlassLiveBarDark else GlassLiveBarLight,
    val glassLiveLock: Color = if (isDark) GlassLiveLockDark else GlassLiveLockLight,
    val glassFallbackClear: Color = if (isDark) GlassFallbackClearDark else GlassFallbackClearLight,
    val glassFallbackRegular: Color = if (isDark) GlassFallbackRegularDark else GlassFallbackRegularLight,
    val glassFallbackElevated: Color = if (isDark) GlassFallbackElevatedDark else GlassFallbackElevatedLight,
)

val LightOpenListColors = OpenListColors(
    groupedBackground = IosGroupedBackgroundLight,
    cardBackground = IosSecondaryGroupedLight,
    elevatedSurface = IosTertiaryGroupedLight,
    separator = IosSeparatorLight,
    glassSurface = GlassSurfaceLight,
    glassCapsuleSurface = GlassCapsuleSurfaceLight,
    glassBorder = GlassBorderLeadingLight,
    glassBorderTrailing = GlassBorderTrailingLight,
    accent = IosSystemBlueLight,
    brandAccent = IosBrandAccent,
    success = IosGreenLight,
    warning = IosOrangeLight,
    danger = IosRedLight,
    purple = IosPurpleLight,
    teal = IosTealLight,
    label = IosLabelLight,
    secondaryLabel = IosSecondaryLabelLight,
    tertiaryLabel = IosTertiaryLabelLight,
    isDark = false,
    glassBorderMid = GlassBorderMidLight,
    glassSheenTop = GlassInnerSheenTopLight,
    glassSheenBottom = GlassInnerSheenBottomLight,
    glassBarSurface = GlassBarSurfaceLight,
    glassClearSurface = GlassClearSurfaceLight,
    glassActivePill = GlassActivePillLight,
    glassShadow = GlassShadowLight,
    glassSpecularLine = GlassSpecularLineLight,
    glassLiveClear = GlassLiveClearLight,
    glassLiveRegular = GlassLiveRegularLight,
    glassLiveElevated = GlassLiveElevatedLight,
    glassLiveBar = GlassLiveBarLight,
    glassLiveLock = GlassLiveLockLight,
    glassFallbackClear = GlassFallbackClearLight,
    glassFallbackRegular = GlassFallbackRegularLight,
    glassFallbackElevated = GlassFallbackElevatedLight,
)

val DarkOpenListColors = OpenListColors(
    groupedBackground = IosGroupedBackgroundDark,
    cardBackground = IosSecondaryGroupedDark,
    elevatedSurface = IosTertiaryGroupedDark,
    separator = IosSeparatorDark,
    glassSurface = GlassSurfaceDark,
    glassCapsuleSurface = GlassCapsuleSurfaceDark,
    glassBorder = GlassBorderLeadingDark,
    glassBorderTrailing = GlassBorderTrailingDark,
    accent = IosSystemBlueDark,
    brandAccent = IosBrandAccent,
    success = IosGreenDark,
    warning = IosOrangeDark,
    danger = IosRedDark,
    purple = IosPurpleDark,
    teal = IosTealDark,
    label = IosLabelDark,
    secondaryLabel = IosSecondaryLabelDark,
    tertiaryLabel = IosTertiaryLabelDark,
    isDark = true,
    glassBorderMid = GlassBorderMidDark,
    glassSheenTop = GlassInnerSheenTopDark,
    glassSheenBottom = GlassInnerSheenBottomDark,
    glassBarSurface = GlassBarSurfaceDark,
    glassClearSurface = GlassClearSurfaceDark,
    glassActivePill = GlassActivePillDark,
    glassShadow = GlassShadowDark,
    glassSpecularLine = GlassSpecularLineDark,
    glassLiveClear = GlassLiveClearDark,
    glassLiveRegular = GlassLiveRegularDark,
    glassLiveElevated = GlassLiveElevatedDark,
    glassLiveBar = GlassLiveBarDark,
    glassLiveLock = GlassLiveLockDark,
    glassFallbackClear = GlassFallbackClearDark,
    glassFallbackRegular = GlassFallbackRegularDark,
    glassFallbackElevated = GlassFallbackElevatedDark,
)

val LocalOpenListColors = staticCompositionLocalOf { LightOpenListColors }

private val LightMaterialColorScheme = lightColorScheme(
    primary = IosSystemBlueLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEBFF),
    onPrimaryContainer = Color(0xFF002B5C),
    secondary = IosBrandAccent,
    onSecondary = Color.White,
    tertiary = IosPurpleLight,
    onTertiary = Color.White,
    background = IosGroupedBackgroundLight,
    onBackground = IosLabelLight,
    surface = IosSecondaryGroupedLight,
    onSurface = IosLabelLight,
    surfaceVariant = IosTertiaryGroupedLight,
    onSurfaceVariant = IosSecondaryLabelLight,
    outline = IosSeparatorLight,
    outlineVariant = IosSeparatorLight,
    error = IosRedLight,
    onError = Color.White,
)

private val DarkMaterialColorScheme = darkColorScheme(
    primary = IosSystemBlueDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF003B7A),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = IosBrandAccent,
    onSecondary = Color.White,
    tertiary = IosPurpleDark,
    onTertiary = Color.White,
    background = IosGroupedBackgroundDark,
    onBackground = IosLabelDark,
    surface = IosSecondaryGroupedDark,
    onSurface = IosLabelDark,
    surfaceVariant = IosTertiaryGroupedDark,
    onSurfaceVariant = IosSecondaryLabelDark,
    outline = IosSeparatorDark,
    outlineVariant = IosSeparatorDark,
    error = IosRedDark,
    onError = Color.White,
)

private val OpenListTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.45).sp,
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.25).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.15).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
)

@Composable
fun OpenListTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val openListColors = if (darkTheme) DarkOpenListColors else LightOpenListColors
    val materialScheme = if (darkTheme) DarkMaterialColorScheme else LightMaterialColorScheme

    CompositionLocalProvider(LocalOpenListColors provides openListColors) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = OpenListTypography,
            content = content,
        )
    }
}
