package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-73 to RS-78, RS-81: the eMule side of the live feed, with fake networks and a fake clock. */
class Ed2kHarvestTest {
    private var now = 1_000_000_000L
    private var config = HarvestConfig()
    private val kadWords = mutableListOf<String>()
    private val serverWords = mutableListOf<String>()
    private val udpWords = mutableListOf<String>()
    private val kadSeen = mutableListOf<SearchHit>()
    private val serverSeen = mutableListOf<SearchHit>()
    private val messages = mutableListOf<String>()
    private var server: String? = "srv1"
    private var serverAnswers = true
    private var names = mutableMapOf<String, String>()

    private fun hit(n: Int, net: NetworkId = NetworkId.KAD) =
        SearchHit("fichier $n.mkv", 1000L + n, "ed2k://|file|fichier $n.mkv|${1000 + n}|%032x|/".format(n), net, "x", ContentId.Ed2kHash("%032x".format(n)))

    private fun harvest(words: HarvestWords = HarvestWords({ listOf("concert", "documentaire") }, 2026)) = Ed2kHarvest(
        config = { config },
        words = words,
        kadSearch = { w -> listOf(hit(kadWords.apply { add(w) }.size)) },
        notesName = { md4, _ -> names[md4] },
        serverSearch = { w ->
            serverWords += w
            if (serverAnswers) listOf(hit(100 + serverWords.size, NetworkId.ED2K)) else Ed2kHarvest.NO_ANSWER
        },
        globalSearch = { w -> listOf(hit(200 + udpWords.apply { add(w) }.size, NetworkId.ED2K)) },
        serverMessages = { messages.toList() },
        connectedServer = { server },
        onKad = { kadSeen += it },
        onServer = { serverSeen += it },
        pace = HarvestPace { now },
        clock = { now },
    )

    private fun Ed2kHarvest.stepFor(ms: Long) = runBlocking {
        val end = now + ms
        while (now < end) {
            step()
            now += Ed2kHarvest.TICK_MS
        }
    }

    @Test fun kadAsksOneWordEvery20sAtMostSoNoNodeGetsMoreThan3AMinute() {
        val h = harvest()
        h.stepFor(10 * 60_000L)
        // 10 minutes: 30 searches, never 2 within 20 s
        assertEquals(30, kadWords.size)
        assertTrue(60_000L / HarvestPace.KAD_GAP_MS <= 3)
        assertTrue(kadSeen.all { it.origin == Ed2kHarvest.KAD_HARVEST })
        assertEquals(30L, h.status().kadSearches)
    }

    @Test fun wordsComeFromTheIndexFirstThenFixedWordsAndYearsOf3BytesAtLeast() {
        // RS-168 off: the list of RS-74 alone (the language words come between, see Ed2kHarvestLanguagesTest)
        val w = HarvestWords({ listOf("Concert", "ab", "documentaire", "concert") }, 2026).apply { languageTour = false }
        val first = (1..4).map { w.next() }
        assertEquals(listOf("concert", "documentaire", "mp3", "flac"), first)
        val all = first + (1..HarvestWords.FIXED.size + HarvestWords.YEARS).map { w.next() }
        assertTrue("ab" !in all)
        assertTrue("2026" in all && "1996" in all)
        assertTrue(all.all { it.toByteArray().size >= HarvestWords.MIN_BYTES })
    }

    @Test fun aSearchOfTheUserPausesTheHarvestForAMinute() {
        val h = harvest()
        h.userKadAnswers(listOf(hit(1)))
        h.stepFor(58_000L)
        assertEquals(0, kadWords.size)
        assertEquals(0, serverWords.size)
        h.stepFor(4_000L)
        assertEquals(1, kadWords.size)
        assertEquals(Ed2kHarvest.KAD_SEARCHED, kadSeen.first().origin)
    }

    @Test fun theUserSearchAnswersGoToTheFeedWithTheirOrigin() {
        val h = harvest()
        h.userServerAnswers(listOf(hit(5, NetworkId.ED2K), hit(6, NetworkId.ED2K)))
        assertEquals(listOf(Ed2kHarvest.SERVER_SEARCHED, Ed2kHarvest.SERVER_SEARCHED), serverSeen.map { it.origin })
    }

    @Test fun serversGetOneTcpSearchAMinuteAndOneUdpSearchEvery3Minutes() {
        val h = harvest()
        h.stepFor(9 * 60_000L)
        assertEquals(9, serverWords.size)
        assertEquals(3, udpWords.size)
        assertTrue(serverSeen.all { it.origin == Ed2kHarvest.SERVER_HARVEST })
    }

    @Test fun noTcpSearchWithoutALoggedInServer() {
        server = null
        val h = harvest()
        h.stepFor(5 * 60_000L)
        assertEquals(0, serverWords.size)
        assertEquals(2, udpWords.size)
    }

    @Test fun aServerThatComplainsStopsTheServerHarvestUntilTheNextLaunch() {
        val h = harvest()
        h.stepFor(2_000L)
        assertEquals(1, serverWords.size)
        messages += "Warning: you are flooding the server, slow down"
        h.stepFor(10 * 60_000L)
        assertEquals(1, serverWords.size)
        assertTrue(h.serverRefused!!.contains("flooding"))
        // Kad goes on
        assertTrue(kadWords.size > 20)
    }

    @Test fun theServerLostRightAfterAHarvestSearchCountsAsARefusal() {
        val h = harvest()
        h.stepFor(2_000L)
        server = "srv2"
        h.stepFor(2_000L)
        assertTrue(h.serverRefused!!.contains("srv1"))
        h.stepFor(5 * 60_000L)
        assertEquals(1, serverWords.size)
    }

    @Test fun aMessageWithoutComplaintAndALaterDisconnectionStopNothing() {
        val h = harvest()
        h.stepFor(2_000L)
        messages += "Welcome to the server, version 17.15"
        // no more harvest search: the server lost more than a minute after the last one is not a refusal
        config = HarvestConfig(servers = false)
        h.stepFor(62_000L)
        server = "srv2"
        h.stepFor(2_000L)
        assertNull(h.serverRefused)
        assertFalse(ServerRefusal.isRefusal("Bienvenue, 1 200 000 fichiers"))
        assertTrue(ServerRefusal.isRefusal("Trop de recherches, vous êtes banni"))
    }

    @Test fun aComplaintIsSeenEvenWhenTheListOfMessagesIsFull() {
        messages += (1..50).map { "message $it" }
        val h = harvest()
        h.stepFor(2_000L)
        messages.removeAt(0)
        messages += "Too many searches, you will be banned"
        h.stepFor(2_000L)
        assertTrue(h.serverRefused!!.contains("banned"))
        assertEquals(listOf("c"), ServerRefusal.newMessages(listOf("a", "b"), listOf("b", "c")))
        assertEquals(listOf("x"), ServerRefusal.newMessages(listOf("a"), listOf("x")))
    }

    @Test fun settingsAndHeldStateStopEachPart() {
        config = HarvestConfig(kad = false)
        val h = harvest()
        h.stepFor(2 * 60_000L)
        assertEquals(0, kadWords.size)
        assertEquals(2, serverWords.size)
        config = HarvestConfig(servers = false)
        h.stepFor(2 * 60_000L)
        assertEquals(2, serverWords.size)
        assertTrue(kadWords.isNotEmpty())
        val before = kadWords.size
        config = HarvestConfig(held = true)
        h.stepFor(5 * 60_000L)
        assertEquals(before, kadWords.size)
        assertEquals(2, serverWords.size)
    }

    @Test fun unnamedSourcesPublishedAtOurNodeAreNamedByTheirNotes() {
        val h = harvest()
        config = HarvestConfig(servers = false)
        val md4 = "%032x".format(77)
        names[md4] = "Concert enregistré.mp3"
        h.node.sourcePublished(md4.uppercase(), 4_000_000L)
        h.node.sourcePublished("%032x".format(78), 5_000L)
        // the same hash again is not asked twice
        h.node.sourcePublished(md4, 4_000_000L)
        assertEquals(2, h.unnamed.size)
        h.stepFor(2_000L)
        val named = kadSeen.single { it.origin == Ed2kHarvest.KAD_NAMED }
        assertEquals("Concert enregistré.mp3", named.title)
        assertEquals(4_000_000L, named.size)
        assertEquals(ContentId.Ed2kHash(md4), named.id)
        assertTrue(named.link.startsWith("ed2k://|file|"))
        // the next one only 30 s later
        h.stepFor(26_000L)
        assertEquals(1, h.unnamed.size)
        h.stepFor(4_000L)
        assertEquals(0, h.unnamed.size)
        assertEquals(1L, h.status().unnamedNamed)
        assertEquals(2L, h.status().unnamedReceived)
    }

    @Test fun aNotePublishedAtOurNodeNamesItsFileAtOnce() {
        val h = harvest()
        val md4 = "%032x".format(9)
        h.node.sourcePublished(md4, 123_456L)
        h.node.notePublished(md4, 0L, "Documentaire.mkv")
        assertEquals(0, h.unnamed.size)
        val note = kadSeen.single()
        assertEquals(Ed2kHarvest.KAD_NOTE, note.origin)
        assertEquals(123_456L, note.size)
        // without a size known anywhere, nothing is shown (an ed2k link needs it)
        h.node.notePublished("%032x".format(10), 0L, "Inconnu.avi")
        assertEquals(1, kadSeen.size)
    }

    @Test fun publicationsAtOurNodeAreCountedWithinTheHour() {
        val h = harvest()
        h.node.keywordPublished()
        h.node.sourcePublished("%032x".format(1), 10L)
        h.node.notePublished("%032x".format(1), 10L, "a.mp3")
        assertEquals(3L, h.status().publishedLastHour)
        now += 61 * 60_000L
        assertEquals(0L, h.status().publishedLastHour)
    }

    @Test fun theOldestUnnamedHashesGoPastTheLimit() {
        val u = UnnamedHashes(max = 3)
        for (i in 1..5) u.add("%032x".format(i), 10L)
        assertEquals(3, u.size)
        assertEquals("%032x".format(3), u.next()!!.first)
        assertFalse(u.add("%032x".format(5), 10L))
        assertFalse(u.add("%032x".format(6), 0L))
    }

    @Test fun aBusyKadOrServerIsTriedAgainAtTheNextStep() = runBlocking<Unit> {
        var busy = true
        val h = Ed2kHarvest(
            config = { config }, words = HarvestWords(year = 2026),
            kadSearch = { w -> if (busy) null else emptyList<SearchHit>().also { kadWords += w } },
            notesName = { _, _ -> null }, serverSearch = { null }, globalSearch = { null },
            serverMessages = { emptyList() }, connectedServer = { null }, onKad = {}, onServer = {},
            pace = HarvestPace { now }, clock = { now },
        )
        h.step()
        busy = false
        now += Ed2kHarvest.TICK_MS
        h.step()
        assertEquals(1, kadWords.size)
    }

    /** RS-74: a Kad search waiting 40 s for its answers no longer stretches the gap (14 searches in 15 min on the bench). */
    @Test fun slowKadSearchesStillStartEvery20sTwoAtMostAndLeaveTheServersFree() = runTest {
        val started = mutableListOf<Long>()
        var inFlight = 0
        var most = 0
        val h = Ed2kHarvest(
            config = { HarvestConfig() }, words = HarvestWords(year = 2026),
            kadSearch = { w ->
                started += currentTime
                inFlight++
                most = maxOf(most, inFlight)
                delay(40_000)
                inFlight--
                listOf(hit(started.size)).also { kadWords += w }
            },
            notesName = { _, _ -> null },
            serverSearch = { w ->
                serverWords += w
                emptyList()
            },
            globalSearch = { emptyList() },
            serverMessages = { emptyList() }, connectedServer = { "srv1" }, onKad = { kadSeen += it }, onServer = {},
            pace = HarvestPace { currentTime }, clock = { currentTime },
        )
        val job = launch { h.run() }
        advanceTimeBy(15 * 60_000L)
        job.cancel()
        // 15 minutes: one start every 20 s (45), never two within 20 s, two waiting at most
        assertEquals(45, started.size)
        assertTrue(started.zipWithNext().all { (a, b) -> b - a >= HarvestPace.KAD_GAP_MS })
        assertEquals(2, most)
        // the servers kept their own pace: one TCP search a minute
        assertEquals(15, serverWords.size)
        assertEquals(kadWords.size.toLong(), h.status().kadSearches)
    }

    private fun slowHarvest(searchMs: Long, started: MutableList<Long>, most: IntArray, inFlightMax: Int = 2, fail: (Int) -> Boolean = { false }, clock: () -> Long) =
        Ed2kHarvest(
            config = { HarvestConfig(servers = false) }, words = HarvestWords(year = 2026),
            kadSearch = { w ->
                started += clock()
                most[1]++
                most[0] = maxOf(most[0], most[1])
                try {
                    delay(searchMs)
                    check(!fail(started.size)) { "panne" }
                    listOf(hit(started.size)).also { kadWords += w }
                } finally {
                    most[1]--
                }
            },
            notesName = { _, _ -> null }, serverSearch = { null }, globalSearch = { null },
            serverMessages = { emptyList() }, connectedServer = { null }, onKad = {}, onServer = {},
            pace = HarvestPace(clock), clock = clock, kadInFlightMax = { inFlightMax },
        )

    /** RS-74: searches longer than two gaps: never more than 2 at once, the next start waits for a free one. */
    @Test fun noMoreThanTwoKadSearchesWaitAtOnce() = runTest {
        val started = mutableListOf<Long>()
        val most = IntArray(2)
        val h = slowHarvest(70_000, started, most) { currentTime }
        val job = launch { h.run() }
        advanceTimeBy(5 * 60_000L)
        job.cancel()
        assertEquals(2, most[0])
        // 0 and 20 s start; the third waits for the first to end (70 s), not 40 s
        assertEquals(0L, started[0])
        assertEquals(20_000L, started[1])
        assertTrue(started[2] >= 70_000L)
    }

    /** RS-74: with 3 Kad slots or fewer (eMule profiles with 3), the harvest keeps one search, as before. */
    @Test fun withFewSlotsTheHarvestKeepsOneKadSearch() = runTest {
        val started = mutableListOf<Long>()
        val most = IntArray(2)
        val h = slowHarvest(40_000, started, most, inFlightMax = 5 - 3 - 1) { currentTime }
        val job = launch { h.run() }
        advanceTimeBy(5 * 60_000L)
        job.cancel()
        assertEquals(1, most[0])
    }

    /** RS-74: a Kad search that fails ends neither the harvest nor the app: the next words are still searched. */
    @Test fun aFailingKadSearchStopsNothingElse() = runTest {
        val started = mutableListOf<Long>()
        val most = IntArray(2)
        val h = slowHarvest(1_000, started, most, fail = { it == 1 }) { currentTime }
        val job = launch { h.run() }
        advanceTimeBy(2 * 60_000L)
        job.cancel()
        assertEquals(6, started.size)
        assertEquals(5, kadWords.size)
    }

    @Test fun anotherServerIsHarvestedAfterAMuteOne() {
        serverAnswers = false
        val h = harvest()
        h.stepFor(2_000L)
        serverAnswers = true
        server = "srv2"
        h.stepFor(62_000L)
        // srv1 once (mute), then srv2 at once and a minute later
        assertEquals(3, serverWords.size)
    }

    @Test fun aMuteServerStopsTheTcpHarvestOnlyAndOnlyOnce() {
        serverAnswers = false
        val h = harvest()
        h.stepFor(5 * 60_000L)
        assertEquals(1, serverWords.size)
        assertEquals(2, udpWords.size)
        assertTrue(h.status().serverRefused!!.contains("muet"))
        // the UDP search goes on: only a refusal stops it
        assertNull(h.serverRefused)
    }

    @Test fun refusalsAreWholeWordsOnly() {
        listOf("You are banned", "Vous êtes banni", "Flooding detected", "Limit reached, slow down", "Trop de recherches", "kicked: abuse")
            .forEach { assertTrue(it, ServerRefusal.isRefusal(it)) }
        listOf("Welcome to the band", "Urban legends server", "Unlimited searches", "Soft limit 300 files", "Bienvenue", "Nouvelle bannière du serveur")
            .forEach { assertFalse(it, ServerRefusal.isRefusal(it)) }
    }

    @Test fun notesAreShownOnlyWhileTheKadHarvestRuns() {
        config = HarvestConfig(kad = false)
        val h = harvest()
        h.node.sourcePublished("%032x".format(3), 500L)
        h.node.notePublished("%032x".format(3), 500L, "Film.mkv")
        assertTrue(kadSeen.isEmpty())
        assertEquals(2L, h.status().publishedLastHour)
        // a note for a hash that never waited counts as published, not as named
        config = HarvestConfig()
        h.node.notePublished("%032x".format(4), 900L, "Autre.mkv")
        assertEquals(0L, h.status().unnamedNamed)
        assertEquals(1, kadSeen.size)
        // its source published later is not asked again
        assertFalse(h.unnamed.add("%032x".format(4), 900L))
    }

    @Test fun udpAnswersAreSortedByTheWordsOfTheirSearch() {
        assertTrue(Ed2kHarvest.matchesAll("Été 2026", "Concert.ete.2026.mkv"))
        assertTrue(Ed2kHarvest.matchesAll("film -cam", "Le film en DVD"))
        // operators and hash searches: nothing is left out
        assertTrue(Ed2kHarvest.matchesAll("film OR dvd", "film.avi"))
        assertTrue(Ed2kHarvest.matchesAll("film NOT cam", "film.avi"))
        assertTrue(Ed2kHarvest.matchesAll("related::0123456789abcdef0123456789abcdef", "x.avi"))
        assertFalse(Ed2kHarvest.matchesAll("mkv", "Concert.avi"))
    }
}
