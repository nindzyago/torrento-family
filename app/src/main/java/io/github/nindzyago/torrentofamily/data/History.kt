package io.github.nindzyago.torrentofamily.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A folder that was looked at. */
data class Visit(
    /** as in Screen.Grid: with its mark when only the pictures beside the folders were shown */
    val path: String,
    val title: String,
    /** unix time in seconds */
    val at: Long,
    val photos: Int = -1,
    val videos: Int = -1,
    /** the first picture of the folder */
    val cover: MediaItem? = null,
    /** what was on the whole screen last; null when nobody has opened anything */
    val last: MediaItem? = null,
)

/** The folders looked at lately, the last one first. */
class History(context: Context) {
    private val store = Store(File(context.filesDir, "history.json"))
    private val all = MutableStateFlow(store.read(::decode))
    val visits: StateFlow<List<Visit>> = all

    /** The pictures of a folder are on the screen. What was seen in it before is not forgotten. */
    @Synchronized
    fun opened(path: String, title: String, photos: Int, videos: Int, cover: MediaItem?, now: Long = System.currentTimeMillis() / 1000) {
        val before = all.value.firstOrNull { it.path == path }
        put(Visit(path, title, now, photos, videos, cover, before?.last))
    }

    /** One picture or video of a folder is on the whole screen. */
    @Synchronized
    fun seen(path: String, title: String, item: MediaItem, now: Long = System.currentTimeMillis() / 1000) {
        val before = all.value.firstOrNull { it.path == path }
        if (before?.last?.path == item.path && all.value.first() === before) return
        put(before?.copy(at = now, last = item) ?: Visit(path, title, now, last = item))
    }

    @Synchronized
    fun forget(visit: Visit) = change(all.value.filter { it.path != visit.path })

    @Synchronized
    fun clear() = change(emptyList())

    /** These files are not on the NAS any more. */
    @Synchronized
    fun deleted(paths: Set<String>) {
        val next = all.value.map { v ->
            v.copy(cover = v.cover?.takeIf { it.path !in paths }, last = v.last?.takeIf { it.path !in paths })
        }
        if (next != all.value) change(next)
    }

    private fun put(visit: Visit) = change((listOf(visit) + all.value.filter { it.path != visit.path }).take(LIMIT))

    private fun change(visits: List<Visit>) {
        all.value = visits
        store.write(encode(visits))
    }

    internal companion object {
        const val LIMIT = 40

        fun encode(visits: List<Visit>): String = JSONArray(
            visits.map { v ->
                JSONObject().put("p", v.path).put("n", v.title).put("t", v.at).put("ph", v.photos).put("vi", v.videos)
                    .put("c", v.cover?.let(CoreJson::write)).put("l", v.last?.let(CoreJson::write))
            },
        ).toString()

        fun decode(text: String): List<Visit> {
            val out = ArrayList<Visit>()
            val p = JsonPull(text)
            p.open('[')
            while (p.more()) {
                var v = Visit("", "", 0)
                p.open('{')
                while (true) when (p.key() ?: break) {
                    "p" -> v = v.copy(path = p.string())
                    "n" -> v = v.copy(title = p.string())
                    "t" -> v = v.copy(at = p.long())
                    "ph" -> v = v.copy(photos = p.int(-1))
                    "vi" -> v = v.copy(videos = p.int(-1))
                    "c" -> v = v.copy(cover = CoreJson.item(p))
                    "l" -> v = v.copy(last = CoreJson.item(p))
                    else -> p.skip()
                }
                if (v.path.isNotEmpty()) out += v
            }
            return out.distinctBy { it.path }
        }
    }
}
