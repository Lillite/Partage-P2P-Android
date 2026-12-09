package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchExprTest {
    private fun m(q: String, title: String) = SearchExpr.parse(q).matches(normalize(title))

    @Test fun wordsSideBySideAreAllRequired() {
        assertTrue(m("star wars", "Star.Wars.1977.mkv"))
        assertFalse(m("star wars", "Star Trek.mkv"))
        assertFalse(SearchExpr.isAdvanced("star wars"))
    }

    @Test fun orNotQuotesAndParentheses() {
        assertTrue(m("linux OR bsd", "FreeBSD 14.iso"))
        assertTrue(m("linux OR bsd", "Debian Linux.iso"))
        assertFalse(m("linux OR bsd", "Windows.iso"))
        assertTrue(m("debian NOT netinst", "debian-13-dvd.iso"))
        assertFalse(m("debian NOT netinst", "debian-13-netinst.iso"))
        assertTrue(m("\"le seigneur des anneaux\"", "Le Seigneur des Anneaux - 2001.avi"))
        assertFalse(m("\"le seigneur des anneaux\"", "Le Seigneur du temps - les anneaux.avi"))
        assertTrue(m("(mkv OR avi) AND matrix", "The Matrix 1999.avi"))
        assertFalse(m("(mkv OR avi) AND matrix", "The Matrix 1999.mp4"))
        // precedence: NOT before AND before OR
        assertTrue(m("a b OR c", "zz c zz"))
        assertFalse(m("a b OR c", "a zz"))
        assertTrue(SearchExpr.isAdvanced("a OR b"))
        assertFalse(SearchExpr.isAdvanced("a or b"))
    }

    @Test fun termsForRelevanceAndKad() {
        val q = SearchQuery("matrix NOT reloaded")
        assertEquals(listOf("matrix"), q.terms)
        assertEquals("matrix", q.plainText)
        assertEquals(listOf("matrix", "1999"), SearchExpr.requiredTerms(SearchExpr.parse("matrix 1999 NOT x")))
        assertEquals(emptyList<String>(), SearchExpr.requiredTerms(SearchExpr.parse("a OR b")))
    }

    @Test fun fakeHeuristics() {
        fun hit(name: String, size: Long, aich: String? = null, rating: Int = 0) =
            SearchHit(name, size, "ed2k://x", NetworkId.ED2K, "t", ContentId.Ed2kHash("0".repeat(32)), meta = FileMeta(aich = aich, rating = rating))
        assertTrue(HitMark.SUSPECT in FakeCheck.inspect(listOf(hit("Film.2024.1080p.avi.exe", 800_000))).marks)
        assertTrue(HitMark.SUSPECT in FakeCheck.inspect(listOf(hit("Film 2024 1080p x264.exe", 800_000))).marks)
        assertTrue(HitMark.SUSPECT in FakeCheck.inspect(listOf(hit("Film.mkv", 300_000))).marks)
        assertTrue(HitMark.SUSPECT in FakeCheck.inspect(listOf(hit("Film.mkv", 700_000_000, "AAAA"), hit("Film.mkv", 700_000_000, "BBBB"))).marks)
        assertTrue(HitMark.SUSPECT in FakeCheck.inspect(listOf(hit("Film.mkv", 700_000_000, rating = 1))).marks)
        assertTrue(HitMark.SUSPECT in FakeCheck.inspect(listOf(hit("Film.mkv", 700_000_000), hit("Film.exe", 700_000_000))).marks)
        assertEquals(HitCheck(), FakeCheck.inspect(listOf(hit("Film.2024.1080p.mkv", 2_000_000_000, "AAAA", 5), hit("Film 2024.mkv", 2_000_000_000, "AAAA"))))
        assertEquals(HitCheck(), FakeCheck.inspect(listOf(hit("setup.exe", 30_000_000))))
    }

    @Test fun filtersUseOperatorsMetadataAndSources() {
        val q = SearchQuery("matrix NOT reloaded", minSources = 3, codec = "h264", minDuration = 3600)
        fun hit(name: String, sources: Int = 10, meta: FileMeta? = null, net: NetworkId = NetworkId.ED2K) =
            SearchHit(name, 1_000_000_000, "x", net, "t", sources = sources, meta = meta)
        assertTrue(UnifiedSearch.matchesFilters(hit("The Matrix.mkv"), q))
        assertFalse(UnifiedSearch.matchesFilters(hit("The Matrix Reloaded.mkv"), q))
        assertFalse(UnifiedSearch.matchesFilters(hit("The Matrix.mkv", sources = 2), q))
        assertTrue("0 source = inconnu", UnifiedSearch.matchesFilters(hit("The Matrix.mkv", sources = 0, net = NetworkId.BITTORRENT), q))
        assertFalse(UnifiedSearch.matchesFilters(hit("The Matrix.mkv", meta = FileMeta(codec = "xvid")), q))
        assertFalse(UnifiedSearch.matchesFilters(hit("The Matrix.mkv", meta = FileMeta(codec = "h264", duration = 600)), q))
        assertTrue(UnifiedSearch.matchesFilters(hit("The Matrix.mkv", meta = FileMeta(codec = "H264", duration = 8000)), q))
    }
}
