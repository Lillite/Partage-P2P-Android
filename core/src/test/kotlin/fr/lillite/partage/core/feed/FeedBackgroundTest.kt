package fr.lillite.partage.core.feed

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.FeedPace
import fr.lillite.partage.core.FeedRhythm
import fr.lillite.partage.core.LiveFeed
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.RecentSource
import fr.lillite.partage.core.SearchHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** DG-31 to DG-33: the Flux reads its « En direct » sites in the background, politely. */
class FeedBackgroundTest {
    private class Fake(override val feedOrigin: FeedOrigin, override val name: String = feedOrigin.label, override val recentEveryMillis: Long = 40L, val fail: String? = null) : RecentSource {
        @Volatile var calls = 0
        override suspend fun recent(): List<SearchHit> {
            calls++
            fail?.let { throw IOException(it) }
            val hex = "%040x".format(feedOrigin.ordinal * 1000 + calls)
            return listOf(SearchHit("${feedOrigin.name} $calls", 10, "magnet:?xt=urn:btih:$hex", NetworkId.BITTORRENT, "t", ContentId.BtInfoHash(hex)))
        }
    }

    @Test fun onlyTheSiteOriginsTurnedOnAreReadAndOnlyInContinuousMode() {
        val on = setOf("SITES", "DHT", "PEERTUBE", "ARCHIVE")
        assertEquals(setOf(FeedOrigin.SITES, FeedOrigin.PEERTUBE, FeedOrigin.ARCHIVE), FeedBackground.wanted("continu", on))
        assertEquals("continu par défaut, même pour une valeur inconnue", setOf(FeedOrigin.SITES, FeedOrigin.PEERTUBE, FeedOrigin.ARCHIVE), FeedBackground.wanted("???", on))
        assertTrue(FeedBackground.wanted("ecran", on).isEmpty())
        assertTrue(FeedBackground.wanted("coupe", on).isEmpty())
        assertTrue("DHT et Kad viennent de nos nœuds, sans requête", FeedBackground.wanted("continu", setOf("DHT", "KAD")).isEmpty())
    }

    @Test fun pausedOfflineHeldOrWhileTheScreenReadsSlowerOnMobile() {
        fun f(mode: String = "continu", online: Boolean = true, mobile: Boolean = false, held: Boolean = false, screen: Boolean = false, poor: Boolean = false) =
            FeedBackground.factor(mode, online, mobile, held, screen, poor)
        assertEquals(1, f())
        assertEquals(3, f(mobile = true))
        assertEquals(2, f(poor = true))
        assertEquals(0, f(online = false))
        assertEquals("transferts en pause (Wi-Fi uniquement, chargeur, batterie)", 0, f(held = true))
        assertEquals("l'écran « En direct » lit à sa place", 0, f(screen = true))
        assertEquals(0, f(mode = "ecran"))
        assertEquals(0, f(mode = "coupe"))
    }

    @Test fun neverFasterThanTheSiteOwnRhythm() {
        val pub = Fake(FeedOrigin.SITES, recentEveryMillis = FeedRhythm.PUBLIC_MS)
        val acc = Fake(FeedOrigin.ACCOUNTS, recentEveryMillis = FeedRhythm.ACCOUNTS_MS)
        assertEquals(15 * 60_000L, FeedBackground.everyMillis(15, pub))
        assertEquals(15 * 60_000L, FeedBackground.everyMillis(1, pub))
        assertEquals(60 * 60_000L, FeedBackground.everyMillis(60, pub))
        assertEquals(30 * 60_000L, FeedBackground.everyMillis(15, acc))
    }

    @Test fun turningTheSitesOffKeepsTheScreenForDhtAndKad() {
        val list = listOf(Fake(FeedOrigin.SITES), Fake(FeedOrigin.ARCHIVE))
        assertEquals(2, FeedBackground.screenSources("continu", list).size)
        assertEquals(2, FeedBackground.screenSources("ecran", list).size)
        assertTrue(FeedBackground.screenSources("coupe", list).isEmpty())
    }

    @Test fun eachPublicOriginFillsTheFluxWithTheScreenClosed() = runBlocking {
        val sources = listOf(Fake(FeedOrigin.SITES), Fake(FeedOrigin.PEERTUBE), Fake(FeedOrigin.ARCHIVE))
        val feed = LiveFeed()
        val on = setOf("SITES", "PEERTUBE", "ARCHIVE")
        val flux = LiveFeedConnector(feed, { on })
        val active = MutableStateFlow(FeedBackground.factor("continu", online = true, mobile = false, held = false, screenOpen = false, poorLink = false))
        val want = FeedBackground.wanted("continu", on)
        val job = launch(Dispatchers.Default) { feed.poll(sources.filter { it.feedOrigin in want }, active) }
        withTimeout(5_000) { while (flux.latest().map { it.seen.first().sourceId }.toSet().size < 3) delay(10) }
        job.cancelAndJoin()
        for (o in listOf(FeedOrigin.SITES, FeedOrigin.PEERTUBE, FeedOrigin.ARCHIVE)) {
            assertTrue("$o remplit le Flux", flux.latest().any { it.seen.first().sourceId == LiveFeedConnector.sourceId(o) })
        }
    }

    @Test fun backoffDoublesAfterEachErrorAndSlowDownPausesAnHour() {
        var now = 1_000_000L
        val pace = FeedPace { now }
        val every = 15 * 60_000L
        assertTrue(pace.claim("s", every))
        assertFalse("pas deux lecteurs à la fois", pace.claim("s", every))
        assertEquals(every, pace.failed("s", every, "HTTP 500"))
        now += every; assertTrue(pace.claim("s", every))
        assertEquals(2 * every, pace.failed("s", every, "HTTP 500"))
        now += 2 * every; assertTrue(pace.claim("s", every))
        assertEquals(4 * every, pace.failed("s", every, "délai dépassé"))
        // a « slow down » answer: one hour at least
        now += 4 * every; assertTrue(pace.claim("s", every))
        val pause = pace.failed("s", every, "HTTP 429")
        assertTrue(pause >= FeedPace.SLOW_DOWN_MS)
        assertTrue(pace.wait("s", every) >= FeedPace.SLOW_DOWN_MS - 1)
        now += pause; assertTrue(pace.claim("s", every))
        pace.ok("s")
        assertEquals(0, pace.failures("s"))
        assertEquals("après un succès, le rythme normal", every, pace.wait("s", every))
        // never beyond the ceiling
        repeat(20) { pace.failed("t", every, "HTTP 500") }
        assertTrue(pace.wait("t", every) <= FeedPace.MAX_BACKOFF_MS)
        assertTrue(FeedPace.slowDown("HTTP 503 (site protégé contre les robots ou indisponible)"))
    }

    @Test fun theScreenAndTheBackgroundShareOnePace() = runBlocking {
        val src = Fake(FeedOrigin.SITES, recentEveryMillis = 60_000L)
        val feed = LiveFeed()
        val active = MutableStateFlow(1)
        val a = launch(Dispatchers.Default) { feed.poll(listOf(src), active) }
        val b = launch(Dispatchers.Default) { feed.poll(listOf(src), active) }
        delay(500)
        a.cancelAndJoin(); b.cancelAndJoin()
        assertEquals("un seul appel par rythme, même avec deux lecteurs", 1, src.calls)
    }

    @Test fun aFailingSiteIsAskedLessAndLess() = runBlocking {
        val src = Fake(FeedOrigin.SITES, recentEveryMillis = 30L, fail = "HTTP 500")
        val feed = LiveFeed()
        val job = launch(Dispatchers.Default) { feed.poll(listOf(src), MutableStateFlow(1)) }
        delay(600)
        job.cancelAndJoin()
        // calls near 0, 30, 90, 210, 450 ms (then 930): 5 at most in 600 ms (without backoff: 20)
        assertTrue("appels : ${src.calls}", src.calls in 2..5)
        assertTrue(feed.pace.failures(src.name) >= 2)
    }

    @Test fun receivedCountsAreNotLimitedByTheShownList() {
        val feed = LiveFeed(max = 2)
        feed.addAll(FeedOrigin.SITES, listOf(hit(1), hit(2), hit(3)))
        assertEquals(2, feed.items.value.size)
        assertEquals(3L, feed.received(FeedOrigin.SITES))
        assertEquals(0L, feed.received(FeedOrigin.DHT))
    }

    private fun hit(n: Int) = SearchHit("fichier $n", 1000, "magnet:?xt=urn:btih:%040x".format(n), NetworkId.BITTORRENT, "t", ContentId.BtInfoHash("%040x".format(n)))

    @Test fun eachSwitchSaysWhatItBroughtAndWhyItMayBeEmpty() {
        assertTrue(FeedBackground.status(FeedOrigin.DHT, 0L, "continu", 15).contains("arrêté"))
        assertTrue(FeedBackground.status(FeedOrigin.DHT, 0L, "continu", 15, dhtRunning = true).contains("cherche des nœuds"))
        assertTrue(FeedBackground.status(FeedOrigin.DHT, 12L, "continu", 15, true, 300, 40).contains("300 nom(s) aperçu(s), 40 torrent(s)"))
        assertTrue(FeedBackground.status(FeedOrigin.KAD, 0L, "continu", 15).contains("pare-feu"))
        assertTrue(FeedBackground.status(FeedOrigin.SITES, 5L, "continu", 15).let { it.startsWith("5 reçu(s)") && it.contains("même écran fermé") })
        assertTrue(FeedBackground.status(FeedOrigin.ARCHIVE, 0L, "ecran", 60).contains("toutes les 60 min"))
        assertTrue(FeedBackground.status(FeedOrigin.PEERTUBE, 0L, "coupe", 15).contains("coupée"))
        assertTrue(FeedBackground.status(FeedOrigin.ACCOUNTS, 0L, "continu", 15).contains("30 min"))
    }

    @Test fun kadAndTheServersSayTheirHourAndWhatHoldsThem() {
        val open = FeedBackground.NetworkView(perHour = 900, published = 40)
        FeedBackground.status(FeedOrigin.KAD, 2000L, "continu", 15, net = open).let {
            assertTrue(it, it.contains("900 dans l'heure"))
            assertTrue(it, it.contains("40 fichier(s) publié(s) chez nous"))
        }
        val walled = FeedBackground.NetworkView(perHour = 3, low = FeedBackground.Low.FIREWALLED)
        assertTrue(FeedBackground.status(FeedOrigin.KAD, 3L, "continu", 15, net = walled).contains("Bas : Kad derrière un pare-feu"))
        val ed2k = FeedBackground.NetworkView(perHour = 120, low = FeedBackground.Low.REFUSED)
        FeedBackground.status(FeedOrigin.ED2K, 500L, "continu", 15, net = ed2k).let {
            assertTrue(it, it.startsWith("500 reçu(s)"))
            assertTrue(it, it.contains("120 dans l'heure") && it.contains("refusé la moisson"))
        }
    }

    @Test fun theFirstReasonThatHoldsTheHarvestIsShown() {
        assertEquals(FeedBackground.Low.OFF, FeedBackground.lowReason(networkOn = false, harvestOn = false, held = FeedBackground.Low.MOBILE, kad = true, kadOpen = false))
        assertEquals(FeedBackground.Low.SETTING, FeedBackground.lowReason(networkOn = true, harvestOn = false, held = FeedBackground.Low.MOBILE, kad = true))
        assertEquals(FeedBackground.Low.MOBILE, FeedBackground.lowReason(networkOn = true, harvestOn = true, held = FeedBackground.Low.MOBILE, kad = true, kadOpen = false))
        assertEquals(FeedBackground.Low.FIREWALLED, FeedBackground.lowReason(networkOn = true, harvestOn = true, held = null, kad = true, kadOpen = false))
        assertEquals(null, FeedBackground.lowReason(networkOn = true, harvestOn = true, held = null, kad = true, kadOpen = true))
        assertEquals(FeedBackground.Low.REFUSED, FeedBackground.lowReason(networkOn = true, harvestOn = true, held = null, kad = false, serverConnected = false, serverRefused = true))
        assertEquals(FeedBackground.Low.NO_SERVER, FeedBackground.lowReason(networkOn = true, harvestOn = true, held = null, kad = false, serverConnected = false))
        assertEquals(null, FeedBackground.lowReason(networkOn = true, harvestOn = true, held = null, kad = false, kadOpen = false))
    }

    @Test fun eachReasonHasItsTextInBothLanguages() {
        FeedBackground.Low.entries.forEach { low -> assertTrue(low.name, fr.lillite.partage.core.i18n.Texts.get(low.key) != low.key) }
        assertTrue(FeedOrigin.ED2K.label.isNotBlank())
    }
}
