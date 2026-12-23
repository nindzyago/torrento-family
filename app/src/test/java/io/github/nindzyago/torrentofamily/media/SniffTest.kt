package io.github.nindzyago.torrentofamily.media

import io.github.nindzyago.torrentofamily.data.take
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SniffTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun text(s: String) = s.toByteArray(Charsets.ISO_8859_1)
    private fun le(n: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
    private fun be(n: Int): ByteArray = ByteBuffer.allocate(4).putInt(n).array()

    private fun chunk(name: String, body: ByteArray) = text(name) + le(body.size) + body + ByteArray(body.size and 1)

    private fun avi(kind: String, codec: String, data: ByteArray = ByteArray(0), sound: Int = 0, sample: Int = 1): ByteArray {
        val strh = chunk("strh", text(kind) + text(codec) + ByteArray(48))
        val strf = chunk("strf", le(40) + le(640) + le(480) + bytes(1, 0, 24, 0) + text(codec) + ByteArray(20))
        val auds = chunk("strh", text("auds") + ByteArray(40) + le(sample) + ByteArray(8))
        val voice = chunk("LIST", text("strl") + auds + chunk("strf", bytes(sound and 0xFF, sound shr 8) + ByteArray(16)))
        val hdrl = chunk("LIST", text("hdrl") + chunk("avih", ByteArray(56)) + voice + chunk("LIST", text("strl") + strh + strf))
        val movi = chunk("LIST", text("movi") + data)
        return text("RIFF") + le(4 + hdrl.size + movi.size) + text("AVI ") + hdrl + movi
    }

    private fun box(name: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        return be(8 + body.size) + text(name) + body
    }

    /** An index with a sound track first, as phones write it, and a picture track turned by the matrix [a] [b] [c] [d]. */
    private fun mp4(codec: String, a: Int, b: Int, c: Int, d: Int): ByteArray {
        fun track(kind: String, codec: String) = box(
            "trak",
            box("tkhd", ByteArray(40), be(a shl 16), be(b shl 16), be(0), be(c shl 16), be(d shl 16), be(0), be(0), be(0), be(1 shl 30), be(1920 shl 16), be(1080 shl 16)),
            box(
                "mdia",
                box("hdlr", ByteArray(8), text(kind), ByteArray(12)),
                box("minf", box("stbl", box("stsd", ByteArray(4), be(1), be(86), text(codec), ByteArray(78)))),
            ),
        )
        val mvhd = box("mvhd", ByteArray(12), be(1000), be(12_500), ByteArray(80))
        // the pictures before the index, with the long form of the size
        val mdat = be(1) + text("mdat") + be(0) + be(16 + 5000) + ByteArray(5000)
        return box("ftyp", text("qt  "), be(0)) + mdat + box("moov", mvhd, track("soun", "mp4a"), track("vide", codec))
    }

    @Test
    fun `recognises containers`() {
        fun container(b: ByteArray) = Sniff.head(b).container
        assertEquals(Container.Mkv, container(bytes(0x1A, 0x45, 0xDF, 0xA3)))
        assertEquals(Container.Asf, container(bytes(0x30, 0x26, 0xB2, 0x75, 0x8E)))
        assertEquals(Container.Flv, container(text("FLV") + bytes(1, 5)))
        assertEquals(Container.Dv, container(bytes(0x1F, 0x07, 0x00, 0x3F)))
        assertEquals(Container.Unknown, container(ByteArray(0)))
        assertEquals(Container.Unknown, container(ByteArray(4096)))
    }

    @Test
    fun `tells MPEG-1 from MPEG-2`() {
        val old = Sniff.head(bytes(0, 0, 1, 0xBA, 0x21, 0, 1))
        val dvd = Sniff.head(bytes(0, 0, 1, 0xBA, 0x44, 0, 4))
        assertTrue(old.mpeg1 && old.onlyBoxPlayer)
        assertFalse(dvd.mpeg1 || dvd.onlyBoxPlayer)
        assertTrue(dvd.needsBoxPlayer)
    }

    @Test
    fun `finds the packets of a camcorder`() {
        val plain = ByteArray(4096).also { for (i in it.indices step 188) it[i] = 0x47 }
        val camera = ByteArray(4096).also { for (i in 4 until it.size step 192) it[i] = 0x47 }
        assertEquals(VideoType(Container.Ts), Sniff.head(plain))
        assertEquals(VideoType(Container.Ts, bdav = true), Sniff.head(camera))
    }

    @Test
    fun `reads the codec of an AVI`() {
        val xvid = Sniff.type(Memory(avi("vids", "XVID")))
        assertEquals("XVID", xvid.codec)
        assertEquals(640 to 480, xvid.width to xvid.height)
        assertFalse(xvid.needsBoxPlayer)
        assertFalse(Sniff.head(avi("vids", "MJPG")).needsBoxPlayer)
        assertTrue("MP2 inside: Media3 would play it silently", Sniff.head(avi("vids", "XVID", sound = 0x50)).needsBoxPlayer)
        assertTrue(Sniff.head(avi("vids", "DIV3")).unsupported)
        assertTrue("a tape", Sniff.head(avi("vids", "dvsd")).unsupported)
        assertTrue("a tape with sound inside", Sniff.head(avi("iavs", "\u0000\u0000\u0000\u0000")).unsupported)
    }

    @Test
    fun `takes the first picture out of an old camera clip`() {
        val jpeg = bytes(0xFF, 0xD8) + ByteArray(200) { it.toByte() }
        val file = avi("vids", "MJPG", chunk("01wb", ByteArray(30)) + chunk("00dc", jpeg))
        val range = Sniff.firstJpeg(file)!!
        assertArrayEquals(jpeg, file.copyOfRange(range.first, range.last + 1))
        assertNull("cut off", Sniff.firstJpeg(file.copyOf(file.size - 50)))
        assertNull(Sniff.firstJpeg(ByteArray(3)))
    }

    @Test
    fun `follows an MP4 to its index`() {
        val lying = Sniff.type(Memory(mp4("hvc1", 1, 0, 0, 1), step = 7))
        assertEquals(VideoType(Container.Mp4, "hvc1", durationMs = 12_500, width = 1920, height = 1080), lying)
        assertFalse(lying.needsBoxPlayer || lying.unsupported)
        assertEquals(90, Sniff.type(Memory(mp4("avc1", 0, 1, -1, 0))).rotation)
        assertEquals(180, Sniff.type(Memory(mp4("avc1", -1, 0, 0, -1))).rotation)
        assertEquals(270, Sniff.type(Memory(mp4("avc1", 0, -1, 1, 0))).rotation)
        assertTrue(Sniff.type(Memory(mp4("apcn", 1, 0, 0, 1))).unsupported)
        assertTrue(Sniff.type(Memory(mp4("mjpa", 1, 0, 0, 1))).needsBoxPlayer)
    }

    private fun patched(file: ByteArray): ByteArray {
        val patches = Sniff.type(Memory(file)).disguise!!.patches
        // in small reads, so that the borders are tried too
        val bytes = PatchedBytes(Memory(file, step = 7), patches)
        return bytes.take(0, file.size)
    }

    @Test
    fun `mu-law of an old camera is read as plain sound`() {
        val file = avi("vids", "MJPG", sound = 7)
        val type = Sniff.type(Memory(file))
        assertEquals("audio/raw" to "audio/g711-mlaw", type.disguise!!.read to type.disguise!!.real)
        assertArrayEquals(avi("vids", "MJPG", sound = 1), patched(file))
        assertNull(Sniff.type(Memory(avi("vids", "MJPG", sound = 1))).disguise)
        assertNull(Sniff.type(Memory(avi("vids", "XVID", sound = 0x55, sample = 0))).disguise)
    }

    @Test
    fun `sound without the size of a sample gets one`() {
        assertArrayEquals(avi("vids", "MJPG", sound = 1), patched(avi("vids", "MJPG", sound = 1, sample = 0)))
        assertArrayEquals(avi("vids", "MJPG", sound = 1), patched(avi("vids", "MJPG", sound = 7, sample = 0)))
    }

    @Test
    fun `Motion JPEG in a MOV is read as H263`() {
        val file = mp4("jpeg", 1, 0, 0, 1)
        val type = Sniff.type(Memory(file))
        assertFalse(type.needsBoxPlayer)
        assertEquals("video/3gpp" to "video/mjpeg", type.disguise!!.read to type.disguise!!.real)
        assertArrayEquals(mp4("H263", 1, 0, 0, 1), patched(file))
        assertEquals(3, Sniff.anyJpeg(bytes(0, 1, 2, 0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals(-1, Sniff.anyJpeg(ByteArray(2)))
    }

    @Test
    fun `a damaged MP4 is still an MP4`() {
        val good = mp4("avc1", 1, 0, 0, 1)
        for (size in listOf(8, 24, 40, 5100, good.size - 300)) {
            assertEquals(Container.Mp4, Sniff.type(Memory(good.copyOf(size))).container)
        }
    }
}
