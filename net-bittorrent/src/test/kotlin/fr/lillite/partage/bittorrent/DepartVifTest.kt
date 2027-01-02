package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OPT-21 and OPT-22: the wait for µTP that follows the line, and the speed shown. */
class DepartVifTest {
    private val set = BtSettings.UTP_CONNECT_MS

    @Test fun aQuickLineWaitsLessForUtp() {
        assertEquals(UtpWait.SHORTEST_MS, UtpWait.of(listOf(20, 30, 40, 50), set, null))
        assertEquals(900, UtpWait.of(listOf(100, 150, 180, 200), set, null))
    }

    /** A phone network under load answers late: its peers are given the whole time set. */
    @Test fun aSlowLineKeepsTheWholeWait() {
        assertEquals(set, UtpWait.of(listOf(300, 500, 600, 900), set, null))
        assertEquals(set, UtpWait.of(listOf(300, 500, 600, 900), set, 700))
    }

    @Test fun theUsersOwnWaitIsNeverChanged() {
        assertNull(UtpWait.of(listOf(20, 30, 40, 50), 3_000, null))
        assertNull(UtpWait.of(listOf(20, 30, 40, 50), 3_000, 600))
    }

    @Test fun tooFewAnswersOrASmallChangeKeepTheWaitInForce() {
        assertNull(UtpWait.of(listOf(20, 30), set, null))
        assertEquals(800, UtpWait.of(listOf(20), set, 800))
        assertNull("plus personne ne répond", UtpWait.of(emptyList(), set, 800))
        assertEquals(800, UtpWait.of(listOf(200, 200, 200, 200), set, 800))
    }

    /** What libtorrent shows ten seconds after the start is shown after three, and the end of it too. */
    @Test fun theSpeedShownIsTheRealOne() {
        val rate = RecentRate()
        var bytes = 0L
        var smoothed = 0.0
        var shownAt = 0
        var smoothedAt = 0
        for (second in 0..30) {
            val (down, _) = rate.of("t", second * 1_000L, bytes, 0)
            if (shownAt == 0 && down >= 9_000_000) shownAt = second
            smoothed = smoothed * 4 / 5 + (if (second > 0) 10_000_000 else 0) / 5
            if (smoothedAt == 0 && smoothed >= 9_000_000) smoothedAt = second
            bytes += 10_000_000
        }
        println("OPT-22 : 90 % affichés après $shownAt s, $smoothedAt s avec la moyenne de libtorrent")
        assertTrue("$shownAt", shownAt in 1..3)
        assertTrue("$smoothedAt", smoothedAt >= 10)
        for (second in 31..33) rate.of("t", second * 1_000L, bytes, 0)
        assertEquals(0L to 0L, rate.of("t", 34_000, bytes, 0))
    }

    /** Refreshes are never exactly a second apart: the speed shown does not jump for that. */
    @Test fun unevenRefreshesDoNotShakeTheSpeed() {
        val rate = RecentRate()
        val random = java.util.Random(3)
        var now = 0L
        repeat(60) {
            now += 850 + random.nextInt(500)
            val (down, up) = rate.of("t", now, now * 5_000, now * 100)
            if (it >= 1) {
                assertTrue("$down", down in 4_990_000..5_010_000)
                assertTrue("$up", up in 99_000..101_000)
            }
        }
    }

    /** A torrent added again counts from 0: never a negative speed, nor the bytes of before. */
    @Test fun countersThatStartAgainAreNotASpeed() {
        val rate = RecentRate()
        for (s in 0..5) rate.of("t", s * 1_000L, s * 1_000_000L, 0)
        assertEquals(0L to 0L, rate.of("t", 6_000, 10, 0))
        assertEquals(1_000L to 0L, rate.of("t", 7_000, 1_010, 0))
        rate.keepOnly(emptySet())
        assertEquals(0L to 0L, rate.of("t", 8_000, 9_000_000, 0))
    }
}
