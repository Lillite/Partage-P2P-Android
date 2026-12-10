package fr.lillite.partage.bittorrent.i2p

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Collections

class I2pUdpTrackerTest {
    private val ih = ByteArray(20) { it.toByte() }
    private val pid = ByteArray(20) { (it + 100).toByte() }
    private fun req(e: I2pUdpTracker.Event = I2pUdpTracker.Event.STARTED) = I2pUdpTracker.Request(ih, pid, 10, 20, 30, e)

    /** A tracker following the spec; [drop] loses that many datagrams first. */
    private class FakeTracker(var drop: Int = 0, val error: String? = null) : I2pUdpTracker.Link {
        lateinit var client: I2pUdpTracker
        val sent: MutableList<Pair<Int, ByteArray>> = Collections.synchronizedList(ArrayList())
        var connects = 0
        override fun send(datagram: Int, dest: String, toPort: Int, payload: ByteArray) {
            sent += datagram to payload
            if (drop > 0) { drop--; return }
            val bb = ByteBuffer.wrap(payload)
            val reply = when (datagram) {
                2 -> {
                    connects++
                    bb.long; bb.int
                    ByteBuffer.allocate(16).putInt(0).putInt(bb.int).putLong(77L).array()
                }
                else -> {
                    assertEquals(77L, bb.long); bb.int
                    val tid = bb.int
                    if (error != null) ByteBuffer.allocate(8 + error.length).putInt(3).putInt(tid).put(error.toByteArray()).array()
                    else ByteBuffer.allocate(20 + 32 * 3).putInt(1).putInt(tid).putInt(900).putInt(4).putInt(5)
                        .put(ByteArray(32) { 1 }).put(ByteArray(32) { 2 }).put(ByteArray(32)).array()
                }
            }
            client.onRaw(reply)
        }
    }

    @Test fun announceReturnsPeersUntilTheZeroHash() = runBlocking<Unit> {
        val t = FakeTracker()
        val c = I2pUdpTracker(t, 4321).also { t.client = it }
        val r = c.announce("tracker.example.i2p", 6969, req()) as I2pUdpTracker.Result.Peers
        assertEquals(2, r.peers.size)
        assertEquals(900, r.interval); assertEquals(4, r.leechers); assertEquals(5, r.seeders)
        // request layout: 98 bytes, Datagram3, event started, num_want -1, port = from-port
        val (d, a) = t.sent.last()
        assertEquals(3, d)
        assertEquals(98, a.size)
        val bb = ByteBuffer.wrap(a)
        assertEquals(2, bb.getInt(80))
        assertEquals(-1, bb.getInt(92))
        assertEquals(4321, bb.getShort(96).toInt() and 0xFFFF)
        assertEquals(2, t.sent.first().first)
        // the connection ID is kept for its lifetime (60 s by default)
        c.announce("tracker.example.i2p", 6969, req(I2pUdpTracker.Event.NONE))
        assertEquals(1, t.connects)
    }

    @Test fun lostDatagramsAreSentAgain() = runBlocking<Unit> {
        val t = FakeTracker(drop = 1)
        val c = I2pUdpTracker(t, 4321).also { t.client = it }
        val r = c.announce("tracker.example.i2p", 6969, req(), waits = listOf(200L, 400L))
        assertTrue(r.toString(), r is I2pUdpTracker.Result.Peers)
        val lost = FakeTracker(drop = 10)
        val cl = I2pUdpTracker(lost, 1).also { lost.client = it }
        assertEquals(I2pUdpTracker.Result.Timeout, cl.announce("x.i2p", 6969, req(), waits = listOf(100L, 100L)))
    }

    @Test fun trackerErrorsAreReported() = runBlocking<Unit> {
        val t = FakeTracker(error = "torrent inconnu")
        val c = I2pUdpTracker(t, 1).also { t.client = it }
        assertEquals(I2pUdpTracker.Result.Error("torrent inconnu"), c.announce("t.i2p", 6969, req()))
    }

    @Test fun urls() {
        assertEquals("tracker.example.i2p" to 6969, I2pUdpTracker.parseUrl("udp://tracker.example.i2p/announce"))
        assertEquals("abc.b32.i2p" to 1234, I2pUdpTracker.parseUrl("UDP://ABC.b32.i2p:1234/"))
        assertNull(I2pUdpTracker.parseUrl("udp://tracker.opentrackr.org:1337/announce"))
        assertNull(I2pUdpTracker.parseUrl("http://tracker.example.i2p/a"))
        assertNull(I2pUdpTracker.parseUrl("udp://t.i2p:0/"))
        assertEquals(setOf("t.i2p"), I2pUdpTracker.httpHosts(listOf("http://t.i2p/a", "https://x.org/a", "udp://u.i2p/")))
    }

    /** Started once, then the tracker's interval; a host with an HTTP tracker is left to libtorrent. */
    @Test fun scheduling() = runBlocking<Unit> {
        var now = 1_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val t = FakeTracker()
            val c = I2pUdpTracker(t, 1) { now }.also { t.client = it }
            val s = I2pUdpTrackers(scope) { now }
            val found = Collections.synchronizedList(ArrayList<ByteArray>())
            val tor = I2pUdpTrackers.Torrent("a", ih, listOf("udp://t.i2p/", "udp://h.i2p/", "http://h.i2p/announce"), 0, 0, 100, false)
            s.tick(c, listOf(tor), pid) { _, h -> found += h }
            waitUntil { s.status("a")["udp://t.i2p/"]?.working == true }
            assertEquals(setOf("udp://t.i2p/"), s.status("a").keys)
            assertEquals(2, found.size)
            assertEquals(900L, s.status("a").getValue("udp://t.i2p/").nextAnnounceIn)
            val n = t.sent.size
            s.tick(c, listOf(tor), pid) { _, _ -> }
            Thread.sleep(200)
            assertEquals(n, t.sent.size)
            // the download ends: completed at once
            s.tick(c, listOf(tor.copy(seeding = true, downloaded = 100, left = 0)), pid) { _, _ -> }
            waitUntil { t.sent.size > n }
            waitUntil { s.status("a")["udp://t.i2p/"]?.updating == false }
            assertEquals(1, ByteBuffer.wrap(t.sent.last().second).getInt(80))
            // removed: stopped
            val m = t.sent.size
            s.tick(c, emptyList(), pid) { _, _ -> }
            waitUntil { t.sent.size > m }
            assertEquals(3, ByteBuffer.wrap(t.sent.last().second).getInt(80))
            assertTrue(s.status("a").isEmpty())
        } finally {
            scope.cancel()
        }
    }

    private fun waitUntil(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé"); Thread.sleep(20) }
    }
}
