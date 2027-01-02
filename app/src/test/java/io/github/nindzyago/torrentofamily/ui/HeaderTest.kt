package io.github.nindzyago.torrentofamily.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class HeaderTest {
    private val buttons = headerButtons(switch = false, update = false)

    @Test fun `names of the screens come first and what is not always there last`() {
        assertEquals(Tab.entries.map(HeaderButton::Name), buttons.take(Tab.entries.size))
        val all = headerButtons(switch = true, update = true)
        assertEquals("the others keep their numbers", buttons, all.take(buttons.size))
        assertEquals(HeaderButton.Update, all.last())
    }

    @Test fun `from the icons one comes back to the open screen`() {
        val icon = Tab.entries.size
        assertEquals(Tab.Home.ordinal, stepInHeader(icon, -1, Tab.Home, buttons.size))
        assertEquals(Tab.Recent.ordinal, stepInHeader(icon, -1, Tab.Recent, buttons.size))
        assertEquals(icon, stepInHeader(icon + 1, -1, Tab.Home, buttons.size))
        assertEquals(icon, stepInHeader(Tab.Recent.ordinal, 1, Tab.Recent, buttons.size))
        assertEquals(0, stepInHeader(0, -1, Tab.Home, buttons.size))
        assertEquals(buttons.lastIndex, stepInHeader(buttons.lastIndex, 1, Tab.Home, buttons.size))
    }

    @Test fun `the screens beside each other do not pile up and back leads to the main one`() {
        var left = 0
        val stack = BackStack(Screen.Cinema).apply { leave = { left++ } }
        val home = stack.top
        (home.state as CinemaState).spot = CinemaSpot(page = 2, key = "a", header = 0)
        stack.tab(Tab.Folders)
        assertEquals(Tab.Folders.ordinal, (stack.top.state as FoldersState).header)
        stack.tab(Tab.Recent)
        assertEquals(Screen.History, stack.top.screen)
        assertEquals(Tab.Recent.ordinal, (stack.top.state as HistoryState).header)
        stack.back()
        assertSame(home, stack.top)
        assertEquals("on the film, not on the header", CinemaSpot(page = 2, key = "a"), (home.state as CinemaState).spot)
        stack.tab(Tab.Folders)
        stack.tab(Tab.Home)
        assertSame(home, stack.top)
        assertEquals(0, (home.state as CinemaState).spot.header)
        stack.back()
        assertEquals(1, left)
    }

    @Test fun `folders opened inside have no highlight on the header`() {
        val stack = BackStack(Screen.Cinema)
        stack.open(Screen.Folders("/Media/Trips"))
        assertEquals(-1, (stack.top.state as FoldersState).header)
    }
}
