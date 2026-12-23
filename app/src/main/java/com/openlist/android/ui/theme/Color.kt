package com.openlist.android.ui.theme

import androidx.compose.ui.graphics.Color

// iOS System Accent & OpenList Brand Accent (AccentColor.colorset sRGB 0.145, 0.490, 0.950)
val IosSystemBlueLight = Color(0xFF007AFF)
val IosSystemBlueDark = Color(0xFF0A84FF)
val IosBrandAccent = Color(0xFF257DF2)

// iOS Inset-Grouped Background Hierarchy
val IosGroupedBackgroundLight = Color(0xFFF2F2F7)
val IosGroupedBackgroundDark = Color(0xFF000000)

val IosSecondaryGroupedLight = Color(0xFFFFFFFF)
val IosSecondaryGroupedDark = Color(0xFF1C1C1E)

val IosTertiaryGroupedLight = Color(0xFFE5E5EA)
val IosTertiaryGroupedDark = Color(0xFF2C2C2E)

// iOS Labels & Separators
val IosLabelLight = Color(0xFF000000)
val IosLabelDark = Color(0xFFFFFFFF)

val IosSecondaryLabelLight = Color(0x993C3C43)
val IosSecondaryLabelDark = Color(0x99EBEBF5)

val IosTertiaryLabelLight = Color(0x4D3C3C43)
val IosTertiaryLabelDark = Color(0x4DEBEBF5)

val IosSeparatorLight = Color(0x3D3C3C43)
val IosSeparatorDark = Color(0x59545458)

// iOS Semantic System Palette
val IosGreenLight = Color(0xFF34C759)
val IosGreenDark = Color(0xFF30D158)

val IosOrangeLight = Color(0xFFFF9500)
val IosOrangeDark = Color(0xFFFF9F0A)

val IosRedLight = Color(0xFFFF3B30)
val IosRedDark = Color(0xFFFF453A)

val IosPurpleLight = Color(0xFFAF52DE)
val IosPurpleDark = Color(0xFFBF5AF2)

val IosTealLight = Color(0xFF5AC8FA)
val IosTealDark = Color(0xFF64D2FF)

// Liquid Glass Ambient Gradients (matched to iOS LiquidGlass.swift)
val AmbientBlue = Color(red = 0.14f, green = 0.45f, blue = 0.98f)
val AmbientCyan = Color(red = 0.11f, green = 0.78f, blue = 0.80f)
val AmbientIndigo = Color(red = 0.38f, green = 0.34f, blue = 0.96f)

// Content-Layer SpecularSurfaceCard Translucent Surfaces (matches iOS LiquidGlass.swift SpecularSurfaceCard)
val GlassSurfaceLight = Color(0xC7FFFFFF) // Luminous translucent white @ 78% matching iOS Color.white.opacity(0.76)
val GlassSurfaceDark = Color(0xAD1C1E26)  // Luminous smoked obsidian glass @ 68%

val GlassCapsuleSurfaceLight = Color(0xDBFFFFFF) // Elevated fallback floating capsule @ 86%
val GlassCapsuleSurfaceDark = Color(0xB8181B24)  // Elevated fallback floating capsule @ 72%

val GlassBarSurfaceLight = Color(0xD9F6F8FC)     // Fallback navigation bar / sidebar @ 85%
val GlassBarSurfaceDark = Color(0xCC12141B)      // Fallback navigation bar / sidebar @ 80%

val GlassClearSurfaceLight = Color(0x85FFFFFF)   // Ultra-thin clear fallback glass @ 52%
val GlassClearSurfaceDark = Color(0x6B181A22)    // Ultra-thin clear obsidian glass @ 42%

// Real GPU Liquid Glass Low-Alpha Surface Tints (API 31+ RenderEffect blur + vibrancy + AGSL lens)
// Intentionally translucent so live refracted & vibrancy-boosted backdrop colors shine clearly through.
val GlassLiveClearLight = Color(0x1FFFFFFF)      // White @ 12%
val GlassLiveClearDark = Color(0x38141822)       // Obsidian @ 22%

val GlassLiveRegularLight = Color(0x52FFFFFF)    // White @ 32% crystal-clear frosted refraction
val GlassLiveRegularDark = Color(0x52151822)     // Obsidian @ 32%

val GlassLiveElevatedLight = Color(0x66FFFFFF)   // White @ 40% crisp floating pill refraction
val GlassLiveElevatedDark = Color(0x66141720)    // Obsidian @ 40%

val GlassLiveBarLight = Color(0x5CF9FBFF)        // Luminous cool white @ 36% for bars/sidebars
val GlassLiveBarDark = Color(0x61121520)         // Obsidian @ 38% for bars/sidebars

val GlassLiveLockLight = Color(0x7AF4F7FC)       // Heavy-blur privacy lock veil @ 48% over 32dp GPU blur
val GlassLiveLockDark = Color(0x8C0D1018)        // Heavy-blur dark lock veil @ 55% over 32dp GPU blur

// API 26-30 Non-GPU-Blur Frost Fallbacks (higher alpha for crisp legibility when RenderEffect is unavailable)
val GlassFallbackClearLight = Color(0xCCFFFFFF)    // 80%
val GlassFallbackClearDark = Color(0xCC181B24)     // 80%
val GlassFallbackRegularLight = Color(0xD9FFFFFF)  // 85%
val GlassFallbackRegularDark = Color(0xD9151822)   // 85%
val GlassFallbackElevatedLight = Color(0xE0F8FAFF) // 88%
val GlassFallbackElevatedDark = Color(0xE0141720)  // 88%

// Directional Specular Glass Rim Highlights (top-leading -> mid -> bottom-trailing chromatic catch-light)
val GlassBorderLeadingLight = Color(0xEBFFFFFF)  // Crisp specular white @ 92%
val GlassBorderMidLight = Color(0x52FFFFFF)      // Soft translucent mid @ 32%
val GlassBorderTrailingLight = Color(0x338EB2E6) // Subtle sky-tinted bottom-right refraction @ 20%

val GlassBorderLeadingDark = Color(0x59FFFFFF)   // Luminous silver-white rim @ 35%
val GlassBorderMidDark = Color(0x1CFFFFFF)       // Subtle translucent mid @ 11%
val GlassBorderTrailingDark = Color(0x2B7BB4FF)  // Subtle icy-blue bottom-right refraction @ 17%

// Internal Vertical Glass Sheen & Top Specular Catch-Light
val GlassInnerSheenTopLight = Color(0x59FFFFFF)    // White @ 35% top reflection
val GlassInnerSheenBottomLight = Color(0x0AECF3FF) // Cool whisper tint at bottom
val GlassInnerSheenTopDark = Color(0x24FFFFFF)     // White @ 14% top reflection
val GlassInnerSheenBottomDark = Color(0x05FFFFFF)  // Faint glass depth @ 2%

val GlassSpecularLineLight = Color(0xD9FFFFFF)     // Top-edge 1px specular hairline (Light)
val GlassSpecularLineDark = Color(0x4DFFFFFF)      // Top-edge 1px specular hairline (Dark)

// Active Sliding Glass Capsule Pill (TabBar & Segmented Control)
val GlassActivePillLight = Color(0xD9FFFFFF)       // Luminous raised glass pill @ 85%
val GlassActivePillDark = Color(0x38FFFFFF)        // Frosted illuminated glass pill @ 22%

// Soft Ambient Shadows (whisper-soft ~5.5% in light mode matching iOS 0.06 black, obsidian in dark mode)
val GlassShadowLight = Color(0x0E0A1E3D)
val GlassShadowDark = Color(0x59000000)
