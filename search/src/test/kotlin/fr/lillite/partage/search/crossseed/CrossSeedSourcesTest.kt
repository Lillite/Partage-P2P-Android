package fr.lillite.partage.search.crossseed

import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.search.TorznabCapsCache
import fr.lillite.partage.search.TorznabSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** LF-16: the cross-seed search against a fake Torznab indexer. */
class CrossSeedSourcesTest {
    private fun rss(base: String) = """
        <rss xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel>
          <item><title>Un Film 2024 1080p</title><link>$base/dl/1.torrent</link><size>1400000000</size>
            <torznab:attr name="seeders" value="12"/></item>
          <item><title>Un Film 2024 720p</title><link>magnet:?xt=urn:btih:${"a".repeat(40)}</link><size>800000000</size></item>
          <item><title>Sans lien</title><link>ftp://ailleurs/x</link><size>1400000000</size></item>
        </channel></rss>
    """.trimIndent()

    @Test fun aFakeTorznabIndexerIsAskedOnceAndItsLinksKept() = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<RecordedRequest>())
        val srv = MockWebServer()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                if (request.url.queryParameter("t") == "caps") return MockResponse.Builder().code(404).build()
                return MockResponse.Builder().body(rss(srv.url("/").toString().trimEnd('/'))).build()
            }
        }
        srv.start()
        srv.use {
            val src = TorznabSource("Indexeur d'essai", srv.url("/api").toString(), "cle", capsCache = TorznabCapsCache())
            val hits = CrossSeedSources.find(listOf(src), "Un Film 2024")
            assertEquals(listOf("Un Film 2024 1080p", "Un Film 2024 720p"), hits.map { it.title })
            assertEquals(1_400_000_000L, hits[0].size)
            val searches = seen.filter { it.url.queryParameter("t") != "caps" }
            assertEquals(1, searches.size)
            assertEquals("Un Film 2024", searches[0].url.queryParameter("q"))
            assertEquals("cle", searches[0].url.queryParameter("apikey"))
        }
    }

    @Test fun aFailingSourceNeverStopsTheOthersAndOtherNetworksAreLeftOut() = runBlocking {
        val broken = object : SearchSource {
            override val name = "panne"
            override val network = NetworkId.BITTORRENT
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { throw java.io.IOException("hors ligne") }
        }
        val emule = object : SearchSource {
            override val name = "emule"
            override val network = NetworkId.ED2K
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { error("jamais demandé") }
        }
        val good = object : SearchSource {
            override val name = "bon"
            override val network = NetworkId.BITTORRENT
            override fun search(query: SearchQuery): Flow<SearchHit> = flow {
                emit(SearchHit("x", 10, "https://site/x.torrent", NetworkId.BITTORRENT, "bon"))
                emit(SearchHit("x bis", 10, "https://site/x.torrent", NetworkId.BITTORRENT, "bon"))
                emit(SearchHit("vide", 0, "https://site/y.torrent", NetworkId.BITTORRENT, "bon"))
            }
        }
        val hits = CrossSeedSources.find(listOf(broken, emule, good), "x")
        assertEquals(listOf("x"), hits.map { it.title })
        assertTrue(CrossSeedSources.find(listOf(good), " ").isEmpty())
    }

    /** DG-59 : une ligne pour toute la recherche, pas une par source en panne. */
    @Test fun oneLineForAllTheSilentSources() = runBlocking {
        fun broken(n: Int) = object : SearchSource {
            override val name = "panne $n"
            override val network = NetworkId.BITTORRENT
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { throw java.io.IOException("hors ligne") }
        }
        assertTrue(CrossSeedSources.find((1..5).map { broken(it) }, "Un Film 2024").isEmpty())
        val lines = fr.lillite.partage.core.Journal.recent().filter { "sans réponse pour le cross-seed" in it && "panne 5" in it }
        assertEquals(1, lines.size)
        assertTrue(lines.single(), "5 source(s) sur 5" in lines.single())
    }
}
