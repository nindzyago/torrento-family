package io.github.nindzyago.torrentofamily.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File

/**
 * What the family marked with a heart, the newest first. Whole items are kept, not only paths: favourites show before
 * the NAS has answered. Nothing about them is written to the NAS.
 */
class Favorites(context: Context) {
    private val file = File(context.filesDir, "favorites.json")
    private val _items = MutableStateFlow(read())
    val items: StateFlow<List<MediaItem>> = _items

    @Volatile private var paths = pathsOf(_items.value)

    /** One writer at a time, in the order of the changes. */
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun contains(path: String): Boolean = path in paths

    @Synchronized
    fun toggle(item: MediaItem) {
        val old = _items.value
        val next = if (contains(item.path)) old.filter { it.path != item.path } else listOf(item) + old
        paths = pathsOf(next)
        _items.value = next
        writer.launch { runCatching { write(next) } }
    }

    private fun read(): List<MediaItem> = runCatching { decode(file.readText()) }.getOrDefault(emptyList())

    /** Through a second file: a box unplugged in the middle keeps the old list. */
    private fun write(items: List<MediaItem>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(encode(items))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    internal companion object {
        private fun pathsOf(items: List<MediaItem>) = items.mapTo(HashSet()) { it.path }

        fun encode(items: List<MediaItem>): String = JSONArray(items.map(CoreJson::write)).toString()

        fun decode(text: String): List<MediaItem> = CoreJson.items(JsonPull(text)).distinctBy { it.path }
    }
}
