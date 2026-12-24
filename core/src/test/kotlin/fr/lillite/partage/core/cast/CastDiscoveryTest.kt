package fr.lillite.partage.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** LG-12 (SSDP answers) and LG-14 (where the stream for a TV may be opened). */
class CastDiscoveryTest {
    private val tv = InetAddress.getByName("192.168.1.20")

    private fun crlf(vararg lines: String) = (lines.toList() + "" + "").joinToString(Char(13).toString() + Char(10))

    @Test
    fun anSsdpAnswerGivesItsDescription() {
        val text = crlf(
            "HTTP/1.1 200 OK", "CACHE-CONTROL: max-age=1800", "LOCATION: http://192.168.1.20:8000/desc.xml",
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1", "USN: uuid:abc::urn:schemas-upnp-org:device:MediaRenderer:1", "SERVER: Linux UPnP/1.0",
        )
        val a = Ssdp.parse(text, tv)!!
        assertEquals("http://192.168.1.20:8000/desc.xml", a.location)
        assertTrue(a.usn.startsWith("uuid:abc"))
        assertTrue(Ssdp.sameHost(a.location, tv))
        assertFalse(Ssdp.sameHost("http://192.168.1.99:8000/desc.xml", tv))
        assertNull(Ssdp.parse(crlf("M-SEARCH * HTTP/1.1", "ST: ssdp:all"), tv))
        assertNull(Ssdp.parse(crlf("HTTP/1.1 200 OK", "LOCATION: file:///etc/passwd"), tv))
    }

    @Test
    fun theSearchAsksForRenderers() {
        val s = Ssdp.search()
        assertTrue(s.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertTrue(s.contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n"))
        assertTrue(s.endsWith("\r\n\r\n"))
    }

    @Test
    fun theStreamOpensOnlyOnTheTvsOwnNetworkNeverOnTheVpn() {
        val wifi = CastNet.Iface("wlan0", InetAddress.getByName("192.168.1.10"), 24, vpn = false)
        val vpn = CastNet.Iface("tun0", InetAddress.getByName("192.168.1.200"), 24, vpn = true)
        val other = CastNet.Iface("eth0", InetAddress.getByName("10.0.0.5"), 8, vpn = false)
        assertEquals(wifi.address, CastNet.localFor(tv, listOf(vpn, other, wifi)))
        assertNull(CastNet.localFor(tv, listOf(vpn, other)))
        // a TV outside the local network never gets a stream (LG-19)
        assertNull(CastNet.localFor(InetAddress.getByName("8.8.8.8"), listOf(wifi, CastNet.Iface("x", InetAddress.getByName("8.8.4.4"), 8, false))))
        assertNull(CastNet.localFor(InetAddress.getLoopbackAddress(), listOf(wifi)))
    }

    @Test
    fun subnets() {
        val a = InetAddress.getByName("192.168.1.10")
        assertTrue(CastNet.sameSubnet(a, InetAddress.getByName("192.168.1.250"), 24))
        assertFalse(CastNet.sameSubnet(a, InetAddress.getByName("192.168.2.1"), 24))
        assertTrue(CastNet.sameSubnet(a, InetAddress.getByName("192.168.3.1"), 22))
        assertFalse(CastNet.sameSubnet(a, InetAddress.getByName("192.168.4.1"), 22))
        assertFalse(CastNet.sameSubnet(a, InetAddress.getByName("fe80::1"), 24))
    }

    @Test
    fun loopbackIsNeverATvOutsideTheEmulatorTests() {
        val two = InetAddress.getByName("127.0.0.2")
        assertFalse(CastNet.isTv(two))
        assertFalse(CastNet.isTv(InetAddress.getLoopbackAddress()))
        CastNet.loopbackTvForTests = true
        try {
            // airplane mode: 127.0.0.2 stands for the local network, 127.0.0.1 (the phone itself) never
            assertTrue(CastNet.isTv(two))
            assertFalse(CastNet.isTv(InetAddress.getByName("127.0.0.1")))
        } finally {
            CastNet.loopbackTvForTests = false
        }
    }
}
