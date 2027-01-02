package fr.lillite.partage.search

import fr.lillite.partage.core.NeedsSettings
import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.cardigann.CardigannDefinition
import fr.lillite.partage.search.cardigann.CardigannSource
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A site whose key is checked at the address of the search: its answer was taken for its sign-in page, and never shown. */
class SiteACleTest {
    private val answer = """<?xml version="1.0"?><rss><channel><item><title>Essai libre</title><link>https://site.example/1.torrent</link></item></channel></rss>"""
    private val form = "<html><form action='/x'><input type='password' name='p'></form></html>"

    /** [session]: the site is opened in the app's page (cookies); otherwise it takes a key. */
    private fun source(site: String, id: String, login: String, search: String, session: Boolean = false, type: String = "xml"): CardigannSource {
        val how = if (session) "method: cookie" else """inputs: { apikey: "{{ .Config.apikey }}" }"""
        val s = CardigannSource(
            CardigannDefinition.parse(
                """
            id: $id
            name: Site inventé
            type: private
            links:
              - $site
            caps:
              categories:
                1: Movies
              modes:
                search: [q]
            settings:
              - name: apikey
                type: text
                label: API Key
            login:
              path: $login
              $how
              error:
                - selector: ":contains(Unauthorized token)"
            search:
              paths:
                - path: $search
                  response:
                    type: $type
              rows:
                selector: ${if (type == "json") "data" else "rss > channel > item"}
              fields:
                title:
                  selector: title
                download:
                  selector: link
                """.trimIndent(),
            ),
            mapOf("apikey" to "cle-tres-secrete"),
        )
        if (session) SiteAccess.save("127.0.0.1", "a=1", "essai").also { SiteAccess.save("localhost", "a=1", "essai") }
        return s
    }

    private fun titles(s: CardigannSource) = runBlocking { s.search(SearchQuery("essai")).toList().map { it.title } }

    private fun <T> site(vararg answers: MockResponse, use: (MockWebServer, String) -> T): T = MockWebServer().use { web ->
        web.start()
        answers.forEach(web::enqueue)
        use(web, web.url("/").toString())
    }

    private fun sentTo(path: String) = MockResponse.Builder().code(302).addHeader("Location", path).build()

    @Test fun theAnswerOfASiteWithAKeyIsShown() = site(MockResponse(body = answer)) { _, at ->
        assertEquals(listOf("Essai libre"), titles(source(at, "cle-meme-adresse", "api/torznab", "api/torznab")))
    }

    @Test fun pagesToldApartByTheirParametersAreNotTheSignInPage() {
        for (session in listOf(false, true)) {
            site(MockResponse(body = answer)) { _, at ->
                assertEquals(listOf("Essai libre"), titles(source(at, "cle-index-$session", "index.php?page=login", "index.php?page=torrents", session)))
            }
        }
    }

    @Test fun aSessionThatIsOverIsStillSaid() {
        val cases = listOf("login.php" to "browse.php", "index.php?page=login" to "index.php?page=torrents")
        cases.forEachIndexed { i, (login, search) ->
            site(sentTo("/$login" + if ('?' in login) "&back=1" else "?back=1"), MockResponse(body = "<html>login</html>")) { _, at ->
                val said = assertThrows(NeedsVerification::class.java) { titles(source(at, "fin-session-$i", login, search, session = true)) }
                assertEquals(Texts.get("search.tracker.error.expired", "Site inventé"), said.message)
            }
        }
    }

    @Test fun aSignInPageServedWithACode200IsStillSaid() {
        site(MockResponse(body = form)) { _, at ->
            assertThrows(NeedsVerification::class.java) { titles(source(at, "page-200-session", "index.php?page=login", "index.php?page=torrents", session = true)) }
        }
        site(MockResponse(body = form)) { _, at ->
            val said = assertThrows(NeedsSettings::class.java) { titles(source(at, "page-200-cle", "api/torznab", "api/torznab")) }
            assertEquals(Texts.get("search.cardigann.keyRefused", "Site inventé"), said.message)
        }
    }

    @Test fun aRefusedKeyIsSaidAndAskedOnceWithoutShowingIt() {
        val answers = listOf(
            Triple("xml", MockResponse(body = "<?xml version='1.0'?><error code='100' description='Invalid API Key cle-tres-secrete'/>"), "Invalid API Key ***"),
            Triple("xml", MockResponse(code = 401), "401"),
            Triple("json", MockResponse(body = """{"data":[],"message":"Unauthorized token"}"""), Texts.get("search.cardigann.keyRefused", "Site inventé")),
        )
        answers.forEachIndexed { i, (type, answer, expected) ->
            site(answer) { web, at ->
                val e = assertThrows(Exception::class.java) { titles(source(at, "cle-refusee-$i", "api/torznab", "api/torznab", type = type)) }
                assertTrue(e.message, e.message.orEmpty().contains(expected))
                assertFalse(e.message, e.message.orEmpty().contains("cle-tres-secrete"))
                assertEquals(1, web.requestCount)
            }
        }
    }

    /**
     * Every real definition (opt-in, as AllDefinitionsTest: DEFS=<folder>), without any request: the address of
     * its search is never taken for its sign-in, a sending to the sign-in is seen, and no result of a site with
     * an account becomes a magnet made from its hash.
     */
    @Test fun everyDefinition() {
        val dir = File(System.getenv("DEFS") ?: return)
        val freed = ArrayList<String>()
        val blind = ArrayList<String>()
        val made = ArrayList<String>()
        val hash = "0123456789abcdef0123456789abcdef01234567"
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".yml") }.sortedBy { it.name }) {
            val d = CardigannDefinition.parse(f.readText())
            val cfg = d.defaultConfig().toMutableMap()
            d.settings.forEach { s -> s["name"]?.toString()?.let { if (cfg[it]?.toString().isNullOrBlank()) cfg[it] = "abc123" } }
            val s = CardigannSource(d, cfg)
            if (s.careful) {
                val got = mapOf("infohash" to hash, "download" to "dl.php?id=1", "details" to "d.php?id=1")
                val links = listOf(got, got - "download").map { s.toHit(it, "Essai", s.site)?.link.orEmpty() }
                if (links[0].startsWith("magnet:") || links.any { "&tr=" in it }) made += d.id
            }
            val login = s.loginPath ?: continue
            val urls = s.requests(SearchQuery("essai"), 0).map { it.url }
            if (urls.any { SignInPages.samePath(it, login) }) freed += d.id
            assertTrue(d.id, urls.none { SignInPages.sentThere(it, it, login, form) })
            if (urls.any { !SignInPages.sentThere(it, s.site + login.trimStart('/'), login, "") }) blind += d.id
        }
        println("Recherche à l'adresse de la connexion : ${freed.size} ; renvoi reconnu seulement par le contenu : ${blind.size} $blind")
        assertEquals(emptyList<String>(), made)
    }
}
