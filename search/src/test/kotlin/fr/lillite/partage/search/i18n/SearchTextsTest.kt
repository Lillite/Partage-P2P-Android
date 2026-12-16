package fr.lillite.partage.search.i18n

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.media.MediaCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** CF-62 (LG-11): the search module's own table, complete in every language. */
class SearchTextsTest {
    private val path = Texts.MODULES.first { "/search/" in it }

    @After fun french() { Texts.locale = Locale.FRANCE }

    @Test
    fun everyLanguageHasEveryKeyWithTheSameValues() {
        val base = Texts.moduleTable(path, Texts.BASE)
        assertTrue(base.size > 100)
        for (lang in Texts.LANGUAGES - Texts.BASE) {
            val t = Texts.moduleTable(path, lang)
            assertEquals("clés de $lang", base.keys, t.keys)
            for ((k, v) in base) assertEquals("valeurs de $k en $lang", Texts.placeholders(v), Texts.placeholders(t.getValue(k)))
        }
        // every key of the module starts with its prefix, so that no other module can hide it
        assertEquals(emptyList<String>(), base.keys.filterNot { it.startsWith("search.") })
    }

    @Test
    fun theCatalogFollowsTheLanguage() {
        assertEquals("Séries, saisons, identifiants IMDb et TVDB", MediaCatalog.info("tvmaze")?.content)
        Texts.locale = Locale.ENGLISH
        assertEquals("TV shows, seasons, IMDb and TVDB identifiers", MediaCatalog.info("tvmaze")?.content)
    }
}
