package io.github.nindzyago.torrentofamily.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.nindzyago.torrentofamily.core.NasException
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.FolderPage
import io.github.nindzyago.torrentofamily.data.LibraryState
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch

/** The whole archive as a folder: the list of its sections. */
internal const val ARCHIVE = ""

/** What a screen knows about the folder it shows: the list and the films inside read it in the same way. */
internal class OpenFolder {
    var page by mutableStateOf<FolderPage?>(null)
    var error by mutableStateOf<String?>(null)
        private set
    private var attempt by mutableIntStateOf(0)

    /** There is nothing to show but the reason. */
    val failed get() = error != null && page == null

    fun retry() {
        attempt++
    }

    /** Reads the folder while the screen is open: what was known at once, then the answer of the NAS. */
    @Composable
    fun Read(path: String, archive: LibraryState) {
        val library = LocalServices.current.library
        val counting = archive.scan != null
        // once more when the walk over the NAS ends: now the folders have their numbers
        LaunchedEffect(path, attempt, counting, archive.edition) {
            error = null
            if (attempt > 0) delay(RETRY_PAUSE)
            try {
                library.folder(path).collect { page = it }
            } catch (e: NasException) {
                error = e.code
            }
        }
        // the NAS came back by itself
        val online = archive.connection(path) == Connection.Online
        LaunchedEffect(online) { if (online && error != null) retry() }
    }

    /**
     * A folder the walk has not reached yet has neither numbers nor pictures: looks inside when the highlight stays on
     * it. Returns the folder with the path [path] with what is known by now.
     */
    @Composable
    fun looked(path: String?): Node? {
        val node = if (path == null) null else page?.folders?.firstOrNull { it.path == path }
        val library = LocalServices.current.library
        var seen by remember(node?.path) { mutableStateOf<FolderPage?>(null) }
        LaunchedEffect(node?.path, node?.frames.isNullOrEmpty()) {
            if (node == null || node.frames.isNotEmpty()) return@LaunchedEffect
            delay(400)
            library.folder(node.path).catch { }.collect { inside ->
                seen = inside
                // now it is known whether there are folders inside: the arrow and OK depend on it
                page = page?.let { p ->
                    p.copy(folders = p.folders.map { if (it.path == node.path) it.copy(hasFolders = inside.node.hasFolders) else it })
                }
            }
        }
        return node?.with(seen)
    }
}

internal fun Node.with(inside: FolderPage?): Node {
    if (inside == null) return this
    val counts = if (total < 0 && inside.node.total >= 0) inside.node else this
    return copy(
        photos = counts.photos, videos = counts.videos, hasFolders = inside.node.hasFolders,
        more = more.ifEmpty { inside.node.more },
        frames = frames.ifEmpty { inside.node.frames.ifEmpty { inside.items.take(FILM_FRAMES) } },
    )
}

/** A line of the list: everything together, the pictures that lie in no folder, or a folder. */
internal data class FolderRow(val kind: Kind, val node: Node, val items: List<MediaItem> = emptyList()) {
    enum class Kind { All, Loose, Folder }

    val key get() = if (kind == Kind.Folder) node.path else kind.name
}

/** Before the first answer there is already "everything together", so the highlight has a place and OK works. */
internal fun folderRows(path: String, page: FolderPage?): List<FolderRow> {
    // everything of the whole archive or of a source is not an album: nobody looks through it, and the NAS would be read for minutes
    val whole = path.lastIndexOf('/') <= 0
    if (page == null) return if (whole) emptyList() else listOf(FolderRow(FolderRow.Kind.All, Node(path, crumbs(path).lastOrNull().orEmpty())))
    val all = FolderRow(FolderRow.Kind.All, page.node).takeIf { !whole }
    return listOfNotNull(all, loose(page).takeIf { page.folders.isNotEmpty() || whole }) + page.folders.map { FolderRow(FolderRow.Kind.Folder, it) }
}

/** The films inside a folder: its folders in the order of the list, then the pictures that lie beside them. */
internal fun filmsInside(page: FolderPage?): List<FolderRow> =
    if (page == null) emptyList() else page.folders.map { FolderRow(FolderRow.Kind.Folder, it) } + listOfNotNull(loose(page))

private fun loose(page: FolderPage): FolderRow? = page.items.takeIf { it.isNotEmpty() }?.let { items ->
    val videos = items.count { it.isVideo }
    val node = page.node.copy(photos = items.size - videos, videos = videos, hasFolders = false, frames = items.take(FILM_FRAMES))
    FolderRow(FolderRow.Kind.Loose, node, items)
}

/** Where a folder opens: as films when there are folders inside, else its pictures. */
internal fun screenOf(node: Node): Screen =
    if (node.opensFolders) Screen.Inside(node.path) else Screen.Grid(node.path, node.title)

/** A Final Cut library is one album, whatever folders it is made of. */
internal val Node.opensFolders get() = hasFolders && !isLibrary
