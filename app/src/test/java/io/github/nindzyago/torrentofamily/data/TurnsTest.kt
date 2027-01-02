package io.github.nindzyago.torrentofamily.data

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TurnsTest {
    @get:Rule val folder = TemporaryFolder()
    private val photo = MediaItem("/Media/Дача \"1\"/a.jpg", "a.jpg", Kind.Photo, 10, 20)

    private fun file() = File(folder.root, "turns.json")

    private fun waitFor(text: String) {
        repeat(200) { if (file().exists() && file().readText() == text) return else Thread.sleep(10) }
        assertEquals(text, file().readText())
    }

    @Test
    fun `a turn is kept and four of them are none`() {
        val turns = Turns(Store(file()))
        val seen = List(5) { turns.turn(photo); turns.of(photo) }
        assertEquals(listOf(1, 2, 3, 0, 1), seen)
        // the file is written in the background and had one quarter in it before: a second photo tells the last text from the first
        val other = photo.copy(path = "/Media/b.jpg")
        turns.turn(other)
        waitFor(Turns.encode(listOf(Turn(photo.path, 10, 20, 1), Turn(other.path, 10, 20, 1))))
        assertEquals(1, Turns(Store(file())).of(photo))
    }

    @Test
    fun `a replaced file and a video are not turned`() {
        val turns = Turns(Store(file()))
        turns.turn(photo)
        assertEquals(0, turns.of(photo.copy(mtime = 21)))
        assertEquals(0, turns.of(photo.copy(path = "/Media/b.jpg")))
        // the new file starts from the beginning
        turns.turn(photo.copy(mtime = 21))
        assertEquals(1, turns.of(photo.copy(mtime = 21)))
        val video = photo.copy(path = "/Media/c.mp4", kind = Kind.Video)
        turns.turn(video)
        assertEquals(0, turns.of(video))
    }
}
