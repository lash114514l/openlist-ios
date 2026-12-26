package com.openlist.android

import com.openlist.android.ui.player.PipAspectRatioCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipAspectRatioTest {

    @Test
    fun testStandardLandscapeRatios() {
        assertEquals(16 to 9, PipAspectRatioCalculator.computeClamped(1920, 1080))
        assertEquals(4 to 3, PipAspectRatioCalculator.computeClamped(1440, 1080))
    }

    @Test
    fun testCinema21By9RemainsWithinLegalBounds() {
        val (w, h) = PipAspectRatioCalculator.computeClamped(2560, 1080)
        assertEquals(64, w)
        assertEquals(27, h)
        val ratio = w.toDouble() / h.toDouble()
        assertTrue("21:9 cinema ratio should be <= 2.39, got $ratio", ratio <= 2.39)
        assertTrue("21:9 cinema ratio should be >= 1/2.39, got $ratio", ratio >= 1.0 / 2.39)
    }

    @Test
    fun testExtremeUltrawideClampedToMaxBound() {
        val (w, h) = PipAspectRatioCalculator.computeClamped(3840, 1080)
        assertTrue("Width must be positive", w > 0)
        assertTrue("Height must be positive", h > 0)
        val ratio = w.toDouble() / h.toDouble()
        assertTrue("Ultrawide ratio must be clamped <= 2.39, got $ratio", ratio <= 2.39)
        assertTrue("Ultrawide ratio should sit near max PiP bound, got $ratio", ratio >= 2.38)
    }

    @Test
    fun testStandardVertical9By16() {
        assertEquals(9 to 16, PipAspectRatioCalculator.computeClamped(1080, 1920))
    }

    @Test
    fun testExtremeTallVerticalClampedToMinBound() {
        val (w, h) = PipAspectRatioCalculator.computeClamped(500, 3000)
        assertTrue("Width must be positive", w > 0)
        assertTrue("Height must be positive", h > 0)
        val ratio = w.toDouble() / h.toDouble()
        assertTrue("Extreme vertical ratio must be clamped >= 1/2.39, got $ratio", ratio >= 1.0 / 2.39)
        assertTrue("Extreme vertical ratio should sit near min PiP bound, got $ratio", ratio <= 0.43)
    }

    @Test
    fun testInvalidDimensionsFallbackTo16By9() {
        assertEquals(16 to 9, PipAspectRatioCalculator.computeClamped(0, 0))
        assertEquals(16 to 9, PipAspectRatioCalculator.computeClamped(-100, 1080))
        assertEquals(16 to 9, PipAspectRatioCalculator.computeClamped(1920, 0))
        assertEquals(16 to 9, PipAspectRatioCalculator.computeClamped(1920, -1080))
        assertEquals(16 to 9, PipAspectRatioCalculator.computeClamped(-640, -360))
    }
}
