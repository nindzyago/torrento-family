package io.github.nindzyago.torrentofamily.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class IdeasTest {
    @Test
    fun `added speech becomes another sentence`() {
        assertEquals("Хочу карту поездок", Idea.join("", "хочу карту поездок"))
        assertEquals("Хочу карту поездок. С датами", Idea.join("Хочу карту поездок", " с датами "))
        assertEquals("Is it possible? Please", Idea.join("Is it possible?", "please"))
        assertEquals("Хочу карту", Idea.join("Хочу карту", " "))
        assertEquals(Idea.MAX_TEXT, Idea.join("я".repeat(400), "ю".repeat(400)).length)
    }

    @Test
    fun `waiting ideas survive being stored`() {
        val ideas = listOf(Idea.of("Кавычки \" и\nстрока", "ru", "0.8.0"), Idea.of("A map", "en", "0.8.0"))
        assertEquals(ideas, Idea.list(Idea.text(ideas)))
        assertNotEquals(ideas[0].id, ideas[1].id)
        assertEquals(emptyList<Idea>(), Idea.list(null))
        assertEquals(emptyList<Idea>(), Idea.list("{broken"))
    }

    @Test
    fun `only an idea the server can never take is given up`() {
        assertEquals(Sent.ToAuthor, Sent.of(201))
        assertEquals(Sent.Refused, Sent.of(400))
        for (status in listOf(0, 404, 429, 500, 503)) assertEquals(Sent.Later, Sent.of(status))
    }
}
