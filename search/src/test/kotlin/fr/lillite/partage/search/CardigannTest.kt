package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.NeedsSettings
import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.cardigann.CardigannDefinition
import fr.lillite.partage.search.cardigann.CardigannSource
import fr.lillite.partage.search.cardigann.Filters
import fr.lillite.partage.search.cardigann.Template
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files

/** The Cardigann engine on definitions written for these tests (none is copied from Prowlarr or Jackett). */
class CardigannTest {
    private fun scope(vararg v: Pair<String, Any?>) = Template.Scope(mapOf(*v))

    @Test fun templatesCoverWhatDefinitionsUse() {
        val s = scope(".Keywords" to "a b", ".Config.sort" to "date", ".Config.off" to null, ".False" to "", ".True" to "True",
            ".Categories" to listOf("1", "5"))
        assertEquals("search/a b/date/", Template.render("search/{{ .Keywords }}/{{ .Config.sort }}/", s))
        assertEquals("x", Template.render("{{ if and .Keywords (eq .Config.off .False) }}x{{ else }}y{{ end }}", s))
        assertEquals("y", Template.render("{{ if .Config.off }}x{{ else if not .Keywords }}z{{ else }}y{{ end }}", s))
        assertEquals("c=1&c=5&", Template.render("{{ range .Categories }}c={{.}}&{{end}}", s))
        assertEquals("0:1,1:5,", Template.render("{{ range \$i, \$e := .Categories }}{{ \$i }}:{{ \$e }},{{ end }}", s))
        assertEquals("1;5", Template.render("{{ join .Categories \";\" }}", s))
        assertEquals("a-b", Template.render("{{ re_replace .Keywords \"\\\\s+\" \"-\" }}", s))
        assertEquals("a b", Template.render("a  {{- \" \" -}}  b", s))
        assertEquals("search/a+b/", Template.render("search/{{ .Keywords }}/", s) { java.net.URLEncoder.encode(it, "UTF-8") })
    }

    @Test fun filtersBehaveLikeCardigann() {
        fun f(v: String, vararg fs: Pair<String, List<String>>) = Filters.apply(v, fs.map { Filters.Filter(it.first, it.second) })
        assertEquals("abc", f("https://x/dl.php?id=abc&k=1", "querystring" to listOf("id")))
        assertEquals("Name", f("/torrent/1/Name/", "split" to listOf("/", "3")))
        assertEquals("", f("/a/b/", "split" to listOf("/", "-1")))
        assertEquals("1.5 GB", f("Size: 1.5 GB", "regexp" to listOf("Size: (.+)")))
        assertEquals("S01E02-03", f("S01E02 03", "re_replace" to listOf("E(\\d+) (\\d+)", "E$1-$2")))
        assertEquals("a b", f("a%20b", "urldecode" to emptyList()))
        assertEquals("cafe", f("café", "diacritics" to emptyList()))
        assertEquals("x - y", f("x", "append" to listOf(" - y")))
        // .NET block names and named groups
        assertEquals("ab", f("a中b", "re_replace" to listOf("[\\p{IsCJKUnifiedIdeographs}]", "")))
        assertEquals("2024", f("year 2024", "re_replace" to listOf(".*?(?'y'\\d{4}).*", "\${y}")))
        assertTrue(Filters.andMatch("Ubuntu 24.04 Desktop", "ubuntu desktop", null))
        assertFalse(Filters.andMatch("Ubuntu 24.04 Server", "ubuntu desktop", null))
    }

    private val htmlDef = """
        id: testsite
        name: Test Site
        type: public
        links: [ "https://example.invalid/" ]
        requestDelay: 0
        settings:
          - { name: sort, type: select, default: added }
        caps:
          categorymappings:
            - { id: 10, cat: Movies/HD }
            - { id: 20, cat: Audio/MP3 }
        search:
          paths:
            - path: "search/{{ .Keywords }}/{{ .Config.sort }}/1/"
          rows:
            selector: "tr:has(a[href^=\"/t/\"])"
            filters:
              - name: andmatch
          fields:
            title_long:
              optional: true
              selector: "a[href^=\"/t/\"]:contains(\"...\")"
              attribute: href
              filters:
                - { name: split, args: ["/", 3] }
                - { name: replace, args: ["-", " "] }
            title_short:
              selector: "a[href^=\"/t/\"]"
            title:
              text: "{{ if .Result.title_long }}{{ .Result.title_long }}{{ else }}{{ .Result.title_short }}{{ end }}"
            category:
              selector: "a[href^=\"/cat/\"]"
              attribute: href
              filters:
                - { name: split, args: ["/", 2] }
            details:
              selector: "a[href^=\"/t/\"]"
              attribute: href
            download:
              selector: "a[href^=\"/t/\"]"
              attribute: href
            size:
              selector: td.size
              remove: span
            seeders:
              selector: td.s
            leechers:
              selector: td.l
        download:
          selectors:
            - selector: "a[href^=\"magnet:\"]"
              attribute: href
    """.trimIndent()

    private val page = """<table>
        <tr><td><a href="/cat/10/">Films</a><a href="/t/1/Linux-Film-Long-Name/">Linux Film...</a></td><td class="size">1.5 GB<span>99</span></td><td class="s">1,204</td><td class="l">3</td></tr>
        <tr><td><a href="/cat/20/">Music</a><a href="/t/2/linux-music/">Linux music</a></td><td class="size">40 MB</td><td class="s">5</td><td class="l">1</td></tr>
        <tr><td><a href="/cat/10/">Films</a><a href="/t/3/other/">Something else</a></td><td class="size">1 GB</td><td class="s">1</td><td class="l">1</td></tr>
        <tr><td>header row</td></tr></table>"""

    @Test fun htmlRowsBecomeHits() {
        val src = CardigannSource(CardigannDefinition.parse(htmlDef))
        val r = src.requests(SearchQuery("linux film"), 0).single()
        assertEquals("https://example.invalid/search/linux+film/added/1/", r.url)
        assertEquals("https://example.invalid/search/linux+film/added/3/", src.requests(SearchQuery("linux film"), 2).single().url)

        val hits = src.parse(page, "https://example.invalid/search/linux/added/1/", "html", null, SearchQuery("linux"))
        assertEquals(listOf("Linux Film Long Name", "Linux music"), hits.map { it.title }) // andmatch drops the third
        val h = hits[0]
        assertEquals((1.5 * 1024 * 1024 * 1024).toLong(), h.size)
        assertEquals(1204, h.completeSources)
        assertEquals(1207, h.sources)
        assertEquals("https://example.invalid/t/1/Linux-Film-Long-Name/", h.link)
        assertEquals(h.link, h.pageUrl)
        assertTrue(SearchDownloads.handles(h.link))

        // Categories: only the site's video category is kept for a video search.
        val video = src.parse(page, "https://example.invalid/", "html", null, SearchQuery("linux", category = Category.VIDEO))
        assertEquals(listOf("Linux Film Long Name"), video.map { it.title })
        assertEquals(listOf("10"), src.siteCategories(Category.VIDEO))
    }

    @Test fun jsonRowsWithParentsAndKeyedObjects() {
        val def = CardigannCatalog(Files.createTempDirectory("cg").toFile()).definition("subsplease")!!
        val src = CardigannSource(def)
        val body = """{"a1":{"show":"Linux Club","episode":"03","page":"linux-club","downloads":[
            {"res":"1080","magnet":"magnet:?xt=urn:btih:${"1".repeat(40)}&xl=1400000000"},
            {"res":"720","magnet":"magnet:?xt=urn:btih:${"2".repeat(40)}"}]}}"""
        val hits = src.parse(body, "https://subsplease.org/api/", "json", "[]", SearchQuery("linux"))
        assertEquals(listOf("[SubsPlease] Linux Club - 03 (1080p)", "[SubsPlease] Linux Club - 03 (720p)"), hits.map { it.title })
        assertEquals(1_400_000_000L, hits[0].size)
        assertEquals("1".repeat(40), (hits[0].id as fr.lillite.partage.core.ContentId.BtInfoHash).hex)
        assertEquals("https://subsplease.org/shows/linux-club", hits[0].pageUrl)
        assertTrue(src.parse("[]", "https://subsplease.org/api/", "json", "[]", SearchQuery("x")).isEmpty())
        val url = src.requests(SearchQuery("[SubsPlease] Linux 1080p"), 0).single().url
        assertEquals("https://subsplease.org/api/?f=search&tz=UTC&s=Linux", url)
        // DG-40: without words (the Flux's newest releases), the newest episodes, not an empty search
        assertEquals("https://subsplease.org/api/?f=latest&tz=UTC", src.requests(SearchQuery.RECENT, 0).single().url)
    }

    /** PF-C15: a screen never reads our definitions itself; once warmed, it gets every site. */
    @Test fun screensReadNothingBeforeTheWarmUp() {
        val cat = CardigannCatalog(Files.createTempDirectory("cg").toFile())
        assertFalse(cat.warmed.value)
        assertTrue(cat.sites(readMissing = false).none { it.id in CardigannCatalog.BUILTIN })
        cat.warm()
        assertTrue(cat.warmed.value)
        assertEquals(cat.sites(), cat.sites(readMissing = false))
        assertTrue(cat.sites(readMissing = false).map { it.id }.containsAll(CardigannCatalog.BUILTIN))
    }

    /**
     * PF-C15 (site settings): a screen waiting for a definition learns when its download ends,
     * fetched or not, so it reads again or says that it could not be had, instead of « downloading » forever.
     */
    @Test fun aFetchEndingIsAnnouncedAndAFailureIsKept() = runTest {
        val text = CardigannCatalog::class.java.getResourceAsStream("/cardigann/subsplease.yml")!!.use { String(it.readBytes()) }
            .replaceFirst("id: subsplease", "id: monsite")
        var body: String? = null // null: every server answers 503
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (body == null) 503 else 200).message("x")
                .body((body ?: "").toResponseBody()).build()
        }.build()
        val cat = CardigannCatalog(Files.createTempDirectory("cg").toFile(), client)
        assertEquals(0, cat.fetched.value)
        assertFalse(cat.fetchNow("monsite"))
        assertFalse(cat.fetchNow("autresite"))
        assertEquals(2, cat.fetched.value)
        assertEquals(setOf("monsite", "autresite"), cat.unavailable.value)
        assertNull(cat.definition("monsite"))
        body = text
        assertTrue(cat.fetchNow("monsite"))
        assertEquals(3, cat.fetched.value)
        // the site fetched is no longer « unavailable », the other one still is
        assertEquals(setOf("autresite"), cat.unavailable.value)
        assertEquals("monsite", cat.definition("monsite")?.id)
    }

    @Test fun warmedAheadTheSitesAreTheSame() {
        // PF-C15: the definitions read ahead (off the main thread) give the very same list of sites.
        val cold = CardigannCatalog(Files.createTempDirectory("cg").toFile()).sites()
        val warm = CardigannCatalog(Files.createTempDirectory("cg").toFile()).also { it.warm() }.sites()
        assertEquals(cold, warm)
        assertTrue(cold.isNotEmpty())
    }

    @Test fun ourDefinitionsAllLoad() {
        val cat = CardigannCatalog(Files.createTempDirectory("cg").toFile())
        for (id in CardigannCatalog.BUILTIN) {
            val d = cat.definition(id) ?: run { fail("$id"); return }
            val src = CardigannSource(d)
            assertTrue(id, src.requests(SearchQuery("linux"), 0).isNotEmpty())
            // further pages where the site has them (SubsPlease and Academic Torrents answer in one page)
            assertEquals(id, id !in setOf("subsplease", "academictorrents"), src.requests(SearchQuery("linux"), 1).isNotEmpty())
        }
        assertTrue(cat.sites().map { it.id }.containsAll(CardigannCatalog.BUILTIN))
        assertTrue(cat.sources().filterIsInstance<CardigannSource>().map { it.definition.id }.containsAll(CardigannCatalog.BUILTIN - "rutracker-org"))
    }

    @Test fun detailsPageGivesTheMagnet() = runTest {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(page).build())
            srv.enqueue(MockResponse.Builder().body("""<ul><li><a href="magnet:?xt=urn:btih:${"a".repeat(40)}&amp;dn=x">Magnet</a></li></ul>""").build())
            srv.start()
            val base = srv.url("/").toString()
            val src = CardigannSource(CardigannDefinition.parse(htmlDef.replace("https://example.invalid/", base)))
            val got = ArrayList<SearchHit>()
            src.pager(SearchQuery("linux")).next { got += it }
            assertEquals(2, got.size)
            val r = SearchDownloads.resolve(got[0].link)
            assertEquals("magnet:?xt=urn:btih:${"a".repeat(40)}&dn=x", (r as SearchDownloads.Result.Magnet).uri)
        }
    }

    @Test fun accountSitesAskForTheUserFirst() = runTest {
        val def = CardigannCatalog(Files.createTempDirectory("cg").toFile()).definition("rutracker-org")!!
        assertTrue(def.needsAccount)
        try {
            CardigannSource(def).pager(SearchQuery("linux")).next { }
            fail("no verification asked")
        } catch (e: NeedsVerification) {
            assertEquals("https://rutracker.org/forum/login.php", e.url)
        }
    }

    @Test fun challengePagesAskForVerification() = runTest {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().code(403).body("<title>Just a moment...</title><script src=/cdn-cgi/challenge-platform/x>").build())
            srv.enqueue(MockResponse.Builder().code(403).body("Forbidden").build())
            srv.start()
            try {
                Http.get(Http.client, srv.url("/search?q=x").toString())
                fail("no verification asked")
            } catch (e: NeedsVerification) {
                assertTrue(e.url.endsWith("/search?q=x"))
            }
            // A plain refusal stays an error, not a verification.
            val e = runCatching { Http.get(Http.client, srv.url("/").toString()) }.exceptionOrNull()
            assertTrue(e is java.io.IOException && e !is NeedsVerification)
        }
    }

    @Test fun sitePassesSendTheCookiesOnlyToTheirSite() {
        SiteAccess.save("example.invalid", "cf_clearance=abc; other=1", "UA-test")
        try {
            val url = okhttp3.HttpUrl.Builder().scheme("https").host("www.example.invalid").build()
            assertEquals(setOf("cf_clearance", "other"), SiteAccess.cookieJar.loadForRequest(url).map { it.name }.toSet())
            val elsewhere = okhttp3.HttpUrl.Builder().scheme("https").host("example.org").build()
            assertTrue(SiteAccess.cookieJar.loadForRequest(elsewhere).isEmpty())
        } finally {
            SiteAccess.forget("example.invalid")
        }
        assertNull(SiteAccess.pass("example.invalid"))
    }

    /** A private site that works with an API key: asked in its settings, then searched with care. */
    private fun keyDef(base: String) = """
        id: keysite
        name: Key Site
        type: private
        links: [ "$base" ]
        settings:
          - { name: username, type: text, label: Username }
          - { name: apikey, type: text, label: API Key }
          - { name: freeleech, type: checkbox, label: Freeleech only }
        login:
          method: get
          path: "api/check?key={{ .Config.apikey }}"
        search:
          paths:
            - path: "api/search?key={{ .Config.apikey }}&q={{ .Keywords }}&page=1"
          rows:
            selector: "tr:has(a[href^=\"/t/\"])"
          fields:
            title:
              selector: "a[href^=\"/t/\"]"
            details:
              selector: "a[href^=\"/t/\"]"
              attribute: href
            download:
              selector: "a[href^=\"/t/\"]"
              attribute: href
            size:
              text: 1 GB
            seeders:
              text: 1
            leechers:
              text: 1
    """.trimIndent()

    @Test fun keySitesAskForTheKeyThenSearchWithCare() = runTest {
        MockWebServer().use { srv ->
            repeat(3) { srv.enqueue(MockResponse.Builder().body(page).build()) }
            srv.start()
            val def = CardigannDefinition.parse(keyDef(srv.url("/").toString()))
            assertEquals(listOf("apikey"), def.requiredFields) // the user name is never asked: sign-in happens on the site
            assertFalse(def.needsSession)
            assertFalse(def.userSettings.any { it["name"] == "username" })
            try {
                CardigannSource(def).pager(SearchQuery("linux")).next { }
                fail("no key asked")
            } catch (e: NeedsSettings) {
                assertEquals("keysite", e.site)
            }
            val src = CardigannSource(def, mapOf("apikey" to "k1"))
            assertTrue(src.careful)
            val got = ArrayList<SearchHit>()
            src.pager(SearchQuery("linux")).next { got += it }
            assertEquals(3, got.size)
            assertEquals(1, srv.requestCount)
            // The same search again a moment later: the answer is reused, the site is not asked.
            CardigannSource(def, mapOf("apikey" to "k1")).pager(SearchQuery("linux")).next { }
            assertEquals(1, srv.requestCount)
        }
    }

    /** Identifiers of the work go only to sites whose caps take them; the feed asks without words. */
    @Test fun workIdsGoWhereTheSiteTakesThem() {
        val withIds = htmlDef
            .replace("caps:\n", "caps:\n  modes:\n    search: [q]\n    movie-search: [q, imdbid]\n    tv-search: [q, season, ep]\n")
            .replace("search/{{ .Keywords }}/{{ .Config.sort }}/1/", "search/{{ .Keywords }}/{{ .Config.sort }}/1/{{ if .Query.IMDBID }}imdb/{{ .Query.IMDBID }}/{{ end }}{{ if .Query.TMDBID }}tmdb/{{ .Query.TMDBID }}/{{ end }}{{ if .Query.Season }}s{{ .Query.Season }}/{{ end }}")
        val src = CardigannSource(CardigannDefinition.parse(withIds))
        val q = SearchQuery("Dune", ids = fr.lillite.partage.core.WorkIds(imdb = "tt1160419", tmdb = 438631), season = 2)
        assertEquals("https://example.invalid/search/Dune/added/1/imdb/tt1160419/s2/", src.requests(q, 0).single().url)
        // the feed: no words, still a valid request
        assertEquals("https://example.invalid/search/added/1/", src.requests(SearchQuery.RECENT, 0).single().url)
    }

    /** PN-8 : la liste des sites choisis, abîmée, est gardée à côté avant d'être réécrite. */
    @Test fun aDamagedCatalogueIsKeptAside() {
        val dir = Files.createTempDirectory("cg").toFile()
        val damaged = "{'enabled':['a".replace('\'', '"')
        java.io.File(dir, "catalogue.json").writeText(damaged)
        CardigannCatalog(dir)
        assertEquals(damaged, dir.listFiles().orEmpty().single { ".illisible-" in it.name }.readText())
    }
}
