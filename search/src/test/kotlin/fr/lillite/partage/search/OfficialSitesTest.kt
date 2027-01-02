package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.cardigann.CardigannDefinition
import fr.lillite.partage.search.cardigann.CardigannSource
import fr.lillite.partage.search.trackers.Bt4g
import fr.lillite.partage.search.trackers.Torlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * RS-211 to RS-216: the accesses that sites offer to programs, on answers cut down from the ones of
 * 2 January 2027 (works and hashes invented).
 */
class OfficialSitesTest {
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())

    /** [pages]: answer to each path (code and body); the rest is refused as by an anti-robot check. */
    private fun client(vararg pages: Pair<String, String>, refusal: Int = 403) = OkHttpClient.Builder().addInterceptor { chain ->
        val u = chain.request().url
        val path = u.encodedPath + (u.encodedQuery?.let { "?$it" } ?: "")
        asked += path
        val body = pages.toMap()[path]
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (body == null) refusal else 200).message("x")
            .body(body.orEmpty().toResponseBody()).build()
    }.build()

    private suspend fun page(pager: SearchPager): List<SearchHit> = ArrayList<SearchHit>().also { l -> pager.next { l += it } }

    // ---- TorLock ----

    private fun torznab(title: String, hash: String) = """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel><title>Torlock</title>
        <item><title>$title</title><guid>https://www.torlock.com/torrent/1/x.html</guid><comments>https://www.torlock.com/torrent/1/x.html</comments><pubDate>Wed, 16 Dec 2026 10:56:13 +0000</pubDate>
        <size>6482409472</size><link>magnet:?xt=urn:btih:$hash&amp;dn=x</link><torznab:attr name="seeders" value="185"/><torznab:attr name="peers" value="319"/>
        <torznab:attr name="infohash" value="$hash"/><torznab:attr name="magneturl" value="magnet:?xt=urn:btih:$hash&amp;dn=x"/></item></channel></rss>"""

    @Test fun torlockGoesThroughItsOwnInterface() = runTest {
        val all = "&cat=2000,3000,4000,5000,7000,8000&limit=100&offset="
        val s = Torlock.source(
            emptyMap(),
            client = client(
                "/torznab/api?t=search&q=vall%C3%A9e+bleue${all}0" to torznab("Vallee.Bleue.2026", "a".repeat(40)),
                "/torznab/api?t=search&q=vall%C3%A9e+bleue${all}100" to "<rss><channel></channel></rss>",
                "/torznab/api?t=tvsearch&q=faro&season=2&ep=5&cat=2000,5000&limit=100&offset=0" to torznab("Faro.S02E05", "b".repeat(40)),
                "/torznab/api?t=tvsearch&q=faro&season=2&ep=6&cat=2000,5000&limit=100&offset=0" to torznab("Faro.S02E06", "e".repeat(40)),
                "/torznab/api?t=search${all}0" to torznab("Nouveau", "c".repeat(40)).replace("</channel>", "<item><title>Ailleurs</title><link>https://ailleurs.invalid/x.torrent</link></item></channel>"),
            ),
        )
        val pager = s.pager(SearchQuery("vallée bleue"))
        val h = page(pager).single()
        assertEquals("Vallee.Bleue.2026", h.title)
        assertEquals(6482409472L, h.size)
        assertEquals(185, h.completeSources)
        assertEquals("TorLock", h.origin)
        assertTrue(h.link.startsWith("magnet:") && h.id != null && h.published != null)
        assertTrue(page(pager).isEmpty())
        assertEquals("Faro.S02E05", page(s.pager(SearchQuery("faro", Category.VIDEO, season = 2, episode = 5))).single().title)
        assertEquals("Faro.S02E06", page(s.pager(SearchQuery("faro", Category.VIDEO, season = 2, episode = 6))).single().title)
        // RS-212: the news, without the adult category
        assertEquals("Nouveau", s.recent().single().title)
        // RS-222: the same request is answered from memory
        val before = asked.size
        s.recent()
        assertEquals(before, asked.size)
    }

    @Test fun twoReadersAtOnceAskOnce() = runTest {
        val s = Torlock.source(emptyMap(), client = client("/torznab/api?t=search&q=ensemble&cat=2000,3000,4000,5000,7000,8000&limit=100&offset=0" to torznab("Ensemble", "f".repeat(40))))
        val both = listOf(1, 2).map { async(Dispatchers.Default) { page(s.pager(SearchQuery("ensemble"))) } }.awaitAll()
        assertEquals(listOf(1, 1), both.map { it.size })
        assertEquals(1, asked.size)
    }

    // ---- BT4G ----

    @Test fun bt4gReadsItsSearchFeed() = runTest {
        val hash = "d".repeat(40)
        val s = Bt4g.source(
            emptyMap(),
            client = client(
                "/search?q=luna&page=rss" to """<rss version="2.0"><channel><title>BT4G</title><item><title>Luna 3.3GB</title><link>magnet:?xt=urn:btih:$hash&amp;dn=Luna</link>
                    <guid isPermaLink="true">https://bt4gprx.com/magnet/abc</guid><pubDate>Sun,20 Dec 2026 12:38:01 -0000</pubDate><description><![CDATA[Luna 3.3GB<br>5.82GB<br>Video<br>$hash]]></description></item>
                    <item><title>Sans lien</title><link>https://bt4gprx.com/x</link></item></channel></rss>""",
            ),
        )
        val h = page(s.pager(SearchQuery("luna"))).single()
        assertEquals("Luna 3.3GB", h.title)
        assertEquals(PublicSources.parseSize("5.82GB"), h.size)
        assertEquals("https://bt4gprx.com/magnet/abc", h.pageUrl)
        assertEquals(java.time.Instant.parse("2026-12-20T12:38:01Z").toEpochMilli(), h.published)
        // no news: nothing asked, and never offered as a feed
        assertTrue(s.recent().isEmpty())
        assertEquals(1, asked.size)
        val offered = FluxRecommandes.catalog(listOf("bt4g", "torlock").map { FluxRecommandes.Site(it, it, false) }, setOf("bt4g", "torlock"), false).map { it.id }
        assertEquals(listOf("torlock"), offered)
        assertTrue(CardigannCatalog.DEFAULT_ON.containsAll(listOf("bt4g", "torlock")))
    }

    // ---- sites with a definition ----

    private fun site(id: String, address: String, client: OkHttpClient) = CardigannSource(
        CardigannDefinition.parse(
            """
            id: $id
            name: $id
            type: public
            language: en-US
            encoding: UTF-8
            links:
              - $address
            search:
              paths:
                - path: /
              inputs:
                s: "{{ .Keywords }}"
              rows:
                selector: article
              fields:
                title:
                  selector: a
                download:
                  selector: a
                  attribute: href
            """.trimIndent(),
        ),
        client = client,
    )

    private val posts = """[{"title":{"rendered":"Jeu &#8211; 1.2"},"link":"https://www.torrentmac.net/jeu-1-2/","date_gmt":"2027-01-01T13:00:00"},
        {"title":{"rendered":"Piège"},"link":"https://ailleurs.invalid/x/","date_gmt":"2027-01-01T13:00:00"}]"""

    @Test fun refusedPagesGiveWayToTheSitesPublicData() = runTest {
        val api = "/wp-json/wp/v2/posts?per_page=30&_fields=title,link,date_gmt"
        val s = site("mactorrentsdownload", "https://www.torrentmac.net/", client(api to posts, "$api&search=jeu" to posts))
        val h = s.recent().single()
        assertEquals("Jeu – 1.2", h.title)
        assertEquals("https://www.torrentmac.net/jeu-1-2/", h.link)
        assertEquals(java.time.Instant.parse("2027-01-01T13:00:00Z").toEpochMilli(), h.published)
        val pager = s.pager(SearchQuery("jeu"))
        assertEquals("Jeu – 1.2", page(pager).single().title)
        // the pages that refused are not asked again for the next one
        val before = asked.size
        assertTrue(page(pager).isEmpty())
        assertEquals(before, asked.size)
        // the feed after a long absence keeps what it read
        assertEquals(1, SiteCatchUp.read(s.pager(SearchQuery.RECENT), setOf("connu")).size)
    }

    @Test fun aPageInsteadOfTheDataTellsTheFirstRefusal() = runTest {
        for (body in listOf("<html>Just a page</html>", """{"code":"rest_disabled"}""")) {
            val s = site("mactorrentsdownload", "https://www.torrentmac.net/", client("/wp-json/wp/v2/posts?per_page=30&_fields=title,link,date_gmt&search=mur" to body))
            try {
                page(s.pager(SearchQuery("mur")))
                fail()
            } catch (e: java.io.IOException) {
                assertTrue(e.message.orEmpty().startsWith("HTTP 403"))
            }
        }
    }

    @Test fun pagesThatAnswerAreStillReadFirst() = runTest {
        val s = site("mactorrentsdownload", "https://www.torrentmac.net/", client("/?s=pomme" to """<article><a href="/pomme/">Pomme</a></article>"""))
        assertEquals("Pomme", page(s.pager(SearchQuery("pomme"))).single().title)
        assertEquals(1, asked.size)
    }

    @Test fun aSiteThatFailsIsLeftAlone() = runTest {
        val s = site("mactorrentsdownload", "https://www.torrentmac.net/", client(refusal = 500))
        try {
            page(s.pager(SearchQuery("rien")))
            fail()
        } catch (_: java.io.IOException) { }
        assertTrue(asked.none { "wp-json" in it })
    }

    @Test fun etreeNewsComeFromItsFeed() = runTest {
        val feed = """<rss version="2.0"><channel><title>bt.etree.org</title><item><title>Groupe 2026-12-31 Salle</title><description>24/96, 3 GB of notes</description>
            <guid isPermaLink="true">http://bt.etree.org/details.php?id=5</guid><pubDate>2027-01-02T00:14:57</pubDate>
            <enclosure type="application/x-bittorrent" url="http://bt.etree.org/download.php/5/Groupe 2026.torrent" /></item></channel></rss>"""
        val s = site("btetree", "https://bt.etree.org/", client("/rss/bt_etree_org.rdf" to feed))
        val h = SiteCatchUp.read(s.pager(SearchQuery.RECENT), setOf("connu")).single()
        assertEquals("https://bt.etree.org/download.php/5/Groupe%202026.torrent", h.link)
        assertEquals("https://bt.etree.org/details.php?id=5", h.pageUrl)
        assertTrue(h.published != null)
        assertEquals("/rss/bt_etree_org.rdf", asked.last())
        // its search has no such access: the refusal is told
        try {
            page(s.pager(SearchQuery("groupe")))
            fail()
        } catch (_: java.io.IOException) { }
        assertFalse(asked.any { "wp-json" in it })
    }
}
