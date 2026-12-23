package io.github.nindzyago.torrentofamily.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTest {
    @Test
    fun `only long videos in the middle are worth resuming`() {
        assertTrue(Progress.worthResuming(60_000, 600_000))
        assertFalse("a short clip", Progress.worthResuming(60_000, 170_000))
        assertFalse("just started", Progress.worthResuming(10_000, 600_000))
        assertFalse("nearly over", Progress.worthResuming(585_000, 600_000))
        assertFalse("the end", Progress.worthResuming(600_000, 600_000))
        assertFalse("length unknown", Progress.worthResuming(60_000, 0))
    }

    @Test
    fun `keeps positions in the order of use`() {
        val all = linkedMapOf("/Media/b c.mp4" to 5L, "/Media/a.mp4" to 7L)
        assertEquals(all.entries.toList(), Progress.decode(Progress.encode(all)).entries.toList())
        assertTrue(Progress.decode("").isEmpty())
        assertEquals(mapOf("/x" to 1L), Progress.decode("rubbish\n1 /x\n"))
    }
}
