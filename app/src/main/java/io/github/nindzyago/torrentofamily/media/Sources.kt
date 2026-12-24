package io.github.nindzyago.torrentofamily.media

import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Bytes
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.NasFile

/**
 * Camcorders put 4 bytes of time before every 188-byte packet of a transport stream (AVCHD, .MTS and .M2TS). Media3
 * knows only the plain stream, so the extra bytes are left out here and every position is counted without them.
 */
internal class BdavBytes(private val inner: Bytes) : Bytes {
    override val size: Long = inner.size / RAW * PACKET

    /** Read in blocks: asking the core for every packet would cost a call per 188 bytes. */
    private val block = ByteArray(BLOCK * RAW)
    /** the packet at the start of [block], and how many whole ones it holds */
    private var first = -1L
    private var count = 0

    @Synchronized
    override fun read(offset: Long, buffer: ByteArray, start: Int, length: Int): Int {
        if (length == 0) return 0
        if (offset >= size) return -1
        var done = 0
        while (done < length && offset + done < size) {
            val at = offset + done
            val packet = at / PACKET
            if (packet !in first until first + count) {
                // what is here already goes out first; the next call reads on
                if (done > 0) break
                fill(packet)
                if (count == 0) return -1
            }
            val skip = (at % PACKET).toInt()
            val from = (packet - first).toInt() * RAW + EXTRA + skip
            val n = minOf(PACKET - skip, length - done)
            block.copyInto(buffer, start + done, from, from + n)
            done += n
        }
        return done
    }

    private fun fill(packet: Long) {
        count = 0
        first = packet
        var have = 0
        while (have < block.size) {
            val n = inner.read(packet * RAW + have, block, have, block.size - have)
            if (n <= 0) break
            have += n
        }
        count = have / RAW
    }

    override fun close() = inner.close()

    private companion object {
        const val PACKET = 188
        const val EXTRA = 4
        const val RAW = PACKET + EXTRA
        const val BLOCK = 340
    }
}

/** A file with some bytes of its header changed, see [Disguise]. */
internal class PatchedBytes(private val inner: Bytes, private val patches: Map<Long, Byte>) : Bytes {
    override val size get() = inner.size

    override fun read(offset: Long, buffer: ByteArray, start: Int, length: Int): Int {
        val n = inner.read(offset, buffer, start, length)
        for ((at, byte) in patches) if (at >= offset && at < offset + n) buffer[start + (at - offset).toInt()] = byte
        return n
    }

    override fun close() = inner.close()
}

/** The VTS_01_1.VOB, VTS_01_2.VOB… of a DVD are one stream cut into pieces of 1 GB. */
internal class JoinedBytes(private val parts: List<Bytes>) : Bytes {
    /** where every part starts */
    private val starts = LongArray(parts.size)
    override val size: Long

    init {
        var sum = 0L
        parts.forEachIndexed { i, part ->
            starts[i] = sum
            sum += part.size
        }
        size = sum
    }

    override fun read(offset: Long, buffer: ByteArray, start: Int, length: Int): Int {
        if (length == 0) return 0
        if (offset >= size) return -1
        val i = starts.indices.last { starts[it] <= offset && parts[it].size > 0 }
        val inside = offset - starts[i]
        return parts[i].read(inside, buffer, start, minOf(length.toLong(), parts[i].size - inside).toInt())
    }

    override fun close() = parts.forEach { it.close() }
}

/**
 * The files of one video, open from the first look at them until the player is done. Players jump around in a file and
 * open it anew for every jump; over the network that would cost a round trip and the core's read-ahead each time.
 */
internal class NasFiles(private val library: Library) : AutoCloseable {
    private val open = HashMap<String, Bytes>()
    private var closed = false

    /** The last trouble with the NAS: players hide the real reason behind their own errors. */
    @Volatile var trouble: NasException? = null
        private set

    /** The file is not there or not for us; the connection itself is fine. */
    val missing: Boolean get() = trouble?.code == "notfound" || trouble?.code == "denied"

    fun forgive() {
        trouble = null
    }

    /** Blocks. The file the way Media3 can read it. */
    fun readable(paths: List<String>, type: VideoType): Bytes =
        bytes(paths, type.bdav).let { if (type.disguise == null) it else PatchedBytes(it, type.disguise.patches) }

    /** Blocks. [bdav]: without the extra bytes of a camcorder. */
    @Synchronized
    fun bytes(paths: List<String>, bdav: Boolean): Bytes {
        if (closed) throw NasException("cancelled", "already closed")
        val key = (if (bdav) "b|" else "p|") + paths.joinToString("|")
        return open.getOrPut(key) {
            val plain = if (paths.size == 1) file(paths[0]) else JoinedBytes(paths.map(::file))
            if (bdav) BdavBytes(plain) else plain
        }
    }

    private fun file(path: String): Bytes = open.getOrPut("f|$path") {
        try {
            Watched(library.openFile(path), path)
        } catch (e: NasException) {
            trouble = e
            throw e
        }
    }

    /** Closes everything. Not on the main thread: a file may just be opening, and that waits for the network. */
    override fun close() {
        aborted = true
        synchronized(this) {
            closed = true
            open.values.forEach { it.close() }
            open.clear()
        }
    }

    @Volatile private var aborted = false

    /** Stops readers inside the system's own players at their next read; they cannot be interrupted otherwise. */
    fun abort() {
        aborted = true
    }

    private inner class Watched(private val file: NasFile, private val path: String) : Bytes {
        override val size get() = file.size

        override fun read(offset: Long, buffer: ByteArray, start: Int, length: Int): Int {
            if (aborted) throw NasException("cancelled", "closed")
            try {
                return file.read(offset, buffer, start, length).also { trouble = null }
            } catch (e: NasException) {
                if (!aborted && e.code != "cancelled") {
                    trouble = e
                    library.failed(path, e)
                }
                throw e
            }
        }

        override fun close() = file.close()
    }
}
