package io.github.nindzyago.torrentofamily.ui.viewer

import io.github.nindzyago.torrentofamily.data.Kind
import io.github.nindzyago.torrentofamily.data.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderTest {
    private fun item(i: Int) = MediaItem("/Share/Trip/IMG_$i.jpg", "IMG_$i.jpg", Kind.Photo, 1, 1)
    private val items = (1..500).map(::item)

    @Test fun everyItemOnce() {
        val order = shuffled(items, 42)
        assertEquals(items.toSet(), order.toSet())
        assertEquals(items.size, order.size)
        assertNotEquals(items, order)
    }

    @Test fun theSameSeedGivesTheSameOrder() {
        assertEquals(shuffled(items, 42), shuffled(items.reversed(), 42))
        assertNotEquals(shuffled(items, 42), shuffled(items, 43))
    }

    @Test fun newItemsDoNotMoveTheOthers() {
        val later = shuffled(items + (501..600).map(::item), 7)
        assertEquals(shuffled(items, 7), later.filter { it in items })
    }

    @Test fun neighboursAreSpread() {
        val order = shuffled(items, 1).map { it.name.filter(Char::isDigit).toInt() }
        val close = order.zipWithNext().count { (a, b) -> kotlin.math.abs(a - b) <= 3 }
        assertTrue("$close pairs stayed together", close < 20)
    }

    @Test fun theChosenOneGoesFirst() {
        val order = shuffled(items, 5, "/Share/Trip/IMG_77.jpg")
        assertEquals("IMG_77.jpg", order[0].name)
        assertEquals(500, order.toSet().size)
        assertEquals(shuffled(items, 5), shuffled(items, 5, "/Share/gone.jpg"))
    }

    @Test fun keepsItsPlaceInAFreshList() {
        assertEquals(9, placeIn(items, "/Share/Trip/IMG_10.jpg", 3))
        assertEquals(10, placeIn(listOf(item(0)) + items, "/Share/Trip/IMG_10.jpg", 9))
        assertEquals(3, placeIn(items, "/Share/gone.jpg", 3))
        assertEquals(1, placeIn(items.take(2), "/Share/gone.jpg", 30))
        assertEquals(0, placeIn(emptyList(), null, 4))
    }

    @Test fun `a deleted picture gives its place to the next one`() {
        assertEquals("the next one", 2, indexWithout(gone = 2, index = 2, left = 4))
        assertEquals("the last one: the one before", 3, indexWithout(gone = 4, index = 4, left = 4))
        assertEquals("one before it is gone: the same picture", 2, indexWithout(gone = 0, index = 3, left = 4))
        assertEquals("one after it is gone", 1, indexWithout(gone = 3, index = 1, left = 4))
        assertEquals("nothing is left", 0, indexWithout(gone = 0, index = 0, left = 0))
    }
}
