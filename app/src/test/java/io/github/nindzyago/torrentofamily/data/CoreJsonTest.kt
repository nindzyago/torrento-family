package io.github.nindzyago.torrentofamily.data

import io.github.nindzyago.torrentofamily.core.NasException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreJsonTest {
    @Test
    fun `reads a library`() {
        val page = CoreJson.library(
            """{"films":[{"p":"/Media/Trips/Norway 2024","n":"Norway 2024","d":"May 2024","y":2024,"ph":12,"vi":3,"kids":true,
               "f":[{"p":"/Media/Trips/Norway 2024/IMG_1.JPG","n":"IMG_1.JPG","k":"p","s":3000000000,"m":1715000000}]},
               {"p":"/Media/Trips/Lib.fcpbundle","n":"Lib","ph":-1,"vi":-1,"lib":true}],
               "sections":[ ],"scanned":1766500000,"broken":7,"later":{"a":[1,{"b":null}],"c":"x"}}""",
        )
        assertEquals(1766500000L, page.scanned)
        assertTrue(page.sections.isEmpty())
        val (first, second) = page.films
        assertEquals(Node("/Media/Trips/Norway 2024", "Norway 2024", "May 2024", 2024, 12, 3, false, true, first.frames), first)
        assertEquals(3_000_000_000L, first.frames.single().size)
        assertEquals(15, first.total)
        assertEquals(-1, second.total)
        assertTrue(second.isLibrary)
        assertNull(second.year)
    }

    @Test
    fun `reads folders and albums`() {
        val item = """{"p":"/Media/a/DJI_1.MP4","n":"DJI_1.MP4","k":"v","s":5,"m":-1,"x":"/Media/a/DJI_1.LRF","t":null}"""
        val folder = CoreJson.folder("""{"node":{"p":"/Media/a","n":"a","ph":0,"vi":1},"kids":[{"p":"/Media/a/b","n":"b"}],"items":[$item]}""")
        assertEquals("b", folder.folders.single().title)
        val video = folder.items.single()
        assertTrue(video.isVideo)
        assertEquals("/Media/a/DJI_1.LRF", video.proxy)
        assertNull(video.poster)
        assertEquals(-1L, video.mtime)
        assertEquals(folder.items, CoreJson.album("""{"node":{"p":"/Media/a","n":"a"},"items":[$item]}""").items)
    }

    @Test
    fun `understands escapes`() {
        val p = JsonPull(""" "a\"b\\c\/d\n\u0416 я" """)
        assertEquals("a\"b\\c/d\nЖ я", p.string())
    }

    @Test
    fun `broken answers are an error, not a crash`() {
        for (text in listOf("", "{", """{"films":[{"p":"x""", "[]", """{"films":[{"p":"\u12"}]}""", """{"films":[{"ph":"x"}]}""", """{"films" 1}""")) {
            assertEquals(text, "bad", assertThrows(NasException::class.java) { CoreJson.library(text) }.code)
        }
    }

    @Test
    fun `favourite folders survive writing and reading`() {
        val photo = MediaItem("/Media/S/a \"b\".jpg", "a \"b\".jpg", Kind.Photo, 5, 6)
        val folders = listOf(
            Node("/Media/S", "S", "2023", 2023, 3, 4, hasFolders = true, frames = listOf(photo), more = listOf(photo.copy(path = "/Media/S/c.mp4", name = "c.mp4", kind = Kind.Video))),
            Node("/Media/L.fcpbundle", "L", isLibrary = true),
        )
        assertEquals(folders, Favorites.decodeFolders(Favorites.encodeFolders(folders)))
    }

    @Test
    fun `favourites survive writing and reading`() {
        val items = listOf(
            MediaItem("/Media/Дача/Клип \"1\".mov", "Клип \"1\".mov", Kind.Video, 5_000_000_000, 1_700_000_000, "/Media/p.lrf", "/Media/p.thm"),
            MediaItem("/Media/DVD/VTS_01_1.VOB", "DVD", Kind.Video, 10, 20, parts = listOf("/Media/DVD/VTS_01_1.VOB", "/Media/DVD/VTS_01_2.VOB")),
            MediaItem("/Media/a.jpg", "a.jpg", Kind.Photo, 1, 2),
        )
        assertEquals(items, Favorites.decode(Favorites.encode(items)))
        assertEquals(emptyList<MediaItem>(), Favorites.decode("[]"))
    }
}
