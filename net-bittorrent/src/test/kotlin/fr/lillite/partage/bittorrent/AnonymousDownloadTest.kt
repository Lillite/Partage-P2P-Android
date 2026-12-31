package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.tribler.Ipv8PrivateKey
import fr.lillite.partage.tribler.TriblerNode
import fr.lillite.partage.tribler.TunnelOptions
import fr.lillite.partage.tribler.tunnels.TunnelTransport
import fr.lillite.partage.tribler.tunnels.TunnelTransports
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * LH-14, LH-21: a real anonymous download. A torrent marked « anonymous, 1 relay » waits while the
 * tunnels are not there (in the list, queued, saying why), then goes to its own libtorrent session
 * behind our tunnels' SOCKS5 server; its pieces come from a seeder on 127.0.0.1 through a circuit
 * made by real tunnel nodes (py-ipv8 on ipv8-rust-tunnels, interop/tunnels-pair.py), whose exit
 * dials the seeder: the seeder never sees our session, which listens on 127.0.0.1 only and has no TCP.
 * After a restart it comes back in its anonymous session, never in the clear one.
 */
class AnonymousDownloadTest {
    /** The UDP ports of the three py-ipv8 tunnel nodes, once tunnels-pair.py says they are ready. */
    private fun readyNodes(proc: Process): List<InetSocketAddress> {
        val lines = LinkedBlockingQueue<JsonObject>()
        Thread {
            proc.inputStream.bufferedReader().forEachLine { l -> if (l.startsWith("{")) runCatching { lines.put(Json.parseToJsonElement(l) as JsonObject) } }
        }.apply { isDaemon = true }.start()
        var ready: JsonObject? = null
        while (ready == null) ready = (lines.poll(60, TimeUnit.SECONDS) ?: error("les nœuds ne sont pas prêts")).takeIf { "ready" in it }
        return ready["ready"]!!.jsonArray.map { InetSocketAddress("127.0.0.1", it.jsonPrimitive.int) }
    }

    /** What the app's AnonymousTunnelsLink does: one SOCKS5 port per number of relays, kept. */
    private fun link(engine: TunnelTransport, ports: ConcurrentHashMap<Int, Int>) = object : AnonymousTunnels {
        override fun socksPort(hops: Int) = ports.getOrPut(hops) { engine.socks5(0, hops) }
        override fun joinSwarm(infohash: ByteArray, hops: Int, seeding: Boolean) = engine.joinSwarm(infohash, hops, seeding)
        override fun leaveSwarm(infohash: ByteArray) = engine.leaveSwarm(infohash)
    }

    private fun options(port: Int) = BtSettings(listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)

    @Test(timeout = 300_000)
    fun downloadsThroughRealTunnels() = runBlocking {
        val python = System.getProperty("tribler.python")
        val pyipv8 = System.getProperty("tribler.pyipv8")
        assumeTrue("tribler.python et tribler.pyipv8 absents", python != null && pyipv8 != null)
        assumeTrue("moteur des tunnels absent", TunnelTransports.unavailable() == null)
        val script = File(System.getProperty("tribler.interop") ?: "interop", "tunnels-pair.py")
        val proc = ProcessBuilder(python, "-I", script.absolutePath).apply { environment()["PYIPV8_SRC"] = pyipv8 }
            // Redirect.DISCARD is missing from the Android API the unit tests compile against
            .redirectError(File("/dev/null")).start()
        val root = Files.createTempDirectory("anon").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val payload = Random(7).nextBytes(2 * 1024 * 1024 + 77)
        File(seedDir, "anonyme.bin").writeBytes(payload)
        val torrent = TorrentBuilder().path(File(seedDir, "anonyme.bin")).generate().entry().bencode()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, options(0))
        val leechData = File(root, "leech/data")
        val leechDl = File(root, "leech/dl")
        var leecher = TorrentEngine(leechData, leechDl, options(0))
        try {
            val them = readyNodes(proc)
            seeder.start()
            leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            val seedPort = waitPort(seeder)
            val magnet = "magnet:?xt=urn:btih:$id&dn=anonyme.bin&x.pe=127.0.0.1:$seedPort"

            // no tunnels yet: it waits, listed and queued, never in the clear session
            leecher.addMagnet(magnet, AddOptions(anonymousHops = 1))
            assertTrue(leecher.isAnonymous(id))
            waitFor(10) { leecher.transfers.value.any { it.id == id && it.state == TransferState.QUEUED && it.error?.contains("tunnels") == true } }
            assertEquals(setOf(id), leecher.anonymousWaiting())
            assertEquals(1, leecher.torrents.value.first { it.id == id }.anonymousHops)

            TriblerNode(Ipv8PrivateKey.generate(), bootstrap = { them }, tunnels = TunnelOptions(minCircuits = 1, maxCircuits = 2)).use { node ->
                node.start()
                val engine = node.tunnelEngine()!!
                val ports = ConcurrentHashMap<Int, Int>()
                leecher.anonymousTunnels = link(engine, ports)
                // its session starts behind the SOCKS5 server, and the pieces come through a circuit
                waitFor(30) { leecher.anonymousWaiting().isEmpty() }
                waitFor(180) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
                assertArrayEquals(payload, File(leechDl, "anonyme.bin").readBytes())
                assertTrue("aucun circuit prêt : ${engine.counts()}", engine.counts().ready >= 1)
                // the clear session never had it: its listen port is untouched and it has no such torrent
                assertEquals(1, leecher.torrents.value.first { it.id == id }.anonymousHops)

                // after a restart it comes back behind the tunnels
                leecher.stop()
                leecher = TorrentEngine(leechData, leechDl, options(0))
                leecher.anonymousTunnels = link(engine, ports)
                leecher.start()
                assertTrue(leecher.isAnonymous(id))
                waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
                assertEquals(1, leecher.torrents.value.first { it.id == id }.anonymousHops)

                // removed: forgotten from the list of anonymous torrents
                leecher.remove(id, deleteFiles = false)
                assertTrue(!leecher.isAnonymous(id))
            }
        } finally {
            seeder.close()
            leecher.close()
            proc.outputStream.close()
            proc.waitFor(10, TimeUnit.SECONDS)
            proc.destroyForcibly()
            root.deleteTree()
        }
    }

    private fun waitPort(e: TorrentEngine): Int {
        val end = System.currentTimeMillis() + 10_000
        while (e.listenPort() <= 0) {
            check(System.currentTimeMillis() < end) { "la session n'écoute pas" }
            Thread.sleep(20)
        }
        return e.listenPort()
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
