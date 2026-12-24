package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.Kind
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupTest {
    private fun photo(path: String) = MediaItem("/Media/Trips/Kenya/$path", path, Kind.Photo, 1, 1)
    private val items = listOf("1.jpg", "2.jpg", "Best/3.jpg", "Best/4.jpg", "Bestiary/5.jpg").map(::photo)
    private fun names(items: List<MediaItem>) = items.map { it.name }

    @Test
    fun `hearts stay, the rest goes`() {
        val sorting = sortOut(items, setOf(items[1].path), emptyList(), "/Media/Trips/Kenya")
        assertEquals(listOf("2.jpg"), names(sorting.keep))
        assertEquals(listOf("1.jpg", "Best/3.jpg", "Best/4.jpg", "Bestiary/5.jpg"), names(sorting.drop))
        assertEquals("before 2", 0, sorting.placeOnOtherSide(items[0]))
        assertEquals("after 2", 1, sorting.placeOnOtherSide(items[3]))
        assertEquals("after 1", 1, sorting.placeOnOtherSide(items[1]))
    }

    @Test
    fun `a folder with a heart stays as a whole, but not the one that is cleaned`() {
        fun keep(vararg folders: String, place: String = "/Media/Trips/Kenya") = names(sortOut(items, emptySet(), folders.map { Node(it, it) }, place).keep)
        assertEquals(listOf("Best/3.jpg", "Best/4.jpg"), keep("/Media/Trips/Kenya/Best"))
        assertEquals(emptyList<String>(), keep("/Media/Trips/Kenya", "/Media/Trips", "/Media/Trips/Kenya 2"))
        assertEquals("only the pictures beside the folders are cleaned", emptyList<String>(), keep("/Media/Trips/Kenya/Best", place = LOOSE + "/Media/Trips/Kenya"))
    }

    @Test
    fun `the highlight goes between the halves`() {
        val left = HalfSpot(drop = false, keepAt = 2, dropAt = 7)
        assertEquals(left.copy(drop = true), moveInHalves(left, RemoteKey.Right, 0, keep = 5, drop = 20))
        assertEquals("a held arrow stays", left, moveInHalves(left, RemoteKey.Right, 3, keep = 5, drop = 20))
        assertEquals("nothing there", left.copy(dropAt = 0), moveInHalves(left, RemoteKey.Right, 0, keep = 5, drop = 0))
        val right = HalfSpot(drop = true, keepAt = 4, dropAt = 6)
        assertEquals(right.copy(drop = false), moveInHalves(right, RemoteKey.Left, 0, keep = 5, drop = 20))
        assertEquals(right.copy(dropAt = 3), moveInHalves(right, RemoteKey.Up, 0, keep = 5, drop = 20))
        assertNull("to the buttons", moveInHalves(right.copy(dropAt = 1), RemoteKey.Up, 0, keep = 5, drop = 20))
        // the last picture of the left half is not at its right edge
        assertTrue(moveInHalves(HalfSpot(false, keepAt = 4), RemoteKey.Right, 0, keep = 5, drop = 1)!!.drop)
    }

    @Test
    fun `an empty half gives the highlight away`() {
        assertEquals(HalfSpot(false, 4, 0), HalfSpot(true, 9, 3).within(keep = 5, drop = 0))
        assertEquals(HalfSpot(true, 0, 2), HalfSpot(false, 9, 3).within(keep = 0, drop = 3))
        assertEquals(HalfSpot(true, 0, 0), HalfSpot(true, 9, 3).within(keep = 0, drop = 0))
    }

    @Test
    fun `the last button of a folder`() = runBlocking {
        val video = MediaItem("/Media/Trips/Kenya/v.mp4", "v.mp4", Kind.Video, 1, 1)
        val state = GridState()
        state.show(items, hidden = 3)
        assertEquals(2, state.parts(emptyList()).buttons)
        state.corner(Corner.Hidden)
        assertEquals(2, state.cornerAt)
        assertEquals(3, state.parts(emptyList()).buttons)
        assertFalse(state.toClean)
        // the switch of a mixed folder stands before it
        state.show(items + video)
        state.corner(Corner.Clean)
        assertEquals(5, state.cornerAt)
        assertEquals(6, state.parts(emptyList()).buttons)
        // the highlight on it survives when it goes away
        state.go(GridPlace(button = 5), emptyList())
        state.corner(Corner.None)
        assertEquals(GridPlace(button = 4), state.place(emptyList()))
    }

    @Test
    fun `a folder opens at a picture`() = runBlocking {
        val state = GridState(Show.All, items[3])
        state.rules(Split.Tiles, Show.All)
        state.show(items)
        assertEquals(3, state.index)
        state.index = 1
        state.show(items + photo("6.jpg"))
        assertEquals("only at the start", 1, state.index)
    }

    @Test
    fun `the picture to start on may come with the second list`() = runBlocking {
        val state = GridState(Show.All, items[3])
        state.rules(Split.Tiles, Show.All)
        state.show(items.take(2))
        state.show(items)
        assertEquals(3, state.index)
        val moved = GridState(Show.All, items[3])
        moved.rules(Split.Tiles, Show.All)
        moved.show(items.take(2))
        moved.touched()
        moved.show(items)
        assertEquals("the user was faster", 0, moved.index)
    }

    @Test
    fun `files of other folders are not cleaned up`() {
        val place = "/Media/Trips/Kenya"
        val link = MediaItem("/Media/Trips/Lake/a.jpg", "a.jpg", Kind.Photo, 1, 1)
        assertFalse(link.liesIn(place))
        assertFalse(MediaItem("/Media/Trips/Kenya 2/a.jpg", "a.jpg", Kind.Photo, 1, 1).liesIn(place))
        assertTrue(items.all { it.liesIn(place) })
        assertEquals(listOf("1.jpg", "2.jpg"), names(items.filter { it.liesIn(LOOSE + place) }))
        assertTrue(photo("VIDEO_TS/VTS_01_1.VOB").liesIn(LOOSE + place))
    }

    @Test
    fun `a heart on another copy keeps the picture`() {
        val twin = items[0].copy(copies = listOf("/Media/Trips/Kenya/Copy/1.jpg"))
        fun keep(liked: Set<String>, vararg folders: String) = sortOut(listOf(twin), liked, folders.map { Node(it, it) }, "/Media/Trips/Kenya").keep.size
        assertEquals(0, keep(emptySet()))
        assertEquals(1, keep(setOf("/Media/Trips/Kenya/Copy/1.jpg")))
        assertEquals(1, keep(emptySet(), "/Media/Trips/Kenya/Copy"))
    }

    @Test
    fun `the trip of a picture`() {
        assertEquals("Kenya", tripName("/Media/Trips/Kenya/Day 1/a.jpg"))
        assertEquals("Trips", tripName("/Media/Trips/a.jpg"))
        assertEquals("Media", tripName("/Media/a.jpg"))
        assertEquals(LOOSE + "/Media", folderOf(MediaItem("/Media/a.jpg", "a.jpg", Kind.Photo, 1, 1)).path)
        assertEquals("/Media/Trips/Kenya/Day 1", folderOf(photo("Day 1/a.jpg")).path)
    }

    @Test
    fun `the folder a picture belongs to`() {
        assertEquals("/Media/Trips/Kenya", homeOf("/Media/Trips/Kenya/DCIM/100MEDIA/a.jpg"))
        assertEquals("/Media/Trips/Kenya", homeOf("/Media/Trips/Kenya/a.jpg"))
        assertEquals("/Media/Trips/Kenya", homeOf("/Media/Trips/Kenya/Видео/RAW/a.mp4"))
        assertEquals("/Media/Trips/Kenya.fcpbundle", homeOf("/Media/Trips/Kenya.fcpbundle/Day 1/Original Media/a.mov"))
        assertEquals("never above the first folder", "/Media/DCIM", homeOf("/Media/DCIM/100APPLE/a.jpg"))
        assertEquals("/Media", homeOf("/Media/a.jpg"))
        assertEquals("Trips / Kenya", placeText("/Media/Trips/Kenya.fcpbundle"))
        assertEquals("Media", placeText("/Media"))
    }
}
