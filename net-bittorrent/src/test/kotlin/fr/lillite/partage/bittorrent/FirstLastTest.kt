package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** OPT-2 of the engine study: the start and the end of each wanted file come first. */
class FirstLastTest {
    @Test fun piecesAtBothEndsOfEachWantedFile() {
        val piece = 100
        // 10 000 bytes = 100 pieces (1 each end), then a pad file, a 30 000-byte file sharing
        // no piece, an unwanted file and an empty one.
        val files = listOf(
            FileSpan(0, 10_000), FileSpan(10_000, 50, pad = true),
            FileSpan(10_050, 30_000), FileSpan(40_050, 1_000), FileSpan(41_050, 0),
        )
        val wanted = listOf(true, true, true, false, true)
        val got = firstLastPieces(files, wanted, piece, 411)
        // File 2 covers pieces 100..400 (301 pieces): ceil(1 %) = 4 at each end.
        assertEquals(setOf(0, 99, 100, 101, 102, 103, 397, 398, 399, 400), got)
        assertTrue(firstLastPieces(listOf(FileSpan(0, 150)), listOf(true), piece, 2) == setOf(0, 1))
        assertTrue(firstLastPieces(files, wanted, 0, 0).isEmpty())
    }

    private fun options(port: Int, firstLast: Boolean, limit: Int = 0) = BtSettings(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        addWebTorrentTrackers = false, downloadLimit = limit, firstLastPiecesFirst = firstLast, limitLanPeers = true,
    )

    /** Pieces held once a twentieth of the file is in, with the option on or off. */
    private fun endsEarly(firstLast: Boolean): Pair<Boolean, Boolean> = runBlocking {
        val root = Files.createTempDirectory("firstlast").toFile()
        val payload = Random(5).nextBytes(32 * 1024 * 1024)
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        File(seedDir, "film.mkv").writeBytes(payload)
        val torrent = TorrentBuilder().path(File(seedDir, "film.mkv")).pieceSize(64 * 1024).generate().entry().bencode()
        val seedPort = TestPorts.free(); val leechPort = TestPorts.free()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, options(seedPort, false))
        val leechDl = File(root, "leech/dl")
        val leecher = TorrentEngine(File(root, "leech/data"), leechDl, options(leechPort, firstLast, limit = 2 * 1024 * 1024))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:${TestPorts.listening(seeder)}")!!)
            waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress >= 0.05f } }
            val have = leecher.havePieces(id)!!
            assertEquals(512, have.size)
            val head = (0 until 6).all { have[it] }
            val tail = (506 until 512).all { have[it] }
            if (firstLast) {
                // The rest still arrives, intact.
                leecher.apply(options(leechPort, true))
                waitFor(120) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
                assertArrayEquals(payload, File(leechDl, "film.mkv").readBytes())
            }
            head to tail
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    @Test fun firstAndLastPiecesArriveFirst() {
        val (head, tail) = endsEarly(true)
        assertTrue("début du fichier en premier", head)
        assertTrue("fin du fichier en premier", tail)
        // Without the option, the end of the file is not there yet at 5 %.
        assertFalse("sans l'option, la fin arrive plus tard", endsEarly(false).second)
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (condition()) return; Thread.sleep(50) }
        error("Délai dépassé ($seconds s)")
    }
}
