package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.index.ImportResume
import fr.lillite.partage.core.index.ImportSpace
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-99: an import cut short resumes at its row; a full storage stops it, nothing damaged. */
class ImportPassTest {
    private lateinit var dir: File
    private lateinit var index: DhtIndex
    private lateinit var store: SqliteTorrentStore
    private val gb = 1L shl 30

    private fun h(i: Int) = "%040x".format(i)
    private fun rows(n: Int, cutAt: Int = -1) = (1..n).asSequence().map {
        if (it == cutAt) throw java.io.IOException("Wi-Fi perdu")
        IndexedTorrent(h(it), "Torrent numéro $it", 1_000_000L + it, 1)
    }

    @Before fun open() {
        dir = Files.createTempDirectory("import-reprise").toFile()
        store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable")
        index = DhtIndex(File(dir, "i.jsonl"), disk = store)
    }

    @After fun close() {
        runCatching { store.close() }
        dir.deleteTree()
    }

    private fun pass(key: String?, space: ImportSpace? = null, origin: String = "liste.csv") =
        ImportPass(index, File(dir, "reprise.txt"), key, space, origin, {})

    private fun resumeOf(key: String) = ImportResume(File(dir, "reprise.txt")).skipFor(key)

    @Test fun rs99AnImportCutAtHalfResumesWithoutDuplicates() {
        val key = ImportResume.keyOf("liste.csv", 1, 2)!!
        val cut = runCatching { pass(key).part(rows(60_000, cutAt = 30_001)) }.exceptionOrNull()
        assertTrue("la coupure est dite : $cut", cut is IllegalStateException)
        assertEquals(30_000, store.size)
        val second = pass(key)
        assertEquals("repris après la dernière ligne écrite", 30_000, second.skip)
        val added = second.part(rows(60_000))
        assertEquals("seuls les nouveaux sont ajoutés", 30_000, added)
        assertEquals(60_000, store.size)
        val report = second.report(added, 0, 0, 0)
        assertEquals(30_000, report.resumedAt)
        assertEquals("fini : plus rien à reprendre", 0, resumeOf(key))
    }

    @Test fun rs99ACutWhileTheResumeIsPassingOverKeepsItsPlace() {
        val key = ImportResume.keyOf("liste.csv", 5, 6)!!
        runCatching { pass(key).part(rows(100_000, cutAt = 80_001)) }
        assertEquals(80_000, resumeOf(key))
        // cut again while the first 80 000 are passed over: the resume never goes back
        runCatching { pass(key).part(rows(100_000, cutAt = 40_001)) }
        assertEquals(80_000, resumeOf(key))
        // many refused rows (bad hashes) between written chunks do not move the resume past what is written
        val mixed = (1..50_000).asSequence().map { i -> if (i % 10 != 0) IndexedTorrent("mauvais", "x", 1, 1) else IndexedTorrent(h(200_000 + i), "Rare $i", 1, 1) }
        val k2 = ImportResume.keyOf("mixte.csv", 7, 8)!!
        runCatching { pass(k2, origin = "mixte.csv").part(mixed + sequence { throw java.io.IOException("coupé") }) }
        assertEquals(5_000L, store.search(fr.lillite.partage.core.index.IndexQuery("rare"), 10_000, 0).size.toLong())
        assertEquals(50_000, resumeOf(k2))
    }

    @Test fun rs99AWriteThatFailsIsToldAndKeepsTheResume() {
        val key = ImportResume.keyOf("liste.csv", 9, 10)!!
        runCatching { pass(key).part(rows(30_000)) }.getOrThrow()
        runCatching { pass(key).part(rows(10_000, cutAt = 9_001)) }
        store.close()
        // the index can no longer write (closed, as a full or broken base would refuse)
        val failed = runCatching { pass(key).part(rows(40_000)) }.exceptionOrNull()
        assertTrue("$failed", failed is IllegalStateException)
        // the index could not tell whether its list is there: the resume is kept as it was
        assertEquals(30_000, resumeOf(key))
    }

    /** A store whose writes fail at a given kept row (a full disk mid-way), and that counts what it is given to write. */
    private class FailingStore(private val real: SqliteTorrentStore, var failAt: Int = -1) : fr.lillite.partage.core.index.TorrentStore by real {
        var given = 0

        override fun mergeAll(ts: Sequence<IndexedTorrent>, origin: String, room: Int): Int =
            real.mergeAll(ts.onEach { if (++given == failAt) throw java.io.IOException("disque plein") }, origin, room)
    }

    @Test fun rs99AFailedWriteResumesAfterTheLastChunkWrittenAndNeverWritesTwice() {
        val failing = FailingStore(store, failAt = 5_001)
        val idx = DhtIndex(File(dir, "f.jsonl"), disk = failing)
        val key = ImportResume.keyOf("liste.csv", 21, 22)!!
        // one row in three refused (bad hash): kept rows are not read rows
        val mixed = (1..30_000).asSequence().map { i -> if (i % 3 == 0) IndexedTorrent("mauvais", "x", 1, 1) else IndexedTorrent(h(i), "Ligne $i", 1, 1) }
        val first = ImportPass(idx, File(dir, "reprise.txt"), key, null, "liste.csv", {})
        assertTrue(runCatching { first.part(mixed) }.exceptionOrNull() is IllegalStateException)
        // chunks 1 and 2 (4 000 kept rows) are written; the 4 000th kept row is read row 6 000 - 1 = 5 999
        assertEquals(4_000, store.size)
        assertEquals(5_999, resumeOf(key))
        failing.failAt = -1
        failing.given = 0
        val second = ImportPass(idx, File(dir, "reprise.txt"), key, null, "liste.csv", {})
        assertEquals(5_999, second.skip)
        second.part(mixed)
        assertEquals("rien d'écrit deux fois", 20_000 - 4_000, failing.given)
        assertEquals(20_000, store.size)
    }

    @Test fun rs99AResumeIsForgottenOnceItsListIsGone() {
        val key = ImportResume.keyOf("liste.csv", 11, 12)!!
        runCatching { pass(key).part(rows(40_000, cutAt = 20_001)) }
        assertEquals(20_000, pass(key).skip)
        // the list removed (or the index emptied, or a backup restored): it is all read again
        index.removeOrigin("liste.csv")
        assertEquals(0, pass(key).skip)
        assertEquals(40_000, pass(key).part(rows(40_000)))
    }

    @Test fun rs99AnImportWithoutKeyLeavesAnotherOnesResume() {
        val key = ImportResume.keyOf("liste.csv", 13, 14)!!
        runCatching { pass(key).part(rows(40_000, cutAt = 20_001)) }
        val other = pass(null, origin = "autre")
        other.report(other.part(rows(10)), 0, 0, 0)
        assertEquals(20_000, resumeOf(key))
    }

    @Test fun rs99ABannedRowPassedOverIsStillTakenOut() {
        val key = ImportResume.keyOf("liste.csv", 15, 16)!!
        // the app killed after a clean copy entered, before the end of the import took the banned hash out
        store.mergeAll(sequenceOf(IndexedTorrent(h(1), "Propre", 1, 1)), "liste.csv")
        ImportResume(File(dir, "reprise.txt")).save(key, 3)
        val banned = sequenceOf(IndexedTorrent(h(1), "Propre", 1, 1), IndexedTorrent(h(2), "x", 1, 1), IndexedTorrent(h(1), "pthc", 1, 1), IndexedTorrent(h(4), "Quatre", 1, 1))
        pass(key).part(banned)
        assertFalse(h(1) in store)
    }

    @Test fun rs99AFullPhoneStopsAtTheFloorWithNothingDamaged() {
        val key = ImportResume.keyOf("liste.csv", 3, 4)!!
        // the free space falls as the import writes: 20 GB, minus 1 GB every 5 000 rows looked at
        var looks = 0
        val space = ImportSpace({ 20 * gb - gb * looks++ }, { 100 * gb })
        val p = pass(key, space)
        val added = p.part(rows(500_000))
        assertTrue(p.full)
        assertTrue("arrêté bien avant la fin : $added", added in 1..100_000)
        val report = p.report(added, 0, 0, 0)
        assertTrue(report.stoppedForSpace)
        // nothing damaged: the index answers, and the cut resumes once room is made, at its row
        assertEquals(added, store.size)
        assertTrue(store.search(fr.lillite.partage.core.index.IndexQuery("torrent numéro"), 5, 0).isNotEmpty())
        assertEquals(added.toLong(), resumeOf(key))
        val roomy = pass(key, ImportSpace({ 50 * gb }, { 100 * gb }))
        roomy.part(rows(500_000))
        assertFalse(roomy.full)
        assertEquals(500_000, store.size)
    }

    @Test fun rs99AListIsNotHeldToTheIndexFloorWhileItsRoomIsWatched() {
        // a small index (capacity 1 000) still takes the whole list, its room being watched
        val smallStore = SqliteTorrentStore.open(File(dir, "s.db"))!!
        try {
            val small = DhtIndex(File(dir, "s.jsonl"), maxEntries = 1_000, disk = smallStore, freeBytes = { 0L })
            val p = ImportPass(small, File(dir, "r2.txt"), null, ImportSpace({ 50 * gb }, { 100 * gb }), "grande-liste", {})
            // the DHT goes on adding while the list is imported: nothing of the list, nor of the DHT, is trimmed meanwhile
            var dht = 0
            val withDht = rows(20_000).onEach { if (it.hash.endsWith("00")) small.add(DhtEntry(h(900_000 + ++dht), "Moisson $dht", 1, 1)) }
            assertEquals(20_000, p.part(withDht))
            assertTrue((1..20_000).all { h(it) in small })
            assertTrue("la moisson DHT n'est pas rognée pendant l'import", (1..dht).all { h(900_000 + it) in small })
            // and once done, the index's own trimming leaves the list whole
            small.keepWithinCapacity()
            assertTrue(small.size >= 20_000)
            assertTrue((1..20_000).all { h(it) in small })
        } finally {
            smallStore.close()
        }
    }
}
