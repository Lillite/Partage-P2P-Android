package fr.lillite.partage.bittorrent.vuze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** LD-40: ids computed exactly as BiglyBT 4.2 computes them (values printed by its DHTUDPUtils.getNodeID). */
class VuzeIdsTest {
    private fun id(ip: String, port: Int) = VuzeIds.hex(VuzeIds.nodeId(InetSocketAddress(InetAddress.getByName(ip), port), 54))

    @Test
    fun nodeIdsAreBiglyBtOnes() {
        assertEquals("9ab171af0efd4132be490ad91fa131102d6fdc2d", id("1.2.3.4", 6881))
        assertEquals("b573d1b9ff3bed4bfb0e2a3c0744e7655ecdcb53", id("203.0.113.250", 51413))
        assertEquals("384ccd2b2f5890730369977a42b37a0fcabadd68", id("127.0.0.1", 6890))
        // IPv6: Java SE's text form (eight groups), never Android's « :: » form
        assertEquals("abe5956de6bf30c26f411568037f2cb522c237ce", id("2001:db8::1", 6881))
        assertEquals("3f5fe96051e3b050ec3519feb52b7a2ad7072922", id("2a01:e0a:1f:e0f0:abcd:12:0:ff", 40000))
    }

    @Test
    fun oneMachineHasFewIds() {
        // ports folded modulo 5: 6881 and 6886 are the same node for the DHT
        assertEquals(id("1.2.3.4", 6881), id("1.2.3.4", 6886))
        val ports = (1024..1124).map { id("1.2.3.4", it) }.toSet()
        assertTrue("au plus 5 identifiants par machine : ${ports.size}", ports.size <= 5)
    }

    @Test
    fun keysAndDistances() {
        val infohash = ByteArray(20) { it.toByte() }
        assertEquals(20, VuzeIds.key(infohash).size)
        assertEquals(VuzeIds.hex(VuzeIds.key(infohash + 3.toByte())), VuzeIds.hex(VuzeIds.diversified(infohash, 3)))
        val t = ByteArray(20)
        val near = ByteArray(20).also { it[19] = 1 }
        val far = ByteArray(20).also { it[0] = 1 }
        assertTrue(VuzeIds.closer(t, near, far) < 0)
        assertEquals(159, VuzeIds.sharedBits(t, near))
        assertEquals(7, VuzeIds.sharedBits(t, far))
        assertEquals(160, VuzeIds.sharedBits(t, t))
    }
}
