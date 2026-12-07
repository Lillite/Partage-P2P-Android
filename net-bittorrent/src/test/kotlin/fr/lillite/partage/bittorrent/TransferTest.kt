package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Two real libtorrent sessions on this machine: one seeds a file, the other gets
 * it from a magnet link only (metadata over the peer protocol, then the pieces).
 * Then the receiver restarts and must resume from its saved state.
 */
class TransferTest {
    private fun options(port: Int) = TorrentOptions(
        listenPort = port, dht = false, lsd = false, portMapping = false, fallbackTrackers = false,
    ).let { it }

    @Test fun magnetTransferThenResumeAfterRestart() = runBlocking {
        val root = Files.createTempDirectory("bt").toFile()
        val payload = Random(42).nextBytes(3 * 1024 * 1024 + 123)
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        File(seedDir, "donnees.bin").writeBytes(payload)
        val torrent = TorrentBuilder().path(File(seedDir, "donnees.bin")).generate().entry().bencode()

        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, options(47101))
        val leecherData = File(root, "leech/data")
        val leecherDl = File(root, "leech/dl")
        var leecher = TorrentEngine(leecherData, leecherDl, options(47102))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }

            val magnet = "magnet:?xt=urn:btih:$id&dn=donnees.bin&x.pe=127.0.0.1:47101"
            assertEquals(id, leecher.add(Links.parse(magnet)!!))
            waitFor(120) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            assertArrayEquals(payload, File(leecherDl, "donnees.bin").readBytes())

            // Restart: the torrent must come back from resume data, already complete.
            leecher.stop()
            assertTrue(File(leecherData, "resume/$id.resume").isFile)
            leecher = TorrentEngine(leecherData, leecherDl, options(47102))
            leecher.start()
            waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
        } finally {
            seeder.close(); leecher.close()
            root.deleteRecursively()
        }
    }

    @Test fun fallbackTrackersAreSanitized() {
        val list = Trackers.sanitize(sequenceOf(
            "udp://tracker.opentrackr.org:1337/announce", "", "# commentaire",
            "javascript:alert(1)", "udp://sansport/announce", "udp://tracker.opentrackr.org:1337/announce",
        ))
        assertEquals(listOf("udp://tracker.opentrackr.org:1337/announce"), list)
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(250)
        }
        throw AssertionError("Délai dépassé")
    }
}
