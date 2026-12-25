package io.github.nindzyago.torrentofamily.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private val notes = """
        |
        |- **A new colour**: the logo and
        |  the buttons.
        |- See [the guide](https://example.com/a) and `adb`.
        |
        |## По-русски
        |
        |- **Новый цвет**: логотип и
        |  кнопки.
        |""".trimMargin()

    @Test fun `versions are compared by their numbers`() {
        assertTrue(Updates.isNewer("0.10.0", "0.9.1"))
        assertTrue(Updates.isNewer("0.7.3", "0.7.2"))
        assertTrue(Updates.isNewer("1.0", "0.9.9"))
        assertFalse(Updates.isNewer("0.7.3", "0.7.3"))
        assertFalse(Updates.isNewer("0.7", "0.7.0"))
        assertFalse(Updates.isNewer("0.7.2", "0.7.10"))
    }

    @Test fun `what is new comes in the language of the app and without markup`() {
        assertEquals("• A new colour: the logo and the buttons.\n• See the guide and adb.", Updates.whatsNew(notes, russian = false))
        assertEquals("• Новый цвет: логотип и кнопки.", Updates.whatsNew(notes.replace("\n", "\r\n"), russian = true))
        assertEquals("", Updates.whatsNew("", russian = true))
        assertEquals("no Russian part", "", Updates.whatsNew("- Text", russian = true))
    }

    @Test fun `a long list ends with a whole point`() {
        val long = "- " + "a".repeat(30) + "\n- " + "b".repeat(30)
        assertEquals("• " + "a".repeat(30), Updates.whatsNew(long, russian = false, room = 40))
        assertEquals("• " + "a".repeat(8) + "…", Updates.whatsNew(long, russian = false, room = 10))
    }

    @Test fun `the answer of GitHub`() {
        val text = """{"tag_name":"v0.8.0","body":"- New","assets":[{"name":"notes.txt","browser_download_url":"https://a/n"},{"name":"torrento-family.apk","browser_download_url":"https://a/b.apk"}]}"""
        assertEquals(Release("0.8.0", "https://a/b.apk", "- New"), Updates.read(text))
        assertTrue(runCatching { Updates.read("""{"tag_name":"v1","assets":[]}""") }.isFailure)
    }
}
