package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class LanCastTest {
    private val me = ByteArray(16) { 1 }
    private val other = ByteArray(16) { 2 }

    @Test fun keepsLanClientsOnly() {
        var t = 0L
        val heard = ArrayList<LanPeer>()
        val l = LanCast({ me }, { 4662 }, now = { t })
        l.onPeer = { heard += it }
        val packet = LanCast.packet(other, 5000)
        l.heard(InetAddress.getByName("8.8.8.8"), packet) // Internet: never believed
        l.heard(InetAddress.getByName("192.168.1.20"), LanCast.packet(me, 4662)) // ourselves
        l.heard(InetAddress.getByName("192.168.1.30"), byteArrayOf(1, 2, 3)) // junk
        assertTrue(heard.isEmpty())
        l.heard(InetAddress.getByName("192.168.1.30"), packet)
        l.heard(InetAddress.getByName("192.168.1.30"), packet) // same client: told once
        assertEquals(1, heard.size)
        assertEquals(5000, heard[0].tcpPort)
        assertTrue(l.isPeer(InetAddress.getByName("192.168.1.30")))
        assertEquals("02".repeat(16), l.peers().single().userHash)
    }

    @Test fun packetRoundTrip() {
        val (h, p) = LanCast.parse(LanCast.packet(other, 65535))!!
        assertTrue(h.contentEquals(other))
        assertEquals(65535, p)
    }
}
