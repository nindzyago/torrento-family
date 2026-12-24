package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.Kind
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MovesTest {
    private fun at(list: List<String>, key: String?, was: Int) = list.whereIs(key, was) { it }

    @Test fun `a film keeps the highlight when newer ones appear above it`() {
        assertEquals(2, at(listOf("new", "newer", "mine"), "mine", 0))
        assertEquals(1, at(listOf("a", "mine"), "mine", 1))
    }

    @Test fun `when a film is gone its neighbour takes the place`() {
        assertEquals(1, at(listOf("a", "b", "c"), "gone", 1))
        assertEquals(2, at(listOf("a", "b", "c"), "gone", 9))
        assertEquals(0, at(listOf("a"), null, 0))
        assertEquals(-1, at(emptyList(), "gone", 3))
    }

    private fun cinema(spot: CinemaSpot, key: RemoteKey, repeat: Int = 0) = moveInCinema(spot, key, repeat, pages = 3, tiles = 8, pills = 4)

    @Test fun `up from the first film goes to the header and down comes back`() {
        val header = cinema(CinemaSpot(frame = 2, key = "a"), RemoteKey.Up)
        assertEquals(0, header.header)
        assertEquals(CinemaSpot(frame = 2, key = "a"), cinema(header, RemoteKey.Down))
        assertEquals(3, cinema(header.copy(header = 3), RemoteKey.Right).header)
        assertEquals(0, cinema(header, RemoteKey.Left).header)
    }

    @Test fun `a held arrow stops at the ends and a new press goes on`() {
        val first = CinemaSpot(key = "a")
        assertEquals(first, cinema(first, RemoteKey.Up, repeat = 3))
        val last = CinemaSpot(page = 2, key = "c")
        assertEquals(last, cinema(last, RemoteKey.Down, repeat = 3))
        assertEquals(0, cinema(last, RemoteKey.Down).page)
    }

    @Test fun `another film starts from its first picture`() {
        assertEquals(CinemaSpot(page = 1), cinema(CinemaSpot(frame = 5, key = "a"), RemoteKey.Down))
        assertEquals(7, cinema(CinemaSpot(frame = 7), RemoteKey.Right).frame)
        assertEquals(0, cinema(CinemaSpot(frame = 0), RemoteKey.Left).frame)
        assertEquals(0, moveInCinema(CinemaSpot(), RemoteKey.Right, 0, pages = 1, tiles = 0, pills = 4).frame)
    }

    @Test fun `inside a folder there is no header and the films go round`() {
        fun inside(spot: CinemaSpot, key: RemoteKey, repeat: Int = 0, pages: Int = 3) = moveInCinema(spot, key, repeat, pages, tiles = 8, pills = 0)
        assertEquals(CinemaSpot(page = 2), inside(CinemaSpot(key = "a"), RemoteKey.Up))
        assertEquals(CinemaSpot(key = "a"), inside(CinemaSpot(key = "a"), RemoteKey.Up, repeat = 2))
        assertEquals("the only one", CinemaSpot(key = "a"), inside(CinemaSpot(key = "a"), RemoteKey.Up, pages = 1))
        assertEquals(0, inside(CinemaSpot(page = 2), RemoteKey.Down).page)
    }

    private fun above(at: GridPlace, key: RemoteKey, parts: GridParts, repeat: Int = 0) = moveAboveGrid(at, key, repeat, parts)

    @Test fun `favourites go from the buttons to the folders to the pictures and back`() {
        val parts = GridParts(pictures = 9, folders = 3)
        val folder = GridPlace(folder = 0)
        assertEquals(folder, above(GridPlace(button = 1), RemoteKey.Down, parts))
        assertEquals(GridPlace(folder = 2), above(GridPlace(folder = 2), RemoteKey.Right, parts))
        assertEquals(GridPlace(), above(folder, RemoteKey.Down, parts))
        assertEquals("nothing below", folder, above(folder, RemoteKey.Down, GridParts(pictures = 0, folders = 3)))
        assertEquals(GridPlace(button = 0), above(folder, RemoteKey.Up, parts))
        assertEquals("no buttons without pictures", folder, above(folder, RemoteKey.Up, GridParts(pictures = 0, folders = 3)))
        assertEquals("an album has no folders here", GridPlace(), above(GridPlace(button = 0), RemoteKey.Down, GridParts(pictures = 9)))
        assertEquals(folder, aboveGrid(parts))
    }

    @Test fun `two shelves - buttons, folders, videos, photos`() {
        val parts = GridParts(pictures = 9, folders = 2, videos = 800, lastVideo = 7)
        val down = generateSequence(GridPlace(button = 0)) { above(it, RemoteKey.Down, parts) }.take(4).toList()
        assertEquals(listOf(GridPlace(button = 0), GridPlace(folder = 0), GridPlace(video = 7), GridPlace()), down)
        assertEquals(GridPlace(video = 7), aboveGrid(parts))
        assertEquals(GridPlace(folder = 0), above(GridPlace(video = 7), RemoteKey.Up, parts))
        assertEquals(GridPlace(button = 0), above(GridPlace(video = 7), RemoteKey.Up, parts.copy(folders = 0)))
        assertEquals("a held key stops at the videos", GridPlace(video = 7), above(GridPlace(video = 7), RemoteKey.Down, parts, repeat = 3))
        assertEquals(GridPlace(video = 0), above(GridPlace(video = 0), RemoteKey.Left, parts))
        assertEquals(GridPlace(video = 799), above(GridPlace(video = 799), RemoteKey.Right, parts, repeat = 90))
        assertEquals("a screen at a time", GridPlace(video = 11), above(GridPlace(video = 7), RemoteKey.Next, parts))
        assertTrue(above(GridPlace(video = 7), RemoteKey.Right, parts, repeat = 90).video > 8)
        assertEquals("a short row never speeds up", 1, tilesPerPress(90, 30))
        assertEquals("the row has become shorter", GridPlace(video = 1), above(GridPlace(button = 0), RemoteKey.Down, GridParts(pictures = 9, videos = 2, lastVideo = 7)))
    }

    @Test fun `up from the pictures leads to the chosen side of the switch`() {
        val parts = GridParts(pictures = 9, buttons = 5, home = 3)
        assertEquals(GridPlace(button = 3), aboveGrid(parts))
        assertEquals(GridPlace(button = 4), above(GridPlace(button = 4), RemoteKey.Right, parts))
        assertEquals(GridPlace(button = 2), above(GridPlace(button = 3), RemoteKey.Left, parts))
        assertEquals("the switch is gone", GridPlace(button = 1), placeInGrid(GridPlace(button = 4), GridParts(pictures = 9)))
        val none = GridParts(pictures = 0, folders = 1, buttons = 5, home = 3)
        assertEquals("nothing of this kind, but the switch is there", GridPlace(button = 3), above(GridPlace(folder = 0), RemoteKey.Up, none))
        assertEquals(GridPlace(button = 3), placeInGrid(GridPlace(button = 3), none))
        val bare = none.copy(firstButton = 2)
        assertEquals("nothing to play: only the switch is left", GridPlace(button = 2), above(GridPlace(button = 2), RemoteKey.Left, bare))
        assertEquals(GridPlace(button = 2), placeInGrid(GridPlace(button = 0), bare))
    }

    @Test fun `a heart taken off moves the highlight to what is left`() {
        assertEquals(GridPlace(folder = 1), placeInGrid(GridPlace(folder = 2), GridParts(pictures = 5, folders = 2)))
        assertEquals(GridPlace(), placeInGrid(GridPlace(folder = 0), GridParts(pictures = 5)))
        assertEquals(GridPlace(folder = 0), placeInGrid(GridPlace(), GridParts(pictures = 0, folders = 2)))
        assertEquals(GridPlace(), placeInGrid(GridPlace(video = 3), GridParts(pictures = 5)))
        assertEquals("the list is on its way", GridPlace(button = 0), placeInGrid(GridPlace(), GridParts(pictures = null)))
    }

    @Test fun `grid moves by rows and keeps the column`() {
        assertEquals(8, moveInGrid(2, 100, RemoteKey.Down, 0))
        assertEquals(2, moveInGrid(8, 100, RemoteKey.Up, 0))
        assertEquals(TO_BUTTONS, moveInGrid(2, 100, RemoteKey.Up, 0))
        assertEquals("held up stays in the first row", 2, moveInGrid(2, 100, RemoteKey.Up, 5))
        assertEquals("to a shorter last row", 99, moveInGrid(95, 100, RemoteKey.Down, 0))
        assertEquals(97, moveInGrid(97, 100, RemoteKey.Down, 0))
        assertEquals(99, moveInGrid(99, 100, RemoteKey.Right, 0))
        assertEquals(6, moveInGrid(5, 100, RemoteKey.Right, 0))
        assertEquals(TO_BUTTONS, moveInGrid(0, 0, RemoteKey.Up, 0))
        assertEquals(0, moveInGrid(0, 1, RemoteKey.Next, 0))
    }

    @Test fun `a held key crosses 21 000 pictures in seconds and a small album row by row`() {
        var index = 0
        var presses = 0
        while (index < 20_994) index = moveInGrid(index, 21_000, RemoteKey.Down, presses++)
        assertTrue("$presses presses", presses in 100..200)
        assertEquals(1, rowsPerPress(500, rows = 17))
        assertEquals(1, rowsPerPress(0, rows = 3500))
    }

    @Test fun `the highlighted row stays on the screen`() {
        assertEquals(0, topRow(0, 100))
        assertEquals(0, topRow(1, 100))
        assertEquals(4, topRow(5, 100))
        assertEquals(96, topRow(99, 100))
        assertEquals(0, topRow(1, 2))
    }

    @Test fun `the picture the viewer was left on takes the place of the one it was opened from`() {
        val frames = listOf("a", "b", "c").map(::item)
        assertEquals(listOf("a", "x", "c"), withGuest(frames, 1, item("x")).map { it.path })
        assertEquals(frames, withGuest(frames, 7, item("x")))
        assertEquals(frames, withGuest(frames, 1, null))
        // it became the cover while the viewer was open: one copy, and still where the highlight is
        assertEquals(listOf("a", "x", "b"), withGuest(listOf("x", "a", "b").map(::item), 1, item("x")).map { it.path })
    }

    @Test fun `address as people type it`() {
        assertEquals("nas.local" to null, typedAddress(" nas.local "))
        assertEquals("nas.local" to "Photos", typedAddress("smb://nas.local/Photos/"))
        assertEquals("box" to "Photos", typedAddress("\\\\box\\Photos\\2024"))
        assertEquals("10.0.0.5:4450" to null, typedAddress("10.0.0.5:4450/"))
        assertEquals("" to null, typedAddress("  "))
    }

    @Test fun `path as breadcrumbs`() {
        assertEquals(listOf("Trips", "Kenya"), crumbs("/Media/Trips/Kenya"))
        assertEquals(emptyList<String>(), crumbs("/Media"))
        assertEquals(listOf("Trips", "Kenya"), crumbs("/Media/Trips/Kenya.fcpbundle"))
    }

    private fun item(path: String) = MediaItem(path, path, Kind.Photo, 1, 1)
}
