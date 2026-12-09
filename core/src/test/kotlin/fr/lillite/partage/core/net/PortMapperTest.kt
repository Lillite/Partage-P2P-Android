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

    @Test fun upnpLocationOutsideTheLocalNetworkIsIgnored() {
        val ssdp = udpServer { "HTTP/1.1 200 OK\r\nLOCATION: http://93.184.216.34/desc.xml\r\n\r\n".toByteArray() }
        val silentNat = udpServer { null }
        val r = PortMapper(gateway = { loopback }, natPort = silentNat, ssdpTarget = InetSocketAddress(loopback, ssdp))
            .map(MapProtocol.TCP, 4662) as MapResult.Failed
        assertEquals(3, r.reasons.size)
        assertTrue(r.reasons.last(), r.reasons.last().startsWith("UPnP : aucun routeur UPnP compatible"))
    }

    @Test fun noGateway() {
        val r = PortMapper(gateway = { null }).map(MapProtocol.TCP, 4662) as MapResult.Failed
        assertTrue(r.reasons.single().contains("Aucune box"))
    }
}
