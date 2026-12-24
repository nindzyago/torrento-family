package io.github.nindzyago.torrentofamily.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

class KeyFrameTest {
    private val packed = byteArrayOf(2, 1, 0x0f, 0, 0x08, 0x70, 0x0f, 0, 0x08, 0x70, 0, 0, 0, 3, 9, 9, 9, 1, 2)

    @Test
    fun `reads what the core has packed`() {
        val k = KeyFrame.of(packed)!!
        assertEquals("video/hevc", k.mime)
        assertEquals(listOf(1, 3840, 2160, 3840, 2160, 3, 14), listOf(k.turns, k.width, k.height, k.shownWidth, k.shownHeight, k.configSize, k.start))
        // it will stand once it is turned
        assertEquals(480 to 270, k.fitted(480, 480))
        assertEquals(720 to 405, k.fitted(1280, 720))
        assertNull(KeyFrame.of(packed.copyOf(17)))
        assertNull(KeyFrame.of(ByteArray(0)))
        assertTrue(KeyFrame.possible("/Media/a.b/C.MOV"))
        assertTrue(!KeyFrame.possible("/Media/a.mov/C.avi"))
    }

    /** A picture of 64x32 whose left half has one colour and whose right half another. */
    private fun planes(left: IntArray, right: IntArray, wide: Int): List<Shrink.Plane> {
        fun plane(w: Int, h: Int, step: Int, a: Int, b: Int): Shrink.Plane {
            val row = w * step + 6
            val data = ByteArray(row * h - 6)
            for (y in 0 until h) for (x in 0 until w) data[y * row + x * step + wide - 1] = (if (x < w / 2) a else b).toByte()
            return Shrink.Plane(ByteBuffer.wrap(data), row, step, wide - 1)
        }
        return listOf(plane(64, 32, wide, left[0], right[0]), plane(32, 16, 2 * wide, left[1], right[1]), plane(32, 16, 2 * wide, left[2], right[2]))
    }

    private fun near(expected: Int, actual: Int) {
        for (shift in listOf(0, 8, 16)) {
            val (a, b) = (expected shr shift and 0xFF) to (actual shr shift and 0xFF)
            assertTrue("${Integer.toHexString(expected)} ${Integer.toHexString(actual)}", abs(a - b) <= 3)
        }
    }

    @Test
    fun `colours come out right with 8 and 10 bits`() {
        val red = intArrayOf(63, 102, 240)
        val white = intArrayOf(235, 128, 128)
        for (wide in 1..2) {
            val out = Shrink.pixels(planes(red, white, wide), 0, 0, 64, 32, 8, 4, full = false, old = false)
            assertEquals(32, out.size)
            near(0xFFFF0000.toInt(), out[0])
            near(0xFFFFFFFF.toInt(), out[7])
            near(0xFFFF0000.toInt(), out[24])
            near(0xFFFFFFFF.toInt(), out[31])
        }
        // the same white when all steps are in use
        near(0xFFFFFFFF.toInt(), Shrink.pixels(planes(red, intArrayOf(255, 128, 128), 1), 0, 0, 64, 32, 8, 4, full = true, old = false)[7])
        // a part of the picture only: the right half
        near(0xFFFFFFFF.toInt(), Shrink.pixels(planes(red, white, 1), 32, 0, 32, 32, 8, 8, full = false, old = false)[0])
    }
}
