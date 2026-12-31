package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * LF-15 with a real libtorrent session, no network: a torrent seeding a file gives its pieces to
 * another torrent of the same file; a torrent whose file only has the same size refuses them, and
 * the pair is never tried again.
 */
class SwarmMergeEngineTest {
    private fun until(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(200)
        }
        return ok()
    }

    @Test fun piecesPassFromOneTorrentToAnotherAndAFalseMatchIsRefused() = runBlocking {
        val root = Files.createTempDirectory("fusion").toFile()
        val e = TorrentEngine(
            File(root, "data"), File(root, "dl"),
            BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false),
        )
        try {
            e.start()
            val film = ByteArray(3 shl 20) { (it * 31 + 7).toByte() }
            // A: the film alone, seeded where it is
            val a = File(root, "a").apply { mkdirs() }
            File(a, "film.mkv").writeBytes(film)
            e.createTorrent(CreateRequest(a, addPublicTrackers = false), seed = true)
            // B: the same film with another file (another torrent), added empty elsewhere
            val b = File(root, "b-src").apply { mkdirs() }
            File(b, "film.mkv").writeBytes(film)
            File(b, "lisez-moi.txt").writeText("autre torrent")
            val bBytes = e.createTorrent(CreateRequest(b, addPublicTrackers = false), seed = false)
            val bId = e.addTorrentBytes(bBytes, AddOptions(savePath = File(root, "b-dl").path))
            // C: a v1 file of the same size, other bytes: a false match only its pieces can tell
            val c = File(root, "c-src").apply { mkdirs() }
            File(c, "film.mkv").writeBytes(ByteArray(film.size) { (it * 17).toByte() })
            val cBytes = e.createTorrent(CreateRequest(c, addPublicTrackers = false, version = TorrentVersion.V1), seed = false)
            val cId = e.addTorrentBytes(cBytes, AddOptions(savePath = File(root, "c-dl").path))
            // D: the same false copy as a v2 file (hybrid): its file root differs, so it is never even tried
            val d = File(root, "d-src").apply { mkdirs() }
            File(d, "film.mkv").writeBytes(ByteArray(film.size) { (it * 17).toByte() })
            val dId = e.addTorrentBytes(e.createTorrent(CreateRequest(d, addPublicTrackers = false), seed = false), AddOptions(savePath = File(root, "d-dl").path))
            assertTrue("listes de fichiers pas prêtes", until(30_000) { e.mergeFiles().count { it.name == "film.mkv" } == 4 })

            // passes until B's film is complete from A; C keeps nothing
            assertTrue("pièces jamais passées de A à B", until(60_000) {
                e.mergeSwarmsOnce()
                e.mergeFiles().first { it.torrent == bId && it.name == "film.mkv" }.let { it.done == it.size }
            })
            assertEquals(film.toList(), File(root, "b-dl/b-src/film.mkv").readBytes().toList())
            assertEquals(0L, e.mergeFiles().first { it.torrent == cId }.done)
            // the false match is dropped once its pieces were checked: a later pass gives it nothing more
            assertTrue("faux voisin jamais écarté", until(40_000) {
                e.mergeSwarmsOnce()
                e.mergeRefused().any { it.startsWith("$cId:") }
            })
            assertEquals(0, e.mergeSwarmsOnce())
            assertEquals(0L, e.mergeFiles().first { it.torrent == cId }.done)
            assertEquals(0L, e.mergeFiles().first { it.torrent == dId }.done)
            assertTrue("faux voisin v2 essayé", e.mergeRefused().none { it.startsWith("$dId:") })
        } finally {
            e.close()
            root.deleteTree()
        }
    }
}
