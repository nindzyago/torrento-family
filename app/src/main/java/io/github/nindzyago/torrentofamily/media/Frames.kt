package io.github.nindzyago.torrentofamily.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import io.github.nindzyago.torrentofamily.core.FamilyCore
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.take
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The video decoder of the box is one for all: two at work with pictures of different size have crashed Amlogic
 * firmware. While a video is open ([watching]) no still pictures are taken from others.
 */
internal object Decoder {
    private val owner = MutableStateFlow<Any?>(null)

    val watching: Boolean get() = owner.value != null

    /** Waits until no video is being watched. */
    suspend fun free() {
        owner.first { it == null }
    }

    /** [who] opens a video; takes the place of whoever had it before. */
    fun claim(who: Any) {
        owner.value = who
    }

    /** [who] is done and its decoder is gone; nothing happens when somebody else has taken over. */
    fun release(who: Any) {
        owner.compareAndSet(who, null)
    }

    /** The previous video on its way out, whichever screen it belonged to. Main thread. */
    var closing: Job? = null

    /** Held while a still picture is being taken. */
    val still = Mutex()
}

/** The NAS was away for a moment; the file is not to blame. */
internal val PASSING = setOf("offline", "timeout", "cancelled", "auth")

/** A still picture out of a video. */
internal sealed interface Frame {
    class Found(val bitmap: Bitmap) : Frame
    /** this video will never give one */
    data object None : Frame
    /** nothing came out, perhaps for lack of memory or of a decoder: not again until the next start */
    data object Failed : Frame
    /** interrupted by a video, the clock or the network: worth another try later */
    data object NotNow : Frame
}

/**
 * Takes still pictures from videos. Several may be asked for at once: their bytes are fetched side by side, while the
 * decoder works on one at a time.
 */
internal class Frames(private val library: Library) {

    /** The picture fits into [width] x [height]. [Frame.NotNow] at once while a video is being watched: wait for [Decoder.free] before. */
    suspend fun take(item: MediaItem, width: Int, height: Int): Frame {
        if (Decoder.watching) return Frame.NotNow
        // the next in the queue may be from a source that is there
        if (!library.isOnline(item.path)) return Frame.NotNow
        quick(item, width, height)?.let { return it }
        return slow(item, width, height)
    }

    /** One picture is read and nothing else, see [KeyFrame]. Null when that is not possible with this video or this box. */
    private suspend fun quick(item: MediaItem, width: Int, height: Int): Frame? {
        if (item.parts.isNotEmpty()) return null
        for (path in listOfNotNull(item.proxy, item.path).filter(KeyFrame::possible)) {
            val packed = try {
                withContext(Dispatchers.IO) { library.net(path) { FamilyCore.keyframe(it, path) } }
            } catch (e: NasException) {
                if (e.code in PASSING) return Frame.NotNow
                // a light copy that is gone: the original may still be there
                null
            } catch (e: OutOfMemoryError) {
                return Frame.NotNow
            }
            val key = packed?.let(KeyFrame::of) ?: continue
            val bitmap = Decoder.still.withLock {
                if (Decoder.watching) return Frame.NotNow
                withContext(Dispatchers.IO) {
                    try {
                        StillDecoder.decode(key, width, height) { Decoder.watching }
                    } catch (e: Exception) {
                        // a chip that refuses this one, or is taken by somebody else
                        null
                    } catch (e: OutOfMemoryError) {
                        null
                    }
                }
            }
            if (bitmap != null) return Frame.Found(bitmap)
            if (Decoder.watching) return Frame.NotNow
        }
        return null
    }

    /** With the system's own means, which know more kinds of files. */
    private suspend fun slow(item: MediaItem, width: Int, height: Int): Frame {
        return Decoder.still.withLock {
            // somebody may be waiting for this lock to play a video
            if (Decoder.watching) return Frame.NotNow
            withContext(Dispatchers.IO) {
                var doubt = false
                // the light copy opens faster than a 4K original
                for (paths in listOfNotNull(item.proxy?.let(::listOf), item.parts.take(1).ifEmpty { listOf(item.path) })) {
                    when (val result = one(paths, width, height, light = paths[0] == item.proxy)) {
                        is Frame.Found, Frame.NotNow -> return@withContext result
                        Frame.Failed -> doubt = true
                        Frame.None -> Unit
                    }
                }
                if (doubt) Frame.Failed else Frame.None
            }
        }
    }

    private fun one(paths: List<String>, width: Int, height: Int, light: Boolean): Frame {
        val until = System.nanoTime() + LIMIT_NS
        // asked for the last time only at the end, when the video that was in the way may be closed again
        val refused = AtomicBoolean()
        val giveUp = { (Decoder.watching || System.nanoTime() > until).also { if (it) refused.set(true) } }
        val files = NasFiles(library)
        try {
            val file = files.bytes(paths, bdav = false)
            val type = Sniff.type(file)
            if (type.unsupported) return Frame.None
            if (giveUp()) return Frame.NotNow
            if (type.container == Container.Avi && type.codec.equals("MJPG", ignoreCase = true)) {
                val head = file.take(0, MJPEG_HEAD)
                Sniff.firstJpeg(head)?.let { range ->
                    val jpeg = head.copyOfRange(range.first, range.last + 1)
                    Pictures.decode(jpeg, 0, 1, hardware = false) { w, h -> Fit.inside(w, h, width, height) }?.let { return Frame.Found(it) }
                }
            }
            if (type.container == Container.Mp4 && type.codec == "jpeg") {
                val head = file.take(0, MJPEG_HEAD)
                val at = Sniff.anyJpeg(head)
                if (at >= 0) {
                    val jpeg = head.copyOfRange(at, head.size)
                    Pictures.decode(jpeg, 0, 1, hardware = false) { w, h -> Fit.inside(w, h, width, height) }?.let { return Frame.Found(it) }
                }
            }
            // the box does not take a still picture out of a camcorder file as it is
            val bitmap = retrieve(NasMediaDataSource(files.bytes(paths, type.bdav), giveUp), width, height)
            return when {
                bitmap != null -> Frame.Found(bitmap)
                giveUp() || refused.get() || files.trouble != null -> Frame.NotNow
                else -> Frame.Failed
            }
        } catch (e: Throwable) {
            // also OutOfMemoryError: a tile without a picture is no reason to close the app
            return when {
                // the light copy was deleted, the original may still be there
                light && files.missing -> Frame.None
                e is OutOfMemoryError || giveUp() || refused.get() || files.trouble != null -> Frame.NotNow
                else -> Frame.Failed
            }
        } finally {
            files.close()
        }
    }

    private fun retrieve(source: NasMediaDataSource, width: Int, height: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source)
            // the very first picture is often black or shows the ground
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val at = (duration / 10).coerceAtMost(3_000L) * 1000
            // a short clip may have its only whole picture at the very start, and the box looks for one only after the place
            return retriever.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height)
                ?: if (at > 0) retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height) else null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private companion object {
        const val LIMIT_NS = 8_000_000_000L
        const val MJPEG_HEAD = 512 * 1024
    }
}
