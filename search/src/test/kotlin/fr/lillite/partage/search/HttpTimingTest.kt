package fr.lillite.partage.search

import fr.lillite.partage.core.Journal
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.EventListener
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** PF-F3, PF-F5, PF-F6: the shared client's limits, and where each request's time went. */
class HttpTimingTest {
    @After fun back() {
        Journal.level = Journal.Level.INFO
    }

    @Test fun dispatcherKeepsOkHttpsLimits() {
        assertEquals(64, Http.client.dispatcher.maxRequests)
        assertEquals(5, Http.client.dispatcher.maxRequestsPerHost)
    }

    /** Off, nothing is made: no cost per request. */
    @Test fun noListenerWithoutTheDetailedJournal() {
        Journal.level = Journal.Level.INFO
        val call = Http.client.newCall(Request.Builder().url("https://example.org/").build())
        assertSame(EventListener.NONE, HttpTiming.create(call))
    }

    /** On: each request writes its times; the second one to the same site reuses the connection (PF-F6). */
    @Test fun eachRequestSaysWhereItsTimeWentAndReusesTheConnection() = runBlocking {
        Journal.level = Journal.Level.DEBUG
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body("ok").build()) }
            server.start()
            val url = server.url("/a").toString()
            assertEquals("ok", Http.get(Http.client, url))
            assertEquals("ok", Http.get(Http.client, url))
            val lines = Journal.recent().filter { "Minutage " + server.hostName in it }
            assertEquals(lines.joinToString("\n"), 2, lines.size)
            assertTrue(lines[0], "nouvelle connexion" in lines[0] && "connexion " in lines[0] && "total " in lines[0])
            assertTrue(lines[1], "connexion réutilisée" in lines[1])
            assertTrue(lines[1], "http/1.1" in lines[1])
        }
    }

    @Test fun lineOfAReusedConnectionHasNoLookup() {
        var now = 0L
        val t = HttpTiming.Timing { now }
        now = 12_000_000
        t.firstByteMs = 12
        t.acquired = true
        val line = t.line("example.org", null)
        assertEquals("Minutage example.org : premier octet 12 ms · total 12 ms · connexion réutilisée", line)
    }

    /** A call that fails before any connection (name unknown, kill switch) is not called « reused ». */
    @Test fun failureBeforeAnyConnection() {
        val t = HttpTiming.Timing { 0L }
        assertEquals("Minutage x.invalid : total 0 ms · aucune connexion · échec IOException", t.line("x.invalid", java.io.IOException("x")))
    }
}
