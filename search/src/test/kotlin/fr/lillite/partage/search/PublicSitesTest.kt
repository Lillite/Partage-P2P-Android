package fr.lillite.partage.search

import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.trackers.Anilibria
import fr.lillite.partage.search.trackers.DivxTotal
import fr.lillite.partage.search.trackers.DonTorrent
import fr.lillite.partage.search.trackers.EpubLibre
import fr.lillite.partage.search.trackers.NativeTracker
import fr.lillite.partage.search.trackers.NativeTrackers
import fr.lillite.partage.search.trackers.PublicSite
import fr.lillite.partage.search.trackers.TamilMv
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

/**
 * RS-151, RS-153, RS-154, RS-160: the public sites coded in the app, on pages cut down from the
 * ones captured on 2 January 2027 (same tags, classes and links; works and hashes invented).
 */
class PublicSitesTest {
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())

    /** [pages]: the answer to each address (path and query), « POST » with its form after a space. */
    private suspend fun site(t: NativeTracker, pages: (String, String) -> Map<String, String>, test: suspend (NativeTracker.Ctx, String) -> Unit) {
        MockWebServer().use { srv ->
            var answers = emptyMap<String, String>()
            srv.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val key = request.target + if (request.method == "POST") " " + request.body!!.utf8() else ""
                    asked += key
                    return answers[key]?.let { MockResponse.Builder().body(it).build() } ?: MockResponse.Builder().code(404).build()
                }
            }
            srv.start()
            val base = srv.url("/").toString()
            answers = pages(base, srv.hostName)
            test(NativeTracker.Ctx(t, base, t.defaultConfig().mapValues { it.value?.toString().orEmpty() }, Http.client, object : DownloadSource {}), base)
        }
    }

    private suspend fun walk(t: NativeTracker, ctx: NativeTracker.Ctx, words: String): List<List<SearchHit>> {
        val pager = t.pager(ctx, SearchQuery(words))!!
        val out = ArrayList<List<SearchHit>>()
        do {
            val got = ArrayList<SearchHit>()
            val more = pager.next { got += it }
            out += got
        } while (more && out.size < 10)
        return out
    }

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())

    // ---- DivxTotal ----

    private fun dxRow(url: String, title: String, date: String, size: String) =
        """<tr><td class=text-left><a href="$url" title="$title">$title</a></td><td class=text-left><a href="/category/x/">X</a></td><td class=text-left>$date</td><td class=text-left>
            $size </td></tr>"""

    private fun dxTable(rows: String, pages: String = "") =
        """<div class="table-responsive table-archive"><table class=table><thead><th>Nombre</th><th>Categoría</th><th>Fecha</th><th>Tamaño</th></thead><tbody>$rows</tbody></table></div>$pages"""

    private fun dxEpisode(base: String, name: String, quality: String, file: String) =
        """<tr><td><div class=ep-title-cell><a class="linktorrent ep-link" data-src="x" href="https://court.invalid/s.php?i=1">$name</a></div></td>
            <td><span class="q-badge q-1080">$quality</span></td><td><a class="linktorrent dl-btn" href="https://court.invalid/s.php?i=1">Descargar</a></td>
            <td class=opcion2_td><a class="opcion_2 dl-btn" href="${base}download_tt.php?u=${b64(file)}"></a></td></tr>"""

    @Test fun divxTotalGivesFilmsAndEachEpisode() = runTest {
        site(DivxTotal, { base, _ ->
            mapOf(
                "/page/1/?s=valle+azul" to dxTable(
                    dxRow("${base}peliculas-hd/valle-azul/", "Valle Azul", "18-01-2022", "N/A") +
                        dxRow("${base}peliculas/valle-azul/", "Valle Azul", "29-10-2016", "0.69 GB") +
                        dxRow("${base}peliculas/otra/", "Otra cosa", "29-10-2016", "N/A") +
                        dxRow("${base}series/el-valle/", "El valle", "21-12-2026", "N/A"),
                    "<ul class=pagination><li class=active><a href='#'>1</a></li><li><a href='${base}page/2/?s=valle+azul'>2</a></li></ul>",
                ),
                "/page/2/?s=valle+azul" to dxTable(dxRow("${base}peliculas/valle-dos/", "Válle dos", "01-02-2020", "1.5 GB")),
                "/series/el-valle/" to "<table class=series-eps-table><thead><tr><th>Capítulo</th></tr></thead><tbody>" +
                    dxEpisode(base, "El valle 1x02", "HDTV 1080p", "${base}wp-content/uploads/2026/12/el-valle-1x02-1080p.torrent") +
                    dxEpisode(base, "El valle 1x01", "HDTV 720p", "https://ailleurs.invalid/el-valle.torrent") + "</tbody></table>",
                "/peliculas/valle-azul/" to """<table class=rwd-table></table><div id=opcion2_th><a class=opcion_2 href="${base}download_tt.php?u=${b64("${base}wp-content/uploads/2016/10/Valle-(A).torrent")}">Descargar</a></div>""",
            )
        }) { ctx, base ->
            val pages = walk(DivxTotal, ctx, "valle azul")
            assertEquals(
                // the unrelated work is left out; the section gives the quality
                listOf("Valle Azul [HD]", "Valle Azul", "El valle 1x02 [HDTV 1080p]", "El valle 1x01 [HDTV 720p]"),
                pages[0].map { it.title },
            )
            assertEquals(listOf("Válle dos"), pages[1].map { it.title })
            assertEquals(2, pages.size)
            assertEquals(PublicSources.parseSize("0.69 GB"), pages[0][1].size)
            assertEquals(0L, pages[0][0].size)
            assertTrue(pages[0][0].published != null)
            // an episode's link is its .torrent when it is on the site, else the site's own button
            assertEquals("${base}wp-content/uploads/2026/12/el-valle-1x02-1080p.torrent", pages[0][2].link)
            assertTrue(pages[0][3].link.startsWith("${base}download_tt.php?u="))
            // a film's .torrent is read on its page, at the download
            assertEquals("${base}wp-content/uploads/2016/10/Valle-(A).torrent", DivxTotal.resolveDownload(ctx, pages[0][1].link))
        }
    }

    @Test fun divxTotalNewsKeepEachEpisode() = runTest {
        site(DivxTotal, { base, _ ->
            mapOf(
                "/peliculas/" to dxTable(dxRow("${base}peliculas/luna/", "Luna (2026)", "11-11-2026", "N/A")),
                "/series/" to """<div class="col-lg-3 serie-card"><p class=secconimagen><a href="${base}series/faro/"><img></a></p>
                    <p class=seccontnom><a href='${base}series/faro/' title="Faro" rel=bookmark>Faro 1x02 </a></p><p class=seccontfetam>21-12-2026</p></div>""",
                "/series/faro/" to "<table class=series-eps-table><tbody>" + dxEpisode(base, "Faro 1x03", "HDTV", "${base}a/faro-1x03.torrent") +
                    dxEpisode(base, "Faro 1x2", "HDTV", "${base}a/faro-1x02.torrent") + "</tbody></table>",
            )
        }) { ctx, base ->
            val hits = DivxTotal.search(ctx, SearchQuery.RECENT, 0)
            assertEquals(listOf("Luna (2026)", "Faro 1x02"), hits.map { it.title })
            assertEquals("${base}series/faro/#1x02", hits[1].link)
            assertEquals("${base}series/faro/", hits[1].pageUrl)
            // the episode of the news, not the newest one on the page
            assertEquals("${base}a/faro-1x02.torrent", DivxTotal.resolveDownload(ctx, hits[1].link))
            try {
                DivxTotal.resolveDownload(ctx, "${base}series/faro/#9x99")
                fail()
            } catch (_: IllegalStateException) { }
        }
    }

    // ---- ePubLibre ----

    @Test fun epubLibreListsBooksAndReadsTheMagnetOfOne() = runTest {
        val magnet = "magnet:?xt=urn:btih:${"A1".repeat(20)}&dn=EPL_El_libro"
        site(EpubLibre, { base, _ ->
            val book = """<div class="span2"><div class="borde-catalogo"><a id="stk" href="${base}libro/detalle/77" class="negrita popover-libro" title="El libro: uno" data-content='<div></div>'>
                <div class="texto-portada"><h2>Ana Pérez<br></h2><h1>El libro: uno</h1></div></a></div></div>"""
            mapOf(
                "/catalogo/index/0/nuevo/todos/sin/todos/el%20libro/ajax" to "<div id=contenido>Se han encontrado 19 libros en la web $book</div>",
                "/catalogo/index/18/nuevo/todos/sin/todos/el%20libro/ajax" to "<div id=contenido></div>",
                "/catalogo/index/0/nuevo/novedades/sin/todos" to "<div id=contenido>$book</div>",
                "/libro/detalle/77" to """<a href="${magnet.replace("&", "&amp;")}" id="en_desc" class="btn">Descargar (magnet link)</a>""",
            )
        }) { ctx, base ->
            val hit = EpubLibre.search(ctx, SearchQuery("el libro"), 0).single()
            assertEquals("El libro: uno - Ana Pérez [epub]", hit.title)
            assertEquals("${base}libro/detalle/77", hit.link)
            assertEquals(magnet, EpubLibre.resolveDownload(ctx, hit.link))
            assertTrue(EpubLibre.search(ctx, SearchQuery("el libro"), 1).isEmpty())
            assertEquals(hit.title, EpubLibre.search(ctx, SearchQuery.RECENT, 0).single().title)
        }
    }

    // ---- AniLibria ----

    private fun aniTorrent(hash: String, label: String) = """{"id":1,"hash":"$hash","size":1510954817,"label":"$label",
        "magnet":"magnet:?xt=urn:btih:$hash&dn=x&xl=1510954817&tr=http://tr.invalid/announce","seeders":9,"leechers":2,"created_at":"2019-02-13T10:49:00+00:00",
        "updated_at":"2026-02-13T10:49:00+00:00","release":{"id":5,"name":{"main":"Синяя долина","english":"Blue Valley","alternative":null},"alias":"blue-valley"}}"""

    @Test fun aniLibriaGivesTheTorrentsOfEachRelease() = runTest {
        site(Anilibria, { base, _ ->
            mapOf(
                "/api/v1/app/search/releases?query=valley" to """[{"id":5,"name":{"main":"Синяя долина"}},{"id":6,"name":{"main":"Б"}},{"id":7},{"id":8}]""",
                "/api/v1/anime/torrents/release/5" to "[${aniTorrent("a".repeat(40), "Blue Valley [1080p][1-12]")},${aniTorrent("b".repeat(40), "Blue Valley [720p][1-12]")}]",
                "/api/v1/anime/torrents/release/7" to "[]",
                "/api/v1/anime/torrents/release/8" to "[${aniTorrent("c".repeat(40), "Valley 2")}]",
                "/api/v1/anime/torrents?limit=50&page=1" to """{"data":[${aniTorrent("d".repeat(40), "New [1]")}],"meta":{}}""",
            )
        }) { ctx, base ->
            val pages = walk(Anilibria, ctx, "valley")
            // release 6 does not answer and 7 is empty: the others are still there, and the fourth on the next page
            assertEquals(listOf(2, 1), pages.map { it.size })
            val h = pages[0][0]
            assertEquals("Синяя долина / Blue Valley [1080p][1-12]", h.title)
            assertEquals(1510954817L, h.size)
            assertEquals(9, h.completeSources)
            assertEquals(11, h.sources)
            assertEquals("${base}anime/releases/release/blue-valley", h.pageUrl)
            assertTrue(h.link.startsWith("magnet:") && h.id != null && h.published != null)
            assertEquals("Синяя долина / New [1]", Anilibria.search(ctx, SearchQuery.RECENT, 0).single().title)
        }
    }

    // ---- TamilMV ----

    private fun mvTopic(vararg hashes: String) = "<time datetime='2026-12-30T18:41:45Z'>Dec 30</time>" + hashes.joinToString("") {
        """<strong>Film :</strong><a data-fileext="torrent" href="https://x.invalid/attachment.php?id=1">www.1TamilMV.ch - Film $it.mkv.torrent</a>
            <a class="skyblue-button" href="magnet:?xt=urn:btih:${it.repeat(40)}&amp;xt=urn:btmh:1220${"0".repeat(64)}&amp;dn=www.1TamilMV.ch%20-%20Film%20%282026%29%20$it.mkv&amp;xl=2017854772&amp;tr=udp%3A%2F%2Ft.invalid%3A1%2Fannounce">MAGNET</a>
            <a class="download-button" href="https://court.invalid/l/1">DIRECT LINK</a>"""
    }

    @Test fun tamilMvGivesEveryVersionOfATopic() = runTest {
        site(TamilMv, { _, _ ->
            mapOf(
                "/search/api/search.php?q=film&page=1&per_page=20&sort=newest" to """{"results":[{"tid":10,"title":"Film &amp; (2026)","date":1700762858},{"tid":11,"title":"B","date":1700762858}]}""",
                "/search/api/search.php?q=film&page=2&per_page=20&sort=newest" to """{"results":[]}""",
                "/index.php?/forums/topic/10-0/" to mvTopic("a", "b"),
                "/index.php?/forums/topic/11-0/" to mvTopic("c"),
            )
        }) { ctx, _ ->
            val hits = walk(TamilMv, ctx, "film").flatten()
            assertEquals(listOf("Film (2026) a.mkv", "Film (2026) b.mkv", "Film (2026) c.mkv"), hits.map { it.title })
            assertEquals(2017854772L, hits[0].size)
            assertEquals(1700762858000L, hits[0].published)
            assertTrue(hits.all { it.id != null })
        }
    }

    @Test fun tamilMvNewsOpenTheNewestTopicsOnceEach() = runTest {
        // more topics than one pass opens, a link to another site, and after the releases the members' posts
        val ids = (100..109).toList()
        val posts = (900..930).joinToString("") { """<a href="/index.php?/forums/topic/$it-post/">x</a>""" }
        val older = (1..20).joinToString("") { """<a href="/index.php?/forums/topic/$it-old/">x</a>""" }
        site(TamilMv, { base, _ ->
            mapOf("/" to ids.joinToString("") { """<a href="${base}index.php?/forums/topic/$it-film/">[1080p]</a>""" } + """<a href="https://ailleurs.invalid/index.php?/forums/topic/999-x/">x</a>""" + older + posts) +
                ids.associate { "/index.php?/forums/topic/$it-film/" to mvTopic((it - 100).toString()) }
        }) { ctx, _ ->
            val first = TamilMv.search(ctx, SearchQuery.RECENT, 0)
            assertEquals((9 downTo 4).map { "Film (2026) $it.mkv" }, first.map { it.title })
            val second = TamilMv.search(ctx, SearchQuery.RECENT, 0)
            assertEquals((9 downTo 0).map { "Film (2026) $it.mkv" }, second.map { it.title })
            assertEquals(ids.toSet(), asked.mapNotNull { Regex("topic/(\\d+)-film").find(it)?.groupValues?.get(1)?.toInt() }.toSet())
            assertEquals(12, asked.count { "/forums/topic/" in it }) // six a pass, none twice
            assertTrue(asked.none { "-post/" in it })
            assertEquals(java.time.Instant.parse("2026-12-30T18:41:45Z").toEpochMilli(), first[0].published)
        }
    }

    // ---- DonTorrent ----

    @Test fun donTorrentSearchesAndNeverDownloadsByItself() = runTest {
        site(DonTorrent, { _, _ ->
            val r = { href: String, t: String, f: String ->
                """<li class="search-result"><span class="search-result-content"><a href="$href" class="search-result-link">$t</a><span class="search-result-format">$f</span></span><span class="badge">Película</span></li>"""
            }
            mapOf(
                "/buscar valor=valle&Buscar=Buscar" to "<ul>" + r("/pelicula/59/Valle", "<span>Valle</span>.", "(HDRip)") + r("/pelicula/60/Valle-4K", "<span>Valle</span> [4K]", "(4K)") + "</ul>",
                "/buscar valor=valle&Buscar=Buscar&p=2" to "<ul>" + r("/serie/1/2/Valle", "Valle", "") + "</ul>",
            )
        }) { ctx, base ->
            val hits = DonTorrent.search(ctx, SearchQuery("valle"), 0)
            assertEquals(listOf("Valle [HDRip]", "Valle [4K]"), hits.map { it.title })
            assertEquals("${base}pelicula/59/Valle", hits[0].pageUrl)
            assertEquals(listOf("Valle"), DonTorrent.search(ctx, SearchQuery("valle"), 1).map { it.title })
            val before = asked.size
            try {
                DonTorrent.resolveDownload(ctx, hits[0].link)
                fail()
            } catch (e: IllegalStateException) {
                assertTrue(e.message!!.contains("Descargar"))
            }
            assertEquals(before, asked.size) // RS-166: the site's check is not even asked for
        }
    }

    @Test fun donTorrentNews() = runTest {
        site(DonTorrent, { _, _ ->
            mapOf(
                "/ultimos" to """<div class="seccion" id="ultimos_torrents"><div><div class="h5 text-dark">PELÍCULAS:</div><span class="text-muted">2027-01-01</span> <a href='pelicula/31/Luna' class="text-primary">Luna</a> <span class="text-muted">(DVDRip)</span><br>
                    <div class="h5 text-dark">SERIES:</div><span class="text-muted">2027-01-01</span> <a href='serie/5/6/Faro-3' class="text-primary">Faro - 3ª Temporada: 3x03</a><br><span class="text-muted">2026-12-31</span> <a href='serie/5/6/Faro-3' class="text-primary">Faro - 3ª Temporada: 3x02</a><br></div></div>
                    <a href="/peliculas">Películas</a>""",
            )
        }) { ctx, base ->
            val hits = DonTorrent.search(ctx, SearchQuery.RECENT, 0)
            assertEquals(listOf("Luna [DVDRip]", "Faro - 3ª Temporada: 3x03", "Faro - 3ª Temporada: 3x02"), hits.map { it.title })
            // two episodes of one page stay two news
            assertEquals(3, hits.map { it.link }.toSet().size)
            assertEquals("${base}serie/5/6/Faro-3", hits[2].pageUrl)
            assertTrue(hits[1].published!! > hits[2].published!!)
        }
    }

    // ---- news through the source, as the Flux reads them ----

    /** [t] as the app uses it, on its real address, each page answered here; the rest is « 404 ». */
    private fun source(t: NativeTracker, pages: Map<String, String>, missing: Int = 404) = t.source(
        emptyMap(),
        client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            asked += url
            val body = pages[url.removePrefix(t.links.first())]
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (body == null) missing else 200).message("x").body(body.orEmpty().toResponseBody()).build()
        }.build(),
    )

    @Test fun theFluxReadsTheNewsOfEachSiteAndOnlyOnePageWhenThereIsOne() = runTest {
        // an item already known but absent: the catch-up asks for the following pages, as after a long absence
        val known = setOf("connu")
        val book = """<a href="https://test.epublibre.org/libro/detalle/5" class="popover-libro"><h1>Libro</h1></a>"""
        val cases = mapOf(
            DivxTotal to mapOf("peliculas/" to dxTable(dxRow("https://divxtotal.foo/peliculas/luna/", "Luna", "11-11-2026", "N/A")), "series/" to ""),
            EpubLibre to mapOf("catalogo/index/0/nuevo/novedades/sin/todos" to book, "catalogo/index/18/nuevo/novedades/sin/todos" to ""),
            Anilibria to mapOf(
                "api/v1/anime/torrents?limit=50&page=1" to """{"data":[${aniTorrent("d".repeat(40), "New [1]")}]}""",
                "api/v1/anime/torrents?limit=50&page=2" to """{"data":[]}""",
            ),
            TamilMv to mapOf("" to """<a href="/index.php?/forums/topic/7-film/">x</a>""", "index.php?/forums/topic/7-film/" to mvTopic("7")),
            DonTorrent to mapOf("ultimos" to """<div id="ultimos_torrents"><span>2027-01-01</span> <a href='pelicula/31/Luna'>Luna</a></div>"""),
        )
        for ((t, pages) in cases) {
            asked.clear()
            val s = source(t, pages)
            assertEquals(t.name, 1, SiteCatchUp.read(s.pager(SearchQuery.RECENT), known).size)
            // a page of news that has no second one is not read again for it
            assertEquals(t.name, pages.size, asked.size)
            assertTrue(t.name, s.recent().isNotEmpty())
        }
    }

    // ---- common ----

    @Test fun oneUnreadablePageDoesNotHideTheOthers() = runTest {
        // DivxTotal: the page of a series does not answer, the other one is still there
        site(DivxTotal, { base, _ ->
            mapOf(
                "/page/1/?s=faro" to dxTable(dxRow("${base}series/faro-a/", "Faro A", "21-12-2026", "N/A") + dxRow("${base}series/faro-b/", "Faro B", "21-12-2026", "N/A")),
                "/series/faro-b/" to "<table class=series-eps-table><tbody>" + dxEpisode(base, "Faro B 1x01", "HDTV", "${base}a/b.torrent") + "</tbody></table>",
                "/page/1/?s=nada" to dxTable(dxRow("${base}series/nada/", "Nada", "21-12-2026", "N/A")),
            )
        }) { ctx, _ ->
            assertEquals(listOf("Faro B 1x01 [HDTV]"), walk(DivxTotal, ctx, "faro").flatten().map { it.title })
            try {
                walk(DivxTotal, ctx, "nada")
                fail()
            } catch (_: java.io.IOException) { }
        }
    }

    @Test fun aBrokenAnswerDoesNotHideTheOtherReleases() = runTest {
        // AniLibria: one release with broken JSON, one empty: no error, since one was read
        site(Anilibria, { _, _ ->
            mapOf(
                "/api/v1/app/search/releases?query=abc" to """[{"id":1},{"id":2}]""",
                "/api/v1/anime/torrents/release/1" to "<html>",
                "/api/v1/anime/torrents/release/2" to "[]",
            )
        }) { ctx, _ -> assertTrue(walk(Anilibria, ctx, "abc").flatten().isEmpty()) }
    }

    @Test fun aRefusalStopsTheFollowingPages() = runTest {
        val s = source(TamilMv, mapOf("search/api/search.php?q=refus&page=1&per_page=20&sort=newest" to """{"results":[{"tid":1,"title":"a"},{"tid":2,"title":"b"},{"tid":3,"title":"c"}]}"""), missing = 403)
        try {
            s.pager(SearchQuery("refus")).next { }
            fail()
        } catch (e: java.io.IOException) {
            assertTrue(e.message.orEmpty().startsWith("HTTP 403"))
        }
        assertEquals(1, asked.count { "/forums/topic/" in it })
    }

    @Test fun aTopicOutOfReachDoesNotHideTheOthers() = runTest {
        // TamilMV: a topic out of reach, tried again after the others; nothing read at all: an error
        site(TamilMv, { _, _ ->
            mapOf(
                "/" to """<a href="/index.php?/forums/topic/3-c/">x</a><a href="/index.php?/forums/topic/2-b/">x</a><a href="/index.php?/forums/topic/2-other/">x</a>""",
                "/index.php?/forums/topic/2-b/" to mvTopic("2"),
            )
        }) { ctx, _ -> assertEquals(listOf("Film (2026) 2.mkv"), TamilMv.search(ctx, SearchQuery.RECENT, 0).map { it.title }) }
        site(TamilMv, { _, _ -> mapOf("/" to """<a href="/index.php?/forums/topic/3-c/">x</a>""") }) { ctx, _ ->
            try {
                TamilMv.search(ctx, SearchQuery.RECENT, 0)
                fail()
            } catch (_: java.io.IOException) { }
        }
    }

    @Test fun tamilMvReadsATopicAgainWhenItsTitleChanges() = runTest {
        var slug = "film-1080p"
        MockWebServer().use { srv ->
            srv.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    asked += request.target
                    val page = if (request.target == "/") """<a href="/index.php?/forums/topic/5-$slug/">x</a>""" else if (slug in request.target) mvTopic(if ("4k" in slug) "e" else "d") else ""
                    return MockResponse.Builder().body(page).build()
                }
            }
            srv.start()
            val ctx = NativeTracker.Ctx(TamilMv, srv.url("/").toString(), emptyMap(), Http.client, object : DownloadSource {})
            assertEquals(listOf("Film (2026) d.mkv"), TamilMv.search(ctx, SearchQuery.RECENT, 0).map { it.title })
            slug = "film-4k"
            assertEquals(listOf("Film (2026) e.mkv"), TamilMv.search(ctx, SearchQuery.RECENT, 0).map { it.title })
        }
    }

    @Test fun linksElsewhereAreNeverFollowed() = runTest {
        site(DivxTotal, { base, _ ->
            mapOf(
                "/page/1/?s=luna" to dxTable(
                    dxRow("https://ailleurs.invalid/peliculas/luna/", "Luna piège", "11-11-2026", "N/A") + dxRow("${base}peliculas/luna/", "Luna", "03-02-2026", "N/A"),
                    // the site says there is always another page
                    "<ul class=pagination><li><a href='${base}page/2/?s=luna'>2</a></li></ul>",
                ),
                "/page/2/?s=luna" to dxTable(dxRow("${base}peliculas/otra/", "Otra", "11-11-2026", "N/A"), "<ul class=pagination><li><a href='${base}page/3/?s=luna'>3</a></li></ul>"),
            )
        }) { ctx, _ ->
            val hits = walk(DivxTotal, ctx, "luna").flatten()
            assertEquals(listOf("Luna"), hits.map { it.title })
            // the day first, always
            assertEquals(java.time.LocalDate.of(2026, 2, 3), java.time.Instant.ofEpochMilli(hits[0].published!!).atZone(java.time.ZoneId.systemDefault()).toLocalDate())
            // a page without any work of the search ends it
            assertTrue(asked.none { "/page/3/" in it })
            val before = asked.size
            for (t in listOf(DivxTotal, EpubLibre)) {
                try {
                    t.resolveDownload(ctx, "https://ailleurs.invalid/x.torrent")
                    fail()
                } catch (_: IllegalStateException) { }
            }
            assertEquals(before, asked.size)
        }
    }

    @Test fun aPageWhereOnlyTheUserDownloadsIsToldApart() {
        assertTrue(NativeTrackers.byHand("https://dontorrent.bargains/serie/5/6/Faro-3#3x03"))
        assertFalse(NativeTrackers.byHand("https://divxtotal.foo/peliculas/luna/"))
        assertFalse(NativeTrackers.byHand("magnet:?xt=urn:btih:${"a".repeat(40)}"))
    }

    @Test fun theyFollowTheRulesOfPublicSites() {
        val ids = listOf(DivxTotal, EpubLibre, DonTorrent, TamilMv, Anilibria).onEach { t ->
            val s = t.source(emptyMap())
            assertEquals(FeedOrigin.SITES, s.feedOrigin)
            // RS-165: the page of news, every 30 minutes at most
            assertTrue(s.recentEveryMillis >= 30 * 60_000L)
            assertFalse(t.needsSession)
            assertTrue(t.requiredFields.isEmpty())
        }.map { it.id }
        assertTrue(CardigannCatalog.DEFAULT_ON.containsAll(ids))
        val cat = CardigannCatalog(java.nio.file.Files.createTempDirectory("sites").toFile())
        assertTrue(cat.sites().filter { it.id in ids }.none { it.needsAccount })
        assertTrue(cat.sources().map { it.name }.containsAll(listOf("DivxTotal", "ePubLibre", "DonTorrent", "TamilMV", "AniLibria")))
    }

    @Test fun relatedKeepsAnyWordWhateverItsAccents() {
        assertTrue(PublicSite.related("El Corazón de la bestia", "corazon 1999"))
        assertTrue(PublicSite.related("Синяя долина", "долина"))
        assertFalse(PublicSite.related("Hope Frozen", "valle"))
        assertTrue(PublicSite.related("Hope", ""))
    }
}
