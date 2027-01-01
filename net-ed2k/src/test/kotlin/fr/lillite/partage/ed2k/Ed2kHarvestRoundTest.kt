package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.LIVE_FEED_MAX_VIA
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-139, RS-140, RS-149: varied words, a word for each server, the chosen servers only. */
class Ed2kHarvestRoundTest {
    private var now = 1_000_000_000L
    private var config = HarvestConfig(kad = false)
    private val rounds = mutableListOf<Map<String, String>>()
    private val tcpWords = mutableListOf<String>()
    private val udpWords = mutableListOf<String>()
    private val serverSeen = mutableListOf<SearchHit>()
    private var targets = listOf("s1", "s2", "s3")
    private var answering: (String) -> Boolean = { true }
    private var open = true
    private var connected: String? = "srv1"
    private var counter = 0
    private var hasMore = false
    private var morePages = 0
    private var moreAnswer: (() -> List<SearchHit>)? = null

    private fun hit(n: Int) =
        SearchHit("fichier $n.mkv", 1000L + n, "ed2k://|file|fichier $n.mkv|${1000 + n}|%032x|/".format(n), NetworkId.ED2K, "x", ContentId.Ed2kHash("%032x".format(n)))

    private fun harvest(
        words: HarvestWords = HarvestWords({ listOf("concert", "documentaire") }, 2026),
        answer: (Map<String, String>) -> Map<String, List<SearchHit>>? = { asked -> asked.keys.filter(answering).associateWith { listOf(hit(++counter)) } },
    ) = Ed2kHarvest(
        config = { config },
        words = words,
        kadSearch = { listOf(hit(9_000)) },
        notesName = { _, _ -> null },
        serverSearch = { w -> listOf(hit(5_000 + tcpWords.apply { add(w) }.size)) },
        globalSearch = { w -> listOf(hit(7_000 + udpWords.apply { add(w) }.size)) },
        serverMessages = { emptyList() },
        connectedServer = { connected },
        onKad = {},
        onServer = { serverSeen += it },
        pace = HarvestPace { now },
        clock = { now },
        roundTargets = { targets },
        round = { asked -> answer(asked.also { rounds += it }) },
        roundOpen = { open },
        knownServers = { targets + "srv1" },
        serverMore = { moreAnswer?.invoke() ?: listOf(hit(8_000 + ++morePages)) },
        serverHasMore = { hasMore },
    )

    private fun Ed2kHarvest.stepFor(ms: Long) = runBlocking {
        val end = now + ms
        while (now < end) {
            step()
            now += Ed2kHarvest.TICK_MS
        }
    }

    /** One whole turn of the list, from its first word. */
    private fun HarvestWords.turn(): List<String> {
        val first = next()
        return listOf(first) + (1..waiting).map { next() }
    }

    @Test fun rs139WordsAlsoComeFromNamesWithoutStopWordsNumbersOrHashes() {
        val w = HarvestWords({ emptyList() }, 2026)
        w.names = { listOf("The Matrix 1999 x264", "Matrix Reloaded", "Les Misérables 12345", "a".repeat(40)) }
        val all = w.turn()
        assertTrue(all.containsAll(listOf("matrix", "1999", "reloaded", "misérables")))
        assertTrue(listOf("the", "les", "12345", "a".repeat(40)).none { it in all })
        // the most frequent name word first
        assertTrue(all.indexOf("matrix") < all.indexOf("reloaded"))
    }

    @Test fun rs139ProductiveWordsComeFirstAndWordsThatBringNothingRest() {
        // RS-168 off: the order of RS-139 alone (the language words come between, see Ed2kHarvestLanguagesTest)
        val w = HarvestWords({ listOf("aaa", "bbb", "ccc") }, 2026).apply { languageTour = false }
        assertEquals(listOf("aaa", "bbb", "ccc"), w.turn().take(3))
        w.told("bbb", 10)
        w.told("ccc", 0)
        w.told("ccc", 0)
        w.told("aaa", 0)
        // turn 2: bbb (10 a search) first, the untried after, aaa (0 once) later, ccc (0 twice) rested
        val second = w.turn()
        assertEquals("bbb", second.first())
        assertTrue(second.indexOf("aaa") > second.indexOf("mp3"))
        assertFalse("ccc" in second)
        assertFalse("ccc" in w.turn())
        // every 4th turn the rested words are asked again, last
        assertEquals("ccc", w.turn().last())
        assertEquals(10.0, w.yieldOf("bbb")!!, 0.0)
        assertNull(w.yieldOf("mp3"))
    }

    @Test fun rs139OffKeepsTheListOfRs74InItsOrder() {
        val w = HarvestWords({ listOf("the", "aaa") }, 2026)
        w.varied = false
        w.languageTour = false
        w.names = { listOf("matrix reloaded") }
        w.told("aaa", 0)
        w.told("aaa", 0)
        val all = w.turn()
        assertEquals(listOf("the", "aaa", "mp3"), all.take(3))
        assertFalse("matrix" in all)
    }

    @Test fun rs139TheSettingReachesTheWordsFromTheKadLaneToo() {
        // the servers' harvest off: the Kad lane alone must still apply « varied words off »
        config = HarvestConfig(kad = true, servers = false, variedWords = false)
        val w = HarvestWords({ listOf("aaa") }, 2026)
        harvest(w).stepFor(Ed2kHarvest.TICK_MS)
        assertFalse(w.varied)
    }

    @Test fun rs139AFileSeenTwiceIsFreshOnce() {
        val seen = SeenHashes()
        assertTrue(seen.add(hit(1)))
        assertFalse(seen.add(hit(1)))
        assertTrue(seen.add(hit(2)))
        assertEquals(2, seen.size)
    }

    @Test fun rs139TheSeenTableNeverGrowsItForgetsWhenThreeQuartersFull() {
        val seen = SeenHashes(64)
        (1..48).forEach { assertTrue(seen.add(hit(it))) }
        assertEquals(48, seen.size)
        // the 49th empties the table first: the memory stays 64 keys
        assertTrue(seen.add(hit(49)))
        assertEquals(1, seen.size)
        assertTrue(seen.add(hit(1)))
    }

    @Test fun rs139TheSameFileFromSeveralServersIsOneFreshFileForItsWord() {
        // one word for the two chosen servers, both send the same file
        config = HarvestConfig(kad = false, serverRound = false, chosenServers = setOf("s1", "s2"))
        connected = null
        val w = HarvestWords({ listOf("concert") }, 2026)
        harvest(w) { asked -> asked.keys.associateWith { listOf(hit(7)) } }.stepFor(Ed2kHarvest.TICK_MS)
        assertEquals(setOf("concert"), rounds.single().values.toSet())
        assertEquals(1.0, w.yieldOf("concert")!!, 0.0)
        assertEquals(1, serverSeen.size)
    }

    @Test fun rs147AFileFromSeveralServersNamesThemAllAndEachFileItsServer() {
        config = HarvestConfig(kad = false, serverRound = false, chosenServers = setOf("s1", "s2", "s3"))
        connected = null
        harvest(HarvestWords({ listOf("concert") }, 2026)) { asked ->
            mapOf("s1" to listOf(hit(7), hit(8)), "s2" to listOf(hit(7)), "s3" to emptyList())
        }.stepFor(Ed2kHarvest.TICK_MS)
        val by = serverSeen.associate { it.link to it.via.toSet() }
        assertEquals(setOf("s1", "s2"), by.getValue(hit(7).link))
        assertEquals(setOf("s1"), by.getValue(hit(8).link))
    }

    @Test fun rs147AFileFromTheConnectedServerNamesIt() {
        config = HarvestConfig(kad = false, chosenServers = setOf("srv1"))
        harvest().stepFor(4 * 60_000L)
        assertTrue(tcpWords.isNotEmpty())
        val tcp = serverSeen.filter { it.link.contains("|%032x|".format(5_001)) }
        assertTrue(tcp.isNotEmpty())
        assertTrue(tcp.all { it.via == listOf("srv1") })
    }

    @Test fun rs146AWordWhoseServerHasMoreGetsItsNextPagesFourAtMostThenANewWord() {
        config = HarvestConfig(kad = false, chosenServers = setOf("srv1"))
        hasMore = true
        // one TCP search a minute: the first word, then its next 4 pages, then a new word
        harvest().stepFor(5 * 60_000L + Ed2kHarvest.TICK_MS)
        assertEquals(Ed2kHarvest.MORE_PAGES, morePages)
        assertEquals(2, tcpWords.size)
        // the pages come from the same server and are named by it
        assertTrue(serverSeen.filter { it.link.contains("|%032x|".format(8_001)) }.all { it.via == listOf("srv1") })
    }

    @Test fun rs146NoNextPageWhenTheServerHasNoMoreOrTheSettingIsOff() {
        config = HarvestConfig(kad = false, chosenServers = setOf("srv1"))
        harvest().stepFor(3 * 60_000L)
        assertEquals(0, morePages)
        hasMore = true
        config = HarvestConfig(kad = false, chosenServers = setOf("srv1"), serverMore = false)
        tcpWords.clear()
        harvest().stepFor(3 * 60_000L)
        assertEquals(0, morePages)
        assertTrue(tcpWords.size >= 2)
    }

    @Test fun rs146ANextPageUnansweredStopsThePagesNeverTheServer() {
        config = HarvestConfig(kad = false, chosenServers = setOf("srv1"))
        hasMore = true
        moreAnswer = { Ed2kHarvest.NO_ANSWER }
        val h = harvest()
        h.stepFor(3 * 60_000L)
        // the first word, its unanswered next page, then a new word on the same server (not muted)
        assertEquals(2, tcpWords.size)
        assertEquals(0L, h.serverYields.rows().count { it.refusal == ServerYields.Refusal.MUTE }.toLong())
    }

    @Test fun rs146AnotherServerStartsWithANewWord() {
        config = HarvestConfig(kad = false)
        hasMore = true
        targets = listOf("s1", "srv2")
        val h = harvest()
        h.stepFor(60_000L)
        // srv1 no longer chosen, then (past the watch of a server lost just after a harvest search) srv2 connected
        config = HarvestConfig(kad = false, chosenServers = setOf("srv2"))
        h.stepFor(Ed2kHarvest.WATCH_MS + Ed2kHarvest.TICK_MS)
        connected = "srv2"
        tcpWords.clear()
        h.stepFor(60_000L)
        assertEquals(0, morePages)
        assertEquals(1, tcpWords.size)
    }

    @Test fun rs147AServerIsNamedOnceAndTwentyAtMost() {
        var h = hit(1)
        repeat(LIVE_FEED_MAX_VIA + 5) { h = viaAdded(viaAdded(h, "s$it"), "s$it") }
        assertEquals(LIVE_FEED_MAX_VIA, h.via.size)
        assertEquals(h.via.distinct(), h.via)
    }

    @Test fun rs140EachServerGetsItsOwnWordAndOneSearchEvery3MinutesAtMost() {
        val h = harvest()
        h.stepFor(9 * 60_000L)
        assertEquals(3, rounds.size)
        rounds.forEach { r ->
            assertEquals(targets.toSet(), r.keys)
            assertEquals(3, r.values.toSet().size)
        }
        // 3 words a round instead of 1
        assertEquals(9, rounds.flatMap { it.values }.toSet().size)
        assertTrue(serverSeen.all { it.origin == Ed2kHarvest.SERVER_HARVEST })
        // one search counted a round, as the global search before
        assertEquals(3L, h.status().serverSearches - tcpWords.size)
        assertTrue(udpWords.isEmpty())
    }

    @Test fun rs140OffIsTheGlobalSearchOfRs76() {
        config = HarvestConfig(kad = false, serverRound = false)
        val h = harvest()
        h.stepFor(60_000L)
        assertTrue(rounds.isEmpty())
        assertEquals(1, udpWords.size)
        assertEquals(1L + tcpWords.size, h.status().serverSearches)
    }

    @Test fun rs140AServerSilentFiveRoundsInARowLeavesTheRoundForADay() {
        answering = { it != "s3" }
        val h = harvest()
        h.stepFor(HarvestRound.SILENT_ROUNDS * HarvestPace.UDP_GAP_MS)
        assertEquals(HarvestRound.SILENT_ROUNDS, rounds.size)
        assertTrue(rounds.all { "s3" in it })
        h.stepFor(2 * HarvestPace.UDP_GAP_MS)
        assertTrue(rounds.drop(HarvestRound.SILENT_ROUNDS).none { "s3" in it })
        assertEquals(1, h.serverRound.resting)
        now += HarvestRound.REST_MS
        rounds.clear()
        h.stepFor(HarvestPace.UDP_GAP_MS)
        assertTrue("s3" in rounds.first())
    }

    @Test fun rs140OneAnswerBetweenSilencesStartsTheCountAgain() {
        var round = 0
        answering = { it != "s3" || round == HarvestRound.SILENT_ROUNDS }
        val h = harvest { asked -> (++round).let { asked.keys.filter(answering).associateWith { listOf(hit(++counter)) } } }
        h.stepFor((2 * HarvestRound.SILENT_ROUNDS - 1) * HarvestPace.UDP_GAP_MS)
        // 4 silences, 1 answer, 4 silences: never 5 in a row
        assertEquals(2 * HarvestRound.SILENT_ROUNDS - 1, rounds.size)
        assertTrue(rounds.all { "s3" in it })
        assertEquals(0, h.serverRound.resting)
    }

    @Test fun rs140AServerThatAnswersWithNothingKeptIsNotSilent() {
        val r = HarvestRound({ now })
        repeat(HarvestRound.SILENT_ROUNDS) { r.answered(listOf("s1"), setOf("s1")) }
        assertEquals(0, r.resting)
    }

    @Test fun rs140AServerAskedLessThan3MinutesAgoIsNeverAskedAgainEvenAfterARestart() {
        val r = HarvestRound({ now })
        r.sent(listOf("s1"))
        now += HarvestPace.UDP_GAP_MS - 1
        assertEquals(listOf("s2"), r.targets(listOf("s1", "s2"), emptySet()))
        now += 1
        assertEquals(listOf("s1", "s2"), r.targets(listOf("s1", "s2"), emptySet()))
    }

    @Test fun rs140NoWordIsDrawnWhileNoRoundCanGoOut() {
        open = false
        connected = null
        val w = HarvestWords({ listOf("concert") }, 2026)
        harvest(w).stepFor(10 * 60_000L)
        assertTrue(rounds.isEmpty())
        // the list was never read: its first word is still the first
        assertEquals("concert", w.next())
    }

    @Test fun rs149OnlyTheChosenServersAreAskedTcpIncluded() {
        config = HarvestConfig(kad = false, chosenServers = setOf("s2"))
        val h = harvest()
        h.stepFor(6 * 60_000L)
        assertTrue(rounds.isNotEmpty())
        assertTrue(rounds.all { it.keys == setOf("s2") })
        // the connected server « srv1 » is not chosen: no TCP harvest on it
        assertTrue(tcpWords.isEmpty())
        config = HarvestConfig(kad = false, chosenServers = setOf("srv1"))
        rounds.clear()
        h.stepFor(4 * 60_000L)
        assertTrue(tcpWords.isNotEmpty())
        // the chosen server is not one of the UDP list now: no UDP round
        assertTrue(rounds.isEmpty())
    }

    @Test fun rs149ChosenServersAllGoneFromTheListMeansEveryServer() {
        config = HarvestConfig(kad = false, chosenServers = setOf("gone:1"))
        val h = harvest()
        h.stepFor(60_000L)
        assertEquals(targets.toSet(), rounds.single().keys)
        assertTrue(tcpWords.isNotEmpty())
        assertEquals(setOf("s1"), HarvestRound.effective(listOf("s1"), setOf("s1", "gone:1")))
    }
}
