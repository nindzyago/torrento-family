package io.github.nindzyago.torrentofamily.ui.viewer

import io.github.nindzyago.torrentofamily.data.MediaItem

/**
 * Where a file stands in the shuffle [seed]. It depends on nothing but the seed and the path, so files that appear while
 * the scan goes on take their places without moving the others, and after a restart the order is the same again.
 */
internal fun rank(seed: Long, path: String): Long {
    // FNV-1a over the path, then the last step of SplitMix64: neighbours like IMG_1 and IMG_2 must land far apart
    var h = seed xor 0xcbf29ce484222325uL.toLong()
    for (c in path) h = (h xor c.code.toLong()) * 0x100000001b3L
    h = (h xor (h ushr 30)) * 0xbf58476d1ce4e5b9uL.toLong()
    h = (h xor (h ushr 27)) * 0x94d049bb133111ebuL.toLong()
    return h xor (h ushr 31)
}

/** [items] in the random order of [seed], every one once; the one with the path [first] goes in front. */
internal fun shuffled(items: List<MediaItem>, seed: Long, first: String? = null): List<MediaItem> {
    val order = items.map { rank(seed, it.path) to it }.sortedBy { it.first }.mapTo(ArrayList(items.size)) { it.second }
    val at = if (first == null) -1 else order.indexOfFirst { it.path == first }
    if (at > 0) order.add(0, order.removeAt(at))
    return order
}

/**
 * Where to stand in a [fresh] list: on the item with the path [keep], else as close to the old place [index] as it goes.
 */
internal fun placeIn(fresh: List<MediaItem>, keep: String?, index: Int): Int {
    val at = if (keep == null) -1 else fresh.indexOfFirst { it.path == keep }
    return if (at >= 0) at else index.coerceIn(0, (fresh.size - 1).coerceAtLeast(0))
}

/** Where the viewer stands when the item [gone] is taken out of its list and [left] are left: the next one takes the place. */
internal fun indexWithout(gone: Int, index: Int, left: Int): Int = (if (gone < index) index - 1 else index).coerceIn(0, (left - 1).coerceAtLeast(0))
