package fr.lillite.partage.search

import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.search.media.AniDbTitles
import fr.lillite.partage.search.media.AniListMangaDb
import fr.lillite.partage.search.media.AnimeOfflineDb
import fr.lillite.partage.search.media.DeezerDb
import fr.lillite.partage.search.media.GutendexDb
import fr.lillite.partage.search.media.ImdbAkas
import fr.lillite.partage.search.media.ImdbDataset
import fr.lillite.partage.search.media.ItunesDb
import fr.lillite.partage.search.media.JikanDb
import fr.lillite.partage.search.media.MangaDexDb
import fr.lillite.partage.search.media.MediaCatalog
import fr.lillite.partage.search.media.MediaSearch
import fr.lillite.partage.search.media.ShikimoriDb
import fr.lillite.partage.search.media.SimklDb
import fr.lillite.partage.search.media.TmdbDb
import fr.lillite.partage.search.media.TraktDb
import fr.lillite.partage.search.media.TvMazeDb
import fr.lillite.partage.search.media.TvdbDb
import fr.lillite.partage.search.media.WikidataDb
import fr.lillite.partage.search.media.WorkTitles
import fr.lillite.partage.search.media.obj
import fr.lillite.partage.search.media.parse
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

/** Cahier OE, lots C and D: every title of a work, and the new databases (answers recorded from each API's documented shape). */
class WorkTitlesDbsTest {
    private fun gz(s: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(s.toByteArray()) } }.toByteArray()

    // ---- OE-17 to OE-24: the titles each database gives ----

    @Test fun tvmazeAkas() {
        val t = TvMazeDb().parseAkas("""[{"name":"Le Trône de fer","country":{"name":"France","code":"FR","timezone":"Europe/Paris"}},
            {"name":"Juego de tronos","country":{"name":"Spain","code":"ES"}},{"name":"GoT","country":null}]""")
        assertEquals(listOf(LangTitle("Le Trône de fer", "fr", "TVmaze", region = true), LangTitle("Juego de tronos", "es", "TVmaze", region = true), LangTitle("GoT", null, "TVmaze")), t)
    }

    @Test fun tvmazeTitlesByNumberOrLookup() = runBlocking {
        MockWebServer().use { srv ->
            // no TVmaze number: the IMDb number is looked up first
            srv.enqueue(MockResponse.Builder().body("""{"id":82,"name":"Game of Thrones"}""").build())
            srv.enqueue(MockResponse.Builder().body("""[{"name":"Le Trône de fer","country":{"code":"FR"}}]""").build())
            srv.start()
            val db = TvMazeDb(Http.client, srv.url("").toString().trimEnd('/'))
            val t = db.titles(Work("Game of Thrones", WorkKind.SERIES, ids = WorkIds(imdb = "tt0944947")))
            assertEquals("Le Trône de fer", t.single().text)
            assertTrue(srv.takeRequest().url.toString().contains("/lookup/shows?imdb=tt0944947"))
            assertTrue(srv.takeRequest().url.toString().endsWith("/shows/82/akas"))
            // a film is not TVmaze's
            assertTrue(db.titles(Work("Inception", WorkKind.MOVIE, ids = WorkIds(imdb = "tt1375666"))).isEmpty())
        }
    }

    @Test fun tmdbAlternativeTitlesAndTranslations() {
        val db = TmdbDb("k")
        assertEquals(listOf(LangTitle("El origen", "es", "TMDB", region = true)),
            db.parseAlternative("""{"id":27205,"titles":[{"iso_3166_1":"ES","title":"El origen","type":""}]}"""),)
        assertEquals(listOf(LangTitle("Juego de tronos", "es", "TMDB", region = true)),
            db.parseAlternative("""{"id":1399,"results":[{"iso_3166_1":"ES","title":"Juego de tronos","type":""}]}"""),)
        assertEquals(listOf(LangTitle("Origine", "it", "TMDB"), LangTitle("Le Trône de fer", "fr", "TMDB")), db.parseTranslations("""{"id":1,"translations":[{"iso_3166_1":"IT","iso_639_1":"it","name":"Italiano","data":{"title":"Origine"}},
               {"iso_3166_1":"FR","iso_639_1":"fr","data":{"name":"Le Trône de fer"}},{"iso_639_1":"de","data":{"title":""}}]}"""))
    }

    @Test fun wikidataEveryLanguage() {
        val t = WikidataDb().parseAllTitles("""{"entities":{"Q25188":{"labels":{"fr":{"language":"fr","value":"Inception"},
            "ru":{"language":"ru","value":"Начало"},"ja":{"language":"ja","value":"インセプション"}},
            "aliases":{"es":[{"language":"es","value":"El origen"}]}}}}""")
        assertEquals(setOf("Inception", "Начало", "インセプション", "El origen"), t.map { it.text }.toSet())
        assertEquals("ru", t.first { it.text == "Начало" }.lang)
    }

    @Test fun wikidataFindsBooksAndGamesAndKeepsItsOwnLabel() {
        val json = """{"entities":{"Q1":{"id":"Q1","labels":{"en":{"value":"Portal"}},"claims":{"P1733":[{"mainsnak":{"datavalue":{"value":"400"}}}]}},
            "Q2":{"id":"Q2","labels":{"fr":{"value":"Les Misérables"}},"claims":{"P648":[{"mainsnak":{"datavalue":{"value":"OL1W"}}}]}},
            "Q3":{"id":"Q3","labels":{"ru":{"value":"Брат"}},"claims":{"P345":[{"mainsnak":{"datavalue":{"value":"tt0118767"}}}]}}}}"""
        val w = WikidataDb(language = "ru").parseEntities(json).associateBy { it.page }
        assertEquals(WorkKind.GAME, w["https://www.wikidata.org/wiki/Q1"]!!.kind)
        assertEquals(400, w["https://www.wikidata.org/wiki/Q1"]!!.ids.steam)
        assertEquals(WorkKind.BOOK, w["https://www.wikidata.org/wiki/Q2"]!!.kind)
        assertEquals("OL1W", w["https://www.wikidata.org/wiki/Q2"]!!.ids.openlibrary)
        assertEquals("Брат", w["https://www.wikidata.org/wiki/Q3"]!!.title)
        assertTrue(WorkKind.BOOK in WikidataDb().kinds && WorkKind.GAME in WikidataDb().kinds)
    }

    @Test fun wikidataSearchesSeveralLanguagesAndFullText() = runBlocking {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""{"entities":{"P345":{"labels":{"en":{"value":"IMDb ID"}}}}}""").build())
            srv.enqueue(MockResponse.Builder().body("""{"search":[{"id":"Q1"}]}""").build()) // fr
            srv.enqueue(MockResponse.Builder().body("""{"search":[{"id":"Q1"},{"id":"Q2"}]}""").build()) // en
            srv.enqueue(MockResponse.Builder().body("""{"query":{"search":[{"title":"Q3"}]}}""").build()) // full text
            srv.enqueue(MockResponse.Builder().body("""{"entities":{"Q3":{"id":"Q3","labels":{"en":{"value":"Brother"}},"claims":{"P345":[{"mainsnak":{"datavalue":{"value":"tt0118767"}}}]}}}}""").build())
            srv.start()
            val db = WikidataDb(Http.client, srv.url("/w/api.php").toString(), language = "fr-FR")
            assertEquals("Brother", db.search("brat").single().title)
            srv.takeRequest()
            assertTrue(srv.takeRequest().url.toString().contains("language=fr"))
            assertTrue(srv.takeRequest().url.toString().contains("language=en"))
            assertTrue(srv.takeRequest().url.toString().contains("list=search"))
            assertTrue(srv.takeRequest().url.toString().contains("ids=Q1%7CQ2%7CQ3"))
        }
    }

    @Test fun jikanTraktTvdbSimklTitles() {
        val j = JikanDb().parseTitles("""{"data":{"titles":[{"type":"Default","title":"Shingeki no Kyojin"},{"type":"Japanese","title":"進撃の巨人"},
            {"type":"French","title":"L'Attaque des Titans"},{"type":"Synonym","title":"AoT"}],"title_synonyms":["SnK"]}}""")
        assertEquals(listOf("x-jat", "ja", "fr", null, null), j.map { it.lang })
        assertEquals("SnK", j.last().text)
        assertEquals(listOf(LangTitle("Le Trône de fer", "fr", "Trakt", region = true)), TraktDb("x").parseAliases("""[{"title":"Le Trône de fer","country":"fr"}]"""))
        val tv = TvdbDb("k").parseExtended("""{"data":{"name":"Shingeki no Kyojin","originalLanguage":"jpn","aliases":[{"language":"fra","name":"L'Attaque des Titans"},{"language":"eng","name":"AoT"}]}}""")
        assertEquals(listOf("Shingeki no Kyojin", "L'Attaque des Titans", "AoT"), tv.map { it.text })
        assertEquals("fr", tv[1].lang)
        val simkl = SimklDb("x")
        val o = parse("""{"title":"Shingeki no Kyojin","title_romaji":"Shingeki no Kyojin","title_en":"Attack on Titan",
            "all_titles":["L'Attaque des Titans",{"title":"Атака титанов","lang":"ru"}]}""").obj()!!
        assertEquals(listOf("Shingeki no Kyojin", "Shingeki no Kyojin", "Attack on Titan", "L'Attaque des Titans", "Атака титанов"), simkl.allTitles(o).map { it.text })
    }

    @Test fun aniDbTitlesFromThePhone() = runBlocking {
        val xml = """<anime aid="9541">
<title xml:lang="x-jat" type="main">Shingeki no Kyojin</title>
<title xml:lang="fr" type="official">L&apos;Attaque des Titans</title>
</anime>
"""
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(Buffer().write(gz(xml))).build())
            srv.start()
            val db = AniDbTitles(Files.createTempDirectory("a").toFile(), Http.client, srv.url("/t.xml.gz").toString())
            val t = db.titles(Work("Attack on Titan", WorkKind.ANIME, ids = WorkIds(anidb = 9541)))
            assertEquals(listOf(LangTitle("Shingeki no Kyojin", "x-jat", "AniDB"), LangTitle("L'Attaque des Titans", "fr", "AniDB")), t)
            assertTrue(db.titles(Work("x", WorkKind.ANIME)).isEmpty())
            assertEquals(1, srv.requestCount)
        }
    }

    // ---- OE-16, OE-27: the collection ----

    @Test fun collectionGathersInParallelWithoutRepeatsAndKeepsAnswers() = runTest {
        var slowCalls = 0
        fun src(n: String, block: suspend () -> List<LangTitle>) = object : TitleSource {
            override val name = n
            override suspend fun titles(work: Work) = block()
        }
        val sources = listOf(
            src("A") { listOf(LangTitle("Le Trône de fer", "fr"), LangTitle("Game of Thrones", "en")) },
            src("B") { slowCalls++; delay(100); listOf(LangTitle("Juego de tronos", "es"), LangTitle("le trône de fer", "fr")) },
            src("C") { error("panne") },
            src("D") { delay(60_000); listOf(LangTitle("trop tard")) },
        )
        val wt = WorkTitles()
        val w = Work("Game of Thrones", WorkKind.SERIES, ids = WorkIds(tvmaze = 82))
        val steps = wt.collect(w, sources).toList()
        assertFalse(steps.first().done)
        val last = steps.last()
        assertTrue(last.done)
        assertEquals(listOf("Game of Thrones", "Le Trône de fer", "Juego de tronos"), last.titles.map { it.text })
        assertEquals(2, last.languages)
        assertEquals("panne", last.errors["C"])
        assertTrue(last.errors["D"]!!.contains("8 s"))
        // asked again within 24 hours: from the cache
        wt.collect(w, sources).toList()
        assertEquals(1, slowCalls)
        // no database: the titles of the card only, done at once
        assertTrue(wt.collect(w, emptyList()).toList().single().done)
    }

    // ---- OE-29 to OE-35: the new databases ----

    @Test fun itunesByKind() {
        val movies = ItunesDb(ItunesDb.Media.MOVIE).parseSearch("""{"resultCount":1,"results":[{"wrapperType":"track","kind":"feature-movie","trackId":400763833,
            "artistName":"Christopher Nolan","trackName":"Inception","trackViewUrl":"https://itunes.apple.com/fr/movie/inception/id400763833",
            "artworkUrl100":"https://is1-ssl.mzstatic.com/a.jpg","releaseDate":"2010-07-16T07:00:00Z","trackTimeMillis":8880000,"longDescription":"Rêves"}]}""")
        assertEquals("Inception", movies.single().title)
        assertEquals(2010, movies.single().year)
        assertEquals(400763833L, movies.single().ids.itunes)
        assertEquals(148, movies.single().runtime)
        assertEquals(setOf("iTunes"), movies.single().sources)
        val seasons = ItunesDb(ItunesDb.Media.SERIES).parseSearch("""{"results":[{"collectionId":1,"collectionName":"Game of Thrones, Season 1","releaseDate":"2011-04-17T07:00:00Z"},
            {"collectionId":2,"collectionName":"Game of Thrones, Saison 2","releaseDate":"2011-04-17T07:00:00Z"}]}""")
        assertEquals(listOf("Game of Thrones"), seasons.map { it.title })
        val album = ItunesDb(ItunesDb.Media.ALBUM).parseSearch("""{"results":[{"collectionId":3,"artistName":"Daft Punk","collectionName":"Discovery"}]}""").single()
        assertEquals("Daft Punk - Discovery", album.title)
        assertEquals(WorkKind.MUSIC, album.kind)
        assertEquals("FR", ItunesDb.country("fr-FR"))
        assertEquals("FR", ItunesDb.country("fr"))
        assertEquals("BE", ItunesDb.country("fr-BE"))
    }

    @Test fun mangaDexEveryLanguage() {
        val w = MangaDexDb().parseSearch("""{"data":[{"id":"801513ba-a712-498c-8f57-cae55b38cc92","type":"manga","attributes":{
            "title":{"en":"Berserk"},"altTitles":[{"ja":"ベルセルク"},{"ja-ro":"Beruseruku"},{"fr":"Berserk (fr)"}],"originalLanguage":"ja",
            "description":{"en":"Guts"},"year":1989,"links":{"al":"30002","mal":"2","kt":"40"}},
            "relationships":[{"type":"cover_art","attributes":{"fileName":"c.jpg"}}]}]}""").single()
        assertEquals("Berserk", w.title)
        assertEquals("ベルセルク", w.originalTitle)
        assertTrue(w.altTitles.containsAll(listOf("ベルセルク", "Beruseruku")))
        assertEquals(WorkIds(mangadex = "801513ba-a712-498c-8f57-cae55b38cc92", anilist = 30002, mal = 2, kitsu = 40), w.ids)
        assertEquals("https://uploads.mangadex.org/covers/801513ba-a712-498c-8f57-cae55b38cc92/c.jpg.256.jpg", w.poster)
        assertEquals(1989, w.year)
        assertEquals("ja", MangaDexDb().titlesOf(parse("""{"title":{"en":"A"},"altTitles":[{"ja":"B"}]}""").obj()).last().lang)
    }

    @Test fun aniListMangaShikimoriDeezerGutendex() {
        val m = AniListMangaDb().parseSearch("""{"data":{"Page":{"media":[{"id":30002,"idMal":2,"siteUrl":"https://anilist.co/manga/30002","format":"MANGA",
            "title":{"romaji":"Berserk","english":"Berserk","native":"ベルセルク"},"synonyms":["Kenpuu Denki Berserk"],"startDate":{"year":1989}}]}}}""").single()
        assertEquals(WorkKind.BOOK, m.kind)
        assertEquals(30002, m.ids.anilist)
        assertTrue("Kenpuu Denki Berserk" in m.altTitles)
        val s = ShikimoriDb().parseSearch("""{"data":{"animes":[{"id":"16498","malId":"16498","name":"Shingeki no Kyojin","russian":"Атака титанов",
            "english":"Attack on Titan","japanese":"進撃の巨人","synonyms":["AoT"],"episodes":25,"score":8.5,"url":"https://shikimori.one/animes/16498",
            "airedOn":{"year":2013},"poster":{"mainUrl":"https://shikimori.one/p.jpg"}}]}}""").single()
        assertEquals("Attack on Titan", s.title)
        assertTrue("Атака титанов" in s.altTitles)
        assertEquals(16498, s.ids.mal)
        assertEquals(2013, s.year)
        val d = DeezerDb().parseSearch("""{"data":[{"id":302127,"title":"Discovery","link":"https://www.deezer.com/album/302127","cover_medium":"https://e-cdns.dzcdn.net/c.jpg","artist":{"name":"Daft Punk"}}]}""").single()
        assertEquals("Daft Punk - Discovery", d.title)
        assertEquals("https://www.deezer.com/album/302127", d.page)
        val g = GutendexDb().parseSearch("""{"count":1,"results":[{"id":1184,"title":"Le comte de Monte-Cristo","authors":[{"name":"Dumas, Alexandre"}],
            "languages":["fr"],"formats":{"image/jpeg":"https://www.gutenberg.org/cache/epub/1184/pg1184.cover.medium.jpg"}}]}""").single()
        assertEquals("Alexandre Dumas", g.creator)
        assertEquals("https://www.gutenberg.org/ebooks/1184", g.page)
        assertTrue("Alexandre Dumas Le comte de Monte-Cristo" in g.altTitles)
    }

    @Test fun simklSearch() {
        val w = SimklDb("x").parseSearch("""[{"title":"Inception","year":2010,"endpoint_type":"movies","poster":"74/7415b","url":"/movies/53536/inception",
            "ids":{"simkl_id":53536,"slug":"inception","tmdb":"27205","imdb":"tt1375666"},"all_titles":["El origen"]},
            {"title":"Shingeki no Kyojin","title_en":"Attack on Titan","endpoint_type":"anime","ids":{"simkl_id":39687,"mal":"16498"}}]""")
        assertEquals(WorkKind.MOVIE, w[0].kind)
        assertEquals(WorkIds(simkl = 53536, tmdb = 27205, imdb = "tt1375666"), w[0].ids)
        assertEquals("https://simkl.com/movies/53536/inception", w[0].page)
        assertEquals("https://simkl.in/posters/74/7415b_m.jpg", w[0].poster)
        assertTrue("El origen" in w[0].altTitles)
        assertEquals("Attack on Titan", w[1].title)
        assertEquals(16498, w[1].ids.mal)
    }

    @Test fun simklTitlesOnlyForTheSameWork() = runBlocking {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""[{"title":"Other","ids":{"simkl_id":1}},{"title":"Inception","ids":{"simkl_id":53536,"imdb":"tt1375666"},"all_titles":["El origen"]}]""").build())
            srv.start()
            val db = SimklDb("id", Http.client, srv.url("").toString().trimEnd('/'))
            assertEquals(listOf("Inception", "El origen"), db.titles(Work("Inception", WorkKind.MOVIE, ids = WorkIds(imdb = "tt1375666"))).map { it.text })
            val r = srv.takeRequest()
            assertTrue(r.url.queryParameter("client_id") == "id" && r.url.queryParameter("extended") == "full")
            assertEquals("id", r.headers["simkl-api-key"])
            // no number to check against: nothing asked
            assertTrue(db.titles(Work("Inception", WorkKind.MOVIE)).isEmpty())
            assertEquals(1, srv.requestCount)
        }
    }

    // ---- OE-36, OE-25: files on the phone ----

    @Test fun animeOfflineDatabase() = runBlocking {
        val jsonl = """{"license":{"name":"ODbL-1.0"},"repository":"https://github.com/manami-project/anime-offline-database","lastUpdate":"2026-12-14"}
{"sources":["https://anidb.net/anime/9541","https://anilist.co/anime/16498","https://kitsu.app/anime/7442","https://myanimelist.net/anime/16498"],"title":"Shingeki no Kyojin","type":"TV","episodes":25,"status":"FINISHED","animeSeason":{"season":"SPRING","year":2013},"picture":"https://cdn.myanimelist.net/a.jpg","thumbnail":"https://cdn.myanimelist.net/t.jpg","synonyms":["Attack on Titan","L'Attaque des Titans","進撃の巨人"],"studios":[],"producers":[],"relatedAnime":[],"tags":[]}
{"sources":["https://myanimelist.net/anime/1"],"title":"Cowboy Bebop","type":"TV","episodes":26,"status":"FINISHED","animeSeason":{"season":"SPRING","year":1998},"picture":"x","thumbnail":"x","synonyms":[]}
"""
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(jsonl).build())
            srv.start()
            var clock = 5_000_000_000L
            val dir = Files.createTempDirectory("ao").toFile()
            val db = AnimeOfflineDb(dir, Http.client, srv.url("/db.jsonl").toString(), now = { clock })
            assertFalse(db.ready)
            assertTrue(db.search("titans").isEmpty())
            assertTrue(db.refresh())
            assertFalse(File(dir, "anime-offline-database.jsonl").exists())
            val w = db.search("attaque titans").single()
            assertEquals("Shingeki no Kyojin", w.title)
            assertEquals(WorkIds(mal = 16498, anilist = 16498, anidb = 9541, kitsu = 7442), w.ids)
            assertEquals(2013, w.year)
            assertEquals(25, w.episodes)
            assertEquals(4, db.titles(Work("x", WorkKind.ANIME, ids = WorkIds(anidb = 9541))).size)
            assertTrue(db.titles(Work("x", WorkKind.ANIME, ids = WorkIds(mal = 999))).isEmpty())
            assertNull(db.search("bebop").single().poster) // only https pictures
            clock += 24L * 3600 * 1000
            assertFalse(db.refresh())
            assertEquals(1, srv.requestCount)
        }
    }

    private fun tsv(vararg rows: String) = rows.joinToString("") { it.replace('|', '\t') + "\n" }

    @Test fun imdbTitlesInEveryLanguage() = runBlocking {
        // IMDb's files: tab-separated, « \N » for none (written here with « | » for the tabs)
        val basics = tsv(
            "tconst|titleType|primaryTitle|originalTitle|isAdult|startYear|endYear|runtimeMinutes|genres",
            """tt1375666|movie|Inception|Inception|0|2010|\N|148|Action""",
            """tt1480055|tvEpisode|Winter Is Coming|Winter Is Coming|0|2011|\N|62|Drama""",
        )
        val akas = tsv(
            "titleId|ordering|title|region|language|types|attributes|isOriginalTitle",
            """tt1375666|1|Inception|\N|\N|original|\N|1""",
            """tt1375666|2|El origen|ES|es|imdbDisplay|\N|0""",
            """tt1375666|3|Начало|RU|\N|imdbDisplay|\N|0""",
            """tt1375666|4|inception|US|\N|\N|\N|0""",
            """tt1480055|1|L'hiver vient|FR|\N|\N|\N|0""",
        )
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(Buffer().write(gz(basics))).build())
            srv.enqueue(MockResponse.Builder().body(Buffer().write(gz(akas))).build())
            srv.start()
            val dir = Files.createTempDirectory("ak").toFile()
            val imdb = ImdbDataset(dir, Http.client, srv.url("/b.tsv.gz").toString())
            val ak = ImdbAkas(dir, imdb, Http.client, srv.url("/a.tsv.gz").toString())
            assertFalse(ak.needsRefresh()) // IMDb's files first
            assertFalse(ak.refresh())
            assertTrue(imdb.refresh())
            assertTrue(ak.refresh())
            val t = ak.titles(Work("Inception", WorkKind.MOVIE, ids = WorkIds(imdb = "tt1375666")))
            assertEquals(listOf("Inception", "El origen", "Начало"), t.map { it.text })
            assertEquals(listOf(null, "es", "ru"), t.map { it.lang })
            // episodes are not kept
            assertTrue(ak.titles(Work("x", WorkKind.SERIES, ids = WorkIds(imdb = "tt1480055"))).isEmpty())
            assertFalse(File(dir, "title.akas.tsv.gz").exists())
            ak.delete()
            assertFalse(ak.ready)
        }
    }

    // ---- OE-38: another spelling when nothing is found ----

    @Test fun anotherSpellingWhenNothingIsFound() = runTest {
        val asked = ArrayList<String>()
        val db = object : MediaDb {
            override val name = "A"
            override val kinds = setOf(WorkKind.MOVIE)
            override suspend fun search(text: String): List<Work> { asked += text; return if (text == "Amelie") listOf(Work("Amélie", WorkKind.MOVIE, 2001)) else emptyList() }
        }
        val last = MediaSearch().search("Amélie", listOf(db)).toList().last()
        assertEquals("Amelie", last.retry)
        assertEquals("Amélie", last.works.single().title)
        assertEquals(listOf("Amélie", "Amelie"), asked)
        assertEquals(listOf("Voyage"), MediaSearch().retries("Le Voyage"))
        assertEquals(listOf("Mission Impossible", "Mission"), MediaSearch().retries("Mission: Impossible"))
        assertTrue(MediaSearch().retries("matrix").isEmpty())
    }

    // ---- OE-28, OE-29, OE-35, OE-36: the catalogue ----

    @Test fun catalogBuildsTheNewDatabases() {
        val dir = Files.createTempDirectory("c").toFile()
        val on = MediaCatalog.build(MediaCatalog.DEFAULT_ON, emptyMap(), dir, Http.client)
        assertEquals(ItunesDb.Media.entries.size, on.count { it is ItunesDb })
        assertEquals(on.size, on.map { it.name }.toSet().size) // one name each (the app keeps one object per name)
        assertTrue(on.any { it is WikidataDb } && on.any { it is MangaDexDb } && on.any { it is AniListMangaDb } && on.any { it is ShikimoriDb } &&
            on.any { it is DeezerDb } && on.any { it is GutendexDb })
        assertTrue(on.none { it is SimklDb })
        assertTrue(MediaCatalog.build(MediaCatalog.DEFAULT_ON, mapOf("simkl.clientId" to "x"), dir, Http.client).any { it is SimklDb })
        assertFalse("animeoffline" in MediaCatalog.DEFAULT_ON)
        assertFalse("imdbakas" in MediaCatalog.DEFAULT_ON)
        // the anime database only once it is on the phone
        assertTrue(MediaCatalog.build(setOf("animeoffline"), emptyMap(), dir, Http.client).isEmpty())
        // the databases that give titles: those that can, plus the extra ones, without repeats
        val wd = WikidataDb()
        val ts = MediaCatalog.titleSources(on, listOf(wd))
        assertEquals(ts.size, ts.map { it.name }.toSet().size)
        assertTrue(ts.any { it is TvMazeDb } && ts.any { it is AniDbTitles } && ts.any { it is JikanDb } && ts.any { it.name == "Wikidata" })
        // OE-37: Simkl's key screen links to the page where the key is made
        assertEquals("https://simkl.com/settings/developer/", MediaCatalog.info("simkl")!!.guide!!.links.single().second)
        assertTrue(MediaCatalog.info("animeoffline")!!.credit!!.contains("ODbL"))
    }
}
