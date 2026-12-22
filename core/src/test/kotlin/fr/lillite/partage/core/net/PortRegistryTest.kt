package fr.lillite.partage.core.net

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** CX-45, CX-47, CX-53: the single register of ports, against fake boxes on 127.0.0.1. */
class PortRegistryTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val closers = mutableListOf<AutoCloseable>()
    private val now = AtomicLong(1_000_000)
    private val wall = 1_765_000_000_000L

    @After fun tearDown() {
        for (c in closers) {
            try { c.close() } catch (_: Exception) { }
        }
    }

    private fun udpServer(answer: (ByteArray) -> ByteArray?): Int {
        val s = DatagramSocket(0, loopback)
        closers += s
        thread(isDaemon = true) {
            val buf = ByteArray(1500)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { s.receive(p) }.onFailure { return@thread }
                answer(buf.copyOf(p.length))?.let { s.send(DatagramPacket(it, it.size, p.socketAddress)) }
            }
        }
        return s.localPort
    }

    /** A PCP box: MAP requests (lifetime asked) and epoch ([epoch], seconds since its start). */
    private class Pcp(val lifetimes: MutableList<Int> = CopyOnWriteArrayList(), val epoch: AtomicInteger = AtomicInteger(50_000), val epochAsked: AtomicInteger = AtomicInteger())

    private fun pcpBox(box: Pcp) = udpServer { req ->
        if (req[0].toInt() != 2) return@udpServer null
        val b = ByteBuffer.wrap(req)
        if (req[1].toInt() == 0) {
            box.epochAsked.incrementAndGet()
            return@udpServer ByteBuffer.allocate(24).put(2).put(0x80.toByte()).put(0).put(0).putInt(0).putInt(box.epoch.get()).array()
        }
        box.lifetimes += b.getInt(4)
        val r = ByteBuffer.allocate(60)
        r.put(2).put(0x81.toByte()).put(0).put(0).putInt(3600).putInt(box.epoch.get()).put(ByteArray(12))
        r.put(req, 24, 12).put(req[36]).put(ByteArray(3)).put(req, 40, 2).put(req, 42, 2)
        r.put(ByteArray(10)).put(-1).put(-1).put(byteArrayOf(203.toByte(), 0, 113, 7))
        r.array()
    }

    private fun registry(natPort: Int, ssdp: Int? = null, methods: Set<MapMethod> = setOf(MapMethod.PCP), log: (String) -> Unit = {}) = PortRegistry(
        PortMapper(gateway = { loopback }, natPort = natPort, methods = { methods }, ssdpTarget = InetSocketAddress(loopback, ssdp ?: udpServer { null })),
        log = log,
        clock = { now.get() },
        wallClock = { wall },
    )

    private fun decl(port: Int, p: MapProtocol = MapProtocol.TCP, opener: Opener = Opener.REGISTRY, ipv6: Boolean = true) =
        PortDecl("Essai", p, port, "port d'essai", ipv6 = ipv6, opener = opener)

    /** CX-45: a test declaration is enough for the port to be opened, renewed, checked and closed. */
    @Test fun declarationIsOpenedRenewedCheckedAndClosed() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40001)))
        reg.tick(boxReachable = true)
        assertEquals(listOf(7200), box.lifetimes)
        assertEquals(40001, reg.states().single().publicPort)
        assertEquals("PCP", reg.states().single().openedBy)
        // nothing more before half the lease
        reg.tick(boxReachable = true)
        assertEquals(1, box.lifetimes.size)
        // the box restarts (its epoch goes back), seen at the 10-minute check: opened again at once
        now.addAndGet(600_000)
        box.epoch.set(3)
        reg.tick(boxReachable = true)
        assertEquals(listOf(7200, 7200), box.lifetimes)
        // withdrawn: closed on the box (lifetime 0)
        reg.declare("Essai", emptyList())
        reg.tick(boxReachable = true)
        assertEquals(0, box.lifetimes.last())
        assertTrue(reg.ownOpenings.isEmpty())
    }

    /** CX-55: the screens show the lease left and when the box was last read back, on the wall clock. */
    @Test fun leaseAndLastCheckForTheScreens() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40009)))
        reg.tick(boxReachable = true)
        val st = reg.states().single()
        // PCP granted 3600 s: the lease ends an hour after it was obtained
        val end = st.leaseEndsAtMillis!!
        assertEquals(wall + 3_600_000, end)
        // read back at the 10-minute check of the box, not before
        assertEquals(null, st.checkedAtMillis)
        now.addAndGet(600_000)
        reg.tick(boxReachable = true)
        assertEquals(wall, reg.states().single().checkedAtMillis)
        // another network: the check of the old box is not shown for the new one
        reg.networkChanged()
        reg.tick(boxReachable = true)
        assertEquals(null, reg.states().single().checkedAtMillis)
        // a port the registry did not open has neither
        reg.declare("Essai", listOf(decl(40009)), opened = { 40009 })
        assertEquals(null, reg.states().single().leaseEndsAtMillis)
    }

    /** CX-45: renewed at half the lease granted (PCP gave 3600 s), on the registry's monotonic clock. */
    @Test fun renewedAtHalfTheLease() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40002)))
        reg.tick(true)
        now.addAndGet(1_800_000 - 1)
        reg.tick(true)
        assertEquals("pas avant la moitié du bail", 1, box.lifetimes.size)
        now.addAndGet(1)
        reg.tick(true)
        assertEquals(listOf(7200, 7200), box.lifetimes)
    }

    /** A refused port is asked again after 1, 2, 10 then 30 min, not at every tick; a new network starts afresh. */
    @Test fun refusedPortWaitsBeforeAskingAgain() {
        var asked = 0
        val refusing = udpServer { req ->
            if (req[0].toInt() != 2 || req[1].toInt() == 0) return@udpServer null
            asked++
            ByteBuffer.allocate(60).put(2).put(0x81.toByte()).put(0).put(2).array() // NOT_AUTHORIZED
        }
        val reg = registry(refusing)
        reg.declare("Essai", listOf(decl(40006)))
        reg.tick(true)
        val first = asked
        assertTrue(first > 0)
        reg.tick(true)
        assertEquals("pas redemandé à la minute suivante", first, asked)
        assertTrue(reg.states().single().note != null)
        now.addAndGet(60_000)
        reg.tick(true)
        assertEquals(2 * first, asked)
        now.addAndGet(60_000)
        reg.tick(true)
        assertEquals("2 min après le 2e refus", 2 * first, asked)
        reg.networkChanged()
        reg.tick(true)
        assertEquals("nouvelle box : demandé tout de suite", 3 * first, asked)
    }

    /** Another network: the old box's rules are forgotten (not closed), the new box is asked at once. */
    @Test fun networkChangeAsksTheNewBox() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40007)))
        reg.tick(true)
        reg.networkChanged()
        assertEquals("rien fermé tant qu'aucun tour n'est passé", listOf(7200), box.lifetimes)
        reg.tick(true)
        assertEquals("rouvert sur la nouvelle box, l'ancienne règle n'est pas fermée", listOf(7200, 7200), box.lifetimes)
    }

    /** Networks stopped: our rules are closed and the declarations withdrawn (a restart gets its fallback wait again). */
    @Test fun closeAllClosesAndWithdraws() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40008)))
        reg.tick(true)
        reg.closeAll()
        assertEquals(listOf(7200, 0), box.lifetimes)
        assertTrue(reg.declared().isEmpty())
        reg.tick(true)
        assertEquals(2, box.lifetimes.size)
    }

    /** The openings turned off in the settings (ipv4 = false): our rule is closed, the IPv6 hole stays. */
    @Test fun settingOffClosesOurRule() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40009)))
        reg.tick(true)
        reg.declare("Essai", listOf(PortDecl("Essai", MapProtocol.TCP, 40009, "port d'essai", ipv4 = false)))
        reg.tick(true)
        assertEquals(listOf(7200, 0), box.lifetimes)
        assertEquals(setOf(MapProtocol.TCP to 40009), reg.ipv6Ports())
    }

    /** CX-51/52: a local service's port is never asked to the box nor holed in IPv6, whoever declares it. */
    @Test fun localServiceIsNeverOpened() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        val logs = CopyOnWriteArrayList<String>()
        val box2 = Pcp()
        val reg2 = registry(pcpBox(box2), log = { logs += it })
        reg2.localOnly.add(MapProtocol.TCP, 40020, "pont SAM d'I2P")
        // the same number in UDP is another socket: it stays a network's port
        reg2.declare("Essai", listOf(decl(40020), decl(40021), decl(40020, MapProtocol.UDP)))
        reg2.declare("Essai", listOf(decl(40020), decl(40021), decl(40020, MapProtocol.UDP)))
        assertEquals("refus dit une fois", 1, logs.count { "jamais ouvert" in it })
        reg2.tick(true)
        assertEquals(listOf(7200, 7200), box2.lifetimes)
        assertEquals(setOf(MapProtocol.TCP to 40021, MapProtocol.UDP to 40020), reg2.ipv6Ports())
        reg.localOnly.add(MapProtocol.TCP, 40020, "pont SAM d'I2P")
        reg.declare("Essai", listOf(decl(40020), decl(40021)))
        reg.tick(true)
        assertEquals("seul le port permis est demandé", listOf(7200), box.lifetimes)
        assertEquals(setOf(MapProtocol.TCP to 40021), reg.ipv6Ports())
        val refused = reg.states().single { it.decl.port == 40020 }
        assertNull(refused.publicPort)
        assertEquals("jamais ouvert sur la box : même port que pont SAM d'I2P", refused.note)
        // alone, it still asks nothing
        reg.declare("Essai", listOf(decl(40020)))
        reg.tick(true)
        assertEquals(listOf(7200, 0), box.lifetimes)
        assertTrue(reg.ipv6Ports().isEmpty())
        // the service turned off frees its number: the network's port is opened at the next declaration
        reg.localOnly.replaceWith(emptyMap())
        assertNull(reg.localOnly.why(MapProtocol.TCP, 40020))
        reg.declare("Essai", listOf(decl(40020)))
        reg.tick(true)
        assertEquals(listOf(7200, 0, 7200), box.lifetimes)
    }

    /** CX-57: two networks on one port and protocol are shown as a conflict (the screens say which). */
    @Test fun twoNetworksOnOnePortAreAConflict() {
        val reg = registry(pcpBox(Pcp()))
        reg.declare("Essai", listOf(decl(40022)))
        reg.declare("Autre", listOf(PortDecl("Autre", MapProtocol.TCP, 40022, "autre"), PortDecl("Autre", MapProtocol.UDP, 40022, "autre UDP")))
        assertEquals(1, reg.declared().conflicts().size)
        val notes = reg.states().associate { (it.decl.owner to it.decl.protocol) to it.note }
        assertEquals("même port que Autre", notes["Essai" to MapProtocol.TCP])
        assertEquals("même port que Essai", notes["Autre" to MapProtocol.TCP])
        assertNull("l'UDP sur le même numéro n'est pas un conflit", notes["Autre" to MapProtocol.UDP])
    }

    /** CX-58: one network withdrawn (turned off, or its opening setting off) closes its ports only. */
    @Test fun oneNetworkOffClosesOnlyItsPorts() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40023)))
        reg.declare("I2P", listOf(PortDecl("I2P", MapProtocol.TCP, 40024, "NTCP2"), PortDecl("I2P", MapProtocol.UDP, 40024, "SSU2")))
        reg.tick(true)
        assertEquals(3, reg.ownOpenings.size)
        reg.declare("I2P", emptyList())
        reg.tick(true)
        assertEquals(listOf(40023), reg.ownOpenings.map { it.internalPort })
        assertEquals("deux fermetures (bail 0), aucune autre demande", listOf(7200, 7200, 7200, 0, 0), box.lifetimes)
    }

    /** CX-33: a UPnP rule of ours the box lost is seen at the 10-minute check and opened again. */
    @Test fun lostUpnpRuleIsOpenedAgain() {
        val rules = java.util.concurrent.ConcurrentHashMap<String, String>()
        val reg = registry(udpServer { null }, ssdp = igdKeeping(rules), methods = setOf(MapMethod.UPNP))
        reg.declare("Essai", listOf(decl(40010)))
        reg.tick(true)
        assertEquals("127.0.0.1|40010", rules["TCP:40010"])
        rules.clear() // the box lost it (no restart seen: UPnP only)
        now.addAndGet(600_000)
        reg.tick(true)
        assertEquals("127.0.0.1|40010", rules["TCP:40010"])
    }

    /** CX-47: a network opening its own ports (libtorrent) gets 60 s; then the registry opens them too, and stops once the network has. */
    @Test fun ownerFirstThenRegistry() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        var own: Int? = null
        reg.declare("Essai", listOf(decl(40003, opener = Opener.OWNER_THEN_REGISTRY)), opened = { own })
        reg.tick(true)
        assertTrue("rien demandé pendant l'attente", box.lifetimes.isEmpty())
        now.addAndGet(reg.fallbackAfterMs)
        reg.tick(true)
        assertEquals(listOf(7200), box.lifetimes)
        // the network opened the same port in the end: ours is kept (deleting it would delete the
        // network's rule too, the box holds a single rule per port), the state shows the network's
        own = 40003
        reg.tick(true)
        assertEquals(listOf(7200), box.lifetimes)
        assertEquals(1, reg.ownOpenings.size)
        assertEquals("Essai", reg.states().single().openedBy)
        // withdrawn: ours is closed
        reg.declare("Essai", emptyList())
        reg.tick(true)
        assertEquals(0, box.lifetimes.last())
        // a declaration repeated every minute does not restart the wait
        own = null
        reg.declare("Essai", listOf(decl(40003, opener = Opener.OWNER_THEN_REGISTRY)), opened = { own })
        reg.tick(true)
        now.addAndGet(reg.fallbackAfterMs - 1)
        reg.declare("Essai", listOf(decl(40003, opener = Opener.OWNER_THEN_REGISTRY)), opened = { own })
        reg.tick(true)
        assertEquals(0, box.lifetimes.last())
        now.addAndGet(1)
        reg.tick(true)
        assertEquals(7200, box.lifetimes.last())
    }

    /**
     * CX-45: a port the network opens itself (eMule) is never asked by the registry, and the box is
     * not even watched for it (eMule watches its box itself): no packet at all.
     */
    @Test fun ownerPortsAreOnlyListed() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        val restarts = AtomicInteger()
        reg.declare("Essai", listOf(decl(40004, opener = Opener.OWNER)), opened = { 40004 }, onBoxRestart = { restarts.incrementAndGet() })
        reg.tick(true)
        assertTrue(box.lifetimes.isEmpty())
        now.addAndGet(600_000)
        box.epoch.set(2)
        reg.tick(true)
        assertEquals("eMule surveille sa box lui-même", 0, restarts.get())
        assertTrue(box.lifetimes.isEmpty())
        assertEquals("aucune demande d'époque", 0, box.epochAsked.get())
    }

    /**
     * CX-39: libtorrent does not watch the box's epoch; the registry does, and tells the network
     * that opens its own ports first (BitTorrent) to ask them again, once per restart.
     */
    @Test fun boxRestartIsPassedToTheNetwork() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        val restarts = AtomicInteger()
        reg.declare("Essai", listOf(decl(40005, opener = Opener.OWNER_THEN_REGISTRY)), opened = { 40005 }, onBoxRestart = { restarts.incrementAndGet() })
        reg.tick(true)
        now.addAndGet(600_000)
        reg.tick(true)
        assertEquals("même époque : rien", 0, restarts.get())
        now.addAndGet(600_000)
        box.epoch.set(2)
        reg.tick(true)
        assertEquals(1, restarts.get())
        reg.tick(true)
        assertEquals("une seule fois", 1, restarts.get())
        assertTrue(box.lifetimes.isEmpty())
    }

    /** No box to ask (mobile data): nothing asked, and the openings of the old box are forgotten. */
    @Test fun noBoxNoRequest() {
        val box = Pcp()
        val reg = registry(pcpBox(box))
        reg.declare("Essai", listOf(decl(40005)))
        reg.tick(true)
        reg.tick(boxReachable = false)
        assertTrue(reg.ownOpenings.isEmpty())
        assertNull(reg.states().single().publicPort)
        assertEquals(1, box.lifetimes.size)
    }

    /** CX-53: every declared IPv6 port gets one hole per public address, renewed, then closed when withdrawn. */
    @Test fun ipv6HolesFollowTheRegister() {
        val a1 = InetAddress.getByName("2a01:e0a::1") as Inet6Address
        val a2 = InetAddress.getByName("2a01:e0a::2") as Inet6Address
        val opened = CopyOnWriteArrayList<String>()
        val closed = CopyOnWriteArrayList<String>()
        val fw = Ipv6Firewall(
            open = { p, a, port, life, _, old ->
                opened += "${a.hostAddress}/$port/$p/" + (if (old != null) "renouvelé" else "neuf")
                PinholeResult.Opened(Pinhole(p, a, port, MapMethod.PCP, life, null, obtainedAtMillis = 0))
            },
            close = { h, _ -> closed += "${h.address.hostAddress}/${h.port}/${h.protocol}" },
            addresses = { listOf(a1, a2) }, lifetimeSeconds = 3600,
        )
        val reg = registry(udpServer { null })
        reg.declare("BitTorrent", listOf(PortDecl("BitTorrent", MapProtocol.TCP, 6881, "pairs"), PortDecl("BitTorrent", MapProtocol.UDP, 6881, "µTP et DHT")))
        reg.declare("eMule", listOf(PortDecl("eMule", MapProtocol.TCP, 4662, "liens IPv6", opener = Opener.OWNER), PortDecl("eMule", MapProtocol.UDP, 4672, "Kad", ipv6 = false, opener = Opener.OWNER)))
        assertEquals(setOf(MapProtocol.TCP to 6881, MapProtocol.UDP to 6881, MapProtocol.TCP to 4662), reg.ipv6Ports())
        fw.sync(reg.ipv6Ports(), now = 0)
        assertEquals("3 ports × 2 adresses", 6, opened.size)
        fw.sync(reg.ipv6Ports(), now = 3_600_000)
        assertEquals(6, opened.count { it.endsWith("renouvelé") })
        reg.declare("eMule", emptyList())
        fw.sync(reg.ipv6Ports(), now = 3_600_001)
        assertEquals(setOf("${a1.hostAddress}/4662/TCP", "${a2.hostAddress}/4662/TCP"), closed.toSet())
    }

    /**
     * CX-47: a box that says yes in NAT-PMP without making the rule: the registry's opening checks
     * it with UPnP and the port is opened (and confirmed) by UPnP.
     */
    @Test fun natPmpYesWithoutRuleIsOpenedByUpnp() {
        val rules = java.util.concurrent.ConcurrentHashMap<String, String>()
        val nat = udpServer { req ->
            when {
                req[0].toInt() != 0 -> null

                req.size == 2 -> ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(5).put(byteArrayOf(198.toByte(), 51, 100, 9)).array()

                else -> {
                    val b = ByteBuffer.wrap(req)
                    ByteBuffer.allocate(16).put(0).put((128 + req[1]).toByte()).putShort(0).putInt(5).putShort(b.getShort(4)).putShort(b.getShort(6)).putInt(7200).array()
                }
            }
        }
        val reg = registry(nat, ssdp = igdKeeping(rules), methods = MapMethod.entries.toSet())
        reg.declare("BitTorrent", listOf(PortDecl("BitTorrent", MapProtocol.TCP, 6881, "pairs", opener = Opener.OWNER_THEN_REGISTRY)), opened = { null })
        now.addAndGet(reg.fallbackAfterMs)
        reg.tick(true)
        val s = reg.states().single()
        assertEquals("UPnP", s.openedBy)
        assertTrue(s.confirmed)
        assertEquals("127.0.0.1|6881", rules["TCP:6881"])
    }

    /** A UPnP box that keeps the rules asked and reads them back. */
    private fun igdKeeping(rules: MutableMap<String, String>): Int {
        val http = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        closers += AutoCloseable { http.stop(0) }
        val base = "http://127.0.0.1:${http.address.port}"
        val env = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>"""
        http.createContext("/desc.xml") { ex ->
            val xml = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><serviceList>
                <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType><controlURL>/ctl</controlURL></service>
                </serviceList></device></root>""".toByteArray()
            ex.sendResponseHeaders(200, xml.size.toLong()); ex.responseBody.use { it.write(xml) }
        }
        http.createContext("/ctl") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            fun arg(n: String) = Regex("<$n>([^<]*)</$n>").find(body)?.groupValues?.get(1).orEmpty()
            val key = arg("NewProtocol") + ":" + arg("NewExternalPort")
            if (body.contains("AddPortMapping")) rules[key] = arg("NewInternalClient") + "|" + arg("NewInternalPort")
            val rule = rules[key]
            val (code, xml) = when {
                body.contains("GetSpecificPortMappingEntry") && rule == null ->
                    500 to "$env<s:Fault><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>714</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>"

                body.contains("GetSpecificPortMappingEntry") ->
                    200 to "$env<u:R xmlns:u=\"urn:schemas-upnp-org:service:WANIPConnection:1\"><NewInternalPort>${rule!!.substringAfter('|')}</NewInternalPort>" +
                        "<NewInternalClient>${rule.substringBefore('|')}</NewInternalClient><NewEnabled>1</NewEnabled></u:R></s:Body></s:Envelope>"

                else -> 200 to "$env</s:Body></s:Envelope>"
            }
            val bytes = xml.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        val crlf = "\r\n"
        return udpServer { req ->
            "HTTP/1.1 200 OK${crlf}ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1${crlf}LOCATION: $base/desc.xml$crlf$crlf".toByteArray()
                .takeIf { String(req).startsWith("M-SEARCH") }
        }
    }
}
