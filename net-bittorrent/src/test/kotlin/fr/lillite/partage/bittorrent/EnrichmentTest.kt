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
    private val asked = mutableListOf<List<String>>()
    private var udp = true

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

    /** Each tracker knows the torrents whose number ends by 1 (3 seeds there, one leecher). */
    private fun scrape(t: String, hashes: List<String>): Map<String, UdpScrape.Counts> {
        asked += hashes
        return hashes.filter { it.endsWith("1") }.associateWith { UdpScrape.Counts(3, 0, if (t.contains("a")) 1 else 0) }
    }

    private fun queue(h: String): Boolean {
        queued += h
        return true
    }

    private fun enrichment(private: Set<String> = emptySet()) = Enrichment(
        index, budget, trackers = { listOf("udp://a.example:1337/announce", "http://b.example/announce", "udp://c.example:6969") },
        udpAllowed = { udp }, queueName = ::queue, isPrivate = { it in private }, scrape = ::scrape, clock = { now },
    )

    @Test fun rs104TheMostSourcedThenTheNewestAreAskedFirstUnderTheDailyCap() {
        import(100)
        val r = enrichment().round(perDay = 30, batch = 20)
        assertEquals(20, r.asked)
        // most sources (i % 7 == 6) first, then the newest (the smaller i)
        assertEquals(listOf(6, 13, 20).map(::hash), asked.first().take(3))
        val second = enrichment().round(perDay = 30, batch = 20)
        assertEquals("plafond : 10 de plus seulement", 10, second.asked)
        assertEquals(0, enrichment().round(perDay = 30, batch = 20).asked)
        // the next day: the next ones, never the same again
        now += 24 * 3_600_000L
        val third = enrichment().round(perDay = 30, batch = 20)
        assertEquals(20, third.asked)
        assertEquals("jamais deux fois le même", 50, asked.flatten().toSet().size)
    }

    @Test fun rs104NamesGoToTheMetadataQueueAndOnlyAFoundSwarmIsWritten() {
        import(20)
        val r = enrichment().round(perDay = 100)
        assertEquals(20, r.asked)
        assertEquals("les noms seuls (pairs)", (1..20).filter { it % 2 == 0 }.map(::hash).toSet(), queued.toSet())
        // two UDP trackers only (the http one is not scraped), the largest count kept
        assertEquals(2, asked.size)
        val known = (1..20).map(::hash).filter { it.endsWith("1") }
        assertEquals(known.toSet(), (1..20).map(::hash).filter { index.get(it)?.scraped != null }.toSet())
        assertEquals(1, index.get(known.last())!!.peers)
        assertEquals(2, r.sourced)
        assertEquals("rien d'écrit pour un torrent sans source connue", null, index.get(hash(3))!!.scraped)
        assertEquals(2L, budget.read().sourced)
    }

    @Test fun rs104NoUdpPacketBesideAProxyAndAPrivateTorrentIsNeverAsked() {
        import(10)
        udp = false
        val r = enrichment(private = setOf(hash(2), hash(3))).round(perDay = 100)
        assertTrue("aucun paquet UDP", asked.isEmpty())
        assertFalse(queued.contains(hash(2)))
        assertEquals(8, r.asked)
        assertEquals((1..10).filter { it % 2 == 0 && it != 2 }.map(::hash).toSet(), queued.toSet())
    }

    @Test fun rs104OffAsksNothingAndARemovedListLeavesNothingWaiting() {
        import(10)
        assertEquals(0, enrichment().round(perDay = 0).asked)
        assertTrue(asked.isEmpty())
        enrichment().round(perDay = 100, batch = 4)
        assertEquals(6, index.enrichmentCounts().first)
        index.removeOriginOrFail("Liste")
        assertEquals(0 to 0, index.enrichmentCounts())
    }

    @Test fun rs104ATorrentAskedComesAgainAfterThirtyDays() {
        import(4)
        assertEquals(4, enrichment().round(perDay = 100).asked)
        now += 10 * 24 * 3_600_000L
        assertEquals(0, enrichment().round(perDay = 100).asked)
        now += 21 * 24 * 3_600_000L
        // the ones still without sources nor metadata come again (the two found and the names stay as they were in the fake)
        assertTrue(enrichment().round(perDay = 100).asked > 0)
    }
}
