package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** The trace of aMule's attempts towards a source (tickets #254 and #306) reads the kernel's tables right. */
class AmuleSourceTrailTest {
    @Test fun readsTheKernelAddressForm() {
        assertEquals("127.0.0.1:8080", AmuleSourceTrail.address("0100007F:1F90"))
        assertEquals("10.77.0.4:4662", AmuleSourceTrail.address("04004D0A:1236"))
        // a dual-stack socket in /proc/net/tcp6
        assertEquals("127.0.0.1:8080", AmuleSourceTrail.address("0000000000000000FFFF00000100007F:1F90"))
        assertEquals("[00000000000000000000000001000000]:8080", AmuleSourceTrail.address("00000000000000000000000001000000:1F90"))
    }

    @Test fun seesAConnectionToThePortAndKeepsItsChanges() {
        val loopback = InetAddress.getLoopbackAddress()
        val server = ServerSocket(0, 5, loopback)
        val trail = AmuleSourceTrail(server.localPort)
        try {
            // only the sockets that end at the port: not the listening one itself
            assertEquals("", trail.sockets())
            val client = Socket(loopback, server.localPort)
            val accepted = server.accept()
            val seen = trail.sockets()
            assertTrue(seen, seen.contains("127.0.0.1:${client.localPort} -> 127.0.0.1:${server.localPort} ESTABLISHED"))
            val until = System.currentTimeMillis() + 5_000
            while ("ESTABLISHED" !in trail.report() && System.currentTimeMillis() < until) Thread.sleep(50)
            assertTrue(trail.report(), "ESTABLISHED" in trail.report())
            accepted.close()
            client.close()
        } finally {
            trail.close()
            server.close()
        }
    }

    @Test fun saysWhenNothingCame() {
        AmuleSourceTrail(1).use { assertEquals("aucun socket vers le port 1", it.report()) }
    }
}
