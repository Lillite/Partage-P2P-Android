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
}
