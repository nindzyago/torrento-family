package io.github.nindzyago.torrentofamily.media

import android.media.MediaDataSource
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Bytes
import java.io.IOException

/**
 * Feeds the system's own player and MediaMetadataRetriever from the NAS. They cannot be interrupted, so [giveUp] is
 * asked before every read. Does not own [file].
 */
internal class NasMediaDataSource(private val file: Bytes, private val giveUp: () -> Boolean = { false }) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        var again = true
        while (true) {
            if (giveUp()) throw IOException("given up")
            try {
                return file.read(position, buffer, offset, size)
            } catch (e: NasException) {
                // the system never asks again after one exception: a short stall must not end the video
                if (!again || (e.code != "offline" && e.code != "timeout")) throw e
                again = false
            }
        }
    }

    override fun getSize(): Long = file.size

    override fun close() = Unit
}
