package fr.lillite.partage.ed2k

import fr.lillite.partage.core.net.Stun
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

class NatTraversalTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val closers = mutableListOf<() -> Unit>()

    @After fun tearDown() { closers.reversed().forEach { runCatching { it() } } }

    private fun nat(hash: Byte, incoming: (UdpStream) -> Unit = {}): NatTraversal {
        val n = NatTraversal(lo, 0, ByteArray(16) { hash }, { emptyList() }, incoming)
        n.start()
        closers += { n.close() }
        return n
    }

    private fun addr(n: NatTraversal) = InetSocketAddress(lo, n.localPort)

    @Test fun stunParsesXorMappedAddress() {
        val tx = ByteArray(12) { it.toByte() }
        // Binding success: XOR-MAPPED-ADDRESS 203.0.113.7:54321
        val port = 54321 xor 0x2112
        val ip = byteArrayOf(203.toByte(), 0, 113, 7)
        val magic = ByteBuffer.allocate(4).putInt(0x2112A442).array()
        val xip = ByteArray(4) { (ip[it].toInt() xor magic[it].toInt()).toByte() }
        val attr = ByteBuffer.allocate(12).putShort(0x0020).putShort(8).put(0).put(1).putShort(port.toShort()).put(xip).array()
        val msg = ByteBuffer.allocate(20 + attr.size).putShort(0x0101).putShort(attr.size.toShort()).putInt(0x2112A442).put(tx).put(attr).array()
        assertTrue(Stun.isStun(msg, msg.size))
        val a = Stun.parse(msg, msg.size, tx)
        assertEquals("203.0.113.7", a?.address?.hostAddress)
        assertEquals(54321, a?.port)
        assertNull("autre transaction", Stun.parse(msg, msg.size, ByteArray(12)))
    }

    @Test fun parsesAdvertisedAddresses() {
        assertEquals(InetSocketAddress(InetAddress.getByName("90.12.1.2"), 4665), Ed2kLinks.parseV4("90.12.1.2:4665"))
        assertNull(Ed2kLinks.parseV4("300.1.1.1:5"))
        assertNull(Ed2kLinks.parseV4("1.2.3.4:0"))
        assertNotNull(Ipv6Link.parse("[2a01:e0a:1::5]:4662"))
        assertNull("ULA", Ipv6Link.parse("[fd00::1]:4662"))
        assertNull("lien local", Ipv6Link.parse("[fe80::1]:4662"))
        assertNull(Ipv6Link.parse("2a01:e0a:1::5:4662"))
    }

    /** VP-4: cut, nothing goes out any more: not even the end of a stream; [NatTraversal.close] after it is harmless. */
    @Test fun cutSaysNothingMore() {
        val got = ArrayBlockingQueue<UdpStream>(1)
        val a = nat(1)
        val b = nat(2) { got.offer(it) }
        val sa = a.connect(addr(b), 10_000)!!
        val sb = got.poll(5, TimeUnit.SECONDS)!!
        sa.output.write(7)
        assertEquals(7, sb.input.read())
        val port = a.localPort
        a.cut()
        // closed by the cut itself; the system frees the port once the thread blocked on it has left
        val until = System.currentTimeMillis() + 5_000
        fun free() = runCatching { java.net.DatagramSocket(port, lo).close() }.isSuccess
        while (!free()) {
            assertTrue("port encore pris après la coupure", System.currentTimeMillis() < until)
            Thread.sleep(50)
        }
        sa.close()
        a.close()
        val end = java.util.concurrent.CompletableFuture.supplyAsync { sb.input.read() }
        org.junit.Assert.assertThrows("b a reçu une fin", java.util.concurrent.TimeoutException::class.java) { end.get(2, TimeUnit.SECONDS) }
        // the same without the cut: the end arrives
        val c = nat(3)
        val sc = c.connect(addr(b), 10_000)!!
        val sd = got.poll(5, TimeUnit.SECONDS)!!
        sc.close()
        assertEquals(-1, sd.input.read())
    }

    /** Both directions at once, 3 MiB each, with 10 % of the packets lost. */
    @Test fun reliableStreamOverLossyUdp() {
        val got = ArrayBlockingQueue<UdpStream>(1)
        val a = nat(1)
        val b = nat(2) { got.offer(it) }
        a.lossForTests = 0.10
        b.lossForTests = 0.10
        val sa = a.connect(addr(b), 10_000)
        assertNotNull("passage ouvert", sa)
        val sb = got.poll(5, TimeUnit.SECONDS)
        assertNotNull("flux entrant", sb)
        val size = 3 * 1024 * 1024
        val dataA = ByteArray(size).also { Random(1).nextBytes(it) }
        val dataB = ByteArray(size).also { Random(2).nextBytes(it) }
        val readB = readAll(sb!!, size)
        val readA = readAll(sa!!, size)
        val wa = Thread { sa.output.write(dataA); sa.output.flush() }.apply { start() }
        val wb = Thread { sb.output.write(dataB); sb.output.flush() }.apply { start() }
        val t0 = System.currentTimeMillis()
        wa.join(120_000); wb.join(120_000)
        readA.join(120_000); readB.join(120_000)
        println("NAT-T : 2 × 3 Mio avec 10 % de pertes en ${System.currentTimeMillis() - t0} ms")
        assertArrayEquals(md5(dataA), md5(readB.result!!))
        assertArrayEquals(md5(dataB), md5(readA.result!!))
        sa.close()
        // the other side sees the end of the stream
        val end = Thread { sb.input.read() }
        end.start(); end.join(10_000)
    }

    @Test fun connectFailsWithoutAnswer() {
        val a = nat(1)
        val dead = java.net.DatagramSocket(0, lo).also { s -> closers += { s.close() } }
        val t0 = System.currentTimeMillis()
        assertNull(a.connect(InetSocketAddress(lo, dead.localPort), 1_500))
        assertTrue(System.currentTimeMillis() - t0 < 5_000)
        assertEquals(1, a.failed)
    }

    /**
     * The whole chain without jed2k: a client socket → loopback bridge → NAT traversal → bridge →
     * a server socket (where jed2k would listen), and back.
     */
    @Test fun bridgeCarriesTcpOverNatTraversal() {
        val server = ServerSocket(0, 4, lo).also { s -> closers += { s.close() } }
        Thread {
            while (!server.isClosed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = c.getInputStream().read(buf)
                            if (n < 0) break
                            c.getOutputStream().write(buf, 0, n) // echo
                        }
                    }
                    runCatching { c.close() }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }
        val far = PeerBridge()
        val b = nat(2) { far.incoming(it, InetSocketAddress(lo, server.localPort), null) }
        val a = nat(1)
        val near = PeerBridge()
        val opened = intArrayOf(0)
        val open = { opened[0]++; a.connect(addr(b), 5_000) }
        val at = near.outgoing(NatTraversal.KIND, "b", "bb", null, open = open)!!
        assertTrue(near.isBridged(at))
        repeat(2) { round ->
            val s = Socket(at.address, at.port)
            val data = ByteArray(700_000).also { Random(round.toLong()).nextBytes(it) }
            val r = readAll(s, data.size)
            s.getOutputStream().write(data)
            r.join(60_000)
            assertArrayEquals("tour $round", md5(data), md5(r.result!!))
            assertEquals(1, far.links().size)
            assertEquals(NatTraversal.KIND, far.links()[0].kind)
            s.close()
            // wait until both ends have let go
            val until = System.currentTimeMillis() + 10_000
            while (far.links().isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
        }
        assertEquals("un passage par connexion de jed2k", 2, opened[0])
    }

    private class Reader(val run: () -> ByteArray) : Thread() {
        @Volatile var result: ByteArray? = null
        override fun run() { result = run.invoke() }
    }

    private fun readAll(s: PeerStream, size: Int) = readAll(s.input, size)
    private fun readAll(s: Socket, size: Int) = readAll(s.getInputStream(), size)
    private fun readAll(inp: java.io.InputStream, size: Int): Reader = Reader {
        val out = ByteArray(size)
        DataInputStream(inp).readFully(out)
        out
    }.apply { isDaemon = true; start() }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b)

    /** A peer that ignores our window cannot fill the memory; what was refused comes again and nothing is lost. */
    @Test(timeout = 20_000)
    fun aPeerThatIgnoresTheWindowIsHeldBack() {
        val owner = nat(1)
        val s = UdpStream(owner, InetSocketAddress(lo, 9), 7, initiator = false)
        fun send(seq: Int) = s.onPacket(NatTraversal.DATA, ByteBuffer.allocate(4 + 1_400).putInt(seq).put(ByteArray(1_400) { seq.toByte() }).array())
        // the first one is missing: the others wait out of order, then it comes and all can be read
        for (i in 1 until 2_000) send(i)
        send(0)
        for (i in 0 until 6_000) send(i)
        val limit = 2 * 1024 * 1024
        fun octets(name: String) = UdpStream::class.java.getDeclaredField(name).apply { isAccessible = true }.getInt(s)
        val held = octets("rxBytes") + octets("outOfOrderBytes")
        assertTrue("$held octets gardés", held in limit / 2..limit * 2)
        // read slowly, sent again as an honest peer does: everything arrives, in order
        val inp = DataInputStream(s.input)
        val b = ByteArray(1_400)
        for (i in 0 until 6_000) {
            if (octets("rxBytes") < b.size) for (j in i until i + 1_000) send(j)
            inp.readFully(b)
            assertTrue("morceau $i", b.all { it == i.toByte() })
        }
    }

    /** What is announced always fits: a window of one refused at each try ended a healthy stream. */
    @Test fun theAnnouncedWindowFits() {
        java.net.DatagramSocket(0, lo).use { peer ->
            peer.soTimeout = 2_000
            val owner = nat(1)
            val s = UdpStream(owner, InetSocketAddress(lo, peer.localPort), 7, initiator = false)
            val size = 1_462
            for (i in 0 until 2 * 1024 * 1024 / size + 5) {
                s.onPacket(NatTraversal.DATA, ByteBuffer.allocate(4 + size).putInt(i).array())
                val p = java.net.DatagramPacket(ByteArray(64), 64).also(peer::receive)
                val window = ByteBuffer.wrap(p.data, 10, 2).short.toInt() and 0xFFFF
                val held = UdpStream::class.java.getDeclaredField("rxBytes").apply { isAccessible = true }.getInt(s)
                assertTrue("fenêtre $window avec $held octets gardés", window == 0 || held + window * size <= 2 * 1024 * 1024)
                if (held + size > 2 * 1024 * 1024) assertEquals(0, window)
            }
        }
    }

    @Test fun aProbeAfterTheClosingIsNoError() {
        val n = nat(1)
        n.close()
        n.probe(InetSocketAddress(lo, 9))
    }
}
