package io.github.nindzyago.torrentofamily.media

import io.github.nindzyago.torrentofamily.data.Bytes
import io.github.nindzyago.torrentofamily.data.take
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** A file in memory that gives out at most [step] bytes at a time, as a network may. */
internal class Memory(private val data: ByteArray, private val step: Int = Int.MAX_VALUE) : Bytes {
    var reads = 0
    override val size get() = data.size.toLong()
    override fun read(offset: Long, buffer: ByteArray, start: Int, length: Int): Int {
        reads++
        if (offset >= size) return -1
        val n = minOf(length, step, data.size - offset.toInt())
        data.copyInto(buffer, start, offset.toInt(), offset.toInt() + n)
        return n
    }
    override fun close() = Unit
}

class SourcesTest {
    private val random = Random(5)

    /** The same packets with and without the 4 extra bytes. */
    private fun packets(count: Int): Pair<ByteArray, ByteArray> {
        val plain = ByteArray(count * 188)
        val raw = ByteArray(count * 192)
        repeat(count) { i ->
            val packet = random.nextBytes(188).also { it[0] = 0x47 }
            packet.copyInto(plain, i * 188)
            random.nextBytes(4).copyInto(raw, i * 192)
            packet.copyInto(raw, i * 192 + 4)
        }
        return plain to raw
    }

    @Test
    fun `a camcorder file reads as a plain stream from any place`() {
        val (plain, raw) = packets(1000)
        // a cut-off packet at the end is not counted
        val bytes = BdavBytes(Memory(raw + ByteArray(100), step = 10_007))
        assertEquals(plain.size.toLong(), bytes.size)
        assertArrayEquals(plain, bytes.take(0, plain.size))
        repeat(200) {
            val at = random.nextInt(plain.size)
            val n = random.nextInt(1, 70_000)
            assertArrayEquals(plain.copyOfRange(at, minOf(at + n, plain.size)), bytes.take(at.toLong(), n))
        }
        assertEquals(-1, bytes.read(bytes.size, ByteArray(1), 0, 1))
    }

    @Test
    fun `reading on does not ask for every packet`() {
        val (_, raw) = packets(3400)
        val memory = Memory(raw)
        BdavBytes(memory).take(0, 3400 * 188)
        assertEquals(10, memory.reads)
    }

    @Test
    fun `the parts of a DVD are one file`() {
        val whole = random.nextBytes(1000)
        val joined = JoinedBytes(listOf(0 to 300, 300 to 300, 300 to 301, 301 to 1000).map { (a, b) -> Memory(whole.copyOfRange(a, b)) })
        assertEquals(1000L, joined.size)
        assertArrayEquals(whole, joined.take(0, 5000))
        for (at in listOf(0, 299, 300, 301, 999)) assertArrayEquals(whole.copyOfRange(at, minOf(at + 5, 1000)), joined.take(at.toLong(), 5))
        assertEquals(-1, joined.read(1000, ByteArray(1), 0, 1))
    }
}
