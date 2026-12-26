package fr.lillite.partage.bittorrent.i2p

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The I2P DHT announces again at once under a new destination (the router restarted). */
class AnnounceClockTest {
    private val interval = I2pDhtService.ANNOUNCE_INTERVAL

    @Test fun announcedEveryIntervalOnly() {
        val c = AnnounceClock(interval)
        assertTrue("jamais annoncé : dû", c.due("a", 0))
        c.mark("a", 1_000)
        assertFalse(c.due("a", 1_000 + interval - 1))
        assertTrue(c.due("a", 1_000 + interval))
        assertTrue("un autre torrent reste dû", c.due("b", 1_000))
    }

    @Test fun aNewDestinationMakesEveryTorrentDue() {
        val c = AnnounceClock(interval)
        c.mark("a", 10_000)
        c.mark("b", 10_000)
        assertFalse(c.due("a", 20_000))
        c.newDestination()
        assertTrue(c.due("a", 20_000))
        assertTrue(c.due("b", 20_000))
    }

    @Test fun aRemovedTorrentIsForgotten() {
        val c = AnnounceClock(interval)
        c.mark("a", 10_000)
        c.mark("b", 10_000)
        c.keepOnly(setOf("b"))
        assertTrue("retiré puis rajouté : dû", c.due("a", 10_001))
        assertFalse(c.due("b", 10_001))
    }
}
