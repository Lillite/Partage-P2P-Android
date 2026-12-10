package fr.lillite.partage.search

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** FX-13 (adding a feed with its type and a preview) and FX-15 (health of each feed). */
class FeedHealthTest {
    private val rss = """<?xml version="1.0"?><rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel><title>Mon &amp; tracker</title><ttl>60</ttl>""" +
        (1..15).joinToString("") { "<item><title>Show S01E$it 1080p</title><guid>g$it</guid><link>magnet:?xt=urn:btih:${"%040x".format(it)}</link><torznab:attr name=\"seeders\" value=\"3\"/></item>" } +
        "</channel></rss>"

    @Test fun fx13KindsOfFeeds() {
        assertEquals(FeedProbe.Kind.TORZNAB, FeedProbe.kind(rss))
        assertEquals(FeedProbe.Kind.RSS, FeedProbe.kind("<rss version=\"2.0\"><channel><title>A</title></channel></rss>"))
        assertEquals(FeedProbe.Kind.ATOM, FeedProbe.kind("<feed xmlns=\"http://www.w3.org/2005/Atom\"><title>B</title></feed>"))
        assertEquals(FeedProbe.Kind.NEWZNAB, FeedProbe.kind("<rss xmlns:newznab=\"http://www.newznab.com/DTD/2010/feeds/attributes/\"><channel/></rss>"))
        assertEquals(FeedProbe.Kind.NOT_A_FEED, FeedProbe.kind("<html><body>Connexion</body></html>"))
        assertEquals("Mon & tracker", FeedProbe.title(rss))
        assertEquals("Titre", FeedProbe.title("<feed xmlns=\"http://www.w3.org/2005/Atom\"><title><![CDATA[Titre]]></title><entry><title>x</title></entry></feed>"))
    }

    @Test fun fx13PreviewShowsTenItemsAndAddsNothing() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body(rss).build())
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("apercu").toFile(), "rss.json"), OkHttpClient())
            val p = a.preview(server.url("/rss?passkey=0123456789abcdef0123456789abcdef").toString())
            assertEquals(FeedProbe.Kind.TORZNAB, p.kind)
            assertEquals(10, p.items.size)
            assertTrue("une adresse à clé est privée", p.private)
            assertEquals(60, p.ttlMinutes)
            assertTrue("l'aperçu n'ajoute aucun flux", a.feeds.isEmpty())
        }
    }

    @Test fun fx15HealthKeepsLastReadErrorsWithoutTheAddress() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body(rss).build())
            server.enqueue(MockResponse.Builder().code(500).body("panne").build())
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("sante").toFile(), "rss.json"), OkHttpClient())
            val f = a.addFeed(server.url("/public.xml").toString(), "Public", refreshMinutes = 5)
            a.refresh(force = true)
            val ok = a.health(f)
            assertTrue(ok.lastOk > 0)
            assertEquals(15, ok.items)
            assertNull(ok.error)
            a.refresh(force = true)
            val bad = a.health(f)
            assertNotNull(bad.error)
            assertEquals(1, bad.failures)
            assertEquals(ok.lastOk, bad.lastOk)
            assertFalse("jamais l'adresse dans l'erreur affichée", bad.error!!.contains(server.url("/public.xml").toString()))
            val info = RssFeedConnector(a).sources().single()
            assertEquals(bad.error, info.error)
            assertEquals(15, info.itemCount)
            assertTrue(info.nextRead > 0)
        }
    }
}
