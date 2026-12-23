package fr.lillite.partage.search

import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesTest {
    private val torznab = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed">
          <channel>
            <item>
              <title>Debian 13 netinst</title>
              <guid>https://example.org/t/1</guid>
              <size>734003200</size>
              <link>https://example.org/dl/1.torrent</link>
              <torznab:attr name="seeders" value="120"/>
              <torznab:attr name="peers" value="140"/>
              <torznab:attr name="magneturl" value="magnet:?xt=urn:btih:c12fe1c06bba254a9dc9f519b335aa7c1367a88a&amp;dn=Debian"/>
            </item>
            <item>
              <title>No link at all</title>
            </item>
            <item>
              <title>Bad link</title>
              <link>javascript:alert(1)</link>
            </item>
          </channel>
        </rss>
    """.trimIndent()

    @Test fun torznabParsesItemsAndSkipsInvalidOnes() {
        val hits = TorznabSource("Jackett", "https://example.org/api", "k").parse(torznab)
        assertEquals(1, hits.size)
        val h = hits[0]
        assertEquals("Debian 13 netinst", h.title)
        assertEquals(734003200L, h.size)
        assertEquals(140, h.sources)
        assertEquals(120, h.completeSources)
        assertEquals("c12fe1c06bba254a9dc9f519b335aa7c1367a88a", (h.id as fr.lillite.partage.core.ContentId.BtInfoHash).hex)
        assertTrue(h.link.startsWith("magnet:"))
    }

    @Test(expected = IllegalStateException::class)
    fun torznabReportsIndexerErrors() {
        TorznabSource("Jackett", "https://example.org/api", "k").parse("""<error code="100" description="Clé API invalide"/>""")
    }

    @Test fun torznabSendsQueryOverHttp() = runTest {
        MockWebServer().use { server ->
            // RS-17: the capabilities are asked first; an indexer without them is searched as before
            server.enqueue(MockResponse.Builder().code(404).build())
            server.enqueue(MockResponse.Builder().body(torznab).build())
            server.start()
            val hits = TorznabSource("Jackett", server.url("/api").toString(), "secret", capsCache = TorznabCapsCache())
                .search(SearchQuery("debian netinst")).toList()
            assertEquals(1, hits.size)
            assertEquals("caps", server.takeRequest().url.queryParameter("t"))
            val req = server.takeRequest()
            assertEquals("search", req.url.queryParameter("t"))
            assertEquals("debian netinst", req.url.queryParameter("q"))
            assertEquals("secret", req.url.queryParameter("apikey"))
        }
    }

    @Test fun internetArchiveBuildsTorrentLinks() {
        val json = """{"response":{"docs":[
            {"identifier":"debian-13","title":"Debian 13","item_size":123},
            {"identifier":"../../evil","title":"x"},
            {"identifier":"multi","title":["Premier","Second"]}
        ]}}"""
        val hits = InternetArchiveSource().parse(json)
        assertEquals(listOf("Debian 13", "Premier"), hits.map { it.title })
        assertEquals("https://archive.org/download/debian-13/debian-13_archive.torrent", hits[0].link)
    }
}
