package fr.lillite.partage.search

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Further pages of the public sources: asked one at a time, stopped when a site has nothing more. */
class PagingTest {
    private fun h(n: Int) = "%040x".format(n)

    @Test fun knabenAsksTheNextOffset() = runTest {
        fun page(from: Int, n: Int) = """{"hits":[""" + (from until from + n).joinToString(",") {
            """{"title":"Film $it","hash":"${h(it)}","peers":1,"seeders":1,"bytes":1000}"""
        } + "]}"
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(page(0, 300)).build())
            srv.enqueue(MockResponse.Builder().body(page(300, 12)).build())
            srv.enqueue(MockResponse.Builder().body("""{"hits":[]}""").build())
            srv.start()
            val pager = KnabenSource(srv.url("/v1").toString()).pager(SearchQuery("film"))
            val got = ArrayList<SearchHit>()
            assertTrue(pager.next { got += it })
            assertFalse(srv.takeRequest().body!!.utf8().contains("\"from\""))
            assertTrue(pager.next { got += it })
            assertTrue(srv.takeRequest().body!!.utf8().contains("\"from\":300"))
            assertFalse(pager.next { got += it })
            assertEquals(312, got.size)
        }
    }

    @Test fun torrentsCsvFollowsTheCursor() = runTest {
        fun page(from: Int, n: Int, next: Int?) = """{"torrents":[""" + (from until from + n).joinToString(",") {
            """{"infohash":"${h(it)}","name":"Linux $it","size_bytes":1,"seeders":2,"leechers":0}"""
        } + "]" + (next?.let { ""","next":$it""" } ?: "") + "}"
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(page(0, 100, 4242)).build())
            srv.enqueue(MockResponse.Builder().body(page(100, 40, null)).build())
            srv.enqueue(MockResponse.Builder().body(page(100, 40, null)).build()) // a server that repeats its last page
            srv.start()
            val pager = TorrentsCsvSource(srv.url("").toString().trimEnd('/')).pager(SearchQuery("linux"))
            var n = 0
            assertTrue(pager.next { n++ })
            srv.takeRequest()
            assertTrue(pager.next { n++ })
            assertEquals("4242", srv.takeRequest().url.queryParameter("after"))
            assertFalse(pager.next { n++ })
            assertEquals(140, n)
        }
    }

    @Test fun magnetPagesGoOnUntilNothingNew() = runTest {
        fun page(from: Int) = "<ul>" + (from until from + 10).joinToString("") { """<li><a href="magnet:?xt=urn:btih:${h(it)}&dn=Doc+$it">m</a></li>""" } + "</ul>"
        MockWebServer().use { srv ->
            srv.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    val p = request.url.queryParameter("p")!!.toInt()
                    return MockResponse.Builder().body(if (p < 5) page(p * 10) else "<p>Fin</p>").build()
                }
            }
            srv.start()
            val src = MagnetPageSource("T", srv.url("/s").toString() + "?q={q}&p={p}", pages = 2, firstPage = 0)
            val pager = src.pager(SearchQuery("doc"))
            var n = 0
            while (pager.next { n++ }) Unit
            assertEquals(50, n)
            // without {p} a site has a single page
            val single = MagnetPageSource("U", srv.url("/s").toString() + "?q={q}&p=1").pager(SearchQuery("doc"))
            assertFalse(single.next { })
        }
    }
}
