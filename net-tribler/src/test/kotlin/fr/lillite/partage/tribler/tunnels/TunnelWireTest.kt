package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.tribler.Discovery
import fr.lillite.partage.tribler.WireReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** LH-14: the flags piggybacked on introductions, and what the engine reports. */
class TunnelWireTest {
    @Test fun flagsAreOneBigEndianU16AsPyIpv8Packs() {
        // py-ipv8 Flags: pack(">H", reduce(or, [1, 2, 4])) == b"\x00\x07"
        assertArrayEquals(byteArrayOf(0, 7), TunnelFlags.encode(TunnelFlags.RELAY or TunnelFlags.EXIT_BT or TunnelFlags.EXIT_IPV8))
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0), TunnelFlags.encode(TunnelFlags.EXIT_HTTP))
        assertEquals(TunnelFlags.EXIT_BACKUP or TunnelFlags.SPEED_TEST, TunnelFlags.decode(byteArrayOf(0x40, 8)))
        // nothing piggybacked: no flag; a cut field: refused (never a guess)
        assertEquals(0, TunnelFlags.decode(ByteArray(0)))
        assertNull(TunnelFlags.decode(byteArrayOf(1)))
    }

    @Test fun introductionsCarryTheirExtraBytesBothStyles() {
        val a = InetSocketAddress("127.0.0.1", 7000)
        val none = InetSocketAddress("0.0.0.0", 0)
        for (newStyle in listOf(false, true)) {
            val req = Discovery.IntroRequest(a, none, none, true, 4242, true, newStyle, extra = byteArrayOf(0, 3))
            val back = Discovery.readIntroRequest(WireReader(Discovery.introRequest(9, req)), newStyle)
            assertEquals(4242, back.identifier)
            assertArrayEquals(byteArrayOf(0, 3), back.extra)
            val resp = Discovery.IntroResponse(a, none, none, none, none, 77, true, false, false, newStyle, extra = byteArrayOf(0, 6))
            val r = Discovery.readIntroResponse(WireReader(Discovery.introResponse(9, resp)), newStyle)
            assertEquals(77, r.identifier)
            assertArrayEquals(byteArrayOf(0, 6), r.extra)
            // and without any: empty, as before
            assertEquals(0, Discovery.readIntroRequest(WireReader(Discovery.introRequest(9, req.copy(extra = ByteArray(0)))), newStyle).extra.size)
        }
    }

    @Test fun theEnginesCountsAreRead() {
        val c = TunnelCounts.parse("""{"running":true,"ready":2,"building":1,"hidden":0,"relays":3,"exits":0,"peers":17}""")
        assertEquals(TunnelCounts(true, 2, 1, 0, 3, 0, 17), c)
        // LH-16, LH-17: the byte sums, beyond what an Int holds
        val b = TunnelCounts.parse("""{"running":true,"ready":1,"building":0,"hidden":0,"relays":0,"exits":0,"peers":3,"ourBytes":5000000000,"relayBytes":12,"exitBytes":7}""")
        assertEquals(5_000_000_000L, b.ourBytes)
        assertEquals(12L, b.relayBytes)
        assertEquals(7L, b.exitBytes)
        assertTrue(!TunnelCounts.parse("""{"running":false}""").running)
        assertEquals(TunnelCounts(), TunnelCounts.parse("pas du JSON"))
    }

    @Test fun theCommunityIsTriblers() {
        assertEquals("a3591a6bd89bbaca0974062a1287afcfbc6fd6bc", TunnelCommunity.COMMUNITY_ID.joinToString("") { "%02x".format(it) })
    }
}
