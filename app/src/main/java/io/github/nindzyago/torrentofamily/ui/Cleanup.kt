package io.github.nindzyago.torrentofamily.ui

import io.github.nindzyago.torrentofamily.data.AlbumPage
import io.github.nindzyago.torrentofamily.data.Library
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.data.Node
import io.github.nindzyago.torrentofamily.ui.viewer.RemoteKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/*
 * The rules of a clean-up as plain functions: what has a heart stays, the rest goes.
 */

/** The pictures of a [place] as in Screen.Grid, with the hidden ones that lie there apart. */
internal fun Library.listed(place: String): Flow<AlbumPage> =
    (if (place.startsWith(LOOSE)) folder(place.removePrefix(LOOSE)).map { AlbumPage(it.node, it.items, it.hidden) } else pages(place))
        .map { page -> page.copy(hidden = page.hidden.filter { it.liesIn(place) }) }

/** False for a file of another folder that a link leads to: a clean-up here must not touch it. */
internal fun MediaItem.liesIn(place: String): Boolean {
    if (!place.startsWith(LOOSE)) return path.startsWith("$place/")
    val folder = place.removePrefix(LOOSE)
    val rest = if (path.startsWith("$folder/")) path.substring(folder.length + 1) else return false
    return '/' !in rest || rest.substringBefore('/').equals("VIDEO_TS", ignoreCase = true)
}

/** The pictures of a folder: [keep] stay, [drop] go; both in the order of [all]. */
internal class Sorting(val all: List<MediaItem>, val keep: List<MediaItem>, val drop: List<MediaItem>) {
    /** Where [item] will be among those on the other side when it goes over there. */
    fun placeOnOtherSide(item: MediaItem): Int {
        val here = keep.any { it.path == item.path }
        val other = (if (here) drop else keep).mapTo(HashSet()) { it.path }
        return all.takeWhile { it.path != item.path }.count { it.path in other }
    }
}

/** What with [liked] paths stays of [items]: a heart of its own, or one on a folder it is in, below the [place] that is cleaned. */
internal fun sortOut(items: List<MediaItem>, liked: Set<String>, folders: List<Node>, place: String): Sorting {
    val inside = likedInside(folders, place)
    val (keep, drop) = items.partition { stays(it, liked, inside) }
    return Sorting(items, keep, drop)
}

/** Folders with a heart below [place]. A heart on the cleaned folder itself says only that people like to come here. */
internal fun likedInside(folders: List<Node>, place: String): List<String> =
    if (place.startsWith(LOOSE)) emptyList() else folders.map { it.path + "/" }.filter { it.startsWith("$place/") && it != "$place/" }

/** A heart on another copy of the same picture counts too: only one of them is shown. */
internal fun stays(item: MediaItem, liked: Set<String>, inside: List<String>) =
    item.path in liked || underAny(item, inside) || item.copies.any { copy -> copy in liked || inside.any { copy.startsWith(it) } }

internal fun underAny(item: MediaItem, folders: List<String>) = folders.any { item.path.startsWith(it) }

/** The highlight in two halves; each remembers its own place. */
internal data class HalfSpot(val drop: Boolean = true, val keepAt: Int = 0, val dropAt: Int = 0) {
    val at get() = if (drop) dropAt else keepAt

    /** With as many pictures as there are now: a half that is empty cannot have the highlight, unless both are. */
    fun within(keep: Int, drop: Int) = HalfSpot(
        if (this.drop) drop > 0 || keep == 0 else keep == 0 && drop > 0,
        keepAt.coerceIn(0, (keep - 1).coerceAtLeast(0)), dropAt.coerceIn(0, (drop - 1).coerceAtLeast(0)),
    )
}

internal const val HALF_COLUMNS = 3

/** Null: up to the buttons. */
internal fun moveInHalves(spot: HalfSpot, key: RemoteKey, repeat: Int, keep: Int, drop: Int): HalfSpot? {
    val now = spot.within(keep, drop)
    val count = if (now.drop) drop else keep
    val column = now.at % HALF_COLUMNS
    // a held arrow stops at the border
    if (key == RemoteKey.Left && now.drop && column == 0) return if (keep > 0 && repeat == 0) now.copy(drop = false) else now
    if (key == RemoteKey.Right && !now.drop && (column == HALF_COLUMNS - 1 || now.at == count - 1)) return if (drop > 0 && repeat == 0) now.copy(drop = true) else now
    val to = moveInGrid(now.at, count, key, repeat, HALF_COLUMNS)
    if (to == TO_BUTTONS) return null
    return if (now.drop) now.copy(dropAt = to) else now.copy(keepAt = to)
}
