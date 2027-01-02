package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.EnrichBudget
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import fr.lillite.partage.core.trackers.UdpScrape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-104: the enrichment of imported torrents, on a real index, with fake trackers. */
class EnrichmentTest {
    private val dir: File = Files.createTempDirectory("enr").toFile()
    private val index = DhtIndex(File(dir, "i.jsonl"), disk = SqliteTorrentStore.open(File(dir, "i.db")))
    private var now = 1_800_000_000_000L
    private val budget = EnrichBudget(File(dir, "b.json")) { now }
    private val queued = mutableListOf<String>()
    private val packets = mutableListOf<Pair<String, List<String>>>()
    private var route = true
    private var queueRoom = Int.MAX_VALUE
    private var refusing = setOf<String>()
    private var silent = setOf<String>()

    private fun hash(i: Int) = "%040x".format(i)

    /** [n] torrents from a list: the even ones known by their name only, sources and dates growing with i. */
    private fun import(n: Int, origin: String = "Liste") {
        index.importAll(
            (1..n).asSequence().map { i ->
                IndexedTorrent(hash(i), "Torrent numero $i", 1000L * i, if (i % 2 == 0) 0 else 1, seen = now, seeds = i % 7, peers = 0, published = now - i)
            },
            origin = origin,
        )
    }

    /** Each tracker knows sources of the torrents whose hash ends by 1 (3 seeds, and one leecher at « a »); the others are zeros. */
    private fun scrape(t: String, hashes: List<String>, go: () -> Boolean): UdpScrape.Outcome {
        if (!go()) return UdpScrape.Outcome(emptyMap(), refused = false, answered = false)
        packets += t to hashes
        if (t in refusing) return UdpScrape.Outcome(emptyMap(), refused = true, answered = true)
        if (t in silent) return UdpScrape.Outcome(emptyMap(), refused = false, answered = false)
        return UdpScrape.Outcome(
            hashes.associateWith { if (it.endsWith("1")) UdpScrape.Counts(3, 0, if (t.contains("a")) 1 else 0) else UdpScrape.Counts(0, 0, 0) },
            refused = false, answered = true,
        )
    }

    private fun queue(h: String): Enrichment.Queued {
        if (queued.size >= queueRoom) return Enrichment.Queued.FULL
        queued += h
        return Enrichment.Queued.YES
    }

    private val trackers = listOf("udp://a.example:1337/announce", "http://b.example/announce", "udp://c.example:6969", "udp://d.example:80")

    private fun enrichment(private: Set<String> = emptySet()) = Enrichment(
        index, budget, trackers = { trackers }, route = { route }, namesOn = { true },
        queueName = ::queue, isPrivate = { it in private }, scrape = ::scrape, clock = { now },
    )

    private val asked get() = packets.flatMap { it.second }.toSet() + queued

    @Test fun rs104TheMostSourcedThenTheNewestAreAskedFirstUnderTheDailyCap() {
        import(100)
        val e = enrichment()
        assertEquals(20, e.round(perDay = 30, batch = 20).asked)
        // most sources (i % 7 == 6) first, then the newest (the smaller i)
        assertEquals(listOf(6, 13, 20).map(::hash), (packets.first().second + queued).sortedBy { h -> listOf(6, 13, 20).map(::hash).indexOf(h).let { if (it < 0) 99 else it } }.take(3))
        assertEquals("plafond : 10 de plus seulement", 10, e.round(perDay = 30, batch = 20).asked)
        assertEquals(0, e.round(perDay = 30, batch = 20).asked)
        // the next day: the next ones, never the same again
        now += 24 * 3_600_000L
        assertEquals(20, e.round(perDay = 30, batch = 20).asked)
        assertEquals("jamais deux fois le même", 50, asked.size)
    }

    @Test fun rs104TheFillTopsTheQueueUpInsteadOfPilingUp() {
        import(100)
        enrichment().round(perDay = 30, batch = 5)
        assertEquals(25, index.enrichmentCounts().first)
        now += 24 * 3_600_000L
        enrichment().round(perDay = 30, batch = 5)
        // topped up to 30 waiting, then 5 taken
        assertEquals(25, index.enrichmentCounts().first)
    }

    @Test fun rs104ANameGetsItsMetadataFirstAndSourcesComeOnlyForFullOnes() {
        import(20)
        val before = index.enrichmentCounts()
        val r = enrichment().round(perDay = 100)
        assertEquals(0 to 0, before)
        assertEquals(20, r.asked)
        assertEquals("les noms seuls (pairs)", (1..20).filter { it % 2 == 0 }.map(::hash).toSet(), queued.toSet())
        // never a name in a scrape packet (it might turn out private), the http tracker never asked
        assertTrue(packets.all { (t, hs) -> t.startsWith("udp://") && hs.none { h -> h in queued } })
        assertEquals(3, packets.map { it.first }.toSet().size)
        val known = (1..20).filter { it % 2 == 1 }.map(::hash).filter { it.endsWith("1") }
        assertEquals(known.toSet(), (1..20).map(::hash).filter { index.get(it)?.scraped != null }.toSet())
        assertEquals("le plus grand compte gardé", 1, index.get(known.last())!!.peers)
        assertEquals(known.size, r.sourced)
        assertEquals(0 to 20, index.enrichmentCounts())
        assertEquals(known.size.toLong(), budget.read().sourced)
        assertEquals(10L, budget.read().names)
    }

    @Test fun rs104NoTrackerKnowsASourceMarksItWithoutErasingWhatTheListGave() {
        import(10)
        val r = enrichment().round(perDay = 100)
        val dead = index.get(hash(3))!!
        assertEquals(r.empty, (1..10).filter { it % 2 == 1 }.map(::hash).count { !it.endsWith("1") })
        assertEquals(1, dead.deadScrapes)
        assertEquals(now, dead.deadSince)
        assertEquals("l'essaim de la liste reste", 3, dead.seeds)
        assertEquals(null, index.get(hash(1))!!.deadSince)
    }

    @Test fun rs104NothingLeavesBesideAProxyAndAPrivateTorrentIsNeverAsked() {
        import(10)
        route = false
        assertEquals(0, enrichment().round(perDay = 100).asked)
        assertTrue("aucun paquet, aucune fiche", packets.isEmpty() && queued.isEmpty())
        assertEquals("rien marqué : tout attend", 0, index.enrichmentCounts().second)
        route = true
        val private = setOf(hash(2), hash(3))
        val r = enrichment(private).round(perDay = 100)
        assertTrue(asked.none { it in private })
        assertEquals("les privés ne comptent pas", 8, r.asked)
        assertEquals(8, budget.read().asked)
    }

    @Test fun rs104AFullQueueOrSilentTrackersCostNothingAndLeaveTheTorrentsWaiting() {
        import(10)
        queueRoom = 2
        silent = trackers.toSet()
        val r = enrichment().round(perDay = 100)
        assertEquals("deux noms seulement, aucun scrape répondu", 2, r.asked)
        assertEquals(2, budget.read().asked)
        assertEquals(8, index.enrichmentCounts().first)
    }

    @Test fun rs104ARefusingTrackerIsNeverAskedAgainAndASilentOneIsLeftAWhile() {
        import(40)
        refusing = setOf(trackers[0])
        silent = setOf(trackers[2])
        val e = enrichment()
        e.round(perDay = 1000, batch = 10)
        packets.clear()
        now += 60_000
        e.round(perDay = 1000, batch = 10)
        // the refusing one gone, the silent one left 5 minutes: the fourth tracker takes their place
        assertEquals(setOf(trackers[3]), packets.map { it.first }.toSet())
    }

    @Test fun rs104OffAsksNothingAndARemovedListLeavesNothingWaiting() {
        import(10)
        assertEquals(0, enrichment().round(perDay = 0).asked)
        assertTrue(packets.isEmpty())
        enrichment().round(perDay = 100, batch = 4)
        assertTrue(index.enrichmentCounts().first > 0)
        index.removeOriginOrFail("Liste")
        assertEquals(0 to 0, index.enrichmentCounts())
    }

    @Test fun rs104ATorrentAskedComesAgainAfterThirtyDaysAndADeadNameAtMostTwice() {
        import(4)
        assertEquals(4, enrichment().round(perDay = 100).asked)
        now += 10 * 24 * 3_600_000L
        assertEquals(0, enrichment().round(perDay = 100).asked)
        queued.clear()
        packets.clear()
        now += 31 * 24 * 3_600_000L
        enrichment().round(perDay = 100)
        // asked a second time: the two names (their metadata never came in the fake) and the full ones
        assertEquals(setOf(hash(2), hash(4)), queued.toSet())
        assertEquals(setOf(hash(1), hash(3)), packets.flatMap { it.second }.toSet())
        now += 31 * 24 * 3_600_000L
        queued.clear()
        packets.clear()
        enrichment().round(perDay = 100)
        assertTrue("un nom mort n'est pas demandé une troisième fois", queued.isEmpty())
        assertEquals("les complets, eux, sont relus", setOf(hash(1), hash(3)), packets.flatMap { it.second }.toSet())
    }
}
