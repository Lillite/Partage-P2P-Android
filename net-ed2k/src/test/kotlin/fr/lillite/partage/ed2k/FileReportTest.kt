package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileReportTest {
    private fun src(ip: String, soft: String?, cc: String?, parts: Int?, rate: Long = 0, rank: Int = 0) = SourceInfo(
        address = ip, port = 4662, client = "pseudo-$ip", software = soft, userHash = null,
        origins = listOf(SourceOrigin.KAD), connected = soft != null, downRate = rate, downloaded = 0,
        parts = parts, totalParts = 4, queueRank = rank, queueFull = false, noNeededParts = false,
        obfuscation = false, lowId = false, a4af = false, country = cc, failures = 0, lastSeen = 0,
    )

    @Test fun reportHasProgressAndSourcesButNoAddresses() {
        val d = Ed2kDownload(
            id = "ab", name = "film.mkv", size = 4L * 9_728_000, done = 2L * 9_728_000, downRate = 50_000,
            status = DownloadStatus.ACTIVE, finished = false, error = null, category = 0,
            priority = Ed2kPriority.NORMAL, autoPriority = false, effectivePriority = Ed2kPriority.NORMAL,
            sequential = false, firstLast = true, a4af = false, sources = 3, activeSources = 1, queuedSources = 1,
            bestRank = 12, parts = listOf(2, 2, 1, 0).map { it.toByte() }, availability = listOf(1, 1, 1, 0),
            added = 0, finishedAt = 0, etaSeconds = 3_700, previewable = true, path = null,
        )
        val r = FileReport.build(d, null, listOf(
            src("1.2.3.4", "eMule v0.70b", "FR", 4, rate = 50_000),
            src("5.6.7.8", "aMule 2.3.3", "DE", 2, rank = 12),
            src("9.9.9.9", null, null, null),
        ), now = 0)
        assertTrue(r, r.contains("50,0 %") || r.contains("50.0 %"))
        assertTrue(r, r.contains("Parties : 2/4 complètes"))
        assertTrue(r, r.contains("Parties introuvables pour l'instant : 4"))
        assertTrue(r, r.contains("Barre : ##+."))
        assertTrue(r, r.contains("3 connues, 2 connectées, 1 actives, 1 en file (meilleur rang 12)"))
        assertTrue(r, r.contains("Sources complètes : 1"))
        assertTrue(r, r.contains("eMule 1") && r.contains("aMule 1"))
        assertTrue(r, r.contains("Pays : ") && r.contains("FR 1"))
        assertFalse("pas d'adresse dans le rapport", r.contains("1.2.3.4") || r.contains("pseudo"))
        assertEquals("1-3, 7, 9-10", FileReport.ranges(listOf(0, 1, 2, 6, 8, 9)))
    }
}
