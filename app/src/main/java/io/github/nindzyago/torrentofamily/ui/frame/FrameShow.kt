package io.github.nindzyago.torrentofamily.ui.frame

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.nindzyago.torrentofamily.data.Connection
import io.github.nindzyago.torrentofamily.data.FrameSource
import io.github.nindzyago.torrentofamily.ui.Services
import io.github.nindzyago.torrentofamily.ui.viewer.Still
import io.github.nindzyago.torrentofamily.ui.viewer.quiet
import io.github.nindzyago.torrentofamily.ui.viewer.still
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/**
 * The photo frame without its looks: which slide is on, which one is ready after it. A slide stays until the next one has
 * been loaded, so a slow or sleeping NAS never leaves the screen empty.
 */
@Stable
internal class FrameShow(context: Context, private val services: Services, private val source: FrameSource, private val favoritesTitle: String) {
    private val memory = FrameMemory(context, source)
    private val steps = Channel<Int>(Channel.CONFLATED)

    /** Pictures on the screen: one, or two portrait ones. */
    var now by mutableStateOf<Slide<Still>?>(null)
        private set
    /** The source is read and there are no photos in it. */
    var empty by mutableStateOf(false)
        private set

    private val past = ArrayList<List<Pick>>()
    private var at = -1

    fun step(by: Int) {
        steps.trySend(by)
    }

    /** Runs while the frame is on the screen; called again it goes on with the same slide. */
    suspend fun run() = coroutineScope {
        val ahead = Channel<Slide<Still>>(Channel.RENDEZVOUS)
        launch { load(ahead) }
        val slide = now
        if (slide == null) forward(ahead)
        // opened in the viewer and turned there
        else if (slide.pictures.any { it.turn != services.images.turns.of(it.item) }) again(slide.picks)
        while (true) {
            val by = withTimeoutOrNull(services.settings.choices.value.frame.seconds * 1000L) { steps.receive() } ?: 1
            if (by < 0) back() else forward(ahead)
        }
    }

    private suspend fun forward(ahead: Channel<Slide<Still>>) {
        val seen = past.getOrNull(at + 1)
        if (seen != null) {
            at++
            again(seen)
            return
        }
        val slide = ahead.receive()
        past += slide.picks
        if (past.size > REMEMBERED) past.removeAt(0)
        at = past.lastIndex
        now = slide
        memory.write(slide.place)
    }

    private suspend fun back() {
        val seen = past.getOrNull(at - 1) ?: return
        at--
        again(seen)
    }

    private suspend fun again(picks: List<Pick>) {
        val pairs = picks.mapNotNull { pick -> picture(pick)?.let { pick to it } }
        if (pairs.isNotEmpty()) now = Slide(pairs.map { it.first }, pairs.map { it.second }, Place(0))
    }

    /** Keeps one slide ready in [ahead]. */
    private suspend fun load(ahead: Channel<Slide<Still>>) = coroutineScope {
        val pool = MutableStateFlow<List<Pick>?>(null)
        launch { framePictures(services.library, services.favorites, source, favoritesTitle).collect { pool.value = it; empty = it.isEmpty() } }
        pool.first { !it.isNullOrEmpty() }

        val place = memory.read() ?: Place(Random.nextLong())
        val deck = Deck(place) { Random.nextLong() }
        val reel = Reel<Still>(deck, place.waiting, { it.isPortrait }) { pick ->
            // everything asleep or gone: this photo will be asked for again, not lost. One source of several: the others go on
            picture(pick) ?: if (services.library.state.value.connection == Connection.Online) null else throw NotNow()
        }
        var filled: List<Pick>? = null
        while (true) {
            val all = pool.value.orEmpty()
            if (all !== filled) {
                withContext(Dispatchers.Default) { deck.fill(all) }
                filled = all
            }
            val slide = try {
                reel.next()
            } catch (e: NotNow) {
                delay(ASLEEP_MS)
                continue
            }
            if (slide == null) delay(BROKEN_MS) else ahead.send(slide)
        }
    }

    private suspend fun picture(pick: Pick): Still? {
        val turn = services.images.turns.of(pick.item)
        return quiet { services.images.screen(pick.item) }?.let { still(pick.item, it, full = true, turn) }
    }

    private companion object {
        /** How many slides the left arrow can go back. */
        const val REMEMBERED = 50
        const val ASLEEP_MS = 5_000L
        /** A dozen photos in a row could not be shown. */
        const val BROKEN_MS = 10_000L
    }
}
