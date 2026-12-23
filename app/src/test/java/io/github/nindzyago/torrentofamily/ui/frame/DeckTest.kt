package io.github.nindzyago.torrentofamily.ui.frame

import io.github.nindzyago.torrentofamily.data.Kind
import io.github.nindzyago.torrentofamily.data.MediaItem
import io.github.nindzyago.torrentofamily.ui.ViewSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckTest {
    private val from = Origin(ViewSource.Favorites, "Test")
    private fun pick(name: String) = Pick(MediaItem("/Share/$name", name, Kind.Photo, 1, 1), from)
    private fun picks(n: Int) = (1..n).map { pick("p$it") }
    private var seeds = 100L
    private fun deck(place: Place, all: List<Pick>) = Deck(place) { ++seeds }.apply { fill(all) }
    private fun Deck.take(n: Int) = List(n) { next()!!.item.name }

    @Test fun nothingRepeatsWithinARound() {
        val d = deck(Place(1), picks(50))
        val first = d.take(50)
        assertEquals(50, first.toSet().size)
        val second = d.take(50)
        assertEquals(first.toSet(), second.toSet())
        assertNotEquals(first, second)
        assertNotEquals(first.last(), second.first())
    }

    @Test fun goesOnAfterARestart() {
        val whole = deck(Place(1), picks(50)).take(50)
        val before = deck(Place(1), picks(50))
        val head = before.take(20)
        assertEquals(whole, head + deck(before.place, picks(50).reversed()).take(30))
    }

    @Test fun picturesThatAppearLaterBringNothingBack() {
        val d = deck(Place(3), picks(30))
        val seen = d.take(10)
        d.fill(picks(60))
        val rest = generateSequence { d.next()!!.item.name.takeIf { d.place.seed == 3L } }.toList()
        assertTrue(rest.none { it in seen })
        assertTrue(rest.containsAll(picks(30).map { it.item.name } - seen.toSet()))
    }

    @Test fun smallDecks() {
        assertNull(deck(Place(1), emptyList()).next())
        assertEquals(listOf("p1", "p1", "p1"), deck(Place(1), picks(1)).take(3))
    }

    private fun reel(d: Deck, waiting: String? = null, load: suspend (Pick) -> String? = { it.item.name }) =
        Reel(d, waiting, { it.startsWith("tall") }, load)
    private fun mixed(tall: Int, wide: Int) = (1..tall).map { pick("tall$it") } + (1..wide).map { pick("wide$it") }

    @Test fun portraitsGoInPairsAndNothingIsLost() = runBlocking {
        val r = reel(deck(Place(9), mixed(20, 20)))
        val shown = ArrayList<String>()
        var pairs = 0
        while (shown.size < 38) {
            val s = r.next()!!
            shown += s.pictures
            if (s.pictures.size == 2) { pairs++; assertTrue(s.pictures.all { it.startsWith("tall") }) }
        }
        assertEquals(shown.size, shown.toSet().size)
        assertTrue("$pairs pairs", pairs >= 6)
    }

    @Test fun aLonePortraitDoesNotWaitForever() = runBlocking {
        val r = reel(deck(Place(4), mixed(1, 30)))
        val shown = List(36) { r.next()!!.pictures } // a round and the few slides it may wait into the next one
        assertTrue(shown.count { it == listOf("tall1") } in 1..2)
        assertTrue(shown.all { it.size == 1 })
        assertEquals(listOf("tall1"), reel(deck(Place(4), mixed(1, 0))).next()!!.pictures)
    }

    @Test fun theWaitingPortraitSurvivesARestart() = runBlocking {
        val all = mixed(12, 12)
        val seen = ArrayList<String>()
        var place = Place(5)
        // the app is started anew for every slide
        while (seen.size < 22) {
            val s = reel(deck(place, all), place.waiting).next()!!
            seen += s.pictures
            place = s.place
        }
        assertEquals(seen.size, seen.toSet().size)
    }

    @Test fun brokenPicturesAreSkipped() = runBlocking {
        val r = reel(deck(Place(2), mixed(0, 10))) { p -> p.item.name.takeIf { it != "wide3" } }
        assertTrue(List(9) { r.next()!!.pictures[0] }.none { it == "wide3" })
        assertNull(reel(deck(Place(2), mixed(0, 10))) { null }.next())
    }

    @Test fun aSleepingNasLosesNothing() {
        val order = deck(Place(2), mixed(0, 10)).take(2)
        var asleep = true
        val r = reel(deck(Place(2), mixed(0, 10))) { if (asleep) throw NotNow() else it.item.name }
        repeat(3) { assertThrows(NotNow::class.java) { runBlocking { r.next() } } }
        asleep = false
        assertEquals(order, runBlocking { List(2) { r.next()!!.pictures[0] } })
    }

    @Test fun aSleepingNasDoesNotLoseTheWaitingPortrait() {
        var asleep = true
        val d = deck(Place(6), mixed(2, 0))
        val first = d.next()!!.item
        val r = reel(d, first.path) { if (asleep) throw NotNow() else it.item.name }
        assertThrows(NotNow::class.java) { runBlocking { r.next() } }
        asleep = false
        assertEquals(setOf("tall1", "tall2"), runBlocking { r.next()!!.pictures }.toSet())
    }
}
