package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsTest {
    @Test fun countsBytesPeaksAndKeepsTotals() {
        val dir = kotlin.io.path.createTempDirectory("stats").toFile()
        var t = 1_000_000L
        val s = Ed2kStats(java.io.File(dir, "stats.txt")) { t }
        repeat(61) { s.sample(1000, 500, 3, 10, 2); t += 1000 }
        s.fileFinished()
        val snap = s.snapshot()
        assertEquals(60_000L, snap.session.downloaded)
        assertEquals(30_000L, snap.session.uploaded)
        assertEquals(1000L, snap.session.peakDown)
        assertTrue(snap.hour.size >= 5)
        s.save()
        val again = Ed2kStats(java.io.File(dir, "stats.txt")) { t }
        val total = again.snapshot().total
        assertEquals(60_000L, total.downloaded)
        assertEquals(2L, total.sessions)
        assertEquals(1L, total.finished)
        dir.deleteTree()
    }
}
