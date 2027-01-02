package fr.lillite.partage.search

import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class BlockedSitesTest {
    private fun dohAnswer(ip: String, type: Int = 1) =
        """{"Status":0,"Answer":[{"name":"yts.pw","type":$type,"TTL":120,"data":"$ip"}]}"""

    @Test fun blockedNameResolvedOverEncryptedDns() {
        MockWebServer().use { doh ->
            doh.enqueue(MockResponse.Builder().body(dohAnswer("203.0.113.7")).build())
            doh.enqueue(MockResponse.Builder().body("""{"Status":0}""").build())
            doh.start()
            val failing = Dns { throw UnknownHostException(it) }
            val dns = FallbackDns(listOf(doh.url("/dns-query").toString()), failing)
            val a = dns.lookup("yts.pw")
            assertEquals(listOf("203.0.113.7"), a.map { it.hostAddress })
            assertEquals("yts.pw", a[0].hostName)
            assertTrue(doh.takeRequest().url.queryParameter("type") == "A")
            // Cached: no new request.
            assertEquals(listOf("203.0.113.7"), dns.lookup("yts.pw").map { it.hostAddress })
            assertEquals(2, doh.requestCount)
        }
    }

    /** DG-72: what the app's web page asks when a site did not open by the phone's own answer. */
    @Test fun anotherWayOnlyWhenEncryptedDnsKnowsOne() {
        fun asked(phone: Dns, encrypted: String?, name: String = "site.example"): Boolean = MockWebServer().use { doh ->
            doh.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest) =
                    if (encrypted != null && request.url.queryParameter("type") == "A") MockResponse.Builder().body(dohAnswer(encrypted)).build()
                    else MockResponse.Builder().body("{\"Status\":0}").build()
            }
            doh.start()
            FallbackDns(listOf(doh.url("/dns-query").toString()), phone).otherWay(name)
        }
        fun says(ip: String) = Dns { listOf(InetAddress.getByName(ip)) }
        assertTrue("the phone itself", asked(says("127.0.0.1"), "203.0.113.7"))
        assertTrue("no address", asked(Dns { throw UnknownHostException(it) }, "203.0.113.7"))
        assertTrue("the operator's own server", asked(says("192.0.2.9"), "203.0.113.7"))
        assertFalse("the same address: the site itself is down", asked(says("203.0.113.7"), "203.0.113.7"))
        assertFalse("nothing better", asked(says("127.0.0.1"), null))
        assertFalse("an address, not a name", asked(says("127.0.0.1"), "203.0.113.7", "192.168.1.20"))
        assertFalse("the phone's own name", asked(says("127.0.0.1"), "203.0.113.7", "localhost"))
        assertFalse("never asked of a DNS server", asked(says("127.0.0.1"), "203.0.113.7", "site.i2p"))
    }

    /** DG-72: a site that is merely down is not « blocked » because the phone has no IPv6 or got one address out of two. */
    @Test fun theSamePlaceSeenDifferentlyIsNotABlock() {
        fun told(v4: String, phone: List<String>): Boolean = MockWebServer().use { doh ->
            doh.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest) = MockResponse.Builder()
                    .body(if (request.url.queryParameter("type") == "A") v4 else dohAnswer("2001:db8::7", 28)).build()
            }
            doh.start()
            FallbackDns(listOf(doh.url("/dns-query").toString()), Dns { phone.map(InetAddress::getByName) }).otherWay("site.example")
        }
        fun asked(vararg phone: String) = told(dohAnswer("203.0.113.7"), phone.toList())
        fun askedV6(phone: String) = told("""{"Status":0}""", listOf(phone))
        assertFalse("IPv4 only", asked("203.0.113.7"))
        assertFalse("IPv6 only", asked("2001:db8::7"))
        assertFalse("one address in common", asked("203.0.113.8", "203.0.113.7"))
        assertTrue("another server", asked("192.0.2.9"))
        assertTrue("a site on IPv6 only", askedV6("192.0.2.9"))
        assertFalse("a site on IPv6 only, unchanged", askedV6("2001:db8::7"))
    }

    /** DG-72: a page left open for long still goes to the site, not to the operator's server. */
    @Test fun theRightAddressLastsAsLongAsThePage() {
        var now = 0L
        val operator = Dns { listOf(InetAddress.getByName("192.0.2.9")) }
        val doh = MockWebServer()
        doh.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest) =
                MockResponse.Builder().body(if (request.url.queryParameter("type") == "A") dohAnswer("203.0.113.7") else """{"Status":0}""").build()
        }
        doh.start()
        val dns = FallbackDns(listOf(doh.url("/dns-query").toString()), operator, { now })
        assertTrue(dns.otherWay("site.example"))
        now += 3_600_000
        assertEquals("the phone's answer is back", "192.0.2.9", dns.lookup("site.example").single().hostAddress)
        assertEquals("203.0.113.7", dns.encrypted("site.example").single().hostAddress)
        doh.close()
        now += 3_600_000
        assertEquals("encrypted DNS out of reach: the last answer", "203.0.113.7", dns.encrypted("site.example").single().hostAddress)
    }

    @Test fun sinkholeAnswerIsNotTrusted() {
        MockWebServer().use { doh ->
            doh.enqueue(MockResponse.Builder().body(dohAnswer("198.51.100.4")).build())
            doh.enqueue(MockResponse.Builder().body("""{"Status":0}""").build())
            doh.start()
            val sinkhole = Dns { listOf(InetAddress.getByName("127.0.0.1")) }
            val dns = FallbackDns(listOf(doh.url("/dns-query").toString()), sinkhole)
            assertEquals("198.51.100.4", dns.lookup("feed.animetosho.org")[0].hostAddress)
        }
    }

    @Test fun normalAnswerSkipsEncryptedDns() {
        val ok = Dns { listOf(InetAddress.getByName("192.0.2.1")) }
        val dns = FallbackDns(listOf("https://127.0.0.1:1/never"), ok)
        assertEquals("192.0.2.1", dns.lookup("nyaa.si")[0].hostAddress)
    }

    @Test(expected = UnknownHostException::class)
    fun unknownEverywhereFails() {
        MockWebServer().use { doh ->
            doh.enqueue(MockResponse.Builder().body("""{"Status":3}""").build())
            doh.enqueue(MockResponse.Builder().body("""{"Status":3}""").build())
            doh.start()
            FallbackDns(listOf(doh.url("/q").toString()), Dns { throw UnknownHostException(it) }).lookup("nope.invalid")
        }
    }

    @Test fun ytsTriesNextMirror() = runTest {
        MockWebServer().use { dead ->
            MockWebServer().use { live ->
                dead.enqueue(MockResponse.Builder().body("<html>parked</html>").build())
                live.enqueue(MockResponse.Builder().body("""{"status":"ok","data":{"movies":[{"title_long":"Film (2020)","url":"u","torrents":[{"hash":"0123456789abcdef0123456789abcdef01234567","quality":"1080p","type":"web","size_bytes":1000,"seeds":5,"peers":1}]}]}}""").build())
                live.enqueue(MockResponse.Builder().body("""{"status":"ok","data":{"movie_count":0}}""").build())
                dead.start(); live.start()
                val yts = YtsSource(listOf(dead.url("").toString().trimEnd('/'), live.url("").toString().trimEnd('/')))
                assertEquals(1, yts.search(SearchQuery("film")).toList().size)
                // The mirror that answered is asked first next time.
                yts.search(SearchQuery("film")).toList()
                assertEquals(1, dead.requestCount)
                assertEquals(2, live.requestCount)
            }
        }
    }

    @Test fun torrentsCsvSkipsShortQueriesAndRetriesSmallerPage() = runTest {
        MockWebServer().use { s ->
            s.enqueue(MockResponse.Builder().code(400).body("bad").build())
            s.enqueue(MockResponse.Builder().body("""{"torrents":[{"name":"Ubuntu","infohash":"0123456789abcdef0123456789abcdef01234567","size_bytes":1,"seeders":1,"leechers":0}]}""").build())
            s.start()
            val src = TorrentsCsvSource(s.url("").toString().trimEnd('/'))
            assertTrue(src.search(SearchQuery("vf")).toList().isEmpty())
            assertEquals(0, s.requestCount)
            assertEquals(1, src.search(SearchQuery("ubuntu")).toList().size)
            s.takeRequest()
            assertEquals("25", s.takeRequest().url.queryParameter("size"))
        }
    }

    /** DG-61 : un site bloqué ne mène jamais au téléphone lui-même ; un nom local, si. */
    @Test fun aBlockedSiteNeverLeadsToThePhoneItself() {
        val sinkhole = Dns { listOf(InetAddress.getByName("::1")) }
        MockWebServer().use { doh ->
            repeat(4) { doh.enqueue(MockResponse.Builder().body("""{"Status":3}""").build()) }
            doh.start()
            val dns = FallbackDns(listOf(doh.url("/dns-query").toString()), sinkhole)
            org.junit.Assert.assertThrows(UnknownHostException::class.java) { dns.lookup("site-bloque.example") }
            val asked = doh.requestCount
            assertTrue(dns.lookup("localhost").single().isLoopbackAddress)
            assertEquals("a local name is not asked of the Internet", asked, doh.requestCount)
            val silent = FallbackDns(listOf(doh.url("/dns-query").toString()), Dns { throw UnknownHostException(it) })
            org.junit.Assert.assertThrows(UnknownHostException::class.java) { silent.lookup("localhost") }
            assertFalse(silent.distrust("localhost"))
            assertEquals(asked, doh.requestCount)
        }
    }
}
