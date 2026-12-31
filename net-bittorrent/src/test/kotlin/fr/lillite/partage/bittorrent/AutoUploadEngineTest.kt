package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** OPT-3 in a real session: the DHT pings leave, the answers come back and are timed. */
class AutoUploadEngineTest {
    /**
     * libtorrent runs its DHT only on interfaces that have a gateway, never on loopback: the
     * sessions meet on this machine's own network address. (Connecting a UDP socket sends nothing.)
     */
    private val lan: String = java.net.DatagramSocket().use { it.connect(java.net.InetAddress.getByName("192.0.2.123"), 9); it.localAddress.hostAddress }

    private fun options(port: Int, peer: Int, auto: Boolean = true) = BtSettings(
        listenPort = port, dht = true, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        addWebTorrentTrackers = false, dhtBootstrapNodes = listOf("$lan:$peer"), autoUploadLimit = auto,
        rawOverrides = mapOf("dht_restrict_routing_ips" to "false", "dht_restrict_search_ips" to "false", "dht_ignore_dark_internet" to "false"),
    )

    /**
     * A small DHT on this machine: libtorrent keeps its bootstrap nodes out of the routing table,
     * so three sessions meet through a fourth one and then know each other.
     */
    @Test fun dhtPingsAreAnsweredAndTimed() {
        val root = Files.createTempDirectory("autoup").toFile()
        val rendezvous = TestPorts.free()
        val r = TorrentEngine(File(root, "r"), File(root, "r/dl"), options(rendezvous, TestPorts.free()))
        val engines = (0 until 3).map { i -> TorrentEngine(File(root, "n$i"), File(root, "n$i/dl"), options(TestPorts.free(), rendezvous)) }
        val a = engines[0]
        try {
            // The others first, so the rendezvous can hand them to the last one when it bootstraps.
            r.start(); engines.drop(1).forEach { it.start() }
            val joined = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < joined && r.dhtNodeCount() < 2) Thread.sleep(250)
            a.start()
            val end = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < end && a.pingAnswers < 5) Thread.sleep(250)
            println("OPT-3 : ${a.pingAnswers} pings DHT répondus sur ${a.pingsSentCount}, table ${a.dhtNodeCount()} nœuds")
            assertTrue("aucune réponse aux pings DHT", a.pingAnswers >= 5)
            // A free line: no limit set.
            assertEquals(0, a.autoUploadApplied)
        } finally {
            engines.forEach { it.close() }
            r.close()
            root.deleteTree()
        }
    }
}
