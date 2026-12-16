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

    /** CX-56: only a peer that opened the connection to us by itself proves our port open. */
    @Test fun whichPeersProveThePortOpen() {
        assertEquals(false, BtInbound.incomingUtp(0))
        assertEquals(true, BtInbound.incomingUtp(PeerFlags.UTP))
        // we opened it, we punched the hole, or it came through I2P or a browser: says nothing of the port
        listOf(BtInbound.LOCAL_CONNECTION, BtInbound.LOCAL_CONNECTION or PeerFlags.UTP, PeerFlags.UTP or PeerFlags.HOLEPUNCHED, PeerFlags.I2P, PeerFlags.RTC)
            .forEach { assertEquals(Integer.toBinaryString(it), null, BtInbound.incomingUtp(it)) }
    }
}
