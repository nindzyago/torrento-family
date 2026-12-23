package io.github.nindzyago.torrentofamily.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FitTest {
    @Test
    fun `sizes never grow`() {
        assertEquals(1440 to 1080, Fit.inside(4000, 3000, 1920, 1080))
        assertEquals(810 to 1080, Fit.inside(3000, 4000, 1920, 1080))
        assertEquals(640 to 480, Fit.inside(640, 480, 1920, 1080))
        assertEquals(320 to 240, Fit.cover(4000, 3000, 320, 213))
        assertEquals(320 to 427, Fit.cover(3000, 4000, 320, 213))
        assertEquals(160 to 120, Fit.cover(160, 120, 320, 213))
    }

    @Test
    fun `a decoder shrinks by halves and stays large enough`() {
        assertEquals(8, Fit.sample(4000, 3000, 320, 240))
        assertEquals(1, Fit.sample(500, 400, 320, 240))
        assertEquals(1, Fit.sample(100, 100, 320, 240))
    }

    @Test
    fun `cuts the black bars of a preview`() {
        // 3:2 in 4:3
        assertArrayEquals(intArrayOf(0, 8, 160, 104), Fit.withoutBars(160, 120, 1296, 864))
        // 9:16 in 3:4
        assertArrayEquals(intArrayOf(12, 0, 65, 120), Fit.withoutBars(90, 120, 1080, 1920))
        assertArrayEquals(intArrayOf(0, 0, 160, 120), Fit.withoutBars(160, 120, 1000, 750))
        assertArrayEquals("unknown", intArrayOf(0, 0, 160, 120), Fit.withoutBars(160, 120, 0, 0))
        assertArrayEquals("size of the turned picture", intArrayOf(0, 0, 160, 120), Fit.withoutBars(160, 120, 864, 1296))
    }
}
