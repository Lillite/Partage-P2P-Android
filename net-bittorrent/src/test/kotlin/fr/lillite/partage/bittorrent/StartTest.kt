package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import kotlinx.coroutines.runBlocking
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
 * OPT-6 of the engine study: time to the first data when most known peers are dead.
 * Dead peers are addresses whose SYN gets no answer: a listening socket whose accept queue
 * is full drops new SYNs, so a connection attempt to it waits for the full timeout.
 */
class StartTest {
    private fun blackHole(): Pair<ServerSocket, List<Socket>> {
        val server = ServerSocket(); server.bind(InetSocketAddress("0.0.0.0", TestPorts.free()), 1)
        // Fill the accept queue (backlog + 1 on Linux); nothing is ever accepted.
        val fillers = (0 until 3).mapNotNull { runCatching { Socket().apply { connect(InetSocketAddress("127.0.0.1", server.localPort), 500) } }.getOrNull() }
        return server to fillers
    }

    private fun timeToFirstData(raw: Map<String, String>, dead: Int): Long = runBlocking {
        val root = Files.createTempDirectory("start").toFile()
        val (hole, fillers) = blackHole()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        File(seedDir, "a.bin").writeBytes(Random(3).nextBytes(4 * 1024 * 1024))
        val torrent = TorrentBuilder().path(File(seedDir, "a.bin")).generate().entry().bencode()
        val seedPort = TestPorts.free(); val leechPort = TestPorts.free()
        fun opts(port: Int, r: Map<String, String>) = BtSettings(
            listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
            addWebTorrentTrackers = false, utpOutgoing = false, rawOverrides = r,
        )
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, opts(seedPort, emptyMap()))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), opts(leechPort, raw))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            // The real seed comes last, behind every dead address.
            val peers = (1..dead).map { "127.0.${1 + it / 250}.${1 + it % 250}:${hole.localPort}" } + "127.0.0.1:$seedPort"
            val t0 = System.nanoTime()
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id" + peers.joinToString("") { "&x.pe=$it" })!!)
            waitFor(120) { leecher.transfers.value.any { it.id == id && it.progress > 0f } }
            (System.nanoTime() - t0) / 1_000_000
        } finally {
            seeder.close(); leecher.close(); fillers.forEach { it.close() }; hole.close(); root.deleteRecursively()
        }
    }

    @Test fun firstDataComesQuicklyDespiteDeadPeers() {
        val before = (1..5).map { timeToFirstData(mapOf("torrent_connect_boost" to "30"), 200) }.sorted()
        val now = (1..5).map { timeToFirstData(emptyMap(), 200) }.sorted()
        println("OPT-6 : premières données après ${before.average().toLong()} ms en moyenne avant ($before), ${now.average().toLong()} ms maintenant ($now)")
        // Every known peer is tried at once: the seed answers within the first second, every time.
        assertTrue("premières données en ${now.last()} ms au pire ($now)", now.last() < 2500)
        assertTrue("pas plus lent qu'avant", now.average() <= before.average())
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (condition()) return; Thread.sleep(20) }
        error("Délai dépassé ($seconds s)")
    }
}
