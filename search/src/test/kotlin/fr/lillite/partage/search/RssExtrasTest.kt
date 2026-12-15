package fr.lillite.partage.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lot 3b, RSS (LD-33, LD-34). */
class RssExtrasTest {
    private fun item(page: String?, torrent: String? = null, magnet: String? = null) =
        RssItem("t", "g", magnet, torrent, null, 1, 0, 0, page, null)

    @Test fun ld34PageLinkRewrittenToTorrent() {
        val r = LinkRewrite("""/torrent/(\d+)/.*""", "/download/$1.torrent")
        assertEquals("https://site.example/download/42.torrent", r.apply("https://site.example/torrent/42/name"))
        assertNull(r.apply("https://site.example/other"))
        assertFalse(LinkRewrite("[", "x").valid)
        assertNull(LinkRewrite("[", "x").apply("anything"))
        val out = LinkRewrite.applyTo(item("https://site.example/torrent/7/x"), listOf(r))
        assertEquals("https://site.example/download/7.torrent", out.torrentUrl)
        // an item that has its .torrent keeps it
        assertEquals("keep", LinkRewrite.applyTo(item("https://site.example/torrent/7/x", torrent = "keep"), listOf(r)).torrentUrl)
        val magnet = LinkRewrite("^https://m\\.example/(\\w+)$", "magnet:?xt=urn:btih:$1")
        assertEquals("magnet:?xt=urn:btih:abc", LinkRewrite.applyTo(item("https://m.example/abc"), listOf(magnet)).magnet)
        assertEquals(listOf("https://site.example/torrent/1/a" to "https://site.example/download/1.torrent"), LinkRewrite.preview(listOf(item("https://site.example/torrent/1/a")), listOf(r)))
    }

    @Test fun ld33FeedHeadersSealedAndCheckedOnTheWire() {
        assertTrue(FeedAuth.valid("Cookie", "a=1; b=2"))
        assertFalse("pas d'injection d'en-tête", FeedAuth.valid("Cookie", "a=1\r\nX-Evil: 1"))
        assertFalse(FeedAuth.valid("Bad Name", "v"))
        assertEquals("a=1; b=2", FeedAuth.cookieHeader("a=1;\n b=2 ; junk"))
        assertEquals("••••", FeedAuth.shown("Cookie", "secret"))
        assertEquals("fr", FeedAuth.shown("Accept-Language", "fr"))
        assertTrue(FeedAuth.COOKIE_GUIDE.contains("F12"))
        // the value is sealed in rss.json and sent with the request
        val dir = java.nio.file.Files.createTempDirectory("rss").toFile()
        val server = mockwebserver3.MockWebServer()
        server.enqueue(mockwebserver3.MockResponse.Builder().body("<rss><channel><item><title>x</title><guid>1</guid></item></channel></rss>").build())
        server.start()
        try {
            val rss = RssAutomation(java.io.File(dir, "rss.json"))
            rss.initSecrets({ it.reversedArray() }, { it.reversedArray() })
            val ref = rss.sealValue("session=topsecret")
            assertTrue(ref.startsWith(RssAutomation.SEALED))
            val feed = RssFeed(server.url("/rss").toString(), "f", headers = mapOf("Cookie" to ref))
            assertEquals(mapOf("Cookie" to "session=topsecret"), rss.headersOf(feed))
            rss.setFeeds(listOf(feed))
            assertFalse("jamais en clair", java.io.File(dir, "rss.json").readText().contains("topsecret"))
            kotlinx.coroutines.runBlocking { Http.get(Http.client, server.url("/rss").toString(), headers = rss.headersOf(feed)) }
            assertEquals("session=topsecret", server.takeRequest().headers["Cookie"])
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }
}
