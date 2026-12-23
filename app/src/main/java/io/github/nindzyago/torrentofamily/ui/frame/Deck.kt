package io.github.nindzyago.torrentofamily.ui.frame

import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.ui.ViewSource
import io.github.nindzyago.torrentofamily.ui.viewer.rank

/** The album a picture of the frame comes from; the viewer opens there. */
internal data class Origin(val source: ViewSource, val title: String)

internal class Pick(val item: MediaItem, val from: Origin)

/**
 * How far the frame has got: the shuffle [seed] and the rank of the [last] picture taken from it. [waiting] is the path of
 * a portrait photo that was taken but is still looking for its pair. These three are all that survives a restart.
 */
internal data class Place(val seed: Long, val last: Long = Long.MIN_VALUE, val waiting: String? = null)

/**
 * Every picture once in a random order, then all over again in another one. The pictures may change at any moment, for
 * instance while the archive is still being read: what was shown does not come back before the round is over.
 * Used from one coroutine at a time.
 */
internal class Deck(place: Place, private val newSeed: () -> Long) {
    private var seed = place.seed
    private var last = place.last
    private var lastPath: String? = null
    private var picks: Collection<Pick> = emptyList()
    private var order: List<Card> = emptyList()

    private class Card(val rank: Long, val pick: Pick)

    /** Nothing survives of [waiting] here, it belongs to the [Reel]. */
    val place get() = Place(seed, last)

    fun fill(all: Collection<Pick>) {
        picks = all
        sort()
    }

    fun find(path: String): Pick? = order.firstOrNull { it.pick.item.path == path }?.pick

    /** The next picture; null only when there are none at all. */
    fun next(): Pick? {
        if (order.isEmpty()) return null
        var at = after(last)
        if (at == order.size) {
            // a new round; it must not begin with the picture on which the old one ended
            var tries = 0
            do {
                seed = newSeed()
                sort()
            } while (order.size > 1 && order[0].pick.item.path == lastPath && ++tries < 8)
            at = 0
        }
        val card = order[at]
        last = card.rank
        lastPath = card.pick.item.path
        return card.pick
    }

    private fun sort() {
        order = picks.map { Card(rank(seed, it.item.path), it) }.sortedBy { it.rank }
    }

    /** Index of the first card behind [rank]. */
    private fun after(rank: Long): Int {
        var low = 0
        var high = order.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (order[middle].rank > rank) high = middle else low = middle + 1
        }
        return low
    }
}

/** One picture, or two portrait ones side by side. [place] is where to go on after it. */
internal class Slide<P : Any>(val picks: List<Pick>, val pictures: List<P>, val place: Place)

/** The picture cannot be had right now (the NAS is asleep or gone); the same one will be asked for again. */
internal class NotNow : Exception()

/**
 * Turns the [deck] into slides. Whether a photo is portrait is known only after it is decoded, so the first portrait one
 * waits while the landscape ones go on, until another portrait comes; but not longer than [PATIENCE] slides.
 */
internal class Reel<P : Any>(
    private val deck: Deck,
    private var waiting: String?,
    private val portrait: (P) -> Boolean,
    /** null: cannot be shown at all, skip it; throws [NotNow] to be asked again */
    private val load: suspend (Pick) -> P?,
) {
    private var held: Pair<Pick, P>? = null
    private var age = 0
    private var again: Pick? = null

    /** The next slide; null when the deck is empty or a good many pictures in a row could not be shown. */
    suspend fun next(): Slide<P>? {
        waiting?.let { path ->
            val pick = deck.find(path)
            if (pick != null) load(pick)?.let { held = pick to it }
            // only now: a NAS that is asleep throws, and then it is still waiting
            waiting = null
        }
        if (age >= PATIENCE) alone()?.let { return it }
        repeat(TRIES) {
            val pick = again ?: deck.next() ?: return alone()
            again = pick
            val picture = load(pick)
            again = null
            if (picture == null) return@repeat
            val first = held
            when {
                !portrait(picture) -> {
                    if (first != null) age++
                    return slide(listOf(pick), listOf(picture))
                }
                first == null -> held = pick to picture
                // the only portrait photo there is came round again
                first.first.item.path == pick.item.path -> return alone()
                else -> {
                    held = null
                    age = 0
                    return slide(listOf(first.first, pick), listOf(first.second, picture))
                }
            }
        }
        return alone()
    }

    private fun alone(): Slide<P>? {
        val (pick, picture) = held ?: return null
        held = null
        age = 0
        return slide(listOf(pick), listOf(picture))
    }

    private fun slide(picks: List<Pick>, pictures: List<P>) =
        Slide(picks, pictures, deck.place.copy(waiting = held?.first?.item?.path))

    private companion object {
        const val PATIENCE = 4
        const val TRIES = 12
    }
}
