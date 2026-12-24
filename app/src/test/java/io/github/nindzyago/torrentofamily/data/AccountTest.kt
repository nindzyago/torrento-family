package io.github.nindzyago.torrentofamily.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTest {
    private val nas = Nas("smb", "nas.local", "Media", "user", "secret-1")

    @Test
    fun `takes addresses the way people type them`() {
        assertEquals("nas.local" to 445, Nas.splitHost(" nas.local "))
        assertEquals("nas.local" to 4450, Nas.splitHost("nas.local:4450"))
        assertEquals("nas.local" to 445, Nas.splitHost("smb://nas.local/Media"))
        assertEquals("nas" to 445, Nas.splitHost("\\\\nas\\Media"))
        assertEquals("nas" to 445, Nas.splitHost("nas:"))
        assertEquals("fe80::1" to 445, Nas.splitHost("fe80::1"))
    }

    @Test
    fun `configures the core`() {
        val smb = JSONObject(nas.copy(host = "nas:4450", share = "/Media/").config("/c"))
        assertEquals("nas", smb.getString("host"))
        assertEquals(4450, smb.getInt("port"))
        assertEquals("Media", smb.getString("share"))
        assertFalse("small pictures are kept in one place for all", smb.getBoolean("pictures"))
        assertFalse(smb.has("as"))
        val dir = JSONObject(Nas("dir", "/sdcard/demo", "Media", "", "").config("/c"))
        assertEquals("/sdcard/demo", dir.getString("dir"))
        assertFalse(dir.has("password"))
    }

    @Test
    fun `the password stays out of logs`() = assertFalse("secret" in nas.toString())

    @Test
    fun `every login has its own cache`() {
        assertEquals(Library.id(nas), Library.id(nas.copy(host = "NAS.local", password = "other")))
        assertNotEquals(Library.id(nas), Library.id(nas.copy(user = "guest")))
    }

    @Test
    fun `sources get names of their own`() {
        // the only one is shown as it is, as it always was
        assertEquals(nas, nas.named(emptyList()))
        val second = nas.copy(host = "other").named(listOf(nas))
        assertEquals("Media 2", second.name)
        assertEquals("Media 2", JSONObject(second.config("/c")).getString("as"))
        assertEquals("Media 3", nas.copy(host = "third", share = "media").named(listOf(nas, second)).name.replaceFirstChar { it.uppercase() })
        val inside = nas.copy(share = "/Public/Photos/").named(emptyList())
        assertEquals("Photos" to "Public/Photos", inside.name to inside.share)
        val stick = Nas("folder", "/storage/1234/Photos", "Photos", "", "").named(listOf(inside))
        assertEquals("Photos 2" to null, stick.share to stick.shown)
        // another address or password of the same share: hearts and history go by the name
        assertEquals("Media 2", second.copy(host = "moved", shown = null).named(listOf(nas), second).name)
    }

    @Test
    fun `a computer stays itself at another address`() {
        val mac = nas.copy(host = "192.168.1.5", server = "Mac mini")
        val moved = mac.copy(host = "192.168.1.9")
        assertEquals(Library.id(mac), Library.id(moved))
        assertTrue(mac.overlaps(moved))
        assertFalse(mac.overlaps(moved.copy(server = "Mac Pro")))
        assertEquals("Mac mini", JSONObject(moved.config("/c")).getString("server"))
        assertEquals(listOf(Accounts.Saved(moved.copy(password = ""), "s")), Accounts.decode(Accounts.encode(listOf(Accounts.Saved(moved.copy(password = ""), "s")))))
        val look = JSONObject(mac.look())
        assertEquals("", look.getString("share"))
        assertFalse(look.has("cache"))
        // "Lake 23/25" of a Mac
        assertEquals("Lake 23-25", nas.copy(share = "Media/Lake 23\uF02225").named(emptyList()).name)
    }

    @Test
    fun `no file comes from two sources`() {
        assertTrue(nas.overlaps(nas.copy(host = "smb://NAS.local/", user = "guest")))
        assertTrue(nas.overlaps(nas.copy(share = "Media/Trips")))
        assertFalse(nas.overlaps(nas.copy(share = "Media 2")))
        assertFalse(nas.overlaps(nas.copy(host = "nas.local:4450")))
        val stick = Nas("folder", "/storage/1234", "Stick", "", "")
        assertTrue(stick.copy(host = "/storage/1234/DCIM").overlaps(stick))
        assertFalse(stick.overlaps(nas))
    }

    @Test
    fun `keeps a list of sources`() {
        val all = listOf(Accounts.Saved(nas.copy(password = ""), "abc"), Accounts.Saved(Nas("folder", "/storage/1", "Stick", "", "", "Stick 2"), "d"))
        assertEquals(all, Accounts.decode(Accounts.encode(all)))
        assertEquals(emptyList<Accounts.Saved>(), Accounts.decode("{"))
    }

    @Test
    fun `a part of a Final Cut library is not a source`() {
        assertTrue(nas.copy(share = "Media/Trip.fcpbundle/2024-03-15").insideLibrary)
        assertTrue(Nas("folder", "/storage/1234/Trip.FCPBUNDLE", "Trip", "", "").insideLibrary)
        assertTrue(nas.copy(share = "Pictures/Photos Library.photoslibrary/originals").insideLibrary)
        assertFalse(nas.insideLibrary)
    }

    @Test
    fun `a folder of a share from the first versions keeps its paths`() {
        val old = nas.copy(share = "Media/Trips")
        assertEquals("Media/Trips", old.name)
        val new = nas.copy(host = "other").named(listOf(old))
        assertEquals("Media 2", new.name)
        val state = LibraryState(sources = listOf(old, new).map { Source(it.name, it.kind, it.host, it.user, Connection.Online, null) })
        assertEquals("Media/Trips", state.source("/Media/Trips/Lake/a.jpg")?.name)
        assertEquals("Media 2", state.source("/Media 2/a.jpg")?.name)
    }
}
