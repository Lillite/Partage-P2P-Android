package fr.lillite.partage.search

import fr.lillite.partage.core.NeedsSettings
import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.search.trackers.BroadcasTheNet
import fr.lillite.partage.search.trackers.Gazelle
import fr.lillite.partage.search.trackers.IPTorrents
import fr.lillite.partage.search.trackers.NativeTracker
import fr.lillite.partage.search.trackers.NativeTrackers
import fr.lillite.partage.search.trackers.PassThePopcorn
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Trackers coded in the app, on answers written for these tests from the sites' documented formats. */
class NativeTrackersTest {
    private fun ctx(t: NativeTracker, srv: MockWebServer, config: Map<String, String> = emptyMap()) =
        NativeTracker.Ctx(t, srv.url("/").toString(), t.defaultConfig().mapValues { it.value?.toString().orEmpty() } + config, Http.client, object : DownloadSource {})

    @Test fun everyTrackerIsListedOnceWithItsSettings() {
        val ids = NativeTrackers.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.size >= 44)
        for (t in NativeTrackers.ALL) {
            assertTrue(t.id, t.links.all { it.startsWith("https://") })
            // a tracker that needs no session must be told something by the user (keys), except public ones
            if (!t.needsSession && t.type != "public" && t.id != "myanonamouse") assertTrue(t.id, t.requiredFields.isNotEmpty())
        }
    }

    @Test fun gazelleApiWithKey() = runTest {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body("""
                {"status":"success","response":{"currentPage":1,"pages":1,"results":[
                 {"groupId":7,"groupName":"Kind of Blue","artist":"Miles Davis","groupYear":1959,"releaseType":"Album","torrents":[
                   {"torrentId":11,"media":"CD","format":"FLAC","encoding":"Lossless","hasLog":true,"logScore":100,"hasCue":true,"size":"312000000","seeders":"40","leechers":"2","canUseToken":true,"isFreeLeech":false}]}]}}
            """.trimIndent()).build())
            srv.start()
            val red = Gazelle("redacted", "Redacted", "", srv.url("/").toString(), apiKey = { it })
            val hits = red.search(ctx(red, srv, mapOf("apikey" to "K")), SearchQuery("miles davis"), 0)
            val req = srv.takeRequest()
            assertEquals("K", req.headers["Authorization"])
            assertTrue(req.url.toString().contains("action=browse") && req.url.toString().contains("searchstr=miles+davis"))
            assertEquals("Miles Davis - Kind of Blue (1959) [Album] [FLAC Lossless / CD / Log (100%) / Cue]", hits.single().title)
            assertEquals(312000000L, hits.single().size)
            assertEquals(42, hits.single().sources)
            assertTrue(hits.single().link.endsWith("ajax.php?action=download&id=11")) // no token unless asked
        }
    }

    @Test fun passThePopcornJson() = runTest {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""{"TotalResults":"1","Movies":[{"GroupId":"5","Year":"1999","Torrents":[
                {"Id":"77","ReleaseName":"The.Matrix.1999.1080p.BluRay.x264-GRP","Size":"9000","Seeders":"10","Leechers":"1","FreeleechType":null}]}]}""").build())
            srv.start()
            val hits = PassThePopcorn.search(ctx(PassThePopcorn, srv, mapOf("apiuser" to "u", "apikey" to "k")), SearchQuery("matrix"), 0)
            val req = srv.takeRequest()
            assertEquals("u", req.headers["ApiUser"]); assertEquals("k", req.headers["ApiKey"])
            assertEquals("The.Matrix.1999.1080p.BluRay.x264-GRP", hits.single().title)
            assertTrue(hits.single().link.endsWith("torrents.php?action=download&id=77"))
            assertEquals(mapOf("ApiUser" to "u", "ApiKey" to "k"), PassThePopcorn.downloadHeaders(ctx(PassThePopcorn, srv, mapOf("apiuser" to "u", "apikey" to "k")), ""))
        }
    }

    @Test fun broadcasTheNetJsonRpc() = runTest {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""{"id":"1","result":{"results":"1","torrents":{"123":{"GroupName":"S01E01","GroupID":"9","TorrentID":"123",
                "Series":"Show","ReleaseName":"Show.S01E01.720p","Size":"1000","Seeders":"3","Leechers":"0","DownloadURL":"https://broadcasthe.net/torrents.php?action=download&id=123"}}}}""").build())
            srv.start()
            val hits = BroadcasTheNet.search(ctx(BroadcasTheNet, srv, mapOf("apikey" to "K")), SearchQuery("show s01"), 0)
            val body = srv.takeRequest().body!!.utf8()
            assertTrue(body.contains("\"getTorrents\"") && body.contains("\"K\"") && body.contains("show%s01"))
            assertEquals("Show.S01E01.720p", hits.single().title)
        }
    }

    @Test fun ipTorrentsPage() = runTest {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse.Builder().body("""<table id="torrents"><thead><tr><th>Type</th><th>Name</th><th></th><th></th><th>Sort by files</th><th>Sort by size</th><th>Sort by snatches</th><th>Sort by seeders</th><th>Sort by leechers</th></tr></thead>
                <tbody><tr><td><a href="?72">c</a></td><td><a class="hv" href="/t/555">Some.Release.2024 [REQ]</a><div class="sub">x | 1 day ago by y</div></td>
                <td><a href="/download.php/555/x.torrent">dl</a></td><td></td><td>3</td><td>1.5 GB</td><td>12</td><td>8</td><td>2</td></tr></tbody></table>""").build())
            srv.start()
            SiteAccess.save(srv.hostName, "uid=1; pass=2", "UA")
            try {
                val hits = IPTorrents.search(ctx(IPTorrents, srv), SearchQuery("some release"), 0)
                val h = hits.single()
                assertEquals("Some.Release.2024", h.title)
                assertEquals((1.5 * 1024 * 1024 * 1024).toLong(), h.size)
                assertEquals(8, h.completeSources); assertEquals(10, h.sources)
                assertTrue(h.link.endsWith("/download.php/555/x.torrent"))
            } finally { SiteAccess.forget(srv.hostName) }
        }
    }

    @Test fun keysAndSessionsAreAskedFirst() = runTest {
        try { PassThePopcorn.source(emptyMap()).pager(SearchQuery("x")).next { }; fail() } catch (e: NeedsSettings) { assertEquals("passthepopcorn", e.site) }
        try { IPTorrents.source(emptyMap()).pager(SearchQuery("x")).next { }; fail() } catch (e: NeedsVerification) { assertTrue(e.url.startsWith("https://iptorrents.com/")) }
    }
}
