package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.SecondPath
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * VT-T15 (patch 0025): connections made through a second network. On a computer the second network is
 * another address of the machine, [MOBILE]: whoever is called sees which one was taken.
 */
class SecondReseauTest {
    private val root: File = Files.createTempDirectory("second").toFile()
    private val toClose = ArrayList<AutoCloseable>()

    @After fun close() {
        toClose.asReversed().forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private val quiet = BtSettings(
        dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
        webtorrentStunServer = "",
    )
    private val mobile = SecondPath(MOBILE, v6 = false)

    private fun engine(name: String, s: BtSettings = quiet, path: SecondPath? = null, dl: File = File(root, "$name/dl")): TorrentEngine =
        TorrentEngine(File(root, "$name/data"), dl.apply { mkdirs() }, s.copy(listenPort = TestPorts.free())).also {
            toClose += AutoCloseable { it.close() }
            if (path != null) assertTrue("moteur sans le correctif 0025", it.useSecondPath(path))
            it.start()
        }

    private fun content(size: Int) = Random(size).nextBytes(size)

    private fun torrent(size: Int, private: Boolean = false, tracker: String? = null): ByteArray {
        val f = File(root, "src/f.bin").apply {
            parentFile.mkdirs()
            writeBytes(content(size))
        }
        return TorrentBuilder().path(f).setPrivate(private).apply { if (tracker != null) addTracker(tracker, 0) }.generate().entry().bencode()
    }

    /** An engine at [ip] that has the whole file; its port. */
    private fun seed(name: String, ip: String, torrent: ByteArray, size: Int): Int {
        val dl = File(root, "$name/dl").apply { mkdirs() }
        File(dl, "f.bin").writeBytes(content(size))
        val e = engine(name, quiet.copy(networkInterface = ip), dl = dl)
        runBlocking { e.addTorrentBytes(torrent) }
        waitFor("source prête") { e.torrents.value.any { it.progress >= 1f } }
        return TestPorts.listening(e)
    }

    /** Someone who takes calls and says nothing: the address of each caller, and the calls still open. */
    private inner class Callee(i: Int, port: Int = 0) {
        private val host = InetAddress.getByName("127.1.0.$i")
        private val server = ServerSocket().also {
            it.reuseAddress = true
            it.bind(InetSocketAddress(host, port), 50)
            toClose += it
        }
        val from = CopyOnWriteArrayList<String>()
        val open = CopyOnWriteArrayList<String>()
        val peer = host.hostAddress to server.localPort

        init {
            thread {
                while (true) {
                    val c = server.accept()
                    val caller = c.inetAddress.hostAddress
                    from += caller
                    open += caller
                    thread {
                        c.use { runCatching { while (it.getInputStream().read() >= 0) Unit } }
                        open.remove(caller)
                    }
                }
            }
        }
    }

    private fun thread(run: () -> Unit) = Thread { runCatching(run) }.apply {
        isDaemon = true
        start()
    }

    private fun tracker(peers: List<Pair<String, Int>>): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/announce") { x ->
            val compact = ByteArray(peers.size * 6)
            peers.forEachIndexed { i, (ip, port) ->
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

    private fun waitFor(what: String, seconds: Int = 40, ok: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!ok()) {
            if (System.nanoTime() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(30)
        }
    }

    /** [n] people called by an engine with [s] and [path], once all of them were. */
    private fun calls(n: Int, s: BtSettings = quiet, path: SecondPath? = mobile, private: Boolean = false): Pair<TorrentEngine, List<Callee>> {
        val all = (1..n).map { Callee(it) }
        val e = engine("appelant", s, path)
        runBlocking { e.addTorrentBytes(torrent(300_000, private, tracker(all.map { it.peer }))) }
        waitFor("chacun appelé") { all.all { it.from.isNotEmpty() } }
        return e to all
    }

    /** M1, M5, M10. */
    @Test fun aFileComesThroughBothNetworksAtOnceThenTheSecondOneIsLeft() {
        val size = 48 * 1024 * 1024
        val torrent = torrent(size)
        val seeds = (1..4).map { "127.1.0.$it" to seed("source$it", "127.1.0.$it", torrent, size) }
        // TCP on both sides: over µTP the usual way starts too slowly here to weigh in such a short download
        val e = engine("client", quiet.copy(utpOutgoing = false, utpIncoming = false), mobile)
        val shown = CopyOnWriteArrayList<String>()
        val id = runBlocking { e.addTorrentBytes(torrent) }
        seeds.forEach { (ip, port) -> e.connectPeer(id, ip, port) }
        waitFor("téléchargement") {
            shown.addAll(e.detail(id)?.peers.orEmpty().map { it.connection })
            e.torrents.value.any { it.progress >= 1f }
        }
        assertArrayEquals(content(size), File(root, "client/dl/f.bin").readBytes())
        waitFor("plus rien par le second réseau une fois fini") { e.secondPathCounts.let { it.connected > 0 && it.peers == 0 } }
        val c = e.secondPathCounts
        println("Par le second réseau : ${c.received * 100 / c.totalReceived} %")
        assertTrue("$c", c.received > size / 10)
        assertTrue("$c", c.totalReceived - c.received > size / 10)
        assertTrue("en-têtes comptés : $c", c.totalReceived > size)
        assertEquals(0, c.refused)
        assertTrue("$shown", "TCP (données mobiles)" in shown)
        assertFalse("plus de travail pour lui", e.secondPathHasWork())
    }

    /** M10: with one source, reached that way, everything is counted there. */
    @Test fun whatItCarriesIsCounted() {
        val size = 4 * 1024 * 1024
        val torrent = torrent(size)
        val port = seed("source", "127.1.0.1", torrent, size)
        val e = engine("client", path = mobile)
        val id = runBlocking { e.addTorrentBytes(torrent) }
        e.connectPeer(id, "127.1.0.1", port)
        waitFor("téléchargement") { e.torrents.value.any { it.progress >= 1f } }
        waitFor("compteurs") { e.secondPathCounts.let { it.peers == 0 && it.received > size } }
        val c = e.secondPathCounts
        assertTrue("$c", c.received < size * 1.2 && c.sent in 1 until size && c.used == c.received + c.sent)
    }

    @Test fun halfOfTheCallsTakeTheSecondNetwork() {
        val (e, all) = calls(20)
        val taken = all.count { it.from.first() == MOBILE }
        assertTrue("$taken sur 20", taken in 5..15)
        assertTrue(e.secondPathHasWork())
    }

    /** M2. */
    @Test fun aPrivateTorrentNeverTakesIt() {
        val (e, all) = calls(8, private = true)
        assertEquals(setOf(HOME), all.flatMap { it.from }.toSet())
        assertEquals(0, e.secondPathCounts.attempts)
        assertFalse(e.secondPathHasWork())
    }

    /** M2: private by its tracker alone (a key in the address), without the flag. */
    @Test fun aTorrentPrivateByItsTrackerNeverTakesIt() {
        val all = (1..8).map { Callee(it) }
        val e = engine("appelant", path = mobile)
        val id = runBlocking { e.addTorrentBytes(torrent(300_000, tracker = "https://tracker.prive.invalid/0123456789abcdef0123456789abcdef/announce")) }
        waitFor("reconnu privé") { e.torrents.value.any { it.isPrivate } }
        all.forEach { e.connectPeer(id, it.peer.first, it.peer.second) }
        waitFor("chacun appelé") { all.all { it.from.isNotEmpty() } }
        assertEquals(setOf(HOME), all.flatMap { it.from }.toSet())
        assertEquals(0, e.secondPathCounts.attempts)
    }

    /** M3. */
    @Test fun aMagnetDoesNotTakeItBeforeItsFileList() {
        val all = (1..8).map { Callee(it) }
        val e = engine("appelant", path = mobile)
        runBlocking { e.add(Links.parse("magnet:?xt=urn:btih:${"a1".repeat(20)}" + all.joinToString("") { "&x.pe=${it.peer.first}:${it.peer.second}" })!!) }
        waitFor("chacun appelé") { all.all { it.from.isNotEmpty() } }
        assertEquals(setOf(HOME), all.flatMap { it.from }.toSet())
    }

    /** M4. */
    @Test fun aChosenInterfaceOrTheAnonymousModeKeepsIt() {
        for (s in listOf(quiet.copy(networkInterface = HOME), quiet.copy(anonymousMode = true))) {
            val (e, all) = calls(6, s)
            assertTrue(e.hasOwnRoute)
            assertEquals(setOf(HOME), all.flatMap { it.from }.toSet())
            e.stop()
            root.resolve("appelant").deleteTree()
            toClose.asReversed().forEach { runCatching { it.close() } }
            toClose.clear()
        }
    }

    /** M4: a proxy carries everything. */
    @Test fun throughAProxyNobodyIsCalledDirectly() {
        val proxy = Callee(200)
        val all = (1..4).map { Callee(it) }
        val e = engine("appelant", quiet.copy(proxyType = ProxyType.SOCKS5, proxyHost = proxy.peer.first, proxyPort = proxy.peer.second), mobile)
        assertTrue(e.hasOwnRoute)
        val id = runBlocking { e.addTorrentBytes(torrent(300_000)) }
        all.forEach { e.connectPeer(id, it.peer.first, it.peer.second) }
        waitFor("proxy appelé") { proxy.from.isNotEmpty() }
        Thread.sleep(2_000)
        assertTrue(all.all { it.from.isEmpty() })
        assertEquals(setOf(HOME), proxy.from.toSet())
    }

    /** M6: an address that is not ours cannot be taken, as Android refuses a network under a VPN. */
    @Test fun refusedByTheSystemTheCallGoesTheUsualWay() {
        val (e, all) = calls(6, path = SecondPath("203.0.113.9", v6 = false))
        assertEquals(setOf(HOME), all.flatMap { it.from }.toSet())
        waitFor("refus compté") { e.secondPathCounts.refused > 0 }
        assertEquals(0, e.secondPathCounts.peers)
    }

    /** M7: nobody at that port through the second network, then someone by the usual one. */
    @Test fun someoneOutOfReachIsCalledTheUsualWay() {
        val port = TestPorts.free()
        val e = engine("appelant", path = mobile)
        val id = runBlocking { e.addTorrentBytes(torrent(300_000)) }
        e.connectPeer(id, "127.1.0.1", port)
        waitFor("essai par le second réseau") { e.secondPathCounts.attempts == 1L }
        val late = Callee(1, port)
        e.connectPeer(id, "127.1.0.1", port)
        waitFor("rappelé", 90) { late.from.isNotEmpty() }
        assertEquals(HOME, late.from.first())
    }

    /** M8, P2: nothing stays open through it. */
    @Test fun stoppedItClosesItsConnectionsAndOnlyThem() {
        val (e, all) = calls(12)
        waitFor("des deux côtés") { all.any { MOBILE in it.open } && all.any { HOME in it.open } }
        val t0 = System.nanoTime()
        assertTrue(e.useSecondPath(null))
        waitFor("fermées", 3) { all.none { MOBILE in it.open } }
        assertTrue("en moins de deux secondes", System.nanoTime() - t0 < 2_000_000_000)
        assertTrue("les autres restent", all.any { HOME in it.open })
        val before = all.sumOf { c -> c.from.count { it == MOBILE } }
        Thread.sleep(3_000)
        assertEquals("plus aucun appel", before, all.sumOf { c -> c.from.count { it == MOBILE } })
    }

    /** M8 with CX-65: on another Wi-Fi, only what left from the old one is made again. */
    @Test fun anotherWifiLeavesTheSecondNetworkAlone() {
        // silent people stay, and TCP alone: each call open is one connection
        val (e, all) = calls(16, quiet.copy(utpOutgoing = false, utpIncoming = false, handshakeTimeout = 600))
        waitFor("chacun garde un seul appel") { all.all { it.open.size == 1 } && all.any { MOBILE in it.open } && all.any { HOME in it.open } }
        Thread.sleep(1_000)
        val kept = all.filter { MOBILE in it.open }.associateWith { it.from.toList() }
        val moved = (all - kept.keys).associateWith { it.from.size }
        // the second network is never among the addresses of the usual one
        e.liveAddresses = { setOf(InetAddress.getByName("10.9.8.7")) }
        e.alwaysHere = emptyList()
        e.networkChanged()
        waitFor("rappelés depuis le nouveau Wi-Fi", 10) { moved.all { (c, before) -> c.from.size > before } }
        Thread.sleep(2_000)
        for ((c, before) in kept) {
            assertEquals("connexion du second réseau gardée", before, c.from.toList())
            assertEquals(listOf(MOBILE), c.open.toList())
        }
    }

    /** P3: the general cut (VPN lost) closes it too, and settings applied later do not bring it back. */
    @Test fun theGeneralCutStopsIt() {
        val (e, all) = calls(8)
        e.silence()
        waitFor("fermées", 5) { all.all { it.open.isEmpty() } }
        val seen = all.sumOf { it.from.size }
        e.useSecondPath(null)
        e.useSecondPath(mobile)
        e.apply(quiet.copy(downloadLimit = 5_000_000))
        Thread.sleep(2_000)
        assertEquals(seen, all.sumOf { it.from.size })
    }

    /** M9. */
    @Test fun neverMoreConnectionsThanItsLimit() {
        val (_, all) = calls(20, path = mobile.copy(share = 80, maxConnections = 3))
        val end = System.nanoTime() + 4_000_000_000
        var most = 0
        while (System.nanoTime() < end) {
            most = maxOf(most, all.sumOf { c -> c.open.count { it == MOBILE } })
            Thread.sleep(20)
        }
        assertTrue("$most à la fois", most in 1..3)
    }

    /** M10: the bytes of an earlier connection to someone called again belong to the network they came by, even when the socket is refused. */
    @Test fun whatCameBeforeIsNotCountedAgain() {
        val size = 32 * 1024 * 1024
        val torrent = torrent(size)
        val port = seed("source", "127.1.0.1", torrent, size)
        // nobody comes in: the source, left, would otherwise call back first
        val e = engine("client", quiet.copy(downloadLimit = 4_000_000, limitLanPeers = true, utpOutgoing = false, utpIncoming = false, tcpIncoming = false, minReconnectSeconds = 1))
        val id = runBlocking { e.addTorrentBytes(torrent) }
        e.connectPeer(id, "127.1.0.1", port)
        waitFor("quelques Mo par le réseau habituel") { e.torrents.value.any { it.wantedDone > 6_000_000 } }
        // a network that is not on this machine: every socket is refused
        e.useSecondPath(mobile.copy(network = "10.255.255.1", share = 99))
        e.pause(id)
        waitFor("coupé") { e.torrents.value.any { it.peers == 0 } }
        e.resume(id)
        e.connectPeer(id, "127.1.0.1", port)
        waitFor("refusé") { e.secondPathCounts.refused > 0 }
        waitFor("compteurs") { e.torrents.value.any { it.wantedDone > 9_000_000 } }
        assertEquals("${e.secondPathCounts}", 0, e.secondPathCounts.used)
        assertEquals(0, e.secondPathCounts.peers)
    }

    /** M11: whoever is only being called is not one of the network's connections. */
    @Test fun someoneWhoDoesNotAnswerIsNotCountedAsConnected() {
        val (e, all) = calls(12)
        waitFor("compteurs") { e.secondPathCounts.connected > 0 }
        waitFor("autant que d'appels ouverts") { e.secondPathCounts.peers == all.sumOf { c -> c.open.count { it == MOBILE } } }
        // full: whoever calls next is neither taken nor turned away
        val full = ServerSocket(0, 1, InetAddress.getByName("127.1.0.99")).also { toClose += it }
        repeat(4) {
            toClose += Socket().apply { runCatching { connect(full.localSocketAddress, 200) } }
        }
        val none = engine("seul", path = mobile.copy(share = 99))
        val id = runBlocking { none.addTorrentBytes(torrent(300_000)) }
        none.connectPeer(id, "127.1.0.99", full.localPort)
        waitFor("en train d'appeler") { none.insights.counters.value["peer.num_second_path_peers"] == 1L }
        assertEquals(0, none.secondPathCounts.peers)
    }

    /** E3: with every place taken, the least useful connections of the usual network make room. */
    @Test fun whenEveryPlaceIsTakenTheSecondNetworkGetsSome() {
        val all = (1..12).map { Callee(it) }
        // silent people keep their place: only the engine making room can free one
        val full = quiet.copy(connectionsPerTorrent = 6, handshakeTimeout = 600)
        val e = engine("appelant", full)
        // the same, with a second network none of them can be reached through: nothing to gain, nothing closed
        val others = (21..32).map { Callee(it) }
        val none = engine("ailleurs", full, SecondPath("::1", v4 = false))
        runBlocking { e.addTorrentBytes(torrent(300_000, tracker = tracker(all.map { it.peer }))) }
        runBlocking { none.addTorrentBytes(torrent(300_000, tracker = tracker(others.map { it.peer }))) }
        waitFor("toutes les places prises") { all.sumOf { it.open.size } >= 6 && others.sumOf { it.open.size } >= 6 }
        assertTrue(all.none { MOBILE in it.open })
        // more are called than there are places, the last to answer are turned away
        waitFor("chacun appelé, six gardés") { others.all { it.from.isNotEmpty() } && others.sumOf { it.open.size } == 6 }
        val kept = others.filter { it.open.isNotEmpty() }
        assertTrue(e.useSecondPath(mobile))
        waitFor("une place pour le second réseau", 60) { all.any { MOBILE in it.open } }
        Thread.sleep(12_000)
        assertEquals("personne remplacé", kept, others.filter { it.open.isNotEmpty() })
    }

    /** M1: only the connections we make go through it; whoever knocks there is turned away. */
    @Test fun nobodyComesInThroughIt() {
        val e = engine("appele", path = mobile.copy(own = listOf(HOME)))
        runBlocking { e.addTorrentBytes(torrent(300_000)) }
        val port = TestPorts.listening(e)
        fun knock(): Int = Socket(HOME, port).use {
            it.soTimeout = 2_000
            runCatching { it.getInputStream().read() }.getOrDefault(-2)
        }
        assertEquals("fermé aussitôt", -1, knock())
        e.useSecondPath(mobile.copy(own = listOf("10.9.9.9")))
        Thread.sleep(500)
        assertEquals("laissé ouvert, en attente", -2, knock())
        e.useSecondPath(mobile.copy(share = 0, own = listOf(HOME)))
        Thread.sleep(500)
        assertEquals("au repos aussi", -1, knock())
    }

    /** P2: a VPN does not wait for whatever holds the engine. */
    @Test fun leavingItDoesNotWaitForTheEngine() {
        val (e, all) = calls(12)
        waitFor("par le second réseau") { all.any { MOBILE in it.open } }
        val lock = TorrentEngine::class.java.getDeclaredField("sessionLock").apply { isAccessible = true }.get(e)
        synchronized(lock) {
            val t = thread { e.dropSecondPath() }
            waitFor("fermées pendant que le moteur est occupé", 3) { all.none { MOBILE in it.open } }
            t.join(1_000)
            assertFalse(t.isAlive)
        }
    }

    private companion object {
        const val HOME = "127.0.0.1"
        const val MOBILE = "127.0.0.2"
    }
}
