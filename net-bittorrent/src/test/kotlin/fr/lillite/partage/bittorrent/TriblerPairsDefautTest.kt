package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Test

/** BD-5: the Tribler peers by default are the best measured on the bench, and the old default moves once. */
class TriblerPairsDefautTest {
    @Test fun `BD-5 the default is the measured one`() {
        assertEquals(100, BtSettings().triblerMaxPeers)
        BtProfile.entries.forEach {
            assertEquals(it.name, 100, BtSettings.preset(it).triblerMaxPeers)
            // « Tout rétablir » and a new install: nothing left to move, a 30 chosen afterwards stays
            assertEquals(it.name, 30, BtSettings.preset(it).copy(triblerMaxPeers = 30).withMeasuredTribler().triblerMaxPeers)
        }
    }

    @Test fun `BD-5 the old default saved before moves once, a value set by hand stays`() {
        val old = BtSettings().copy(triblerMaxPeers = 30, triblerPeersRev = 0)
        val moved = old.withMeasuredTribler()
        assertEquals(100, moved.triblerMaxPeers)
        assertEquals(1, moved.triblerPeersRev)
        // set back to 30 by hand afterwards: it stays
        val again = moved.copy(triblerMaxPeers = 30)
        assertEquals(30, again.withMeasuredTribler().triblerMaxPeers)
        // another value chosen before the move stays too
        assertEquals(45, old.copy(triblerMaxPeers = 45).withMeasuredTribler().triblerMaxPeers)
    }
}
