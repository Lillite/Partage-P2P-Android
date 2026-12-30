package fr.lillite.partage.core.net

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** VP-5, VP-6: requests held, and those under way known (their end is checked on Android: CoupureAndroidTest). */
class NetGuardTest {
    @After fun free() { NetGuard.blocked = null }

    @Test fun vp5HeldRequestsNeverStart() {
        NetGuard.blocked = { "en attente" }
        assertEquals("en attente", assertThrows(NetGuard.Held::class.java) { NetGuard.open(URI("http://127.0.0.1:9/").toURL()) }.message)
        NetGuard.blocked = { null }
        NetGuard.open(URI("http://127.0.0.1:9/").toURL())
    }

    @Test fun vp6CutKnowsTheRequestUnderWayAndNeverWaits() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = Executors.newCachedThreadPool()
        server.executor = pool
        val release = CountDownLatch(1)
        server.createContext("/") { ex ->
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write(1)
            ex.responseBody.flush()
            release.await(30, TimeUnit.SECONDS)
            ex.close()
        }
        server.start()
        try {
            val input = NetGuard.open(URI("http://127.0.0.1:${server.address.port}/").toURL()).inputStream
            assertEquals(1, input.read())
            val reader = Thread { runCatching { input.read() } }.apply { isDaemon = true }.also { it.start() }
            Thread.sleep(200)
            assertTrue(reader.isAlive)
            val t0 = System.nanoTime()
            assertTrue(NetGuard.cut() >= 1)
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
            assertEquals("oubliée une fois coupée", 0, NetGuard.cut())
        } finally {
            release.countDown()
            server.stop(0)
            pool.shutdownNow()
        }
    }
}
