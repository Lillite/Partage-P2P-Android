package fr.lillite.partage.ed2k

import org.dkf.jed2k.protocol.Hash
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
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * eMuleAI's NAT traversal (P-7) between two low IDs behind NATs: the rendezvous payload byte by
 * byte as eMuleAI 1.6 writes and reads it, the buddy's relay, the punching, then a uTP stream.
 */
class EmuleAiNatTTest {
    private val closers = CopyOnWriteArrayList<() -> Unit>()

    @After fun tearDown() { closers.forEach { runCatching { it() } } }

    private val hashA = ByteArray(16) { 0x11 }
    private val hashB = ByteArray(16) { 0x22 }
    private val file = Hash.fromBytes(ByteArray(16) { 0x5A })
    private val buddyId = ByteArray(16) { (0x30 + it).toByte() }

    /**
     * Two NATs: a client's outgoing packet opens its NAT towards that address; a packet from
     * outside gets in only once opened (address-restricted cone, the common home router).
     */
    private inner class Net {
        val pool = Executors.newScheduledThreadPool(2).also { p -> closers += { p.shutdownNow() } }
        val nodes = ConcurrentHashMap<InetSocketAddress, EmuleAiNatT>()
        val opened = ConcurrentHashMap.newKeySet<String>()
        val udp = CopyOnWriteArrayList<Triple<InetSocketAddress, Byte, ByteArray>>()
        val buddyAt = InetSocketAddress(InetAddress.getByName("198.51.100.50"), 4672)


        /** OP_DIRECTCALLBACKREQ that got in. */
        @Volatile var onRequest: (ByteArray, InetSocketAddress) -> Unit = { _, _ -> }

        fun send(from: InetSocketAddress, to: InetSocketAddress, deliver: (EmuleAiNatT) -> Unit) {
            opened += "$from>${to.address.hostAddress}"
            if (to == buddyAt) return
            // the packet gets in when the receiver already sent to the sender's IP
            if ("$to>${from.address.hostAddress}" !in opened) return
            pool.execute { nodes[to]?.let(deliver) }
        }
    }

    private fun node(net: Net, me: InetSocketAddress, hash: ByteArray, onOut: (UtpConnection) -> Unit = {}, onIn: (UtpConnection, Hash) -> Unit = { _, _ -> },
        met: (UtpConnection, Hash?, Hash?, JoinWay) -> Unit = { _, _, _, _ -> }, metIn: (UtpConnection, Hash?) -> Unit = { _, _ -> },
    ): EmuleAiNatT {
        val n = EmuleAiNatT(
            sendClientUdp = { op, p, to ->
                if (to == net.buddyAt) net.udp += Triple(me, op, p)
                net.send(me, to) { if (op == EmuleAiNatT.OP_DIRECTCALLBACKREQ) net.onRequest(p, me) else it.onClientUdp(op, p, me) }
                true
            },
            sendFrame = { type, p, to -> net.send(me, to) { it.onNatFrame(type, p, me) }; true },
            userHash = { hash },
            cryptOptions = { 0x03 },
            publicIp = { me.address },
            kadPort = { me.port },
            firewalled = { true },
            blocked = { false },
            onOutgoing = { c, _, _ -> onOut(c) },
            onIncoming = onIn,
            onMet = met,
            onMetIncoming = metIn,
            directRequest = { byteArrayOf(0x36, 0x12) + hash + 0x83.toByte() },
        )
        net.nodes[me] = n
        closers += { n.close() }
        return n
    }

    @Test fun rendezvousPayloadIsEmuleAisLayout() {
        val net = Net()
        val a = InetSocketAddress(InetAddress.getByName("203.0.113.1"), 4672)
        val target = InetSocketAddress(InetAddress.getByName("203.0.113.2"), 5672)
        val na = node(net, a, hashA)
        assertEquals("uTP NAT-T bit in our options", 0x83, na.options())
        assertTrue(na.rendezvous(Hash.fromBytes(hashB), file, target, net.buddyAt, buddyId))
        val (_, op, p) = net.udp.single()
        assertEquals(EmuleAiNatT.OP_REASKCALLBACKUDP, op)
        assertEquals(16 + 16 + 1 + 16 + 1 + 16 + 4 + 2 + 1, p.size)
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        assertArrayEquals(buddyId, ByteArray(16).also { b.get(it) })
        assertArrayEquals("null hash marker", ByteArray(16), ByteArray(16).also { b.get(it) })
        assertEquals(EmuleAiNatT.OP_RENDEZVOUS, b.get())
        assertArrayEquals(hashA, ByteArray(16).also { b.get(it) })
        assertEquals("uTP + endpoint hint request + crypt", 0x80 or 0x20 or 0x03, b.get().toInt() and 0xFF)
        assertArrayEquals(file.getValue(), ByteArray(16).also { b.get(it) })
        assertArrayEquals("IPv4 in dotted order", byteArrayOf(203.toByte(), 0, 113, 1), ByteArray(4).also { b.get(it) })
        assertEquals(4672, b.short.toInt() and 0xFFFF)
        assertEquals("transport hint uTP", 1, b.get().toInt())
        // the buddy's relay (eMule's OP_REASKCALLBACKTCP), then the target reads it back
        val tcp = Ed2kBuddy.reaskTcp(a, p)!!
        val r = Ed2kBuddy.relayed(tcp)!!
        assertEquals(a, r.from)
        val body = assertNotNullAndGet(r.rendezvous)
        assertArrayEquals(hashA, body.copyOfRange(0, 16))
        // a plain eMule reask is not mistaken for a rendezvous
        val plain = buddyId + file.getValue() + ByteArray(4)
        assertNull(Ed2kBuddy.relayed(Ed2kBuddy.reaskTcp(a, plain)!!)!!.rendezvous)
    }

    @Test fun lowIdToLowIdThroughBuddyRendezvous() {
        val net = Net()
        val a = InetSocketAddress(InetAddress.getByName("203.0.113.1"), 4672)
        val b = InetSocketAddress(InetAddress.getByName("203.0.113.2"), 5672)
        val out = AtomicReference<UtpConnection>()
        val inc = AtomicReference<Pair<UtpConnection, Hash>>()
        val gotOut = CountDownLatch(1)
        val gotIn = CountDownLatch(1)
        val na = node(net, a, hashA, onOut = { out.set(it); gotOut.countDown() })
        val nb = node(net, b, hashB, onIn = { c, h -> inc.set(c to h); gotIn.countDown() })
        // A asks B's buddy; the buddy relays to B over TCP (simulated), B punches back
        assertTrue(na.rendezvous(Hash.fromBytes(hashB), file, b, net.buddyAt, buddyId))
        val (_, _, p) = net.udp.first { it.second == EmuleAiNatT.OP_REASKCALLBACKUDP }
        val r = Ed2kBuddy.relayed(Ed2kBuddy.reaskTcp(a, p)!!)!!
        nb.onRendezvous(r.from, r.rendezvous!!)
        assertTrue("uTP stream opened by the requester", gotOut.await(15, TimeUnit.SECONDS))
        assertTrue("uTP stream accepted by the target", gotIn.await(5, TimeUnit.SECONDS))
        assertArrayEquals(hashA, inc.get().second.getValue())
        // eD2k flows both ways
        val ca = out.get()
        val cb = inc.get().first
        ca.output.write(byteArrayOf(0xE3.toByte(), 1, 2, 3))
        val got = ByteArray(4)
        var at = 0
        while (at < 4) at += cb.input.read(got, at, 4 - at)
        assertArrayEquals(byteArrayOf(0xE3.toByte(), 1, 2, 3), got)
        cb.output.write(byteArrayOf(9, 8))
        val back = ByteArray(2)
        at = 0
        while (at < 2) at += ca.input.read(back, at, 2 - at)
        assertArrayEquals(byteArrayOf(9, 8), back)
        assertEquals(1, na.state().requested)
        assertEquals(1, nb.state().received)
    }

    @Test fun refusesUnexpectedSynAndSourcesWithoutUtp() {
        val net = Net()
        val a = InetSocketAddress(InetAddress.getByName("203.0.113.1"), 4672)
        val b = InetSocketAddress(InetAddress.getByName("203.0.113.2"), 5672)
        val gotIn = CountDownLatch(1)
        node(net, a, hashA)
        node(net, b, hashB, onIn = { _, _ -> gotIn.countDown() })
        // B never got a rendezvous: a SYN from A is ignored (eMuleAI accepts expected peers only)
        net.opened += "$b>${a.address.hostAddress}"
        val e = UtpEndpoint(send = { to, pk -> net.send(a, to) { it.onNatFrame(EmuleAiNatT.FRAME_UTP, pk, a) } }, accept = { null })
        closers += { e.close() }
        val res = AtomicReference<UtpConnection?>()
        val done = CountDownLatch(1)
        e.connect(b, timeoutMs = 1_500) { c -> res.set(c); done.countDown() }
        val tick = Executors.newSingleThreadScheduledExecutor().also { t -> closers += { t.shutdownNow() } }
        tick.scheduleWithFixedDelay({ e.tick() }, 10, 10, TimeUnit.MILLISECONDS)
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertNull(res.get())
        assertEquals(1L, gotIn.count)
    }

    /**
     * eMuleAI 1.6 (UtpSocket.cpp on_accept): a SYN that arrives before the relayed rendezvous is
     * acknowledged by libutp, then closed; our first data gets a RESET. We open a new stream.
     */
    @Test fun opensANewStreamWhenTheSourceResetsAnEarlySyn() {
        val a = InetSocketAddress(InetAddress.getByName("203.0.113.1"), 4672)
        val b = InetSocketAddress(InetAddress.getByName("203.0.113.2"), 5672)
        val pool = Executors.newScheduledThreadPool(2).also { p -> closers += { p.shutdownNow() } }
        val outs = CopyOnWriteArrayList<UtpConnection>()
        val accepted = AtomicReference<UtpConnection>()
        val gotSecond = CountDownLatch(2)
        val na = AtomicReference<EmuleAiNatT>()
        val target = UtpEndpoint(
            send = { _, pk -> pool.execute { na.get().onNatFrame(EmuleAiNatT.FRAME_UTP, pk, b) } },
            accept = { { c -> accepted.set(c) } },
        )
        closers += { target.close() }
        pool.scheduleWithFixedDelay({ target.tick() }, 10, 10, TimeUnit.MILLISECONDS)
        var firstId = -1
        fun reply(type: Int, id: Int, seq: Int, ack: Int) {
            val h = ByteBuffer.allocate(20)
            h.put(((type shl 4) or 1).toByte()).put(0).putShort(id.toShort()).putInt(0).putInt(0)
                .putInt(1 shl 20).putShort(seq.toShort()).putShort(ack.toShort())
            pool.execute { na.get().onNatFrame(EmuleAiNatT.FRAME_UTP, h.array(), b) }
        }
        val fakeSource: (ByteArray) -> Unit = { p ->
            val type = (p[0].toInt() and 0xFF) ushr 4
            val id = ByteBuffer.wrap(p).getShort(2).toInt() and 0xFFFF
            synchronized(this) {
                when {
                    type == UtpEndpoint.ST_SYN && (firstId == -1 || id == firstId) -> {
                        firstId = id
                        reply(UtpEndpoint.ST_STATE, id, 1000, ByteBuffer.wrap(p).getShort(16).toInt() and 0xFFFF)
                    }
                    firstId != -1 && (id == ((firstId + 1) and 0xFFFF)) -> reply(UtpEndpoint.ST_RESET, id, 0, 0)
                    else -> target.onPacket(a, p)
                }
            }
        }
        na.set(EmuleAiNatT(
            sendClientUdp = { _, _, _ -> true },
            sendFrame = { type, p, _ -> if (type == EmuleAiNatT.FRAME_UTP) fakeSource(p); true },
            userHash = { hashA },
            cryptOptions = { 0x03 },
            publicIp = { a.address },
            kadPort = { a.port },
            firewalled = { true },
            blocked = { false },
            onOutgoing = { c, _, _ ->
                outs += c
                gotSecond.countDown()
                Thread { runCatching { c.output.write(byteArrayOf(0xE3.toByte(), 7, 7)); c.output.flush() } }.start()
            },
            onIncoming = { _, _ -> },
        ).also { n -> closers += { n.close() } })
        assertTrue(na.get().rendezvous(Hash.fromBytes(hashB), file, b, InetSocketAddress(InetAddress.getByName("198.51.100.50"), 4672), buddyId))
        assertTrue("a second stream after the RESET", gotSecond.await(15, TimeUnit.SECONDS))
        assertTrue("the first stream was reset", outs[0].closed)
        val got = ByteArray(3)
        var at = 0
        val deadline = System.currentTimeMillis() + 10_000
        while (accepted.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
        val cb = assertNotNullAndGet(accepted.get())
        while (at < 3) at += cb.input.read(got, at, 3 - at)
        assertArrayEquals(byteArrayOf(0xE3.toByte(), 7, 7), got)
        assertEquals(2, na.get().state().opened)
    }

    private val a = InetSocketAddress(InetAddress.getByName("203.0.113.1"), 4672)
    private val b = InetSocketAddress(InetAddress.getByName("203.0.113.2"), 5672)

    private fun introduced(peer: InetSocketAddress, hash: ByteArray?, file: ByteArray?, dial: Boolean, after: Long = 0) =
        NatRendezvous(peer, 0, hash, file, dial, true, 0, null, "essai", dialAfterMs = after)

    private fun flows(one: UtpConnection, two: UtpConnection) {
        one.output.write(byteArrayOf(0xE3.toByte(), 1, 2)); one.output.flush()
        val got = ByteArray(3)
        var at = 0
        while (at < 3) at += two.input.read(got, at, 3 - at)
        assertArrayEquals(byteArrayOf(0xE3.toByte(), 1, 2), got)
    }

    /** TM-1: a server gave each side the other's address; one opens the stream, the other waits. */
    @Test fun introducedByAServer() {
        val net = Net()
        val out = java.util.concurrent.LinkedBlockingQueue<Triple<UtpConnection, Hash?, Hash?>>()
        val inc = java.util.concurrent.LinkedBlockingQueue<UtpConnection>()
        val na = node(net, a, hashA, met = { c, u, f, w -> assertEquals(JoinWay.SERVER, w); out += Triple(c, u, f) })
        val nb = node(net, b, hashB, metIn = { c, _ -> inc += c })
        nb.punch(introduced(a, null, null, dial = false))
        na.punch(introduced(b, hashB, file.value, dial = true))
        val o = assertNotNullAndGet(out.poll(15, TimeUnit.SECONDS))
        val i = assertNotNullAndGet(inc.poll(5, TimeUnit.SECONDS))
        assertEquals(file, o.third); assertEquals(Hash.fromBytes(hashB), o.second)
        flows(o.first, i)
        assertEquals(JoinCount(asked = 1, joined = 1), na.counters.snapshot()[JoinWay.SERVER])
        assertEquals(JoinCount(joined = 1, received = 1), nb.counters.snapshot()[JoinWay.SERVER])
    }

    /** TM-1: both sides only wait (Lugdunum's callback towards a passive client): ours ends up dialling. */
    @Test fun dialsWhenTheOtherOnlyWaits() {
        val net = Net()
        val out = java.util.concurrent.LinkedBlockingQueue<UtpConnection>()
        val na = node(net, a, hashA, met = { c, _, f, _ -> assertNull("it downloads from us", f); out += c })
        val nb = node(net, b, hashB)
        nb.punch(introduced(a, null, null, dial = false))
        na.punch(introduced(b, null, null, dial = false, after = 500))
        assertNotNull(out.poll(15, TimeUnit.SECONDS))
    }

    /** Both dial at once: one stream, whoever has the higher hash, and never a second one while it is open. */
    @Test fun bothDialAndOneStreamStays() {
        // who was asked, and whether the server named them (else each says its hash before its SYN)
        for ((bothAsked, named) in listOf(true to true, false to false, false to true)) {
            val net = Net()
            val streams = java.util.concurrent.LinkedBlockingQueue<UtpConnection>()
            val na = node(net, a, hashA, met = { c, _, _, _ -> streams += c }, metIn = { c, _ -> streams += c })
            val nb = node(net, b, hashB, met = { c, _, _, _ -> streams += c }, metIn = { c, _ -> streams += c })
            na.punch(introduced(b, hashB.takeIf { named }, file.value, dial = true))
            nb.punch(introduced(a, hashA.takeIf { named }, if (bothAsked) file.value else null, dial = true).copy(woken = !bothAsked))
            val one = assertNotNullAndGet(streams.poll(15, TimeUnit.SECONDS))
            val two = assertNotNullAndGet(streams.poll(5, TimeUnit.SECONDS))
            flows(one, two)
            assertNull("no other stream", streams.poll(3, TimeUnit.SECONDS))
            assertTrue(!one.closed && !two.closed)
            assertTrue(na.linked(b, null) && nb.linked(a, null))
            // introduced again (another server, 20 minutes later): it is joined already
            na.punch(introduced(b, hashB.takeIf { named }, file.value, dial = true))
            assertNull(streams.poll(2, TimeUnit.SECONDS))
            one.close(); two.close()
        }
    }

    /** TM-10: a source of Kad type 6 is asked over UDP for a meeting when nobody can connect to us. */
    @Test fun asksADirectUdpSourceForAMeeting() {
        val net = Net()
        // B's UDP port is open: everything gets in
        net.opened += "$b>${a.address.hostAddress}"
        val out = java.util.concurrent.LinkedBlockingQueue<UtpConnection>()
        val inc = java.util.concurrent.LinkedBlockingQueue<UtpConnection>()
        val na = node(net, a, hashA, met = { c, _, _, w -> assertEquals(JoinWay.DIRECT_UDP, w); out += c })
        val nb = node(net, b, hashB, metIn = { c, _ -> inc += c })
        net.onRequest = { p, from -> nb.onDirectRequest(Hash.fromBytes(p.copyOfRange(2, 18)), from) }
        assertTrue("without the NAT-T bit: eMule's ordinary callback", !na.direct(Hash.fromBytes(hashB), file, b, 0x03))
        assertTrue("it requires encryption", !na.direct(Hash.fromBytes(hashB), file, b, 0x87))
        assertTrue(na.direct(Hash.fromBytes(hashB), file, b, 0x83))
        val o = assertNotNullAndGet(out.poll(15, TimeUnit.SECONDS))
        flows(o, assertNotNullAndGet(inc.poll(5, TimeUnit.SECONDS)))
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }
}
