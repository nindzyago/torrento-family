package io.github.nindzyago.torrentofamily.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Locale

class ListsTest {
    private fun item(path: String) = MediaItem(path, path.substringAfterLast('/'), Kind.Photo, 1, 2)

    @Test
    fun `the history survives writing and reading`() {
        val visits = listOf(
            Visit("/Media/Дача \"1\"", "Дача", 1_766_500_000, 12, 3, item("/Media/a.jpg"), item("/Media/b.jpg")),
            Visit("loose:/Media/S", "S", 5),
        )
        assertEquals(visits, History.decode(History.encode(visits)))
        assertEquals(emptyList<Visit>(), History.decode("[]"))
    }

    @Test
    fun `months are in the language of the app`() {
        val russian = Locale.forLanguageTag("ru")
        val node = Node("/Media/A", "A", subtitle = "февраль 2025")
        assertEquals("February 2025", node.dates(Locale.ENGLISH))
        assertEquals("февраль 2025", node.dates(russian))
        assertEquals("2023–2025", node.copy(subtitle = "2023–2025").dates(Locale.ENGLISH))
        assertEquals(null, node.copy(title = "Февраль 2025").dates(russian))
        assertEquals(null, node.copy(title = "Trip, February 2025").dates(Locale.ENGLISH))
        assertEquals(null, node.copy(subtitle = null).dates(russian))
    }

    @Test
    fun `folders and albums name their hidden files`() {
        val a = """{"p":"/Media/a.jpg","n":"a.jpg","k":"p","s":1,"m":2}"""
        assertEquals("a.jpg", CoreJson.folder("""{"node":{"p":"/Media","n":"M"},"kids":[],"items":[],"hidden":[$a]}""").hidden.single().name)
        assertEquals("a.jpg", CoreJson.album("""{"node":{"p":"/Media","n":"M"},"items":[],"hidden":[$a]}""").hidden.single().name)
    }

    @Test
    fun `a deletion counts what is done and why the rest is not`() {
        val start = Deletion(10)
        val some = start.plus(listOf("ok", "ok", "denied", "kept"))
        assertEquals(listOf(2, 4), listOf(some.deleted, some.done))
        val end = some.plus(listOf("ok", "offline")).let { d -> d.plus(List(d.total - d.done) { "offline" }) }
        assertEquals(mapOf("denied" to 1, "kept" to 1, "offline" to 5), end.left)
        assertEquals(10, end.done)
    }

    @Test
    fun `files of one folder are deleted together`() {
        val items = (0 until 30).map { item("/Media/${it % 2}/$it.jpg") }
        val portions = Deletion.portions(items)
        assertEquals(listOf(20, 10), portions.map { it.size })
        assertEquals(items.toSet(), portions.flatten().toSet())
        assertEquals(1, portions[0].take(15).map { it.path.substringBeforeLast('/') }.distinct().size)
    }

    @Test
    fun `the choices of a clean-up are kept, and by default nothing is deleted`() {
        val first = Settings.read("{}")
        assertEquals(CleanupLook.Marks, first.cleanup)
        assertFalse(first.deleteAtOnce)
        assertEquals(200, first.cacheMb)
        val chosen = UserChoices(cleanup = CleanupLook.Halves, deleteAtOnce = true, cacheMb = 500)
        assertEquals(chosen, Settings.read(Settings.write(chosen)))
        assertEquals("a size that is not offered", 200, Settings.read("""{"cacheMb":7}""").cacheMb)
        assertEquals("""["/Media/a.jpg"]""", org.json.JSONObject(Settings.forCore(chosen, setOf("/Media/a.jpg"))).getJSONArray("hidden").toString().replace("\\/", "/"))
    }
}
