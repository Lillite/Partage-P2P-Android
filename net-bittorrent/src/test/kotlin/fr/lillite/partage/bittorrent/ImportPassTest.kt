package fr.lillite.partage.bittorrent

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
        store.close()
        dir.deleteRecursively()
    }

    private fun pass(key: String, space: ImportSpace? = null) = ImportPass(index, File(dir, "reprise.txt"), key, space, "liste.csv", {})

    @Test fun rs99AnImportCutAtHalfResumesWithoutDuplicates() {
        val key = ImportResume.keyOf("liste.csv", 1, 2)
        val first = pass(key)
        val cut = runCatching { first.part(rows(60_000, cutAt = 30_001)) }.exceptionOrNull()
        assertTrue("la coupure est dite : $cut", cut is IllegalStateException)
        assertEquals(30_000, store.size)
        val second = pass(key)
        assertEquals("repris à la dernière étape sûre", 30_000 - ImportResume.MARGIN, second.skip)
        val added = second.part(rows(60_000))
        assertEquals("seuls les nouveaux sont ajoutés", 30_000, added)
        assertEquals(60_000, store.size)
        val report = second.report(added, 0, 0, 0)
        assertEquals(second.skip, report.resumedAt)
        assertEquals("fini : plus rien à reprendre", 0, ImportResume(File(dir, "reprise.txt")).skipFor(key))
    }

    @Test fun rs99AFullPhoneStopsAtTheFloorWithNothingDamaged() {
        val key = ImportResume.keyOf("liste.csv", 3, 4)
        // the free space falls as the import writes: 20 GB, minus 1 GB every 5 000 rows looked at
        var looks = 0
        val space = ImportSpace({ 20 * gb - gb * looks++ }, { 100 * gb })
        val p = pass(key, space)
        val added = p.part(rows(500_000))
        assertTrue(p.full)
        assertTrue("arrêté bien avant la fin : $added", added in 1..100_000)
        val report = p.report(added, 0, 0, 0)
        assertTrue(report.stoppedForSpace)
        // nothing damaged: the index answers, and the cut resumes once room is made
        assertEquals(added, store.size)
        assertTrue(store.search(fr.lillite.partage.core.index.IndexQuery("torrent numéro"), 5, 0).isNotEmpty())
        assertTrue("à reprendre", ImportResume(File(dir, "reprise.txt")).skipFor(key) > 0)
        val roomy = pass(key, ImportSpace({ 50 * gb }, { 100 * gb }))
        roomy.part(rows(500_000))
        assertFalse(roomy.full)
        assertEquals(500_000, store.size)
    }

    @Test fun rs99AListIsNotHeldToTheIndexFloorWhileItsRoomIsWatched() {
        // a small index (capacity 1 000) still takes the whole list, its room being watched
        val small = DhtIndex(File(dir, "s.jsonl"), maxEntries = 1_000, disk = SqliteTorrentStore.open(File(dir, "s.db")), freeBytes = { 0L })
        val p = ImportPass(small, File(dir, "r2.txt"), null, ImportSpace({ 50 * gb }, { 100 * gb }), "grande-liste", {})
        assertEquals(20_000, p.part(rows(20_000)))
        // and the index's own trimming leaves it whole
        small.keepWithinCapacity()
        assertEquals(20_000, small.size)
    }
}
