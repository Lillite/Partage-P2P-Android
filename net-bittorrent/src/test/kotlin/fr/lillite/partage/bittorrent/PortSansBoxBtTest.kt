package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.OutsideFailure
import fr.lillite.partage.core.net.OutsidePort
import fr.lillite.partage.core.net.OutsideState
import fr.lillite.partage.core.net.OutsideWays
import fr.lillite.partage.core.net.SharedPort
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** TM-11 in BitTorrent (patch 0024): the port opened without the box is the one trackers and the DHT get. */
class PortSansBoxBtTest {
    private val here = InetAddress.getByName("127.0.0.1")
    private val root: File = Files.createTempDirectory("sansboxbt").toFile()
    private val closers = mutableListOf<AutoCloseable>()

    @After fun tearDown() {
        closers.asReversed().forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private fun daemon(run: () -> Unit) = Thread { runCatching(run) }.apply {
        isDaemon = true
        start()
    }

    /** A STUN server over TCP that sees everyone at 198.51.100.7:[seen]; [from] holds the ports of its clients. */
    private inner class StunServer(@Volatile var seen: Int = PUBLIC) {
        val from = CopyOnWriteArrayList<Int>()
        private val socket = ServerSocket(0, 50, here).also { closers += it }
        val address = "127.0.0.1:${socket.localPort}"

        init {
            daemon {
                while (true) {
                    val c = socket.accept()
                    daemon { serve(c) }
                }
            }
        }

        private fun serve(c: Socket) = c.use {
            from += c.port
            val input = DataInputStream(c.getInputStream())
            while (true) {
                val q = ByteArray(20).also { b -> input.readFully(b) }
                val magic = 0x2112A442
                c.getOutputStream().write(
                    ByteBuffer.allocate(32).putShort(0x0101).putShort(12).putInt(magic).put(q, 8, 12).putShort(0x0020).putShort(8).put(0).put(1)
                        .putShort((seen xor (magic ushr 16)).toShort()).putInt(0xC6336407.toInt() xor magic).array(),
                )
            }
        }
    }

    /** An HTTP tracker: the port of each announce, in order. */
    private inner class Tracker {
        val ports = CopyOnWriteArrayList<Int>()
        private val server = HttpServer.create(InetSocketAddress(here, 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/announce"

        init {
            server.createContext("/announce") { ex ->
                ex.requestURI.rawQuery.split('&').first { it.startsWith("port=") }.let { ports += it.substringAfter('=').toInt() }
                val body = "d8:intervali1800e12:min intervali1e5:peers0:e".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()
            closers += AutoCloseable { server.stop(0) }
        }
    }

    /** The only node of a DHT: keeps the raw announce_peer messages it gets. */
    private inner class DhtNode {
        private val socket = DatagramSocket(0, here).also { closers += it }
        val address = "127.0.0.1:${socket.localPort}"
        val announces = CopyOnWriteArrayList<String>()

        init {
            daemon {
                val id = "2:id20:" + "n".repeat(20)
                while (true) {
                    val p = DatagramPacket(ByteArray(2_048), 2_048).also { socket.receive(it) }
                    val q = String(p.data, 0, p.length, Charsets.ISO_8859_1)
                    val tx = Regex("1:t(\\d+):").find(q)?.let { m -> q.substring(m.range.last + 1).take(m.groupValues[1].toInt()) } ?: continue
                    if ("13:announce_peer" in q) announces += q
                    val more = if ("9:get_peers" in q) "5:nodes0:5:token4:jeto" else if ("9:find_node" in q) "5:nodes0:" else ""
                    val answer = "d1:rd$id${more}e1:t${tx.length}:${tx}1:y1:re".toByteArray(Charsets.ISO_8859_1)
                    socket.send(DatagramPacket(answer, answer.size, p.socketAddress))
                }
            }
        }
    }

    private val tested = CopyOnWriteArrayList<Int>()

    private fun engine(stun: List<StunServer>, open: (Int) -> Boolean?, dht: DhtNode? = null, change: BtSettings.() -> BtSettings = { this }): TorrentEngine {
        assumeTrue(SharedPort.supported)
        val settings = BtSettings(
            listenPort = TestPorts.free(), networkInterface = "127.0.0.1", dht = dht != null, dhtBootstrapNodes = listOfNotNull(dht?.address), lsd = false, upnp = false,
            natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false, webtorrentStunServer = "",
        ).change()
        val ways = OutsideWays(
            stun.map { it.address }, OutsidePort.Times(keepMs = 200, reconnectMs = 100, lostMs = 1_000, lookMs = 100, againMs = 60_000), settleMs = 0,
        ) { p, _, _ ->
            tested += p
            open(p)
        }
        return TorrentEngine(File(root, "data"), File(root, "dl").apply { mkdirs() }, settings, outsideWays = ways)
            .also {
                it.openWithoutBox = { true }
                closers += AutoCloseable { it.close() }
            }
    }

    private fun torrent(tracker: String?): ByteArray {
        val file = File(root, "dl/f.bin").apply { writeBytes(Random(4).nextBytes(300_000)) }
        return TorrentBuilder().path(file).apply { if (tracker != null) addTracker(tracker, 0) }.generate().entry().bencode()
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 40_000_000_000
        while (!ok()) {
            if (System.nanoTime() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(50)
        }
    }

    @Test fun theTrackerGetsThePublicPortThenTheOldOneAgain() {
        val stun = listOf(StunServer(), StunServer())
        val tracker = Tracker()
        val e = engine(stun, { it == PUBLIC })
        e.start()
        val own = e.listenPort()
        runBlocking { e.addTorrentBytes(torrent(tracker.url)) }
        waitFor("port public annoncé (${e.outsideState}, ${tracker.ports})") { PUBLIC in tracker.ports }
        assertEquals("le port d'écoute essayé d'abord, puis le public", listOf(own, PUBLIC), tested.toList())
        assertEquals("demandé depuis le port d'écoute", setOf(own), stun.flatMap { it.from }.toSet())
        assertTrue(e.outsideReport()!!, "ouvert ($PUBLIC)" in e.outsideReport()!!)
        Socket(here, own).use { assertTrue("le port d'écoute laisse toujours entrer", it.isConnected) }

        val seen = tracker.ports.size
        e.openWithoutBox = { false }
        waitFor("port d'origine annoncé") { tracker.ports.size > seen && tracker.ports.last() == own }
        assertEquals(OutsideState.Idle, e.outsideState)
    }

    @Test fun theDhtGetsThePublicPortAndStillTheUtpOne() {
        val dht = DhtNode()
        val e = engine(listOf(StunServer(), StunServer()), { it == PUBLIC }, dht)
        e.start()
        runBlocking { e.addTorrentBytes(torrent(null)) }
        waitFor("annonce du port public (${e.outsideState})") { dht.announces.any { "4:porti${PUBLIC}e" in it && "12:implied_porti1e" !in it } }
        waitFor("annonce du port µTP") { dht.announces.any { "12:implied_porti1e" in it && "4:porti${PUBLIC}e" !in it } }
    }

    @Test fun anOpenPortIsLeftAsItIs() {
        val stun = listOf(StunServer(), StunServer())
        val e = engine(stun, { true })
        e.start()
        waitFor("port essayé") { tested.isNotEmpty() }
        Thread.sleep(1_000)
        assertEquals("une seule demande au service", listOf(e.listenPort()), tested.toList())
        assertTrue(stun.all { it.from.isEmpty() })
    }

    @Test fun aClosedPublicPortIsNeverAnnounced() {
        val tracker = Tracker()
        val e = engine(listOf(StunServer(), StunServer()), { false })
        e.start()
        runBlocking { e.addTorrentBytes(torrent(tracker.url)) }
        waitFor("échec") { e.outsideState == OutsideState.Failed(OutsideFailure.FILTERED) }
        waitFor("annonce") { tracker.ports.isNotEmpty() }
        assertEquals(setOf(e.listenPort()), tracker.ports.toSet())
    }

    @Test fun anotherNetworkTriesAgainEvenWithTheUploadLimited() {
        val tracker = Tracker()
        var way = false
        val e = engine(listOf(StunServer(), StunServer()), { way && it == PUBLIC })
        e.start()
        runBlocking { e.addTorrentBytes(torrent(tracker.url)) }
        waitFor("échec sur le premier réseau") { e.outsideState is OutsideState.Failed }
        way = true
        e.autoUploadApplied = 50_000 // the automatic limit of the first network
        e.networkChanged()
        waitFor("ouvert sur le second") { PUBLIC in tracker.ports }
        val seen = tracker.ports.size
        way = false
        e.autoUploadApplied = 50_000
        e.networkChanged()
        waitFor("réannoncé") { tracker.ports.size > seen }
        assertEquals("jamais l'ancien port public sur le nouveau réseau", setOf(e.listenPort()), tracker.ports.drop(seen).toSet())
    }

    @Test fun nothingIsTriedThroughAProxy() {
        val stun = listOf(StunServer(), StunServer())
        val e = engine(stun, { false }) { copy(proxyType = ProxyType.SOCKS5, proxyHost = "127.0.0.1", proxyPort = 9) }
        e.start()
        Thread.sleep(2_500)
        assertTrue(tested.isEmpty())
        assertTrue(stun.all { it.from.isEmpty() })
        assertFalse(e.outsideState is OutsideState.Open)
    }

    private companion object {
        const val PUBLIC = 40_123
    }
}
