package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.io.File

class DhtIndexTest {
    private fun h(i: Int) = "%040x".format(i)

    /** The memory index (where SQLite cannot load); the SQLite one is tested in core (SqliteTorrentStoreTest). */
    private fun mem(f: File, max: Int = 200_000) = DhtIndex(f, max, disk = null)

    @Test fun searchPersistAndCompact() = runBlocking {
        val f = File(Files.createTempDirectory("dhtidx").toFile(), "i.jsonl")
        val idx = mem(f, 10)
        assertTrue(idx.add(DhtEntry(h(1), "Le Fabuleux Destin d'Amélie Poulain 1080p", 4_000_000_000, 2, listOf("Amelie/film.mkv", "Amelie/sous-titres.srt"), seen = 1)))
        assertFalse(idx.add(DhtEntry(h(1), "doublon", 1, 1)))
        assertEquals(1, idx.search("amelie 1080P").size)
        assertEquals(1, idx.search("sous titres").size) // found through a file path
        assertEquals(0, idx.search("amelie 720p").size)

        val hits = DhtIndexSource(idx).search(SearchQuery("fabuleux")).toList()
        assertTrue(hits.single().link.startsWith("magnet:?xt=urn:btih:${h(1)}"))

        assertEquals(1, mem(f).size) // reloaded from disk
        for (i in 2..12) idx.add(DhtEntry(h(i), "torrent $i", 1, 1, seen = i.toLong()))
        assertTrue(idx.size <= 10)
        assertTrue(h(12) in idx)
        assertFalse(h(1) in idx) // oldest dropped
        assertEquals(idx.size, mem(f, 10).size)
    }

    @Test fun wholeWordsInTheNameComeFirstAndBannedNamesAreRefused() {
        val idx = mem(File(Files.createTempDirectory("dhtidx").toFile(), "i.jsonl"))
        idx.add(DhtEntry(h(1), "Collection", 1, 2, listOf("Linux/notes.txt"), seen = 9))
        idx.add(DhtEntry(h(2), "Linuxmint 22", 1, 1, seen = 8))
        idx.add(DhtEntry(h(3), "Debian Linux 12", 1, 1, seen = 1))
        assertEquals(listOf(h(3), h(2), h(1)), idx.search("linux").map { it.hash })
        assertFalse(idx.add(DhtEntry(h(4), "pthc thing", 1, 1)))
    }

    @Test fun recentHashesRememberThenForget() {
        val r = RecentHashes(bits = 1 shl 16, perGeneration = 100)
        assertFalse(r.testAndAdd(h(1)))
        assertTrue(r.testAndAdd(h(1)))
        val rnd = java.util.Random(1)
        repeat(250) { r.testAndAdd("%040x".format(java.math.BigInteger(160, rnd))) }
        assertFalse(r.testAndAdd(h(1))) // two generations later: tried again
    }

    /** RS-10: the swarm read by a scrape shows in the results, survives a restart, and the file stays bounded. */
    @Test fun rs10SwarmIsShownKeptAndBounded() = runBlocking {
        val f = File(Files.createTempDirectory("dhtidx").toFile(), "i.jsonl")
        val idx = mem(f)
        idx.add(DhtEntry(h(1), "Sintel 4K", 1, 1))
        idx.add(DhtEntry(h(2), "Sintel 1080p", 1, 1))
        assertFalse(idx.setSwarm(h(9), 1, 1)) // not in the index
        assertTrue(idx.setSwarm(h(1), 120, 30, at = 5))
        val shown = ArrayList<String>()
        val hits = DhtIndexSource(idx) { shown += it }.search(SearchQuery("sintel")).toList()
        val hit = hits.single { it.link.contains(h(1)) }
        assertEquals(150, hit.sources); assertEquals(120, hit.completeSources)
        assertEquals(0, hits.single { it.link.contains(h(2)) }.sources)
        assertEquals(setOf(h(1), h(2)), shown.toSet()) // the search asks for their swarm
        val again = mem(f).get(h(1))!!
        assertEquals(120, again.seeds); assertEquals(30, again.peers); assertEquals(5L, again.scraped)
        repeat(50) { idx.setSwarm(h(2), it, it) }
        assertTrue("fichier réécrit : ${f.readLines().size} lignes", f.readLines().size <= 2 * idx.size + 1)
        assertEquals(49, mem(f).get(h(2))!!.seeds)
        // across restarts too: each run adds a few updates, the file is rewritten on load once too long
        repeat(10) { run -> mem(f).setSwarm(h(1), run, run) }
        mem(f)
        assertTrue("après redémarrages : ${f.readLines().size} lignes", f.readLines().size <= 2 * idx.size + 1)
        assertEquals(9, mem(f).get(h(1))!!.seeds)
    }
}
