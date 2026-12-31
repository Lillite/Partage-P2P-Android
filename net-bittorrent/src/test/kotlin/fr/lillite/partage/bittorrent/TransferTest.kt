package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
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
    private val seedPort = TestPorts.free()
    private val leechPort = TestPorts.free()
    private fun options(port: Int) = BtSettings(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
    )

    @Test fun magnetTransferThenResumeAfterRestart() = runBlocking {
        val root = Files.createTempDirectory("bt").toFile()
        val payload = Random(42).nextBytes(3 * 1024 * 1024 + 123)
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        File(seedDir, "donnees.bin").writeBytes(payload)
        val torrent = TorrentBuilder().path(File(seedDir, "donnees.bin")).generate().entry().bencode()

        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, options(seedPort))
        val leecherData = File(root, "leech/data")
        val leecherDl = File(root, "leech/dl")
        var leecher = TorrentEngine(leecherData, leecherDl, options(leechPort))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            // The name, not the info-hash (the cheap status call leaves it empty).
            assertEquals("donnees.bin", seeder.transfers.value.first { it.id == id }.name)

            val magnet = "magnet:?xt=urn:btih:$id&dn=donnees.bin&x.pe=127.0.0.1:${TestPorts.listening(seeder)}"
            assertEquals(id, leecher.add(Links.parse(magnet)!!))
            waitFor(120) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            assertArrayEquals(payload, File(leecherDl, "donnees.bin").readBytes())
            assertEquals("donnees.bin", leecher.transfers.value.first { it.id == id }.name)

            // Restart: the torrent must come back from resume data, already complete.
            leecher.stop()
            assertTrue(File(leecherData, "resume/$id.resume").isFile)
            leecher = TorrentEngine(leecherData, leecherDl, options(leechPort))
            leecher.start()
            waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
        } finally {
            seeder.close(); leecher.close()
            root.deleteTree()
        }
    }

    /** v1-only, v2-only (BEP 52) and hybrid torrents, each fetched from a magnet link. */
    @Test fun v1V2AndHybridTorrents() = runBlocking {
        val kinds = listOf(
            "v1" to TorrentBuilder.V1_ONLY,
            "v2" to TorrentBuilder.V2_ONLY,
            "hybride" to org.libtorrent4j.swig.create_flags_t(),
        )
        val root = Files.createTempDirectory("btv2").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, options(seedPort))
        val leecherDl = File(root, "leech/dl")
        val leecher = TorrentEngine(File(root, "leech/data"), leecherDl, options(leechPort))
        try {
            seeder.start(); leecher.start()
            kinds.forEachIndexed { n, (name, flags) ->
                val payload = Random(n).nextBytes(1024 * 1024 + n)
                val file = File(seedDir, "$name.bin").apply { writeBytes(payload) }
                val bytes = TorrentBuilder().path(file).flags(flags).generate().entry().bencode()
                val info = org.libtorrent4j.TorrentInfo(bytes)
                val id = seeder.addTorrentBytes(bytes)
                waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }

                val hashes = info.swig().info_hashes()
                val xt = buildList {
                    if (hashes.has_v1()) add("xt=urn:btih:" + hashes.getV1().to_hex())
                    if (hashes.has_v2()) add("xt=urn:btmh:1220" + hashes.getV2().to_hex())
                }.joinToString("&")
                val magnet = "magnet:?$xt&dn=$name.bin&x.pe=127.0.0.1:${TestPorts.listening(seeder)}"
                assertEquals(name, id, leecher.add(Links.parse(magnet)!!))
                waitFor(120) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
                assertArrayEquals(name, payload, File(leecherDl, "$name.bin").readBytes())
                leecher.pause(id)
                waitFor(30) { leecher.transfers.value.any { it.id == id && it.state == TransferState.FINISHED } }
            }
        } finally {
            seeder.close(); leecher.close()
            root.deleteTree()
        }
    }

    @Test fun fallbackTrackersAreSanitized() {
        val list = Trackers.sanitize(sequenceOf(
            "udp://tracker.opentrackr.org:1337/announce", "", "# commentaire",
            "javascript:alert(1)", "udp://sansport/announce", "udp://tracker.opentrackr.org:1337/announce",
        ))
        assertEquals(listOf("udp://tracker.opentrackr.org:1337/announce"), list)
        // WebTorrent trackers (wss://) are kept, with or without an explicit port; ws:// is not.
        assertEquals(listOf("wss://tracker.openwebtorrent.com:443", "wss://tracker.webtorrent.dev/announce"),
            Trackers.sanitize(sequenceOf("wss://tracker.openwebtorrent.com:443", "ws://clair.example:80", "wss://tracker.webtorrent.dev/announce")))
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
