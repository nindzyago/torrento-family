package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.data.Show
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey

/*
 * Where the highlight goes, as plain functions: the main screen, the folders and the grid have a single focusable surface
 * and move the highlight themselves. Compose picks the nearest thing on the screen, which is often the wrong one, and
 * loses the focus together with a tile that a new list has removed.
 */

/** The film to stand on when only [show] is left: the same one if it stays, else the next one after it, else one before. */
internal fun List<Node>.near(path: String?, show: Show): String? {
    val at = indexOfFirst { it.path == path }
    if (at < 0) return null
    return ((at..lastIndex) + (at - 1 downTo 0)).firstOrNull { this[it].has(show) }?.let { this[it].path }
}

/** Where the thing with the key [key] is now; when it is gone, whatever took its place. -1 only for an empty list. */
internal fun <T> List<T>.whereIs(key: String?, was: Int, keyOf: (T) -> String): Int {
    if (isEmpty()) return -1
    if (key != null) {
        if (was in indices && keyOf(this[was]) == key) return was
        val found = indexOfFirst { keyOf(it) == key }
        if (found >= 0) return found
    }
    return was.coerceIn(0, lastIndex)
}

/** The highlight of the main screen: a button of the header when [header] is 0 or more, else a picture of a page. */
internal data class CinemaSpot(
    val page: Int = 0,
    /** which film [page] is, so that a new list does not slip another one under the highlight; null before the first list */
    val key: String? = null,
    val frame: Int = 0,
    val header: Int = -1,
)

/**
 * [pages]: films and the page with all folders; [tiles]: pictures and buttons in the row of the current page; [pills]:
 * buttons of the header, 0 inside a folder, where up from the first film leads to the last one.
 */
internal fun moveInCinema(spot: CinemaSpot, key: RemoteKey, repeat: Int, pages: Int, tiles: Int, pills: Int): CinemaSpot {
    if (spot.header >= 0) return when (key) {
        RemoteKey.Left -> spot.copy(header = (spot.header - 1).coerceAtLeast(0))
        RemoteKey.Right -> spot.copy(header = (spot.header + 1).coerceAtMost(pills - 1))
        // a key held on the way up must not bounce back
        RemoteKey.Down -> if (repeat == 0) spot.copy(header = -1) else spot
        else -> spot
    }
    fun page(n: Int) = spot.copy(page = n, key = null, frame = 0)
    return when (key) {
        RemoteKey.Left -> spot.copy(frame = (spot.frame - 1).coerceIn(0, (tiles - 1).coerceAtLeast(0)))
        RemoteKey.Right -> spot.copy(frame = (spot.frame + 1).coerceIn(0, (tiles - 1).coerceAtLeast(0)))
        // a held key stops at either end; only a new press goes past it
        RemoteKey.Up -> when {
            spot.page > 0 -> page(spot.page - 1)
            repeat > 0 -> spot
            pills > 0 -> spot.copy(header = 0)
            else -> if (pages > 1) page(pages - 1) else spot
        }
        RemoteKey.Down -> if (spot.page < pages - 1) page(spot.page + 1) else if (repeat == 0 && pages > 1) page(0) else spot
        else -> spot
    }
}

/** The pictures of a film with the one the viewer was left on in the place of [slot]. */
internal fun withGuest(frames: List<MediaItem>, slot: Int, guest: MediaItem?): List<MediaItem> = when {
    guest == null || slot !in frames.indices -> frames
    // it may have become the cover meanwhile and stand at the front: no second copy, and it stays under the highlight
    frames.any { it.path == guest.path } -> frames.filter { it.path != guest.path }.toMutableList().also { it.add(slot, guest) }
    else -> frames.toMutableList().also { it[slot] = guest }
}

/** Pictures of a film in the row, with one place left for the way to all of them. */
internal const val FILM_FRAMES = Node.FRAMES

internal const val GRID_COLUMNS = 6

/** Up from the first row: to the buttons above the grid. */
internal const val TO_BUTTONS = -1

/** The rows of a grid whose pictures come in groups of [sizes], each of them starting a new row. */
internal class GridRows(sizes: List<Int>, private val columns: Int = GRID_COLUMNS) {
    private val sizes = sizes.filter { it > 0 }
    /** the first picture of each group, and its row */
    private val first = this.sizes.runningFold(0, Int::plus)
    private val firstRow = this.sizes.runningFold(0) { row, size -> row + (size - 1) / columns + 1 }

    val groups get() = sizes.size
    val rows get() = firstRow.last()

    fun groupOf(index: Int): Int = (first.binarySearch(index).let { if (it >= 0) it else -it - 2 }).coerceIn(0, (groups - 1).coerceAtLeast(0))
    fun firstOf(group: Int): Int = first[group]
    fun rowOf(index: Int): Int = groupOf(index).let { firstRow[it] + (index - first[it]) / columns }
    /** The row of a picture within its group. */
    fun rowInGroup(index: Int): Int = (index - first[groupOf(index)]) / columns
    fun column(index: Int): Int = (index - first[groupOf(index)]) % columns

    /** The picture in this place; in a row that is shorter, its last one. */
    fun at(row: Int, column: Int): Int {
        val r = row.coerceIn(0, (rows - 1).coerceAtLeast(0))
        val g = (firstRow.binarySearch(r).let { if (it >= 0) it else -it - 2 }).coerceIn(0, (groups - 1).coerceAtLeast(0))
        return (first[g] + (r - firstRow[g]) * columns + column).coerceAtMost(first[g + 1] - 1)
    }
}

/**
 * The next picture of a grid with [count] of them, in [grid] if they come in groups. A held arrow gains speed: 21 000 pictures are 3 500 rows, three minutes
 * at the 20 presses a second a remote gives. It stops the moment the key is released, and in a short album never speeds up.
 */
internal fun moveInGrid(index: Int, count: Int, key: RemoteKey, repeat: Int, columns: Int = GRID_COLUMNS, grid: GridRows = GridRows(listOf(count), columns)): Int {
    if (count <= 0) return if (key == RemoteKey.Up) TO_BUTTONS else 0
    val last = count - 1
    val rows = grid.rows
    val row = grid.rowOf(index)
    fun toRow(r: Int) = grid.at(r, grid.column(index))
    return when (key) {
        RemoteKey.Left -> (index - 1).coerceAtLeast(0)
        RemoteKey.Right -> (index + 1).coerceAtMost(last)
        RemoteKey.Up -> if (row == 0) (if (repeat == 0) TO_BUTTONS else index) else toRow(row - rowsPerPress(repeat, rows))
        RemoteKey.Down -> if (row == rows - 1) index else toRow(row + rowsPerPress(repeat, rows))
        // channel keys: a screen at a time
        RemoteKey.Next -> toRow(row + GRID_PAGE)
        RemoteKey.Previous -> toRow(row - GRID_PAGE)
        else -> index
    }
}

/** Where the highlight of a grid is: a button, one of the folders, one of the videos in a row, or none of them: then it is on a picture. */
internal data class GridPlace(val button: Int = -1, val folder: Int = -1, val video: Int = -1) {
    val onPicture get() = button < 0 && folder < 0 && video < 0
}

/** What there is above the pictures of a grid, and how many [pictures]; null while the list is on its way. */
internal data class GridParts(
    val pictures: Int?,
    val folders: Int = 0,
    /** videos in a row of their own */
    val videos: Int = 0,
    val buttons: Int = if (pictures == null || pictures > 0) 2 else 0,
    /** with nothing to play only the switch is left of the buttons */
    val firstButton: Int = 0,
    /** the button to land on from below */
    val home: Int = 0,
    /** the video to land on */
    val lastVideo: Int = 0,
)

/**
 * What [was] means with the lists there are now: a folder that has lost its heart is gone, and so may be the last picture.
 * While the list is on its way, the buttons can already be pressed.
 */
internal fun placeInGrid(was: GridPlace, parts: GridParts): GridPlace = when {
    was.folder >= 0 && parts.folders > 0 -> GridPlace(folder = was.folder.coerceAtMost(parts.folders - 1))
    was.video >= 0 && parts.videos > 0 -> GridPlace(video = was.video.coerceAtMost(parts.videos - 1))
    was.button >= 0 && parts.buttons > 0 -> GridPlace(button = was.button.coerceIn(parts.firstButton, parts.buttons - 1))
    parts.pictures == null -> GridPlace(button = 0)
    parts.pictures == 0 && parts.folders > 0 -> GridPlace(folder = 0)
    else -> GridPlace()
}

/** Up from the first row of the pictures. */
internal fun aboveGrid(parts: GridParts): GridPlace = when {
    parts.videos > 0 -> GridPlace(video = parts.lastVideo.coerceIn(0, parts.videos - 1))
    parts.folders > 0 -> GridPlace(folder = 0)
    parts.buttons > 0 -> GridPlace(button = parts.home)
    else -> GridPlace()
}

/** The buttons, the folders and the row of videos above the pictures. */
internal fun moveAboveGrid(at: GridPlace, key: RemoteKey, repeat: Int, parts: GridParts): GridPlace {
    fun along(by: Int) = when {
        at.button >= 0 -> GridPlace(button = (at.button + by).coerceIn(parts.firstButton, parts.buttons - 1))
        at.folder >= 0 -> GridPlace(folder = (at.folder + by).coerceIn(0, parts.folders - 1))
        else -> GridPlace(video = (at.video + by * tilesPerPress(repeat, parts.videos)).coerceIn(0, parts.videos - 1))
    }
    return when (key) {
        RemoteKey.Left -> along(-1)
        RemoteKey.Right -> along(1)
        RemoteKey.Next -> if (at.video >= 0) along(SHELF_TILES) else at
        RemoteKey.Previous -> if (at.video >= 0) along(-SHELF_TILES) else at
        // a held key stops at each part
        RemoteKey.Up -> when {
            repeat > 0 || at.button >= 0 -> at
            at.video >= 0 && parts.folders > 0 -> GridPlace(folder = 0)
            parts.buttons > 0 -> GridPlace(button = parts.home)
            else -> at
        }
        RemoteKey.Down -> when {
            repeat > 0 -> at
            at.button >= 0 && parts.folders > 0 -> GridPlace(folder = 0)
            at.video < 0 && parts.videos > 0 -> GridPlace(video = parts.lastVideo.coerceIn(0, parts.videos - 1))
            (parts.pictures ?: 0) > 0 -> GridPlace()
            else -> at
        }
        else -> at
    }
}

/** Tiles of a row above the grid that fit on the screen. */
internal const val SHELF_TILES = 4

/** A held arrow gains speed along a row of hundreds of videos. */
internal fun tilesPerPress(repeat: Int, count: Int): Int = when {
    repeat < 12 -> 1
    repeat < 40 -> 2
    else -> 5
}.coerceAtMost((count / 40).coerceAtLeast(1))

/** Rows that fit on the screen. */
internal const val GRID_PAGE = 4

internal fun rowsPerPress(repeat: Int, rows: Int): Int = when {
    repeat < 8 -> 1
    repeat < 24 -> 3
    repeat < 60 -> 10
    else -> 30
}.coerceAtMost((rows / 20).coerceAtLeast(1))

/** The first row to show so that [row] is on the screen with one row above it, see [GRID_PAGE]. */
internal fun topRow(row: Int, rows: Int, page: Int = GRID_PAGE): Int = (row - 1).coerceIn(0, (rows - page).coerceAtLeast(0))

/** "/Media/Trips/Kenya" -> Trips, Kenya: the share itself says nothing to a viewer. */
internal fun crumbs(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }.drop(1).map { it.removeSuffix(".fcpbundle") }

/**
 * What people type or copy as the address: "smb://nas.local/Photos", "\\nas\Photos", " nas.local " -> the address and,
 * when it is there, the share.
 */
internal fun typedAddress(text: String): Pair<String, String?> {
    val bare = text.trim().substringAfter("://").replace('\\', '/').trimStart('/')
    val host = bare.substringBefore('/').trim()
    return host to bare.substringAfter('/', "").substringBefore('/').trim().ifEmpty { null }
}
