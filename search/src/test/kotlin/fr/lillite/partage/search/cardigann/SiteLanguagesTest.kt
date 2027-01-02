package fr.lillite.partage.search.cardigann

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** RS-157: the sites by language and by country, to turn them on or off together. */
class SiteLanguagesTest {
    private fun site(id: String, language: String) = CardigannCatalog.Site(id, id, language = language)

    @Test fun rs157TheSitesByLanguageThenByCountry() {
        val sites = listOf(
            site("a", "ru-RU"), site("b", "ru-RU"), site("c", "ru"),
            site("d", "pt-BR"), site("e", "pt-PT"),
            site("f", "en-US"), site("g", ""),
        )
        val groups = SiteLanguages.groups(sites, "Sans langue", Locale.FRENCH)
        val byCode = groups.associateBy { it.code }
        assertEquals(listOf("a", "b", "c"), byCode.getValue("ru").ids)
        assertEquals("Russe", byCode.getValue("ru").name)
        // a language of several countries: one chip each too
        assertEquals(listOf("d", "e"), byCode.getValue("pt").ids)
        assertEquals("Portugais (Brésil)", byCode.getValue("pt-br").name)
        assertEquals(listOf("e"), byCode.getValue("pt-pt").ids)
        // « ru » and « ru-RU » are one country only: no chip per country
        assertEquals(null, byCode["ru-ru"])
        // the largest first, the sites without a language last
        assertEquals("ru", groups.first().code)
        assertEquals("" to listOf("g"), groups.last().let { it.code to it.ids })
        assertEquals("Sans langue", groups.last().name)
    }

    @Test fun rs157CodesReadTheWaysDefinitionsWriteThem() {
        assertEquals("zh", SiteLanguages.languageOf("zh_CN"))
        assertEquals("CN", SiteLanguages.countryOf("zh_CN"))
        assertEquals("", SiteLanguages.countryOf("en"))
        // the script is not the country
        assertEquals("TW", SiteLanguages.countryOf("zh-Hant-TW"))
        assertEquals("", SiteLanguages.countryOf("zh-Hans"))
        assertEquals("419", SiteLanguages.countryOf("es-419"))
        assertEquals("es", SiteLanguages.languageOf(" ES-es "))
    }
}
