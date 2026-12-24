package io.github.nindzyago.torrentofamily.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * What the user has put out of sight, the last one first. The files stay on the NAS as they are; this list is on the box
 * only, and without it everything is seen again. Changed by [Library], which tells the core about it.
 */
class Hidden(context: Context) {
    private val store = Store(File(context.filesDir, "hidden.json"))
    private val all = MutableStateFlow(store.read(Favorites::decode))
    private val allPaths = MutableStateFlow(all.value.mapTo(HashSet()) { it.path } as Set<String>)

    val items: StateFlow<List<MediaItem>> = all
    val paths: StateFlow<Set<String>> = allPaths

    @Synchronized
    internal fun add(items: List<MediaItem>) {
        val known = allPaths.value
        val fresh = items.filter { it.path !in known }.distinctBy { it.path }
        if (fresh.isNotEmpty()) change(fresh + all.value)
    }

    @Synchronized
    internal fun remove(paths: Set<String>, save: Boolean = true) {
        val left = all.value.filter { it.path !in paths }
        if (left.size < all.value.size) change(left, save)
    }

    /** After [remove] without saving. */
    @Synchronized
    internal fun save() = store.write(Favorites.encode(all.value))

    private fun change(items: List<MediaItem>, save: Boolean = true) {
        all.value = items
        allPaths.value = items.mapTo(HashSet()) { it.path }
        if (save) save()
    }
}
