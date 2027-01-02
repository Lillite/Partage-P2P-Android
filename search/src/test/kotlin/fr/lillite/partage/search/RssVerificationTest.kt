package fr.lillite.partage.search

import fr.lillite.partage.core.NeedsVerification
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** FX-28, FX-29, FX-31: a feed held by a site's check, and read again once the user passed it. */
class RssVerificationTest {
    private val site = MockWebServer()
    private val asked = AtomicInteger()
    private val rss = RssAutomation(File(Files.createTempDirectory("fx28").toFile(), "rss.json"))
    private val host get() = site.hostName

    @Before fun start() {
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked.incrementAndGet()
                return if ("cf_clearance=ok" in request.headers["Cookie"].orEmpty()) MockResponse.Builder().body(FEED).build()
                else MockResponse.Builder().code(403).setHeader("cf-mitigated", "challenge").body("Just a moment").build()
            }
        }
        site.start()
    }

    @After fun stop() {
        SiteAccess.forget(host)
        site.close()
    }

    private fun refresh(verified: Set<String>? = null) = runBlocking { rss.refresh(verified = verified) }

    @Test fun aCheckedFeedSaysWhichPageToOpenAndIsReadAtOnceOnceItIsPassed() {
        val url = site.url("/rss").toString()
        val feed = rss.addFeed(url, "Site", account = false)
        refresh()
        assertEquals(url, RssFeedConnector(rss).sources().single().verifyUrl)
        assertEquals(1, asked.get())
        // the pause after a failure holds a usual pass
        refresh()
        assertEquals(1, asked.get())
        SiteAccess.save(host, "cf_clearance=ok", "Navigateur")
        refresh(setOf(feed.url))
        assertEquals(2, asked.get())
        val read = RssFeedConnector(rss).sources().single()
        assertNull(read.error)
        assertNull(read.verifyUrl)
        assertEquals(1, read.itemCount)
        // nothing more to ask for: a second « verified » pass leaves the site alone
        refresh(setOf(feed.url))
        assertEquals(2, asked.get())
    }

    @Test fun onlyTheFeedsOfThePassedSiteAreRead() {
        rss.addFeed(site.url("/a").toString(), "A", account = false)
        val b = rss.addFeed(site.url("/b").toString(), "B", account = false)
        refresh()
        assertEquals(2, asked.get())
        refresh(setOf(b.url))
        assertEquals(3, asked.get())
        assertEquals(listOf(1, 2), rss.feeds.map { rss.health(it).failures })
    }

    @Test fun aPrivateFeedOpensItsSitesFrontPageAndIsReadWithoutItsInterval() {
        val feed = rss.addFeed(site.url("/rss?passkey=abcdef0123456789abcdef").toString(), "Compte", account = true)
        refresh()
        assertEquals("http://$host:${site.port}/", rss.health(feed).verifyUrl)
        SiteAccess.save(host, "cf_clearance=ok", "Navigateur")
        refresh()
        assertEquals("its interval holds a usual pass", 1, asked.get())
        refresh(setOf(feed.url))
        assertEquals(2, asked.get())
        assertNull(rss.health(feed).error)
    }

    @Test fun aReadingThatFailedInTheMeantimeDoesNotCancelTheOneThatFollowsTheCheck() {
        val feed = rss.addFeed(site.url("/rss").toString(), "Site", account = false)
        refresh()
        val checked = site.dispatcher
        site.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse(code = 500) }
        runBlocking { rss.refresh(force = true) }
        assertNull(rss.health(feed).verifyUrl)
        site.dispatcher = checked
        SiteAccess.save(host, "cf_clearance=ok", "Navigateur")
        refresh(setOf(feed.url))
        assertNull(rss.health(feed).error)
    }

    @Test fun anAddressWithAKeyIsNeverTheOneToOpen() {
        fun opened(page: String, account: Boolean): String? {
            val own = RssAutomation(File(Files.createTempDirectory("fx28").toFile(), "rss.json"))
            val feed = own.addFeed("site:essai", "Essai", account = account)
            runBlocking { own.refresh(siteRecent = { throw NeedsVerification(page, "Vérification Cloudflare") }) }
            return own.health(feed).verifyUrl
        }
        assertEquals("https://site.example/", opened("https://site.example/api/torrents/filter?api_token=abcdef0123456789", false))
        assertEquals("https://site.example/", opened("https://site.example/browse?autre=valeur", true))
        assertEquals("https://site.example:8443/", opened("https://nom:motdepasse@site.example:8443/rss", false))
        assertEquals("https://site.example/login", opened("https://site.example/login", true))
        assertEquals("https://site.example/latest?page=1", opened("https://site.example/latest?page=1", false))
        // the search too: the key stays out of the exception itself
        val said = runCatching { Http.client.newCall(okhttp3.Request.Builder().url(site.url("/api?api_token=abcdef0123456789")).build()).execute().close() }.exceptionOrNull()
        assertEquals("http://$host:${site.port}/", (said as NeedsVerification).url)
    }

    @Test fun aPageToOpenNeverHoldsAKey() {
        assertEquals("https://site.example/", pageToOpen("https://site.example/api/torznab?apikey=abcdef0123456789&t=search"))
        assertEquals("https://site.example/", pageToOpen("https://site.example/rss/12.abcdefghijklmnopqrstuvwxyz012345"))
        assertEquals("https://site.example/", pageToOpen("https://nom:secret@site.example/"))
        assertEquals("https://site.example/login.php", pageToOpen("https://site.example/login.php"))
        // what a web page accepts and a strict reader refuses
        assertEquals("https://site.example/", pageToOpen("https://nom:se|cret@site.example/"))
        assertEquals("https://mon_site.example:8443/", pageToOpen("https://mon_site.example:8443/rss?passkey=abcdef0123456789&q={a|b}"))
        assertEquals("about:blank", pageToOpen("pas une adresse"))
        assertEquals("site.example", siteOf("https://site.example/?q=a|b"))
    }

    @Test fun aUsualErrorAsksForNoCheck() {
        site.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse(code = 404) }
        val feed = rss.addFeed(site.url("/rss").toString(), "Site", account = false)
        refresh()
        assertTrue(rss.health(feed).error != null)
        assertNull(rss.health(feed).verifyUrl)
    }

    @Test fun theLogTellsTheAgeOfARefusedAccessAndNeverItsCookies() {
        val pass = SiteAccess.Pass("site.example", mapOf("cf_clearance" to "secret"), "Navigateur", 0)
        val line = pass.refused("Vérification Cloudflare", now = 42 * 60_000L)
        assertTrue(line, "42 min, avec le cookie" in line)
        assertFalse(line, "secret" in line)
        assertTrue("sans le cookie" in pass.copy(cookies = mapOf("a" to "1")).refused("Captcha"))
    }

    private companion object {
        const val FEED = """<?xml version="1.0"?><rss version="2.0"><channel><title>Site</title><item><title>Debian 13</title>
            <guid>1</guid><link>magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01</link></item></channel></rss>"""
    }
}
