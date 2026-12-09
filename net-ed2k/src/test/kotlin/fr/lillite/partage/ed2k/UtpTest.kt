package fr.lillite.partage.ed2k

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * uTP as libutp speaks it: the handshake fields checked packet by packet against libutp's rules
 * (utp_internal.cpp), then whole streams between two endpoints over a lossy, reordering network.
 */
class UtpTest {
    private val closers = CopyOnWriteArrayList<() -> Unit>()

    @After fun tearDown() { closers.forEach { runCatching { it() } } }

    /** An in-memory UDP network: drops [loss] of the packets, delays each by up to [jitterMs]. */
    private inner class Net(private val loss: Double = 0.0, private val jitterMs: Int = 0) {
        val nodes = ConcurrentHashMap<InetSocketAddress, UtpEndpoint>()
        private val random = Random(42)
        private val pool = Executors.newScheduledThreadPool(2).also { p -> closers += { p.shutdownNow() } }

        fun node(port: Int, accept: (InetSocketAddress) -> ((UtpConnection) -> Unit)? = { null }): Pair<InetSocketAddress, UtpEndpoint> {
            val me = InetSocketAddress(InetAddress.getByName("198.51.100.${port % 200 + 1}"), port)
            val e = UtpEndpoint(send = { to, p -> deliver(me, to, p) }, accept = accept)
            nodes[me] = e
            val tick = Executors.newSingleThreadScheduledExecutor()
            tick.scheduleWithFixedDelay({ e.tick() }, 10, 10, TimeUnit.MILLISECONDS)
            closers += { tick.shutdownNow(); e.close() }
            return me to e
        }

        private fun deliver(from: InetSocketAddress, to: InetSocketAddress, p: ByteArray) {
            val drop: Boolean
            val delay: Long
            synchronized(random) {
                drop = random.nextDouble() < loss
                delay = if (jitterMs > 0) random.nextInt(jitterMs).toLong() else 0L
            }
            if (drop) return
            val copy = p.copyOf()
            pool.schedule({ nodes[to]?.onPacket(from, copy) }, delay, TimeUnit.MILLISECONDS)
        }
    }

    private fun header(type: Int, connId: Int, seq: Int, ack: Int, wnd: Int = 1 shl 20): ByteArray {
        val b = ByteBuffer.allocate(20)
        b.put(((type shl 4) or 1).toByte()).put(0).putShort(connId.toShort())
        b.putInt(123456).putInt(0).putInt(wnd).putShort(seq.toShort()).putShort(ack.toShort())
        return b.array()
    }

    private class Pkt(p: ByteArray) {
        val b: ByteBuffer = ByteBuffer.wrap(p)
        val type = (p[0].toInt() and 0xFF) ushr 4
        val version = p[0].toInt() and 0x0F
        val connId = b.getShort(2).toInt() and 0xFFFF
        val seq = b.getShort(16).toInt() and 0xFFFF
        val ack = b.getShort(18).toInt() and 0xFFFF
        val payload: ByteArray = p.copyOfRange(20 + if (p[1].toInt() != 0) 2 + (p[21].toInt() and 0xFF) else 0, p.size)
    }

    @Test fun acceptsALibutpSynTheWayLibutpDoes() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val got = AtomicReference<UtpConnection>()
        val peer = InetSocketAddress(InetAddress.getByName("203.0.113.9"), 4672)
        val e = UtpEndpoint(send = { _, p -> sent += p }, accept = { { c -> got.set(c) } })
        closers += { e.close() }
        // libutp's utp_connect: SYN with its receive ID in connid and a random seq_nr
        e.onPacket(peer, header(UtpEndpoint.ST_SYN, 1000, 500, 0))
        val synAck = Pkt(sent.single())
        assertEquals(1, synAck.version)
        assertEquals(UtpEndpoint.ST_STATE, synAck.type)
        assertEquals("the acceptor sends with the SYN's ID", 1000, synAck.connId)
        assertEquals("acknowledges the SYN's seq_nr", 500, synAck.ack)
        val t = synAck.seq
        // libutp then sends data on ID + 1, seq_nr SYN + 1, acknowledging t - 1
        e.onPacket(peer, header(UtpEndpoint.ST_DATA, 1001, 501, (t - 1) and 0xFFFF) + "hello".toByteArray())
        val deadline = System.currentTimeMillis() + 2_000
        while (got.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        val c = assertNotNullAndGet(got.get())
        val buf = ByteArray(5)
        assertEquals(5, c.input.read(buf))
        assertEquals("hello", String(buf))
        val ack = Pkt(sent.last())
        assertEquals(UtpEndpoint.ST_STATE, ack.type)
        assertEquals(501, ack.ack)
        assertEquals("an ST_STATE carries the next seq_nr without using it", t, ack.seq)
        // our first data packet uses exactly t
        c.output.write("world".toByteArray())
        val data = Pkt(sent.last())
        assertEquals(UtpEndpoint.ST_DATA, data.type)
        assertEquals(1000, data.connId)
        assertEquals(t, data.seq)
        assertEquals(501, data.ack)
        assertEquals("world", String(data.payload))
        // a repeated SYN (our SYN-ACK was lost) gets the same answer, not a second connection
        val before = sent.size
        e.onPacket(peer, header(UtpEndpoint.ST_SYN, 1000, 500, 0))
        assertEquals(before + 1, sent.size)
        assertEquals(1, e.connections)
    }

    @Test fun connectsToALibutpAcceptorTheWayLibutpExpects() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val peer = InetSocketAddress(InetAddress.getByName("203.0.113.10"), 4672)
        val e = UtpEndpoint(send = { _, p -> sent += p }, accept = { null })
        closers += { e.close() }
        val result = AtomicReference<UtpConnection?>()
        val done = CountDownLatch(1)
        e.connect(peer) { c -> result.set(c); done.countDown() }
        val syn = Pkt(sent.single())
        assertEquals(UtpEndpoint.ST_SYN, syn.type)
        val recv = syn.connId
        // libutp's acceptor: answers on the SYN's ID with its own random seq_nr
        e.onPacket(peer, header(UtpEndpoint.ST_STATE, recv, 7000, syn.seq))
        assertTrue(done.await(2, TimeUnit.SECONDS))
        val c = assertNotNullAndGet(result.get())
        c.output.write("hello".toByteArray())
        val data = Pkt(sent.last())
        assertEquals("the connector sends on its receive ID + 1", (recv + 1) and 0xFFFF, data.connId)
        assertEquals((syn.seq + 1) and 0xFFFF, data.seq)
        assertEquals("nothing received yet: ack = their seq - 1", 6999, data.ack)
        // their data arrives with seq 7000
        e.onPacket(peer, header(UtpEndpoint.ST_DATA, recv, 7000, data.seq) + "abc".toByteArray())
        val buf = ByteArray(3)
        assertEquals(3, c.input.read(buf))
        assertEquals("abc", String(buf))
        assertEquals(7000, Pkt(sent.last()).ack)
    }

    /** An accepted libutp stream (our SYN-ACK seq returned) for the window tests. */
    private fun acceptedStream(sent: MutableList<ByteArray>, peer: InetSocketAddress): Triple<UtpEndpoint, UtpConnection, Int> {
        val got = AtomicReference<UtpConnection>()
        val e = UtpEndpoint(send = { _, p -> sent += p }, accept = { { c -> got.set(c) } })
        closers += { e.close() }
        e.onPacket(peer, header(UtpEndpoint.ST_SYN, 2000, 500, 0))
        val t = Pkt(sent.single()).seq
        val deadline = System.currentTimeMillis() + 2_000
        while (got.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        return Triple(e, assertNotNullAndGet(got.get()), t)
    }

    private fun window(p: ByteArray) = ByteBuffer.wrap(p).getInt(12)

    /**
     * libutp stops on a small window and waits (its zero-window probe comes ~15 s later): a
     * reader that frees room in small reads (the bridge reads 16 KB) must say so at once.
     */
    @Test fun aSlowReaderReopensTheWindow() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val peer = InetSocketAddress(InetAddress.getByName("203.0.113.12"), 4672)
        val (e, c, t) = acceptedStream(sent, peer)
        var seq = 501
        while (window(sent.last()) >= 4 * 1150) {
            e.onPacket(peer, header(UtpEndpoint.ST_DATA, 2001, seq, (t - 1) and 0xFFFF) + ByteArray(1100))
            seq++
        }
        val before = sent.size
        val buf = ByteArray(16 * 1024)
        repeat(4) { assertTrue(c.input.read(buf) > 0) }
        val after = sent.drop(before).map { Pkt(it) to window(it) }
        assertTrue("an ST_STATE with the reopened window", after.any { (p, w) -> p.type == UtpEndpoint.ST_STATE && w >= 4 * 1150 })
    }

    /** A peer that ignores our window does not make us buffer more than it. */
    @Test fun aPeerIgnoringTheWindowCannotGrowTheBuffer() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val peer = InetSocketAddress(InetAddress.getByName("203.0.113.13"), 4672)
        val (e, _, t) = acceptedStream(sent, peer)
        for (i in 0 until 1_200) e.onPacket(peer, header(UtpEndpoint.ST_DATA, 2001, (501 + i) and 0xFFFF, (t - 1) and 0xFFFF) + ByteArray(1100))
        val acked = UtpEndpoint.seqDiff(Pkt(sent.last()).ack, 500)
        assertTrue("acknowledged $acked packets", acked <= 1024 * 1024 / 1100)
        assertTrue(window(sent.last()) < 1150)
        // oversized payloads are not taken either
        val before = Pkt(sent.last()).ack
        e.onPacket(peer, header(UtpEndpoint.ST_DATA, 2001, (501 + 1_200) and 0xFFFF, (t - 1) and 0xFFFF) + ByteArray(60_000))
        assertEquals(before, Pkt(sent.last()).ack)
    }

    /** eMuleAI says Hello first: its data may acknowledge our SYN before (or without) a bare SYN-ACK. */
    @Test fun dataAcknowledgingTheSynConnects() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val peer = InetSocketAddress(InetAddress.getByName("203.0.113.14"), 4672)
        val e = UtpEndpoint(send = { _, p -> sent += p }, accept = { null })
        closers += { e.close() }
        val result = AtomicReference<UtpConnection?>()
        val done = CountDownLatch(1)
        e.connect(peer) { c -> result.set(c); done.countDown() }
        val syn = Pkt(sent.single())
        e.onPacket(peer, header(UtpEndpoint.ST_DATA, syn.connId, 7000, syn.seq) + "hi".toByteArray())
        assertTrue(done.await(2, TimeUnit.SECONDS))
        val c = assertNotNullAndGet(result.get())
        val buf = ByteArray(2)
        assertEquals(2, c.input.read(buf))
        assertEquals("hi", String(buf))
        assertEquals(7000, Pkt(sent.last()).ack)
    }


    @Test fun resetEndsAConnection() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val peer = InetSocketAddress(InetAddress.getByName("203.0.113.11"), 4672)
        val e = UtpEndpoint(send = { _, p -> sent += p }, accept = { null })
        closers += { e.close() }
        val done = CountDownLatch(1)
        val result = AtomicReference<UtpConnection?>()
        e.connect(peer) { c -> result.set(c); done.countDown() }
        val syn = Pkt(sent.single())
        // libutp answers a SYN it refuses with ST_RESET on the connector's receive ID
        e.onPacket(peer, header(UtpEndpoint.ST_RESET, syn.connId, 1, syn.seq))
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertNull(result.get())
        assertEquals(0, e.connections)
    }

    @Test fun carriesBigStreamsBothWaysOverALossyNetwork() {
        val net = Net(loss = 0.03, jitterMs = 4)
        val incoming = AtomicReference<UtpConnection>()
        val (bAddr, _) = net.node(5002) { { c -> incoming.set(c) } }
        val (_, a) = net.node(5001)
        val connected = CountDownLatch(1)
        val out = AtomicReference<UtpConnection?>()
        a.connect(bAddr) { c -> out.set(c); connected.countDown() }
        assertTrue("uTP connection", connected.await(10, TimeUnit.SECONDS))
        val ca = assertNotNullAndGet(out.get())
        val deadline = System.currentTimeMillis() + 5_000
        while (incoming.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        val cb = assertNotNullAndGet(incoming.get())
        val size = 3 * 1024 * 1024
        val ab = ByteArray(size).also { Random(1).nextBytes(it) }
        val ba = ByteArray(size).also { Random(2).nextBytes(it) }
        val readB = readAll(cb, size)
        val readA = readAll(ca, size)
        val w1 = Thread { ca.output.write(ab) }.apply { start() }
        val w2 = Thread { cb.output.write(ba) }.apply { start() }
        w1.join(60_000); w2.join(60_000)
        assertArrayEquals(ab, readB.get(60, TimeUnit.SECONDS))
        assertArrayEquals(ba, readA.get(60, TimeUnit.SECONDS))
        // FIN: the other side reads the end of the stream
        ca.close()
        val eof = ByteArray(1)
        val until = System.currentTimeMillis() + 10_000
        var n = 0
        while (System.currentTimeMillis() < until) { n = cb.input.read(eof); if (n < 0) break }
        assertEquals(-1, n)
    }

    private fun readAll(c: UtpConnection, size: Int): java.util.concurrent.Future<ByteArray> {
        val pool = Executors.newSingleThreadExecutor().also { p -> closers += { p.shutdownNow() } }
        return pool.submit<ByteArray> {
            val buf = ByteArray(size)
            var at = 0
            while (at < size) {
                val n = c.input.read(buf, at, size - at)
                if (n < 0) break
                at += n
            }
            buf.copyOf(at)
        }
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }
}
