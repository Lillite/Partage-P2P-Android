package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cahier OE, part F: the language of each title of a work (OE-46 to OE-50, OE-63, OE-64). */
class TitleLanguagesTest {
    @Test
    fun codesOfEveryDatabaseBecomeOneKey() {
        assertEquals("romaji", TitleLanguages.key("x-jat"))
        assertEquals("romaji", TitleLanguages.key("ja-Latn"))
        assertEquals("zh-hant", TitleLanguages.key("zh-TW"))
        assertEquals("zh-hans", TitleLanguages.key("zh-Hans"))
        assertEquals("pt", TitleLanguages.key("pt-BR"))
        assertEquals("ja", TitleLanguages.key("jpn"))
        assertEquals("fr", TitleLanguages.key("fre"))
        assertEquals("", TitleLanguages.key(null))
        assertEquals("x-zht", TitleLanguages.key("x-zht"))
    }

    @Test
    fun countriesBecomeTheirLanguage() {
        assertEquals("en", TitleLanguages.of(LangTitle("Attack on Titan", "us", region = true)))
        assertEquals("ja", TitleLanguages.of(LangTitle("進撃の巨人", "jp", region = true)))
        assertEquals("fr", TitleLanguages.of(LangTitle("L'Attaque des Titans", "be", region = true)))
        assertEquals("zh-hant", TitleLanguages.of(LangTitle("進擊的巨人", "tw", region = true)))
        // a country with no language here stays a country, named as such
        assertEquals("region:aq", TitleLanguages.of(LangTitle("x", "aq", region = true)))
        assertTrue(TitleLanguages.label("region:aq", "fr")!!.isNotBlank())
    }

    @Test
    fun namesInTheAppLanguage() {
        assertEquals("japonais", TitleLanguages.label("ja", "fr"))
        assertEquals("Japanese", TitleLanguages.label("ja", "en"))
        assertNull(TitleLanguages.label("romaji", "fr"))
        assertNull(TitleLanguages.label("", "fr"))
        assertTrue(TitleLanguages.matches("zh-hant", listOf("zh")))
    }

    private val titles = listOf(
        LangTitle("Shingeki no Kyojin", "x-jat"),
        LangTitle("進撃の巨人", "ja"),
        LangTitle("Attack on Titan", "us", region = true),
        LangTitle("L'Attaque des Titans", "fr"),
    )

    @Test
    fun eachTitleShowsItsLanguageAndDerivedFormsInheritIt() {
        val c = TitleVariants.withLanguages("L'Attaque des Titans", "進撃の巨人", titles, "fr", 30)
        assertEquals("fr", c.first { it.text == "L'Attaque des Titans" }.lang)
        assertEquals("ja", c.first { it.text == "進撃の巨人" }.lang)
        assertEquals("en", c.first { it.text == "Attack on Titan" }.lang)
        assertEquals("romaji", c.first { it.text == "Shingeki no Kyojin" }.lang)
        val derived = c.first { it.from == "L'Attaque des Titans" }
        assertEquals("fr", derived.lang)
        // the same titles, in the same order, as before (OE-14 untouched)
        assertEquals(TitleVariants.of("L'Attaque des Titans", "進撃の巨人", titles, "fr", 30), c.map { it.text })
    }

    @Test
    fun theOriginalLanguageNamesTheOriginalTitle() {
        val c = TitleVariants.withLanguages("Parasite", "기생충", emptyList(), "fr", 10, originalLanguage = "ko")
        assertEquals("ko", c.first { it.text == "기생충" }.lang)
        assertEquals("", c.first().lang)
        val w = Work("Parasite", WorkKind.MOVIE, originalTitle = "기생충", originalLanguage = "ko")
        assertEquals("ko", w.knownTitles().first().lang)
    }

    @Test
    fun preferredLanguagesComeFirstTheChosenOneStaysOnTop() {
        val c = TitleVariants.withLanguages("L'Attaque des Titans", "進撃の巨人", titles, "fr", 4, prefer = listOf("romaji", "en"))
        assertEquals(listOf("L'Attaque des Titans", "Shingeki no Kyojin", "Attack on Titan", "進撃の巨人"), c.map { it.text })
    }

    @Test
    fun theCapsStayTheSameWhateverTheLanguages() {
        val many = (1..40).map { LangTitle("Titre numero $it", "ja") }
        assertEquals(12, TitleVariants.withLanguages("Titre", null, many, "fr", 12, prefer = listOf("ja")).size)
        assertEquals(12, TitleVariants.withLanguages("Titre", null, many, "fr", 12).size)
    }

    @Test
    fun originalLanguageIsMergedFromEitherDatabase() {
        val a = Work("Parasite", WorkKind.MOVIE, year = 2019, ids = WorkIds(tmdb = 1), sources = setOf("A"))
        val b = Work("Parasite", WorkKind.MOVIE, year = 2019, ids = WorkIds(tmdb = 1), originalLanguage = "ko", sources = setOf("B"))
        assertEquals("ko", WorkMerger.merge(listOf(a, b)).single().originalLanguage)
    }

    @Test
    fun defaultTitlesFollowTheLanguagesAndTheExactSearch() {
        val c = listOf(TitleChoice("L'Attaque des Titans", "fr"), TitleChoice("Attack on Titan", "en"), TitleChoice("進撃の巨人", "ja"))
        // OE-56: exact, the chosen title alone
        assertEquals(listOf("L'Attaque des Titans"), TitleLanguages.defaultTitles(c, true, 3, emptyList()))
        // as before when no language is set
        assertEquals(listOf("L'Attaque des Titans", "Attack on Titan"), TitleLanguages.defaultTitles(c, false, 2, emptyList()))
        // OE-49: the chosen title, then the languages of the setting
        assertEquals(listOf("L'Attaque des Titans", "Attack on Titan", "進撃の巨人"), TitleLanguages.defaultTitles(c, false, 3, listOf("en", "ja")))
        assertEquals(listOf("L'Attaque des Titans", "進撃の巨人"), TitleLanguages.defaultTitles(c, false, 2, listOf("ja")))
        // OE-48: none in them, the chosen title alone
        assertEquals(listOf("L'Attaque des Titans"), TitleLanguages.defaultTitles(c, false, 3, listOf("ko")))
    }

    @Test
    fun chineseAndWorldRegions() {
        assertTrue(TitleLanguages.matches("zh", listOf("zh-hans")))
        assertTrue(TitleLanguages.matches("zh-hant", listOf("zh")))
        assertEquals(TitleLanguages.UNKNOWN, TitleLanguages.key("XWW", region = true))
    }
}


