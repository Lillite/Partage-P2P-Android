package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxException
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.SeedboxRefused
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Un client qui refuse le mot de passe n'est plus interrogé tout seul ; un client injoignable l'est de moins en moins. */
class RemotePollingTest {
    private val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()

    /** A client that answers every call with [code] and [body]; its calls are counted. */
    private class Refusing(val code: Int, val body: String = "") : Dispatcher() {
        val calls = AtomicInteger()

        override fun dispatch(request: RecordedRequest): MockResponse {
            calls.incrementAndGet()
            return MockResponse.Builder().code(code).body(body).build()
        }
    }

    /** The page left open on a client: what it asks until it stops by itself, at most ten readings. */
    private suspend fun callsOf(kind: SeedboxKind, secret: String, d: Refusing): Int = serve(d).use { s ->
        val c = SeedboxConfig("1", "Boîte", kind, s.url("/").toString(), "admin", secret)
        val client = Remotes.client(c, http = http)!!
        val refusals = RemoteRefusals()
        var left = 10
        val page = RemotePolling(refusals) {}
        val read: suspend () -> Throwable? = { runCatching { client.status() }.exceptionOrNull() }
        page.run(c, read) { --left > 0 }
        assertNotNull("le refus est gardé", refusals.of(c))
        // the page closed then opened again: nothing more is asked
        page.run(c, read) { --left > 0 }
        d.calls.get()
    }

    @Test fun aRefusedPasswordIsTriedOnce() = runTest {
        assertEquals("qBittorrent 4 et 5", 1, callsOf(SeedboxKind.QBITTORRENT, "faux", Refusing(200, "Fails.")))
        assertEquals("qBittorrent, 401", 1, callsOf(SeedboxKind.QBITTORRENT, "faux", Refusing(401)))
        assertEquals("qBittorrent, adresse déjà bloquée", 1, callsOf(SeedboxKind.QBITTORRENT, "faux", Refusing(403)))
        assertEquals("qBittorrent, clé d'API", 1, callsOf(SeedboxKind.QBITTORRENT, "qbt_faux", Refusing(403)))
        assertEquals("Transmission", 1, callsOf(SeedboxKind.TRANSMISSION, "faux", Refusing(401)))
        assertEquals("Transmission, adresse non autorisée", 1, callsOf(SeedboxKind.TRANSMISSION, "faux", Refusing(403)))
    }

    @Test fun anotherPasswordOrTheUserAsksAgain() {
        val r = RemoteRefusals()
        val c = SeedboxConfig("1", "Boîte", SeedboxKind.QBITTORRENT, "https://boite.example.org", "admin", "faux")
        assertTrue(r.note(c, SeedboxRefused("refusé")))
        assertEquals("refusé", r.of(c))
        assertEquals("un autre nom ou la notification ne change rien au refus", "refusé", r.of(c.copy(name = "Autre", notifyFinished = true)))
        assertNull(r.of(c.copy(secret = "bon")))
        r.forget(c)
        assertNull(r.of(c))
    }

    @Test fun anUnreachableClientIsAskedLessAndLessOften() = runTest {
        val c = SeedboxConfig("1", "Boîte", SeedboxKind.QBITTORRENT, "https://boite.example.org", "admin", "x")
        val waits = mutableListOf<Long>()
        var n = 0
        RemotePolling(RemoteRefusals()) { waits += it }.run(c, { if (++n in 2..8) SeedboxException("injoignable") else null }) { n < 10 }
        assertEquals(listOf<Long>(2_000, 4_000, 8_000, 16_000, 32_000, 60_000, 60_000, 60_000, 2_000), waits)
    }
}
