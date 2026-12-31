package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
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
    private val serverSeen = mutableListOf<SearchHit>()
    private var targets = listOf("s1", "s2", "s3")
    private var answering: (String) -> Boolean = { true }
    private var counter = 0

    private fun hit(n: Int) =
        SearchHit("fichier $n.mkv", 1000L + n, "ed2k://|file|fichier $n.mkv|${1000 + n}|%032x|/".format(n), NetworkId.ED2K, "x", ContentId.Ed2kHash("%032x".format(n)))

    private fun harvest(words: HarvestWords = HarvestWords({ listOf("concert", "documentaire") }, 2026)) = Ed2kHarvest(
        config = { config },
        words = words,
        kadSearch = { null },
        notesName = { _, _ -> null },
        serverSearch = { w -> listOf(hit(5_000 + tcpWords.apply { add(w) }.size)) },
        globalSearch = { error("the round is used") },
        serverMessages = { emptyList() },
        connectedServer = { "srv1" },
        onKad = {},
        onServer = { serverSeen += it },
        pace = HarvestPace { now },
        clock = { now },
        roundTargets = { targets },
        round = { asked ->
            rounds += asked
            asked.keys.filter(answering).associateWith { listOf(hit(++counter)) }
        },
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
        val w = HarvestWords({ listOf("aaa", "bbb", "ccc") }, 2026)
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
        w.names = { listOf("matrix reloaded") }
        w.told("aaa", 0)
        w.told("aaa", 0)
        val all = w.turn()
        assertEquals(listOf("the", "aaa", "mp3"), all.take(3))
        assertFalse("matrix" in all)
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

    @Test fun rs139TheHarvestTellsEachWordHowManyFreshFilesItBrought() {
        val w = HarvestWords({ listOf("concert") }, 2026)
        val h = harvest(w)
        // the same file from every server: fresh once
        counter = 0
        val same = Ed2kHarvest(
            config = { config }, words = w, kadSearch = { null }, notesName = { _, _ -> null },
            serverSearch = { null }, globalSearch = { null }, serverMessages = { emptyList() }, connectedServer = { null },
            onKad = {}, onServer = {}, pace = HarvestPace { now }, clock = { now },
            roundTargets = { targets }, round = { asked -> asked.keys.associateWith { listOf(hit(7)) } },
        )
        config = HarvestConfig(kad = false, serverRound = false)
        same.stepFor(Ed2kHarvest.TICK_MS)
        assertEquals(1.0, w.yieldOf("concert")!!, 0.0)
        assertTrue(h.seen.size == 0)
    }

    @Test fun rs140EachServerGetsItsOwnWordAndOneSearchEvery3MinutesAtMost() {
        val h = harvest()
        h.stepFor(9 * 60_000L)
        assertEquals(3, rounds.size)
        rounds.forEach { r ->
            assertEquals(targets.toSet(), r.keys)
            assertEquals(3, r.values.toSet().size)
        }
        // 3 words a round instead of 1, never the same word twice in a row of the list
        assertEquals(9, rounds.flatMap { it.values }.toSet().size)
        assertTrue(serverSeen.filter { it.title.startsWith("fichier") && it.size < 5_000 }.all { it.origin == Ed2kHarvest.SERVER_HARVEST })
        assertEquals(9L, h.status().serverSearches - tcpWords.size)
    }

    @Test fun rs140OffGivesTheSameWordToEveryServerAsTheGlobalSearch() {
        config = HarvestConfig(kad = false, serverRound = false)
        val h = harvest()
        h.stepFor(60_000L)
        assertEquals(1, rounds.size)
        assertEquals(1, rounds.single().values.toSet().size)
        // three answers of one word: one search counted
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
        // a server that answers once is never left out for its silences before
        assertTrue(rounds.all { "s1" in it })
        now += HarvestRound.REST_MS
        rounds.clear()
        h.stepFor(HarvestPace.UDP_GAP_MS)
        assertTrue("s3" in rounds.first())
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
        // no chosen server in the list: no UDP round at all
        assertTrue(rounds.isEmpty())
    }

    @Test fun rs140NoRoundWhileTheUserSearchesOrTheGlobalSearchIsOff() {
        val h = Ed2kHarvest(
            config = { config }, words = HarvestWords(year = 2026), kadSearch = { null }, notesName = { _, _ -> null },
            serverSearch = { null }, globalSearch = { null }, serverMessages = { emptyList() }, connectedServer = { null },
            onKad = {}, onServer = { serverSeen += it }, pace = HarvestPace { now }, clock = { now },
            roundTargets = { targets }, round = { asked -> null.also { rounds += asked } },
        )
        h.stepFor(10_000L)
        // refused: tried again at the next look (not 3 min later), no server marked silent
        assertTrue(rounds.size > 1)
        assertEquals(0, h.serverRound.resting)
        assertTrue(serverSeen.isEmpty())
    }
}
