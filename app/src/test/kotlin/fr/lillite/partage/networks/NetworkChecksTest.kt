package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.PublicTrackers
import fr.lillite.partage.bittorrent.i2p.I2pDhtService
import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.ed2k.Ed2kPorts
import fr.lillite.partage.ed2k.Ed2kServer
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.KadInfo
import fr.lillite.partage.ed2k.PortTestResult
import fr.lillite.partage.ed2k.ServerLink
import fr.lillite.partage.i2p.I2pStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** RX-14..18: what « Vérifier » measures, says and refuses to do. */
class NetworkChecksTest {
    private val s = UserSettings(bt = BtSettings.preset(BtProfile.BALANCED))
    private val up = NetContext(started = true, bt = EngineStatus(true, "BitTorrent actif"), emule = EngineStatus(true, "eMule actif"))

    private fun verdict(check: Check, m: Measure, c: NetContext = up, settings: UserSettings = s) = Verdicts.of(check, settings, c, m)

    @Test fun bittorrentPort() {
        assertEquals(Verdict.FAIL, verdict(Check.BITTORRENT, Measure(btPort = 0)).verdict)
        assertEquals(Remedy.APPLY_NOW, verdict(Check.BITTORRENT, Measure(btPort = 0)).remedy)
        val closed = verdict(Check.BT_PORT, Measure(btPort = 51_413, btFirewalled = true))
        assertEquals(Verdict.WARN, closed.verdict)
        assertTrue(closed.measured.contains("51413"))
        assertEquals(Verdict.OK, verdict(Check.BT_PORT, Measure(btPort = 51_413, btFirewalled = false, dhtNodes = 300)).verdict)
    }

    @Test fun dhtAndTrackers() {
        assertEquals(Verdict.WARN, verdict(Check.DHT, Measure(dhtNodes = 0)).verdict)
        val dead = verdict(Check.DHT, Measure(dhtNodes = 120, deadRouters = listOf("router.exemple.invalid")))
        assertEquals(Verdict.OK, dead.verdict)
        assertTrue(dead.measured.contains("router.exemple.invalid"))
        val t = PublicTrackers.Status("liste", 0, known = 80, usable = 60, refused = 5, listsRead = 4, listsFailed = emptyList(), harvested = 0, harvestedAlive = 0, paused = 0)
        assertEquals(Verdict.OK, verdict(Check.PUBLIC_TRACKERS, Measure(trackers = t)).verdict)
        assertEquals(Verdict.WARN, verdict(Check.PUBLIC_TRACKERS, Measure(trackers = t.copy(usable = 0))).verdict)
        assertEquals(Verdict.FAIL, verdict(Check.PROXY, Measure(proxyReachable = false)).verdict)
    }

    @Test fun i2p() {
        val c = up.copy(samAnswers = false)
        assertEquals(Verdict.FAIL, verdict(Check.I2P_SAM, Measure(), c).verdict)
        assertEquals(Verdict.OK, verdict(Check.I2P_SAM, Measure(), up.copy(samAnswers = true)).verdict)
        val joining = I2pStatus(true, 60, 0, 0, 0, 0, 0, 0, 12, false, 0, 0)
        assertEquals(Verdict.WARN, verdict(Check.I2P_ROUTER, Measure(), up.copy(i2p = I2pRouterState(true, status = joining))).verdict)
        val ready = joining.copy(inboundTunnels = 3, outboundTunnels = 3, samReady = true)
        val ok = verdict(Check.I2P_ROUTER, Measure(), up.copy(i2p = I2pRouterState(true, status = ready)))
        assertEquals(Verdict.OK, ok.verdict)
        assertTrue(ok.measured.contains("3 tunnels entrants"))
        assertEquals(Verdict.FAIL, verdict(Check.I2P_ROUTER, Measure(), up.copy(i2p = I2pRouterState(true, error = "x"))).verdict)
        assertEquals(Verdict.OK, verdict(Check.I2P_DHT, Measure(i2pDht = I2pDhtService.Status("prête", 40, 3, 2))).verdict)
    }

    private val server = Ed2kServer("Serveur", "203.0.113.5", 4661)
    private val e = Ed2kState(running = true, ports = Ed2kPorts(4662, 4672, 4672), kad = KadInfo(200, false), server = ServerLink(server, clientId = 0x0A000001, users = 1000, files = 10))

    @Test fun emule() {
        assertEquals(Verdict.OK, verdict(Check.ED2K, Measure(ed2k = e)).verdict)
        val low = e.copy(server = ServerLink(server, clientId = 12, users = 1, files = 1))
        assertEquals(Verdict.WARN, verdict(Check.ED2K, Measure(ed2k = low)).verdict)
        assertEquals(Verdict.FAIL, verdict(Check.ED2K, Measure(ed2k = e.copy(running = false))).verdict)
        assertEquals(Verdict.WARN, verdict(Check.KAD, Measure(ed2k = e.copy(kad = KadInfo(200, true)))).verdict)
        assertEquals(Remedy.RECHECK_KAD, verdict(Check.KAD, Measure(ed2k = e.copy(kad = KadInfo(0, true)))).remedy)
        val open = PortTestResult(publicIp = "198.51.100.7", tcpOpen = true, tcpDetail = "", highId = true, kadOpen = true, mapping = "UPnP", cgnat = false, advice = emptyList())
        assertEquals(Verdict.OK, verdict(Check.ED2K_PORTS, Measure(ed2k = e, ports = open)).verdict)
        val closed = verdict(Check.ED2K_PORTS, Measure(ed2k = e, ports = open.copy(tcpOpen = false, cgnat = true, advice = listOf("Passe par un VPN qui ouvre un port"))))
        assertEquals(Verdict.WARN, closed.verdict)
        assertEquals("Passe par un VPN qui ouvre un port", closed.advice)
        assertTrue(closed.measured.contains("CGNAT"))
    }

    @Test fun others() {
        assertEquals(Remedy.ALLOW_LOCAL_NETWORK, verdict(Check.LOCAL_NETWORK, Measure(), up.copy(localNetwork = false)).remedy)
        assertEquals(Verdict.OK, verdict(Check.IPV6, Measure(publicIpv6 = true)).verdict)
        assertEquals(Verdict.WARN, verdict(Check.SEARCH_SOURCES, Measure(sources = 0 to 10)).verdict)
        assertEquals(Verdict.OK, verdict(Check.WEB_UI, Measure(webUi = listOf("http://192.168.1.2:8080"))).verdict)
    }

    /** RX-16: an item off or without effect is never measured. */
    @Test fun offItemsAreNotMeasured() = runBlocking {
        val calls = AtomicInteger()
        val checker = NetworkChecker({ _, _, _ -> calls.incrementAndGet(); Measure() })
        val off = s.copy(bittorrent = false, ed2k = false)
        val res = checker.run(NetworkCatalog.of(Family.BITTORRENT) + NetworkCatalog.of(Family.EMULE), off, up.copy(bt = EngineStatus(false, "")))
        assertTrue(res.isNotEmpty())
        assertTrue(res.all { it.verdict == Verdict.SKIPPED })
        assertEquals(0, calls.get())
        val stopped = checker.run(listOf(NetworkCatalog.item("bt.dht")!!), s, NetContext())
        assertEquals(Remedy.START_NETWORKS, stopped.single().remedy)
    }

    /** RX-14: each measure has 15 s at most; a probe that throws is a failure, not a crash. */
    @Test fun timeoutsAndErrors() = runBlocking {
        val slow = NetworkChecker({ _, _, _ -> delay(NetworkChecker.CHECK_TIMEOUT_MS + 1_000); Measure() })
        val t0 = System.currentTimeMillis()
        val r = slow.run(listOf(NetworkCatalog.item("bt.dht")!!), s, up).single()
        assertEquals(Verdict.FAIL, r.verdict)
        assertTrue(System.currentTimeMillis() - t0 < NetworkChecker.CHECK_TIMEOUT_MS + 900)
        val broken = NetworkChecker({ _, _, _ -> error("plus de sockets") })
        assertEquals("plus de sockets", broken.run(listOf(NetworkCatalog.item("bt.dht")!!), s, up).single().measured)
    }

    /** RX-17: « Tout vérifier » at most once every 30 s. */
    @Test fun checkAllIsRateLimited() = runBlocking {
        var now = 1_000_000L
        val checker = NetworkChecker({ _, _, _ -> Measure() }, now = { now })
        assertEquals(0, checker.waitBeforeAll())
        assertTrue(checker.all(s, up) != null)
        assertNull(checker.all(s, up))
        assertEquals(NetworkChecker.ALL_GAP_MS, checker.waitBeforeAll())
        now += NetworkChecker.ALL_GAP_MS
        assertTrue(checker.all(s, up) != null)
    }

    /** RX-18: the report names every family and holds no address. */
    @Test fun reportHasNoAddress() {
        val res = listOf(
            verdict(Check.ED2K_PORTS, Measure(ed2k = e, ports = PortTestResult("198.51.100.7", true, "", true, true, "UPnP", false, emptyList()))),
            CheckResult(Check.WEB_UI, Verdict.OK, "http://192.168.1.20:8080 et 2a01:e0a:1:2::5"),
        )
        val text = NetworkChecker.report(res, s, up)
        Family.entries.forEach { assertTrue(it.title, text.contains(it.title)) }
        listOf("198.51.100.7", "192.168.1.20", "2a01:e0a:1:2::5").forEach { assertFalse(it, text.contains(it)) }
    }

    @Test fun probeRulesAndI2pCodec() {
        assertEquals(true, ProbeRules.btFirewalled(listOf("x", "Port entrant fermé : les pairs ne peuvent pas vous contacter directement")))
        assertEquals(false, ProbeRules.btFirewalled(listOf("Port entrant ouvert")))
        assertNull(ProbeRules.btFirewalled(emptyList()))
        fun v6(s: String) = java.net.InetAddress.getByName(s).address
        assertTrue(ProbeRules.isPublicIpv6(v6("2a01:e0a::1")))
        listOf("fe80::1", "fd00::1", "::1").forEach { assertFalse(it, ProbeRules.isPublicIpv6(v6(it))) }
        assertFalse(ProbeRules.isPublicIpv6(v6("192.168.1.1")))
        val st = I2pStatus(true, 3600, 10, 20, 3, 4, 5, 87, 1500, true, 123_456, 654_321)
        assertEquals(st, I2pStatusCodec.decode(I2pStatusCodec.encode(st)))
        assertNull(I2pStatusCodec.decode(I2pStatusCodec.encode(null)))
        assertNull(I2pStatusCodec.decode(null))
    }
}
