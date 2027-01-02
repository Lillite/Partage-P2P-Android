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

    /** RS-58: a « name only » entry is completed by its metadata, never the other way round, also after a restart. */
    @Test fun rs58NameOnlyEntriesAreCompletedNeverDowngraded() {
        val f = File(Files.createTempDirectory("dhtidx").toFile(), "i.jsonl")
        val idx = mem(f)
        assertTrue(idx.addNameOnly(h(1), "  Sintel  "))
        assertFalse("une seconde fois par le nom : rien", idx.addNameOnly(h(1), "Autre"))
        assertTrue(h(1) in idx)
        assertFalse(idx.known(h(1)))
        assertTrue(idx.add(DhtEntry(h(1), "Sintel 4K", 10, 2, listOf("a.mkv", "b.srt"))))
        assertTrue(idx.known(h(1)))
        assertFalse("une entrée complète n'est jamais remplacée par un nom", idx.addNameOnly(h(1), "Faux"))
        assertEquals(1, idx.size)
        assertEquals("Sintel 4K", mem(f).get(h(1))!!.name)
        assertFalse(idx.addNameOnly("court", "x"))
        assertFalse("noms interdits, même par le nom seul", idx.addNameOnly(h(2), "pthc"))
    }

    /** RS-30: an import keeps valid torrents only (hash, name, never a banned name) and reports its progress. */
    @Test fun rs30ImportKeepsValidTorrentsOnly() {
        val idx = mem(File(Files.createTempDirectory("dhtidx").toFile(), "i.jsonl"))
        val rows = (1..25_000).map { fr.lillite.partage.core.index.IndexedTorrent(h(it), "Torrent $it", 1, 0) } +
            fr.lillite.partage.core.index.IndexedTorrent("abc", "court", 1, 0) +
            fr.lillite.partage.core.index.IndexedTorrent(h(30_000), " ", 1, 0) +
            fr.lillite.partage.core.index.IndexedTorrent(h(30_001), "pthc", 1, 0)
        val progress = ArrayList<Int>()
        assertEquals(25_000, idx.importAll(rows.asSequence(), onProgress = { progress += it }))
        assertEquals(listOf(10_000, 20_000, 25_003), progress)
        assertEquals("Torrent 7", idx.get(h(7))!!.name)
    }

    /** RS-56/RS-31: the user's own torrents are searchable here but never given to others, also after a restart. */
    @Test fun rs56OwnTorrentsAreNeverShared() {
        val f = File(Files.createTempDirectory("dhtidx").toFile(), "i.jsonl")
        val idx = mem(f)
        idx.add(DhtEntry(h(1), "Vacances 2026", 10, 2, listOf("a.jpg", "b.jpg")))
        idx.add(DhtEntry(h(2), "Vacances publiques", 10, 1))
        idx.markOwn(h(1))
        assertEquals(2, idx.search("vacances").size)
        assertEquals(listOf(h(2)), idx.shared("vacances", 10, 0).map { it.hash })
        assertEquals(listOf(h(2)), mem(f).shared("vacances", 10, 0).map { it.hash })
        assertTrue(idx.remove(h(2)))
        assertTrue(idx.shared("vacances", 10, 0).isEmpty())
    }
}
