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

/**
 * OPT-1, OPT-9 and OPT-10 of the engine study: a network change during a transfer, and a crash
 * in the middle of a download followed by a restart that must not check the whole torrent again.
 */
class RestartTest {
    private fun options(port: Int, limit: Int = 0) = BtSettings(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        addWebTorrentTrackers = false, downloadLimit = limit,
    )

    private class Swarm(root: File, size: Int) {
        val payload = Random(11).nextBytes(size)
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val torrent: ByteArray
        init {
            File(seedDir, "video.bin").writeBytes(payload)
            torrent = TorrentBuilder().path(File(seedDir, "video.bin")).generate().entry().bencode()
        }
    }

    @Test fun networkChangeKeepsTheTransferGoing() = runBlocking {
        val root = Files.createTempDirectory("net").toFile()
        val swarm = Swarm(root, 8 * 1024 * 1024)
        val seedPort = TestPorts.free(); val leechPort = TestPorts.free()
        val seeder = TorrentEngine(File(root, "seed/data"), swarm.seedDir, options(seedPort))
        val leechDl = File(root, "leech/dl")
        val leecher = TorrentEngine(File(root, "leech/data"), leechDl, options(leechPort, limit = 2 * 1024 * 1024))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(swarm.torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:${reachablePort(seeder)}")!!)
            waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress > 0.1f } }
            leecher.networkChanged()
            assertEquals(1, leecher.networkChanges)
            leecher.apply(options(leechPort))
            waitFor(120) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            assertArrayEquals(swarm.payload, File(leechDl, "video.bin").readBytes())
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    @Test fun crashMidDownloadResumesWithoutFullCheck() = runBlocking {
        val root = Files.createTempDirectory("crash").toFile()
        val swarm = Swarm(root, 16 * 1024 * 1024)
        val seedPort = TestPorts.free(); val leechPort = TestPorts.free()
        val seeder = TorrentEngine(File(root, "seed/data"), swarm.seedDir, options(seedPort))
        val leechData = File(root, "leech/data"); val leechDl = File(root, "leech/dl")
        var leecher = TorrentEngine(leechData, leechDl, options(leechPort, limit = 2 * 1024 * 1024))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(swarm.torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:${reachablePort(seeder)}")!!)
            waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress > 0.4f } }
            // What the periodic saves leave behind, then a crash: no orderly stop.
            leecher.saveResumeNow(); leecher.saveStateNow()
            waitFor(10) { File(leechData, "resume/$id.resume").isFile }
            Thread.sleep(500)
            val saved = leecher.transfers.value.first { it.id == id }.progress
            leecher.abandonLikeACrash()
            assertTrue(File(leechData, "session.state").isFile)

            leecher = TorrentEngine(leechData, leechDl, options(leechPort))
            leecher.start()
            val states = mutableSetOf<String>()
            val end = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < end) {
                leecher.rawState(id)?.let { states += it }
                if (leecher.transfers.value.any { it.id == id && it.progress >= 1f }) break
                Thread.sleep(20)
            }
            assertFalse("Revérification complète après le plantage : $states", "CHECKING_FILES" in states)
            assertTrue(leecher.transfers.value.any { it.id == id && it.progress >= 1f })
            assertTrue(saved > 0.3f)
            assertArrayEquals(swarm.payload, File(leechDl, "video.bin").readBytes())
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    /**
     * The port the seeder really listens on. [TestPorts.free] closes its probe before libtorrent
     * binds, so another process (the other unit test variant runs at the same time) or an outgoing
     * connection can take it in between; libtorrent then listens on a neighbouring port, and a
     * magnet aimed at the planned one never reaches the seeder (seen 15 Dec., 60 s without a byte).
     */
    private fun reachablePort(engine: TorrentEngine): Int {
        waitFor(10) { engine.listenPort() > 0 }
        val real = engine.listenPort()
        if (real != engine.listenPort) println("Port prévu ${engine.listenPort} pris : le seeder écoute sur $real")
        return real
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (condition()) return; Thread.sleep(50) }
        error("Délai dépassé ($seconds s)")
    }
}
