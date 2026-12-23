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

// Apple iOS 26 Liquid Glass Translucent Frost Surfaces (balanced for ambient refraction + crisp legibility)
val GlassSurfaceLight = Color(0xB8FFFFFF) // Luminous frosted white @ 72%
val GlassSurfaceDark = Color(0x801A1C22)  // Smoked obsidian glass @ 50%

val GlassCapsuleSurfaceLight = Color(0xCCFFFFFF) // Frosted floating capsule @ 80%
val GlassCapsuleSurfaceDark = Color(0xAD181A22)  // Smoked floating capsule @ 68%

val GlassBarSurfaceLight = Color(0xD6F6F8FC)     // Frosted navigation bar / sidebar @ 84%
val GlassBarSurfaceDark = Color(0xBD12141B)      // Smoked navigation bar / sidebar @ 74%

val GlassClearSurfaceLight = Color(0x78FFFFFF)   // Ultra-thin clear glass @ 47%
val GlassClearSurfaceDark = Color(0x4D1E2028)    // Ultra-thin clear obsidian glass @ 30%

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
val GlassActivePillLight = Color(0xF0FFFFFF)       // Luminous raised glass pill @ 94%
val GlassActivePillDark = Color(0x38FFFFFF)        // Frosted illuminated glass pill @ 22%

// Soft Ambient Shadows (cool-tinted in light mode, deep obsidian in dark mode)
val GlassShadowLight = Color(0x1A0B2244)
val GlassShadowDark = Color(0x66000000)
