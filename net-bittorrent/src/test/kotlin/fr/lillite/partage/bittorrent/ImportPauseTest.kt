package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-99: an import waits while the battery rule holds it, then goes on by itself. */
class ImportPauseTest {
    @Test fun rs99ALowBatteryPausesTheImportThenItGoesOnByItself() {
        var checks = 0
        var slept = 0L
        val told = ArrayList<String>()
        var resumed = 0
        // blocked for the first three looks (90 s at 30 s each), then the phone charges
        val pause = ImportPause(
            blocked = { if (++checks <= 3) "batterie à 12 %" else null },
            onPaused = { told += it },
            onResumed = { resumed++ },
            sleep = { slept += it },
        )
        pause.waitWhileBlocked()
        assertEquals(listOf("batterie à 12 %"), told)
        assertEquals(3 * ImportPause.POLL_MS, slept)
        assertEquals(1, resumed)
        // not blocked: no wait, nothing told
        pause.waitWhileBlocked()
        assertEquals(1, told.size)
        assertEquals(1, resumed)
    }

    @Test fun rs99AnImportPausedMidWayLosesNothingAndHoldsNoLock() {
        val dir = Files.createTempDirectory("import-pause").toFile()
        val store = SqliteTorrentStore.open(File(dir, "i.db"))!!
        try {
            val index = DhtIndex(File(dir, "i.jsonl"), disk = store)
            var looks = 0
            var waits = 0
            var sizeAtPause = -1
            var readerDone = false
            val pause = ImportPause(
                blocked = {
                    if (++looks == 2) {
                        // at the second step (20 000 rows read), the chunks before are written
                        sizeAtPause = store.size
                        // and the index stays free for others meanwhile (a search from another thread answers)
                        val reader = Thread { readerDone = store.search(fr.lillite.partage.core.index.IndexQuery("torrent"), 1, 0).isNotEmpty() }
                        reader.start()
                        reader.join(10_000)
                        "batterie faible"
                    } else null
                },
                sleep = { waits++ },
            )
            val pass = ImportPass(index, File(dir, "r.txt"), null, null, "liste", {}, pause)
            val added = pass.part((1..35_000).asSequence().map { IndexedTorrent("%040x".format(it), "Torrent $it", 1, 1) })
            assertEquals(35_000, added)
            assertEquals(35_000, store.size)
            assertEquals(1, waits)
            assertEquals(18_000, sizeAtPause)
            assertTrue("la recherche a répondu pendant la pause", readerDone)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun rs99AnImportReadToItsEndNeverWaits() {
        val dir = Files.createTempDirectory("import-fin").toFile()
        val store = SqliteTorrentStore.open(File(dir, "i.db"))!!
        try {
            val index = DhtIndex(File(dir, "i.jsonl"), disk = store)
            var looks = 0
            val pause = ImportPause(
                blocked = {
                    looks++
                    "batterie faible"
                },
                sleep = { error("aucune attente une fois tout lu") },
            )
            // fewer rows than one step: read to its end, it does not wait for the charger before « terminé »
            assertEquals(9_000, ImportPass(index, File(dir, "r.txt"), null, null, "liste", {}, pause).part((1..9_000).asSequence().map { IndexedTorrent("%040x".format(it), "T $it", 1, 1) }))
            assertEquals(0, looks)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
