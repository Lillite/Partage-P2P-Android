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
}
