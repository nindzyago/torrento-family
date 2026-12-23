package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.FolderPage
import io.github.nindzyago.torrentofamily.data.Kind
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class BackStackTest {
    private val grid = Screen.Grid("/Media/A", "A")

    @Test
    fun `back returns to the same state and leaves from the first screen`() {
        var left = 0
        val stack = BackStack(Screen.Cinema).apply { leave = { left++ } }
        val cinema = stack.top
        stack.open(grid)
        assertSame(cinema, stack.below(stack.top))
        stack.back()
        assertSame(cinema, stack.top)
        assertEquals(0, left)
        stack.back()
        assertEquals(1, left)
        assertSame(cinema, stack.top)
        assertNull(stack.below(cinema))
    }

    @Test
    fun `what voice has found takes the place of the search`() {
        val stack = BackStack(Screen.Cinema)
        stack.search("kenya")
        assertEquals("kenya", stack.top.query)
        val first = stack.top
        stack.search(null)
        assertNotSame(first, stack.top)
        stack.open(grid)
        assertEquals(grid, stack.top.screen)
        stack.back()
        assertEquals(Screen.Cinema, stack.top.screen)
    }

    @Test
    fun `reset does not make a screen that is there anew`() {
        val stack = BackStack(Screen.Setup)
        stack.reset(Screen.Cinema)
        val cinema = stack.top
        stack.reset(Screen.Cinema)
        assertSame(cinema, stack.top)
        stack.open(Screen.Settings)
        stack.reset(Screen.Setup)
        stack.back()
        assertEquals(Screen.Setup, stack.top.screen)
    }

    @Test
    fun `lines of a folder`() {
        fun item(name: String, kind: Kind) = MediaItem("/Media/S/$name", name, kind, 1, 1)
        val sub = Node("/Media/S/T", "T")
        val node = Node("/Media/S", "S", photos = 5, videos = 5)
        assertEquals(listOf(FolderRow.Kind.All), folderRows("/Media/S", null).map { it.kind })
        assertEquals("S", folderRows("/Media/S", null)[0].node.title)
        // pictures only: "everything" is the same thing
        assertEquals(1, folderRows("/Media/S", FolderPage(node, emptyList(), listOf(item("a.jpg", Kind.Photo)))).size)
        val rows = folderRows("/Media/S", FolderPage(node, listOf(sub), listOf(item("a.jpg", Kind.Photo), item("b.mp4", Kind.Video), item("c.mp4", Kind.Video))))
        assertEquals(listOf(FolderRow.Kind.All, FolderRow.Kind.Loose, FolderRow.Kind.Folder), rows.map { it.kind })
        assertEquals(1 to 2, rows[1].node.photos to rows[1].node.videos)
        assertEquals("/Media/S/T", rows[2].key)
    }
}
