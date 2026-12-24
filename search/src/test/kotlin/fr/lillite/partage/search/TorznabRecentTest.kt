package fr.lillite.partage.search

import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.FeedRhythm
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Collections

/** RS-42: each Torznab indexer of the user also feeds the live feed with its latest uploads. */
class TorznabRecentTest {
    private fun item(i: Int) = """<item><title>Doc $i</title><link>magnet:?xt=urn:btih:${"%040x".format(i + 1)}&amp;dn=d</link></item>"""

    private fun server(caps: String?): Pair<MockWebServer, MutableList<RecordedRequest>> {
        val seen = Collections.synchronizedList(mutableListOf<RecordedRequest>())
        val srv = MockWebServer()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                if (request.url.queryParameter("t") == "caps") {
                    return if (caps == null) MockResponse.Builder().code(404).build() else MockResponse.Builder().body(caps).build()
                }
                return MockResponse.Builder().body("<rss><channel>" + (0 until 3).joinToString("") { item(it) } + "</channel></rss>").build()
            }
        }
        srv.start()
        return srv to seen
    }

    @Test fun rs42TheLatestUploadsAreASearchWithoutWords() = runTest {
        val (srv, seen) = server(null)
        srv.use {
            val src = TorznabSource("Mon Prowlarr", srv.url("/api").toString(), "clé", capsCache = TorznabCapsCache())
            val hits = src.recent()
            assertEquals(3, hits.size)
            assertEquals(setOf("Mon Prowlarr"), hits.map { it.origin }.toSet())
            val ask = seen.single { it.url.queryParameter("t") != "caps" }.url
            assertEquals("search", ask.queryParameter("t"))
            // no words, no category: everything the indexer listed last
            assertNull(ask.queryParameter("q"))
            assertNull(ask.queryParameter("cat"))
            assertEquals("clé", ask.queryParameter("apikey"))
            assertEquals(TorznabSource.PAGE.toString(), ask.queryParameter("limit"))
            assertNull(ask.queryParameter("offset"))
        }
    }

    @Test fun rs42ThePageIsTheIndexersDefaultSize() = runTest {
        val (srv, seen) = server("""<caps><limits default="50" max="300"/><searching><search available="yes" supportedParams="q"/></searching></caps>""")
        srv.use {
            TorznabSource("Jackett", srv.url("/api").toString(), "", capsCache = TorznabCapsCache()).recent()
            val ask = seen.single { it.url.queryParameter("t") == "search" }.url
            // its default page, as an RSS sync asks it, not the largest it allows
            assertEquals("50", ask.queryParameter("limit"))
            assertNull(ask.queryParameter("apikey"))
        }
    }

    @Test fun rs42AnIndexerIsASiteWithAnAccountUnlessKnownPublic() {
        // Jackett and Prowlarr often front private trackers: asked every 30 min, never downloaded by themselves
        val careful = TorznabSource("Prowlarr", "https://exemple.invalid/api", "k")
        assertEquals(FeedOrigin.ACCOUNTS, careful.feedOrigin)
        assertEquals(FeedRhythm.ACCOUNTS_MS, careful.recentEveryMillis)
        val public = TorznabSource("bitmagnet", "https://exemple.invalid/torznab/api", "", feedOrigin = FeedOrigin.SITES)
        assertEquals(FeedRhythm.PUBLIC_MS, public.recentEveryMillis)
        assertEquals(FeedOrigin.SITES, RssSources.animeTosho().feedOrigin)
    }
}
