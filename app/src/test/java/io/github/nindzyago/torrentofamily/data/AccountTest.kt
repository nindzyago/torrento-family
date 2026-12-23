package io.github.nindzyago.torrentofamily.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        val smb = JSONObject(nas.copy(host = "nas:4450", share = "/Media/").config("/c", 200))
        assertEquals("nas", smb.getString("host"))
        assertEquals(4450, smb.getInt("port"))
        assertEquals("Media", smb.getString("share"))
        assertEquals(200, smb.getInt("cacheMb"))
        val dir = JSONObject(Nas("dir", "/sdcard/demo", "Media", "", "").config("/c", 200))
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
}
