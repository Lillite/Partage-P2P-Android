package fr.lillite.partage.search

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * CX-18: every HTTP client of the app races the addresses of a name (Happy Eyeballs, RFC 8305):
 * an address that never answers costs a quarter of a second, not the whole connection timeout.
 */
class HappyEyeballsTest {
    /** Listens on [ip]:[port] with a full queue: the system drops every new connection attempt, as a dead route does. */
    private fun blackHole(ip: String, port: Int): List<AutoCloseable> {
        val server = ServerSocket()
        server.bind(InetSocketAddress(ip, port), 1)
        // fills the accept queue (never accepted): later attempts get no answer at all
        val fillers = (1..3).mapNotNull { runCatching { Socket().apply { connect(InetSocketAddress(ip, port), 500) } }.getOrNull() }
        return fillers + server
    }

    private fun timeTo(client: OkHttpClient, url: String): Long {
        val t0 = System.nanoTime()
        client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(200, it.code) }
        return (System.nanoTime() - t0) / 1_000_000
    }

    @Test fun deadFirstAddressFallsBackQuickly() {
        MockWebServer().use { site ->
            repeat(2) { site.enqueue(MockResponse.Builder().body("ok").build()) }
            site.start(InetAddress.getByName("127.0.0.1"), 0)
            val hole = blackHole("127.0.0.2", site.port)
            try {
                // the name gives the dead address first, as a broken IPv6 route would
                val dns = Dns { listOf(InetAddress.getByName("127.0.0.2"), InetAddress.getByName("127.0.0.1")) }
                val url = "http://partage-test.localhost:${site.port}/"
                val app = Http.client.newBuilder().dns(dns).connectTimeout(3, TimeUnit.SECONDS).build()
                val before = timeTo(app.newBuilder().fastFallback(false).connectionPool(okhttp3.ConnectionPool()).build(), url)
                val after = timeTo(app.newBuilder().connectionPool(okhttp3.ConnectionPool()).build(), url)
                println("Mesure CX-18 : adresse muette en premier, réponse en $after ms (sans course : $before ms)")
                fr.lillite.partage.core.MeasureLog.note("cx_happy_eyeballs_ms" to after)
                assertTrue("le client de l'appli fait la course des adresses", Http.client.fastFallback)
                assertTrue("repli en moins d'une seconde ($after ms)", after < 1_000)
                assertTrue("plus rapide que sans course ($after ms contre $before ms)", after < before)
            } finally {
                hole.forEach { runCatching { it.close() } }
            }
        }
    }

    @Test fun encryptedDnsClientRacesToo() {
        assertTrue(FallbackDns.newClient().fastFallback)
    }
}
