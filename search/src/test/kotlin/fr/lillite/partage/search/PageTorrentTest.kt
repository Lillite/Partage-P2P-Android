package fr.lillite.partage.search

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-79: a .torrent touched in the app's web page. */
class PageTorrentTest {
    @Test fun onlyATorrentIsTaken() {
        assertTrue(SearchDownloads.isTorrent("https://site.example/torrents/a.torrent", null, "application/octet-stream"))
        assertTrue(SearchDownloads.isTorrent("https://site.example/dl?id=3", "attachment; filename=\"a.torrent\"", null))
        assertTrue(SearchDownloads.isTorrent("https://site.example/dl?id=3", null, "application/x-bittorrent; charset=binary"))
        assertFalse(SearchDownloads.isTorrent("https://site.example/appli.apk?x=.torrent", "attachment; filename=appli.apk", "application/vnd.android.package-archive"))
    }

    @Test fun theFileIsAskedAsThePageWouldAndItsCookiesStayWithItsSite() = runTest {
        MockWebServer().use { site ->
            MockWebServer().use { other ->
                site.start()
                other.start()
                val elsewhere = other.url("/f.torrent").newBuilder().host("127.0.0.1").build().toString()
                site.enqueue(MockResponse.Builder().code(302).setHeader("Location", "/suite").build())
                site.enqueue(MockResponse.Builder().code(302).setHeader("Location", elsewhere).build())
                other.enqueue(MockResponse.Builder().body("d4:infodee").build())
                val from = site.url("/a.torrent").newBuilder().host("localhost").build().toString()
                SiteAccess.save("localhost", "session=vieux", "Ancien/0.9")
                val r = try { SearchDownloads.fromPage(from, "session=abc", "Page/1.0") } finally { SiteAccess.forget("localhost") }
                assertEquals("d4:infodee", String((r as SearchDownloads.Result.Torrent).bytes))
                repeat(2) {
                    val asked = site.takeRequest()
                    assertEquals("session=abc", asked.headers["Cookie"])
                    assertEquals("Page/1.0", asked.headers["User-Agent"])
                }
                assertNull(other.takeRequest().headers["Cookie"])
            }
        }
    }
}
