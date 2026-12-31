package fr.lillite.partage.core

import fr.lillite.partage.core.search.NameFilter
import fr.lillite.partage.core.search.ReleaseCriteria
import fr.lillite.partage.core.search.Wishlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cahier OE, part F: the exact search (OE-53 to OE-61, OE-65, OE-66). */
class ExactSearchTest {
    private fun q(text: String, mode: ExactMode = ExactMode.PHRASE, case: Boolean = false, accents: Boolean = false) =
        SearchQuery(text, exact = ExactSearch(mode, case, accents))

    @Test
    fun notExactKeepsEverything() {
        assertTrue(ExactMatch.keeps("Something else", SearchQuery("star wars")))
        assertEquals(0, ExactMatch.hidden(listOf("a", "b"), SearchQuery("star wars")))
    }

    @Test
    fun phraseWantsTheWordsInARowAndInOrder() {
        val q = q("star wars")
        assertTrue(ExactMatch.keeps("Star.Wars.1977.1080p", q))
        assertFalse(ExactMatch.keeps("Wars.of.the.Star.1080p", q))
        assertFalse(ExactMatch.keeps("Star.Trek.Wars.Special", q))
    }

    @Test
    fun allWordsInAnyOrder() {
        val q = q("star wars", ExactMode.ALL_WORDS)
        assertTrue(ExactMatch.keeps("Wars.of.the.Star.1080p", q))
        assertFalse(ExactMatch.keeps("Star.Trek.1080p", q))
    }

    @Test
    fun wholeWordsOnly() {
        assertFalse(ExactMatch.keeps("Stars.of.Tomorrow", q("star")))
        assertTrue(ExactMatch.keeps("Star.of.Tomorrow", q("star")))
        assertFalse(ExactMatch.keeps("Blade.Runner.2049.mkv", q("blade runner 2")))
        assertTrue(ExactMatch.keeps("Blade.Runner.2.mkv", q("blade runner 2")))
    }

    @Test
    fun releaseSeparatorsCaseAndAccentsLeftAside() {
        val q = q("le seigneur des anneaux")
        assertTrue(ExactMatch.keeps("Le.Seigneur.des.Anneaux.2001.FRENCH.mkv", q))
        assertTrue(ExactMatch.keeps("[Group] LE_SEIGNEUR_DES_ANNEAUX - 01", q))
        assertTrue(ExactMatch.keeps("Amelie.2001.mkv", q("Amélie")))
        assertTrue(ExactMatch.keeps("Amélie (2001)", q("amelie")))
    }

    @Test
    fun accentsAndCaseCanBeRespected() {
        assertFalse(ExactMatch.keeps("Amelie.2001.mkv", q("Amélie", accents = true)))
        assertTrue(ExactMatch.keeps("Amélie.2001.mkv", q("Amélie", accents = true)))
        assertFalse(ExactMatch.keeps("it.follows.2014", q("IT", case = true)))
        assertTrue(ExactMatch.keeps("IT.2017.1080p", q("IT", case = true)))
    }

    @Test
    fun apostrophesDroppedOrMadePointsBothMatch() {
        val q = q("Grey's Anatomy")
        assertTrue(ExactMatch.keeps("Greys.Anatomy.S01E01", q))
        assertTrue(ExactMatch.keeps("Grey.s.Anatomy.S01E01", q))
        assertTrue(ExactMatch.keeps("L.Attaque.des.Titans.01", q("L'Attaque des Titans")))
        assertTrue(ExactMatch.keeps("LAttaque.des.Titans.01", q("L'Attaque des Titans")))
    }

    @Test
    fun operatorsKeepTheirMeaningWithWholeWords() {
        val q = q("matrix NOT reloaded")
        assertTrue(ExactMatch.keeps("The.Matrix.1999", q))
        assertFalse(ExactMatch.keeps("The.Matrix.Reloaded.2003", q))
        assertFalse(ExactMatch.keeps("Matrixed.1999", q))
        val or = q("(matrix OR inception) 1080p")
        assertTrue(ExactMatch.keeps("Inception.2010.1080p", or))
        assertFalse(ExactMatch.keeps("Inception.2010.720p", or))
    }

    @Test
    fun aQuotedPhraseStaysAPhraseWithEveryWord() {
        val q = q("\"star wars\" 1977", ExactMode.ALL_WORDS)
        assertTrue(ExactMatch.keeps("1977.Star.Wars", q))
        assertFalse(ExactMatch.keeps("Wars.Star.1977", q))
    }

    @Test
    fun aWorkIsKeptUnderAnyOfItsTitles() {
        val q = SearchQuery("L'Attaque des Titans", variants = listOf("Shingeki no Kyojin"), exact = ExactSearch())
        assertTrue(ExactMatch.keeps("[Sub] Shingeki no Kyojin - 01 [1080p]", q))
        assertTrue(ExactMatch.keeps("L.Attaque.des.Titans.S01.FRENCH", q))
        assertFalse(ExactMatch.keeps("Attack on Titan - 01", q))
    }

    @Test
    fun seasonAndEpisodeAreCheckedApart() {
        val q = SearchQuery("Dark S01E02", season = 1, episode = 2, variants = listOf("Dark Netflix S01E02"), exact = ExactSearch())
        assertEquals(listOf("Dark", "Dark Netflix"), ExactMatch.titles(q))
        assertTrue(ExactMatch.keeps("Dark.2017.S01E02.1080p.WEB", q))
        assertFalse(ExactMatch.keeps("Dark.2017.S01E03.1080p.WEB", q))
        assertFalse(ExactMatch.keeps("Dark.Matter.S01E02", SearchQuery("Darkness S01E02", season = 1, episode = 2, exact = ExactSearch())))
    }

    @Test
    fun sameTitleLeavesOutLongerTitlesAndOtherYears() {
        val q = SearchQuery("The Matrix", ids = WorkIds(year = 1999), exact = ExactSearch(ExactMode.SAME_TITLE))
        assertTrue(ExactMatch.keeps("The.Matrix.1999.1080p.BluRay.x264-GRP", q))
        assertTrue(ExactMatch.keeps("Matrix.1999.MULTi.1080p", q))
        assertFalse(ExactMatch.keeps("The.Matrix.Reloaded.2003.1080p.BluRay", q))
        assertFalse(ExactMatch.keeps("The.Matrix.2021.1080p", q))
        // the same phrase test as before for a name that cannot be read
        assertTrue(ExactMatch.sameTitle("the matrix", "The Matrix", null))
    }

    @Test
    fun aWishWrittenExactlyKeepsOnlyExactNames() {
        val hits = listOf("Dune.Part.Two.2024.1080p", "Dune.2021.1080p").map { t ->
            val link = SearchHit(t, 1, "magnet:?xt=urn:btih:" + "%040x".format(t.hashCode()), NetworkId.BITTORRENT, "x", sources = 5)
            MergedHit(key = t, title = t, size = 1, links = listOf(link), networks = setOf(NetworkId.BITTORRENT), origins = setOf("x"), sources = 5, completeSources = 5, score = 1.0)
        }
        val loose = Wishlist.pick("dune 2021", Wishlist.Criteria(), hits) { true }
        assertNotNull(loose)
        val exact = Wishlist.pick("dune part", Wishlist.Criteria(exact = ExactSearch()), hits) { true }
        assertEquals("Dune.Part.Two.2024.1080p", exact?.hit?.title)
        assertNull(Wishlist.pick("part dune", Wishlist.Criteria(exact = ExactSearch()), hits) { true })
    }

    @Test
    fun nameFilterWordsOrRegularExpression() {
        assertTrue(NameFilter("1080p x265").keeps("Film.2020.1080p.HEVC.x265"))
        assertFalse(NameFilter("1080p x265").keeps("Film.2020.720p.x265"))
        val re = NameFilter("S0[1-3]E\\d+", regex = true)
        assertTrue(re.active)
        assertTrue(re.keeps("Show.s02e05.mkv"))
        assertFalse(re.keeps("Show.S04E05.mkv"))
    }

    @Test
    fun aBrokenOrTrappedExpressionNeverEmptiesTheList() {
        val bad = NameFilter("(unclosed", regex = true)
        assertNotNull(bad.error)
        assertFalse(bad.active)
        assertTrue(bad.keeps("anything"))
        // catastrophic backtracking: stopped after the budget, the name is kept
        val trap = NameFilter("(.*a){20}b", regex = true)
        val started = System.nanoTime()
        assertTrue(trap.keeps("a".repeat(40)))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
        // the next names are not tried again: thousands of names never cost the budget each
        assertTrue(trap.tooSlow)
        val next = System.nanoTime()
        repeat(5_000) { assertTrue(trap.keeps("a".repeat(40))) }
        assertTrue((System.nanoTime() - next) / 1_000_000 < 500)
    }

    @Test
    fun symbolsAloneAskForNothing() {
        assertTrue(ExactMatch.holds("Tom.and.Jerry.1940", "&"))
        assertTrue(ExactMatch.keeps("Tom.and.Jerry.1940", q("-")))
        assertFalse(NameFilter("-").active)
        assertTrue(ExactMatch.keeps("Tom.and.Jerry.1940", q("Tom & Jerry NOT trailer")))
        assertFalse(ExactMatch.keeps("Tom.and.Jerry.trailer", q("Tom & Jerry NOT trailer")))
    }

    @Test
    fun ligaturesCountAsTheirLetters() {
        assertTrue(ExactMatch.holds("Coeur.Battant.2021.FRENCH", "Cœur battant"))
        assertTrue(ExactMatch.holds("Strasse.2020", "Straße"))
        assertFalse(ExactMatch.holds("Coeur.Battant.2021", "Cœur battant", ExactSearch(accents = true)))
    }
}

/** OE-61: an exact search is kept by the history, the saved searches and the wishes, in one word. */
class ExactSearchCodeTest {
    @Test
    fun codeRoundTrips() {
        for (e in listOf(ExactSearch(), ExactSearch(ExactMode.ALL_WORDS, caseSensitive = true), ExactSearch(ExactMode.SAME_TITLE, accents = true))) {
            assertEquals(e, ExactSearch.of(e.code))
        }
        assertNull(ExactSearch.of(""))
        assertNull(ExactSearch.of("nothing"))
    }

    @Test
    fun theHistoryKeepsTheExactSearch() {
        val f = java.io.File.createTempFile("hist", ".txt").also { it.delete() }
        val h = SearchHistory(f)
        h.add(PastSearch("dune part two", exact = ExactSearch(ExactMode.ALL_WORDS).code))
        h.add(PastSearch("matrix"))
        val again = SearchHistory(f).suggest("", SearchKind.FILES)
        assertEquals("ALL_WORDS", again.first { it.text == "dune part two" }.exact)
        assertEquals("", again.first { it.text == "matrix" }.exact)
    }
}

/** OE-51: the files filtered by the languages chosen for the titles. */
class FileLanguagesTest {
    @Test
    fun filesInTheChosenLanguagesMultiAndUnsaidStay() {
        val french = setOf("fr")
        assertTrue(ReleaseCriteria.anyLanguage("Film.2020.FRENCH.1080p", french))
        assertTrue(ReleaseCriteria.anyLanguage("Film.2020.MULTi.1080p", french))
        assertTrue(ReleaseCriteria.anyLanguage("Film.2020.1080p", french))
        assertFalse(ReleaseCriteria.anyLanguage("Film.2020.GERMAN.1080p", french))
        assertTrue(ReleaseCriteria.anyLanguage("Film.2020.GERMAN.1080p", emptySet()))
    }
}
