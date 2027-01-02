package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.Kind
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import org.junit.Assert.assertEquals
import org.junit.Test

/** A grid parted by folders: favourites. */
class PartsTest {
    private fun item(path: String) = MediaItem(path, path.substringAfterLast('/'), Kind.Photo, 1, 1)

    @Test fun `pictures of a trip come together and the newest heart stays in front`() {
        val mixed = listOf("/M/Trips/Kenya/Day 1/a.jpg", "/M/Trips/Alps/b.jpg", "/M/Trips/Kenya/DCIM/c.jpg", "/M/Home/d.jpg", "/M/Trips/Alps/e.jpg").map(::item)
        val sorted = byTrip(mixed)
        assertEquals(listOf("a.jpg", "c.jpg", "b.jpg", "e.jpg", "d.jpg"), sorted.map { it.name })
        assertEquals(listOf("/M/Trips/Kenya" to 2, "/M/Trips/Alps" to 2, "/M/Home" to 1), partsOf(sorted).map { it.folder to it.size })
        assertEquals("already in order", sorted, byTrip(sorted))
        assertEquals(emptyList<MediaItem>(), byTrip(emptyList()))
    }

    @Test fun `a folder without a name of its own gives way to the one in it`() {
        assertEquals("/M/Children/Фото/2005", tripOf("/M/Children/Фото/2005/May/a.jpg"))
        assertEquals("2005", tripName("/M/Children/Photos/2005/a.jpg"))
        assertEquals("nothing else to call it", "/M/Children", tripOf("/M/Children/Photos/a.jpg"))
        assertEquals("/M/Trips/Kenya", tripOf("/M/Trips/Kenya/Day 1/a.jpg"))
    }

    @Test fun `folders of the same name are told apart`() {
        assertEquals(listOf("Trips / 2020", "Home / 2020", "Kenya"), partNames(listOf(FolderPart("/M/Trips/2020", 1), FolderPart("/M/Home/2020", 1), FolderPart("/M/Trips/Kenya", 1))))
    }

    // rows: 0..5, 6..7 | 8 | 9..14, 15..20, 21..22
    private val rows = GridRows(listOf(8, 1, 14))
    private fun move(index: Int, key: RemoteKey, repeat: Int = 0) = moveInGrid(index, 23, key, repeat, grid = rows)

    @Test fun `up and down go over the names of the folders`() {
        assertEquals(6, rows.rows)
        assertEquals("a shorter row", 7, move(4, RemoteKey.Down))
        assertEquals("the next folder", 8, move(7, RemoteKey.Down))
        assertEquals(9, move(8, RemoteKey.Down))
        assertEquals(8, move(12, RemoteKey.Up))
        assertEquals(6, move(8, RemoteKey.Up))
        assertEquals(TO_BUTTONS, move(3, RemoteKey.Up))
        assertEquals("the last row", 22, move(22, RemoteKey.Down))
        assertEquals("left and right go on in the next folder", 8, move(7, RemoteKey.Right))
        assertEquals("a screen at a time", 15, move(0, RemoteKey.Next))
    }

    @Test fun `every picture can be reached and comes back from its place in the grid`() {
        for (heads in listOf(Heads(0, rows, true), Heads(1, rows, true), Heads(2, GridRows(listOf(23)), false), Heads(0, GridRows(listOf(23)), false))) {
            val places = (0..22).map(heads::itemOf)
            assertEquals(places.sorted().distinct(), places)
            assertEquals((0..22).toList(), places.map(heads::pictureAt))
        }
        // three names between the pictures
        assertEquals(25, Heads(0, rows, true).itemOf(22))
    }

    @Test fun `the highlighted row is on the screen with the name of its folder`() {
        val heads = Heads(0, rows, true)
        assertEquals(0, heads.topFor(0))
        assertEquals(0, heads.topFor(7))
        assertEquals("the name of the second folder", 9, heads.topFor(8))
        assertEquals("the name of the third folder", 11, heads.topFor(9))
        assertEquals(11, heads.topFor(15))
        assertEquals("the row before it", heads.itemOf(15), heads.topFor(21))
        for (i in 0..22) {
            val down = heads.offsetOf(heads.itemOf(i)) - heads.offsetOf(heads.topFor(i))
            assert(down in 0f..340f) { "picture $i is $down below the top" }
        }
    }

    @Test fun `names take up room above their pictures`() {
        val heads = Heads(1, rows, true)
        assertEquals(0f, heads.offsetOf(0))
        assertEquals("the first name, under the row of folders", 150f, heads.offsetOf(1))
        assertEquals(188f, heads.offsetOf(2))
        assertEquals("the second name", 150f + 38f + 2 * 101f, heads.offsetOf(10))
        assertEquals(150f + 2 * 38f + 2 * 101f, heads.offsetOf(11))
    }

    @Test fun `a plain grid stands as before`() {
        val heads = Heads(0, GridRows(listOf(100)), false)
        for (i in 0..99) {
            assertEquals(i, heads.itemOf(i))
            assertEquals(i / GRID_COLUMNS * 101f, heads.offsetOf(i))
            assertEquals(topRow(i / GRID_COLUMNS, 17) * GRID_COLUMNS, heads.topFor(i))
        }
        assertEquals("nothing in it", 0, Heads(1, GridRows(listOf(0)), false).pictureAt(0))
        assertEquals(0, GridRows(emptyList()).rows)
    }
}
