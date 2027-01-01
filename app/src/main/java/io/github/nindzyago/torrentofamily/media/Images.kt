package io.github.nindzyago.torrentofamily.media

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import io.github.nindzyago.torrentofamily.core.FamilyCore
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Turns
import io.github.nindzyago.torrentofamily.ui.LocalServices
import io.github.nindzyago.torrentofamily.ui.PictureSign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pictures of the archive in two sizes: tiles of the grid and whole screens.
 *
 * A tile goes through three doors, each with its own queue, so that a slow one never holds up a quick one: the cache on
 * the box, the small picture stored inside the photo (64 KB instead of 5 MB), and a still picture out of a video.
 * No more than two pictures are decoded at a time: the box has four slow cores and little memory.
 *
 * Photos come out turned as the user wants them, see [Turns]. The tiles kept on the box are not turned, so that turning one
 * does not need the NAS.
 */
class Images(context: Context, private val library: Library, private val scope: CoroutineScope) {
    private val tiles = object : LruCache<String, Bitmap>(TILE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    val turns = Turns(context)
    /** The one on the screen and its neighbours; 8 MB each. */
    private val screens = LruCache<String, Bitmap>(SCREENS)
    /** Files without a picture in them: not asked again until the next start. */
    private val hopeless: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val decoding = Semaphore(2)
    /** A file of 40 MB lies in memory as a whole: one such at a time. */
    private val heavy = Mutex()
    private val frames = Frames(library)

    private val shelf = WorkQueue(scope, workers = 1, work = ::fromBox)
    private val photos = WorkQueue(scope, workers = 2, work = ::fromPhoto)
    private val videos = WorkQueue(scope, workers = LANES, work = ::fromVideo)
    private val large = WorkQueue(scope, workers = 2, work = ::whole)
    private var ahead: Job? = null

    init {
        context.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // 15 = running critically low; everything above means that nobody looks at us
                if (level >= 15) forgetMemory()
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = forgetMemory()
        })
    }

    private fun forgetMemory() {
        tiles.evictAll()
        screens.evictAll()
    }

    /** The tile when it is in memory; for the first frame of a tile that comes back to the screen. */
    fun ready(item: MediaItem): Bitmap? = tiles.get(turnedKey(tileKey(item), turns.of(item)))

    /**
     * About 320x213 pixels, never cut (portraits are taller), turned upright. Waits for the NAS when it is away.
     * Null when there is no picture to be had.
     */
    suspend fun tile(item: MediaItem): Bitmap? {
        val turn = turns.of(item)
        if (turn == 0) return flat(item)
        val key = turnedKey(tileKey(item), turn)
        tiles.get(key)?.let { return it }
        val flat = flat(item) ?: return null
        return spin(flat, turn)?.also { tiles.put(key, it) } ?: flat
    }

    /** [bitmap] turned by [quarters], for the moment until the real one is there; null when there is no memory for it. */
    suspend fun spin(bitmap: Bitmap, quarters: Int): Bitmap? = decode { Pictures.spin(bitmap, quarters) }

    /** The tile as the camera made it. */
    private suspend fun flat(item: MediaItem): Bitmap? {
        tiles.get(tileKey(item))?.let { return it }
        waiting(1, 0)
        try {
            return tile(item, ahead = false).also { waiting(0, 1) }
        } catch (e: Throwable) {
            // leafed past: nobody waits for it any more
            waiting(-1, 0)
            throw e
        }
    }

    private val _loading = MutableStateFlow<Loading?>(null)
    /** The pictures somebody waits for; null when all of them are there. What is fetched ahead does not count. */
    val loading: StateFlow<Loading?> = _loading

    private fun waiting(more: Int, done: Int) = _loading.update { was ->
        Loading((was?.done ?: 0) + done, (was?.total ?: 0) + more).takeIf { it.done < it.total }
    }

    /** [ahead]: nobody sees it yet, so it does not wait for the end of a video either. */
    private suspend fun tile(item: MediaItem, ahead: Boolean): Bitmap? {
        val key = tileKey(item)
        tiles.get(key)?.let { return it }
        if (key in hopeless) return null
        when (val found = shelf.get(item, ahead)) {
            is Shelf.Picture -> return found.bitmap
            Shelf.Never -> {
                hopeless += key
                return null
            }
            Shelf.Empty -> Unit
        }
        repeat(ATTEMPTS) {
            // not in the queue: a source that is away would hold up the others there
            if (!library.isOnline(item.path)) {
                if (ahead) return null
                // nothing is on its way now: the bar on the screen must not wait too
                waiting(-1, 0)
                val there = try {
                    library.awaitOnline(item.path)
                } finally {
                    waiting(1, 0)
                }
                if (!there) return null
            }
            try {
                if (item.isVideo) {
                    if (item.poster != null) photos.get(item, ahead)?.let { return it }
                    if (ahead && Decoder.watching) return null
                    Decoder.free()
                    when (val frame = videos.get(Shot(item, large = false), ahead)) {
                        is Frame.Found -> return frame.bitmap
                        Frame.None, Frame.Failed -> {
                            hopeless += key
                            return null
                        }
                        Frame.NotNow -> Unit
                    }
                } else {
                    photos.get(item, ahead)?.let { return it }
                    hopeless += key
                    return null
                }
            } catch (e: NasException) {
                if (e.code !in PASSING) {
                    hopeless += key
                    return null
                }
            }
            // the library needs a moment to notice that the connection is gone; the next attempt waits for it
            delay(500)
        }
        return null
    }

    /**
     * Fits 1920x1080, turned upright, in the memory of the graphics chip (its pixels cannot be read). Null when it
     * cannot be shown or the NAS does not answer: keep the tile then.
     * [keep]: a frame of the main screen, a copy stays on the box. Only then a video gives a large picture too; without
     * it the answer is null at once, because the player is about to need the decoder.
     */
    suspend fun screen(item: MediaItem, keep: Boolean = false): Bitmap? {
        val turn = turns.of(item)
        screens.get(turnedKey(screenKey(item), turn))?.let { return it }
        return try {
            val there = library.isOnline(item.path)
            large.get(Shot(item, large = true, keep = keep, turn = turn))?.let { return it }
            if (item.isVideo && !keep) return null
            // not in the queue: a source that wakes up would hold up the others there
            if (!there && !library.online(item.path)) return null
            if (!item.isVideo) return if (there) null else large.get(Shot(item, large = true, keep = keep, turn = turn))
            Decoder.free()
            (videos.get(Shot(item, large = true, keep = true)) as? Frame.Found)?.bitmap
        } catch (e: NasException) {
            null
        }
    }

    /** Fetches tiles that will be needed soon, in this order; a new call replaces the previous one. */
    fun prefetch(items: List<MediaItem>) {
        val wanted = items.filter { ready(it) == null }.take(AHEAD)
        synchronized(shelf) {
            ahead?.cancel()
            ahead = if (wanted.isEmpty()) null else scope.launch {
                val next = AtomicInteger()
                repeat(LANES) { launch { while (true) tile(wanted.getOrNull(next.getAndIncrement()) ?: break, ahead = true) } }
            }
        }
    }

    /** Empties the cache of the box ("Очистить" in the settings). */
    suspend fun clear() {
        library.clearCache()
        forgetMemory()
        hopeless.clear()
    }

    // ---- tiles ----

    private sealed interface Shelf {
        class Picture(val bitmap: Bitmap) : Shelf
        /** a video that was tried before and has no picture */
        data object Never : Shelf
        data object Empty : Shelf
    }

    private data class Shot(val item: MediaItem, val large: Boolean, val keep: Boolean = false, val turn: Int = 0)

    private suspend fun fromBox(item: MediaItem): Shelf {
        val key = tileKey(item)
        tiles.get(key)?.let { return Shelf.Picture(it) }
        val data = stored(key) ?: return Shelf.Empty
        if (data.size == 1) return Shelf.Never
        val bitmap = decode { Pictures.decode(data, 0, 1, hardware = false) { w, h -> w to h } } ?: return Shelf.Empty
        tiles.put(key, bitmap)
        return Shelf.Picture(bitmap)
    }

    /** The tile of a photo, or the small picture that a camera has put next to a video. */
    private suspend fun fromPhoto(item: MediaItem): Bitmap? {
        val size = { w: Int, h: Int -> Fit.cover(w, h, TILE_W, TILE_H) }
        val small = try {
            library.net(item.path) { if (item.isVideo) FamilyCore.preview(it, item.poster ?: item.path, 0L) else FamilyCore.preview(it, item.path, item.size) }
        } catch (e: NasException) {
            if (e.code in PASSING) throw e
            null
        }
        var bitmap = if (small == null || small.size <= PREVIEW_HEAD) null else decode {
            Pictures.decodePreview(small, PREVIEW_HEAD, small[0].toInt().coerceIn(1, 8), short(small, 2), short(small, 4), size)
        }
        if (bitmap == null && !item.isVideo) bitmap = file(item) { data, orientation -> Pictures.decode(data, 1, orientation, hardware = false, size) }
        if (bitmap != null) store(tileKey(item), bitmap)
        return bitmap
    }

    private suspend fun fromVideo(shot: Shot): Frame {
        val item = shot.item
        val frame = if (shot.large) frames.take(item, 1280, 720) else frames.take(item, VIDEO_TILE, VIDEO_TILE)
        val key = if (shot.large) screenKey(item) else tileKey(item)
        if (frame is Frame.Found) {
            if (!shot.large) store(key, frame.bitmap) else {
                save(key, frame.bitmap)
                val bitmap = Pictures.hardware(frame.bitmap)
                screens.put(key, bitmap)
                return Frame.Found(bitmap)
            }
        } else if (frame == Frame.None) {
            // it took seconds to find out: remember it on the box
            put(key, byteArrayOf(0))
        }
        return frame
    }

    private fun store(key: String, bitmap: Bitmap) {
        tiles.put(key, bitmap)
        save(key, bitmap)
    }

    // ---- whole screens ----

    private suspend fun whole(shot: Shot): Bitmap? {
        val item = shot.item
        val key = turnedKey(screenKey(item), shot.turn)
        screens.get(key)?.let { return it }
        val data = stored(key)
        if (data != null) {
            if (data.size == 1) return null
            decode { Pictures.decode(data, 0, 1, hardware = true) { w, h -> w to h } }?.let {
                screens.put(key, it)
                return it
            }
        }
        if (item.isVideo || !library.isOnline(item.path)) return null
        // the pixels of a hardware picture can neither be turned nor packed into a JPEG: that one is made at the end
        val soft = shot.keep || shot.turn != 0
        val bitmap = file(item) { bytes, orientation ->
            val flat = Pictures.decode(bytes, 1, orientation, hardware = !soft) { w, h ->
                // it has to fit the screen after it is turned
                if (shot.turn % 2 == 0) Fit.inside(w, h, SCREEN_W, SCREEN_H) else Fit.inside(w, h, SCREEN_H, SCREEN_W)
            }
            flat?.let { Pictures.spin(it, shot.turn) }?.also { if (it !== flat) flat.recycle() }
        } ?: return null
        if (shot.keep) save(key, bitmap)
        val shown = if (soft) Pictures.hardware(bitmap) else bitmap
        screens.put(key, shown)
        return shown
    }

    // ---- common ----

    /** Reads the whole file (for a CR2 the JPEG inside it) and decodes it. */
    private suspend fun file(item: MediaItem, make: (ByteArray, Int) -> Bitmap?): Bitmap? {
        suspend fun read(): Bitmap? {
            val data = try {
                library.net(item.path) { FamilyCore.photo(it, item.path, item.size, MAX_FILE) }
            } catch (e: OutOfMemoryError) {
                forgetMemory()
                return null
            }
            return if (data.size < 2) null else decode { make(data, data[0].toInt().coerceIn(0, 8)) }
        }
        return if (item.size > HEAVY) heavy.withLock { read() } else read()
    }

    /** Two at a time. Out of memory means one picture less, not the end of the app. */
    private suspend fun decode(make: () -> Bitmap?): Bitmap? = decoding.withPermit {
        withContext(Dispatchers.Default) {
            try {
                make()
            } catch (e: OutOfMemoryError) {
                forgetMemory()
                null
            } catch (e: RuntimeException) {
                null
            }
        }
    }

    private fun stored(key: String): ByteArray? = library.smallPicture(key)?.takeIf { it.isNotEmpty() }

    /** Keeps a copy on the box; a failure costs only another read from the NAS later. */
    private fun save(key: String, bitmap: Bitmap) {
        runCatching { Pictures.jpeg(bitmap) }.getOrNull()?.let { put(key, it) }
    }

    private fun put(key: String, data: ByteArray) = library.keepSmallPicture(key, data)

    private fun short(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF shl 8) or (b[i + 1].toInt() and 0xFF)

    /** Size and time are part of the name: a file that was replaced gets a new picture. */
    private fun tileKey(item: MediaItem) = "t2|${item.path}|${item.size}|${item.mtime}"
    private fun screenKey(item: MediaItem) = "s1|${item.path}|${item.size}|${item.mtime}"

    private fun turnedKey(key: String, turn: Int) = if (turn == 0) key else "$key|$turn"

    private companion object {
        const val TILE_BYTES = 24 * 1024 * 1024
        const val SCREENS = 3
        const val TILE_W = 320
        const val TILE_H = 213
        /** a video fits into this square: 480x270 lying, 270x480 standing */
        const val VIDEO_TILE = 480
        const val SCREEN_W = 1920
        const val SCREEN_H = 1080
        const val PREVIEW_HEAD = 6
        const val MAX_FILE = 64L * 1024 * 1024
        const val HEAVY = 12L * 1024 * 1024
        const val ATTEMPTS = 3
        const val AHEAD = 48
        /** as many at once, so that the NAS is never waited for with nothing else to do */
        const val LANES = 3
    }
}

/** [done] of [total] pictures have come. */
data class Loading(val done: Int, val total: Int)

/**
 * A picture of the archive that fills its place, cut at the edges. A sign on a dark ground until it is there. Loading goes on
 * when the tile scrolls away, but one that has not started yet is dropped.
 */
@Composable
fun NasTile(item: MediaItem?, modifier: Modifier = Modifier) {
    val images = LocalServices.current.images
    val turn = if (item == null) 0 else images.turns.of(item)
    // keyed by the file: a tile used again for another item never shows the old picture under the new name
    var picture by remember(item?.path, item?.mtime, turn) { mutableStateOf<ImageBitmap?>(item?.let(images::ready)?.asImageBitmap()) }
    var missing by remember(item?.path, item?.mtime) { mutableStateOf(false) }
    LaunchedEffect(item?.path, item?.mtime, turn) {
        if (item == null || picture != null) return@LaunchedEffect
        picture = images.tile(item)?.asImageBitmap()
        missing = picture == null
    }
    Box(modifier.background(Placeholder), contentAlignment = Alignment.Center) {
        if (item != null && picture == null) PictureSign(item.isVideo, missing)
        picture?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

private val Placeholder = Color(0xFF1B1F27)
