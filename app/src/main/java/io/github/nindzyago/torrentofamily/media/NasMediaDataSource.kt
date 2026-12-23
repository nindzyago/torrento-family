package io.github.nindzyago.torrentofamily.media

import android.media.MediaDataSource
import io.github.nindzyago.torrentofamily.data.Bytes
import java.io.IOException

/**
 * Feeds the system's own player and MediaMetadataRetriever from the NAS. They cannot be interrupted, so [giveUp] is
 * asked before every read. Does not own [file].
 */
internal class NasMediaDataSource(private val file: Bytes, private val giveUp: () -> Boolean = { false }) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (giveUp()) throw IOException("given up")
        return file.read(position, buffer, offset, size)
    }

    override fun getSize(): Long = file.size

    override fun close() = Unit
}
