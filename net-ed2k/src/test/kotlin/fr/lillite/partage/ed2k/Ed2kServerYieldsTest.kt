package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-150: what each server brings the harvest; RS-145: the most productive words. */
class Ed2kServerYieldsTest {
    private var now = 1_000_000_000L
    private var config = HarvestConfig(kad = false)
    private var refusal: List<String> = emptyList()

    private fun hit(n: Int) =
        SearchHit("fichier $n.mkv", 1000L + n, "ed2k://|file|fichier $n.mkv|${1000 + n}|%032x|/".format(n), NetworkId.ED2K, "x", ContentId.Ed2kHash("%032x".format(n)))

    private val words = HarvestWords({ listOf("concert", "documentaire", "opera") }, 2026)
    private var connected: String? = "srv1"

    private fun harvest(answer: (Map<String, String>) -> Map<String, List<SearchHit>>?, tcp: (String) -> List<SearchHit>? = { emptyList() }) = Ed2kHarvest(
        config = { config },
        words = words,
        kadSearch = { emptyList() },
        notesName = { _, _ -> null },
        serverSearch = tcp,
        globalSearch = { emptyList() },
        serverMessages = { refusal },
        connectedServer = { connected },
        onKad = {},
        onServer = {},
        pace = HarvestPace { now },
        clock = { now },
        roundTargets = { listOf("s1", "s2", "s3") },
        round = answer,
        roundOpen = { true },
        knownServers = { listOf("s1", "s2", "s3", "srv1") },
    )

    private fun Ed2kHarvest.stepFor(ms: Long) = runBlocking {
        val end = now + ms
        while (now < end) {
            step()
            now += Ed2kHarvest.TICK_MS
        }
    }

    @Test fun rs150EachServerHasItsFilesInTheHourAndInAllAndItsShareOfNewOnes() {
        var round = 0
        val wordOf = HashMap<String, MutableList<String>>()
        // s1 brings 2 new files a round, s2 the same file as s1 (never new), s3 nothing
        val h = harvest({ asked ->
            round++
            asked.forEach { (s, w) -> wordOf.getOrPut(s) { mutableListOf() } += w }
            mapOf("s1" to listOf(hit(round * 10), hit(round * 10 + 1)), "s2" to listOf(hit(round * 10))).filterKeys { it in asked }
        })
        h.stepFor(3 * HarvestPace.UDP_GAP_MS)
        // the new file is s1's, and so is its word's: s2's own word brought nothing new
        wordOf.getValue("s2").filter { it !in wordOf.getValue("s1") }.forEach { w -> assertEquals(w, 0.0, words.yieldOf(w)!!, 0.0) }
        val rows = h.serverYields.rows().associateBy { it.server }
        assertEquals(6L, rows.getValue("s1").total)
        assertEquals(1.0, rows.getValue("s1").freshShare, 0.0)
        assertEquals(3L, rows.getValue("s2").total)
        assertEquals(0.0, rows.getValue("s2").freshShare, 0.0)
        assertNull(rows["s3"])
        // the most productive first
        assertEquals("s1", h.serverYields.rows().first().server)
        // an hour later: nothing in the hour, all of it kept in the total
        now += 3_600_000L
        val later = h.serverYields.rows().associateBy { it.server }.getValue("s1")
        assertEquals(0, later.lastHour)
        assertEquals(6L, later.total)
    }

    @Test fun rs150AServerSetAsideForItsSilencesShowsWhy() {
        val h = harvest({ asked -> asked.keys.filter { it != "s3" }.associateWith { listOf(hit(it.hashCode())) } })
        h.stepFor(HarvestRound.SILENT_ROUNDS * HarvestPace.UDP_GAP_MS)
        val s3 = h.serverYields.rows().single { it.server == "s3" }
        assertEquals(ServerYields.Refusal.SILENT, s3.refusal)
        assertEquals(0L, s3.total)
    }

    @Test fun rs150ARefusalOfTheConnectedServerIsKeptOnItsLine() {
        var n = 0
        val h = harvest({ null }, tcp = { listOf(hit(++n)) })
        h.stepFor(Ed2kHarvest.TICK_MS)
        refusal = listOf("You are searching too fast, flood protection")
        h.stepFor(Ed2kHarvest.TICK_MS)
        val srv = h.serverYields.rows().single { it.server == "srv1" }
        assertEquals(1L, srv.total)
        assertEquals(ServerYields.Refusal.MESSAGE, srv.refusal)
        assertTrue(srv.detail!!.contains("flood"))
        assertEquals(now - Ed2kHarvest.TICK_MS, srv.refusedAt)
    }

    @Test fun rs150AServerThatKeepsAHarvestSearchUnansweredIsMute() {
        val h = harvest({ null }, tcp = { Ed2kHarvest.NO_ANSWER })
        h.stepFor(Ed2kHarvest.TICK_MS)
        assertEquals(ServerYields.Refusal.MUTE, h.serverYields.rows().single { it.server == "srv1" }.refusal)
    }

    @Test fun rs150AServerLostJustAfterASearchIsSaidLost() {
        var n = 0
        val h = harvest({ null }, tcp = { listOf(hit(++n)) })
        h.stepFor(Ed2kHarvest.TICK_MS)
        connected = null
        h.stepFor(Ed2kHarvest.TICK_MS)
        val srv = h.serverYields.rows().single { it.server == "srv1" }
        assertEquals(ServerYields.Refusal.LOST, srv.refusal)
        assertNull(srv.detail)
    }

    @Test fun rs150ARefusalEndsWhenTheServerBringsFilesAgainAndItsMessageIsOneLine() {
        val y = ServerYields { now }
        y.refused("s1", ServerYields.Refusal.SILENT)
        y.answered("s1", 0, 0)
        assertEquals(ServerYields.Refusal.SILENT, y.rows().single().refusal)
        y.answered("s1", 3, 1)
        assertNull(y.rows().single().refusal)
        // a server's message: one line, no direction mark, never a character cut in two
        assertEquals("Trop vite ralentis", shownMessage("Trop\nvite\u202E ralentis", 120))
        assertEquals("ab…", shownMessage("ab\uD83D\uDE00cd", 2))
        assertEquals("a\uD83D\uDE00…", shownMessage("a\uD83D\uDE00cd", 2))
    }

    @Test fun rs150TheTableIsBounded() {
        val y = ServerYields { now }
        repeat(ServerYields.MAX_SERVERS + 10) { y.answered("s$it", 1, 1) }
        assertEquals(ServerYields.MAX_SERVERS, y.rows().size)
        assertTrue(y.rows().none { it.server == "s0" })
    }

    @Test fun rs145TheBestWordsComeFirst() {
        val w = HarvestWords({ emptyList() }, 2026)
        w.told("concert", 10)
        w.told("concert", 0)
        w.told("documentaire", 2)
        w.told("vide", 0)
        assertEquals(listOf("concert" to 5.0, "documentaire" to 2.0), w.best(2))
    }
}
