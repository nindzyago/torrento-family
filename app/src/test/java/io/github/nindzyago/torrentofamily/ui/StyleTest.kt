package io.github.nindzyago.torrentofamily.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StyleTest {
    @Test fun `without a choice the theme is the classic one`() {
        assertEquals(Look.Classic, lookNamed(null))
        assertEquals(Look.Classic, lookNamed("a theme of a later version"))
        assertNull(faceNamed(null))
        assertNull(faceNamed("a font of a later version"))
    }

    /** The names are in the settings of every box: a renamed one would be forgotten there. */
    @Test fun `the saved names stay`() {
        assertEquals(listOf("Classic", "Techno", "Omarchy"), Look.entries.map { it.name })
        assertEquals(listOf("Roboto", "Tektur", "JetBrains", "Onest", "Exo"), Face.entries.map { it.name })
        Look.entries.forEach { assertEquals(it, lookNamed(it.name)) }
        Face.entries.forEach { assertEquals(it, faceNamed(it.name)) }
    }
}
