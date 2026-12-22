package fr.lillite.partage.search

import fr.lillite.partage.core.LocalHosts
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** LD-41 (BU-174): search sites on I2P, through the I2P router's HTTP proxy only. */
class I2pSitesTest {
    /** Every name the client asked a DNS server for. */
    private val asked = CopyOnWriteArrayList<String>()
    private val recordingDns = Dns { host ->
        asked += host
        Dns.SYSTEM.lookup(host)
    }

    /** The app's own client (guard, proxy selector, protections), with a DNS that records what it is asked. */
    private val client = Http.client.newBuilder().dns(recordingDns).build()

    @After fun noRouter() { I2pSites.proxy = null }

    private fun router(server: MockWebServer) {
        I2pSites.proxy = { InetSocketAddress("127.0.0.1", server.port) }
    }

    @Test fun i2pNames() {
        assertTrue(I2pSites.isI2p("tracker.example.i2p"))
        assertTrue(I2pSites.isI2p("ukeu3k5oycgaauneqgtnvselmt4yemvoilkln7jpvamvfx7dnkdq.b32.i2p"))
        assertTrue(I2pSites.isI2p("Site.I2P."))
        assertFalse(I2pSites.isI2p(".i2p"))
        assertFalse(I2pSites.isI2p("i2p"))
        assertFalse(I2pSites.isI2p("i2p.example.org"))
        assertFalse(I2pSites.isI2p("example.i2p.org"))
        assertFalse(I2pSites.isI2p(null))
        assertTrue(I2pSites.isI2pUrl("http://site.i2p/search?q={q}"))
        assertFalse(I2pSites.isI2pUrl("https://geti2p.net/"))
    }

    /** Plain HTTP may be typed for an I2P site (encrypted by I2P), never for an Internet one. */
    @Test fun plainHttpAllowedOnI2pOnly() {
        assertTrue(LocalHosts.allowedUrl("http://site.i2p/search?q={q}"))
        assertTrue(LocalHosts.allowedUrl("http://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrst.b32.i2p/"))
        assertFalse(LocalHosts.allowedUrl("http://example.org/search"))
        assertFalse(LocalHosts.allowedUrl("http://i2p.example.org/"))
        assertTrue(LocalHosts.allowedUrl("https://example.org/search"))
    }

    /** The request goes to the router's proxy, in absolute form, and no DNS server is ever asked the name. */
    @Test fun i2pRequestGoesThroughTheRouterOnly() {
        MockWebServer().use { proxy ->
            proxy.enqueue(MockResponse.Builder().body("ok").build())
            proxy.start()
            router(proxy)
            val text = runBlocking { Http.get(client, "http://site.i2p/search?q=debian") }
            assertEquals("ok", text)
            val r = proxy.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("site.i2p", r.url.host)
            assertEquals("debian", r.url.queryParameter("q"))
            assertTrue("absolute form for a proxy: ${r.requestLine}", r.requestLine.startsWith("GET http://site.i2p/search"))
            assertTrue("no DNS for an I2P name: $asked", asked.none { I2pSites.isI2p(it) })
        }
    }

    /** No router: refused at once, nothing leaves (no DNS, no direct connection), and the message says what to do. */
    @Test fun noRouterRefusesWithoutAnyLookup() {
        I2pSites.proxy = { null }
        try {
            runBlocking { Http.get(client, "http://site.i2p/search?q=x") }
            fail("an I2P site must not be reached without a router")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("site.i2p") && e.message!!.contains("I2P"))
        }
        assertTrue("no DNS: $asked", asked.isEmpty())
        // the proxy selector's last safety: never a direct connection for an I2P name
        val p = I2pSites.selector.select(URI("http://site.i2p/"))
        assertEquals(Proxy.Type.HTTP, p.single().type())
        assertTrue((p.single().address() as InetSocketAddress).isUnresolved)
    }

    /** Sites on the Internet are not sent to the I2P router. */
    @Test fun internetSitesKeepTheirRoute() {
        MockWebServer().use { proxy ->
            proxy.start()
            router(proxy)
            val p = I2pSites.selector.select(URI("https://example.org/"))
            assertTrue(p.none { (it.address() as? InetSocketAddress)?.port == proxy.port })
            // and a real request to a site of the network goes to that site, not to the router
            MockWebServer().use { site ->
                site.enqueue(MockResponse.Builder().body("direct").build())
                site.start()
                assertEquals("direct", runBlocking { Http.get(client, site.url("/").toString()) })
                assertEquals(1, site.requestCount)
            }
            assertEquals(0, proxy.requestCount)
        }
    }

    /** The router's own error pages are said in words: unknown name, or site not reachable yet. */
    @Test fun routerErrorsInWords() {
        MockWebServer().use { proxy ->
            proxy.enqueue(MockResponse.Builder().code(500).body("<html><title>i2pd HTTP proxy</title>Host not found in addressbook</html>").build())
            proxy.enqueue(MockResponse.Builder().code(504).body("<html><title>i2pd HTTP proxy</title>Can't create stream</html>").build())
            proxy.enqueue(MockResponse.Builder().code(500).body("internal error of the site").build())
            proxy.start()
            router(proxy)
            val unknown = runCatching { runBlocking { Http.get(client, "http://unknown.i2p/") } }.exceptionOrNull()
            assertTrue(unknown?.message, unknown?.message.orEmpty().contains("unknown.i2p") && unknown?.message.orEmpty().contains(".b32.i2p"))
            val down = runCatching { runBlocking { Http.get(client, "http://down.i2p/") } }.exceptionOrNull()
            assertTrue(down?.message, down?.message.orEmpty().contains("down.i2p") && down?.message.orEmpty().contains("504"))
            // a site's own error is not the router's
            val site = runCatching { runBlocking { Http.get(client, "http://broken.i2p/") } }.exceptionOrNull()
            assertTrue(site?.message, site?.message.orEmpty().startsWith("HTTP 500"))
        }
    }

    /** The router not answering yet (starting): said as such, not as a bare « connection refused ». */
    @Test fun routerNotReadyYet() {
        val closed = java.net.ServerSocket(0).use { it.localPort }
        I2pSites.proxy = { InetSocketAddress("127.0.0.1", closed) }
        val e = runCatching { runBlocking { Http.get(client, "http://site.i2p/") } }.exceptionOrNull()
        assertTrue(e?.message, e?.message.orEmpty().contains("site.i2p") && e?.message.orEmpty().contains("I2P"))
    }

    /** A real source of the app (a page of magnets) searched on I2P: its results arrive through the router. */
    @Test fun pageSourceSearchesOnI2p() {
        MockWebServer().use { proxy ->
            val magnet = "magnet:?xt=urn:btih:" + "ab".repeat(20) + "&dn=Debian+13"
            proxy.enqueue(MockResponse.Builder().body("<html><a href=\"$magnet\">Debian 13</a></html>").build())
            proxy.start()
            router(proxy)
            val src = MagnetPageSource("Site I2P", "http://search.i2p/?q={q}", client = client)
            val hits = runBlocking { src.search(SearchQuery("debian 13")).toList() }
            assertEquals(1, hits.size)
            assertTrue(hits.single().link.startsWith("magnet:?xt=urn:btih:abab"))
            assertEquals("search.i2p", proxy.takeRequest(5, TimeUnit.SECONDS)!!.url.host)
            assertTrue(asked.none { I2pSites.isI2p(it) })
        }
    }

    /** The I2P chip of the network selector picks the sources whose site is on I2P, by the address the user gave. */
    @Test fun sourcesOnI2pAreRecognised() {
        val addresses = mapOf("Sur I2P" to "http://search.i2p/?q={q}", "Sur Internet" to "https://example.org/?q={q}")
        val onI2p = MagnetPageSource("Sur I2P", "http://search.i2p/?q={q}")
        val onWeb = MagnetPageSource("Sur Internet", "https://example.org/?q={q}")
        val unknown = MagnetPageSource("Sans adresse", "https://example.net/?q={q}")
        assertTrue(I2pSites.onI2p(onI2p) { addresses[it] })
        assertFalse(I2pSites.onI2p(onWeb) { addresses[it] })
        assertFalse(I2pSites.onI2p(unknown) { addresses[it] })
    }

    /** Clients made from the app's client (downloads, seedboxes) keep the I2P route. */
    @Test fun derivedClientsKeepTheRoute() {
        MockWebServer().use { proxy ->
            proxy.enqueue(MockResponse.Builder().body("x").build())
            proxy.start()
            router(proxy)
            val derived = client.newBuilder().followRedirects(false).build()
            derived.newCall(Request.Builder().url("http://site.i2p/file.torrent").build()).execute().use { assertEquals(200, it.code) }
            assertEquals("site.i2p", proxy.takeRequest(5, TimeUnit.SECONDS)!!.url.host)
        }
    }

    /** An I2P site redirecting to the Internet is refused before any lookup or connection there. */
    @Test fun redirectionOutOfI2pIsRefused() {
        MockWebServer().use { proxy ->
            proxy.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://piege.example/suivi").build())
            proxy.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://piege.example/suivi").build())
            proxy.start()
            router(proxy)
            for (u in listOf("http://site.i2p/a", "http://site.i2p/b")) {
                val e = runCatching { runBlocking { Http.get(client, u) } }.exceptionOrNull()
                assertTrue(e?.message, e?.message.orEmpty().contains("piege.example") && e?.message.orEmpty().contains("site.i2p"))
            }
            assertTrue("never asked: $asked", asked.none { it.contains("piege") })
            assertEquals(2, proxy.requestCount)
        }
    }

    /** An Internet site redirecting to I2P: refused without a router, followed through it otherwise. */
    @Test fun redirectionIntoI2pNeedsTheRouter() {
        MockWebServer().use { site ->
            site.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://cible.i2p/").build())
            site.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://cible.i2p/").build())
            site.start()
            I2pSites.proxy = { null }
            val e = runCatching { runBlocking { Http.get(client, site.url("/").toString()) } }.exceptionOrNull()
            assertTrue(e?.message, e?.message.orEmpty().contains("cible.i2p"))
            assertTrue("no DNS: $asked", asked.none { I2pSites.isI2p(it) || it.endsWith(".invalid") })
            MockWebServer().use { proxy ->
                proxy.enqueue(MockResponse.Builder().body("par le routeur").build())
                proxy.start()
                router(proxy)
                assertEquals("par le routeur", runBlocking { Http.get(client, site.url("/").toString()) })
                assertEquals("cible.i2p", proxy.takeRequest(5, TimeUnit.SECONDS)!!.url.host)
            }
        }
    }

    /** The app's DNS (system, then encrypted DNS) never hears of an I2P name, nor of the « .invalid » placeholder. */
    @Test fun dnsNeverAskedAnI2pName() {
        MockWebServer().use { doh ->
            doh.start()
            val system = CopyOnWriteArrayList<String>()
            val dns = FallbackDns(
                listOf(doh.url("/dns-query").toString()),
                Dns { h ->
                    system += h
                    throw java.net.UnknownHostException(h)
                },
            )
            for (h in listOf("site.i2p", "abcd.b32.i2p", "i2p.invalid")) {
                val e = runCatching { dns.lookup(h) }.exceptionOrNull()
                assertTrue(e is java.net.UnknownHostException)
            }
            assertFalse(dns.distrust("site.i2p"))
            assertTrue("system DNS: $system", system.isEmpty())
            assertEquals(0, doh.requestCount)
        }
    }

    /** A name the proxy selector cannot read (« a_b.i2p ») is refused rather than sent straight out. */
    @Test fun unreadableI2pNameRefused() {
        MockWebServer().use { proxy ->
            proxy.start()
            router(proxy)
            val e = runCatching { runBlocking { Http.get(client, "http://a_b.i2p/") } }.exceptionOrNull()
            assertTrue(e?.message, e?.message.orEmpty().contains("a_b.i2p"))
            assertEquals(0, proxy.requestCount)
            assertTrue(asked.isEmpty())
        }
    }

    /** A .torrent on I2P is fetched by the search's client (the router), never by the engine's own fetch. */
    @Test fun i2pTorrentLinksGoThroughTheSearchClient() {
        assertTrue(SearchDownloads.handles("http://site.i2p/telecharger/1.torrent"))
        assertFalse(SearchDownloads.handles("https://example.org/1.torrent"))
        MockWebServer().use { proxy ->
            proxy.enqueue(MockResponse.Builder().body("d4:infod4:name1:aee").build())
            proxy.start()
            router(proxy)
            val r = runBlocking { SearchDownloads.resolve("http://site.i2p/telecharger/1.torrent", client) }
            assertTrue(r is SearchDownloads.Result.Torrent)
            assertEquals("site.i2p", proxy.takeRequest(5, TimeUnit.SECONDS)!!.url.host)
        }
    }

    /** The router's address as typed: « hôte:port », the « http://… » form of the I2P guides, never a path nor an I2P name. */
    @Test fun proxyAsTyped() {
        assertEquals(4444, I2pSites.parseProxy("127.0.0.1:4444")!!.port)
        assertFalse(I2pSites.parseProxy("127.0.0.1:4444")!!.isUnresolved)
        assertFalse(I2pSites.parseProxy("http://127.0.0.1:4444/")!!.isUnresolved)
        assertFalse(I2pSites.parseProxy("localhost:4444")!!.isUnresolved)
        assertEquals("127.0.0.1", I2pSites.parseProxy("localhost:4444")!!.address.hostAddress)
        assertFalse(I2pSites.parseProxy("[::1]:4444")!!.isUnresolved)
        assertTrue(I2pSites.parseProxy("nas.local:4444")!!.isUnresolved)
        assertNull(I2pSites.parseProxy("127.0.0.1"))
        assertNull(I2pSites.parseProxy("127.0.0.1:0"))
        assertNull(I2pSites.parseProxy("127.0.0.1:70000"))
        assertNull(I2pSites.parseProxy("http://127.0.0.1:4444/proxy"))
        assertNull(I2pSites.parseProxy("routeur.i2p:4444"))
    }
}

