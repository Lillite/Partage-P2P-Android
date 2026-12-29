package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** The SAM-style pair of TestPorts: a TCP server and a UDP socket on the port just below. */
class TestPortsTest {
    @Test fun samPairBindsNeighbouringPortsOnLoopback() {
        repeat(20) {
            val (tcp, udp) = TestPorts.samPair()
            tcp.use {
                udp.use {
                    assertTrue(tcp.isBound)
                    assertTrue(udp.isBound)
                    assertEquals(tcp.localPort - 1, udp.localPort)
                    assertEquals(InetAddress.getLoopbackAddress(), tcp.inetAddress)
                    assertEquals(InetAddress.getLoopbackAddress(), udp.localAddress)
                }
            }
            assertTrue(tcp.isClosed)
            assertTrue(udp.isClosed)
        }
    }

    @Test fun samPairNeverReturnsATakenUdpPort() {
        // Each pair stays open while the next is asked: no pair may reuse a port already held.
        val held = (1..10).map { TestPorts.samPair() }
        try {
            val udpPorts = held.map { it.second.localPort }
            assertEquals(udpPorts.size, udpPorts.toSet().size)
            assertFalse(held.any { (t, u) -> t.isClosed || u.isClosed })
        } finally {
            held.forEach { (t, u) ->
                t.close()
                u.close()
            }
        }
    }
}
