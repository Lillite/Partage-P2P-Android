package fr.lillite.partage.search

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RS-26: a feed or a page the user added may be a private site's, so the app builds it not
 * countable (Engines); the built-in public ones (Nyaa, the public pages) stay counted.
 */
class UserSourcesCountTest {
    @Test fun rs26AUserFeedOrPageIsNotCountedPublicly() {
        assertEquals(false, RssSearchSource("Mon flux", "https://site.example/rss?q={q}", countable = false).countable)
        assertEquals(false, MagnetPageSource("Ma page", "https://site.example/?q={q}", countable = false).countable)
    }

    @Test fun rs26TheBuiltInPublicOnesStayCounted() {
        assertEquals(true, RssSearchSource("Nyaa", "https://nyaa.si/?page=rss&q={q}").countable)
        assertEquals(true, MagnetPageSource("Public", "https://example.org/?q={q}").countable)
    }

    /** The app builds the sources the user added as not countable (guards a change of Engines). */
    @Test fun rs26TheAppBuildsUserFeedsAndPagesNotCountable() {
        val engines = java.io.File("../app/src/main/kotlin/fr/lillite/partage/Engines.kt").readText()
        val rss = engines.lines().single { it.trim().startsWith("\"rss\" -> RssSearchSource(") }
        val page = engines.lines().single { it.trim().startsWith("\"page\" -> fr.lillite.partage.search.MagnetPageSource(") }
        assertEquals(true, rss.contains("countable = false"))
        assertEquals(true, page.contains("countable = false"))
    }
}
