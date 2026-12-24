package fr.lillite.partage.search.seedbox

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * RS-19: a search through the user's qBittorrent seedbox (WebUI API v2, its search methods), against a
 * fake qBittorrent that answers as its documentation says.
 */
class SeedboxSearchTest {
    private val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()
    private val key = "qbt_0123456789abcdefghijklmnopqr"

    private fun result(i: Int, magnet: Boolean = true) = """{"fileName":"Doc $i","fileSize":${1000 + i},
        "fileUrl":"${if (magnet) "magnet:?xt=urn:btih:" + "%040x".format(i + 1) + "&dn=d" else "https://site.example/dl/$i.torrent"}",
        "nbSeeders":${10 + i},"nbLeechers":3,"siteUrl":"https://site.example","descrLink":"https://site.example/t/$i",
        "engineName":"Site exemple","pubDate":1700000000}"""

    /** A fake qBittorrent: [batches] of results come one after the other, then the search stops. */
    private class FakeQbt(
        val batches: List<List<String>>,
        val plugins: String = """[{"name":"a","fullName":"Site A","enabled":true},{"name":"b","fullName":"Site B","enabled":false}]""",
    ) : Dispatcher() {
        val seen: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())
        val running = AtomicInteger(0)
        var maxRunning = 0
        private var polls = 0

        @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
            seen += request
            val form = request.body?.utf8().orEmpty()
            return when (request.url.encodedPath) {
                "/api/v2/search/start" -> {
                    maxRunning = maxOf(maxRunning, running.incrementAndGet())
                    polls = 0
                    ok("""{"id":42}""")
                }

                "/api/v2/search/results" -> {
                    val offset = Regex("offset=(\\d+)").find(form)!!.groupValues[1].toInt()
                    val available = batches.take(polls + 1).flatten()
                    polls++
                    val running = polls < batches.size
                    ok("""{"results":[${available.drop(offset).joinToString(",")}],"status":"${if (running) "Running" else "Stopped"}","total":${available.size}}""")
                }

                "/api/v2/search/stop" -> ok()

                "/api/v2/search/delete" -> {
                    running.decrementAndGet()
                    ok()
                }

                "/api/v2/search/plugins" -> ok(plugins)

                else -> MockResponse.Builder().code(404).build()
            }
        }

        private fun ok(body: String = "") = MockResponse.Builder().code(200).body(body).build()
    }

    private fun source(s: MockWebServer, poll: Long = 10, max: Int = SeedboxSearchSource.MAX_RESULTS, id: String = "sb1"): SeedboxSearchSource {
        val cfg = SeedboxConfig(id, "Ma seedbox", SeedboxKind.QBITTORRENT, s.url("/").toString(), "", key)
        return SeedboxSearchSource(cfg, { QbittorrentClient(cfg, Seedboxes.baseUrl(cfg.url), http) }, poll, max)
    }

    private fun paths(f: FakeQbt) = f.seen.map { it.url.encodedPath.removePrefix("/api/v2/") }

    /** RS-26: a seedbox's plugins may search private sites: its results are never counted publicly. */
    @Test fun rs26TheSeedboxResultsAreNeverCountedPublicly() {
        val cfg = SeedboxConfig("sb1", "Ma seedbox", SeedboxKind.QBITTORRENT, "http://127.0.0.1:1/", "", key)
        val src = SeedboxSearchSource(cfg, { QbittorrentClient(cfg, Seedboxes.baseUrl(cfg.url), http) })
        assertEquals(false, src.countable)
    }

    @Test fun resultsComeAsTheSeedboxFindsThemThenTheSearchIsRemoved() = runBlocking {
        val fake = FakeQbt(listOf(listOf(result(0), result(1)), emptyList(), listOf(result(2, magnet = false))))
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            val hits = source(s).search(SearchQuery("doc", category = Category.AUDIO)).toList()
            assertEquals(listOf("Doc 0", "Doc 1", "Doc 2"), hits.map { it.title })
            val h = hits[0]
            assertEquals(1000L, h.size)
            assertEquals(13, h.sources)
            assertEquals(10, h.completeSources)
            assertEquals("qBittorrent (Ma seedbox) · Site exemple", h.origin)
            assertEquals("https://site.example/t/0", h.pageUrl)
            assertEquals(1_700_000_000_000L, h.published)
            assertTrue(h.id != null)
            assertNull("a .torrent of the site: no hash known yet", hits[2].id)
            val start = fake.seen.first { it.url.encodedPath.endsWith("search/start") }
            val form = start.body!!.utf8()
            assertTrue(form, form.contains("pattern=doc") && form.contains("plugins=enabled") && form.contains("category=music"))
            assertEquals("Bearer $key", start.headers["Authorization"])
            assertEquals(listOf("search/stop", "search/delete"), paths(fake).takeLast(2))
        }
    }

    @Test fun aCancelledSearchIsStoppedAndRemovedOnTheSeedbox() = runBlocking {
        val fake = FakeQbt(List(1000) { listOf(result(it)) })
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            val first = source(s).search(SearchQuery("doc")).first()
            assertEquals("Doc 0", first.title)
            assertEquals(listOf("search/stop", "search/delete"), paths(fake).takeLast(2))
            assertEquals(0, fake.running.get())
        }
    }

    @Test fun oneSearchAtATimeOnASeedbox() = runBlocking {
        val fake = FakeQbt(listOf(listOf(result(0)), listOf(result(1)), listOf(result(2))))
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            val src = source(s)
            val a = async { src.search(SearchQuery("a")).toList() }
            val b = async { src.search(SearchQuery("b")).toList() }
            assertEquals(3, a.await().size)
            assertEquals(3, b.await().size)
            assertEquals(1, fake.maxRunning)
        }
    }

    @Test fun aPluginThatNeverStopsIsCutAtTheBound() = runBlocking {
        val fake = FakeQbt(List(1000) { i -> List(10) { result(i * 10 + it) } })
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            val hits = source(s, max = 50).search(SearchQuery("doc")).toList()
            assertEquals(50, hits.size)
            assertEquals("search/delete", paths(fake).last())
        }
    }

    @Test fun theLiveFeedAndOtherClientsDoNotSearch() = runBlocking {
        val fake = FakeQbt(listOf(listOf(result(0))))
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            assertTrue(source(s).search(SearchQuery("", recent = true)).toList().isEmpty())
            assertTrue(fake.seen.isEmpty())
        }
        assertNull(SeedboxSearchSource.of(SeedboxConfig("t", "T", SeedboxKind.TRANSMISSION, "http://192.168.1.2:9091")))
        assertTrue(SeedboxSearchSource.of(SeedboxConfig("q", "Q", SeedboxKind.QBITTORRENT, "http://192.168.1.2:8080")) != null)
    }

    @Test fun onlyThePluginsSwitchedOnAreListed() = runBlocking {
        val fake = FakeQbt(emptyList())
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            val cfg = SeedboxConfig("sb1", "Ma seedbox", SeedboxKind.QBITTORRENT, s.url("/").toString(), "", key)
            assertEquals(listOf("Site A"), QbittorrentClient(cfg, Seedboxes.baseUrl(cfg.url), http).search.searchPlugins())
        }
    }

    @Test fun aSeedboxWithoutPluginsSearchesNothingAndSaysNothing() = runBlocking {
        val fake = FakeQbt(listOf(listOf(result(0))), plugins = "[]")
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            val src = source(s, id = "sans-extensions")
            assertTrue(src.search(SearchQuery("doc")).toList().isEmpty())
            assertTrue(src.search(SearchQuery("doc")).toList().isEmpty())
            // asked once an hour, never a search started
            assertEquals(listOf("search/plugins"), paths(fake))
        }
    }

    @Test fun aPlainHttpLinkOfASiteIsLeftOut() = runBlocking {
        val http = result(1, magnet = false).replace("https://site.example/dl/", "http://site.example/dl/")
        val fake = FakeQbt(listOf(listOf(result(0), http)))
        MockWebServer().use { s ->
            s.dispatcher = fake
            s.start()
            assertEquals(listOf("Doc 0"), source(s, id = "http").search(SearchQuery("doc")).toList().map { it.title })
        }
    }
}
