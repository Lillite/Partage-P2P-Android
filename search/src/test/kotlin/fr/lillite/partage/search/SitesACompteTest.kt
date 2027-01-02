package fr.lillite.partage.search

import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.search.cardigann.CardigannDefinition
import fr.lillite.partage.search.cardigann.CardigannSource
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a site with an account gives is downloaded as it gave it: its .torrent, or its own magnet. */
class SitesACompteTest {
    private fun hash(n: Int) = "%040x".format(0xC0FFEE0000L + n)
    private val own = "&tr=https%3A%2F%2Fannonce.site.example%2Fannounce"

    private fun source(type: String, fields: List<String>, site: String = "https://site.example/", download: String = "") = CardigannSource(
        CardigannDefinition.parse(
            """
id: compte-$type-${fields.size}
name: Site inventé
type: $type
links: [ "$site" ]
caps: { categories: { 1: Movies } }
$download
search:
  paths: [ { path: s } ]
  rows: { selector: tr }
  fields:
    title: { selector: b }
${fields.joinToString("\n") { "    $it: { selector: i.$it, optional: true }" }}
""",
        ),
        emptyMap(),
    )

    private fun hit(s: CardigannSource, vararg r: Pair<String, String>): SearchHit? = s.toHit(mapOf(*r), "Essai", "https://site.example/")

    @Test fun theTorrentOfTheSiteComesBeforeItsHash() {
        for (type in listOf("private", "semi-private")) {
            val h = hit(source(type, listOf("infohash", "download")), "infohash" to hash(1), "download" to "dl/1.torrent")!!
            assertEquals("https://site.example/dl/1.torrent", h.link)
            assertEquals(hash(1), h.id?.key?.takeLast(40))
        }
        // a public site keeps its faster magnet
        assertTrue(hit(source("public", listOf("infohash", "download")), "infohash" to hash(1), "download" to "dl/1.torrent")!!.link.startsWith("magnet:"))
    }

    @Test fun withoutATorrentItsPageIsAskedNeverAMagnetMade() = runBlocking {
        assertNull(hit(source("private", listOf("infohash")), "infohash" to hash(2)))
        MockWebServer().use { web ->
            web.start()
            web.enqueue(MockResponse(body = "<html>rien ici</html>"))
            val s = source("private", listOf("infohash", "details"), web.url("/").toString())
            val link = s.toHit(mapOf("infohash" to hash(2), "details" to "page/2"), "Essai", web.url("/").toString())!!.link
            assertEquals(web.url("/page/2").toString(), link)
            val e = assertThrows(java.io.IOException::class.java) { runBlocking { SearchDownloads.resolve(link) } }
            assertTrue(e.message, !e.message.isNullOrBlank())
        }
    }

    @Test fun aHalfOpenSiteThatOnlyGivesHashesKeepsThemWithoutAnyTracker() {
        val link = hit(source("semi-private", listOf("infohash")), "infohash" to hash(3))!!.link
        assertTrue(link, link.startsWith("magnet:") && "tr=" !in link)
    }

    @Test fun itsOwnMagnetIsKeptAsItIsAndPrivate() {
        val magnet = "magnet:?xt=urn:btih:${hash(4)}$own"
        assertEquals(magnet, hit(source("private", listOf("magnet")), "magnet" to magnet)!!.link)
        assertTrue(PrivateTrackers.isClosed(magnet))
        val public = "magnet:?xt=urn:btih:${hash(5)}$own"
        hit(source("public", listOf("magnet")), "magnet" to public)
        assertFalse(PrivateTrackers.isClosed(public))
    }

    @Test fun theMagnetFoundOnItsPageIsPrivateToo() = MockWebServer().use { web ->
        web.start()
        val magnet = "magnet:?xt=urn:btih:${hash(6)}$own"
        web.enqueue(MockResponse.Builder().code(302).addHeader("Location", magnet).build())
        val s = source("private", listOf("download"), web.url("/").toString())
        val link = s.toHit(mapOf("download" to "dl/6"), "Essai", web.url("/").toString())!!.link
        assertEquals(magnet, (runBlocking { SearchDownloads.resolve(link) } as SearchDownloads.Result.Magnet).uri)
        assertTrue(PrivateTrackers.isClosed(magnet))
    }

    @Test fun theHashOnItsDownloadPageGivesNoMagnet() = MockWebServer().use { web ->
        web.start()
        val block = "download: { infohash: { hash: { selector: i.h }, title: { selector: b } } }"
        web.enqueue(MockResponse(body = "<html><b>Essai</b><i class='h'>${hash(7)}</i></html>"))
        val s = source("private", listOf("download"), web.url("/").toString(), block)
        assertThrows(IllegalStateException::class.java) { runBlocking { s.resolveDownload(web.url("/page/7").toString()) } }
        Unit
    }

    @Test fun torznabSaysWhatKindOfSiteItComesFrom() {
        fun item(n: Int, kind: String) = "<item><title>T$n</title>$kind<torznab:attr name='magneturl' value='magnet:?xt=urn:btih:${hash(n)}${own.replace("&", "&amp;")}'/></item>"
        val xml = "<rss xmlns:torznab='x'><channel>" + item(8, "<type>private</type>") + item(9, "<prowlarrindexer id='1' type='semiPrivate'>S</prowlarrindexer>") +
            item(10, "<type>public</type>") + item(11, "") + "</channel></rss>"
        val hits = TorznabSource("Indexeur", "http://127.0.0.1:1/api", "").parse(xml)
        assertEquals(listOf(true, true, false, false), hits.map { it.closed })
        assertEquals(listOf(true, true, false, false), hits.map { PrivateTrackers.isClosed(it.link) })
    }

    @Test fun aSearchFeedAddedByTheUserGivesNoMagnetMadeFromAHash() {
        val xml = "<rss><channel><item><title>T</title><guid>g</guid><infoHash>${hash(12)}</infoHash></item></channel></rss>"
        assertEquals(1, RssSearchSource("Public", "https://x.example/?q={q}").parse(xml).size)
        assertEquals(0, RssSearchSource("Ajouté", "https://x.example/?q={q}&passkey=0123456789abcdef0123", countable = false).parse(xml).size)
        // nothing says that this one is private
        assertEquals(1, RssSearchSource("Ajouté", "https://x.example/?q={q}", countable = false).parse(xml).size)
    }

    @Test fun theRulesOfAPrivateFeedTakeWhatItGives() {
        fun link(closed: Boolean, magnet: String?, torrent: String?) =
            RssMatch(RssFeed("https://x.example/rss", "F"), RssItem("T", "g", magnet, torrent, hash(13), 0, -1, -1, null, null), RssRule("r"), closed).link
        val magnet = "magnet:?xt=urn:btih:${hash(13)}$own"
        assertEquals("https://x.example/1.torrent", link(true, magnet, "https://x.example/1.torrent"))
        assertNull(link(true, null, null))
        assertFalse(PrivateTrackers.isClosed(magnet))
        assertEquals(magnet, link(true, magnet, null))
        assertTrue(PrivateTrackers.isClosed(magnet))
        assertTrue(link(false, null, null)!!.startsWith("magnet:"))
    }

    @Test fun aPrivateFeedKeepsTheLinkGivenWithTheHash() {
        val xml = "<rss><channel><item><title>T</title><guid>g</guid><link>https://x.example/dl.php?id=1</link><infoHash>${hash(14)}</infoHash></item></channel></rss>"
        assertEquals("https://x.example/dl.php?id=1", RssParser.parse(xml, private = true).single().torrentUrl)
        // a public feed's is most often the page of the release: as before
        assertNull(RssParser.parse(xml).single().torrentUrl)
    }

    @Test fun aFeedReadWithACookieIsPrivateAndItsRulesGoOn() {
        val rss = RssAutomation(java.nio.file.Files.createTempDirectory("rss").resolve("rss.json").toFile())
        val f = RssFeed("https://x.example/rss", "F", headers = mapOf("Cookie" to "a=1"))
        assertTrue(rss.isPrivate(f))
        assertTrue(rss.autoDownloads(f))
        assertFalse(rss.isPrivate(f.copy(headers = emptyMap())))
    }

    @Test fun theKeyOfASiteDoesNotFollowARedirectionElsewhere() = MockWebServer().use { web ->
        web.start()
        val port = web.port
        for (send in listOf<suspend (String, Map<String, String>) -> Any>(
            { u, h -> Http.fetch(Http.client, u, headers = h) },
            { u, h -> Http.postJsonWith(Http.client, u, "{}", h) },
        )) {
            web.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:$port/ailleurs").build())
            web.enqueue(MockResponse(body = "fin"))
            runBlocking { send("http://localhost:$port/ici", mapOf("X-Api-Key" to "cle")) }
            assertEquals("cle", web.takeRequest().headers["X-Api-Key"])
            assertNull(web.takeRequest().headers["X-Api-Key"])
        }
    }

    /** A Jackett of the user has a key in its address, whatever the site behind it. */
    @Test fun anItemSaidPublicIsNotKeptClosed() {
        val rss = RssAutomation(java.nio.file.Files.createTempDirectory("rss").resolve("rss.json").toFile())
        val f = RssFeed("http://127.0.0.1:9117/api?apikey=0123456789abcdef0123456789abcdef", "Jackett")
        fun item(type: String) = RssParser.parse("<rss><channel><item><title>T</title><type>$type</type><link>https://x.example/1.torrent</link></item></channel></rss>", private = true).single()
        assertTrue(rss.isPrivate(f))
        assertFalse(rss.closed(f, item("public")))
        assertTrue(rss.closed(f, item("private")))
    }

    /** After a restart nothing remembers the source: the link itself says where it comes from. */
    @Test fun aLinkKeptClosedGivesAClosedMagnet() = MockWebServer().use { web ->
        web.start()
        val magnet = "magnet:?xt=urn:btih:${hash(15)}$own"
        val url = web.url("/dl/15").toString()
        repeat(2) { web.enqueue(MockResponse.Builder().code(302).addHeader("Location", magnet).build()) }
        runBlocking { SearchDownloads.resolve(url) }
        assertFalse(PrivateTrackers.isClosed(magnet))
        PrivateTrackers.keepClosed(url)
        runBlocking { SearchDownloads.resolve(url) }
        assertTrue(PrivateTrackers.isClosed(magnet))
    }

    @Test fun aSignedInPageWithAPasswordFieldIsNotASignInPage() {
        val field = "<input type='password'>"
        assertTrue(SignInPages.isForm("<form>$field</form>"))
        assertFalse(SignInPages.isForm("<a href='/logout.php'>x</a><form>$field</form>"))
    }
}
