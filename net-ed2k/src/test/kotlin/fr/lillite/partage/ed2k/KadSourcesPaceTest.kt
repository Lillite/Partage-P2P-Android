package fr.lillite.partage.ed2k

import org.dkf.jed2k.KadFileSearchPace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-86: Kad source searches for files that already have connections, at eMule's pace (PartFile.cpp). */
class KadSourcesPaceTest {
    @Test fun rs86AFileWithSourcesBelowItsLimitIsDue() {
        assertTrue(KadFileSearchPace.due(true, 10, 10, 3, 400))
        assertFalse("limite de sources atteinte", KadFileSearchPace.due(true, 10, 10, 400, 400))
        assertFalse("pas encore l'heure", KadFileSearchPace.due(true, 9, 10, 3, 400))
        assertFalse("Kad pas prêt", KadFileSearchPace.due(false, 10, 10, 3, 400))
    }

    @Test fun rs86OneHourThenTwoUpToSevenBetweenSearches() {
        val h = 3_600_000L
        assertEquals(h, KadFileSearchPace.nextDelay(0))
        assertEquals(h, KadFileSearchPace.nextDelay(1))
        assertEquals(2 * h, KadFileSearchPace.nextDelay(2))
        assertEquals(7 * h, KadFileSearchPace.nextDelay(7))
        assertEquals("jamais plus de 7 h", 7 * h, KadFileSearchPace.nextDelay(30))
    }

    @Test fun rs86OneASecondFiveAtATime() {
        val p = KadFileSearchPace()
        assertTrue(p.tryStart(0))
        assertFalse("une par seconde au plus", p.tryStart(500))
        assertTrue(p.tryStart(1_000))
        assertTrue(p.tryStart(2_000))
        assertTrue(p.tryStart(3_000))
        assertTrue(p.tryStart(4_000))
        assertFalse("cinq recherches de fichiers à la fois au plus", p.tryStart(5_000))
        assertTrue("la première a fini (45 s)", p.tryStart(45_000))
    }

    @Test fun rs86EmulesUdpLimitThreeQuartersAtMostFifty() {
        assertEquals(50, KadFileSearchPace.udpLimit(400))
        assertEquals("sans limite : 50 quand même", 50, KadFileSearchPace.udpLimit(Int.MAX_VALUE))
        assertEquals(30, KadFileSearchPace.udpLimit(40))
        assertEquals(1, KadFileSearchPace.udpLimit(1))
    }

    @Test fun rs86SearchesOfFilesWithoutConnectionCountTowardsTheFive() {
        val p = KadFileSearchPace()
        repeat(5) { p.note(0) }
        assertFalse("cinq recherches déjà en vie", p.tryStart(2_000))
        assertTrue("finies après 45 s", p.tryStart(45_000))
    }
}
