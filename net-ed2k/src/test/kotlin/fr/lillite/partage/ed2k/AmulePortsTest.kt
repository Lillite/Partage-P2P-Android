package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket

/** #318: the aMule of the tests never gets a TCP port whose server UDP port (+3) is taken (amuled crashes). */
class AmulePortsTest {
    @Test fun theGivenPortAndItsServerUdpPortAreFree() {
        repeat(20) {
            val tcp = AmulePorts.tcp()
            ServerSocket().use { it.bind(InetSocketAddress("0.0.0.0", tcp)) }
            DatagramSocket(InetSocketAddress("0.0.0.0", tcp + AmulePorts.SERVER_UDP_OFFSET)).close()
        }
    }

    @Test fun aPortWhoseServerUdpPortIsTakenIsSkipped() {
        // the real case: the UDP port + 3 of the first candidate is held by someone else
        DatagramSocket(InetSocketAddress("0.0.0.0", 0)).use { held ->
            val first = held.localPort - AmulePorts.SERVER_UDP_OFFSET
            val second = AmulePorts.freeTcp()
            val candidates = ArrayDeque(listOf(first, second))
            assertFalse(AmulePorts.udpFree(held.localPort)) // the real probe sees it taken
            assertEquals(second, AmulePorts.tcp(candidate = { candidates.removeFirst() }, isUdpFree = { it != held.localPort }))
        }
    }

    @Test fun reservedPortsAreNeverGiven() {
        val candidates = ArrayDeque(listOf(5000, 6000, 7000))
        // 5003 is the client UDP port already given; 6000 itself is reserved
        assertEquals(7000, AmulePorts.tcp(reserved = setOf(5003, 6000), candidate = { candidates.removeFirst() }, isUdpFree = { true }))
    }

    @Test fun theClientUdpPortIsNeverTheServerUdpPort() {
        val candidates = ArrayDeque(listOf(4003, 4100))
        assertEquals(4100, AmulePorts.udp(4000, candidate = { candidates.removeFirst() }))
        assertNotEquals(4003, AmulePorts.udp(4000))
    }

    @Test fun aRestartWaitsForTheServerUdpPortThenSaysWhyItCannot() {
        val port = DatagramSocket(InetSocketAddress("0.0.0.0", 0)).use { it.localPort }
        AmulePorts.waitUdpFree(port) // free: returns at once
        DatagramSocket(InetSocketAddress("0.0.0.0", 0)).use { held ->
            val e = assertThrows(IllegalStateException::class.java) { AmulePorts.waitUdpFree(held.localPort, timeoutMs = 300) }
            assertTrue(e.message!!.contains("#318"))
        }
    }

    @Test fun noFreePortIsSaidNeverHidden() {
        val e = assertThrows(IllegalStateException::class.java) { AmulePorts.tcp(candidate = { 5000 }, isUdpFree = { false }) }
        assertTrue(e.message!!.contains("#318"))
        assertFalse(AmulePorts.udpFree(0) || AmulePorts.udpFree(70000))
    }
}
