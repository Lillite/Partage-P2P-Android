package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.WorkIds
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** RS-17: Torznab capabilities (page size, search modes with ids, categories), read once a day. */
class TorznabCapsTest {
    private val caps = """
        <?xml version="1.0" encoding="UTF-8"?>
        <caps>
          <server title="Jackett"/>
          <limits default="50" max="500"/>
          <searching>
            <search available="yes" supportedParams="q"/>
            <tv-search available="yes" supportedParams="q,season,ep,imdbid,tvdbid"/>
            <movie-search available="yes" supportedParams="q,imdbid"/>
            <music-search available="no" supportedParams="q,album,artist"/>
          </searching>
          <categories>
            <category id="2000" name="Movies"><subcat id="2040" name="Movies/HD"/></category>
            <category id="5000" name="TV"/>
            <category id="100001" name="Site custom"/>
          </categories>
        </caps>
    """.trimIndent()

    private fun item(i: Int) = """<item><title>Doc $i</title><link>magnet:?xt=urn:btih:${"%040x".format(i + 1)}&amp;dn=d</link></item>"""
    private fun rss(from: Int, n: Int) = "<rss><channel>" + (from until from + n).joinToString("") { item(it) } + "</channel></rss>"

    private fun server(capsBody: String?, answer: (RecordedRequest) -> String): Pair<MockWebServer, MutableList<RecordedRequest>> {
        val seen = Collections.synchronizedList(mutableListOf<RecordedRequest>())
        val srv = MockWebServer()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                if (request.url.queryParameter("t") == "caps") {
                    return if (capsBody == null) MockResponse.Builder().code(404).build() else MockResponse.Builder().body(capsBody).build()
                }
                return MockResponse.Builder().body(answer(request)).build()
            }
        }
        srv.start()
        return srv to seen
    }

    @Test fun readsLimitsModesAndCategories() {
        val c = TorznabCaps.parse(caps)!!
        assertEquals(500, c.maxLimit)
        assertEquals(50, c.defaultLimit)
        assertEquals(500, c.pageSize())
        assertEquals(setOf("q", "season", "ep", "imdbid", "tvdbid"), c.params("tv-search"))
        assertNull("a mode marked unavailable is not offered", c.params("music-search"))
        assertEquals(setOf(2000, 2040, 5000, 100001), c.categories)
        assertNull("an error page is not caps", TorznabCaps.parse("""<error code="100" description="Clé API invalide"/>"""))
    }

    @Test fun pageSizeIsBoundedAndDefaultsTo100() {
        assertEquals(TorznabCaps.MAX_PAGE, TorznabCaps(maxLimit = 100_000).pageSize())
        assertEquals(TorznabSource.PAGE, TorznabCaps().pageSize())
        assertEquals(75, TorznabCaps(defaultLimit = 75).pageSize())
    }

    @Test fun asksTheAnnouncedPageSizeAndPagesWithIt() = runTest {
        val (srv, seen) = server(caps) { r ->
            val offset = r.url.queryParameter("offset")?.toInt() ?: 0
            if (offset < 1000) rss(offset, 500) else rss(0, 0)
        }
        srv.use {
            val pager = TorznabSource("J", srv.url("/api").toString(), "k", capsCache = TorznabCapsCache()).pager(SearchQuery("doc"))
            var hits = 0
            while (pager.next { hits++ }) Unit
            val pages = seen.filter { it.url.queryParameter("t") == "search" }
            assertEquals(1000, hits)
            assertEquals(listOf("500", "500", "500"), pages.map { it.url.queryParameter("limit") })
            assertEquals(listOf(null, "500", "1000"), pages.map { it.url.queryParameter("offset") })
        }
    }

    @Test fun seriesGoThroughTvSearchWithIdsSeasonAndEpisode() {
        val c = TorznabCaps.parse(caps)!!
        val p = c.plan(SearchQuery("Une série", ids = WorkIds(imdb = "tt0944947", tvdb = 121361, tmdb = 1399), season = 2, episode = 5))
        assertEquals("tvsearch", p.t)
        // ids the indexer takes; tmdbid is not in its tv-search parameters; no words beside an id
        assertEquals(mapOf("tvdbid" to "121361", "imdbid" to "0944947", "season" to "2", "ep" to "5"), p.args)
        val words = c.plan(SearchQuery("Une série", season = 1))
        assertEquals("tvsearch", words.t)
        assertEquals(mapOf("q" to "Une série", "season" to "1"), words.args)
    }

    @Test fun filmsGoThroughMovieSearchOnlyWithAnIdItTakes() {
        val c = TorznabCaps.parse(caps)!!
        val film = WorkIds(imdb = "tt0111161")
        assertEquals(TorznabCaps.Plan("movie", mapOf("imdbid" to "0111161")), c.plan(SearchQuery("Film", ids = film, series = false)))
        // tmdbid alone: this indexer's movie-search does not take it, plain words then
        assertEquals(TorznabCaps.Plan("search", mapOf("q" to "Film")), c.plan(SearchQuery("Film", ids = WorkIds(tmdb = 278), series = false)))
        // without caps modes, always the plain search
        assertEquals("search", TorznabCaps().plan(SearchQuery("Film", ids = film, series = false)).t)
    }

    @Test fun aWorkOfUnknownKindIsNeverSearchedByAnAmbiguousId() {
        val c = TorznabCaps.parse(caps)!!
        // an IMDb or TMDB id alone may be a film or a series: words, as before
        assertEquals(TorznabCaps.Plan("search", mapOf("q" to "Œuvre")), c.plan(SearchQuery("Œuvre", ids = WorkIds(imdb = "tt0111161", tmdb = 278))))
        // a series-only id says it is a series
        assertEquals("tvsearch", c.plan(SearchQuery("S", ids = WorkIds(tvdb = 1))).t)
    }

    @Test fun aSeriesIsNeverSentToTheFilmSearch() {
        // the media database's kind goes with the search of a work
        assertEquals(true, fr.lillite.partage.core.Work("S", fr.lillite.partage.core.WorkKind.SERIES).query().series)
        assertEquals(false, fr.lillite.partage.core.Work("F", fr.lillite.partage.core.WorkKind.MOVIE).query().series)
        assertEquals(null, fr.lillite.partage.core.Work("A", fr.lillite.partage.core.WorkKind.ANIME).query().series)
        assertEquals(true, fr.lillite.partage.core.Work("A", fr.lillite.partage.core.WorkKind.ANIME, episodes = 12).query().series)
        val c = TorznabCaps.parse(caps)!!
        // a TMDB series id (another number range than films): tv-search does not take tmdbid here, words then
        assertEquals(TorznabCaps.Plan("search", mapOf("q" to "Une série")), c.plan(SearchQuery("Une série", ids = WorkIds(tmdb = 1399), series = true)))
        val filmsOnly = TorznabCaps(modes = mapOf("movie-search" to setOf("q", "imdbid", "tmdbid")))
        assertEquals("search", filmsOnly.plan(SearchQuery("S", ids = WorkIds(imdb = "tt0944947", tmdb = 1399), series = true)).t)
        val seriesOnly = TorznabCaps(modes = mapOf("tv-search" to setOf("q", "imdbid")))
        assertEquals(TorznabCaps.Plan("tvsearch", mapOf("imdbid" to "0944947")), seriesOnly.plan(SearchQuery("S", ids = WorkIds(imdb = "tt0944947"), series = true)))
    }

    @Test fun aSeasonTheIndexerCannotTakeStaysInTheWords() {
        val noSeason = TorznabCaps(modes = mapOf("tv-search" to setOf("q", "tvdbid")))
        val q = SearchQuery("Une série", ids = WorkIds(tvdb = 121361), season = 2, episode = 5, series = true)
        assertEquals(TorznabCaps.Plan("search", mapOf("q" to "Une série S02E05")), noSeason.plan(q))
        assertEquals(TorznabCaps.Plan("search", mapOf("q" to "Une série S02")), TorznabCaps().plan(SearchQuery("Une série", season = 2, series = true)))
        assertEquals("Une série S02E05", TorznabCaps().plan(SearchQuery("Une série S02E05", season = 2, episode = 5, series = true)).args["q"])
        // an anime episode without season: its bare number, as anime releases are named
        assertEquals("Un animé 05", TorznabCaps().plan(SearchQuery("Un animé", episode = 5, series = true)).args["q"])
    }

    @Test fun categoriesAreTheIndexersOwn() {
        val c = TorznabCaps.parse(caps)!!
        assertEquals("2000,5000", c.categoryIds(Category.VIDEO))
        val onlyFilms = TorznabCaps(categories = setOf(2000, 2040))
        assertEquals("2000", onlyFilms.categoryIds(Category.VIDEO))
        // none of ours listed: the standard ids, as before
        assertEquals("3000", onlyFilms.categoryIds(Category.AUDIO))
        assertNull(c.categoryIds(Category.ALL))
        // a film search asks the film range only, a series search the series one
        assertEquals("2000", c.categoryIds(Category.VIDEO, "movie"))
        assertEquals("5000", c.categoryIds(Category.VIDEO, "tvsearch"))
        assertEquals("2000,5000", TorznabCaps().categoryIds(Category.VIDEO))
    }

    @Test fun capsAreAskedOnceADayAndAgainAfterAnHourWhenMissing() = runTest {
        var now = 0L
        val cache = TorznabCapsCache { now }
        val (srv, seen) = server(caps) { rss(0, 0) }
        srv.use {
            val src = TorznabSource("J", srv.url("/api").toString(), "k", capsCache = cache)
            src.search(SearchQuery("a")).toList()
            src.search(SearchQuery("b")).toList()
            assertEquals(1, seen.count { it.url.queryParameter("t") == "caps" })
            now = TorznabCapsCache.KEEP_MS
            src.search(SearchQuery("c")).toList()
            assertEquals(2, seen.count { it.url.queryParameter("t") == "caps" })
        }
        val (srv2, seen2) = server(null) { rss(0, 0) }
        srv2.use {
            val src = TorznabSource("J", srv2.url("/api").toString(), "k", capsCache = cache)
            src.search(SearchQuery("a")).toList()
            src.search(SearchQuery("b")).toList()
            assertEquals(1, seen2.count { it.url.queryParameter("t") == "caps" })
            assertTrue("searched as before", seen2.any { it.url.queryParameter("t") == "search" && it.url.queryParameter("limit") == "100" })
            now += TorznabCapsCache.RETRY_MS
            src.search(SearchQuery("c")).toList()
            assertEquals(2, seen2.count { it.url.queryParameter("t") == "caps" })
        }
    }

    @Test fun anIdSearchSendsTheIndexersRequest() = runTest {
        val (srv, seen) = server(caps) { rss(0, 0) }
        srv.use {
            TorznabSource("J", srv.url("/api").toString(), "k", capsCache = TorznabCapsCache())
                .search(SearchQuery("Film", category = Category.VIDEO, ids = WorkIds(imdb = "tt0111161"), series = false)).toList()
            val r = seen.single { it.url.queryParameter("t") != "caps" }.url
            assertEquals("movie", r.queryParameter("t"))
            assertEquals("0111161", r.queryParameter("imdbid"))
            assertNull(r.queryParameter("q"))
            assertEquals("2000", r.queryParameter("cat"))
            assertEquals("k", r.queryParameter("apikey"))
        }
    }

    @Test fun anIdSearchIsAskedAgainByTheLiveSearch() = runTest {
        val (srv, seen) = server(caps) { rss(0, 3) }
        srv.use {
            val src = TorznabSource("J", srv.url("/api").toString(), "k", capsCache = TorznabCapsCache())
            val q = SearchQuery("Les Évadés", ids = WorkIds(imdb = "tt0111161"), series = false)
            var n = 0
            src.pager(q).next { n++ }
            // the live search asks the same source again with the same query
            src.pager(q).next { n++ }
            assertEquals(6, n)
            assertEquals(2, seen.count { it.url.queryParameter("t") == "movie" })
            assertEquals(1, seen.count { it.url.queryParameter("t") == "caps" })
        }
    }
}
