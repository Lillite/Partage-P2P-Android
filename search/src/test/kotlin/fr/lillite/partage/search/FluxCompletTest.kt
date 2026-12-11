package fr.lillite.partage.search

import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.feed.FeedBook
import fr.lillite.partage.core.feed.FeedHub
import fr.lillite.partage.core.feed.FeedStore
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * DG-26 to DG-30: a followed feed shows ALL its items in the Flux: long feeds, items without a
 * title, pages that are not feeds, two uploads of the same name, updates, and a busy site that
 * moved past a whole page between two readings.
 */
class FluxCompletTest {
    private fun rss(items: IntRange, seeders: Int = 1, extra: String = "") = """<?xml version="1.0"?><rss version="2.0"><channel><title>Test</title>""" +
        items.joinToString("") { "<item><title>Release $it</title><guid>g$it</guid><link>magnet:?xt=urn:btih:${"%040x".format(it)}</link><seeders>$seeders</seeders></item>" } +
        extra + "</channel></rss>"

    private class World(dir: File = Files.createTempDirectory("flux").toFile()) {
        val rss = RssAutomation(File(dir, "rss.json"), OkHttpClient())
        val store = FeedStore(File(dir, "flux.jsonl"))
        val hub = FeedHub(store, FeedBook(File(dir, "book.json"))) { listOf(RssFeedConnector(rss)) }
    }

    private fun MockWebServer.serve(vararg bodies: String) { bodies.forEach { enqueue(MockResponse.Builder().body(it).build()) }; start() }

    @Test fun aLongFeedGivesEveryItemAndUpdatesAddTheRest() = runBlocking {
        MockWebServer().use { srv ->
            srv.serve(rss(1..500), rss(491..510, seeders = 9))
            val w = World()
            w.rss.addFeed(srv.url("/rss").toString(), "Long")
            w.rss.refresh(force = true)
            w.hub.collect()
            assertEquals("500 éléments lus, 500 dans le Flux", 500, w.store.size)
            w.rss.refresh(force = true)
            w.hub.collect()
            assertEquals("les 10 nouveaux s'ajoutent, rien n'est perdu", 510, w.store.size)
            assertEquals("une mise à jour garde l'élément et ses nouvelles valeurs", 9, w.store.all().first { it.title == "Release 495" }.seeders)
            assertEquals(1, w.store.all().first { it.title == "Release 1" }.seeders)
        }
    }

    @Test fun theSameReleaseFromTwoFeedsIsOneItemWithTwoSources() = runBlocking {
        MockWebServer().use { srv ->
            srv.serve(rss(1..3), rss(3..5))
            val w = World()
            w.rss.addFeed(srv.url("/a").toString(), "A")
            w.rss.addFeed(srv.url("/b").toString(), "B")
            w.rss.refresh(force = true)
            w.hub.collect()
            assertEquals(5, w.store.size)
            assertEquals(2, w.store.all().first { it.title == "Release 3" }.seen.size)
        }
    }

    @Test fun dg26AnItemWithoutATitleIsKept() {
        val xml = "<rss><channel>" +
            "<item><title></title><link>magnet:?xt=urn:btih:${"a".repeat(40)}&amp;dn=Nom%20du%20fichier</link></item>" +
            """<item><enclosure url="https://site.example/dl/Mon.Film.2026.torrent"/><guid>x1</guid></item>""" +
            "<item><guid>seulement-un-guid</guid><link>https://site.example/p/1</link></item>" +
            "<item></item></channel></rss>"
        val items = RssParser.parse(xml)
        assertEquals(listOf("Nom du fichier", "Mon.Film.2026", "Sans titre (seulement-un-guid)"), items.map { it.title })
        assertEquals("un élément vide n'apporte rien et n'est pas inventé", 3, items.size)
    }

    @Test fun dg27APageThatIsNotAFeedIsAnErrorNeverASilentZero() = runBlocking {
        MockWebServer().use { srv ->
            srv.serve("<html><head><title>Just a moment...</title></head><body>Vérification</body></html>", """<rss version="2.0"><channel><title>Vide</title></channel></rss>""")
            val w = World()
            val page = w.rss.addFeed(srv.url("/page").toString(), "Page")
            val empty = w.rss.addFeed(srv.url("/vide").toString(), "Vide")
            w.rss.refresh(force = true)
            assertEquals(RssAutomation.NOT_A_FEED, w.rss.health(page).error)
            assertNull("un flux valide mais vide n'est pas une erreur", w.rss.health(empty).error)
            assertTrue(RssParser.notAFeed("<html></html>", emptyList()))
            assertFalse(RssParser.notAFeed("<feed xmlns='http://www.w3.org/2005/Atom'></feed>", emptyList()))
        }
    }

    private fun homonyms(vararg guids: String) = "<rss><channel>" +
        guids.joinToString("") { "<item><title>Même nom</title><guid>$it</guid><link>https://site.example/t/$it</link><size>100</size></item>" } +
        "</channel></rss>"

    @Test fun dg28TwoUploadsOfTheSameNameBothStayAcrossReadings() = runBlocking {
        MockWebServer().use { srv ->
            // reading 1: only u1; reading 2: the newer u2 above u1 (feeds list the newest first)
            srv.serve(homonyms("u1"), homonyms("u2", "u1"))
            val w = World()
            w.rss.addFeed(srv.url("/rss").toString(), "S")
            w.rss.refresh(force = true)
            w.hub.collect()
            val usual = fr.lillite.partage.core.feed.FeedItem.keyOf("Même nom", 100)
            assertEquals("https://site.example/t/u1", w.store.get(usual)?.torrentUrl)
            w.rss.refresh(force = true)
            w.hub.collect()
            assertEquals("deux mises en ligne, deux éléments", 2, w.store.size)
            assertEquals("u1 garde sa clé : rien de déjà gardé ne change", "https://site.example/t/u1", w.store.get(usual)?.torrentUrl)
            assertTrue(w.store.all().any { it.torrentUrl == "https://site.example/t/u2" })
        }
    }

    @Test fun dg28TheSameReleaseFromTwoFeedsWithoutHashStaysOneItem() = runBlocking {
        MockWebServer().use { srv ->
            srv.serve(homonyms("a1"), homonyms("b1"))
            val w = World()
            w.rss.addFeed(srv.url("/a").toString(), "A")
            w.rss.addFeed(srv.url("/b").toString(), "B")
            w.rss.refresh(force = true)
            w.hub.collect()
            assertEquals(1, w.store.size)
            assertEquals(2, w.store.all().single().seen.size)
        }
    }

    @Test fun dg26APrivateFeedNeverShowsItsGuidOrLinkAsATitle() {
        val key = "0123456789abcdef0123456789abcdef"
        val xml = """<rss><channel><item><guid>https://t.example/dl/$key/42</guid><enclosure url="https://t.example/dl/$key/42.torrent"/></item></channel></rss>"""
        val t = RssParser.parse(xml, private = true).single().title
        assertTrue(t.startsWith("Sans titre ") && !t.contains("0123456789abcdef"))
    }

    @Test fun dg29ABusySiteIsReadUntilAKnownItem() = runBlocking {
        fun hit(n: Int) = SearchHit("r$n", 1, "https://site.example/t/$n", NetworkId.BITTORRENT, "s")
        var asked = 0
        fun pager() = NumberedPager(10) { p -> asked++; (p * 10 until p * 10 + 10).map(::hit) }
        assertEquals("première lecture : une page", 10, SiteCatchUp.read(pager(), emptySet()).size)
        asked = 0
        assertEquals("jusqu'à l'élément déjà vu (page 2)", 20, SiteCatchUp.read(pager(), setOf("https://site.example/t/15")).size)
        assertEquals(2, asked)
        asked = 0
        assertEquals("trois pages au plus", 30, SiteCatchUp.read(pager(), setOf("autre")).size)
        assertEquals(3, asked)
    }

    @Test fun dg30AFeedThatMovedPastAPageIsReadMoreOften() = runBlocking {
        MockWebServer().use { srv ->
            srv.serve(rss(1..20), rss(31..50), rss(45..60))
            val w = World()
            val f = w.rss.addFeed(srv.url("/rss").toString(), "Rapide", refreshMinutes = 30)
            w.rss.refresh(force = true)
            assertEquals(30, w.rss.intervalMinutes(f))
            w.rss.refresh(force = true)
            assertTrue("aucun élément commun : trou possible", w.rss.hasGap(f))
            assertEquals(15, w.rss.intervalMinutes(f))
            w.rss.refresh(force = true)
            assertFalse("de nouveau un recouvrement : rythme normal", w.rss.hasGap(f))
            assertEquals(30, w.rss.intervalMinutes(f))
        }
    }
}
