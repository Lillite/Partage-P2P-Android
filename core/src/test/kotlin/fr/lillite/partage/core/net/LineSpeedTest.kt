package fr.lillite.partage.core.net

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** OPT-20: the line over HTTP, and the free image of the trial, against a server of the test. */
class LineSpeedTest {
    private val ranges = CopyOnWriteArrayList<String>()
    private val pool = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = pool
        start()
    }
    private val site = "http://127.0.0.1:${server.address.port}/"

    @After fun stop() {
        NetGuard.blocked = null
        server.stop(0)
        pool.shutdownNow()
    }

    private fun page(path: String, body: ByteArray, code: Int = 200) = server.createContext(path) { x ->
        x.sendResponseHeaders(if (x.requestURI.path == path) code else 404, body.size.toLong())
        x.responseBody.use { it.write(body) }
    }

    /** Each connection gets 1 MiB/s at most. */
    private fun slowFile() = server.createContext("/f.iso") { x ->
        ranges += x.requestHeaders.getFirst("Range")
        x.sendResponseHeaders(206, 0)
        runCatching {
            x.responseBody.use { out ->
                repeat(1_000) {
                    out.write(ByteArray(64 * 1024))
                    out.flush()
                    Thread.sleep(62)
                }
            }
        }
    }

    @Test fun severalPartsAtOnceAddUp() {
        slowFile()
        val c = LineSpeed.measure(site + "f.iso", 6L shl 30, 3_000, Long.MAX_VALUE)!!
        assertEquals("six morceaux différents", 6, ranges.toSet().size)
        assertTrue("${c.average}", c.average in (3L shl 20)..(7L shl 20))
        assertTrue("${c.millis}", c.millis in 2_500..4_500)
    }

    @Test fun stopsAtTheVolumeAndOnDemand() {
        slowFile()
        val c = LineSpeed.measure(site + "f.iso", 1000, 60_000, 2L shl 20)!!
        assertTrue("${c.bytes}", c.bytes in (2L shl 20)..(6L shl 20))
        assertNull(LineSpeed.measure(site + "f.iso", 1000, 60_000, Long.MAX_VALUE, goOn = { false }))
    }

    @Test fun whatTheFollowerThrowsStopsTheReception() {
        slowFile()
        val stop = IllegalStateException("réseau changé")
        assertEquals(stop, assertThrows(IllegalStateException::class.java) { LineSpeed.measure(site + "f.iso", 1000, 60_000, Long.MAX_VALUE) { throw stop } })
        assertReceptionEnds()
    }

    /** A server slow to answer: the end is not seen after the reading delay of ten seconds, but at once. */
    @Test fun aServerThatHasNotAnsweredYetDoesNotHoldTheEnd() {
        val asked = CountDownLatch(6)
        server.createContext("/muet.iso") { asked.countDown(); runCatching { Thread.sleep(60_000) } }
        val stop = IllegalStateException("réseau changé")
        assertEquals(stop, assertThrows(IllegalStateException::class.java) {
            LineSpeed.measure(site + "muet.iso", 1000, 60_000, Long.MAX_VALUE) { if (asked.await(30, TimeUnit.SECONDS)) throw stop }
        })
        assertReceptionEnds()
    }

    private fun assertReceptionEnds() {
        fun parts() = Thread.getAllStackTraces().keys.filter { it.name.startsWith("debit-") }
        val end = System.currentTimeMillis() + 5_000
        while (parts().isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(50)
        assertEquals(emptyList<Thread>(), parts())
    }

    @Test fun aRefusalIsAnErrorNotASpeed() {
        page("/absent", ByteArray(0), 404)
        assertThrows(IOException::class.java) { LineSpeed.measure(site + "absent", 1000, 5_000, 1000) }
        NetGuard.blocked = { "VPN coupé" }
        assertEquals("VPN coupé", assertThrows(IOException::class.java) { LineSpeed.measure(site + "f.iso", 1000, 5_000, 1000) }.message)
        assertTrue("rien n'est parti", ranges.isEmpty())
    }

    @Test fun theNewestLongTermImageThatHasATorrent() {
        val list = listOf("14.04", "24.04", "24.04.3", "25.04", "25.10", "26.04", "26.10", "28.04").joinToString("\n") { """<a href="$it/">$it/</a>""" }
        assertEquals(listOf("28.04", "26.04", "24.04", "14.04"), FreeImage.versions(list))
        val images = listOf("ubuntu-26.04-desktop-amd64.iso", "ubuntu-26.04.1-desktop-amd64.iso", "ubuntu-26.04.2-desktop-amd64.iso.zsync", "ubuntu-26.04-beta-desktop-amd64.iso", "ubuntu-26.04.1-live-server-amd64.iso")
        val folder = images.joinToString("\n") { """<a href="$it">x</a>""" + if (it.endsWith(".iso")) """<a href="$it.torrent">x</a>""" else "" }
        assertEquals("ubuntu-26.04.1-desktop-amd64.iso", FreeImage.image(folder))
        page("/", list.toByteArray())
        page("/28.04/", "bientôt".toByteArray())
        page("/26.04/", folder.toByteArray())
        val torrent = byteArrayOf(1, 2, 3)
        page("/26.04/ubuntu-26.04.1-desktop-amd64.iso.torrent", torrent)
        val found = FreeImage.find(site)
        assertEquals(site + "26.04/ubuntu-26.04.1-desktop-amd64.iso", found.iso)
        assertArrayEquals(torrent, found.torrent)
    }

    @Test fun aSiteWithoutImageSaysSo() {
        page("/", "rien".toByteArray())
        assertThrows(IOException::class.java) { FreeImage.find(site) }
    }
}
