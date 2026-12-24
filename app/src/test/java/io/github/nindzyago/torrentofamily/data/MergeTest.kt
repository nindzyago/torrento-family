package io.github.nindzyago.torrentofamily.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MergeTest {
    private fun film(path: String, year: Int, month: Int, photos: Int = 1) = Node(path, path.substringAfterLast('/'), year = year, month = month, photos = photos, videos = 0)
    private fun source(name: String, connection: Connection) = Source(name, "smb", "host", "user", connection, null)

    private val nas = LibraryState(
        films = listOf(film("/Media/Trips/New", 2025, 6), film("/Media/Trips/Old", 2023, 1)), sections = listOf(film("/Media/Trips", 0, 0, photos = 7)),
        connection = Connection.Offline("timeout"), scan = 1 to 5, known = true, signedIn = true, edition = 2,
    )
    private val stick = LibraryState(films = listOf(film("/Stick", 2024, 3, photos = 4)), connection = Connection.Online, signedIn = true, edition = 1)
    private val sources = listOf(source("Media", nas.connection), source("Stick", stick.connection))

    @Test
    fun `one source is shown as it is`() = assertEquals(nas.copy(sources = sources.take(1)), Library.merged(sources.take(1), listOf(nas)))

    @Test
    fun `films of all sources go by their dates`() {
        val all = Library.merged(sources, listOf(nas, stick))
        assertEquals(listOf("New", "Stick", "Old"), all.films.map { it.title })
        assertEquals(1 to 5, all.scan)
        assertEquals(3, all.edition)
        assertEquals("one answers: there is something to see", Connection.Online, all.connection)
        assertEquals(nas.connection, all.connection("/Media/Trips/New"))
        assertEquals(Connection.Online, all.connection("/Stick/a.jpg"))
        assertNull(all.source(""))
        assertEquals("Media", Library.merged(sources.take(1), listOf(nas)).source("")?.name)
    }

    @Test
    fun `sources are folders of the archive`() {
        val folders = Library.sourcesPage(Library.merged(sources, listOf(nas, stick))).folders
        assertEquals(listOf("/Media", "/Stick"), folders.map { it.path })
        assertEquals(listOf(7, 4), folders.map { it.photos })
        // nothing but pictures on the stick: they are shown at once
        assertEquals(listOf(true, false), folders.map { it.hasFolders })
    }

    @Test
    fun `found things take turns`() = assertEquals(listOf(1, 10, 2, 3), Library.inTurn(listOf(listOf(1, 2, 3), listOf(10))))
}
