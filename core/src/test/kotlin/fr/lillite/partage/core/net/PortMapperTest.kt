package fr.lillite.partage.core.net

import com.sun.net.httpserver.HttpServer
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fake routers on 127.0.0.1: one per protocol, each answering like a real box. */
class PortMapperTest {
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

    private fun pcpAnswer(req: ByteArray, result: Int = 0, external: Int? = null): ByteArray {
        val r = ByteBuffer.allocate(60)
        r.put(2).put(0x81.toByte()).put(0).put(result.toByte()).putInt(3600).putInt(1).put(ByteArray(12))
        r.put(req, 24, 12) // nonce
        r.put(req[36]).put(ByteArray(3))
        r.put(req, 40, 2) // internal port
        r.putShort((external ?: ByteBuffer.wrap(req).getShort(42).toInt()).toShort())
        r.put(ByteArray(10)).put(-1).put(-1).put(byteArrayOf(203.toByte(), 0, 113, 7))
        return r.array()
    }

    @Test fun pcpMapsAPort() {
        val requests = CopyOnWriteArrayList<ByteArray>()
        val port = udpServer { req -> requests += req; if (req[0].toInt() == 2) pcpAnswer(req) else null }
        val m = PortMapper(gateway = { loopback }, natPort = port)
        val r = m.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(MapMethod.PCP, r.mapping.method)
        assertEquals(4662, r.mapping.externalPort)
        assertEquals(3600L, r.mapping.lifetimeSeconds)
        assertEquals("203.0.113.7", r.mapping.externalAddress?.hostAddress)
        val req = requests.first()
        assertEquals(60, req.size)
        assertEquals(6, req[36].toInt()) // TCP
        // The client address is the IPv4-mapped loopback.
        assertEquals(listOf(-1, -1, 127, 0, 0, 1), req.copyOfRange(18, 24).map { it.toInt() })
        assertTrue(r.mapping.renewAtMillis() - r.mapping.obtainedAtMillis == 1_800_000L)
    }

    @Test fun pcpErrorIsReportedAndNatPmpTakesOver() {
        val port = udpServer { req ->
            when (req[0].toInt()) {
                2 -> pcpAnswer(req, result = 2) // NOT_AUTHORIZED
                0 -> if (req.size == 2) {
                    ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(5).put(byteArrayOf(198.toByte(), 51, 100, 9)).array()
                } else {
                    val b = ByteBuffer.wrap(req)
                    ByteBuffer.allocate(16).put(0).put((128 + req[1]).toByte()).putShort(0).putInt(5)
                        .putShort(b.getShort(4)).putShort(b.getShort(6)).putInt(7200).array()
                }
                else -> null
            }
        }
        val r = PortMapper(gateway = { loopback }, natPort = port).map(MapProtocol.UDP, 4672) as MapResult.Mapped
        assertEquals(MapMethod.NAT_PMP, r.mapping.method)
        assertEquals(4672, r.mapping.externalPort)
        assertEquals("198.51.100.9", r.mapping.externalAddress?.hostAddress)
    }

    @Test fun upnpWhenNoNatProtocolAnswers() {
        val calls = CopyOnWriteArrayList<String>()
        val http = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        closers += AutoCloseable { http.stop(0) }
        val base = "http://127.0.0.1:${http.address.port}"
        http.createContext("/desc.xml") { ex ->
            val xml = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><serviceList>
                <service><serviceType>urn:schemas-upnp-org:service:Layer3Forwarding:1</serviceType><controlURL>/l3</controlURL></service>
                <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType><controlURL>/ctl/IPConn</controlURL></service>
                </serviceList></device></root>""".toByteArray()
            ex.sendResponseHeaders(200, xml.size.toLong()); ex.responseBody.use { it.write(xml) }
        }
        http.createContext("/ctl/IPConn") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            calls += ex.requestHeaders.getFirst("SOAPAction") + " " + body
            val lease = Regex("<NewLeaseDuration>(\\d+)</NewLeaseDuration>").find(body)?.groupValues?.get(1)
            val (code, xml) = when {
                body.contains("AddPortMapping") && lease != "0" ->
                    500 to """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>725</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
                body.contains("GetExternalIPAddress") ->
                    200 to """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetExternalIPAddressResponse xmlns:u="urn:schemas-upnp-org:service:WANIPConnection:1"><NewExternalIPAddress>192.0.2.44</NewExternalIPAddress></u:GetExternalIPAddressResponse></s:Body></s:Envelope>"""
                else -> 200 to """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body/></s:Envelope>"""
            }
            val bytes = xml.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        val ssdp = udpServer { req ->
            val text = String(req)
            if (!text.startsWith("M-SEARCH")) null
            else "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\nLOCATION: $base/desc.xml\r\n\r\n".toByteArray()
        }
        val silentNat = udpServer { null }
        val mapper = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = InetSocketAddress(loopback, ssdp))
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(MapMethod.UPNP, r.mapping.method)
        assertEquals(0L, r.mapping.lifetimeSeconds) // fell back to a permanent lease after error 725
        assertEquals("192.0.2.44", r.mapping.externalAddress?.hostAddress)
        val add = calls.last { it.contains("AddPortMapping") }
        assertTrue(add.startsWith("\"urn:schemas-upnp-org:service:WANIPConnection:1#AddPortMapping\""))
        assertTrue(add.contains("<NewInternalClient>127.0.0.1</NewInternalClient>"))
        assertTrue(add.contains("<NewProtocol>TCP</NewProtocol>"))
        mapper.unmap(r.mapping)
        assertTrue(calls.any { it.contains("DeletePortMapping") })
    }

    /** IPv6 firewall (P-3): UPnP IGD 2 WANIPv6FirewallControl, then renewal and removal by UniqueID. */
    @Test fun upnpOpensTheIpv6Firewall() {
        val calls = CopyOnWriteArrayList<String>()
        val http = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        closers += AutoCloseable { http.stop(0) }
        val base = "http://127.0.0.1:${http.address.port}"
        http.createContext("/desc.xml") { ex ->
            val xml = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><deviceList><device><serviceList>
                <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:2</serviceType><controlURL>/ctl/IPConn</controlURL></service>
                <service><serviceType>urn:schemas-upnp-org:service:WANIPv6FirewallControl:1</serviceType><controlURL>/ctl/IP6FCtl</controlURL></service>
                </serviceList></device></deviceList></device></root>""".toByteArray()
            ex.sendResponseHeaders(200, xml.size.toLong()); ex.responseBody.use { it.write(xml) }
        }
        http.createContext("/ctl/IP6FCtl") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            calls += ex.requestHeaders.getFirst("SOAPAction") + " " + body
            val ns = "urn:schemas-upnp-org:service:WANIPv6FirewallControl:1"
            val inner = when {
                body.contains("GetFirewallStatus") -> "<u:GetFirewallStatusResponse xmlns:u=\"$ns\"><FirewallEnabled>1</FirewallEnabled><InboundPinholeAllowed>1</InboundPinholeAllowed></u:GetFirewallStatusResponse>"
                body.contains("AddPinhole") -> "<u:AddPinholeResponse xmlns:u=\"$ns\"><UniqueID>42</UniqueID></u:AddPinholeResponse>"
                else -> ""
            }
            val bytes = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>$inner</s:Body></s:Envelope>""".toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        val ssdp = udpServer { req ->
            if (!String(req).startsWith("M-SEARCH")) null
            else "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:2\r\nLOCATION: $base/desc.xml\r\n\r\n".toByteArray()
        }
        val silentNat = udpServer { null }
        val mapper = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = InetSocketAddress(loopback, ssdp))
        val me = java.net.InetAddress.getByName("::1") as java.net.Inet6Address
        val r = mapper.openPinhole(MapProtocol.TCP, me, 6881, lifetimeSeconds = 3600, gateway6 = InetAddress.getByName("::1"))
        assertTrue(r.toString(), r is PinholeResult.Opened)
        val h = (r as PinholeResult.Opened).pinhole
        assertEquals(MapMethod.UPNP, h.method)
        assertEquals("42", h.uniqueId)
        assertEquals(3600L, h.lifetimeSeconds)
        val add = calls.last { it.contains("AddPinhole") }
        assertTrue(add.startsWith("\"urn:schemas-upnp-org:service:WANIPv6FirewallControl:1#AddPinhole\""))
        assertTrue(add, add.contains("<InternalClient>0:0:0:0:0:0:0:1</InternalClient>") || add.contains("<InternalClient>::1</InternalClient>"))
        assertTrue(add.contains("<InternalPort>6881</InternalPort>"))
        assertTrue(add.contains("<Protocol>6</Protocol>"))
        assertTrue(add.contains("<LeaseTime>3600</LeaseTime>"))
        // Renewal reuses the hole; closing deletes it.
        val again = mapper.openPinhole(MapProtocol.TCP, me, 6881, lifetimeSeconds = 3600, existing = h) as PinholeResult.Opened
        assertEquals("42", again.pinhole.uniqueId)
        assertTrue(calls.any { it.contains("UpdatePinhole") && it.contains("<UniqueID>42</UniqueID>") })
        mapper.closePinhole(again.pinhole)
        assertTrue(calls.any { it.contains("DeletePinhole") && it.contains("<UniqueID>42</UniqueID>") })
    }

    /** IPv6 firewall by PCP: a MAP whose suggested external address is our own address. */
    @Test fun pcpOpensTheIpv6Firewall() {
        val six = runCatching { DatagramSocket(0, InetAddress.getByName("::1")) }.getOrNull()
        org.junit.Assume.assumeTrue("pas d'IPv6 sur cette machine", six != null)
        six!!
        closers += six
        val requests = CopyOnWriteArrayList<ByteArray>()
        thread(isDaemon = true) {
            val buf = ByteArray(1500)
            while (!six.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { six.receive(p) }.onFailure { return@thread }
                val req = buf.copyOf(p.length); requests += req
                val a = pcpAnswer(req).also { System.arraycopy(req, 44, it, 44, 16) }
                six.send(DatagramPacket(a, a.size, p.socketAddress))
            }
        }
        val me = InetAddress.getByName("::1") as java.net.Inet6Address
        val r = PortMapper(gateway = { loopback }, natPort = six.localPort).openPinhole(MapProtocol.UDP, me, 4672, gateway6 = InetAddress.getByName("::1"))
        assertTrue(r.toString(), r is PinholeResult.Opened)
        assertEquals(MapMethod.PCP, (r as PinholeResult.Opened).pinhole.method)
        val req = requests.first()
        assertEquals(17, req[36].toInt()) // UDP
        assertEquals(me.address.toList(), req.copyOfRange(8, 24).toList()) // client address
        assertEquals(me.address.toList(), req.copyOfRange(44, 60).toList()) // suggested external = ourselves
    }

    @Test fun upnpLocationOutsideTheLocalNetworkIsIgnored() {
        val ssdp = udpServer { "HTTP/1.1 200 OK\r\nLOCATION: http://93.184.216.34/desc.xml\r\n\r\n".toByteArray() }
        val silentNat = udpServer { null }
        val r = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = InetSocketAddress(loopback, ssdp))
            .map(MapProtocol.TCP, 4662) as MapResult.Failed
        assertEquals(3, r.reasons.size)
        assertTrue(r.reasons.last(), r.reasons.last().startsWith("UPnP : aucun routeur UPnP compatible"))
    }

    /** A UPnP-only box (PCP and NAT-PMP unanswered) on the loopback; counts the SSDP searches. */
    private fun upnpOnlyBox(searches: java.util.concurrent.atomic.AtomicInteger = java.util.concurrent.atomic.AtomicInteger()): InetSocketAddress {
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
            ex.requestBody.readBytes()
            val bytes = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body/></s:Envelope>""".toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        val ssdp = udpServer { req ->
            if (!String(req).startsWith("M-SEARCH")) null
            else { searches.incrementAndGet(); listOf("HTTP/1.1 200 OK", "LOCATION: $base/desc.xml", "", "").joinToString("\r\n").toByteArray() }
        }
        return InetSocketAddress(loopback, ssdp)
    }

    private fun ms(block: () -> Unit): Long { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000 }

    /** CX-9: the method that worked on this box is tried first next time. */
    @Test fun rememberedMethodIsTriedFirst() {
        val ssdp = upnpOnlyBox()
        val silentNat = udpServer { null }
        val memory = MethodMemory.InMemory()
        val first = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = ssdp, memory = memory)
        var r1: MapResult? = null
        val cold = ms { r1 = first.map(MapProtocol.TCP, 4662) }
        assertEquals(MapMethod.UPNP, (r1 as MapResult.Mapped).mapping.method)
        assertEquals(MapMethod.UPNP, memory.get(first.boxKey(loopback)))
        // A new mapper (next start) with the same memory goes straight to UPnP.
        val next = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = ssdp, memory = memory)
        assertEquals(MapMethod.UPNP, next.order(loopback).first())
        var r2: MapResult? = null
        val warm = ms { r2 = next.map(MapProtocol.TCP, 4662) }
        assertEquals(MapMethod.UPNP, (r2 as MapResult.Mapped).mapping.method)
        println("Mesure CX-9 : box UPnP seule, port ouvert en $cold ms sans mémoire, $warm ms avec")
        fr.lillite.partage.core.MeasureLog.note("cx_ports_memoire_ms" to warm)
        assertTrue("$warm ms contre $cold ms", warm * 2 < cold)
    }

    /** CX-9: another network behind the same router address learns on its own. */
    @Test fun memoryIsPerNetwork() {
        val memory = MethodMemory.InMemory()
        var net = "maison"
        val m = PortMapper(gateway = { loopback }, memory = memory, networkKey = { net })
        memory.put(m.boxKey(loopback), MapMethod.NAT_PMP)
        assertEquals(MapMethod.NAT_PMP, m.order(loopback).first())
        net = "bureau"
        assertEquals(MapMethod.entries, m.order(loopback))
    }

    /** CX-10: three ports at once on a UPnP-only box, one discovery for all. */
    @Test fun portsAreOpenedTogether() {
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val ssdp = upnpOnlyBox(searches)
        val silentNat = udpServer { null }
        val wanted = listOf(MapProtocol.TCP to 4662, MapProtocol.UDP to 4672, MapProtocol.UDP to 4665)
        // before (main): no memory, one port after the other
        val forgetful = object : MethodMemory { override fun get(key: String): MapMethod? = null; override fun put(key: String, method: MapMethod) = Unit }
        val seq = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = ssdp, memory = forgetful)
        val one = ms { wanted.forEach { (p, port) -> assertTrue(seq.map(p, port) is MapResult.Mapped) } }
        searches.set(0)
        val par = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = ssdp)
        var results: List<MapResult> = emptyList()
        val all = ms { results = par.mapAll(wanted) }
        assertTrue(results.all { it is MapResult.Mapped })
        assertEquals(listOf(4662, 4672, 4665), results.map { (it as MapResult.Mapped).mapping.internalPort })
        // one SSDP search (its two search targets) for the three ports
        assertEquals(2, searches.get())
        println("Mesure CX-10 : 3 ports en $one ms l'un après l'autre sans mémoire (main), $all ms ensemble")
        fr.lillite.partage.core.MeasureLog.note("cx_ports_ensemble_ms" to all)
        assertTrue("$all ms contre $one ms", all * 2 < one)
    }

    /** CX-10: a new box (another network) is searched again, never the old box's control URL. */
    @Test fun newBoxIsDiscoveredAgain() {
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val ssdp = upnpOnlyBox(searches)
        val silentNat = udpServer { null }
        var net = "A"
        val m = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = ssdp, networkKey = { net })
        assertTrue(m.map(MapProtocol.TCP, 4662) is MapResult.Mapped)
        assertTrue(m.map(MapProtocol.UDP, 4672) is MapResult.Mapped)
        assertEquals(2, searches.get()) // the control URL is reused on the same box
        net = "B"
        assertTrue(m.map(MapProtocol.TCP, 4662) is MapResult.Mapped)
        assertEquals(4, searches.get())
        m.forgetBox()
        assertTrue(m.map(MapProtocol.TCP, 4662) is MapResult.Mapped)
        assertEquals(6, searches.get())
    }

    /** CX-9: the memory file keeps at most its limit, the most recent boxes. */
    @Test fun memoryFileIsBounded() {
        val f = java.io.File(java.nio.file.Files.createTempDirectory("box").toFile().also { it.deleteOnExit() }, "box.tsv").also { it.deleteOnExit() }
        val mem = MethodMemory.InFile(f, max = 3)
        listOf("a", "b", "c", "d").forEach { mem.put(it, MapMethod.PCP) }
        val again = MethodMemory.InFile(f, max = 3)
        assertEquals(null, again.get("a"))
        assertEquals(MapMethod.PCP, again.get("d"))
        assertEquals(3, f.readLines().size)
    }

    /** CX-28: a box where nothing opened is remembered, so the next first login does not wait for it. */
    @Test fun boxWithoutMappingIsRemembered() {
        val silentNat = udpServer { null }
        val ssdp = udpServer { null }
        val memory = MethodMemory.InMemory()
        val m = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = InetSocketAddress(loopback, ssdp), memory = memory)
        assertEquals(false, m.boxWithoutMapping())
        assertTrue(m.map(MapProtocol.TCP, 4662) is MapResult.Failed)
        assertEquals(true, m.boxWithoutMapping())
        // a later success wins over the « none » mark
        memory.put(m.boxKey(loopback), MapMethod.UPNP)
        assertEquals(false, m.boxWithoutMapping())
        // and the file keeps the mark across starts
        val f = java.io.File(java.nio.file.Files.createTempDirectory("box").toFile().also { it.deleteOnExit() }, "box.tsv").also { it.deleteOnExit() }
        MethodMemory.InFile(f).putNone("x")
        assertEquals(true, MethodMemory.InFile(f).isNone("x"))
        assertEquals(null, MethodMemory.InFile(f).get("x"))
        assertEquals(true, PortMapper(gateway = { null }).boxWithoutMapping())
    }

    @Test fun noGateway() {
        val r = PortMapper(gateway = { null }).map(MapProtocol.TCP, 4662) as MapResult.Failed
        assertTrue(r.reasons.single().contains("Aucune box"))
    }

    /** CX-37: a fake UPnP box; [keepsRules] = false says yes to AddPortMapping but shows nothing after. Returns its SSDP port. */
    private fun fakeIgd(
        calls: MutableList<String>, keepsRules: Boolean, readable: Boolean = true,
        rules: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap(),
    ): Int {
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
            fun arg(n: String) = Regex("<$n>([^<]*)</$n>").find(body)?.groupValues?.get(1).orEmpty()
            val key = arg("NewProtocol") + ":" + arg("NewExternalPort")
            val env = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>"""
            val (code, xml) = when {
                body.contains("AddPortMapping") -> { rules.takeIf { keepsRules }?.put(key, arg("NewInternalClient") + "|" + arg("NewInternalPort")); 200 to "$env</s:Body></s:Envelope>" }

                !readable && body.contains("GetSpecificPortMappingEntry") ->
                    500 to "$env<s:Fault><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>401</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>"

                body.contains("GetSpecificPortMappingEntry") -> rules[key]?.let { r ->
                    200 to "$env<u:R xmlns:u=\"urn:schemas-upnp-org:service:WANIPConnection:1\"><NewInternalPort>${r.substringAfter('|')}</NewInternalPort>" +
                        "<NewInternalClient>${r.substringBefore('|')}</NewInternalClient><NewEnabled>1</NewEnabled></u:R></s:Body></s:Envelope>"
                } ?: (500 to "$env<s:Fault><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>714</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>")

                body.contains("GetExternalIPAddress") -> 200 to "$env<u:R xmlns:u=\"urn:schemas-upnp-org:service:WANIPConnection:1\"><NewExternalIPAddress>198.51.100.9</NewExternalIPAddress></u:R></s:Body></s:Envelope>"

                else -> 200 to "$env</s:Body></s:Envelope>"
            }
            val bytes = xml.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        return udpServer { req ->
            "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\nLOCATION: $base/desc.xml\r\n\r\n".toByteArray()
                .takeIf { String(req).startsWith("M-SEARCH") }
        }
    }

    /** A NAT-PMP box that says yes to everything (some boxes say yes and then forward nothing). */
    private fun natPmpSaysYes(asked: MutableList<ByteArray> = CopyOnWriteArrayList()) = udpServer { req ->
        // no PCP: only NAT-PMP (version 0) answers
        when {
            req[0].toInt() != 0 -> null

            req.size == 2 -> ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(5).put(byteArrayOf(198.toByte(), 51, 100, 9)).array()

            else -> {
                asked += req
                val b = ByteBuffer.wrap(req)
                ByteBuffer.allocate(16).put(0).put((128 + req[1]).toByte()).putShort(0).putInt(5).putShort(b.getShort(4)).putShort(b.getShort(6)).putInt(7200).array()
            }
        }
    }

    /** CX-37: a NAT-PMP « yes » is checked with UPnP; the rule read back on the box wins and is confirmed. */
    @Test fun natPmpYesIsConfirmedByUpnp() {
        val calls = CopyOnWriteArrayList<String>()
        val mapper = PortMapper(gateway = { loopback }, natPort = natPmpSaysYes(), ssdpTarget = InetSocketAddress(loopback, fakeIgd(calls, keepsRules = true)))
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(MapMethod.UPNP, r.mapping.method)
        assertTrue(r.mapping.confirmed)
        assertEquals(MapMethod.NAT_PMP, r.mapping.alsoBy)
        assertTrue(calls.any { it.contains("AddPortMapping") } && calls.any { it.contains("GetSpecificPortMappingEntry") })
        // next time UPnP, the method the box really keeps, goes first
        assertEquals(MapMethod.UPNP, mapper.order(loopback).first())
    }

    /** CX-37: UPnP says yes but shows no rule, NAT-PMP says yes: the port is open on the box's word only. */
    @Test fun unconfirmedYesStaysUnconfirmed() {
        val calls = CopyOnWriteArrayList<String>()
        val mapper = PortMapper(gateway = { loopback }, natPort = natPmpSaysYes(), ssdpTarget = InetSocketAddress(loopback, fakeIgd(calls, keepsRules = false)))
        val r = mapper.map(MapProtocol.UDP, 4672) as MapResult.Mapped
        assertEquals(MapMethod.NAT_PMP, r.mapping.method)
        assertFalse(r.mapping.confirmed)
        // no UPnP at all: the NAT-PMP answer stands, not confirmed
        val alone = PortMapper(gateway = { loopback }, natPort = natPmpSaysYes(), ssdpTarget = InetSocketAddress(loopback, udpServer { null }))
        val a = alone.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(MapMethod.NAT_PMP, a.mapping.method)
        assertFalse(a.mapping.confirmed)
    }

    /** CX-37, the other way round: UPnP first (remembered) but not shown on the box, then NAT-PMP is asked too. */
    @Test fun unconfirmedUpnpFallsBackToNatPmp() {
        val calls = CopyOnWriteArrayList<String>()
        val asked = CopyOnWriteArrayList<ByteArray>()
        val memory = MethodMemory.InMemory()
        val mapper = PortMapper(gateway = { loopback }, natPort = natPmpSaysYes(asked), ssdpTarget = InetSocketAddress(loopback, fakeIgd(calls, keepsRules = false)), memory = memory)
        memory.put(mapper.boxKey(loopback), MapMethod.UPNP)
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(MapMethod.NAT_PMP, r.mapping.method)
        assertEquals(MapMethod.UPNP, r.mapping.alsoBy)
        assertFalse(r.mapping.confirmed)
        assertEquals(1, asked.size)
    }

    /** CX-37: a box that cannot read its rules back (401): both are asked, NAT-PMP stays the one remembered. */
    @Test fun unreadableBoxKeepsTheFirstYes() {
        val calls = CopyOnWriteArrayList<String>()
        val memory = MethodMemory.InMemory()
        val mapper = PortMapper(gateway = { loopback }, natPort = natPmpSaysYes(), ssdpTarget = InetSocketAddress(loopback, fakeIgd(calls, keepsRules = true, readable = false)), memory = memory)
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(MapMethod.NAT_PMP, r.mapping.method)
        assertEquals(MapMethod.UPNP, r.mapping.alsoBy)
        assertFalse(r.mapping.confirmed)
        assertTrue(calls.any { it.contains("AddPortMapping") })
        assertEquals(MapMethod.NAT_PMP, memory.get(mapper.boxKey(loopback)))
        // closing removes both
        mapper.unmap(r.mapping)
        assertTrue(calls.any { it.contains("DeletePortMapping") })
    }

    /** CX-37: a NAT-PMP box without UPnP is not searched again at each renewal (the search waits 2.5 s). */
    @Test fun noUpnpIsNotSearchedAgain() {
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val ssdp = udpServer { searches.incrementAndGet(); null }
        val mapper = PortMapper(gateway = { loopback }, natPort = natPmpSaysYes(), ssdpTarget = InetSocketAddress(loopback, ssdp))
        assertTrue(mapper.map(MapProtocol.TCP, 4662) is MapResult.Mapped)
        val after = searches.get()
        assertTrue(after > 0)
        Thread.sleep(31_000) // past the 30 s of the discovery's own memory
        val t = System.currentTimeMillis()
        assertTrue(mapper.map(MapProtocol.TCP, 4662) is MapResult.Mapped)
        assertEquals(after, searches.get())
        assertTrue(System.currentTimeMillis() - t < 1_500)
    }

    /** CX-31: a method turned off is never asked, not even to check a « yes »; none at all says so. */
    @Test fun disabledMethodIsNeverAsked() {
        val nat = java.util.concurrent.atomic.AtomicInteger()
        val natPort = udpServer { nat.incrementAndGet(); null }
        val calls = CopyOnWriteArrayList<String>()
        val mapper = PortMapper(gateway = { loopback }, natPort = natPort, ssdpTarget = InetSocketAddress(loopback, fakeIgd(calls, keepsRules = true)), methods = { setOf(MapMethod.UPNP) })
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(MapMethod.UPNP, r.mapping.method)
        assertEquals("ni PCP ni NAT-PMP demandés", 0, nat.get())
        assertEquals(listOf(MapMethod.UPNP), mapper.order(loopback))
        val none = PortMapper(gateway = { loopback }, natPort = natPort, methods = { emptySet() }).map(MapProtocol.TCP, 4662)
        assertTrue(none is MapResult.Failed && none.reasons.single().contains("coupées"))
        assertEquals(0, nat.get())
        // UPnP off: a NAT-PMP « yes » is not checked by UPnP
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val ssdp = udpServer { searches.incrementAndGet(); null }
        val asked = CopyOnWriteArrayList<ByteArray>()
        val noUpnp = PortMapper(gateway = { loopback }, natPort = natPmpSaysYes(asked), ssdpTarget = InetSocketAddress(loopback, ssdp), methods = { setOf(MapMethod.NAT_PMP) })
        assertTrue(noUpnp.map(MapProtocol.TCP, 4662, lifetimeSeconds = 1_800) is MapResult.Mapped)
        assertEquals(0, searches.get())
        assertEquals("bail demandé = réglage", 1_800, ByteBuffer.wrap(asked.single()).getInt(8))
    }

    /** A PCP renewal carries the nonce of the first request (RFC 6887, 11.2), or the box refuses it. */
    @Test fun pcpRenewalKeepsItsNonce() {
        val requests = CopyOnWriteArrayList<ByteArray>()
        val port = udpServer { req -> if (req[0].toInt() == 2 && req[1].toInt() == 1) { requests += req; pcpAnswer(req) } else null }
        val m = PortMapper(gateway = { loopback }, natPort = port, methods = { setOf(MapMethod.PCP) })
        assertTrue(m.map(MapProtocol.TCP, 4662) is MapResult.Mapped)
        assertTrue(m.map(MapProtocol.TCP, 4662) is MapResult.Mapped)
        assertTrue(m.map(MapProtocol.UDP, 4672) is MapResult.Mapped)
        val nonces = requests.map { it.copyOfRange(24, 36).toList() }
        assertEquals("même mappage, même nonce", nonces[0], nonces[1])
        assertFalse("autre mappage, autre nonce", nonces[0] == nonces[2])
    }

    /** CX-32: the epoch rule of RFC 6886 3.6: a counter that goes back means a restart; a frozen one says nothing. */
    @Test fun epochGoingBackIsARestart() {
        val seen = CopyOnWriteArrayList<String>()
        val m = PortMapper(gateway = { loopback })
        m.onBoxRestart = { seen += it }
        val t = 1_000_000L
        assertFalse(m.sawEpoch("box", 100, MapMethod.NAT_PMP, t))
        assertFalse("le compteur avance normalement", m.sawEpoch("box", 105, MapMethod.NAT_PMP, t + 5_000))
        assertFalse("à peu près à l'heure", m.sawEpoch("box", 160, MapMethod.NAT_PMP, t + 63_000))
        assertTrue("revenu près de 0", m.sawEpoch("box", 3, MapMethod.NAT_PMP, t + 70_000))
        assertEquals(listOf("box"), seen)
        // PCP has its own counter on the same box
        assertFalse(m.sawEpoch("box", 7, MapMethod.PCP, t + 70_000))
        // a counter stuck at 0
        assertFalse(m.sawEpoch("figée", 0, MapMethod.NAT_PMP, t))
        assertFalse(m.sawEpoch("figée", 0, MapMethod.NAT_PMP, t + 20_000))
        assertFalse(m.sawEpoch("figée", 0, MapMethod.NAT_PMP, t + 3_600_000))
        assertEquals(1, seen.size)
    }

    /** CX-32: the box's announcement on 5350 is heard (only from the gateway) and a restart is seen at once. */
    @Test fun announcementFromTheBoxIsHeard() {
        val seen = java.util.concurrent.CountDownLatch(1)
        val m = PortMapper(gateway = { loopback })
        m.onBoxRestart = { seen.countDown() }
        m.sawEpoch(m.boxKey(loopback), 40_000, MapMethod.NAT_PMP)
        val port = DatagramSocket(0).use { it.localPort }
        val listener = m.listenAnnouncements(port)!!
        closers += listener
        Thread.sleep(200)
        val announce = ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(2).put(byteArrayOf(198.toByte(), 51, 100, 9)).array()
        // another device on the network cannot make us think the box restarted
        val sent = runCatching {
            DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.2"), 0)).use { it.send(DatagramPacket(announce, announce.size, InetSocketAddress(loopback, port))) }
        }.isSuccess
        if (sent) assertFalse("annonce d'un autre appareil ignorée", seen.await(500, java.util.concurrent.TimeUnit.MILLISECONDS))
        DatagramSocket(0, loopback).use { it.send(DatagramPacket(announce, announce.size, InetSocketAddress(loopback, port))) }
        assertTrue("redémarrage vu en moins de 2 s", seen.await(2, java.util.concurrent.TimeUnit.SECONDS))
    }

    /** CX-32: the box is asked its epoch (NAT-PMP, else PCP ANNOUNCE) in one small packet. */
    @Test fun epochIsAskedOfTheBox() {
        val epoch = java.util.concurrent.atomic.AtomicInteger(9_000)
        val port = udpServer { req ->
            if (req[0].toInt() == 2 && req[1].toInt() == 0) ByteBuffer.allocate(24).put(2).put(0x80.toByte()).put(0).put(0).putInt(0).putInt(epoch.get()).put(ByteArray(12)).array() else null
        }
        val m = PortMapper(gateway = { loopback }, natPort = port)
        assertEquals(false, m.checkEpoch())
        epoch.set(1)
        assertEquals(true, m.checkEpoch())
        assertEquals(null, PortMapper(gateway = { loopback }, natPort = udpServer { null }).checkEpoch())
    }

    /** CX-33: a UPnP rule the box lost is seen at the check (one request); NAT-PMP alone cannot be read back. */
    @Test fun lostUpnpRuleIsSeen() {
        val calls = CopyOnWriteArrayList<String>()
        val rules = java.util.concurrent.ConcurrentHashMap<String, String>()
        val mapper = PortMapper(gateway = { loopback }, natPort = udpServer { null }, ssdpTarget = InetSocketAddress(loopback, fakeIgd(calls, keepsRules = true, rules = rules)))
        val r = mapper.map(MapProtocol.TCP, 4662) as MapResult.Mapped
        assertEquals(true, mapper.stillMapped(r.mapping))
        val before = calls.size
        rules.clear() // the box restarted and forgot
        assertEquals(false, mapper.stillMapped(r.mapping))
        assertEquals("une seule requête", before + 1, calls.size)
        assertEquals(null, mapper.stillMapped(r.mapping.copy(method = MapMethod.NAT_PMP, alsoBy = null)))
    }

    /** CX-32: a forged announcement far ahead of the box's counter is not recorded (it could prepare a false restart). */
    @Test fun forgedHighEpochIsIgnored() {
        val restarts = java.util.concurrent.atomic.AtomicInteger()
        val m = PortMapper(gateway = { loopback })
        m.onBoxRestart = { restarts.incrementAndGet() }
        m.sawEpoch(m.boxKey(loopback), 100, MapMethod.NAT_PMP)
        m.announced(loopback, ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(1_000_000).put(ByteArray(4)).array())
        assertFalse("le vrai compteur suivant n'est pas pris pour un redémarrage", m.sawEpoch(m.boxKey(loopback), 101, MapMethod.NAT_PMP))
        assertEquals(0, restarts.get())
    }

    /** CX-31: the epoch of a method turned off is never asked. */
    @Test fun epochFollowsTheMethods() {
        val v0 = java.util.concurrent.atomic.AtomicInteger()
        val v2 = java.util.concurrent.atomic.AtomicInteger()
        val port = udpServer { req -> if (req[0].toInt() == 0) v0.incrementAndGet() else v2.incrementAndGet(); null }
        assertEquals(null, PortMapper(gateway = { loopback }, natPort = port, methods = { setOf(MapMethod.PCP) }).checkEpoch())
        assertEquals("aucun paquet NAT-PMP", 0, v0.get())
        assertTrue(v2.get() > 0)
        v2.set(0)
        assertEquals(null, PortMapper(gateway = { loopback }, natPort = port, methods = { setOf(MapMethod.UPNP) }).checkEpoch())
        assertEquals(0, v0.get() + v2.get())
    }

    /** DG-36 : une box sans pare-feu IPv6 pilotable n'est plus cherchée après deux silences de suite, quel que soit le port, puis à nouveau sur demande. */
    @Test fun ipv6FirewallSearchedOncePerBox() {
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val ssdp = udpServer { req ->
            if (String(req).startsWith("M-SEARCH")) searches.incrementAndGet()
            null
        }
        val mapper = PortMapper(gateway = { loopback }, natPort = udpServer { null }, ssdpTarget = InetSocketAddress(loopback, ssdp))
        val me = InetAddress.getByName("::1") as java.net.Inet6Address
        fun ask(port: Int) = assertTrue(mapper.openPinhole(MapProtocol.TCP, me, port, gateway6 = InetAddress.getByName("::1")) is PinholeResult.Failed)
        ask(6881)
        val once = searches.get()
        assertTrue(once > 0)
        ask(6882) // a lost packet is no proof: searched a second time
        assertEquals(2 * once, searches.get())
        ask(6883); ask(6884)
        assertEquals(2 * once, searches.get())
        mapper.forgetFailures()
        ask(6881)
        assertEquals(3 * once, searches.get())
    }
}
