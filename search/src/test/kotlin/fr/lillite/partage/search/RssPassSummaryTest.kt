package fr.lillite.partage.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cahier DG-22 : une ligne de journal par passage sur les flux, des nombres seulement. */
class RssPassSummaryTest {
    @Test fun nothingDueWritesNothing() = assertNull(RssAutomation.passSummary(0, 0, 0, 0))

    @Test fun countsReadItemsMatchesAndFailures() {
        assertEquals("Flux : 3 flux lu(s), 120 élément(s), 2 retenu(s) par les règles, 1 illisible(s)", RssAutomation.passSummary(3, 120, 1, 2))
        assertEquals("Flux : 1 flux lu(s), 50 élément(s)", RssAutomation.passSummary(1, 50, 0, 0))
    }

    @Test fun aPassWhereEveryFeedFailedIsStillWritten() {
        assertTrue(RssAutomation.passSummary(0, 0, 2, 0)!!.endsWith("2 illisible(s)"))
    }
}
