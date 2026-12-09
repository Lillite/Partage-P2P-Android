package fr.lillite.partage.core.trackers

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/** Real announces against small trackers running in the test: honest, liar, closed, parked. */
class TrackerProbeTest {
    private val loop = InetAddress.getLoopbackAddress()
    private val opts = TrackerProbe.Options(timeoutMs = 3_000, resolve = { listOf(loop) }, allowLocal = true)

    /** A BEP 15 tracker answering every announce with [seeders] seeds and [peers] peers, or an error. */
    private fun udpTracker(seeders: Int, peers: Int, error: String? = null): DatagramSocket {
        val s = DatagramSocket(0, loop)
        thread(isDaemon = true) {
            val buf = ByteArray(2048)
            runCatching {
                while (!s.isClosed) {
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    val b = ByteBuffer.wrap(buf, 0, p.length)
                    val first = b.long; val action = b.int; val tx = b.int
                    val reply = when {
                        action == 0 && first == 0x41727101980L -> ByteBuffer.allocate(16).putInt(0).putInt(tx).putLong(42L).array()
                        action == 1 && error != null -> ByteBuffer.allocate(8 + error.length).putInt(3).putInt(tx).put(error.toByteArray()).array()
                        action == 1 -> ByteBuffer.allocate(20 + 6 * peers).putInt(1).putInt(tx).putInt(1800).putInt(1).putInt(seeders)
                            .also { bb -> repeat(peers) { bb.put(byteArrayOf(10, 0, 0, (it + 1).toByte(), 0x1A, 0xE1.toByte())) } }.array()
                        else -> null
                    }
                    if (reply != null) s.send(DatagramPacket(reply, reply.size, p.socketAddress))
                }
            }
        }
        return s
    }

    @Test fun honestUdpTracker() = udpTracker(0, 0).use { s ->
        val r = TrackerProbe.probe("udp://tracker.example.org:${s.localPort}/announce", opts)
        assertEquals(ProbeResult.Verdict.OK, r.verdict)
        assertEquals(true, r.ipv4)
    }

    @Test fun udpTrackerThatInventsPeers() = udpTracker(25, 30).use { s ->
        assertEquals(ProbeResult.Verdict.FAKE_PEERS, TrackerProbe.probe("udp://liar.example.org:${s.localPort}", opts).verdict)
    }

    @Test fun udpTrackerForRegisteredTorrentsOnly() = udpTracker(0, 0, "Torrent not registered with this tracker").use { s ->
        assertEquals(ProbeResult.Verdict.REGISTERED_ONLY, TrackerProbe.probe("udp://closed.example.org:${s.localPort}", opts).verdict)
    }

    @Test fun silentUdpTracker() {
        val s = DatagramSocket(0, loop)
        try {
            assertEquals(ProbeResult.Verdict.NO_ANSWER, TrackerProbe.probe("udp://dead.example.org:${s.localPort}", opts.copy(timeoutMs = 2_000)).verdict)
        } finally { s.close() }
    }

    private fun http(body: ByteArray, type: String = "text/plain", code: Int = 200, location: String? = null): HttpServer {
        val srv = HttpServer.create(InetSocketAddress(loop, 0), 0)
        srv.createContext("/") { ex ->
            if (location != null) ex.responseHeaders.add("Location", location)
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) } else ex.close()
        }
        srv.start()
        return srv
    }

    private fun HttpServer.url(path: String = "/announce") = "http://127.0.0.1:${address.port}$path"

    @Test fun httpTrackers() {
        val honest = http("d8:completei0e10:incompletei1e8:intervali1800e5:peers0:e".toByteArray())
        val liar = http("d8:completei9e10:incompletei4e8:intervali1800e5:peers12:abcdefghijkle".toByteArray())
        val closed = http("d14:failure reason20:unregistered torrente".toByteArray())
        val parked = http("<html>Domaine à vendre</html>".toByteArray(), "text/html")
        val away = http(ByteArray(0), code = 302, location = "https://ads.example.net/")
        try {
            assertEquals(ProbeResult.Verdict.OK, TrackerProbe.probe(honest.url(), opts).verdict)
            assertEquals(ProbeResult.Verdict.FAKE_PEERS, TrackerProbe.probe(liar.url(), opts).verdict)
            assertEquals(ProbeResult.Verdict.REGISTERED_ONLY, TrackerProbe.probe(closed.url(), opts).verdict)
            assertEquals(ProbeResult.Verdict.PARKED, TrackerProbe.probe(parked.url(), opts).verdict)
            assertEquals(ProbeResult.Verdict.PARKED, TrackerProbe.probe(away.url(), opts).verdict)
        } finally {
            listOf(honest, liar, closed, parked, away).forEach { it.stop(0) }
        }
    }

    /**
     * Plain HTTP goes to the address that was checked, never to a second lookup of the name
     * (DNS rebinding): here the name exists nowhere but in the checked answer, and the Host
     * header still carries it.
     */
    @Test fun httpConnectsToTheCheckedAddress() {
        var host: String? = null
        val srv = HttpServer.create(InetSocketAddress(loop, 0), 0)
        srv.createContext("/") { ex ->
            host = ex.requestHeaders.getFirst("Host")
            val b = "d8:completei0e10:incompletei1e8:intervali1800e5:peers0:e".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        srv.start()
        try {
            val url = "http://tracker.rebind.invalid:${srv.address.port}/announce"
            assertEquals(ProbeResult.Verdict.OK, TrackerProbe.probe(url, opts).verdict)
            assertEquals("tracker.rebind.invalid:${srv.address.port}", host)
        } finally {
            srv.stop(0)
        }
    }

    /** Through the app's proxy: UDP is not tested beside it, HTTP goes through it. */
    @Test fun behindAProxyUdpIsNotTested() {
        val o = TrackerProbe.Options(proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress(loop, 9)))
        assertEquals(ProbeResult.Verdict.NOT_TESTED, TrackerProbe.probe("udp://tracker.example.org:6969/announce", o).verdict)
    }

    @Test fun localAddressesAreRefused() {
        val o = TrackerProbe.Options(resolve = { listOf(InetAddress.getByName("192.168.1.1")) })
        assertEquals(ProbeResult.Verdict.LOCAL_ADDRESS, TrackerProbe.probe("udp://evil.example.org:6969", o).verdict)
        assertTrue(TrackerProbe.isReserved(InetAddress.getByName("100.64.1.1")))
        assertTrue(TrackerProbe.isReserved(InetAddress.getByName("127.0.0.1")))
        assertFalse(TrackerProbe.isReserved(InetAddress.getByName("93.158.213.92")))
    }

    @Test fun bep34() {
        val t = TrackerUrl.parse("udp://tracker.example.org:6969")!!
        val o = TrackerProbe.Options(resolve = { listOf(InetAddress.getByName("93.158.213.92")) }, txt = { listOf("\"BITTORRENT DENY ALL\"") })
        assertEquals(ProbeResult.Verdict.BEP34_DENY, TrackerProbe.probe(t.url, o).verdict)
        assertTrue(TrackerProbe.bep34Denies(t, listOf("BITTORRENT")))
        assertTrue(TrackerProbe.bep34Denies(t, listOf("BITTORRENT TCP:80")))
        assertFalse(TrackerProbe.bep34Denies(t, listOf("BITTORRENT UDP:6969 TCP:80")))
        assertFalse(TrackerProbe.bep34Denies(t, listOf("v=spf1 -all")))
    }

    @Test fun otherNetworksAreLeftToTheirOwnTest() {
        assertEquals(ProbeResult.Verdict.NOT_TESTED, TrackerProbe.probe("http://opentracker.dg2.i2p/a", opts).verdict)
        assertEquals(ProbeResult.Verdict.NOT_TESTED, TrackerProbe.probe("wss://tracker.openwebtorrent.com", opts).verdict)
    }
}
