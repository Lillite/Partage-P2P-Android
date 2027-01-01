package fr.lillite.partage.core.net

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** CX-34 and CX-36: a port taken on the box, a public port other than the local one; fake boxes on 127.0.0.1. */
class PortConflictTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val closers = mutableListOf<AutoCloseable>()

    @After fun tearDown() = closers.forEach { runCatching { it.close() } }

    /** A UDP responder on a random port; [answer] returns null to stay silent. */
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

    /** PCP MAP answer to [req] with public port [external]. */
    private fun pcpAnswer(req: ByteArray, external: Int): ByteArray {
        val r = ByteBuffer.allocate(60)
        r.put(2).put(0x81.toByte()).put(0).put(0).putInt(3600).putInt(1).put(ByteArray(12))
        r.put(req, 24, 12).put(req[36]).put(ByteArray(3)).put(req, 40, 2)
        r.putShort(external.toShort())
        r.put(ByteArray(10)).put(-1).put(-1).put(byteArrayOf(203.toByte(), 0, 113, 7))
        return r.array()
    }

    /** One UPnP rule of [conflictIgd]: the device it forwards to, its local port, its name. */
    private data class Rule(val client: String, val port: Int, val name: String)

    private val env = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>"""
    private val ok = 200 to "$env</s:Body></s:Envelope>"

    private fun fault(code: Int) =
        500 to "$env<s:Fault><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>$code</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>"

    /** The fake box's answer to one SOAP action. */
    private fun answer(body: String, rules: MutableMap<String, Rule>, samePortOnly: Boolean): Pair<Int, String> {
        fun arg(n: String) = Regex("<$n>([^<]*)</$n>").find(body)?.groupValues?.get(1).orEmpty()
        val key = arg("NewProtocol") + ":" + arg("NewExternalPort")
        return when {
            body.contains("AddPortMapping") -> add(key, Rule(arg("NewInternalClient"), arg("NewInternalPort").toInt(), arg("NewPortMappingDescription")), arg("NewExternalPort"), rules, samePortOnly)

            body.contains("DeletePortMapping") -> { rules.remove(key); ok }

            body.contains("GetSpecificPortMappingEntry") -> rules[key]?.let { r ->
                200 to "$env<u:R xmlns:u=\"urn:schemas-upnp-org:service:WANIPConnection:1\"><NewInternalPort>${r.port}</NewInternalPort>" +
                    "<NewInternalClient>${r.client}</NewInternalClient><NewEnabled>1</NewEnabled><NewPortMappingDescription>${r.name}</NewPortMappingDescription></u:R></s:Body></s:Envelope>"
            } ?: fault(714)

            body.contains("GetExternalIPAddress") -> 200 to "$env<u:R xmlns:u=\"urn:schemas-upnp-org:service:WANIPConnection:1\"><NewExternalIPAddress>198.51.100.9</NewExternalIPAddress></u:R></s:Body></s:Envelope>"

            else -> ok
        }
    }

    private fun add(key: String, asked: Rule, external: String, rules: MutableMap<String, Rule>, samePortOnly: Boolean): Pair<Int, String> {
        val old = rules[key]
        return when {
            samePortOnly && external != asked.port.toString() -> fault(724)
            old != null && (old.client != asked.client || old.name != asked.name) -> fault(718)
            else -> { rules[key] = asked; ok }
        }
    }

    /**
     * CX-34: a UPnP box that refuses a public port already forwarded to another device or under
     * another name (718), and, with [samePortOnly], any public port other than the local one (724).
     */
    private fun conflictIgd(calls: MutableList<String>, rules: MutableMap<String, Rule>, samePortOnly: Boolean = false, refusesDelete: Boolean = false): Int {
        val http = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        closers += AutoCloseable { http.stop(0) }
        val base = "http://127.0.0.1:${http.address.port}"
        http.createContext("/desc.xml") { ex ->
            val xml = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><serviceList>
                <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType><controlURL>/ctl</controlURL></service>
                </serviceList></device></root>""".toByteArray()
            ex.sendResponseHeaders(200, xml.size.toLong()); ex.responseBody.use { it.write(xml) }
        }
        http.createContext("/ctl") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            calls += body
            val (code, xml) = if (refusesDelete && body.contains("DeletePortMapping")) fault(606) else answer(body, rules, samePortOnly)
            val bytes = xml.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        return udpServer { req ->
            listOf("HTTP/1.1 200 OK", "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1", "LOCATION: $base/desc.xml", "", "").joinToString(CRLF).toByteArray()
                .takeIf { String(req).startsWith("M-SEARCH") }
        }
    }

    private fun upnpOnly(ssdp: Int, memory: MethodMemory = MethodMemory.InMemory(), move: Boolean = true, log: (String) -> Unit = {}) = PortMapper(
        gateway = { loopback }, description = "Partage P2P eMule", ssdpTarget = InetSocketAddress(loopback, ssdp), memory = memory,
        methods = { setOf(MapMethod.UPNP) }, moveOnConflict = { move }, log = log,
    )

    /** CX-34: our own rule left by an old address of the phone (718): removed and made again, same public port. */
    @Test fun ownOldRuleIsReplaced() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap(mapOf("TCP:4662" to Rule("192.168.1.50", 4662, "Partage P2P eMule")))
        val memory = MethodMemory.InMemory()
        val mapper = upnpOnly(conflictIgd(calls, rules), memory)
        memory.addClient(mapper.boxKey(loopback), "192.168.1.50")
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(4662, r.mapping.externalPort)
        assertTrue(calls.any { it.contains("DeletePortMapping") })
        assertEquals(Rule("127.0.0.1", 4662, "Partage P2P eMule"), rules["TCP:4662"])
        // the address of today is remembered for the next time
        assertEquals(listOf("192.168.1.50", "127.0.0.1"), memory.clients(mapper.boxKey(loopback)))
    }

    /** CX-34: a port held by another device (even one named after the app) is never removed: the next free one is taken, and kept. */
    @Test fun otherDeviceMovesToTheNextPort() {
        val calls = CopyOnWriteArrayList<String>()
        val notes = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap(
            mapOf(
                "TCP:4662" to Rule("192.168.1.77", 4662, "Partage P2P eMule"), // another phone with the app
                "TCP:4663" to Rule("192.168.1.20", 4663, "qBittorrent"),
            ),
        )
        val mapper = upnpOnly(conflictIgd(calls, rules), log = { notes += it })
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(4664, r.mapping.externalPort)
        assertEquals(4662, r.mapping.internalPort)
        assertFalse("une règle d'un autre appareil n'est jamais retirée", calls.any { it.contains("DeletePortMapping") })
        assertEquals(Rule("192.168.1.77", 4662, "Partage P2P eMule"), rules["TCP:4662"])
        assertEquals(Rule("127.0.0.1", 4662, "Partage P2P eMule"), rules["TCP:4664"])
        assertTrue(notes.joinToString(), notes.any { it.contains("4662") && it.contains("autre appareil") })
        // the renewal asks the moved port at once
        val before = calls.count { it.contains("AddPortMapping") }
        val again = mapper.map(MapProtocol.TCP, 4662, externalPort = r.mapping.externalPort) as MapResult.Mapped
        assertEquals(4664, again.mapping.externalPort)
        assertEquals(before + 1, calls.count { it.contains("AddPortMapping") })
        // closing removes our rule only
        mapper.unmap(again.mapping)
        assertEquals(setOf("TCP:4662", "TCP:4663"), rules.keys)
    }

    /** CX-34: with the setting off, a taken port fails and says why; nothing is moved or removed. */
    @Test fun conflictWithTheSettingOff() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap(mapOf("TCP:4662" to Rule("192.168.1.77", 4662, "Autre")))
        val r = upnpOnly(conflictIgd(calls, rules), move = false).map(MapProtocol.TCP, 4662) as MapResult.Failed
        assertTrue(r.reasons.joinToString(), r.reasons.single().contains("autre appareil") && r.reasons.single().contains("coupé"))
        assertEquals(1, calls.count { it.contains("AddPortMapping") })
        assertFalse(calls.any { it.contains("DeletePortMapping") })
    }

    /** CX-34: a box that takes only the same public and local port (724): no endless moving. */
    @Test fun samePortOnlyBoxStops() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap(mapOf("TCP:4662" to Rule("192.168.1.77", 4662, "Autre")))
        val r = upnpOnly(conflictIgd(calls, rules, samePortOnly = true)).map(MapProtocol.TCP, 4662) as MapResult.Failed
        assertTrue(r.reasons.joinToString(), r.reasons.single().contains("même port public et local"))
        assertEquals("4662 puis 4663 refusé (724), rien de plus", 2, calls.count { it.contains("AddPortMapping") })
    }

    /** CX-34: at most [PortMapper.MOVE_TRIES] ports after the one asked. */
    @Test fun movingIsBounded() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap((0..PortMapper.MOVE_TRIES).associate { "TCP:${4662 + it}" to Rule("192.168.1.77", 4662 + it, "Autre") })
        val r = upnpOnly(conflictIgd(calls, rules)).map(MapProtocol.TCP, 4662) as MapResult.Failed
        assertTrue(r.reasons.joinToString(), r.reasons.single().contains("suivants"))
        assertEquals(PortMapper.MOVE_TRIES + 1, calls.count { it.contains("AddPortMapping") })
        assertEquals(1024, PortMapper.nextPort(65535))
    }

    /** CX-34: the phone's addresses on each box are kept in the file, the last 8, and survive a new mapper. */
    @Test fun phoneAddressesAreRemembered() {
        val f = File(Files.createTempDirectory("adr").toFile(), "box-methodes.tsv")
        val m = MethodMemory.InFile(f)
        m.put("box", MapMethod.UPNP)
        for (i in 1..10) m.addClient("box", "192.168.1.$i")
        m.addClient("box", "192.168.1.5") // seen again: moved last
        val again = MethodMemory.InFile(f)
        assertEquals((3..10).filter { it != 5 }.map { "192.168.1.$it" } + "192.168.1.5", again.clients("box"))
        assertEquals(MapMethod.UPNP, again.get("box"))
        assertEquals(emptyList<String>(), again.clients("autre"))
        f.parentFile.deleteTree()
    }

    /** NAT-PMP box that gives [given] (or the port suggested when null) for the [first] requests, then the suggested one. */
    private fun natPmpGives(given: Int?, first: Int, asked: MutableList<Int>) = udpServer { req ->
        when {
            req[0].toInt() != 0 -> null

            req.size == 2 -> ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(5).put(byteArrayOf(198.toByte(), 51, 100, 9)).array()

            else -> {
                val b = ByteBuffer.wrap(req)
                asked += b.getShort(6).toInt() and 0xFFFF
                val ext = if (given != null && asked.size <= first) given else b.getShort(6).toInt() and 0xFFFF
                ByteBuffer.allocate(16).put(0).put((128 + req[1]).toByte()).putShort(0).putInt(5).putShort(b.getShort(4)).putShort(ext.toShort()).putInt(7200).array()
            }
        }
    }

    /** CX-36: NAT-PMP gave another public port: the same one is asked once more and taken when given. */
    @Test fun otherPublicPortIsAskedAgain() {
        val asked = CopyOnWriteArrayList<Int>()
        val m = PortMapper(gateway = { loopback }, natPort = natPmpGives(14662, first = 1, asked), methods = { setOf(MapMethod.NAT_PMP) })
        val r = m.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(4662, r.mapping.externalPort)
        assertEquals(listOf(4662, 4662), asked)
    }

    /** CX-36: a box that keeps giving another public port: its answer stands (eMule announces it), two requests only. */
    @Test fun otherPublicPortIsKept() {
        val asked = CopyOnWriteArrayList<Int>()
        val notes = CopyOnWriteArrayList<String>()
        val m = PortMapper(gateway = { loopback }, natPort = natPmpGives(14662, first = 99, asked), methods = { setOf(MapMethod.NAT_PMP) }, log = { notes += it })
        val r = m.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(14662, r.mapping.externalPort)
        assertEquals(4662, r.mapping.internalPort)
        assertEquals(2, asked.size)
        assertTrue(notes.joinToString(), notes.any { it.contains("14662 gardé") })
        // the renewal suggests the public port given
        asked.clear()
        assertEquals(14662, (m.map(MapProtocol.TCP, 4662, externalPort = 14662) as MapResult.Mapped).mapping.externalPort)
        assertEquals(listOf(14662), asked)
    }

    /** CX-36: PCP too. */
    @Test fun pcpOtherPublicPortIsAskedAgain() {
        val asked = CopyOnWriteArrayList<Int>()
        val port = udpServer { req -> if (req[0].toInt() == 2) { asked += ByteBuffer.wrap(req).getShort(42).toInt() and 0xFFFF; pcpAnswer(req, external = 50000) } else null }
        val r = PortMapper(gateway = { loopback }, natPort = port, methods = { setOf(MapMethod.PCP) }).map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(50000, r.mapping.externalPort)
        assertEquals(listOf(4662, 4662), asked)
    }

    /** Review of lot 6b: our old rule the box will not remove (606): the next port is taken, nothing fails. */
    @Test fun refusedRemovalMovesOn() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap(mapOf("TCP:4662" to Rule("192.168.1.50", 4662, "Partage P2P eMule")))
        val memory = MethodMemory.InMemory()
        val mapper = upnpOnly(conflictIgd(calls, rules, refusesDelete = true), memory)
        memory.addClient(mapper.boxKey(loopback), "192.168.1.50")
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(4663, r.mapping.externalPort)
    }

    /** Review of lot 6b: an old address of ours now used by another phone that listens: its rule is not ours any more. */
    @Test fun liveOldAddressIsLeftAlone() {
        val other = InetAddress.getByName("127.0.0.2")
        val listener = runCatching { java.net.ServerSocket(0, 5, other) }.getOrNull()
        org.junit.Assume.assumeTrue("127.0.0.2 indisponible", listener != null)
        closers += listener!!
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap(mapOf("TCP:4662" to Rule("127.0.0.2", listener.localPort, "Partage P2P eMule")))
        val memory = MethodMemory.InMemory()
        val mapper = upnpOnly(conflictIgd(calls, rules), memory)
        memory.addClient(mapper.boxKey(loopback), "127.0.0.2")
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(4663, r.mapping.externalPort)
        assertFalse(calls.any { it.contains("DeletePortMapping") })
        // nobody listens there: the rule is ours again and replaced
        listener.close()
        rules.remove("TCP:4663")
        val again = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(4662, again.mapping.externalPort)
    }

    /** Review of lot 6b: only the TCP port is moved (the one eMule announces); a taken UDP port fails plainly. */
    @Test fun udpIsNotMoved() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap(mapOf("UDP:4672" to Rule("192.168.1.77", 4672, "Autre")))
        val r = upnpOnly(conflictIgd(calls, rules)).map(MapProtocol.UDP, 4672) as MapResult.Failed
        assertTrue(r.reasons.joinToString(), r.reasons.single().contains("autre appareil") && r.reasons.single().contains("seul le port TCP"))
        assertEquals(1, calls.count { it.contains("AddPortMapping") })
    }

    /** Review of lot 6b: a port moved last time is asked first at the next opening, so our rule there is renewed. */
    @Test fun movedPortIsAskedFirst() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap<String, Rule>()
        val r = upnpOnly(conflictIgd(calls, rules)).mapAll(listOf(MapProtocol.TCP to 4662), externals = mapOf((MapProtocol.TCP to 4662) to 4664))
        assertEquals(4664, (r.single() as MapResult.Mapped).mapping.externalPort)
        assertEquals(setOf("TCP:4664"), rules.keys)
    }

    /** Review of lot 6b: the phone's addresses are bounded apart and never push a box out of the file. */
    @Test fun addressesDoNotPushBoxesOut() {
        val f = File(Files.createTempDirectory("adr").toFile(), "box-methodes.tsv")
        val m = MethodMemory.InFile(f, max = 3)
        for (i in 1..3) m.put("box$i", MapMethod.PCP)
        for (i in 1..5) m.addClient("box$i", "192.168.1.$i")
        for (i in 1..3) assertEquals(MapMethod.PCP, m.get("box$i"))
        assertEquals(emptyList<String>(), m.clients("box1"))
        assertEquals(listOf("192.168.1.5"), MethodMemory.InFile(f, max = 3).clients("box5"))
        f.parentFile.deleteTree()
    }

    private companion object {
        const val CRLF = "\r\n"
    }
}
