package io.github.nindzyago.torrentofamily.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.io.File

/**
 * What the family marked with a heart, the newest first: pictures, videos and folders. Whole items are kept, not only
 * paths: favourites show before the NAS has answered. Nothing about them is written to the NAS.
 */
class Favorites(context: Context) {
    private val itemStore = Store(File(context.filesDir, "favorites.json"))
    private val folderStore = Store(File(context.filesDir, "favorite_folders.json"))

    private val shownItems = MutableStateFlow(itemStore.read(::decode))
    private val shownFolders = MutableStateFlow(folderStore.read(::decodeFolders))
    private val shownPaths = MutableStateFlow(pathsOf())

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
        shownPaths.value = pathsOf()
        itemStore.write(encode(shownItems.value))
        return on
    }

    @Synchronized
    fun toggle(folder: Node): Boolean {
        val old = shownFolders.value
        val on = old.none { it.path == folder.path }
        shownFolders.value = if (on) listOf(folder) + old else old.filter { it.path != folder.path }
        shownPaths.value = pathsOf()
        folderStore.write(encodeFolders(shownFolders.value))
        return on
    }

    /** The NAS knows more about a folder now: numbers and pictures. Its name stays the one it was marked under. */
    @Synchronized
    fun refresh(now: Node) {
        val old = shownFolders.value
        val next = old.map {
            if (it.path != now.path || now.total < 0) it
            else it.copy(photos = now.photos, videos = now.videos, hasFolders = now.hasFolders, frames = if (now.total == 0) emptyList() else now.frames.ifEmpty { it.frames }, more = now.more)
        }
        if (next == old) return
        shownFolders.value = next
        folderStore.write(encodeFolders(next))
    }

    /** These files are not on the NAS any more. */
    @Synchronized
    fun deleted(paths: Set<String>) {
        val left = shownItems.value.filter { it.path !in paths }
        if (left.size == shownItems.value.size) return
        shownItems.value = left
        shownPaths.value = pathsOf()
        itemStore.write(encode(left))
    }

    private fun pathsOf(): Set<String> = shownItems.value.mapTo(HashSet()) { it.path }.also { all -> shownFolders.value.mapTo(all) { it.path } }

    internal companion object {
        fun encode(items: List<MediaItem>): String = JSONArray(items.map(CoreJson::write)).toString()

        fun decode(text: String): List<MediaItem> = CoreJson.items(JsonPull(text)).distinctBy { it.path }

        fun encodeFolders(folders: List<Node>): String = JSONArray(folders.map(CoreJson::write)).toString()

        fun decodeFolders(text: String): List<Node> = CoreJson.nodes(JsonPull(text)).distinctBy { it.path }
    }
}
