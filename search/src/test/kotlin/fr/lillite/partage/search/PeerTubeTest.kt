package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerTubeTest {
    private val uuid = "9c9de5e8-0a1e-484a-b099-e80766180a6d"

    @Test fun sepiaResultsPointToTheVideosOwnServer() {
        val json = """{"total":3,"data":[
            {"uuid":"$uuid","name":"Conférence libre","duration":3600,"url":"https://video.example.org/w/abc","account":{"host":"video.example.org"}},
            {"uuid":"11111111-2222-3333-4444-555555555555","name":"En direct","isLive":true,"url":"https://live.example.org/w/x"},
            {"uuid":"../../etc","name":"piège","url":"https://evil.example/w/x"}
        ]}"""
        val hits = PeerTubeSource().parse(json)
        assertEquals(listOf("Conférence libre"), hits.map { it.title })
        assertEquals("https://video.example.org/api/v1/videos/$uuid", hits[0].link)
        assertEquals("https://video.example.org/w/abc", hits[0].pageUrl)
        assertEquals(3600, hits[0].meta?.duration)
        assertTrue(SearchDownloads.handles(hits[0].link))
    }

    @Test fun downloadTakesTheBestTorrent() {
        val src = PeerTubeSource()
        val details = """{"files":[
            {"resolution":{"id":480},"size":100,"torrentUrl":"https://v.example.org/lazy-static/torrents/a-480.torrent"},
            {"resolution":{"id":1080},"size":900,"torrentUrl":"https://v.example.org/lazy-static/torrents/a-1080.torrent"}
          ],"streamingPlaylists":[{"files":[
            {"resolution":{"id":720},"size":500,"torrentUrl":"https://v.example.org/lazy-static/torrents/a-720-hls.torrent"}]}]}"""
        assertEquals("https://v.example.org/lazy-static/torrents/a-1080.torrent", src.pickTorrent(details))
        val hlsOnly = """{"files":[],"streamingPlaylists":[{"files":[{"resolution":{"id":720},"magnetUri":"magnet:?xt=urn:btih:abc"}]}]}"""
        assertEquals("magnet:?xt=urn:btih:abc", src.pickTorrent(hlsOnly))
        assertNull(src.pickTorrent("""{"files":[],"streamingPlaylists":[]}"""))
    }

    @Test fun anInstanceIsSearchedOnItsOwnVideos() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("""{"total":0,"data":[]}""").build())
            server.start()
            val src = PeerTubeSource("PeerTube local", server.url("/").toString().trimEnd('/'))
            val out = mutableListOf<SearchHit>()
            src.pager(SearchQuery("debian", Category.VIDEO)).next { out += it }
            val req = server.takeRequest()
            assertEquals("/api/v1/search/videos", req.url.encodedPath)
            assertEquals("debian", req.url.queryParameter("search"))
            assertEquals("local", req.url.queryParameter("searchTarget"))
            assertEquals("0", req.url.queryParameter("start"))
            // A document search never asks PeerTube
            assertTrue(src.pager(SearchQuery("debian", Category.DOCUMENT)).let { p -> var n = 0; p.next { n++ }; n == 0 })
        }
    }
}
