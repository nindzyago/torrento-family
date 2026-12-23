package io.github.nindzyago.torrentofamily.ui.viewer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StillTest {
    private val black = 0xFF shl 24

    @Test fun anEvenPictureOnlyGetsDarker() {
        val grey = IntArray(12 * 6) { black or 0x808080 }
        assertArrayEquals(IntArray(12 * 6) { black or 0x404040 }, soften(grey, 12, 6, shade = 128))
        assertEquals(black or 0x808080, grey[0])
    }

    @Test fun aSpotIsSpreadAndColoursStayApart() {
        val spot = IntArray(11 * 11) { black }
        spot[5 * 11 + 5] = black or 0xFF0000
        val soft = soften(spot, 11, 11, shade = 256)
        val centre = soft[5 * 11 + 5]
        val beside = soft[5 * 11 + 7]
        assertTrue((centre shr 16 and 0xFF) in 1..60)
        assertTrue((beside shr 16 and 0xFF) in 1..(centre shr 16 and 0xFF))
        assertTrue(soft.all { it and 0xFFFF == 0 && it ushr 24 == 0xFF })
    }

    @Test fun whatFillsTheScreen() {
        assertTrue(fillsScreen(1920, 1080))
        assertTrue(fillsScreen(1920, 1088))
        assertFalse(fillsScreen(1620, 1080))
        assertFalse(fillsScreen(608, 1080))
        assertFalse(fillsScreen(1920, 800))
        assertFalse(fillsScreen(0, 0))
    }

    @Test fun time() {
        assertEquals("0:05", formatTime(5_900))
        assertEquals("12:40", formatTime(760_000))
        assertEquals("1:00:01", formatTime(3_601_000))
        assertEquals("0:00", formatTime(-5))
    }
}
