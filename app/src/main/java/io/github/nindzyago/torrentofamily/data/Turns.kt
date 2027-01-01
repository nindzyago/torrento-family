package io.github.nindzyago.torrentofamily.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A photo that the user has turned by [quarters] of a circle clockwise, 1..3, after what the camera says about it. */
internal data class Turn(val path: String, val size: Long, val mtime: Long, val quarters: Int)

/**
 * Photos that lay on their side and were turned by hand. Only the box remembers it: the files on the NAS stay as they are.
 * A screen that reads [of] while it is being composed is drawn again when the photo is turned.
 */
class Turns internal constructor(private val store: Store) {
    constructor(context: Context) : this(Store(File(context.filesDir, "turns.json")))

    private var all by mutableStateOf(store.read(::decode).associateBy { it.path })

    /** 0..3. A file that was replaced since (perhaps by one that somebody has turned on a computer) is a new photo. */
    fun of(item: MediaItem): Int {
        if (item.isVideo) return 0
        return all[item.path]?.takeIf { it.size == item.size && it.mtime == item.mtime }?.quarters ?: 0
    }

    /** One more quarter clockwise; after four of them the photo is as it was. */
    @Synchronized
    fun turn(item: MediaItem) {
        if (item.isVideo) return
        val quarters = (of(item) + 1) % 4
        all = if (quarters == 0) all - item.path else all + (item.path to Turn(item.path, item.size, item.mtime, quarters))
        store.write(encode(all.values))
    }

    internal companion object {
        fun encode(turns: Collection<Turn>): String =
            JSONArray(turns.map { JSONObject().put("p", it.path).put("s", it.size).put("m", it.mtime).put("q", it.quarters) }).toString()

        fun decode(text: String): List<Turn> {
            val json = JSONArray(text)
            return List(json.length()) { i -> json.getJSONObject(i).run { Turn(getString("p"), getLong("s"), getLong("m"), getInt("q")) } }
                .filter { it.quarters in 1..3 }
        }
    }
}
