package fr.lillite.partage.search

import fr.lillite.partage.core.net.NetGuard
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** DG-72: the relay of the app's web page, towards one site only, its bytes untouched. */
class PageTunnelTest {
    private val reached = AtomicInteger()

    /** A « site » that sends back what it gets. */
    private val site = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { s ->
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: continue
                reached.incrementAndGet()
                thread(isDaemon = true) { runCatching { c.use { it.getInputStream().copyTo(it.getOutputStream()) } } }
            }
        }
    }
    private val asked = ArrayList<String>()
    private val here = Dns { h ->
        asked += h
        listOf(InetAddress.getByName("127.0.0.1"))
    }
    private val blockedBefore = NetGuard.blocked

    @After fun stop() {
        NetGuard.blocked = blockedBefore
        site.close()
    }

    private fun tunnel() = PageTunnel(setOf("Site.example"), here, site.localPort) { true }

    private val end = "\r\n\r\n"

    private fun Socket.send(text: String) = getOutputStream().run {
        write(text.toByteArray())
        flush()
    }

    private fun Socket.status(): String {
        soTimeout = 10_000
        val out = StringBuilder()
        while (!out.endsWith(end)) out.append(getInputStream().read().also { if (it < 0) return out.toString() }.toChar())
        return out.toString().substringBefore("\r\n")
    }

    /** Closed by the other side: no answer in time is not an end. */
    private fun Socket.ended(): Boolean {
        soTimeout = 10_000
        return runCatching { getInputStream().read() }.fold({ it == -1 }, { it !is java.net.SocketTimeoutException })
    }

    private fun answer(t: PageTunnel, request: String): String = Socket("127.0.0.1", t.port).use { s ->
        s.send(request)
        s.status()
    }

    private fun connect(host: String = "site.example", port: Int = site.localPort) = "CONNECT $host:$port HTTP/1.1$end"

    @Test fun theBytesGoThroughAsTheyAreBothWays() = tunnel().use { t ->
        Socket("127.0.0.1", t.port).use { s ->
            val sent = ByteArray(200_000) { (it * 31).toByte() }
            s.send(connect())
            assertTrue(s.status().startsWith("HTTP/1.1 200"))
            thread {
                s.getOutputStream().write(sent)
                s.shutdownOutput()
            }
            assertArrayEquals(sent, s.getInputStream().readBytes())
        }
        assertEquals(listOf("site.example"), asked)
    }

    @Test fun nothingElseThanTheSiteIsReached() = tunnel().use { t ->
        assertTrue(answer(t, connect("autre.example")).contains("403"))
        assertTrue(answer(t, connect("sous.site.example")).contains("403"))
        assertTrue(answer(t, connect(port = if (site.localPort == 80) 81 else 80)).contains("403"))
        assertTrue(answer(t, connect("127.0.0.1")).contains("403"))
        assertTrue(answer(t, "GET http://site.example:${site.localPort}/ HTTP/1.1\r\n\r\n").contains("405"))
        assertTrue("no name asked for what is refused", asked.isEmpty())
        assertEquals(0, reached.get())
    }

    @Test fun anAddressOfThePhoneOrOfAPrivateNetworkIsRefused() {
        PageTunnel(setOf("site.example"), here, site.localPort).use { t -> assertTrue(answer(t, connect()).contains("502")) }
        assertEquals(0, reached.get())
        val inside = "127.0.0.1 0.0.0.0 10.1.2.3 172.16.0.1 192.168.1.1 169.254.1.1 100.64.0.1 100.127.255.1 224.0.0.1 255.255.255.255 " +
            "::1 :: fe80::1 fd00::1 ff02::1 ::ffff:192.168.1.1 ::192.168.1.1 2002:c0a8:0101::1 64:ff9b::192.168.1.1 64:ff9b::100.64.0.1"
        val outside = "93.184.216.34 100.63.0.1 100.128.0.1 2606:4700::1111 64:ff9b::93.184.216.34"
        inside.split(' ').forEach { assertFalse(it, PageTunnel.onTheInternet(InetAddress.getByName(it))) }
        outside.split(' ').forEach { assertTrue(it, PageTunnel.onTheInternet(InetAddress.getByName(it))) }
    }

    @Test fun theVpnRuleHoldsItAndCutsWhatIsUnderWay() = tunnel().use { t ->
        Socket("127.0.0.1", t.port).use { s ->
            s.send(connect())
            assertTrue(s.status().startsWith("HTTP/1.1 200"))
            NetGuard.cut()
            assertTrue("the page's side is closed too", s.ended())
        }
        NetGuard.blocked = { "VPN coupé" }
        assertTrue(answer(t, connect()).contains("503"))
        assertEquals(1, reached.get())
    }

    @Test fun onceClosedItAnswersNothingMore() {
        val t = tunnel()
        val s = Socket("127.0.0.1", t.port)
        s.send(connect())
        assertTrue(s.status().startsWith("HTTP/1.1 200"))
        t.close()
        assertTrue(s.ended())
        // the system may still take one last link, the one accept() was waiting for: closed without a word, and no site reached
        val before = reached.get()
        runCatching { Socket("127.0.0.1", t.port) }.onSuccess { last -> last.use { assertTrue(it.ended()) } }
        assertEquals(before, reached.get())
    }

    @Test fun onlyAConnectRequestIsRead() {
        assertEquals("a.example" to 443, PageTunnel.asked("CONNECT a.example:443 HTTP/1.1\r\n\r\n"))
        assertEquals("2606:4700::1" to 443, PageTunnel.asked("CONNECT [2606:4700::1]:443 HTTP/1.1\r\n\r\n"))
        listOf("CONNECT a.example HTTP/1.1", "CONNECT a.example:0 HTTP/1.1", "CONNECT a.example:70000 HTTP/1.1", "POST / HTTP/1.1", "")
            .forEach { assertNull(it, PageTunnel.asked("$it\r\n\r\n")) }
    }
}
