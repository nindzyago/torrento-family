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
 * What the family marked with a heart, the newest first: pictures, videos and folders. Whole items are kept, not only
 * paths: favourites show before the NAS has answered. Nothing about them is written to the NAS.
 */
class Favorites(context: Context) {
    /** One writer at a time, in the order of the changes. */
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val shownItems = MutableStateFlow(read(File(context.filesDir, ITEMS), ::decode))
    private val shownFolders = MutableStateFlow(read(File(context.filesDir, FOLDERS), ::decodeFolders))
    private val shownPaths = MutableStateFlow(pathsOf())
    private val dir = context.filesDir

    val items: StateFlow<List<MediaItem>> = shownItems
    val folders: StateFlow<List<Node>> = shownFolders
    /** Paths of all of them, for the hearts on the tiles. */
    val paths: StateFlow<Set<String>> = shownPaths

    /** Puts the heart on or takes it off; true when it is on now. */
    @Synchronized
    fun toggle(item: MediaItem): Boolean {
        val old = shownItems.value
        val on = old.none { it.path == item.path }
        shownItems.value = if (on) listOf(item) + old else old.filter { it.path != item.path }
        changed(ITEMS) { encode(shownItems.value) }
        return on
    }

    @Synchronized
    fun toggle(folder: Node): Boolean {
        val old = shownFolders.value
        val on = old.none { it.path == folder.path }
        shownFolders.value = if (on) listOf(folder) + old else old.filter { it.path != folder.path }
        changed(FOLDERS) { encodeFolders(shownFolders.value) }
        return on
    }

    /** The NAS knows more about a folder now: numbers and pictures. Its name stays the one it was marked under. */
    @Synchronized
    fun refresh(now: Node) {
        val old = shownFolders.value
        val next = old.map {
            if (it.path != now.path || now.total < 0) it
            else it.copy(photos = now.photos, videos = now.videos, hasFolders = now.hasFolders, frames = now.frames.ifEmpty { it.frames }, more = now.more)
        }
        if (next == old) return
        shownFolders.value = next
        changed(FOLDERS) { encodeFolders(next) }
    }

    private fun changed(file: String, text: () -> String) {
        shownPaths.value = pathsOf()
        // made here, under the lock: the writer must not see a later list for an earlier change
        val ready = text()
        writer.launch { runCatching { write(File(dir, file), ready) } }
    }

    private fun pathsOf(): Set<String> = shownItems.value.mapTo(HashSet()) { it.path }.also { all -> shownFolders.value.mapTo(all) { it.path } }

    private fun <T> read(file: File, decode: (String) -> List<T>): List<T> = runCatching { decode(file.readText()) }.getOrDefault(emptyList())

    /** Through a second file: a box unplugged in the middle keeps the old list. */
    private fun write(file: File, text: String) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    internal companion object {
        private const val ITEMS = "favorites.json"
        private const val FOLDERS = "favorite_folders.json"

        fun encode(items: List<MediaItem>): String = JSONArray(items.map(CoreJson::write)).toString()

        fun decode(text: String): List<MediaItem> = CoreJson.items(JsonPull(text)).distinctBy { it.path }

        fun encodeFolders(folders: List<Node>): String = JSONArray(folders.map(CoreJson::write)).toString()

        fun decodeFolders(text: String): List<Node> = CoreJson.nodes(JsonPull(text)).distinctBy { it.path }
    }
}
