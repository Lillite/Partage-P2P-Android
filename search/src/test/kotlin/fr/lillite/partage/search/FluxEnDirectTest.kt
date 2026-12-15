package fr.lillite.partage.search

import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.LiveFeed
import fr.lillite.partage.core.RecentSource
import fr.lillite.partage.core.feed.FeedBackground
import fr.lillite.partage.core.feed.LiveFeedConnector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DG-31/32: each public « En direct » source, with its real reader on a test server, fills the
 * Flux with the live screen closed (background reading, mode « continu »).
 */
class FluxEnDirectTest {
    private fun fills(source: RecentSource, origin: FeedOrigin): List<String> = runBlocking {
        val feed = LiveFeed()
        val flux = LiveFeedConnector(feed, { setOf(origin.name) })
        val want = FeedBackground.wanted("continu", setOf(origin.name))
        assertEquals(setOf(origin), want)
        val active = MutableStateFlow(FeedBackground.factor("continu", online = true, mobile = false, held = false, screenOpen = false, poorLink = false))
        val job = launch(Dispatchers.Default) { feed.poll(listOf(source), active, everyMillis = { FeedBackground.everyMillis(15, it) }) }
        withTimeout(10_000) { while (flux.latest().isEmpty()) delay(20) }
        job.cancelAndJoin()
        flux.latest().also { items -> assertTrue(items.all { it.seen.single().sourceId == LiveFeedConnector.sourceId(origin) }) }.map { it.title }
    }

    @Test fun internetArchiveFillsTheFlux() {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""{"response":{"docs":[{"identifier":"debian-13","title":"Debian 13","item_size":123},{"identifier":"film-libre","title":"Film libre"}]}}""").build())
            srv.start()
            val titles = fills(InternetArchiveSource(baseUrl = srv.url("/").toString().trimEnd('/')), FeedOrigin.ARCHIVE)
            assertEquals(setOf("Debian 13", "Film libre"), titles.toSet())
            assertEquals("addeddate desc", srv.takeRequest().url.queryParameter("sort[]"))
        }
    }

    @Test fun peerTubeFillsTheFluxEvenWithoutAServerAdded() {
        // Sepia Search has no « latest » list: that is why the Flux reads Framatube by default (DG-32).
        assertTrue(runBlocking { PeerTubeSource().recent() }.isEmpty())
        assertTrue(FluxRecommandes.PEERTUBE_URL.startsWith("https://"))
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""{"total":1,"data":[{"uuid":"9c9de5e8-0a1e-484a-b099-e80766180a6d","name":"Conférence libre","url":"https://video.example.org/w/abc"}]}""").build())
            srv.start()
            val titles = fills(PeerTubeSource(FluxRecommandes.PEERTUBE_NAME, srv.url("/").toString().trimEnd('/')), FeedOrigin.PEERTUBE)
            assertEquals(listOf("Conférence libre"), titles)
            val req = srv.takeRequest()
            assertEquals("/api/v1/videos", req.url.encodedPath)
            assertEquals("-publishedAt", req.url.queryParameter("sort"))
        }
    }

    @Test fun aPublicSiteFillsTheFlux() {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""<table>
                <tr><td><a href="/t/1/linux-iso/">Linux ISO</a></td><td class="size">1 GB</td></tr>
                <tr><td><a href="/t/2/libre-film/">Libre film</a></td><td class="size">2 GB</td></tr></table>""").build())
            srv.start()
            val def = fr.lillite.partage.search.cardigann.CardigannDefinition.parse("""
                id: testsite
                name: Test Site
                type: public
                links: [ "${srv.url("/")}" ]
                requestDelay: 0
                search:
                  paths:
                    - path: "recent/"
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
                      selector: td.size
            """.trimIndent())
            val src = fr.lillite.partage.search.cardigann.CardigannSource(def)
            assertEquals(FeedOrigin.SITES, src.feedOrigin)
            assertEquals(setOf("Linux ISO", "Libre film"), fills(src, FeedOrigin.SITES).toSet())
        }
    }
}
