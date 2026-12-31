package fr.lillite.partage.core.index

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-61, RS-63, RS-69, RS-71, RS-72 on the real SQLite store. */
class IndexFreshnessTest {
    private lateinit var dir: File
    private lateinit var store: SqliteTorrentStore

    private fun h(i: Int) = "%040x".format(i)
    private fun t(i: Int, name: String = "Torrent $i", seen: Long = i.toLong(), kind: String? = "MOVIE", size: Long = 900L shl 20) =
        IndexedTorrent(h(i), name, size, 1, listOf("$name.mkv"), seen, kind)

    @Before fun open() {
        dir = Files.createTempDirectory("index-fresh").toFile()
        store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable sur cette machine")
    }

    @After fun close() {
        store.close()
        dir.deleteTree()
    }

    @Test fun rs63DeadAfterThreeEmptyScrapesAndAliveAgain() {
        store.put(t(1))
        repeat(IndexQuality.DEAD_AFTER) { store.setSwarm(h(1), 0, 0, at = 100L + it) }
        val dead = store.get(h(1))!!
        assertTrue(dead.dead)
        assertEquals(100L, dead.deadSince) // the first empty scrape of the row
        assertEquals(1L, dead.seen) // an empty scrape does not make it seen
        store.setSwarm(h(1), 2, 1, at = 500)
        val back = store.get(h(1))!!
        assertFalse(back.dead)
        assertNull(back.deadSince)
        assertEquals(500L, back.seen) // RS-69: found with sources, seen now
    }

    @Test fun rs63DeadGoFirstWhenTheIndexIsFull() {
        store.put(t(1, seen = 1)) // oldest, alive
        store.setSwarm(h(1), 5, 0, at = 1)
        store.put(t(2, seen = 50)) // newer, dead
        repeat(IndexQuality.DEAD_AFTER) { store.setSwarm(h(2), 0, 0, at = 60) }
        store.put(t(3, seen = 40)) // not read yet: judged by its age only
        store.put(t(4, seen = 45)) // read without any source (not dead yet)
        store.setSwarm(h(4), 0, 0, at = 46)
        store.trimTo(3)
        assertFalse(h(2) in store) // the dead first
        store.trimTo(2)
        assertFalse(h(4) in store) // then the one read empty
        assertTrue(h(1) in store && h(3) in store)
        store.trimTo(1)
        // then the oldest: a torrent just found is never dropped for being not read yet
        assertTrue(h(3) in store)
        assertFalse(h(1) in store)
    }

    @Test fun rs69TouchMovesLastSeenAndKeepsFirstSeen() {
        store.put(t(1, seen = 10))
        assertEquals(1, store.touch(listOf(h(1).uppercase(), h(9)), at = 99))
        val e = store.get(h(1))!!
        assertEquals(99L, e.seen)
        assertEquals(10L, e.firstSeen)
        store.touch(listOf(h(1)), at = 5)
        assertEquals(99L, store.get(h(1))!!.seen) // never moved back
    }

    @Test fun rs69StalestPopularFirstThenOldestReadings() {
        (1..4).forEach { store.put(t(it)) }
        store.setSwarm(h(1), 50, 10, at = 100) // popular, read at 100
        store.setSwarm(h(2), 1, 0, at = 50) // read at 50
        store.setSwarm(h(3), 30, 0, at = 900) // popular but read recently
        assertEquals(listOf(h(4), h(2), h(1)), store.stalest(10, before = 500))
        assertEquals(listOf(h(1)), store.stalest(10, before = 500, minSources = 10))
        // A torrent known by its name only has no swarm worth reading again yet.
        store.put(IndexedTorrent(h(5), "nom seul", 0, 0))
        assertFalse(h(5) in store.stalest(10, before = Long.MAX_VALUE))
    }

    @Test fun rs72CountsAndNewest() {
        store.put(t(1, seen = 10, kind = "MOVIE"))
        store.put(t(2, seen = 20, kind = "MUSIC"))
        store.put(IndexedTorrent(h(3), "nom seul", 0, 0))
        store.put(t(4, seen = 30, kind = "MOVIE", size = 900)) // RS-61: tiny, suspect
        repeat(IndexQuality.DEAD_AFTER) { store.setSwarm(h(2), 0, 0, at = 40) }
        store.setSwarm(h(1), 3, 0, at = 40)
        val c = store.counts(now = 86_400_000L)
        assertEquals(4, c.total)
        assertEquals(3, c.withFiles)
        assertEquals(1, c.nameOnly)
        assertEquals(1, c.dead)
        assertEquals(1, c.alive)
        assertEquals(2, c.scraped)
        assertEquals(1, c.suspect)
        assertEquals(2, c.byKind["MOVIE"])
        // Newest by last seen (h(1) was found with sources at 40), never a « name only » one.
        assertEquals(listOf(h(1), h(4), h(2)), store.newest(10).map { it.hash })
        assertEquals(listOf(h(1), h(4)), store.newest(10, setOf("MOVIE")).map { it.hash })
        // the « UNKNOWN » key of byKind browses the torrents without a kind
        store.put(t(5, seen = 50, kind = null))
        // as the classifier writes it (« UNKNOWN »), and without any kind (older entries)
        store.put(t(6, seen = 60, kind = UNKNOWN_KIND))
        assertEquals(2, store.counts(now = 86_400_000L).byKind[UNKNOWN_KIND])
        assertEquals(listOf(h(6), h(5)), store.newest(10, setOf(UNKNOWN_KIND)).map { it.hash })
        assertEquals(listOf(h(6), h(5), h(2)), store.newest(10, setOf(UNKNOWN_KIND, "MUSIC")).map { it.hash })
    }

    @Test fun rs71ExportIsReadBackWithEverythingItKnew() {
        store.put(t(1, seen = 10).copy(first = 5))
        store.setSwarm(h(1), 7, 2, at = 20)
        store.put(t(2, seen = 30))
        repeat(IndexQuality.DEAD_AFTER) { store.setSwarm(h(2), 0, 0, at = 31) }
        val out = File(dir, "export.db")
        assertEquals(2, store.exportTo(out))
        assertTrue(IndexImport.isOurs(out))
        val back = IndexImport.ours(out) { it.toList() }.associateBy { it.hash }
        assertEquals(7, back.getValue(h(1)).seeds)
        assertEquals(5L, back.getValue(h(1)).firstSeen)
        assertTrue(back.getValue(h(2)).dead)
        // RS-31: the user's own torrents are taken out, with their names in the search tables
        val mine = File(dir, "sans-les-miens.db")
        assertEquals(1, store.exportTo(mine, leaveOut = setOf(h(2))))
        assertEquals(setOf(h(1)), IndexImport.ours(mine) { it.toList() }.map { it.hash }.toSet())
        BundledSQLiteDriver().open(mine.path).also { db ->
            db.prepare("SELECT count(*) FROM sqlite_master WHERE name IN ('fts', 'tri', 'vocab')").use { st ->
                st.step()
                assertEquals(0L, st.getLong(0))
            }
            db.close()
        }
        assertFalse(String(mine.readBytes(), Charsets.ISO_8859_1).contains("Torrent 2"))
        // the store goes on working after an export (made on a connection of its own)
        store.put(t(3, seen = 40))
        assertTrue(h(3) in store)
        // A magnetico base is not mistaken for ours.
        val mag = File(dir, "magnetico.db")
        BundledSQLiteDriver().open(mag.path).also { db ->
            db.execSQL("CREATE TABLE torrents(id INTEGER PRIMARY KEY, info_hash BLOB, name TEXT, total_size INTEGER, discovered_on INTEGER)")
            db.close()
        }
        assertFalse(IndexImport.isOurs(mag))
    }

    @Test fun rs69OlderIndexGetsTheNewColumns() {
        store.close()
        val old = File(dir, "old.db")
        BundledSQLiteDriver().open(old.path).also { db ->
            // The table as RS-64 made it, before RS-61/63/69.
            db.execSQL(
                "CREATE TABLE torrents(id INTEGER PRIMARY KEY, hash TEXT NOT NULL UNIQUE, name TEXT NOT NULL, size INTEGER NOT NULL, " +
                    "files INTEGER NOT NULL, paths TEXT NOT NULL, seen INTEGER NOT NULL, kind TEXT, seeds INTEGER, peers INTEGER, scraped INTEGER, ntext TEXT NOT NULL DEFAULT '')",
            )
            db.execSQL("INSERT INTO torrents(hash, name, size, files, paths, seen) VALUES('${h(1)}', 'Ancien', 10, 1, 'Ancien.mkv', 7)")
            db.close()
        }
        store = SqliteTorrentStore.open(old)!!
        val e = store.get(h(1))!!
        assertEquals(7L, e.firstSeen)
        assertEquals(0, e.deadScrapes)
        store.setSwarm(h(1), 0, 0, at = 9)
        assertEquals(1, store.get(h(1))!!.deadScrapes)
    }
}
