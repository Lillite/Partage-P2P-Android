package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.cardigann.CardigannDefinition
import fr.lillite.partage.search.cardigann.CardigannSource
import fr.lillite.partage.search.trackers.NativeTrackers
import fr.lillite.partage.search.trackers.SearchPage
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** RS-217 to RS-223: sites whose check only the user passes, and the page of results opened for them. */
class SearchPagesTest {
    private val asked = ArrayList<String>()

    /** Every address answers with an anti-robot check, read as the app reads it. */
    private val checked = OkHttpClient.Builder().addInterceptor(SiteAccess.interceptor).addInterceptor { chain ->
        asked += chain.request().url.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403).message("x")
            .header("cf-mitigated", "challenge").body("Just a moment".toResponseBody()).build()
    }.build()

    private suspend fun refusal(s: PagedSearchSource, q: SearchQuery): NeedsVerification {
        try { s.pager(q).next { fail("no result expected") } } catch (e: NeedsVerification) { return e }
        throw AssertionError("a check was expected")
    }

    @Test fun aSiteWithoutReaderOpensItsOwnSearch() = runTest {
        val wanted = mapOf(
            "mejortorrent" to "https://www48.mejortorrent.eu/busqueda?q=vall%C3%A9e+%26+bleue",
            "comando" to "https://comando.la/?s=vall%C3%A9e+%26+bleue",
            "ext" to "https://ext.to/browse/?q=vall%C3%A9e+%26+bleue",
        )
        assertEquals(wanted.keys, SearchPage.ALL.map { it.id }.toSet())
        for (t in SearchPage.ALL) {
            val e = refusal(t.source(emptyMap(), client = checked), SearchQuery(" vallée & bleue ", Category.VIDEO))
            assertEquals(wanted[t.id], e.url)
            assertTrue(e.message, t.name in e.message.orEmpty())
            assertFalse(t.description, t.description.startsWith("search."))
        }
        assertTrue("the app asks these sites nothing", asked.isEmpty())
    }

    @Test fun nothingInTheBackground() = runTest {
        for (t in SearchPage.ALL) {
            val s = t.source(emptyMap(), client = checked)
            assertTrue(s.recent().isEmpty())
            s.pager(SearchQuery.RECENT).next { fail("no result expected") }
            assertFalse(t.news)
            assertTrue(NativeTrackers.byHand(t.links.first()))
            assertFalse("off until the user ticks it", t.id in CardigannCatalog.DEFAULT_ON)
            assertEquals(t, NativeTrackers.get(t.id))
        }
        assertTrue(asked.isEmpty())
    }

    /** The addresses are those of the definitions of 1337x (several pages), ExtraTorrent, TorrentKitty and BTDirectory. */
    @Test fun aSiteThatIsReadGivesItsSearchWhenItAsksForACheck() = runTest {
        val sites = listOf(
            Triple("essai-pages", listOf("sort-search/{{ .Keywords }}/time/desc/1/", "sort-search/{{ .Keywords }}/time/desc/2/"), "sort-search/luna+azul/time/desc/1/"),
            Triple("essai-requete", listOf("search/?srt=added&order=desc&search={{ .Keywords }}&new=1"), "search/?srt=added&order=desc&search=luna+azul&new=1"),
            Triple("essai-chemin", listOf("search/{{ .Keywords }}/"), "search/luna+azul/"),
        )
        for ((id, paths, wanted) in sites) {
            asked.clear()
            val def = "id: $id\nname: $id\ntype: public\nlanguage: en-US\nencoding: UTF-8\nlinks:\n  - https://$id.example/\nsearch:\n  paths:\n" +
                paths.joinToString("") { "    - path: \"$it\"\n" } +
                "  rows:\n    selector: tr\n  fields:\n    title:\n      selector: a\n    download:\n      selector: a\n      attribute: href\n"
            val e = refusal(CardigannSource(CardigannDefinition.parse(def), emptyMap(), client = checked), SearchQuery("luna azul"))
            assertEquals("https://$id.example/$wanted", e.url)
            assertEquals("RS-222: a refusal ends the search", 1, asked.size)
        }
    }

    /** RS-223: the Monday probe knows nothing of the sites that only the user opens. */
    @Test fun theProbeLeavesThemAlone() {
        val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, ".github/scripts/sites_publics.py").exists() }
        val probe = java.io.File(root, ".github/scripts/sites_publics.py").readText()
        for (t in SearchPage.ALL) assertFalse(t.id, "\"${t.id}\"" in probe)
    }
}
