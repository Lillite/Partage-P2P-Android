package fr.lillite.partage.search

import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.search.media.*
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
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class MediaDbsTest {
    @Test fun keylessDatabasesReadTheirAnswers() {
        val tvmaze = TvMazeDb().parseSearch("""[{"score":0.9,"show":{"id":82,"name":"Game of Thrones","type":"Scripted","language":"English",
            "premiered":"2011-04-17","summary":"<p>Seven noble families</p>","image":{"medium":"http://static.tvmaze.com/a.jpg"},
            "url":"https://www.tvmaze.com/shows/82","externals":{"tvrage":24493,"thetvdb":121361,"imdb":"tt0944947"}}}]""")
        assertEquals(WorkIds(imdb = "tt0944947", tvdb = 121361, tvmaze = 82), tvmaze[0].ids)
        assertEquals("Seven noble families", tvmaze[0].overview)
        assertEquals("https://static.tvmaze.com/a.jpg", tvmaze[0].poster)
        assertEquals(2011, tvmaze[0].year)

        val anilist = AniListDb().parseSearch("""{"data":{"Page":{"media":[{"id":16498,"idMal":16498,"siteUrl":"https://anilist.co/anime/16498",
            "title":{"romaji":"Shingeki no Kyojin","english":"Attack on Titan","native":"進撃の巨人"},"synonyms":["AoT","SnK"],
            "startDate":{"year":2013},"episodes":25,"description":"x","coverImage":{"medium":"https://s4.anilist.co/a.jpg"}}]}}}""")
        assertEquals("Attack on Titan", anilist[0].title)
        assertEquals("進撃の巨人", anilist[0].originalTitle)
        assertTrue("Shingeki no Kyojin" in anilist[0].altTitles && "SnK" in anilist[0].altTitles)
        assertEquals(16498, anilist[0].ids.mal)

        val kitsu = KitsuDb().parseSearch("""{"data":[{"id":"7442","type":"anime","attributes":{"slug":"attack-on-titan",
            "canonicalTitle":"Attack on Titan","titles":{"en":"Attack on Titan","en_jp":"Shingeki no Kyojin","ja_jp":"進撃の巨人"},
            "abbreviatedTitles":["SnK"],"startDate":"2013-04-07","episodeCount":25,"posterImage":{"small":"https://media.kitsu.app/p.jpg"}},
            "relationships":{"mappings":{"data":[{"type":"mappings","id":"1"},{"type":"mappings","id":"2"}]}}}],
            "included":[{"id":"1","type":"mappings","attributes":{"externalSite":"anidb","externalId":"9541"}},
                        {"id":"2","type":"mappings","attributes":{"externalSite":"myanimelist/anime","externalId":"16498"}}]}""")
        assertEquals(9541, kitsu[0].ids.anidb)
        assertEquals(16498, kitsu[0].ids.mal)
        assertEquals(25, kitsu[0].episodes)

        val jikan = JikanDb().parseSearch("""{"data":[{"mal_id":16498,"url":"https://myanimelist.net/anime/16498","title":"Shingeki no Kyojin",
            "title_english":"Attack on Titan","title_japanese":"進撃の巨人","title_synonyms":["AoT"],"titles":[{"type":"French","title":"L'Attaque des Titans"}],
            "episodes":25,"year":2013,"synopsis":"s","images":{"jpg":{"image_url":"https://cdn.myanimelist.net/a.jpg"}}}]}""")
        assertTrue("L'Attaque des Titans" in jikan[0].altTitles)
        assertEquals(16498, jikan[0].ids.mal)

        val mb = MusicBrainzDb().parseSearch("""{"release-groups":[{"id":"f5093c06-23e3-404f-aeaa-40f72885ee3a","title":"Discovery",
            "first-release-date":"2001-03-12","artist-credit":[{"name":"Daft Punk"}]}]}""")
        assertEquals("Daft Punk - Discovery", mb[0].title)
        assertEquals("Daft Punk", mb[0].creator)

        val books = GoogleBooksDb().parseSearch("""{"items":[{"volumeInfo":{"title":"Dune","authors":["Frank Herbert"],
            "publishedDate":"1965","imageLinks":{"thumbnail":"http://books.google.com/x"},"infoLink":"http://books.google.com/y"}}]}""")
        assertEquals(1965, books[0].year)
        assertEquals("https://books.google.com/x", books[0].poster)

        val ol = OpenLibraryDb().parseSearch("""{"docs":[{"key":"/works/OL893415W","title":"Dune","author_name":["Frank Herbert"],"first_publish_year":1965,"cover_i":11481354}]}""")
        assertEquals("https://openlibrary.org/works/OL893415W", ol[0].page)
    }

    @Test fun keyedDatabasesReadTheirAnswers() {
        val tmdb = TmdbDb("k").parseSearch("""{"results":[
            {"id":1399,"media_type":"tv","name":"Le Trône de fer","original_name":"Game of Thrones","first_air_date":"2011-04-17","original_language":"en","genre_ids":[18]},
            {"id":1429,"media_type":"tv","name":"L'Attaque des Titans","original_name":"進撃の巨人","first_air_date":"2013-04-07","original_language":"ja","genre_ids":[16,10759]},
            {"id":27205,"media_type":"movie","title":"Inception","original_title":"Inception","release_date":"2010-07-15"},
            {"id":6193,"media_type":"person","name":"Leonardo DiCaprio"}]}""")
        assertEquals(listOf(WorkKind.SERIES, WorkKind.ANIME, WorkKind.MOVIE), tmdb.map { it.kind })
        assertEquals("Game of Thrones", tmdb[0].originalTitle)
        assertNull(tmdb[2].originalTitle)

        val omdb = OmdbDb("k").parseSearch("""{"Search":[{"Title":"Inception","Year":"2010","imdbID":"tt1375666","Type":"movie","Poster":"N/A"},
            {"Title":"Breaking Bad","Year":"2008–2013","imdbID":"tt0903747","Type":"series","Poster":"https://m.media-amazon.com/a.jpg"},
            {"Title":"Inception: The Cobol Job","Year":"2010","imdbID":"tt5295894","Type":"game","Poster":"N/A"}],"Response":"True"}""")
        assertEquals(listOf("tt1375666", "tt0903747"), omdb.map { it.ids.imdb })
        assertEquals(2008, omdb[1].year)
        assertNull(omdb[0].poster)
        assertTrue(OmdbDb("k").parseSearch("""{"Response":"False","Error":"Movie not found!"}""").isEmpty())
        assertTrue(runCatching { OmdbDb("k").parseSearch("""{"Response":"False","Error":"Invalid API key!"}""") }.isFailure)

        val trakt = TraktDb("c").parseSearch("""[{"type":"movie","score":1,"movie":{"title":"Inception","year":2010,"ids":{"trakt":16662,"slug":"inception-2010","imdb":"tt1375666","tmdb":27205}}},
            {"type":"show","score":1,"show":{"title":"Breaking Bad","year":2008,"ids":{"trakt":1388,"slug":"breaking-bad","tvdb":81189,"imdb":"tt0903747","tmdb":1396}}}]""")
        assertEquals(WorkIds(imdb = "tt0903747", tmdb = 1396, tvdb = 81189, trakt = 1388), trakt[1].ids)
        assertEquals("https://trakt.tv/shows/breaking-bad", trakt[1].page)

        val mal = MalDb("c").parseSearch("""{"data":[{"node":{"id":16498,"title":"Shingeki no Kyojin","main_picture":{"medium":"https://cdn.myanimelist.net/a.jpg"},
            "alternative_titles":{"synonyms":["AoT"],"en":"Attack on Titan","ja":"進撃の巨人"},"start_date":"2013-04-07","num_episodes":25}}]}""")
        assertEquals("Attack on Titan", mal[0].title)

        val discogs = DiscogsDb("t").parseSearch("""{"results":[{"id":1,"title":"Daft Punk - Discovery","year":"2001","uri":"/master/1-Daft-Punk-Discovery","thumb":"https://i.discogs.com/a.jpg"}]}""")
        assertEquals("Daft Punk", discogs[0].creator)
        assertEquals("https://www.discogs.com/master/1-Daft-Punk-Discovery", discogs[0].page)

        val lastfm = LastFmDb("k").parseSearch("""{"results":{"albummatches":{"album":[{"name":"Discovery","artist":"Daft Punk","url":"https://www.last.fm/music/Daft+Punk/Discovery",
            "image":[{"#text":"https://lastfm.freetls.fastly.net/s.png","size":"small"},{"#text":"https://lastfm.freetls.fastly.net/l.png","size":"large"}],"mbid":"48117b82"}]}}}""")
        assertEquals("https://lastfm.freetls.fastly.net/l.png", lastfm[0].poster)

        val igdb = IgdbDb("c", "s").parseSearch("""[{"id":1942,"name":"The Witcher 3: Wild Hunt","first_release_date":1431993600,"cover":{"id":1,"image_id":"co1wyy"},
            "alternative_names":[{"id":1,"name":"Wiedźmin 3"}],"url":"https://www.igdb.com/games/the-witcher-3-wild-hunt"}]""")
        assertEquals(2015, igdb[0].year)
        assertEquals("https://images.igdb.com/igdb/image/upload/t_cover_small/co1wyy.jpg", igdb[0].poster)

        val rawg = RawgDb("k").parseSearch("""{"results":[{"id":3328,"slug":"the-witcher-3-wild-hunt","name":"The Witcher 3: Wild Hunt","released":"2015-05-18"}]}""")
        assertEquals("https://rawg.io/games/the-witcher-3-wild-hunt", rawg[0].page)

        val cv = ComicVineDb("k").parseSearch("""{"status_code":1,"results":[{"id":2127,"name":"Watchmen","start_year":"1986","deck":"<p>Who watches</p>",
            "publisher":{"name":"DC Comics"},"site_detail_url":"https://comicvine.gamespot.com/watchmen/4050-2127/","image":{"small_url":"https://comicvine.gamespot.com/a.jpg"}}]}""")
        assertEquals(1986, cv[0].year)
        assertEquals("Who watches", cv[0].overview)
        assertTrue(runCatching { ComicVineDb("k").parseSearch("""{"status_code":100,"error":"Invalid API Key","results":[]}""") }.isFailure)

        val tvdb = TvdbDb("k").parseSearch("""{"data":[{"tvdb_id":"121361","type":"series","name":"Game of Thrones","year":"2011","slug":"game-of-thrones",
            "translations":{"fra":"Le Trône de fer","eng":"Game of Thrones"},"remote_ids":[{"id":"tt0944947","type":2,"sourceName":"IMDB"},{"id":"1399","sourceName":"TheMovieDB.com"}]},
            {"tvdb_id":"1","type":"person","name":"x"}]}""")
        assertEquals(1, tvdb.size)
        assertEquals("Le Trône de fer", tvdb[0].title)
        assertEquals(WorkIds(imdb = "tt0944947", tmdb = 1399, tvdb = 121361), tvdb[0].ids)
    }

    @Test fun wikidataOnlyTrustsPropertiesWhoseNameMatches() {
        val wd = WikidataDb()
        val labels = """{"entities":{
            "P345":{"labels":{"en":{"value":"IMDb ID"}}},"P4947":{"labels":{"en":{"value":"TMDB movie ID"}}},
            "P4983":{"labels":{"en":{"value":"TMDB TV series ID"}}},"P4835":{"labels":{"en":{"value":"TheTVDB.com series ID"}}},
            "P8600":{"labels":{"en":{"value":"something else entirely"}}},"P5646":{"labels":{"en":{"value":"AniDB anime ID"}}},
            "P4086":{"labels":{"en":{"value":"MyAnimeList anime ID"}}},"P8729":{"labels":{"en":{"value":"AniList anime ID"}}},
            "P436":{"labels":{"en":{"value":"MusicBrainz release group ID"}}},"P4529":{"labels":{"en":{"value":"Douban film ID"}}}}}"""
        val ok = wd.checkProperties(labels)
        assertTrue("P345" in ok && "P4835" in ok && "P5646" in ok)
        assertFalse("P8600" in ok)

        fun claim(p: String, v: String) = """"$p":[{"mainsnak":{"datavalue":{"value":"$v"}}}]"""
        val items = wd.parseEntities("""{"entities":{"Q1":{"id":"Q1","labels":{"fr":{"value":"L'Attaque des Titans"},"ja":{"value":"進撃の巨人"}},
            "claims":{${claim("P5646", "9541")},${claim("P4086", "16498")},${claim("P8600", "999")},
              "P580":[{"mainsnak":{"datavalue":{"value":{"time":"+2013-04-07T00:00:00Z"}}}}]}},
            "Q2":{"id":"Q2","labels":{"fr":{"value":"Paris"}},"claims":{}}}}""", ok)
        assertEquals(1, items.size)
        assertEquals(WorkKind.ANIME, items[0].kind)
        assertEquals(WorkIds(anidb = 9541, mal = 16498), items[0].ids) // P8600 not trusted
        assertEquals(2013, items[0].year)
    }

    @Test fun cardsOfTheSameWorkBecomeOne() {
        val a = Work("Attack on Titan", WorkKind.ANIME, 2013, ids = WorkIds(mal = 16498, anilist = 16498), sources = setOf("AniList"))
        val b = Work("L'Attaque des Titans", WorkKind.ANIME, 2013, ids = WorkIds(mal = 16498, anidb = 9541), sources = setOf("Kitsu"))
        val c = Work("Inception", WorkKind.MOVIE, 2010, sources = setOf("X"))
        val d = Work("inception", WorkKind.MOVIE, 2010, ids = WorkIds(imdb = "tt1375666"), sources = setOf("Y"))
        val m = fr.lillite.partage.core.WorkMerger.merge(listOf(a, b, c, d))
        assertEquals(2, m.size)
        assertEquals(WorkIds(anilist = 16498, mal = 16498, anidb = 9541), m[0].ids)
        assertTrue("L'Attaque des Titans" in m[0].altTitles)
        assertEquals(setOf("AniList", "Kitsu"), m[0].sources)
        assertEquals("tt1375666", m[1].ids.imdb)
        val q = m[0].query(season = 2)
        assertEquals(2013, q.ids.year)
        assertEquals(2, q.season)
    }

    @Test fun searchGivesCardsAsDatabasesAnswerAndKeepsThem() = runTest {
        var calls = 0
        fun db(n: String, works: List<Work>, fail: Boolean = false) = object : MediaDb {
            override val name = n
            override val kinds = setOf(WorkKind.ANIME)
            override suspend fun search(text: String): List<Work> { calls++; if (fail) throw java.io.IOException("clé refusée"); return works }
        }
        val dbs = listOf(
            db("A", listOf(Work("Titans", WorkKind.ANIME, 2013, ids = WorkIds(mal = 1), sources = setOf("A")))),
            db("B", listOf(Work("Titans (fr)", WorkKind.ANIME, 2013, ids = WorkIds(mal = 1), sources = setOf("B")))),
            db("C", emptyList(), fail = true),
        )
        val ms = MediaSearch()
        val steps = ms.search("titans", dbs).toList()
        val last = steps.last()
        assertTrue(last.done)
        assertEquals(1, last.works.size)
        assertEquals(setOf("A", "B"), last.works[0].sources)
        assertEquals("clé refusée", last.errors["C"])
        assertEquals(3, calls)
        ms.search("Titans ", dbs).toList()
        assertEquals(4, calls) // A and B answered from the cache; C failed so it is asked again
        // a kind no database holds: nothing asked
        assertTrue(ms.search("x", dbs, WorkKind.MUSIC).toList().isEmpty())
    }

    @Test fun catalogNeverLinksOutsideTheDatabaseAndBuildsOnlyWithKeys() {
        for (i in MediaCatalog.ALL) {
            assertTrue(i.home, i.home.startsWith("https://"))
            if (i.needsKey) assertTrue("${i.id} sans aide", i.guide != null && i.guide!!.links.isNotEmpty())
            i.guide?.links?.forEach { (_, url) -> assertTrue(url, url.startsWith("https://")) }
        }
        val dir = Files.createTempDirectory("m").toFile()
        val none = MediaCatalog.build(MediaCatalog.DEFAULT_ON, emptyMap(), dir, Http.client)
        assertTrue(none.none { it is TmdbDb || it is IgdbDb || it is ImdbDataset })
        assertTrue(none.any { it is AniDbTitles } && none.any { it is TvMazeDb })
        val keyed = MediaCatalog.build(MediaCatalog.DEFAULT_ON, mapOf("tmdb.key" to "abc", "igdb.clientId" to "x"), dir, Http.client)
        assertTrue(keyed.any { it is TmdbDb })
        assertTrue(keyed.none { it is IgdbDb }) // the secret is missing
        assertFalse("imdbfiles" in MediaCatalog.DEFAULT_ON)
    }

    // ---- AniDB ----

    private val titlesXml = """<?xml version="1.0" encoding="UTF-8"?>
<animetitles>
<anime aid="9541">
<title xml:lang="x-jat" type="main">Shingeki no Kyojin</title>
<title xml:lang="en" type="official">Attack on Titan</title>
<title xml:lang="fr" type="official">L&apos;Attaque des Titans</title>
<title xml:lang="ja" type="official">進撃の巨人</title>
<title xml:lang="en" type="short">SnK</title>
</anime>
<anime aid="1">
<title xml:lang="x-jat" type="main">Seikai no Monshou</title>
<title xml:lang="en" type="official">Crest of the Stars</title>
</anime>
</animetitles>
"""

    private fun gz(s: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(s.toByteArray()) } }.toByteArray()

    @Test fun aniDbTitlesAreFetchedAtMostOnceADayAndSearchedOnThePhone() = runBlocking {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(Buffer().write(gz(titlesXml))).build())
            srv.enqueue(MockResponse.Builder().code(503).build())
            srv.start()
            var clock = 1_000_000_000_000L
            val dir = Files.createTempDirectory("anidb").toFile()
            val db = AniDbTitles(dir, Http.client, srv.url("/api/anime-titles.xml.gz").toString(), now = { clock })
            val found = db.search("attaque titans")
            assertEquals(1, found.size)
            assertEquals("L'Attaque des Titans", found[0].title)
            assertEquals("進撃の巨人", found[0].originalTitle)
            assertEquals(9541, found[0].ids.anidb)
            assertTrue("Shingeki no Kyojin" in found[0].altTitles)
            assertEquals("Crest of the Stars", db.search("seikai").single().title)
            // a day later: still the same file, nothing asked
            clock += 24L * 3600 * 1000
            db.search("kyojin")
            assertEquals(1, srv.requestCount)
            // past 36 hours: one new fetch; it fails, the old copy stays, and no new try for 24 hours
            clock += 13L * 3600 * 1000
            assertEquals(1, db.search("kyojin").size)
            assertEquals(2, srv.requestCount)
            clock += 3600 * 1000
            db.search("kyojin")
            assertEquals(2, srv.requestCount)
            assertTrue(srv.takeRequest().headers["User-Agent"]!!.startsWith("PartageP2P"))
        }
    }

    /** The day's only try: a search given up while the file arrives leaves it to the next one. */
    @Test fun aniDbTitlesOutliveTheSearchThatAskedForThem() = runBlocking {
        MockWebServer().use { srv ->
            val body = Buffer().write(gz(titlesXml))
            srv.enqueue(MockResponse.Builder().body(body).throttleBody(body.size / 3, 400, java.util.concurrent.TimeUnit.MILLISECONDS).build())
            srv.start()
            val db = AniDbTitles(Files.createTempDirectory("anidb").toFile(), Http.client, srv.url("/t.xml.gz").toString())
            assertEquals(null, kotlinx.coroutines.withTimeoutOrNull(300) { db.search("seikai") })
            assertEquals("Crest of the Stars", db.search("seikai").single().title)
            assertEquals(1, srv.requestCount)
        }
    }

    /** A slow update holds back the search that began it at most, never the next ones: the old copy answers. */
    @Test fun aniDbOldCopyAnswersDuringASlowUpdate() = runBlocking {
        MockWebServer().use { srv ->
            val body = Buffer().write(gz(titlesXml))
            srv.enqueue(MockResponse.Builder().body(body.copy()).build())
            srv.enqueue(MockResponse.Builder().body(body).throttleBody(body.size / 4, 2, java.util.concurrent.TimeUnit.SECONDS).build())
            srv.start()
            var clock = System.currentTimeMillis()
            val db = AniDbTitles(Files.createTempDirectory("anidb").toFile(), Http.client, srv.url("/t.xml.gz").toString(), now = { clock })
            db.search("seikai")
            clock += 37L * 3600 * 1000
            assertEquals(null, kotlinx.coroutines.withTimeoutOrNull(300) { db.search("seikai") })
            assertEquals("Crest of the Stars", kotlinx.coroutines.withTimeout(1_000) { db.search("seikai") }.single().title)
            assertEquals(2, srv.requestCount)
        }
    }

    @Test fun aniDbTitleEntitiesAreRead() {
        val list = AniDbTitles.parseTitles(titlesXml)
        assertEquals(listOf(9541, 1), list.map { it.aid })
        assertEquals("L'Attaque des Titans", list[0].titles.first { it.lang == "fr" }.text)
        assertEquals("a&b é", AniDbTitles.unescape("a&amp;b &#233;"))
    }

    /** A fake AniDB that checks what the app sends, answers like the real one, and records when. */
    private class FakeAniDb(val apiKey: String?, val clock: () -> Long) : AniDbUdp.Transport {
        val sent = ArrayList<Pair<Long, String>>()
        private var key: SecretKeySpec? = null
        var fileReply = "220 FILE\n312498|9541|150000|7172|Shingeki no Kyojin|Attack on Titan|01|To You, in 2000 Years|HorribleSubs"
        override fun send(data: ByteArray) {
            val text = key?.let { String(Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, it) }.doFinal(data)) } ?: String(data)
            sent += clock() to text
            val reply = when {
                text.startsWith("ENCRYPT") -> "209 SALT1 ENCRYPTION ENABLED"
                text.startsWith("AUTH") -> if ("client=partagep2p" in text && "protover=3" in text) "200 SESS1 LOGIN ACCEPTED" else "503 CLIENT VERSION OUTDATED"
                text.startsWith("FILE") -> if ("s=SESS1" in text) fileReply else "501 LOGIN FIRST"
                text.startsWith("LOGOUT") -> "203 LOGGED OUT"
                else -> "598 UNKNOWN COMMAND"
            }
            val tag = Regex("tag=(\\w+)").find(text)?.groupValues?.get(1)
            // a late answer to an older message first: the app must not take it for the new one
            val stale = if (lateAnswer) "x0 220 FILE\n1|2|3|4|faux|||01||" else null
            val full = (if (tag != null) "$tag " else "") + reply
            val k = key
            fun pack(r: String) = if (k != null) Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, k) }.doFinal(r.toByteArray()) else r.toByteArray()
            queue.clear(); stale?.let { queue += pack(it) }; queue += pack(full)
            if (text.startsWith("ENCRYPT") && apiKey != null)
                key = SecretKeySpec(java.security.MessageDigest.getInstance("MD5").digest((apiKey + "SALT1").toByteArray()), "AES")
        }
        override fun receive(timeoutMs: Int): ByteArray? = queue.removeFirstOrNull()
        private val queue = ArrayDeque<ByteArray>()
        var lateAnswer = false
    }

    @Test fun aniDbIdentifiesAFileEncryptedPacedAndOnlyOnce() = runBlocking {
        var clock = 1_000_000L
        val fake = FakeAniDb("apikey", { clock })
        val cache = File(Files.createTempDirectory("anidb").toFile(), "fichiers.tsv")
        fun udp() = AniDbUdp("utilisateur", "mot&passe", "apikey", cache = cache, transport = fake, now = { clock }, sleep = { clock += it })
        val a = udp()
        val r = a.identify("A".repeat(32), 367_001_600L) as AniDbUdp.Result.Found
        assertEquals(9541, r.file.aid)
        assertEquals("01", r.file.episode)
        assertEquals("HorribleSubs", r.file.group)
        assertEquals(listOf("ENCRYPT", "AUTH", "FILE"), fake.sent.map { it.second.substringBefore(' ') })
        assertTrue("pass=mot&amp;passe" in fake.sent[1].second)
        assertTrue("ed2k=${"a".repeat(32)}" in fake.sent[2].second && "fmask=7000000000&amask=00A0C080" in fake.sent[2].second)
        assertTrue(fake.sent.all { "tag=p" in it.second })
        // never less than 2 s between two packets
        fake.sent.zipWithNext().forEach { (x, y) -> assertTrue(y.first - x.first >= 2_000) }
        // the same file again, even from a new session of the app: from the phone, nothing sent
        udp().identify("a".repeat(32), 367_001_600L)
        assertEquals(3, fake.sent.size)
        // a late answer to an earlier message is not taken for the new one
        fake.lateAnswer = true
        fake.fileReply = "320 NO SUCH FILE"
        assertEquals(AniDbUdp.Result.Unknown, a.identify("b".repeat(32), 1L))
        fake.lateAnswer = false
        a.logout()
        assertEquals("LOGOUT", fake.sent.last().second.substringBefore(' '))
    }

    @Test fun aniDbBackOffStopsAllRequests() = runBlocking {
        var clock = 1_000_000L
        val fake = FakeAniDb(null, { clock })
        fake.fileReply = "555 BANNED\nflood"
        val cacheFile = File(Files.createTempDirectory("anidb").toFile(), "f.tsv")
        val a = AniDbUdp("u", "p", null, cache = cacheFile, transport = fake, now = { clock }, sleep = { clock += it })
        assertTrue(runCatching { a.identify("c".repeat(32), 2L) }.isFailure)
        val before = fake.sent.size
        assertTrue(runCatching { a.identify("d".repeat(32), 3L) }.exceptionOrNull()!!.message!!.contains("pause"))
        assertEquals(before, fake.sent.size) // nothing sent during the pause
        // A new session (new account details, app restarted) keeps the pause too.
        val again = AniDbUdp("u2", "p", null, cache = cacheFile, transport = fake, now = { clock }, sleep = { clock += it })
        assertTrue(runCatching { again.identify("e".repeat(32), 4L) }.exceptionOrNull()!!.message!!.contains("pause"))
        assertEquals(before, fake.sent.size)
        clock += 31L * 60 * 1000
        fake.fileReply = "320 NO SUCH FILE"
        assertEquals(AniDbUdp.Result.Unknown, a.identify("d".repeat(32), 3L))
    }

    // ---- IMDb files ----

    @Test fun imdbFilesAreShrunkAndSearchedOnThePhone() = runBlocking {
        val tsv = "tconst\ttitleType\tprimaryTitle\toriginalTitle\tisAdult\tstartYear\tendYear\truntimeMinutes\tgenres\n" +
            "tt1375666\tmovie\tInception\tInception\t0\t2010\t\\N\t148\tAction\n" +
            "tt0944947\ttvSeries\tGame of Thrones\tGame of Thrones\t0\t2011\t2019\t57\tDrama\n" +
            "tt1480055\ttvEpisode\tWinter Is Coming\tWinter Is Coming\t0\t2011\t\\N\t62\tDrama\n" +
            "tt0211915\tmovie\tAmélie\tLe fabuleux destin d'Amélie Poulain\t0\t2001\t\\N\t122\tComedy\n"
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(Buffer().write(gz(tsv))).build())
            srv.start()
            var clock = 5_000_000_000L
            val dir = Files.createTempDirectory("imdb").toFile()
            val db = ImdbDataset(dir, Http.client, srv.url("/title.basics.tsv.gz").toString(), now = { clock })
            assertFalse(db.ready)
            assertTrue(db.search("inception").isEmpty())
            assertTrue(db.refresh())
            assertTrue(db.ready)
            assertFalse(File(dir, "title.basics.tsv.gz").exists()) // the big file is not kept
            assertEquals("tt1375666", db.search("inception").single().ids.imdb)
            assertTrue(db.search("winter coming").isEmpty()) // episodes are left out
            val amelie = db.search("fabuleux destin").single()
            assertEquals("Amélie", amelie.title)
            assertEquals(2001, amelie.year)
            assertEquals(WorkKind.SERIES, db.search("thrones").single().kind)
            clock += 24L * 3600 * 1000
            assertFalse(db.refresh()) // a week at most
            assertEquals(1, srv.requestCount)
        }
    }
}
