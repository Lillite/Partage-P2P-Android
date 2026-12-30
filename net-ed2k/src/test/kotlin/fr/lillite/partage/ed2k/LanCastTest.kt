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

    /** DG-60 : sans réseau local au démarrage, le groupe est rejoint plus tard, et de nouveau après un changement de réseau. */
    @Test fun joinsTheGroupOnceTheLocalNetworkIsThere() {
        var t = 1_000_000L
        var wifi = false
        var joins = 0
        var tries = 0
        val port = java.net.DatagramSocket(0).use { it.localPort }
        val l = LanCast({ me }, { 4662 }, java.net.InetSocketAddress(LanCast.GROUP, port), { t }, {
            tries++
            if (wifi) joins++ else throw java.io.IOException("No such device")
        })
        l.start()
        try {
            assertTrue(l.running)
            assertEquals(1, tries)
            t += 10_000
            l.tick()
            assertEquals("un essai par minute", 1, tries)
            t += LanCast.ANNOUNCE_MS
            l.tick()
            assertEquals(2 to 0, tries to joins)
            wifi = true
            t += LanCast.ANNOUNCE_MS
            l.tick()
            t += LanCast.ANNOUNCE_MS
            l.tick()
            assertEquals("rejoint une seule fois", 3 to 1, tries to joins)
            l.networkChanged()
            l.tick()
            assertEquals("nouveau réseau, rejoint de nouveau", 2, joins)
        } finally {
            l.stop()
        }
    }
}
