package io.github.nindzyago.torrentofamily.ui.frame

import android.content.Context
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Favorites
import io.github.nindzyago.torrentofamily.data.FrameSource
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.ui.ViewSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** After how many albums read the frame gets to know about them. */
private const val ALBUMS_AT_ONCE = 12

private val AWAY = setOf("offline", "timeout", "cancelled", "auth")
private const val RETRY_MS = 3_000L

/**
 * The photos the frame may show, again whenever there are more of them. Films come in portions: first the few pictures
 * known of each, so that the frame starts at once, then their whole albums as far as they are in the cache of the box.
 */
internal fun framePictures(library: Library, favorites: Favorites, source: FrameSource, favoritesTitle: String): Flow<List<Pick>> = channelFlow {
    when (source) {
        // nobody has pressed the heart yet: films are better than an empty screen
        FrameSource.Favorites -> favorites.items.collectLatest { items ->
            val photos = photos(items, Origin(ViewSource.Favorites, favoritesTitle))
            if (photos.isNotEmpty()) send(photos) else films(library) { send(it) }
        }
        FrameSource.Films -> films(library) { send(it) }
        is FrameSource.Folder -> {
            val from = Origin(ViewSource.Album(source.path), folderTitle(source.path))
            while (true) {
                try {
                    library.album(source.path).collect { send(photos(it, from)) }
                    break
                } catch (e: NasException) {
                    // only an answer of the NAS ends it; a NAS that is away comes back
                    if (e.code !in AWAY) {
                        send(emptyList())
                        break
                    }
                }
                if (!library.awaitOnline(source.path)) {
                    // its source was disconnected
                    send(emptyList())
                    break
                }
                delay(RETRY_MS)
            }
        }
    }
}.conflate().flowOn(Dispatchers.Default)

private data class Film(val path: String, val title: String, val counted: Boolean, val frames: List<MediaItem>)

private suspend fun films(library: Library, send: suspend (List<Pick>) -> Unit) {
    val albums = HashMap<String, List<Pick>>()
    library.state
        .map { state -> state.films.filter { it.photos != 0 }.map { Film(it.path, it.title, it.photos > 0, it.frames) } }
        .distinctUntilChanged()
        .collectLatest { films ->
            fun origin(film: Film) = Origin(ViewSource.Album(film.path), film.title)
            fun all() = films.flatMap { albums[it.path] ?: photos(it.frames, origin(it)) }
            send(all())
            var fresh = 0
            for (film in films) {
                if (!film.counted || film.path in albums) continue
                // the first list is the one from the cache of the box; the NAS is not asked
                val items = try {
                    library.album(film.path).first()
                } catch (e: NasException) {
                    continue
                }
                albums[film.path] = photos(items, origin(film))
                if (++fresh % ALBUMS_AT_ONCE == 0) send(all())
            }
            if (fresh % ALBUMS_AT_ONCE != 0) send(all())
        }
}

private fun photos(items: List<MediaItem>, from: Origin): List<Pick> = items.filter { !it.isVideo }.map { Pick(it, from) }

internal fun folderTitle(path: String): String = path.trimEnd('/').substringAfterLast('/').removeSuffix(".fcpbundle")

/** Keeps the [Place] of the frame, so that a restart does not begin with the same pictures again. */
internal class FrameMemory(context: Context, source: FrameSource) {
    private val prefs = context.getSharedPreferences("frame", Context.MODE_PRIVATE)
    private val name = when (source) {
        FrameSource.Favorites -> "favorites"
        FrameSource.Films -> "films"
        is FrameSource.Folder -> source.path
    }

    /** null when the frame was showing something else before. */
    fun read(): Place? = decode(prefs.getString(KEY, null), name)

    fun write(place: Place) = prefs.edit().putString(KEY, encode(place, name)).apply()

    internal companion object {
        private const val KEY = "place"

        // the numbers are written as text: JSON has only doubles in some readers, and these use all 64 bits
        fun encode(place: Place, source: String): String = JSONObject()
            .put("source", source)
            .put("seed", place.seed.toString())
            .put("last", place.last.toString())
            .put("waiting", place.waiting)
            .toString()

        fun decode(text: String?, source: String): Place? {
            val json = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
            if (json.optString("source") != source) return null
            val seed = json.optString("seed").toLongOrNull() ?: return null
            val last = json.optString("last").toLongOrNull() ?: return null
            return Place(seed, last, json.optString("waiting").ifEmpty { null })
        }
    }
}
