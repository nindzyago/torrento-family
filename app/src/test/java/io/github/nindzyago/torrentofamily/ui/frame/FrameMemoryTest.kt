package io.github.nindzyago.torrentofamily.ui.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameMemoryTest {
    private val place = Place(Long.MAX_VALUE - 1, Long.MIN_VALUE + 3, "/Share/Trip \"one\"/a.jpg")

    @Test fun allBitsSurvive() {
        assertEquals(place, FrameMemory.decode(FrameMemory.encode(place, "films"), "films"))
        assertEquals(Place(5), FrameMemory.decode(FrameMemory.encode(Place(5), "films"), "films"))
    }

    @Test fun anotherSourceStartsAnew() {
        assertNull(FrameMemory.decode(FrameMemory.encode(place, "films"), "/Share/Trip"))
        assertNull(FrameMemory.decode(null, "films"))
        assertNull(FrameMemory.decode("{", "films"))
        assertNull(FrameMemory.decode("{\"source\":\"films\"}", "films"))
    }

    @Test fun titlesOfFolders() {
        assertEquals("Trip", folderTitle("/Share/2019/Trip.fcpbundle"))
        assertEquals("Trip", folderTitle("/Share/Trip/"))
    }
}
