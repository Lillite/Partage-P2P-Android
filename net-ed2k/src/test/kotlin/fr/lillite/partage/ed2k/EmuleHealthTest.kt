package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** EM-10 to EM-13, EM-16 and EM-18: the eMule health check and its gentle self-repair. */
class EmuleHealthTest {
    private val ports = Ed2kPorts(4662, 4672, 4672)
    private val server = Ed2kServer("Serveur test", "203.0.113.7", 4661)
    private val high = ServerLink(server, clientId = 0x0A0B0C0D, users = 1_000, files = 5_000)
    private val low = ServerLink(server, clientId = 1_234, users = 1_000, files = 5_000)
    private val running = Ed2kState(running = true, ports = ports, knownServers = 120, portMapping = "Ports ouverts sur la box (UPnP)")
    private val base = HealthInput(enabled = true, serversOn = true, kadOn = true, state = running, sinceStartMs = 600_000, ipFilterRanges = 300_000, freeBytes = 10L shl 30, minFreeBytes = 2L shl 30)

    private fun points(i: HealthInput) = EmuleHealth.check(i).associateBy { it.id }

    /** EM-12: the six typical situations and their sentence. */
    @Test fun summaries() {
        assertEquals("eMule est coupé", EmuleHealth.summary(base.copy(enabled = false)).text)
        assertEquals(HealthLevel.FIX, EmuleHealth.summary(base.copy(state = running.copy(running = false))).level)
        assertEquals("eMule est arrêté", EmuleHealth.summary(base.copy(state = running.copy(running = false))).text)
        assertEquals("eMule est en pause : données mobiles non autorisées", EmuleHealth.summary(base.copy(pausedReason = "données mobiles non autorisées")).text)
        assertEquals("eMule se connecte…", EmuleHealth.summary(base.copy(sinceStartMs = 10_000, state = running.copy(kad = KadInfo(0, true)))).text)
        assertEquals("eMule ne trouve aucun serveur", EmuleHealth.summary(base.copy(state = running.copy(kad = KadInfo(0, true)))).text)
        val good = EmuleHealth.summary(base.copy(state = running.copy(server = high, kad = KadInfo(300, false))))
        assertEquals(HealthLevel.GOOD, good.level)
        assertEquals("eMule marche bien", good.text)
        assertEquals("eMule marche, avec moins de sources (ID basse)", EmuleHealth.summary(base.copy(state = running.copy(server = low, kad = KadInfo(300, true)))).text)
    }

    /** EM-11: each point with the right numbers and level. */
    @Test fun points() {
        val p = points(base.copy(state = running.copy(server = high, kad = KadInfo(321, false))))
        assertEquals(HealthLevel.GOOD, p.getValue("running").level)
        assertTrue(p.getValue("list").simple.contains("120"))
        assertTrue(p.getValue("server").simple.contains("1000"))
        assertEquals(HealthLevel.GOOD, p.getValue("id").level)
        assertTrue(p.getValue("kad").simple.contains("321"))
        assertEquals(HealthLevel.GOOD, p.getValue("ports").level)
        assertTrue(p.getValue("ipFilter").simple.contains("300000"))
        assertEquals(HealthLevel.GOOD, p.getValue("folder").level)
        assertTrue(p.getValue("folder").simple.contains("10 Go"))
        assertEquals(HealthAction.TEST_PORTS, p.getValue("portTest").action)
        assertNull("heure inconnue : pas de point", p["clock"])
        // problems
        val bad = points(
            base.copy(
                state = running.copy(knownServers = 0, kad = KadInfo(0, true), portMapping = "Ports non ouverts sur la box : ouverture automatique refusée ou absente"),
                ipFilterRanges = 0, uploadOn = false, folderWritable = false, clockSkewSeconds = 900,
                lastPortTest = PortTestResult(publicIp = "198.51.100.4", tcpOpen = false, tcpDetail = "refusé", highId = false, kadOpen = null, mapping = null, cgnat = false, advice = emptyList()),
            ),
        )
        assertEquals(HealthAction.UPDATE_SERVER_LIST, bad.getValue("list").action)
        assertEquals(HealthLevel.FIX, bad.getValue("server").level)
        assertEquals(HealthAction.RELOAD_KAD, bad.getValue("kad").action)
        assertEquals(HealthLevel.INFO, bad.getValue("ports").level)
        assertEquals(HealthAction.UPDATE_IP_FILTER, bad.getValue("ipFilter").action)
        assertEquals(HealthAction.ENABLE_UPLOAD, bad.getValue("upload").action)
        assertEquals(HealthAction.PICK_FOLDER, bad.getValue("folder").action)
        assertEquals(HealthLevel.FIX, bad.getValue("clock").level)
        assertTrue(bad.getValue("clock").simple.contains("15 min"))
        assertEquals("Test du port : fermé", bad.getValue("portTest").title)
        // partial mapping is not « open »
        assertEquals(HealthLevel.INFO, points(base.copy(state = running.copy(portMapping = "Ports ouverts en partie (UPnP) ; échec : UDP 4672"))).getValue("ports").level)
    }

    /** EM-13: every point has a plain sentence; mobile data explains CGNAT. */
    @Test fun plainWords() {
        val inputs = listOf(
            base, base.copy(enabled = false), base.copy(pausedReason = "hors VPN", viaVpn = true),
            base.copy(state = running.copy(server = low, kad = KadInfo(10, true)), onMobileData = true),
            base.copy(state = null), base.copy(ipFilterOn = false, uploadOn = false, clockSkewSeconds = 10),
        )
        for (i in inputs) {
            for (pt in EmuleHealth.check(i)) {
                assertTrue("${pt.id} sans phrase simple", pt.simple.length >= 10)
                assertFalse("${pt.id} : jargon sans explication", pt.simple.startsWith("ID") || pt.simple.startsWith("UPnP"))
            }
        }
        val mobile = points(base.copy(state = running.copy(server = low, kad = KadInfo(10, true)), onMobileData = true))
        assertTrue(mobile.getValue("id").simple.contains("CGNAT"))
        assertEquals(HealthAction.VPN_HELP, mobile.getValue("ports").action)
    }

    /** EM-14: actions offered only where they can run. */
    @Test fun actions() {
        val noServer = base.copy(state = running.copy(kad = KadInfo(50, false)))
        assertNull("sans les fonctions du fil connexion, pas de « Reconnecter »", points(noServer).getValue("server").action)
        assertEquals(HealthAction.RECONNECT, points(noServer.copy(portActions = true)).getValue("server").action)
        val lowId = base.copy(state = running.copy(server = low))
        assertEquals(HealthAction.TEST_PORTS, points(lowId).getValue("id").action)
        assertEquals(HealthAction.RETRY_PORTS, points(lowId.copy(portActions = true)).getValue("id").action)
        assertEquals(HealthAction.ALLOW_MOBILE, points(base.copy(pausedReason = "données mobiles non autorisées", pausedForMobile = true)).getValue("allowed").action)
        assertEquals(HealthAction.START, points(base.copy(state = running.copy(running = false))).getValue("running").action)
    }

    /** EM-16: the copied diagnostic has no address and no nickname. */
    @Test fun reportMasked() {
        val i = base.copy(
            state = running.copy(server = high, kad = KadInfo(5, false), externalAddress = "198.51.100.23"),
            lastPortTest = PortTestResult(publicIp = "198.51.100.23", tcpOpen = true, tcpDetail = "ouvert depuis 198.51.100.23", highId = true, kadOpen = true, mapping = null, cgnat = false, advice = emptyList()),
        )
        val r = EmuleHealth.report(i, listOf("Adresse publique : 198.51.100.23", "IPv6 : 2001:db8:85a3:0:0:8a2e:370:7334", "Pseudo : Bernard42"), nickname = "Bernard42")
        assertFalse(r, r.contains("198.51.100.23"))
        assertFalse(r, r.contains("203.0.113.7"))
        assertFalse(r, r.contains("2001:db8"))
        assertFalse(r, r.contains("Bernard42"))
        assertTrue(r, r.startsWith("État d'eMule : eMule marche bien"))
        assertTrue(r.contains("198.51.x.x"))
    }

    /** EM-18: repairs at the right moments, never more than once per 10 min. */
    @Test fun selfRepair() {
        val r = EmuleSelfRepair()
        val noServer = running.copy(kad = KadInfo(0, true))
        assertTrue(r.due(0, noServer, serversOn = true, kadOn = true).isEmpty())
        assertEquals(listOf(EmuleSelfRepair.Repair.RELOAD_KAD), r.due(120_000, noServer, true, true))
        assertEquals(listOf(EmuleSelfRepair.Repair.RECONNECT), r.due(180_000, noServer, true, true))
        assertTrue("pas deux fois en 10 min", r.due(300_000, noServer, true, true).isEmpty())
        assertEquals(2, r.due(780_000, noServer, true, true).size)
        // connected again: the timers start over
        assertTrue(r.due(800_000, running.copy(server = high, kad = KadInfo(20, false)), true, true).isEmpty())
        assertTrue(r.due(900_000, noServer, true, true).isEmpty())
        // empty server list: nothing to reconnect to
        assertTrue(EmuleSelfRepair().let { it.due(0, running.copy(knownServers = 0), true, false); it.due(600_000, running.copy(knownServers = 0), true, false) }.isEmpty())
        // stopped: nothing
        assertTrue(r.due(2_000_000, noServer.copy(running = false), true, true).isEmpty())
    }

    /** EM-14: the engine's structured port status decides the point, with one-tap fixes once they exist. */
    @Test fun portStatusFromTheEngine() {
        val on = base.copy(portActions = true)
        fun port(st: PortStatus, methods: List<fr.lillite.partage.core.net.MapMethod> = emptyList()) =
            points(on.copy(state = running.copy(portStatus = st, portMethods = methods, portMapping = null, portsConfirmed = true))).getValue("ports")
        val open = port(PortStatus.OPEN, listOf(fr.lillite.partage.core.net.MapMethod.UPNP))
        assertEquals(HealthLevel.GOOD, open.level)
        assertTrue(open.simple, open.simple.contains("UPnP"))
        assertNull(open.action)
        assertEquals(HealthAction.RETRY_PORTS, port(PortStatus.PARTIAL).action)
        assertEquals(HealthAction.RETRY_PORTS, port(PortStatus.CLOSED).action)
        assertEquals("Ports pas ouverts sur la box", port(PortStatus.CLOSED).title)
        assertEquals(HealthAction.RECOMMENDED, port(PortStatus.OFF).action)
        assertEquals("Ouverture des ports en cours", port(PortStatus.PENDING).title)
        // the structured status wins over the engine's text note
        val note = points(on.copy(state = running.copy(portStatus = PortStatus.CLOSED))).getValue("ports")
        assertEquals("Ports pas ouverts sur la box", note.title)
        // no status yet: the note is read as before
        assertEquals(HealthLevel.GOOD, points(on).getValue("ports").level)
        // mobile data without VPN: the operator's CGNAT, whatever the box said
        assertEquals(HealthAction.VPN_HELP, points(on.copy(onMobileData = true, state = running.copy(portStatus = PortStatus.CLOSED))).getValue("ports").action)
        // low ID on a box: « Réessayer l'ouverture du port »; no server: « Reconnecter »
        assertEquals(HealthAction.RETRY_PORTS, points(on.copy(state = running.copy(server = low))).getValue("id").action)
        assertEquals(HealthAction.RECONNECT, points(on.copy(state = running.copy(kad = KadInfo(50, false)))).getValue("server").action)
    }

    /** CX-37: the box opened the ports but the Internet test says closed: never « Bon », and the cause is said. */
    @Test fun boxOpenButClosedFromOutside() {
        val box = running.copy(portStatus = PortStatus.OPEN, portMethods = listOf(fr.lillite.partage.core.net.MapMethod.NAT_PMP), portMapping = null, externalAddress = "100.72.1.2", externalTcpPort = 4662)
        fun closed(block: PortBlock?, ext: String? = "100.72.1.2", seen: String = "198.51.100.4") =
            PortTestResult(seen, false, "refused", false, false, null, block == PortBlock.CGNAT, emptyList(), block, testedBox = ext, testedPort = 4662)
        val p = points(base.copy(state = box, lastPortTest = closed(PortBlock.CGNAT)))
        val ports = p.getValue("ports")
        assertEquals(HealthLevel.INFO, ports.level)
        assertTrue(ports.title, ports.title.contains("fermés depuis Internet") && ports.title.contains("CGNAT"))
        assertTrue(ports.simple, ports.simple.contains("IPv4 publique") && ports.simple.contains("NAT-PMP"))
        assertTrue(ports.technical, ports.technical.contains("100.72.1.2") && ports.technical.contains("198.51.100.4"))
        assertEquals(HealthAction.TEST_PORTS, ports.action)
        assertTrue(p.getValue("portTest").title.contains("CGNAT"))
        assertFalse("pas le texte des données mobiles sur le Wi-Fi", p.getValue("portTest").simple.contains("4G/5G"))
        // cause unknown: still not « Bon », with a general explanation
        val unknown = points(base.copy(state = box.copy(externalAddress = null), lastPortTest = closed(null, ext = null))).getValue("ports")
        assertEquals(HealthLevel.INFO, unknown.level)
        assertEquals("Ports ouverts sur la box, mais fermés depuis Internet", unknown.title)
        // the old text note is read the same way
        assertEquals(HealthLevel.INFO, points(base.copy(lastPortTest = closed(null, ext = null))).getValue("ports").level)
        // a test made on another box (or before the ports moved) says nothing of this one
        val confirmed = box.copy(portsConfirmed = true)
        assertEquals(HealthLevel.GOOD, points(base.copy(state = confirmed, lastPortTest = closed(null, ext = "203.0.113.50"))).getValue("ports").level)
        // a test seen over IPv6 says nothing of the IPv4 forwarding
        assertEquals(HealthLevel.GOOD, points(base.copy(state = confirmed, lastPortTest = closed(null, seen = "2001:db8::4"))).getValue("ports").level)
        // test open: « Bon »; not run: « Bon » only if the box showed the rule (UPnP read back)
        val ok = PortTestResult("198.51.100.4", true, "ouvert", true, true, null, false, emptyList(), testedBox = "100.72.1.2", testedPort = 4662)
        assertEquals(HealthLevel.GOOD, points(base.copy(state = box, lastPortTest = ok)).getValue("ports").level)
        // an old « open » from another box does not vouch for an unconfirmed « yes »
        assertEquals(HealthLevel.INFO, points(base.copy(state = box, lastPortTest = ok.copy(testedBox = "203.0.113.50"))).getValue("ports").level)
        assertEquals(HealthLevel.GOOD, points(base.copy(state = box.copy(portsConfirmed = true))).getValue("ports").level)
        val unconfirmed = points(base.copy(state = box)).getValue("ports")
        assertEquals(HealthLevel.INFO, unconfirmed.level)
        assertEquals("Ports demandés à la box, sans confirmation", unconfirmed.title)
        assertEquals(HealthAction.TEST_PORTS, unconfirmed.action)
    }

    @Test fun portRepairsOnlyWhereTheyCanWork() {
        val on = base.copy(portActions = true)
        // OPEN: the methods are said once (text), not repeated by the engine's note in the detail
        val open = points(on.copy(state = running.copy(portStatus = PortStatus.OPEN, portMethods = listOf(fr.lillite.partage.core.net.MapMethod.UPNP), portsConfirmed = true)))
            .getValue("ports")
        assertFalse(open.technical, open.technical.contains("UPnP"))
        // mobile data through a VPN: the engine does not ask (no box), so no « setting off » and no button
        val vpn = points(on.copy(onMobileData = true, viaVpn = true, state = running.copy(portStatus = PortStatus.OFF, server = low)))
        assertEquals("Pas de box en données mobiles", vpn.getValue("ports").title)
        assertNull(vpn.getValue("ports").action)
        assertNull(vpn.getValue("id").action)
        // Wi-Fi with the setting off: low ID offers to turn it back on, not a retry bound to fail
        val off = points(on.copy(state = running.copy(portStatus = PortStatus.OFF, server = low)))
        assertEquals(HealthAction.RECOMMENDED, off.getValue("id").action)
        // empty server list: updating it comes before « Reconnecter »
        assertEquals(HealthAction.UPDATE_SERVER_LIST, points(on.copy(state = running.copy(knownServers = 0))).getValue("server").action)
    }
}
