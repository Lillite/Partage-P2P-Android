package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** OPT-16, OPT-17: a fast start that spares the box; one test per native patch 0020 to 0023, and the pace set by the engine. */
class DemarrageRapideTest {
    private val root: File = Files.createTempDirectory("demarrage").toFile()
    private val toClose = ArrayList<AutoCloseable>()

    @After fun close() {
        toClose.asReversed().forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private val quiet = BtSettings(dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false)

    private fun engine(name: String, s: BtSettings, dl: File = File(root, "$name/dl")): TorrentEngine =
        TorrentEngine(File(root, "$name/data"), dl, s.copy(listenPort = TestPorts.free())).also {
            toClose += AutoCloseable { it.close() }
            it.start()
        }

    /** A seed with one file; returns its engine and the info-hash. */
    private fun seed(s: BtSettings): Pair<TorrentEngine, String> {
        val dir = File(root, "seed/dl").apply { mkdirs() }
        File(dir, "a.bin").writeBytes(Random(3).nextBytes(4 * 1024 * 1024))
        val torrent = TorrentBuilder().path(File(dir, "a.bin")).generate().entry().bencode()
        val seeder = engine("seed", s, dir)
        val id = runBlocking { seeder.addTorrentBytes(torrent) }
        waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
        return seeder to id
    }

    private fun firstData(leecher: TorrentEngine, id: String, peers: List<String>): Long {
        val t0 = System.nanoTime()
        runBlocking { leecher.add(Links.parse("magnet:?xt=urn:btih:$id" + peers.joinToString("") { "&x.pe=$it" })!!) }
        waitFor(90) { leecher.transfers.value.any { it.id == id && it.progress > 0f } }
        return (System.nanoTime() - t0) / 1_000_000
    }

    /** A port whose accept queue is full: calls to it are never answered. */
    private fun silentPort(): Int {
        val server = ServerSocket().apply { bind(InetSocketAddress("0.0.0.0", TestPorts.free()), 1) }
        toClose += server
        repeat(3) {
            val filler = Socket().also { s -> toClose += s }
            runCatching { filler.connect(InetSocketAddress("127.0.0.1", server.localPort), 300) }
        }
        return server.localPort
    }

    private fun silentPeers(n: Int, port: Int, from: Int = 0) = (from + 1..from + n).map { "127.1.${it / 250}.${1 + it % 250}" to port }

    /** A tracker that gives every torrent its own list of peers. */
    private fun tracker(peers: (Int) -> List<Pair<String, Int>>): String {
        val asked = HashMap<String, Int>()
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/announce") { x ->
            val hash = x.requestURI.rawQuery.substringAfter("info_hash=").substringBefore('&')
            val n = synchronized(asked) { asked.getOrPut(hash) { asked.size } }
            val list = peers(n)
            val compact = ByteArray(list.size * 6)
            list.forEachIndexed { i, (ip, port) ->
                InetAddress.getByName(ip).address.copyInto(compact, i * 6)
                compact[i * 6 + 4] = (port shr 8).toByte()
                compact[i * 6 + 5] = port.toByte()
            }
            val body = "d8:intervali1800e5:peers${compact.size}:".toByteArray() + compact + "e".toByteArray()
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        http.start()
        toClose += AutoCloseable { http.stop(0) }
        return "http://127.0.0.1:${http.address.port}/announce"
    }

    /** Patch 0020: a peer that ignores µTP is called over TCP as soon as µTP gives up, not when its turn comes again after all the others. */
    @Test fun aPeerWithoutUtpIsCalledOverTcpAtOnce() {
        val (seeder, id) = seed(quiet.copy(utpIncoming = false))
        val dead = silentPeers(150, silentPort()).map { "${it.first}:${it.second}" }
        val slow = quiet.copy(connectionsPerSecond = 5, connectBurstPerSecond = 5, torrentConnectBoost = 200)
        val ms = firstData(engine("leech", slow), id, dead + "127.0.0.1:${TestPorts.listening(seeder)}")
        println("OPT-17 : pair sans µTP, premières données après $ms ms")
        assertTrue("$ms ms", ms < 10_000)
    }

    /** Patch 0022: silent peers past the torrent's connections do not keep the seed out. */
    @Test fun silentPeersNoLongerHoldEveryPlace() {
        val (seeder, id) = seed(quiet)
        val dead = silentPeers(150, silentPort()).map { "${it.first}:${it.second}" }
        val s = quiet.copy(utpOutgoing = false, connectionsPerTorrent = 40, unansweredPerTorrent = 400, peerConnectTimeout = 15)
        val real = "127.0.0.1:${TestPorts.listening(seeder)}"
        val ms = firstData(engine("leech", s), id, dead + real)
        println("OPT-17 : 150 pairs muets pour 40 places, premières données après $ms ms")
        assertTrue("$ms ms", ms < 10_000)
    }

    /** Patch 0022: the peers really connected stay within the torrent's own maximum. */
    @Test fun theMaximumPerTorrentStillHolds() {
        val (seeder, id) = seed(quiet)
        val others = (1..6).map { engine("autre$it", quiet) }
        others.forEach { firstData(it, id, listOf("127.0.0.1:${TestPorts.listening(seeder)}")) }
        val mine = engine("leech", quiet.copy(connectionsPerTorrent = 3, multipleConnectionsPerIp = true, downloadLimit = 64 * 1024, limitLanPeers = true))
        firstData(mine, id, (others + seeder).map { "127.0.0.1:${TestPorts.listening(it)}" })
        var most = 0
        repeat(40) {
            most = maxOf(most, (mine.insights.counters.value["peer.num_peers_connected"] ?: 0).toInt())
            Thread.sleep(100)
        }
        assertTrue("$most pairs connectés pour 3 places", most in 1..3)
    }

    /** Patch 0022: peers that call us meanwhile do not go past the maximum either, however many silent ones are waited for. */
    @Test fun theMaximumHoldsWhenPeersCallUsToo() {
        val (seeder, id) = seed(quiet)
        val dead = silentPeers(100, silentPort()).map { "${it.first}:${it.second}" }
        val few = quiet.copy(utpOutgoing = false, connectionsPerTorrent = 3, unansweredPerTorrent = 150, multipleConnectionsPerIp = true, downloadLimit = 64 * 1024, limitLanPeers = true, peerConnectTimeout = 60)
        val mine = engine("leech", few)
        firstData(mine, id, dead + "127.0.0.1:${TestPorts.listening(seeder)}")
        val me = "127.0.0.1:${TestPorts.listening(mine)}"
        (1..8).map { engine("autre$it", quiet) }.forEach { firstData(it, id, listOf("127.0.0.1:${TestPorts.listening(seeder)}", me)) }
        var over = 0
        var pending = 0L
        repeat(40) {
            val c = mine.insights.counters.value
            if ((c["peer.num_peers_connected"] ?: 0) > 3) over++
            pending = maxOf(pending, c["peer.num_peers_half_open"] ?: 0)
            Thread.sleep(100)
        }
        assertTrue("des pairs muets attendus en même temps : $pending", pending > 20)
        // one may still be closing while the one that takes its place is let in
        println("OPT-17 : maximum de 3 pairs dépassé $over fois sur 40, $pending pairs muets en attente")
        assertTrue("au-dessus de 3 pairs $over fois sur 40", over <= 4)
    }

    /** Patch 0023: torrents that start together share one burst of calls. */
    @Test fun torrentsStartedTogetherShareTheBurst() {
        val port = silentPort()
        val url = tracker { n -> silentPeers(150, port, from = n * 150) }
        val e = engine("leech", quiet.copy(utpOutgoing = false, connectionsLimit = 5000, connectionsPerSecond = 1, connectBurstPerSecond = 1, protectBox = false, torrentConnectBoost = 200, activeDownloads = 20, activeLimit = 20))
        for (i in 1..8) runBlocking { e.add(Links.parse("magnet:?xt=urn:btih:${"%040x".format(i)}&tr=$url")!!) }
        waitFor(20) { boosts(e) > 0 }
        Thread.sleep(4_000)
        val called = boosts(e)
        println("OPT-17 : 8 torrents, $called pairs appelés d'un coup (1 200 connus)")
        // 200, plus the one per second given back
        assertTrue("$called", called in 150..215)
    }

    private fun boosts(e: TorrentEngine) = e.insights.counters.value["peer.boost_connection_attempts"] ?: 0

    /** Patch 0021: the peers a tracker names are not all asked at the same instant if they are DHT nodes. */
    @Test fun peersAreAskedForTheDhtLittleByLittle() {
        // libtorrent's DHT leaves from the address that has the default route, which reaches neither 127.0.0.1
        // nor a Docker bridge; a connected UDP socket tells which one it is, without sending anything
        val own = DatagramSocket().apply { connect(InetSocketAddress("198.51.100.1", 9)) }.use { it.localAddress }
        val sockets = (1..300).map { DatagramSocket(0, own).also { s -> toClose += s } }
        val pinged = AtomicInteger()
        val url = tracker { sockets.map { own.hostAddress!! to it.localPort } }
        sockets.forEach { s ->
            Thread {
                val p = DatagramPacket(ByteArray(2048), 2048)
                runCatching {
                    while (true) {
                        p.length = 2048
                        s.receive(p)
                        if ("1:y1:q" in String(p.data, 0, p.length, Charsets.ISO_8859_1)) {
                            pinged.incrementAndGet()
                            return@runCatching
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
        }
        val e = engine("leech", quiet.copy(dht = true, dhtBootstrapNodes = emptyList(), utpOutgoing = false, dhtIndexer = false, protectBox = false, autoUploadLimit = false))
        runBlocking { e.add(Links.parse("magnet:?xt=urn:btih:${"%040x".format(9)}&tr=$url")!!) }
        waitFor(20) { pinged.get() > 0 }
        Thread.sleep(1_000)
        val first = pinged.get()
        println("OPT-16 : $first pairs sur 300 interrogés pour la DHT dans la première seconde")
        assertTrue("$first", first in 20..90)
    }

    /** OPT-21: the fast pace is there as soon as the download is added, not at the next step two seconds later. */
    @Test fun theFasterPaceStartsWithTheDownload() {
        val e = engine("leech", quiet.copy(connectionsPerSecond = 20, connectBurstPerSecond = 120))
        waitFor(20) { e.callPace != null }
        for (n in 5..8) {
            assertEquals(20, e.callPace!!.perSecond)
            runBlocking { e.add(Links.parse("magnet:?xt=urn:btih:${"%040x".format(n)}")!!) }
            assertEquals(120, e.callPace!!.perSecond)
            assertEquals("120", applied(e, "connection_speed"))
            runBlocking { e.remove("%040x".format(n), true) }
            waitFor(20) { e.callPace!!.perSecond == 20 }
        }
    }

    /** The faster pace is for downloads; a value forced by name in the expert list always wins. */
    @Test fun theFasterPaceIsOnlyForDownloads() {
        val e = engine("leech", quiet.copy(connectionsPerSecond = 20, connectBurstPerSecond = 120))
        waitFor(20) { e.callPace != null }
        assertEquals(20, e.callPace!!.perSecond)
        runBlocking { e.add(Links.parse("magnet:?xt=urn:btih:${"%040x".format(5)}")!!) }
        waitFor(20) { e.callPace!!.perSecond == 120 }
        assertEquals("120", applied(e, "connection_speed"))
        runBlocking { e.remove("%040x".format(5), true) }
        waitFor(20) { e.callPace!!.perSecond == 20 }
        assertEquals("20", applied(e, "connection_speed"))

        val forced = engine("forcé", quiet.copy(connectionsPerSecond = 20, connectBurstPerSecond = 120, rawOverrides = mapOf("connection_speed" to "7", BtSettings.HALF_OPEN to "9")))
        runBlocking { forced.add(Links.parse("magnet:?xt=urn:btih:${"%040x".format(5)}")!!) }
        waitFor(20) { forced.callPace?.perSecond == 120 }
        assertEquals("7", applied(forced, "connection_speed"))
        assertEquals("9", applied(forced, BtSettings.HALF_OPEN))
    }

    private fun applied(e: TorrentEngine, name: String): String = e.appliedSetting(name)

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(20)
        }
        error("Délai dépassé ($seconds s)")
    }
}
