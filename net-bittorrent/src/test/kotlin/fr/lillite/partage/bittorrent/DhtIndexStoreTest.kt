package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.index.IndexQuery
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.TorrentStore
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-64, RS-68, RS-70: the DHT index on a store (a fake one here; SQLite itself is tested in core). */
class DhtIndexStoreTest {
    private fun h(i: Int) = "%040x".format(i)

    /** Keeps what it is given and records the queries; trims the oldest like the real store. */
    private class FakeStore : TorrentStore {
        val rows = LinkedHashMap<String, IndexedTorrent>()
        val queries = ArrayList<IndexQuery>()
        override val engine = "faux"
        override val size get() = rows.size
        override val diskBytes = 42L
        override fun contains(hash: String) = hash.lowercase() in rows
        override fun get(hash: String) = rows[hash.lowercase()]
        override fun put(t: IndexedTorrent) = rows.putIfAbsent(t.hash, t) == null
        override fun remove(hash: String) = rows.remove(hash) != null
        override fun replace(t: IndexedTorrent): Boolean {
            rows[t.hash] = t
            return true
        }
        override fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long): Boolean {
            val old = rows[hash] ?: return false
            rows[hash] = old.copy(seeds = seeds, peers = peers, scraped = at)
            return true
        }
        override fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent> {
            queries += q
            return rows.values.filter { it.name.contains(q.text, ignoreCase = true) && q.accepts(it) }.drop(offset).take(limit)
        }
        override fun trimTo(max: Int) {
            rows.values.sortedBy { it.seen }.take(rows.size - max).forEach { rows.remove(it.hash) }
        }
        override fun clear() = rows.clear()
        override fun close() = Unit
    }

    private fun dir() = Files.createTempDirectory("dhtstore").toFile()

    @Test fun rs64EntriesGoToTheStoreNotToTheJsonLines() {
        val f = File(dir(), "i.jsonl")
        val store = FakeStore()
        val idx = DhtIndex(f, disk = store)
        assertTrue(idx.add(DhtEntry(h(1), "Sintel 4K", 10, 1)))
        assertFalse(idx.add(DhtEntry(h(1).uppercase(), "Sintel encore", 10, 1)))
        assertFalse(idx.add(DhtEntry(h(2), "pthc thing", 1, 1))) // banned names never stored
        assertTrue(h(1) in idx)
        assertEquals(1, idx.size)
        assertEquals("faux", idx.engine)
        assertEquals(42L, idx.diskBytes)
        assertFalse("rien en JSON quand la base sert", f.exists())
        assertTrue(idx.setSwarm(h(1), 7, 3))
        assertEquals(7, idx.get(h(1))!!.seeds)
    }

    @Test fun rs68TheSearchFiltersReachTheStore() = runBlocking {
        val store = FakeStore()
        val idx = DhtIndex(File(dir(), "i.jsonl"), disk = store)
        idx.add(DhtEntry(h(1), "Sintel film", 5_000, 1, kind = "MOVIE"))
        idx.add(DhtEntry(h(2), "Sintel bande originale", 50, 1, kind = "MUSIC"))
        val hits = DhtIndexSource(idx).search(SearchQuery("sintel", category = Category.VIDEO, minSize = 1_000)).toList()
        assertEquals(listOf(h(1)), hits.map { it.link.substringAfter("btih:").substringBefore('&') })
        val q = store.queries.last()
        assertEquals(1_000L, q.minSize)
        assertTrue("MOVIE" in q.kinds && "MUSIC" !in q.kinds)
    }

    @Test fun rs70ThePastCapacityOldestGo() {
        val store = FakeStore()
        // 100 ko free: 10 % at 1 500 bytes each is under the floor, so the floor (20) holds.
        val idx = DhtIndex(File(dir(), "i.jsonl"), maxEntries = 20, disk = store, freeBytes = { 100_000L })
        assertEquals(20, idx.capacity)
        for (i in 1..21) idx.add(DhtEntry(h(i), "torrent $i", 1, 1, seen = i.toLong()))
        assertEquals(21, store.size) // checked every 256 additions, not at each one
        idx.keepWithinCapacity()
        assertEquals(18, idx.size) // 90 % kept once past the capacity
        assertFalse(h(1) in idx)
        assertTrue(h(21) in idx)
        // With room, the capacity follows the free space (up to 5 million).
        assertEquals(5_000_000, DhtIndex(File(dir(), "j.jsonl"), disk = FakeStore(), freeBytes = { Long.MAX_VALUE / 4 }).capacity)
    }

    @Test fun rs64TheOldJsonLinesAreImportedOnceAndKept() {
        val d = dir()
        val f = File(d, "i.jsonl")
        // An index of the previous version, with a swarm update line after the entry.
        mem(f).apply {
            add(DhtEntry(h(1), "Big Buck Bunny", 1, 1))
            add(DhtEntry(h(2), "Elephants Dream", 1, 1))
            setSwarm(h(1), 9, 1)
        }
        val store = FakeStore()
        DhtIndex(f, disk = store)
        val until = System.currentTimeMillis() + 10_000
        while (File(d, "i.jsonl.importe").exists().not() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(setOf(h(1), h(2)), store.rows.keys)
        assertEquals(9, store.rows[h(1)]!!.seeds) // the last line of a torrent wins
        assertFalse(f.exists())
        assertTrue(File(d, "i.jsonl.importe").isFile)
    }

    private fun mem(f: File) = DhtIndex(f, disk = null)
}
