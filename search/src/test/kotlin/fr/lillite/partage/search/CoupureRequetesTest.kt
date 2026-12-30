package fr.lillite.partage.search

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.net.NetGuard
import fr.lillite.partage.search.media.AniDbUdp
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** VP-5, VP-6: the shared client, the encrypted DNS and AniDB follow the same rule. */
class CoupureRequetesTest {
    @After fun free() { NetGuard.blocked = null }

    @Test fun vp5OneRuleForAll() {
        Http.KillSwitch.blocked = { "en attente" }
        assertTrue(NetGuard.why() == "en attente")
        assertThrows(NetGuard.Held::class.java) { AniDbUdp.UdpTransport("127.0.0.1", 9).send(byteArrayOf(1)) }
        val dns = FallbackDns.newClient()
        assertThrows(IOException::class.java) { dns.newCall(Request.Builder().url("https://127.0.0.1:9/").build()).execute() }
            .let { assertTrue("${it.message}", it.message == "en attente") }
    }

    /** A big download, its answer already begun: ended too. */
    @Test fun vp6CutEndsADownloadBeingRead() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = Executors.newCachedThreadPool()
        server.executor = pool
        val release = CountDownLatch(1)
        server.createContext("/") { ex ->
            ex.sendResponseHeaders(200, 1_000_000)
            ex.responseBody.write(ByteArray(10))
            ex.responseBody.flush()
            release.await(120, TimeUnit.SECONDS)
            ex.close()
        }
        server.start()
        try {
            val began = CountDownLatch(1)
            val out = pool.submit<Boolean> {
                Http.client.newCall(Request.Builder().url("http://127.0.0.1:${server.address.port}/").build()).execute().use { r ->
                    val s = r.body.byteStream()
                    s.read()
                    began.countDown()
                    runCatching { s.readBytes() }.isFailure
                }
            }
            assertTrue(began.await(60, TimeUnit.SECONDS))
            Http.KillSwitch.cut()
            assertTrue(out.get(30, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            server.stop(0)
            pool.shutdownNow()
        }
    }

    @Test fun vp6CutEndsACallUnderWay() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = Executors.newCachedThreadPool()
        server.executor = pool
        val release = CountDownLatch(1)
        val asked = CountDownLatch(1)
        server.createContext("/") { ex ->
            asked.countDown()
            release.await(120, TimeUnit.SECONDS)
            ex.close()
        }
        server.start()
        try {
            val out = pool.submit<Boolean> {
                runCatching { Http.client.newCall(Request.Builder().url("http://127.0.0.1:${server.address.port}/").build()).execute().close() }.isFailure
            }
            assertTrue(asked.await(60, TimeUnit.SECONDS))
            Http.KillSwitch.cut()
            assertTrue(out.get(30, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            server.stop(0)
            pool.shutdownNow()
        }
    }
}
