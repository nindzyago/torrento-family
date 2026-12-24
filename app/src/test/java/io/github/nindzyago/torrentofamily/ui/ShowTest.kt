package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.FolderPage
import io.github.nindzyago.torrentofamily.data.Kind
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.data.Settings
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.data.Split
import io.github.nindzyago.torrentofamily.data.UserChoices
import io.github.nindzyago.torrentofamily.data.only
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowTest {
    private fun photo(n: Int) = MediaItem("/Media/S/p$n.jpg", "p$n.jpg", Kind.Photo, 1, 1)
    private fun video(n: Int) = MediaItem("/Media/S/v$n.mp4", "v$n.mp4", Kind.Video, 1, 1)
    private val mixed = listOf(photo(1), video(1), photo(2), video(2), video(3))

    @Test
    fun `a folder of one kind has its numbers and pictures`() {
        val node = Node("/Media/S", "S", photos = 2, videos = 3, frames = listOf(photo(1), video(1)), more = listOf(photo(2), video(2), video(3)))
        val videos = node.only(Show.Videos)
        assertEquals(listOf(0, 3, 3), listOf(videos.photos, videos.videos, videos.total))
        assertEquals(listOf(video(1), video(2), video(3)), videos.frames)
        assertEquals(node, node.only(Show.All))
        assertEquals("not counted yet stays so", -1, Node("/Media/S", "S").only(Show.Photos).total)
    }

    @Test
    fun `folders without the chosen kind are left out, uncounted ones stay`() {
        val photos = Node("/Media/P", "P", photos = 4, videos = 0)
        val unknown = Node("/Media/U", "U")
        val page = FolderPage(Node("/Media", "Media"), listOf(photos, unknown), mixed)
        assertEquals(listOf("U"), page.only(Show.Videos).folders.map { it.title })
        assertEquals(3, page.only(Show.Videos).items.size)
        assertEquals(listOf("P", "U"), listOf(photos, unknown).only(Show.Photos).map { it.title })
    }

    @Test
    fun `the mode of a grid`() {
        val both = Listing.of(mixed)
        val photos = Listing.of(listOf(photo(1)))
        assertEquals(GridMode(Show.Videos), gridMode(Split.Tiles, Show.Videos, Show.All, both))
        assertEquals("no switch, nothing hidden", GridMode(Show.All), gridMode(Split.Tiles, Show.Videos, Show.All, photos))
        assertEquals(GridMode(Show.All, shelves = true), gridMode(Split.Shelves, Show.Videos, Show.Photos, both))
        assertEquals(GridMode(Show.All), gridMode(Split.Shelves, Show.All, Show.All, photos))
        assertEquals(GridMode(Show.Photos), gridMode(Split.Switch, Show.Videos, Show.Photos, both))
        assertEquals(both.photoItems, both.grid(GridMode(Show.All, shelves = true)))
        assertEquals(both.videoItems, both.shelf(GridMode(Show.All, shelves = true)))
    }

    @Test
    fun `the switch of an album starts from its first picture`() = runBlocking {
        val state = GridState(Show.Videos)
        state.show(mixed)
        assertEquals(3, state.pictures?.size)
        assertTrue(state.hasSwitch)
        state.index = 2
        assertFalse("the album has a switch of its own", state.pick(Show.Photos))
        assertEquals(0, state.index)
        assertEquals(listOf(photo(1), photo(2)), state.pictures)
    }

    @Test
    fun `the viewer comes back to the shelf of what was seen last`() = runBlocking {
        val state = GridState()
        state.rules(Split.Shelves, Show.All)
        // left before the list had come
        state.returned(video(2))
        state.show(mixed)
        assertEquals(GridPlace(video = 1), state.place(emptyList()))
        assertEquals(video(2), state.lit(state.place(emptyList())))
        state.returned(photo(2))
        assertEquals(photo(2), state.lit(state.place(emptyList())))
        // a new video in front: the row stays on the same one
        state.show(listOf(video(0)) + mixed)
        assertEquals(2, state.video)
        assertEquals(1, state.index)
    }

    @Test
    fun `the highlight stays on a video when the row of videos appears or goes`() = runBlocking {
        val state = GridState()
        state.rules(Split.Shelves, Show.All)
        state.show(listOf(video(1), video(2), video(3)))
        state.index = 2
        state.show(mixed)
        assertEquals(video(3), state.lit(state.place(emptyList())))
        state.show(listOf(video(0), video(1), video(2), video(3)))
        assertEquals(video(3), state.lit(state.place(emptyList())))
        assertTrue(state.place(emptyList()).onPicture)
    }

    @Test
    fun `the switch of the app leaves the film or goes to the next one that has something`() {
        val films = listOf(Node("/a", "a", photos = 1, videos = 1), Node("/b", "b", photos = 5, videos = 0), Node("/c", "c", photos = 0, videos = 2), Node("/d", "d", photos = 3, videos = 0))
        assertEquals("/a", films.near("/a", Show.Videos))
        assertEquals("/c", films.near("/b", Show.Videos))
        assertEquals("none after it", "/c", films.near("/d", Show.Videos))
        assertEquals("all folders", null, films.near(null, Show.Videos))
    }

    @Test
    fun `the choice survives writing and reading`() {
        for (split in Split.entries) assertEquals(split, Settings.read(Settings.write(UserChoices(split = split))).split)
        assertEquals("settings of an older version", Split.Tiles, Settings.read("{}").split)
    }
}
