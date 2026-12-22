package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

/** CX-64: each connected peer is counted once, by the way it came. */
class BtOriginsTest {
    private val net = InetAddress.getByName("203.0.113.9")
    private val lan = InetAddress.getByName("192.168.1.20")

    @Test fun cx64EachWayInIsCountedApart() {
        assertEquals(BtOrigins.Origin.DIRECT, BtOrigins.of(0, 0, net))
        assertEquals(BtOrigins.Origin.OUTGOING, BtOrigins.of(BtInbound.LOCAL_CONNECTION, 0, net))
        assertEquals(BtOrigins.Origin.OUTGOING, BtOrigins.of(0, 0, null))
        assertEquals(BtOrigins.Origin.HOLEPUNCHED, BtOrigins.of(PeerFlags.HOLEPUNCHED or BtInbound.LOCAL_CONNECTION, 0, net))
        assertEquals(BtOrigins.Origin.I2P, BtOrigins.of(PeerFlags.I2P, 0, null))
        assertEquals(BtOrigins.Origin.WEBTORRENT, BtOrigins.of(PeerFlags.RTC or BtInbound.LOCAL_CONNECTION, 0, net))
        assertEquals(BtOrigins.Origin.LOCAL, BtOrigins.of(0, 0, lan))
        assertEquals(BtOrigins.Origin.LOCAL, BtOrigins.of(BtInbound.LOCAL_CONNECTION, BtInbound.SOURCE_LSD, net))
    }

    @Test fun cx64SumsAddUp() {
        var all = BtOrigins()
        BtOrigins.Origin.entries.forEach { all += it }
        all += BtOrigins.Origin.DIRECT
        assertEquals(BtOrigins(direct = 2, holepunched = 1, outgoing = 1, i2p = 1, webTorrent = 1, local = 1), all)
        assertEquals(7, all.total)
    }
}
