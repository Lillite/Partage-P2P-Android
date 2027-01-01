package fr.lillite.partage.core.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** RS-99: the time an import has left. */
class ImportClockTest {
    @Test fun rs99TheTimeLeftFollowsThePaceSoFar() {
        var t = 0L
        val clock = ImportClock(1_000_000) { t }
        t = 5_000
        assertNull("trop tôt", clock.left(100_000))
        t = 40_000
        // 40 % read in 40 s: 60 s left
        assertEquals(60_000L, clock.left(400_000))
        assertEquals(10_000L, clock.left(800_000))
    }

    @Test fun rs99APauseDoesNotCountAndNothingIsToldWithoutASize() {
        var t = 0L
        val clock = ImportClock(1_000_000) { t }
        t = 20_000
        clock.pause()
        t = 3_620_000
        // during a pause, the time stops where it paused
        assertEquals(30_000L, clock.left(400_000))
        clock.resume()
        t = 3_640_000
        // 40 s of import for half the file (the hour of pause left out): 40 s more
        assertEquals(40_000L, clock.left(500_000))
        assertNull(ImportClock(-1) { t }.left(10))
        assertNull("moins de 1 % lu", ImportClock(1_000_000_000) { t }.left(10))
    }

    @Test fun rs99PauseTwiceOrResumeAloneChangesNothingAndAFileReadWholeTellsNothing() {
        var t = 0L
        val clock = ImportClock(1_000_000) { t }
        clock.resume()
        t = 10_000
        clock.pause()
        t = 20_000
        clock.pause()
        t = 30_000
        clock.resume()
        t = 50_000
        // 30 s of import (20 s paused left out) for 30 % read: 70 s more
        assertEquals(70_000L, clock.left(300_000))
        // all the file read while its bases are still being read: no time left made up
        assertNull(clock.left(1_000_000))
    }
}
