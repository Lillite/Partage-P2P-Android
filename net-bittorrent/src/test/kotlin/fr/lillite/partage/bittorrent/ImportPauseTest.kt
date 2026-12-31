package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.Assert.assertEquals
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

    @Test fun rs99AnImportPausedMidWayLosesNothing() {
        val dir = Files.createTempDirectory("import-pause").toFile()
        val store = SqliteTorrentStore.open(File(dir, "i.db"))!!
        try {
            val index = DhtIndex(File(dir, "i.jsonl"), disk = store)
            var looks = 0
            var waits = 0
            val pause = ImportPause(blocked = { if (++looks == 2) "batterie faible" else null }, sleep = { waits++ })
            val pass = ImportPass(index, File(dir, "r.txt"), null, null, "liste", {}, pause)
            val added = pass.part((1..35_000).asSequence().map { IndexedTorrent("%040x".format(it), "Torrent $it", 1, 1) })
            assertEquals(35_000, added)
            assertEquals(35_000, store.size)
            assertEquals("une attente, à la deuxième étape", 1, waits)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
