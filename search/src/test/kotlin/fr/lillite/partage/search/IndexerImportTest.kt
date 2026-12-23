package fr.lillite.partage.search

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-18: a whole Prowlarr or Jackett becomes one Torznab source per indexer. */
class IndexerImportTest {
    private val prowlarr = """[
        {"id":1,"name":"Site public","enable":true,"protocol":"torrent","privacy":"public"},
        {"id":2,"name":"Site privé","enable":true,"protocol":"torrent","privacy":"private"},
        {"id":3,"name":"Usenet","enable":true,"protocol":"usenet","privacy":"private"},
        {"id":4,"name":"Coupé","enable":false,"protocol":"torrent","privacy":"public"},
        {"name":"Sans id"},
        {"id":5,"name":null,"enable":true,"protocol":"torrent"}
    ]"""

    private val jackett = """<?xml version="1.0" encoding="UTF-8"?>
        <indexers>
          <indexer id="1337x" configured="true"><title>1337x</title><type>public</type></indexer>
          <indexer id="unsite" configured="true"><title>Un site</title><type>private</type></indexer>
          <indexer id="pasconfigure" configured="false"><title>Non configuré</title><type>public</type></indexer>
          <indexer id="../evil" configured="true"><title>Mauvais id</title></indexer>
        </indexers>"""

    @Test fun prowlarrGivesItsEnabledTorrentIndexersWithTheirOwnAddress() {
        val found = IndexerImport.parseProwlarr(prowlarr, "http://192.168.1.5:9696")
        assertEquals(listOf("Site public", "Site privé"), found.map { it.name })
        assertEquals("http://192.168.1.5:9696/1/api", found[0].torznabUrl)
        assertEquals(listOf(false, true), found.map { it.private })
    }

    @Test fun jackettGivesItsConfiguredIndexersOnly() {
        val found = IndexerImport.parseJackett(jackett, "http://nas:9117")
        assertEquals(listOf("1337x", "Un site"), found.map { it.name })
        assertEquals("http://nas:9117/api/v2.0/indexers/1337x/results/torznab/api", found[0].torznabUrl)
        assertEquals(listOf(false, true), found.map { it.private })
    }

    @Test fun anErrorOrAnotherPageIsReported() {
        val e = runCatching { IndexerImport.parseJackett("""<error code="100" description="Invalid API Key"/>""", "http://x") }.exceptionOrNull()
        assertEquals("Invalid API Key", e?.message)
        assertTrue(runCatching { IndexerImport.parseJackett("<html>login</html>", "http://x") }.isFailure)
        assertTrue(runCatching { IndexerImport.parseProwlarr("""{"message":"Unauthorized"}""", "http://x") }.isFailure)
    }

    @Test fun theBaseAddressDropsCopiedApiPaths() {
        assertEquals("http://nas:9117", IndexerImport.base("http://nas:9117/api/v2.0/indexers/all/results/torznab/api/"))
        assertEquals("https://p.example/prowlarr", IndexerImport.base("https://p.example/prowlarr/api/v1/indexer"))
        assertEquals("http://nas:9696", IndexerImport.base(" http://nas:9696/ "))
        // « api » in the host name is not a path
        assertEquals("http://api.lan:9696", IndexerImport.base("http://api.lan:9696"))
        assertEquals("https://apibox.example", IndexerImport.base("https://apibox.example/api/v1/indexer?x=1"))
    }

    @Test fun theKeyGoesInTheWayEachInstanceAsks() = runTest {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(prowlarr).build())
            srv.enqueue(MockResponse.Builder().body(jackett).build())
            srv.start()
            val base = srv.url("/").toString().trimEnd('/')
            assertEquals(2, IndexerImport.list(IndexerImport.Kind.PROWLARR, base, "cle-p").size)
            val p = srv.takeRequest()
            assertEquals("/api/v1/indexer", p.url.encodedPath)
            assertEquals("cle-p", p.headers["X-Api-Key"])
            assertEquals(null, p.url.queryParameter("apikey"))
            assertEquals(2, IndexerImport.list(IndexerImport.Kind.JACKETT, "$base/api/v2.0/indexers/all/results/torznab/api", "cle-j").size)
            val j = srv.takeRequest().url
            assertEquals("/api/v2.0/indexers/all/results/torznab/api", j.encodedPath)
            assertEquals("cle-j", j.queryParameter("apikey"))
            assertEquals("indexers", j.queryParameter("t"))
            assertEquals("true", j.queryParameter("configured"))
        }
    }
}
