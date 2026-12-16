package fr.lillite.partage.ed2k

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class PortTestTest {
    private fun serve(body: String, block: (String) -> Unit) {
        val h = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        h.createContext("/port/") { ex ->
            val b = body.replace("PORT", ex.requestURI.path.substringAfterLast('/')).toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        h.start()
        try { block("http://127.0.0.1:${h.address.port}/port/") } finally { h.stop(0) }
    }

    private val state = Ed2kState(running = true, ports = Ed2kPorts(4662, 4672, 4672), portMapping = "Ports non ouverts sur la box : ouverture automatique refusée ou absente")

    @Test fun closedPortGivesAdvice() = serve("""{"ip":"203.0.113.9","port":PORT,"reachable":false,"status":"refused"}""") { url ->
        val t = PortTest.tcp(4662, url)
        assertEquals(Triple("203.0.113.9", false, "refused"), t)
        val r = PortTest.diagnose(t, state, vpn = false)
        assertFalse(r.tcpOpen!!)
        assertTrue(r.advice.first().contains("box"))
        assertTrue(r.advice.any { it.contains("UPnP") })
    }

    @Test fun openPort() = serve("""{"ip":"203.0.113.9","port":PORT,"reachable":true}""") { url ->
        val r = PortTest.diagnose(PortTest.tcp(4662, url), state, vpn = false)
        assertTrue(r.tcpOpen!!)
        assertTrue(r.advice.first().contains("ouvert"))
    }

    @Test fun cgnatAndVpnAdvice() {
        assertTrue(PortTest.isCgnat("100.72.1.2"))
        assertFalse(PortTest.isCgnat("192.168.1.2"))
        val r = PortTest.diagnose(Triple("198.51.100.1", false, "refused"), state.copy(externalAddress = "100.72.1.2"), vpn = false)
        assertTrue(r.cgnat)
        assertTrue(r.advice.first().contains("CGNAT"))
        val v = PortTest.diagnose(Triple("198.51.100.1", false, "refused"), state, vpn = true)
        assertTrue(v.advice.first().contains("VPN"))
    }

    @Test fun serviceDown() {
        val t = PortTest.tcp(4662, "http://127.0.0.1:1/port/")
        assertNull(t.second)
        assertTrue(PortTest.diagnose(t, state, false).advice.any { it.contains("réessayez") })
    }

    /** CX-36: the public port the box gave is the one tested and announced: it is not « another port » any more. */
    @Test fun publicPortIsTheOneTested() {
        val moved = state.copy(portStatus = PortStatus.OPEN, externalAddress = "198.51.100.20", externalTcpPort = 14662)
        assertEquals(PortBlock.BOX_FILTERS, PortTest.block("198.51.100.20", false, moved, false, testedPort = 14662))
        // a test of the local port (an old one) still says the box gave another port
        assertEquals(PortBlock.PORT_CHANGED, PortTest.block("198.51.100.20", false, moved, false, testedPort = 4662))
        val r = PortTest.diagnose(Triple("198.51.100.20", true, "ouvert"), moved, vpn = false, testedPort = 14662)
        assertEquals(14662, r.testedPort)
        assertTrue(r.advice.first(), r.advice.first().contains("14662") && r.advice.first().contains("port ${state.ports.tcp} du téléphone"))
        assertTrue("le test vaut pour l'état", r.appliesTo(moved))
    }

    /** CX-37: why a port opened on the box stays closed from the Internet. */
    @Test fun causeOfAClosedPort() {
        val open = state.copy(portStatus = PortStatus.OPEN, portMapping = "Ports ouverts sur la box (NAT-PMP)", externalAddress = "198.51.100.20", externalTcpPort = 4662)
        fun cause(s: Ed2kState, seen: String? = "198.51.100.20", vpn: Boolean = false) = PortTest.block(seen, false, s, vpn)
        assertEquals(PortBlock.CGNAT, cause(open.copy(externalAddress = "100.72.1.2")))
        assertEquals(PortBlock.DOUBLE_NAT, cause(open.copy(externalAddress = "192.168.1.1")))
        assertEquals(PortBlock.DOUBLE_NAT, cause(open.copy(externalAddress = "10.0.0.1")))
        assertEquals(PortBlock.DOUBLE_NAT, cause(open.copy(externalAddress = "172.20.0.1")))
        assertEquals(PortBlock.NOT_OUR_ADDRESS, cause(open, seen = "203.0.113.5"))
        assertEquals(PortBlock.PORT_CHANGED, cause(open.copy(externalTcpPort = 51000)))
        assertEquals(PortBlock.BOX_FILTERS, cause(open))
        assertEquals(PortBlock.VPN, cause(open, vpn = true))
        // seen over IPv6: nothing to conclude from the addresses, and no false CGNAT
        assertNull(cause(open.copy(externalAddress = "198.51.100.21"), seen = "2001:db8::5"))
        assertFalse(PortTest.diagnose(Triple("2001:db8::5", false, "refused"), open, vpn = false).cgnat)
        // open, or the test could not run: no cause
        assertNull(PortTest.block("198.51.100.20", true, open, false))
        assertNull(PortTest.block(null, null, open, false))
        // the advice says the cause first
        val r = PortTest.diagnose(Triple("198.51.100.20", false, "refused"), open.copy(externalAddress = "100.72.1.2"), vpn = false)
        assertEquals(PortBlock.CGNAT, r.block)
        assertTrue(r.advice.first(), r.advice.first().contains("IPv4 publique"))
    }
}
