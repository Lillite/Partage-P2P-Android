package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * BEP 31 (patch 0003): a tracker that fails with « retry in » is asked again after the delay
 * it gave, in minutes, and never again when it says "never"; without the key, libtorrent's
 * usual wait applies.
 */
class TrackerRetryTest {
    private fun nextAnnounceAfterFailure(body: String): Long = runBlocking {
        val hits = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/announce") { ex ->
            hits.incrementAndGet()
            val b = body.toByteArray(Charsets.ISO_8859_1)
            ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        server.start()
        val root = Files.createTempDirectory("bep31").toFile()
        val src = File(root, "src").apply { mkdirs() }
        val file = File(src, "f.bin").apply { writeBytes(Random(1).nextBytes(256 * 1024)) }
        val url = "http://127.0.0.1:${server.address.port}/announce"
        val torrent = TorrentBuilder().path(file).addTracker(url, 0).generate().entry().bencode()
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        ))
        try {
            engine.start()
            val id = engine.addTorrentBytes(torrent)
            var next: Long? = null
            val end = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < end) {
                val t = engine.detail(id)?.trackers?.firstOrNull { it.url == url }
                // the answer has been read (its failure reason shown), not only a request made: a machine with
                // IPv6 also has an interface that cannot reach this IPv4 tracker and fails on its own
                if (hits.get() >= 1 && t != null && t.message.isNotBlank() && t.fails > 0 && (t.nextAnnounceIn ?: 0) > 0) { next = t.nextAnnounceIn; break }
                Thread.sleep(200)
            }
            println("BEP 31 : « $body » → prochaine annonce dans $next s ($hits requête(s))")
            next ?: throw AssertionError("le tracker n'a pas été interrogé")
        } finally {
            engine.close()
            server.stop(0)
            root.deleteTree()
        }
    }

    @Test fun retryInMinutesIsFollowed() {
        // 10 minutes; below libtorrent's 5-minute floor (min_announce_interval) the floor wins,
        // which is still compliant: asking later than allowed is fine.
        val n = nextAnnounceAfterFailure("d14:failure reason4:busy8:retry ini10ee")
        assertTrue("attendu ~600 s, obtenu $n", n in 580..605)
    }

    @Test fun retryNeverStopsAsking() {
        val n = nextAnnounceAfterFailure("d14:failure reason6:banned8:retry in5:nevere")
        assertTrue("attendu plusieurs jours, obtenu $n", n > 6L * 24 * 3600)
    }

    @Test fun withoutTheKeyTheUsualWaitApplies() {
        val n = nextAnnounceAfterFailure("d14:failure reason4:busye")
        assertTrue("attendu ~30 min, obtenu $n", n in 1700..1805)
    }
}
