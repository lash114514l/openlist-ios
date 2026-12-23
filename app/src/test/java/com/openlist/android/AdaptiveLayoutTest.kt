package com.openlist.android

import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.WindowWidthTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLayoutTest {

    @Test
    fun classifyWidth_mapsCompactMediumAndExpandedBreakpoints() {
        assertEquals(WindowWidthTier.COMPACT, AdaptiveLayoutMath.classifyWidth(360))
        assertEquals(WindowWidthTier.COMPACT, AdaptiveLayoutMath.classifyWidth(599))
        assertEquals(WindowWidthTier.MEDIUM, AdaptiveLayoutMath.classifyWidth(600))
        assertEquals(WindowWidthTier.MEDIUM, AdaptiveLayoutMath.classifyWidth(839))
        assertEquals(WindowWidthTier.EXPANDED, AdaptiveLayoutMath.classifyWidth(840))
        assertEquals(WindowWidthTier.EXPANDED, AdaptiveLayoutMath.classifyWidth(1280))
    }

    @Test
    fun shouldUseTwoPaneVideo_requiresExpandedLandscapeWithSufficientHeight() {
        // Phone portrait and landscape
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 412, heightDp = 915))
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 780, heightDp = 390))
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 915, heightDp = 412))

        // Medium tablet (below 840dp width breakpoint)
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 768, heightDp = 600))
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 839, heightDp = 600))

        // Expanded landscape with adequate height
        assertTrue(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 840, heightDp = 600))
        assertTrue(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 1280, heightDp = 800))
        assertTrue(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 840, heightDp = 480))

        // Expanded portrait or square (width <= height)
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 840, heightDp = 1180))
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 840, heightDp = 840))

        // Expanded landscape but too short (< 480dp)
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 900, heightDp = 400))
        assertFalse(AdaptiveLayoutMath.shouldUseTwoPaneVideo(widthDp = 900, heightDp = 479))
    }

    @Test
    fun browserGridColumns_phoneRespectsClampedUserPreferenceRegardlessOfCompactWall() {
        val phoneWidths = listOf(360, 412, 599)
        for (width in phoneWidths) {
            for (compactWall in listOf(false, true)) {
                assertEquals(2, AdaptiveLayoutMath.browserGridColumns(width, userColumns = 1, compactWall = compactWall))
                assertEquals(2, AdaptiveLayoutMath.browserGridColumns(width, userColumns = 2, compactWall = compactWall))
                assertEquals(3, AdaptiveLayoutMath.browserGridColumns(width, userColumns = 3, compactWall = compactWall))
                assertEquals(4, AdaptiveLayoutMath.browserGridColumns(width, userColumns = 4, compactWall = compactWall))
                assertEquals(4, AdaptiveLayoutMath.browserGridColumns(width, userColumns = 6, compactWall = compactWall))
            }
        }
    }

    @Test
    fun browserGridColumns_tabletScalesMonotonicallyWithWidthDensityAndCompactWallAndRespectsCaps() {
        val widths = listOf(600, 768, 960, 1200, 1600, 2400)
        val densities = listOf(2, 3, 4)

        // Exact sanity checks at 768dp and 1200dp
        assertEquals(3, AdaptiveLayoutMath.browserGridColumns(768, userColumns = 2, compactWall = false))
        assertEquals(4, AdaptiveLayoutMath.browserGridColumns(768, userColumns = 3, compactWall = false))
        assertEquals(5, AdaptiveLayoutMath.browserGridColumns(768, userColumns = 4, compactWall = false))
        assertEquals(4, AdaptiveLayoutMath.browserGridColumns(768, userColumns = 2, compactWall = true))
        assertEquals(5, AdaptiveLayoutMath.browserGridColumns(768, userColumns = 3, compactWall = true))
        assertEquals(6, AdaptiveLayoutMath.browserGridColumns(768, userColumns = 4, compactWall = true))

        assertEquals(5, AdaptiveLayoutMath.browserGridColumns(1200, userColumns = 2, compactWall = false))
        assertEquals(6, AdaptiveLayoutMath.browserGridColumns(1200, userColumns = 3, compactWall = false))
        assertEquals(7, AdaptiveLayoutMath.browserGridColumns(1200, userColumns = 4, compactWall = false))
        assertEquals(6, AdaptiveLayoutMath.browserGridColumns(1200, userColumns = 2, compactWall = true))
        assertEquals(8, AdaptiveLayoutMath.browserGridColumns(1200, userColumns = 3, compactWall = true))
        assertEquals(8, AdaptiveLayoutMath.browserGridColumns(1200, userColumns = 4, compactWall = true))

        // Monotonic non-decreasing with width for each density and wall mode
        for (compactWall in listOf(false, true)) {
            for (density in densities) {
                var prev = 0
                for (width in widths) {
                    val cols = AdaptiveLayoutMath.browserGridColumns(width, density, compactWall)
                    assertTrue(
                        "Columns should scale monotonically with width (width=$width, density=$density, compactWall=$compactWall)",
                        cols >= prev,
                    )
                    prev = cols
                }
            }
        }

        // Monotonic non-decreasing with density, compactWall >= non-compactWall, and upper caps 7 / 8
        for (width in widths) {
            var prevNormal = 0
            var prevCompact = 0
            for (density in densities) {
                val normalCols = AdaptiveLayoutMath.browserGridColumns(width, density, compactWall = false)
                val compactCols = AdaptiveLayoutMath.browserGridColumns(width, density, compactWall = true)

                assertTrue("Normal columns should increase with density at width=$width", normalCols >= prevNormal)
                assertTrue("Compact wall columns should increase with density at width=$width", compactCols >= prevCompact)
                assertTrue("compactWall should produce >= columns than normal at width=$width, density=$density", compactCols >= normalCols)
                assertTrue("Non-compactWall must respect cap of 7 (got $normalCols)", normalCols in 3..7)
                assertTrue("compactWall must respect cap of 8 (got $compactCols)", compactCols in 3..8)

                prevNormal = normalCols
                prevCompact = compactCols
            }
        }

        // Explicit upper-cap saturation on ultra-wide windows
        assertEquals(7, AdaptiveLayoutMath.browserGridColumns(2400, userColumns = 4, compactWall = false))
        assertEquals(8, AdaptiveLayoutMath.browserGridColumns(2400, userColumns = 4, compactWall = true))
    }

    @Test
    fun mediaLibraryColumns_scalesAcrossPhoneAndTabletWidths() {
        assertEquals(3, AdaptiveLayoutMath.mediaLibraryColumns(360))
        assertEquals(3, AdaptiveLayoutMath.mediaLibraryColumns(559))
        assertEquals(4, AdaptiveLayoutMath.mediaLibraryColumns(560))
        assertEquals(4, AdaptiveLayoutMath.mediaLibraryColumns(600))
        assertEquals(4, AdaptiveLayoutMath.mediaLibraryColumns(759))
        assertEquals(5, AdaptiveLayoutMath.mediaLibraryColumns(760))
        assertEquals(5, AdaptiveLayoutMath.mediaLibraryColumns(800))
        assertEquals(5, AdaptiveLayoutMath.mediaLibraryColumns(979))
        assertEquals(6, AdaptiveLayoutMath.mediaLibraryColumns(980))
        assertEquals(6, AdaptiveLayoutMath.mediaLibraryColumns(1024))
        assertEquals(6, AdaptiveLayoutMath.mediaLibraryColumns(1219))
        assertEquals(7, AdaptiveLayoutMath.mediaLibraryColumns(1220))
        assertEquals(7, AdaptiveLayoutMath.mediaLibraryColumns(1366))
    }

    @Test
    fun cardListColumns_scalesAcrossPhoneTabletAndWideWidths() {
        assertEquals(1, AdaptiveLayoutMath.cardListColumns(412))
        assertEquals(1, AdaptiveLayoutMath.cardListColumns(699))
        assertEquals(2, AdaptiveLayoutMath.cardListColumns(700))
        assertEquals(2, AdaptiveLayoutMath.cardListColumns(768))
        assertEquals(2, AdaptiveLayoutMath.cardListColumns(1179))
        assertEquals(3, AdaptiveLayoutMath.cardListColumns(1180))
        assertEquals(3, AdaptiveLayoutMath.cardListColumns(1280))
    }

    @Test
    fun pdfTargetWidthPx_computesCrispWidthWithLowerAndUpperClamps() {
        // Phone 400dp @ 3.0 density -> 400 * 3.0 * 1.5 = 1800
        assertEquals(1800, AdaptiveLayoutMath.pdfTargetWidthPx(availableWidthDp = 400, density = 3f))

        // Small screen 320dp @ 1.0 density -> 480 clamped up to >= 720
        val smallPx = AdaptiveLayoutMath.pdfTargetWidthPx(availableWidthDp = 320, density = 1f)
        assertTrue("Small screen render width must be clamped >= 720 (got $smallPx)", smallPx >= 720)
        assertEquals(720, smallPx)

        // Wide tablet 1280dp @ 2.5 density -> capped at <= 2400
        val tabletPx = AdaptiveLayoutMath.pdfTargetWidthPx(availableWidthDp = 1280, density = 2.5f)
        assertTrue("Tablet render width must be capped <= 2400 (got $tabletPx)", tabletPx <= 2400)
        assertEquals(2400, tabletPx)
    }
}
