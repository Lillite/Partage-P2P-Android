package fr.lillite.partage.core.trackers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.Collections
import kotlin.concurrent.thread

/** RS-27: the UDP scrape (BEP 15) against a fake tracker that answers as the BEP says. */
class UdpScrapeTest {
    private fun hex(i: Int) = "%040x".format(i + 1)

    /** A fake UDP tracker on the loopback: [known] torrents, every packet received kept. */
    private class FakeTracker(
        val known: Map<String, Triple<Int, Int, Int>>,
        val error: Boolean = false,
        val mute: Boolean = false,
        val refuseConnect: Boolean = false,
        val strayFirst: Boolean = false,
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val received: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
        private val t = thread(isDaemon = true) {
            val buf = ByteArray(2048)
            while (!socket.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                if (runCatching { socket.receive(p) }.isFailure) break
                val m = buf.copyOf(p.length)
                received += m
                val answer = if (mute) null else answer(m)
                // an answer to another request first (wrong transaction id): it must be ignored
                if (answer != null && strayFirst) {
                    val stray = answer.copyOf()
                    stray[4] = (stray[4] + 1).toByte()
                    socket.send(DatagramPacket(stray, stray.size, p.socketAddress))
                }
                if (answer != null) socket.send(DatagramPacket(answer, answer.size, p.socketAddress))
            }
        }

        private fun answer(m: ByteArray): ByteArray? {
            val b = ByteBuffer.wrap(m)
            val first = b.long
            val action = b.int
            val tx = b.int
            return when {
                action == 0 && refuseConnect -> "refusé".toByteArray().let { msg -> ByteBuffer.allocate(8 + msg.size).putInt(3).putInt(tx).put(msg).array() }

                action == 0 && first == 0x41727101980L -> ByteBuffer.allocate(16).putInt(0).putInt(tx).putLong(0x1234L).array()

                action == 2 && error -> "refusé".toByteArray().let { msg -> ByteBuffer.allocate(8 + msg.size).putInt(3).putInt(tx).put(msg).array() }

                action == 2 && first == 0x1234L -> {
                    val n = (m.size - 16) / 20
                    val out = ByteBuffer.allocate(8 + 12 * n).putInt(2).putInt(tx)
                    repeat(n) { i ->
                        val h = m.copyOfRange(16 + 20 * i, 36 + 20 * i).joinToString("") { "%02x".format(it) }
                        val c = known[h] ?: Triple(0, 0, 0)
                        out.putInt(c.first).putInt(c.second).putInt(c.third)
                    }
                    out.array()
                }

                else -> null
            }
        }

        val url get() = "udp://127.0.0.1:${socket.localPort}/announce"
        override fun close() = socket.close()
    }

    private fun scrape(f: FakeTracker, hashes: List<String>) =
        UdpScrape.scrape(f.url, hashes, timeoutMs = 500, tries = 2, resolve = { listOf(InetAddress.getLoopbackAddress()) }, allow = { true })

    @Test fun seedsCompletedAndLeechersOfAPageInOnePacket() {
        FakeTracker(mapOf(hex(0) to Triple(10, 99, 4), hex(2) to Triple(0, 5, 1))).use { f ->
            val got = scrape(f, listOf(hex(0), hex(1), hex(2)))
            assertEquals(UdpScrape.Counts(10, 99, 4), got[hex(0)])
            assertEquals(UdpScrape.Counts(0, 5, 1), got[hex(2)])
            // unknown torrent (all zeros): nothing learned
            assertTrue(hex(1) !in got)
            // one connect, one scrape
            assertEquals(2, f.received.size)
            assertEquals(16 + 3 * 20, f.received[1].size)
        }
    }

    @Test fun moreThan74HashesTakeOnePacketPer74() {
        FakeTracker(List(100) { hex(it) to Triple(1, 1, 1) }.toMap()).use { f ->
            assertEquals(100, scrape(f, List(100) { hex(it) }).size)
            assertEquals(listOf(16, 16 + 74 * 20, 16 + 26 * 20), f.received.map { it.size })
        }
    }

    @Test fun aRefusalOrASilentTrackerGivesNothing() {
        FakeTracker(emptyMap(), error = true).use { f -> assertTrue(scrape(f, listOf(hex(0))).isEmpty()) }
        FakeTracker(emptyMap(), mute = true).use { f ->
            assertTrue(scrape(f, listOf(hex(0))).isEmpty())
            // the connect is tried twice, no more
            assertEquals(2, f.received.size)
        }
    }

    @Test fun aStrayAnswerIsIgnoredAndAFinishedTorrentWithoutPeersGivesNothing() {
        FakeTracker(mapOf(hex(0) to Triple(3, 9, 1), hex(1) to Triple(0, 500, 0)), strayFirst = true).use { f ->
            val got = scrape(f, listOf(hex(0), hex(1)))
            assertEquals(mapOf(hex(0) to UdpScrape.Counts(3, 9, 1)), got)
            // the stray answers did not cost a second try
            assertEquals(2, f.received.size)
        }
    }

    private fun all(f: FakeTracker, hashes: List<String>, go: () -> Boolean = { true }) =
        UdpScrape.scrapeAll(f.url, hashes, timeoutMs = 500, tries = 2, gapMs = 1, go = go, resolve = { listOf(InetAddress.getLoopbackAddress()) }, allow = { true })

    @Test fun rs104TheWholeAnswerKeepsTheZerosAndTellsARefusalFromASilence() {
        FakeTracker(mapOf(hex(0) to Triple(2, 1, 0))).use { f ->
            val o = all(f, listOf(hex(0), hex(1)))
            assertTrue(o.answered && !o.refused)
            assertEquals(UdpScrape.Counts(0, 0, 0), o.counts[hex(1)])
            assertEquals(UdpScrape.Counts(2, 1, 0), o.counts[hex(0)])
        }
        FakeTracker(emptyMap(), refuseConnect = true).use { f -> assertTrue(all(f, listOf(hex(0))).let { it.refused && it.counts.isEmpty() }) }
        FakeTracker(emptyMap(), error = true).use { f -> assertTrue(all(f, listOf(hex(0))).refused) }
        FakeTracker(emptyMap(), mute = true).use { f -> assertTrue(all(f, listOf(hex(0))).let { !it.answered && !it.refused }) }
    }

    @Test fun rs104TheRouteIsAskedBeforeEveryPacket() {
        FakeTracker(List(200) { hex(it) to Triple(1, 1, 1) }.toMap()).use { f ->
            var asks = 0
            // the route closes after the first scrape packet: the two others never leave
            val o = all(f, List(200) { hex(it) }) { asks++ < 2 }
            assertEquals(74, o.counts.size)
            assertEquals(2, f.received.size)
        }
        FakeTracker(emptyMap()).use { f ->
            all(f, listOf(hex(0))) { false }
            assertEquals("rien ne part", 0, f.received.size)
        }
    }

    @Test fun aRefusedConnectEndsAtOnce() {
        FakeTracker(emptyMap(), refuseConnect = true).use { f ->
            assertTrue(scrape(f, listOf(hex(0))).isEmpty())
            assertEquals(1, f.received.size)
        }
    }

    @Test fun neverALocalAddressNorAnotherScheme() {
        FakeTracker(mapOf(hex(0) to Triple(1, 1, 1))).use { f ->
            // the default rule refuses the loopback: a public tracker never resolves there
            assertTrue(UdpScrape.scrape(f.url, listOf(hex(0)), timeoutMs = 300, resolve = { listOf(InetAddress.getLoopbackAddress()) }).isEmpty())
            assertTrue(f.received.isEmpty())
        }
        assertTrue(UdpScrape.scrape("https://tracker.example/announce", listOf(hex(0))).isEmpty())
        assertTrue(UdpScrape.scrape("udp://tracker.example:1337", listOf("pas une empreinte")).isEmpty())
    }
}
