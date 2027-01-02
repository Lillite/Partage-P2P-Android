package fr.lillite.partage.core.index

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchExpr
import fr.lillite.partage.core.SearchQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-65 to RS-68 and RS-70, without storage. */
class IndexTextTest {
    private fun t(name: String, seen: Long = 0, seeds: Int? = null, paths: List<String> = emptyList()) =
        IndexedTorrent("%040x".format(name.hashCode()), name, 1, 1, paths, seen, null, seeds, 0)

    @Test fun rs66EpisodeNumbersAndWordsHaveTheirEquivalents() {
        assertEquals(listOf("1x02"), IndexText.equivalents("s01e02"))
        assertTrue("s01e02" in IndexText.equivalents("1x02"))
        assertTrue("french" in IndexText.equivalents("vf") && "truefrench" in IndexText.equivalents("vf"))
        assertTrue("season" in IndexText.equivalents("saison"))
        assertTrue("ii" in IndexText.equivalents("2"))
        assertFalse("vf" in IndexText.equivalents("vf"))
        assertEquals(emptyList<String>(), IndexText.equivalents("sintel"))
    }

    @Test fun rs64TheExpressionBecomesAnFts5Query() {
        // The typed word as a prefix, its equivalents as whole words (« hd » never finds « hdcam »).
        assertEquals("""("sintel"*) AND ("2160p"* OR "4k" OR "uhd")""", IndexText.ftsQuery(SearchExpr.parse("Sintel 2160p")))
        // RS-173: asked after the rest, the words in the other alphabet, whole; the others as before
        assertEquals("""("брат") AND ("1997"*)""", IndexText.ftsQuery(SearchExpr.parse("brat 1997"), other = true))
        assertEquals(""""bratya"""", IndexText.ftsQuery(SearchExpr.parse("Братья"), other = true))
        // Punctuation alone is not a word: « tom & jerry » is « tom jerry ».
        assertEquals("""("tom"*) AND ("jerry"*)""", IndexText.ftsQuery(SearchExpr.parse("tom & jerry")))
        assertEquals("\"linux\"*", IndexText.ftsQuery(SearchExpr.parse("linux NOT -")))
        // One letter is a whole word, never a prefix (it would read most of the index).
        assertEquals("""("a") AND ("team"*)""", IndexText.ftsQuery(SearchExpr.parse("a team"), withEquivalents = false))
        assertEquals("""("big"*) OR ("bunny"*)""", IndexText.ftsQuery(SearchExpr.parse("big OR bunny"), withEquivalents = false))
        // A quoted phrase keeps its words in order; an excluded word gets no equivalents.
        assertEquals("\"big buck bunny\"*", IndexText.ftsQuery(SearchExpr.parse("\"Big Buck Bunny\"")))
        assertEquals("""("linux"*) NOT ("vf"*)""", IndexText.ftsQuery(SearchExpr.parse("linux NOT vf")))
        // Only an exclusion, or nothing: not for FTS5 (the store reads the newest and filters).
        assertNull(IndexText.ftsQuery(SearchExpr.parse("NOT linux")))
        assertNull(IndexText.ftsQuery(SearchExpr.parse("   ")))
        // Accents, case and punctuation never reach FTS5's syntax.
        assertEquals("\"amelie\"*", IndexText.ftsQuery(SearchExpr.parse("Amélie!")))
    }

    @Test fun rs65SpellingMistakesAreCorrectedByTheKnownWords() {
        assertEquals(1, IndexSpelling.distance("sintek", "sintel"))
        assertEquals(1, IndexSpelling.distance("sintle", "sintel")) // two letters swapped: one mistake
        assertEquals(2, IndexSpelling.distance("snitle", "sintel"))
        assertEquals(3, IndexSpelling.distance("abc", "abcdefgh", max = 2))
        assertEquals(0, IndexSpelling.allowedMistakes("ubu"))
        assertEquals(0, IndexSpelling.allowedMistakes("1080"))
        assertEquals(0, IndexSpelling.allowedMistakes("s01e02"))
        assertEquals(1, IndexSpelling.allowedMistakes("sintel"))
        assertEquals(2, IndexSpelling.allowedMistakes("elephants"))
        val vocab = sequenceOf("sintel" to 50L, "santel" to 2L, "sinter" to 9L, "linux" to 900L)
        assertEquals(listOf("sintel", "sinter"), IndexSpelling.corrections("sintek", vocab)) // santel: 2 mistakes, too far
        assertEquals(emptyList<String>(), IndexSpelling.corrections("abc", vocab)) // too short to guess
    }

    @Test fun rs67WholeWordsFirstThenSourcesAndFreshness() {
        val now = 100L * 86_400_000
        val inFiles = t("Collection", seen = now, paths = listOf("Linux/notes.txt"))
        val glued = t("Linuxmint 22", seen = now)
        val oldDead = t("Debian Linux 12", seen = 0)
        val oldAlive = t("Ubuntu Linux 24", seen = 0, seeds = 500)
        val fresh = t("Fedora Linux 41", seen = now)
        val order = IndexRanking.rank(listOf(inFiles, glued, oldDead, oldAlive, fresh).map { it to 0.0 }, listOf("linux"), now)
        assertEquals(listOf(oldAlive, fresh, oldDead, glued, inFiles), order)
        // Text relevance first within a tier: a better bm25 (lower) wins over a few sources.
        val a = t("Sintel Sintel Sintel", seen = now)
        val b = t("Sintel", seen = now, seeds = 2)
        assertEquals(listOf(a, b), IndexRanking.rank(listOf(a to -9.0, b to -1.0), listOf("sintel"), now))
        // The exact title first, other things equal.
        val exact = t("Big Buck Bunny", seen = now)
        val longer = t("Big Buck Bunny Remastered", seen = now)
        assertEquals(listOf(exact, longer), IndexRanking.rank(listOf(longer to 0.0, exact to 0.0), listOf("big", "buck", "bunny"), now))
    }

    @Test fun rs68FiltersOfTheSearchApplyToTheIndex() {
        val q = IndexQuery.of(SearchQuery("x", category = Category.VIDEO, minSize = 10, maxSize = 100, minSources = 3, minComplete = 2, extension = ".MKV"))
        assertTrue("MOVIE" in q.kinds && "TV_SHOW" in q.kinds && "MUSIC" !in q.kinds)
        val ok = t("Film", seeds = 3, paths = listOf("Film/film.mkv")).copy(size = 50, kind = "MOVIE")
        assertTrue(q.accepts(ok))
        assertFalse(q.accepts(ok.copy(size = 5)))
        assertFalse(q.accepts(ok.copy(size = 500)))
        assertFalse(q.accepts(ok.copy(seeds = 1, peers = 5)))
        assertFalse(q.accepts(ok.copy(kind = "MUSIC")))
        assertFalse(q.accepts(ok.copy(paths = listOf("Film/film.avi"))))
        assertTrue(IndexQuery.of(SearchQuery("x")).accepts(t("Rien")))
    }

    @Test fun rs70CapacityFollowsTheFreeSpace() {
        assertEquals(200_000, IndexRanking.capacity(0))
        assertEquals(200_000, IndexRanking.capacity(1_000_000_000)) // 1 Go free: 66 666, under the old limit
        assertEquals(3_333_333, IndexRanking.capacity(50_000_000_000)) // 50 Go free: several millions
        assertEquals(5_000_000, IndexRanking.capacity(Long.MAX_VALUE))
    }

    @Test fun rs109TheChosenSizeGoesBeyondFiveMillionsWithinTheFreeSpace() {
        val gb = 1L shl 30
        // 100 GB free, 6 GB kept for imports: room for about 62 millions more at 1 500 bytes each
        assertEquals(20_000_000, IndexRanking.chosenCapacity(20_000_000, 1_000_000, 100 * gb, 6 * gb))
        // 10 GB free, 6 GB kept: the space holds it to what is there plus 2,8 millions
        assertEquals(1_000_000 + (4 * gb / 1_500).toInt(), IndexRanking.chosenCapacity(20_000_000, 1_000_000, 10 * gb, 6 * gb))
        // below the margin: what is there stays, nothing more
        assertEquals(1_000_000, IndexRanking.chosenCapacity(20_000_000, 1_000_000, 5 * gb, 6 * gb))
        assertEquals("jamais sous le plancher", 200_000, IndexRanking.chosenCapacity(20_000_000, 0, 0, 6 * gb))
        assertEquals(Int.MAX_VALUE, IndexRanking.chosenCapacity(Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE, 0))
    }
}
