package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bits of libtorrent 2.1's peer_info flags, as the Peers tab reads them. */
class PeerFlagsTest {
    @Test fun transportAndEncryption() {
        assertEquals("TCP", PeerFlags.transport(0))
        assertEquals("µTP", PeerFlags.transport(PeerFlags.UTP))
        assertEquals("µTP (percé)", PeerFlags.transport(PeerFlags.UTP or PeerFlags.HOLEPUNCHED))
        assertEquals("I2P", PeerFlags.transport(PeerFlags.I2P))
        assertEquals("WebTorrent", PeerFlags.transport(PeerFlags.RTC))
        assertEquals("en clair", PeerFlags.encryption(0))
        assertEquals("chiffré (RC4)", PeerFlags.encryption(PeerFlags.RC4))
        assertEquals("en-tête chiffré", PeerFlags.encryption(PeerFlags.HEADER_ONLY))
        // RC4 peers (bit 19) were missing from the « E » flag before.
        assertTrue(PeerFlags.of(PeerFlags.RC4 or 32, 0).split(' ').contains("E"))
        assertTrue(PeerFlags.of(PeerFlags.RTC or 32, 2).split(' ').containsAll(listOf("W", "H")))
    }

    /** CX-56: only a peer from the Internet that opened the connection to us by itself, on our current address, proves our port open. */
    @Test fun whichPeersProveThePortOpen() {
        // libtorrent 2.1 peer_info.hpp: local_connection = 1 << 5, peer_source_flags lsd = 1 << 3
        assertEquals(32, BtInbound.LOCAL_CONNECTION)
        assertEquals(8, BtInbound.SOURCE_LSD)
        fun ip(s: String) = java.net.InetAddress.getByName(s)
        val ours = setOf(ip("192.168.1.20"), ip("2a01:e0a:1::20"))
        val v4 = ip("203.0.113.9")
        val v6 = ip("2001:db8::9")
        fun kind(flags: Int, remote: java.net.InetAddress?, local: java.net.InetAddress? = ip("192.168.1.20"), source: Int = 2) =
            BtInbound.kind(flags, source, remote, local, ours)
        assertEquals(BtInbound.Kind.TCP_V4, kind(0, v4))
        assertEquals(BtInbound.Kind.UTP_V4, kind(PeerFlags.UTP, v4))
        assertEquals(BtInbound.Kind.TCP_V6, kind(0, v6, ip("2a01:e0a:1::20")))
        assertEquals(BtInbound.Kind.UTP_V6, kind(PeerFlags.UTP, v6, ip("2a01:e0a:1::20")))
        // we opened it, we punched the hole, or it came through I2P or a browser
        listOf(BtInbound.LOCAL_CONNECTION, BtInbound.LOCAL_CONNECTION or PeerFlags.UTP, PeerFlags.UTP or PeerFlags.HOLEPUNCHED, PeerFlags.I2P, PeerFlags.RTC)
            .forEach { assertEquals(Integer.toBinaryString(it), null, kind(it, v4)) }
        // the local network: the box forwarded nothing
        listOf("192.168.1.30", "10.0.0.4", "172.20.1.1", "100.64.3.4", "100.127.255.1", "127.0.0.1", "fe80::1", "fd12::1").forEach { assertEquals(it, null, kind(0, ip(it))) }
        assertEquals("trouvé par LSD", null, kind(0, v4, source = BtInbound.SOURCE_LSD))
        // still connected on the previous network's address, or addresses unreadable
        assertEquals(null, kind(0, v4, ip("100.70.1.2")))
        assertEquals(null, kind(0, null))
        assertEquals(null, kind(0, v4, null))
    }

    @Test fun everythingProvedStopsTheReading() {
        val all = BtInbound() + BtInbound.Kind.TCP_V4 + BtInbound.Kind.UTP_V4 + BtInbound.Kind.TCP_V6
        assertEquals(false, all.all)
        assertEquals(true, (all + BtInbound.Kind.UTP_V6).all)
    }
}
