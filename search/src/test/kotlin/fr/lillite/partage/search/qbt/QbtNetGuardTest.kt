package fr.lillite.partage.search.qbt

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

/** LD-39: a plugin without the local network permission never reaches this phone, however it spells it. */
class QbtNetGuardTest {
    private val guarded = OkHttpClient.Builder().addNetworkInterceptor(QbtNetGuard()).build()

    private fun refused(client: OkHttpClient, url: String) {
        val e = runCatching { client.newCall(Request.Builder().url(url).build()).execute().close() }.exceptionOrNull()
        assertTrue("$url : $e", e is IOException && generateSequence<Throwable>(e) { it.cause }.any { it.message == QbtNetGuard.LOCAL_REFUSED })
    }

    @Test
    fun shortFormsAndRebindingAreRefused() {
        MockWebServer().use { srv ->
            srv.start()
            val port = srv.port
            listOf("http://127.1:$port/", "http://2130706433:$port/", "http://127.0.0.1:$port/", "http://localhost:$port/").forEach {
                refused(guarded, it)
            }
            // not even resolved by Java: never reached either way
            assertTrue(runCatching { guarded.newCall(Request.Builder().url("http://0x7f.1:$port/").build()).execute().close() }.isFailure)
            // a public-looking name that resolves to this phone (DNS rebinding)
            val rebinding = guarded.newBuilder().dns(object : Dns {
                override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
            }).build()
            refused(rebinding, "http://site-public.example:$port/")
            assertEquals(0, srv.requestCount)
        }
    }

    @Test
    fun withoutTheGuardTheSameAddressesAreReached() {
        MockWebServer().use { srv ->
            srv.start()
            srv.enqueue(MockResponse.Builder().body("ok").build())
            OkHttpClient().newCall(Request.Builder().url("http://127.1:${srv.port}/").build()).execute().use { assertEquals(200, it.code) }
        }
    }

    // relecture de contrôle : refusé AVANT la connexion (aucune connexion reçue, pas d'indice de port ouvert)
    @Test
    fun theSocketIsRefusedBeforeConnecting() {
        java.net.ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 1_500
            val client = OkHttpClient.Builder().socketFactory(QbtSockets { emptyList() }).addNetworkInterceptor(QbtNetGuard()).build()
            refused(client, "http://127.1:${server.localPort}/")
            assertTrue(runCatching { server.accept().close() }.exceptionOrNull() is java.net.SocketTimeoutException)
            // the app's own proxy (the I2P router on this phone) stays reachable
            val proxy = InetSocketAddress(InetAddress.getByName("127.0.0.1"), server.localPort)
            assertEquals(false, QbtSockets { listOf(proxy) }.refused(proxy))
            assertEquals(true, QbtSockets { emptyList() }.refused(proxy))
            assertEquals(false, QbtSockets { emptyList() }.refused(InetSocketAddress(InetAddress.getByName("8.8.8.8"), 443)))
            // a proxy named « localhost » admits this phone on its port, never a machine of the local network
            // (a NAT64 literal such as [64:ff9b::c0a8:105] reaches 192.168.1.5 without any DNS)
            val named = QbtSockets { listOf(InetSocketAddress.createUnresolved("localhost", 4444)) }
            assertEquals(false, named.refused(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 4444)))
            assertEquals(true, named.refused(InetSocketAddress(InetAddress.getByName("64:ff9b::c0a8:105"), 4444)))
            assertEquals(true, named.refused(InetSocketAddress(InetAddress.getByName("192.168.1.5"), 4444)))
        }
    }
}
