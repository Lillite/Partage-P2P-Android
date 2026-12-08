package fr.lillite.partage.search

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicSourcesTest {
    private val h1 = "c12fe1c06bba254a9dc9f519b335aa7c1367a88a"
    private val h2 = "a12fe1c06bba254a9dc9f519b335aa7c1367a88b"

    @Test fun apibay() {
        val body = """[{"id":"123","name":"Debian 13","info_hash":"${h1.uppercase()}","leechers":"5","seeders":"20","num_files":"1","size":"734003200","username":"x","added":"1","status":"vip","category":"303","imdb":""}]"""
        val hits = ApiBaySource().parse(body)
        assertEquals(1, hits.size)
        assertEquals(h1, (hits[0].id as ContentId.BtInfoHash).hex)
        assertEquals(25, hits[0].sources); assertEquals(20, hits[0].completeSources)
        assertEquals(734003200L, hits[0].size)
        assertTrue(hits[0].link.startsWith("magnet:?xt=urn:btih:$h1&dn=Debian+13&tr="))
        assertEquals(0, ApiBaySource().parse("""[{"id":"0","name":"No results returned","info_hash":"0000000000000000000000000000000000000000","size":"0"}]""").size)
    }

    @Test fun knaben() = runTest {
        val body = """{"total":{"value":2},"hits":[
            {"id":"a","title":"Film 1080p","hash":"$h1","peers":3,"seeders":40,"bytes":2000000000,"date":"2026-01-01","tracker":"1337x","categoryId":[3000000],"magnetUrl":null,"details":"https://1337x.to/x"},
            {"id":"b","title":"No hash","hash":null,"peers":1,"seeders":1,"bytes":1,"tracker":"x"}]}"""
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body(body).build())
            srv.start()
            val src = KnabenSource(srv.url("/v1").toString())
            val hits = src.search(SearchQuery("film")).toList()
            assertEquals(1, hits.size)
            assertEquals("Knaben · 1337x", hits[0].origin)
            assertEquals(2_000_000_000L, hits[0].size)
            val req = srv.takeRequest()
            assertEquals("POST", req.method)
            assertTrue(req.body!!.utf8().contains("\"query\":\"film\""))
        }
    }

    @Test fun yts() {
        val body = """{"status":"ok","data":{"movie_count":1,"movies":[{"id":1,"url":"https://yts.mx/movies/x","title":"Film","title_long":"Film (1999)",
            "torrents":[{"hash":"${h1.uppercase()}","quality":"1080p","type":"bluray","seeds":100,"peers":10,"size":"2.1 GB","size_bytes":2254857830},
                        {"hash":"$h2","quality":"720p","type":"web","seeds":50,"peers":5,"size":"1.0 GB"}]}]}}"""
        val hits = YtsSource().parse(body)
        assertEquals(2, hits.size)
        assertEquals("Film (1999) 1080p bluray", hits[0].title)
        assertEquals(2254857830L, hits[0].size)
        assertEquals(1024L * 1024 * 1024, hits[1].size)
        assertEquals(0, YtsSource().parse("""{"status":"ok","data":{"movie_count":0}}""").size)
    }

    @Test fun torrentsCsvBothShapes() {
        val obj = """{"torrents":[{"rowid":1,"infohash":"$h1","name":"Ubuntu","size_bytes":5000,"created_unix":1,"seeders":7,"leechers":1,"completed":3,"scraped_date":1}],"next":2}"""
        val arr = """[{"infohash":"$h2","name":"Old","size_bytes":10,"seeders":1,"leechers":0}]"""
        assertEquals("Ubuntu", TorrentsCsvSource().parse(obj).single().title)
        assertEquals("Old", TorrentsCsvSource().parse(arr).single().title)
    }

    @Test fun nyaaRss() {
        val xml = """<?xml version="1.0" encoding="utf-8"?>
            <rss xmlns:atom="http://www.w3.org/2005/Atom" xmlns:nyaa="https://nyaa.si/xmlns/nyaa" version="2.0"><channel>
            <item><title>[Group] Show - 01 [1080p].mkv</title><link>https://nyaa.si/download/1.torrent</link>
            <guid isPermaLink="true">https://nyaa.si/view/1</guid><pubDate>Mon, 07 Dec 2026 10:00:00 -0000</pubDate>
            <nyaa:seeders>321</nyaa:seeders><nyaa:leechers>12</nyaa:leechers><nyaa:infoHash>$h1</nyaa:infoHash><nyaa:size>1.4 GiB</nyaa:size></item>
            </channel></rss>"""
        val hits = RssSearchSource("Nyaa", "https://nyaa.si/?page=rss&q={q}").parse(xml)
        val h = hits.single()
        assertEquals(333, h.sources)
        assertEquals(h1, (h.id as ContentId.BtInfoHash).hex)
        assertEquals((1.4 * 1024 * 1024 * 1024).toLong(), h.size)
        assertEquals("https://nyaa.si/download/1.torrent", h.link)
        val item = RssParser.parse(xml).single()
        assertEquals("https://nyaa.si/view/1", item.guid)
    }

    @Test fun sizes() {
        assertEquals(1536L * 1024 * 1024, PublicSources.parseSize("1.5 GB"))
        assertEquals(700L * 1024 * 1024, PublicSources.parseSize("700 MiB"))
        assertEquals((12.3 * 1024 * 1024 * 1024).toLong(), PublicSources.parseSize("12,3 Go"))
        assertEquals(0, PublicSources.parseSize("n/a"))
    }
}
