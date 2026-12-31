package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.PeerSpeedMemory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.random.Random

/**
 * CX-22 and CX-23: the speed of each peer is remembered per public torrent, and when the torrent
 * comes back the fastest of last time are contacted first. Private torrents are left alone.
 */
class HistoriquePairsBtTest {
    // limitLanPeers: on 127.0.0.1 libtorrent would otherwise ignore the limit (local peer class)
    private fun opts(port: Int, limit: Int = 0) = BtSettings(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        addWebTorrentTrackers = false, utpOutgoing = false, downloadLimit = limit, limitLanPeers = limit > 0,
    )

    private fun waitFor(seconds: Int, what: String = "", condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(20)
        }
        error("Délai dépassé ($seconds s) $what")
    }

    /** A listening socket whose accept queue is full: connection attempts to it get no answer (StartTest). */
    private fun blackHole(): Pair<ServerSocket, List<Socket>> {
        val server = ServerSocket(); server.bind(InetSocketAddress("0.0.0.0", TestPorts.free()), 1)
        val fillers = (0 until 3).mapNotNull { runCatching { Socket().apply { connect(InetSocketAddress("127.0.0.1", server.localPort), 500) } }.getOrNull() }
        return server to fillers
    }

    /**
     * Time to the first data behind [DEAD] dead peers, the seed being known only from the memory
     * of last time ([remembered]) or not at all (null when no byte came in [CONTROL_MS]).
     */
    private fun timeToFirstData(remembered: Boolean): Long? = runBlocking {
        val root = Files.createTempDirectory("historique").toFile()
        val (hole, fillers) = blackHole()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        File(seedDir, "a.bin").writeBytes(Random(5).nextBytes(4 * 1024 * 1024))
        val torrent = TorrentBuilder().path(File(seedDir, "a.bin")).generate().entry().bencode()
        val seedPort = TestPorts.free()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, opts(seedPort))
        val leechData = File(root, "leech/data")
        try {
            seeder.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60, "graine prête") { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            if (remembered) PeerSpeedMemory(File(leechData.apply { mkdirs() }, "vitesses-pairs.tsv"), runStart = 0)
                .apply { record(id, "127.0.0.1:$seedPort", 2_000_000, now = 1); save() }
            val leecher = TorrentEngine(leechData, File(root, "leech/dl"), opts(TestPorts.free()))
            try {
                leecher.start()
                // the seed is in no link: only the memory can bring it, in the first connection round
                val deadPeers = (1..DEAD).map { "127.0.${1 + it / 250}.${1 + it % 250}:${hole.localPort}" }
                val t0 = System.nanoTime()
                leecher.add(Links.parse("magnet:?xt=urn:btih:$id" + deadPeers.joinToString("") { "&x.pe=$it" })!!)
                val got = runCatching {
                    waitFor(if (remembered) 120 else (CONTROL_MS / 1000).toInt(), "premières données") { leecher.transfers.value.any { it.id == id && it.progress > 0f } }
                }.isSuccess
                val ms = (System.nanoTime() - t0) / 1_000_000
                assertEquals("graine retenue ajoutée", if (remembered) 1 else 0, leecher.rememberedConnects)
                if (got) ms else null
            } finally { leecher.close() }
        } finally {
            seeder.close()
            fillers.forEach { it.close() }
            hole.close()
            root.deleteTree()
        }
    }

    @Test fun fastPeerOfLastTimeComesFirst() {
        val without = timeToFirstData(remembered = false)
        val after = (1..3).map { timeToFirstData(remembered = true) ?: error("graine retenue jamais atteinte en 120 s") }.sorted()
        println("Mesure CX-23 : $DEAD pairs morts, premières données après $after ms par le pair retenu (sans historique : ${without ?: "rien en $CONTROL_MS ms"})")
        assertEquals("sans historique, la graine n'est connue de personne", null, without)
        fr.lillite.partage.core.MeasureLog.note("cx_pairs_retenus_ms" to after.average())
        assertTrue("premières données en ${after.last()} ms au pire ($after)", after.last() < 2_500)
    }

    /** The speed seen while downloading is written down, and a private torrent is never noted nor helped. */
    @Test fun speedsAreRememberedForPublicTorrentsOnly() = runBlocking {
        val root = Files.createTempDirectory("historique2").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        File(seedDir, "pub.bin").writeBytes(Random(6).nextBytes(8 * 1024 * 1024))
        File(seedDir, "priv.bin").writeBytes(Random(7).nextBytes(8 * 1024 * 1024))
        val pub = TorrentBuilder().path(File(seedDir, "pub.bin")).generate().entry().bencode()
        val priv = TorrentBuilder().path(File(seedDir, "priv.bin")).setPrivate(true).generate().entry().bencode()
        val seedPort = TestPorts.free()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, opts(seedPort))
        // slow enough that both downloads last past the 30 s note
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), opts(TestPorts.free(), limit = 150_000))
        var closed = false
        try {
            seeder.start(); leecher.start()
            val pubId = seeder.addTorrentBytes(pub)
            val privId = seeder.addTorrentBytes(priv)
            waitFor(60, "graines prêtes") { seeder.transfers.value.count { it.progress >= 1f } == 2 }
            leecher.addTorrentBytes(pub); leecher.addTorrentBytes(priv)
            leecher.connectPeer(pubId, "127.0.0.1", seedPort)
            leecher.connectPeer(privId, "127.0.0.1", seedPort)
            waitFor(90, "vitesse notée") { leecher.peerSpeeds.speed(pubId, "127.0.0.1:$seedPort") > 0 }
            assertEquals("rien de noté pour le torrent privé", 0, leecher.peerSpeeds.fastest(privId, 10).size)
            // the memory reaches the disk when the engine stops (atomic write), for the next start
            leecher.close(); closed = true
            val saved = File(root, "leech/data/vitesses-pairs.tsv").readText()
            assertTrue("vitesse du torrent public enregistrée", saved.contains(pubId))
            assertTrue("rien du torrent privé sur le disque", !saved.contains(privId))
        } finally {
            if (!closed) leecher.close()
            seeder.close()
            root.deleteTree()
        }
    }

    /** A private torrent coming back gets no remembered peer, even if one was written for it by hand. */
    @Test fun privateTorrentIsNeverHelped() = runBlocking {
        val root = Files.createTempDirectory("historique3").toFile()
        val src = File(root, "src").apply { mkdirs() }
        File(src, "p.bin").writeBytes(Random(8).nextBytes(1024 * 1024))
        val priv = TorrentBuilder().path(File(src, "p.bin")).setPrivate(true).generate().entry().bencode()
        val data = File(root, "data").apply { mkdirs() }
        val probe = TorrentEngine(File(root, "probe"), File(root, "probe-dl"), opts(TestPorts.free()))
        val id = try { probe.start(); probe.addTorrentBytes(priv) } finally { probe.close() }
        PeerSpeedMemory(File(data, "vitesses-pairs.tsv"), runStart = 0).apply { record(id, "127.0.0.1:9", 1_000_000, now = 1); save() }
        val e = TorrentEngine(data, File(root, "dl"), opts(TestPorts.free()))
        try {
            e.start()
            e.addTorrentBytes(priv)
            waitFor(20, "torrent ajouté") { e.transfers.value.any { it.id == id } }
            Thread.sleep(1_000)
            assertEquals(0, e.rememberedConnects)
        } finally { e.close()
            root.deleteTree() }
    }
}

/** Dead peers in front of the seed: fewer than libtorrent's first round of connections (200). */
private const val DEAD = 150

/** How long the control run without memory waits for a byte that must not come. */
private const val CONTROL_MS = 5_000L
