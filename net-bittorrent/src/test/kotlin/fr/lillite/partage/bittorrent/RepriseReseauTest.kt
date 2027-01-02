package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The time BitTorrent takes to download again after a change of network. Each source is reached
 * through a [Relay], which can cut everything at once as Android does when a network goes away.
 */
class RepriseReseauTest {
    private val root: File = Files.createTempDirectory("reprise").toFile()
    private val toClose = ArrayList<AutoCloseable>()

    @After fun close() {
        toClose.asReversed().forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private val quiet = BtSettings(
        dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
        webtorrentStunServer = "", utpOutgoing = false, utpIncoming = false, limitLanPeers = true,
    )

    private fun engine(name: String, s: BtSettings, dl: File): TorrentEngine =
        TorrentEngine(File(root, "$name/data"), dl.apply { mkdirs() }, s.copy(listenPort = TestPorts.free())).also {
            toClose += AutoCloseable { it.close() }
            it.start()
        }

    private fun thread(run: () -> Unit) = Thread { runCatching(run) }.apply {
        isDaemon = true
        start()
    }

    /** A source seen at 127.1.0.[i], which passes everything on to the seed at [to]. */
    private inner class Relay(i: Int, private val to: Int) {
        private val host = InetAddress.getByName("127.1.0.$i")
        private val from = InetAddress.getByName("127.2.0.$i")
        private val server = ServerSocket().also {
            it.reuseAddress = true
            it.bind(InetSocketAddress(host, 0), 50)
            toClose += it
        }
        private val open: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

        /** No network: whoever calls is refused. */
        @Volatile var down = false
        val calls = AtomicInteger()
        val at = "${host.hostAddress}:${server.localPort}"

        init {
            thread {
                while (true) {
                    val c = server.accept()
                    if (down) {
                        reset(c)
                        continue
                    }
                    calls.incrementAndGet()
                    val s = Socket(InetAddress.getByName("127.0.0.1"), to, from, 0)
                    open += c
                    open += s
                    thread { pump(c, s) }
                    thread { pump(s, c) }
                }
            }
        }

        private fun pump(a: Socket, b: Socket) {
            try { a.getInputStream().copyTo(b.getOutputStream()) } finally {
                a.close()
                b.close()
                open -= a
                open -= b
            }
        }

        private fun reset(s: Socket) {
            s.setSoLinger(true, 0)
            s.close()
        }

        fun cut() = open.toList().forEach { runCatching { reset(it) } }
        val connected: Int get() = open.size / 2
    }

    private fun waitFor(what: String, seconds: Int = 100, ok: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!ok()) {
            if (System.nanoTime() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(10)
        }
    }

    private class Scene(val leech: TorrentEngine, val relays: List<Relay>, val id: String)

    private fun scene(n: Int): Scene {
        val size = 256 * 1024 * 1024
        val src = File(root, "seed/dl/f.bin").apply {
            parentFile.mkdirs()
            writeBytes(Random(1).nextBytes(size))
        }
        val torrent = TorrentBuilder().path(src).generate().entry().bencode()
        val seed = engine("seed", quiet.copy(uploadLimit = RATE), src.parentFile)
        val id = runBlocking { seed.addTorrentBytes(torrent) }
        waitFor("source prête") { seed.torrents.value.any { it.progress >= 1f } }
        val port = TestPorts.listening(seed)
        val relays = (1..n).map { Relay(it, port) }
        val leech = engine("leech", quiet, File(root, "leech/dl"))
        val peers = relays.joinToString("") { "&x.pe=${it.at}" }
        runBlocking { leech.add(Links.parse("magnet:?xt=urn:btih:$id$peers")!!) }
        waitFor("toutes les sources") { relays.all { it.connected > 0 } && leech.stats.value.sessionDownload > 4_000_000 }
        Thread.sleep(3_000)
        return Scene(leech, relays, id)
    }

    /** From the change told to the engine: ms until the first source, then all of them, then data. */
    private fun measure(s: Scene, what: String): Long {
        val t = System.nanoTime()
        fun ms() = (System.nanoTime() - t) / 1_000_000
        s.leech.networkChanged()
        val told = ms()
        waitFor("une source") { s.relays.any { it.connected > 0 } }
        val first = ms()
        waitFor("toutes les sources") { s.relays.all { it.connected > 0 } }
        val all = ms()
        println("Mesure reprise BitTorrent, $what : appel $told ms, 1re source $first ms, toutes $all ms")
        return all
    }

    @Test fun cutWithTheNetworkAndBackAtOnce() {
        val s = scene(12)
        s.relays.forEach { it.cut() }
        Thread.sleep(300)
        assertTrue(measure(s, "coupure nette") < 5_000)
    }

    @Test fun cutThenNothingForThreeSeconds() {
        val s = scene(12)
        s.relays.forEach {
            it.down = true
            it.cut()
        }
        Thread.sleep(3_000)
        s.relays.forEach { it.down = false }
        assertTrue(measure(s, "3 s sans réseau") < 5_000)
    }

    /** Mobile data to Wi-Fi: Android leaves the old connections open, over the mobile data. */
    @Test fun whatStaysOnTheOldNetworkMovesToTheNewOne() {
        val s = scene(12)
        s.leech.liveAddresses = { setOf(InetAddress.getByName("10.9.8.7")) }
        s.leech.alwaysHere = emptyList()
        val before = s.relays.map { it.calls.get() }
        s.leech.networkChanged()
        waitFor("toutes rappelées", 20) { s.relays.withIndex().all { (i, r) -> r.calls.get() > before[i] } }
        // the same addresses told again: nothing is cut
        Thread.sleep(1_500)
        val after = s.relays.map { it.calls.get() }
        s.leech.networkChanged()
        Thread.sleep(3_000)
        assertEquals(after, s.relays.map { it.calls.get() })
    }

    private companion object {
        const val RATE = 8 * 1024 * 1024
    }
}
