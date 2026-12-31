package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.NetGuard
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** VP-1, VP-3, VP-4: the addresses the engine listens on and announces, and its silent stop. */
class AdressesAnnonceesTest {
    private fun ip(a: String): InetAddress = InetAddress.getByName(a)

    private fun options(iface: String = "") = BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, networkInterface = iface,
        addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false, webtorrentStunServer = "",
    )

    @Test fun vp1ListensOnTheTunnelAndTheHomeNetworkOnly() {
        val phone = listOf("127.0.0.1", "192.168.1.20", "2a01:e0a:1::5", "fd12::7", "fe80::1", "82.10.20.30", "100.70.1.2", "10.8.0.2").map(::ip)
        assertEquals(
            "10.8.0.2:6881,[2a02:1:2:3:0:0:0:4]:6881,127.0.0.1:6881l,192.168.1.20:6881l,[fd12:0:0:0:0:0:0:7]:6881l",
            VpnListen.interfaces(listOf(ip("2a02:1:2:3::4"), ip("10.8.0.2")), phone, 6881, IpVersion.BOTH),
        )
        assertEquals("[2a02:1:2:3:0:0:0:4]:6881", VpnListen.interfaces(listOf(ip("2a02:1:2:3::4"), ip("10.8.0.2")), listOf(ip("192.168.1.20")), 6881, IpVersion.IPV6))
        // addresses not known yet: never « every interface »
        assertEquals("192.168.1.20:6881l", VpnListen.interfaces(emptyList(), listOf(ip("192.168.1.20"), ip("82.10.20.30")), 6881, IpVersion.BOTH))
        assertEquals("127.0.0.1:6881l", VpnListen.interfaces(emptyList(), listOf(ip("82.10.20.30")), 6881, IpVersion.BOTH))
    }

    @After fun free() { NetGuard.blocked = null }

    private class HttpTracker : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/announce"
        val queries = CopyOnWriteArrayList<String>()

        init {
            server.createContext("/announce") { ex ->
                queries += ex.requestURI.rawQuery.orEmpty()
                val body = "d8:intervali1800e5:peers0:e".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()
        }

        fun events() = queries.mapNotNull { q -> q.split('&').firstOrNull { it.startsWith("event=") }?.substringAfter('=') }
        fun addresses() = queries.flatMap { q -> q.split('&').filter { it.startsWith("ipv4=") || it.startsWith("ipv6=") }.map { it.substringAfter('=') } }.toSet()
        override fun close() = server.stop(0)
    }

    private fun <T> withEngine(settings: BtSettings, tracker: String, private: Boolean = false, before: (TorrentEngine) -> Unit = {}, block: (TorrentEngine, String) -> T): T {
        val root = Files.createTempDirectory("adresses").toFile()
        val dir = File(root, "dl").apply { mkdirs() }
        val file = File(dir, "f.bin").apply { writeBytes(Random(4).nextBytes(300_000)) }
        val torrent = TorrentBuilder().path(file).addTracker(tracker, 0).setPrivate(private).generate().entry().bencode()
        val e = TorrentEngine(File(root, "data"), dir, settings)
        try {
            before(e)
            e.start()
            val id = runBlocking { e.addTorrentBytes(torrent) }
            return block(e, id)
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    private fun waitFor(what: String, seconds: Int = 30, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) {
            check(System.currentTimeMillis() < end) { "délai dépassé : $what" }
            Thread.sleep(50)
        }
    }

    private fun assertOffered(address: String, t: FermetureWebRtcTest.TrackerWebTorrent) {
        waitFor("offres", 60) { t.offresRecues > 0 }
        assertEquals("offres sans adresse", 0, t.offresSansAdresse)
        assertEquals(setOf(address), t.adressesOffertes.toSet())
    }

    /** The requests received, once none has come for a second: a torrent may announce more than once for the same event. */
    private fun settled(t: HttpTracker): Int {
        var n = -1
        while (n != t.queries.size) {
            n = t.queries.size
            Thread.sleep(1_000)
        }
        return n
    }

    /** An address of this machine; the tests that need one are skipped without it. They tell most with two (CI: Docker's too). */
    private fun myAddress(): InetAddress {
        val a = VpnListen.phoneAddresses().firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        assumeTrue("aucune adresse IPv4", a != null)
        return a!!
    }

    /** Patch 0019: the VPN's address not known yet: the loopback, never the home network's address. */
    @Test fun vp1WebRtcOffersWaitForTheVpnsAddress() = FermetureWebRtcTest.TrackerWebTorrent().use { t ->
        withEngine(options(), t.url, before = { it.vpnAddresses = { emptyList() } }) { _, _ ->
            assertOffered("127.0.0.1", t)
        }
    }

    /** VP-8: no session starts while everything is held, whoever asks; it starts once it is over. */
    @Test fun vp8NothingStartsWhileHeld() = HttpTracker().use { t ->
        withEngine(options(), t.url) { e, _ ->
            e.stop()
            NetGuard.blocked = { "en attente" }
            assertThrows(NetGuard.Held::class.java) { e.start() }
            assertFalse(e.isRunning)
            NetGuard.blocked = null
            e.start()
            assertTrue(e.isRunning)
        }
    }

    /** VP-4: the VPN lost while the session starts: silent by itself, before anyone can stop it. */
    @Test fun vp4AStartCaughtByTheCutIsSilent() = HttpTracker().use { t ->
        withEngine(options(), t.url) { e, _ ->
            waitFor("annonce") { "started" in t.events() }
            e.stop()
            val before = settled(t)
            NetGuard.blocked = { if (e.isRunning) "en attente" else null } // held as soon as the session is open
            e.start()
            assertTrue(e.isSilent)
            Thread.sleep(1_500)
            e.stop()
            assertFalse(e.isSilent)
            assertEquals("${t.events()}", before, settled(t))
        }
    }

    /** Patch 0019: the WebRTC offers name the chosen interface's address, and no other. */
    @Test fun vp1WebRtcOffersFollowTheChosenInterface() = FermetureWebRtcTest.TrackerWebTorrent().use { t ->
        withEngine(options(iface = "127.0.0.1"), t.url) { _, _ ->
            assertOffered("127.0.0.1", t)
        }
    }

    /** The same with a VPN and no interface chosen: its address alone, WebTorrent still on. */
    @Test fun vp1WebRtcOffersFollowTheVpn() = FermetureWebRtcTest.TrackerWebTorrent().use { t ->
        val mine = myAddress()
        withEngine(options(), t.url, before = { it.vpnAddresses = { listOf(mine) } }) { _, _ ->
            assertOffered(mine.hostAddress, t)
        }
    }

    /** With a VPN, a private torrent's tracker gets no address of another interface; it is still announced to. */
    @Test fun vp3PrivateTrackerGetsNoOtherAddress() = HttpTracker().use { t ->
        withEngine(options(), t.url, private = true, before = { it.vpnAddresses = { emptyList() } }) { e, _ ->
            // no usable tunnel address yet: silent on the Internet side, then the VPN's address is known
            val mine = myAddress()
            e.vpnAddresses = { listOf(mine) }
            e.followVpn()
            waitFor("annonce") { t.queries.isNotEmpty() }
            assertTrue("${t.addresses()}", (t.addresses() - mine.hostAddress).isEmpty())
        }
    }

    /** A stop asked by the user still says goodbye to the trackers (as before). */
    @Test fun vp4OrdinaryStopStillTellsTheTracker() = HttpTracker().use { t ->
        withEngine(options(), t.url) { e, _ ->
            waitFor("annonce") { "started" in t.events() }
            e.stop()
            waitFor("fin annoncée") { "stopped" in t.events() }
        }
    }

    /** Silenced: no request at all any more, and nothing lost: the torrent is back complete, without a new check. */
    @Test fun vp4SilentStopSendsNothingAndKeepsTheResumeData() = HttpTracker().use { t ->
        withEngine(options(), t.url) { e, id ->
            waitFor("annonce") { "started" in t.events() }
            waitFor("complet") { e.torrents.value.any { it.id == id && it.progress >= 1f } }
            val before = settled(t)
            e.silence()
            // nothing the app does meanwhile gives it its voice back
            e.resumeAll()
            e.networkChanged()
            e.followVpn()
            Thread.sleep(1_500)
            e.stop()
            assertEquals("${t.events()}", before, settled(t))
            assertFalse(e.isRunning)
            e.start()
            waitFor("reprise") { e.torrents.value.any { it.id == id && it.progress >= 1f } }
            waitFor("annonce après la reprise") { t.queries.size > before }
        }
    }
}
