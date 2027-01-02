package fr.lillite.partage.core.net

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** TM-11: the TCP port opened without the box, against STUN servers on this machine. */
class OutsidePortTest {
    private val loop = InetAddress.getByName("127.0.0.1")
    private val toClose = CopyOnWriteArrayList<AutoCloseable>()
    private lateinit var listener: ServerSocketChannel
    private val local get() = (listener.localAddress as InetSocketAddress).port

    /** A STUN server over TCP that says it sees [seen]; [asked] holds the port each client came from. */
    private inner class Server(@Volatile var seen: InetSocketAddress) {
        val socket = ServerSocket(0, 50, loop)
        val from = CopyOnWriteArrayList<Int>()
        val asked = AtomicInteger()
        val clients = CopyOnWriteArrayList<Socket>()

        init {
            toClose += AutoCloseable { stop() }
            Thread { runCatching { while (true) serve(socket.accept()) } }.apply {
                isDaemon = true
                start()
            }
        }

        val address get() = "127.0.0.1:${socket.localPort}"

        fun stop() {
            socket.close()
            hangUp()
        }

        fun hangUp() {
            clients.forEach { it.close() }
            clients.clear()
        }

        private fun serve(c: Socket) {
            clients += c
            from += c.port
            Thread {
                runCatching {
                    val input = java.io.DataInputStream(c.getInputStream())
                    while (true) {
                        val q = ByteArray(20).also { input.readFully(it) }
                        asked.incrementAndGet()
                        c.getOutputStream().write(answer(q.copyOfRange(8, 20), seen))
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun answer(tx: ByteArray, seen: InetSocketAddress): ByteArray {
        val magic = 0x2112A442
        val ip = ByteBuffer.wrap(seen.address.address).int xor magic
        return ByteBuffer.allocate(32).putShort(0x0101).putShort(12).putInt(magic).put(tx)
            .putShort(0x0020).putShort(8).put(0).put(1).putShort((seen.port xor (magic ushr 16)).toShort()).putInt(ip).array()
    }

    private val public = InetSocketAddress("198.51.100.7", 40_123)

    private inner class Net(val list: List<Server>) : OutsidePort.How {
        @Volatile var reachable: Boolean? = false

        @Volatile var open: Boolean? = true

        @Volatile var mine: Set<InetAddress> = emptySet()

        @Volatile var port: Int? = local
        val tested = CopyOnWriteArrayList<Int>()
        override fun localPort() = port
        override fun bind(): InetAddress? = loop
        override fun reachable() = reachable
        override fun servers() = list.map { it.address }
        override fun ours() = mine
        override fun test(public: InetSocketAddress): Boolean? {
            tested += public.port
            return open
        }
    }

    private val quick = OutsidePort.Times(
        connectMs = 2_000, keepMs = 100, reconnectMs = 50, lostMs = 400, testAgainMs = 100, retryMs = 60_000, againMs = 100, lookMs = 50, recheckMs = 60_000,
    )

    private fun start(net: Net, times: OutsidePort.Times = quick) = OutsidePort("eMule", net, times = times).also { p ->
        toClose += AutoCloseable { p.stop() }
        p.start()
    }

    private fun until(what: String, test: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!test()) {
            assertTrue(what, System.nanoTime() < end)
            Thread.sleep(10)
        }
    }

    @Before fun listen() {
        assumeTrue(SharedPort.supported)
        listener = ServerSocketChannel.open().bind(InetSocketAddress(loop, 0))
        assertTrue(SharedPort.allow(listener))
    }

    @After fun close() {
        toClose.forEach { runCatching { it.close() } }
        listener.close()
    }

    @Test fun bothServersAreAskedFromTheListeningPortAndThePublicPortIsKept() {
        val a = Server(public)
        val b = Server(public)
        val net = Net(listOf(a, b))
        val p = start(net)
        until("open") { p.port == 40_123 }
        assertEquals("asked from the port listened on", setOf(local), (a.from + b.from).toSet())
        assertEquals("tested from the outside first", listOf(40_123), net.tested.toList())
        val before = a.asked.get()
        until("kept alive") { a.asked.get() > before + 2 && b.asked.get() > 2 }
        Socket(loop, local).use { c -> listener.accept().use { assertEquals("the port still lets others in", c.localPort, (it.remoteAddress as InetSocketAddress).port) } }
        p.stop()
        assertNull(p.port)
        assertEquals(OutsideState.Idle, p.state)
        assertTrue(p.openMs > 0)
        val end = a.asked.get()
        Thread.sleep(300)
        assertTrue("nothing leaves once stopped", a.asked.get() <= end + 1)
    }

    private fun fails(net: Net, why: OutsideFailure) {
        val p = start(net)
        until("$why, not ${p.state}") { p.state == OutsideState.Failed(why) }
        assertNull(p.port)
        assertEquals(0, p.opened)
    }

    @Test fun anotherPortForEachServerIsGivenUp() {
        val net = Net(listOf(Server(public), Server(InetSocketAddress("198.51.100.7", 40_124))))
        fails(net, OutsideFailure.SYMMETRIC)
        assertTrue("the test service is not asked for nothing", net.tested.isEmpty())
    }

    @Test fun aPortNobodyEntersIsNeverAnnounced() = fails(Net(listOf(Server(public), Server(public))).apply { open = false }, OutsideFailure.FILTERED)

    @Test fun withoutAnAnswerFromTheTestNothingIsAnnounced() {
        val net = Net(listOf(Server(public), Server(public))).apply { open = null }
        fails(net, OutsideFailure.NO_TEST)
        assertEquals(3, net.tested.size)
    }

    @Test fun ourOwnPublicAddressNeedsNoOpening() =
        fails(Net(listOf(Server(public), Server(public))).apply { mine = setOf(public.address) }, OutsideFailure.FIREWALL)

    @Test fun oneServerIsNotEnough() = fails(Net(listOf(Server(public), Server(public).also { it.stop() })), OutsideFailure.NO_SERVER)

    @Test fun aPortOpenAlreadyOrUnknownIsLeftAlone() {
        val a = Server(public)
        val net = Net(listOf(a, Server(public))).apply { reachable = true }
        val p = start(net)
        Thread.sleep(200)
        net.reachable = null
        Thread.sleep(200)
        assertEquals(OutsideState.Idle, p.state)
        assertTrue(a.from.isEmpty())
        net.reachable = false
        until("tried once it is known to be closed") { p.port != null }
    }

    @Test fun nothingLeavesWhileTheAppHoldsTheNetwork() {
        val a = Server(public)
        NetGuard.blocked = { "VPN" }
        try {
            start(Net(listOf(a, Server(public))))
            Thread.sleep(300)
            assertTrue(a.from.isEmpty())
        } finally {
            NetGuard.blocked = null
        }
    }

    @Test fun aServerThatHangsUpIsReplacedWhileTheOtherHolds() {
        val servers = listOf(Server(public), Server(public), Server(public))
        val net = Net(servers)
        val p = start(net, OutsidePort.Times(connectMs = 2_000, keepMs = 100, reconnectMs = 50, lostMs = 5_000, lookMs = 50))
        until("open") { p.port != null }
        repeat(3) {
            val calls = servers.sumOf { it.from.size }
            servers.first { it.clients.isNotEmpty() }.hangUp()
            until("connected again") { servers.sumOf { it.from.size } > calls }
        }
        assertEquals("never lost", 1, p.opened)
        assertEquals(40_123, p.port)
    }

    @Test fun aPortThatChangesIsDroppedThenOpenedAgain() {
        val servers = listOf(Server(public), Server(public))
        val net = Net(servers)
        val p = start(net)
        until("open") { p.port == 40_123 }
        // our own opening made it reachable: that alone must not keep the next one from being made
        net.reachable = true
        servers.forEach { it.seen = InetSocketAddress("198.51.100.7", 50_000) }
        until("the new one") { p.port == 50_000 }
        assertEquals("tested again before being announced", listOf(40_123, 50_000), net.tested.toList())
    }

    @Test fun everyServerGoneMeansTheOldPortAgain() {
        val servers = listOf(Server(public), Server(public))
        val p = start(Net(servers), OutsidePort.Times(connectMs = 500, keepMs = 100, reconnectMs = 50, lostMs = 300, lookMs = 50, againMs = 60_000))
        until("open") { p.port != null }
        servers.forEach { it.stop() }
        until("lost") { p.state == OutsideState.Failed(OutsideFailure.LOST) }
        assertNull(p.port)
    }

    @Test fun anotherNetworkStartsOver() {
        val net = Net(listOf(Server(public), Server(public))).apply { open = false }
        val p = start(net)
        until("failed") { p.state is OutsideState.Failed }
        net.open = true
        p.networkChanged()
        until("open") { p.port != null }
    }

    @Test fun aSecondListenerIsStillRefused() {
        assertTrue(runCatching { ServerSocketChannel.open().use { it.bind(InetSocketAddress(loop, local)) } }.isFailure)
    }

    @Test fun theTestServiceIsAskedOverIpv4AndNotTooOften() {
        val asked = CopyOnWriteArrayList<String>()
        val answers = ArrayDeque(listOf("200 OK" to """{"reachable":true}""", "200 OK" to """{"ip":"198.51.100.7","reachable": false}""", "429 Too Many Requests" to "{}"))
        val http = ServerSocket(0, 50, loop).also { toClose += it }
        Thread {
            runCatching {
                while (true) {
                    http.accept().use { c ->
                        asked += c.getInputStream().bufferedReader().readLine()
                        val (status, body) = answers.removeFirst()
                        c.getOutputStream().write("HTTP/1.1 $status\r\n\r\n$body".toByteArray())
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val t = OutsideTest("http://localhost:${http.localPort}/port/", OutsideTurn(300))
        // timed on this side: the server's thread may be late for one request and not for the next
        val start = System.nanoTime()
        assertEquals(listOf(true, false, null), List(3) { t.reached(4_000 + it) })
        assertTrue(System.nanoTime() - start >= 595_000_000)
        assertEquals("GET /port/4000 HTTP/1.0", asked[0])
        assertFalse(asked.any { "HTTP/1.1" in it })
    }

    @Test fun aTestOfSomeoneElsesAddressSaysNothing() {
        val http = ServerSocket(0, 50, loop).also { toClose += it }
        val from = CopyOnWriteArrayList<InetAddress>()
        Thread {
            runCatching {
                while (true) {
                    http.accept().use { c ->
                        from += c.inetAddress
                        c.getInputStream().bufferedReader().readLine()
                        c.getOutputStream().write(("HTTP/1.1 200 OK\r\n\r\n" + """{"ip":"198.51.100.7","reachable":true}""").toByteArray())
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val t = OutsideTest("http://localhost:${http.localPort}/port/", OutsideTurn(0))
        val vpn = InetAddress.getByName("127.0.0.9")
        assertEquals(true, t.reached(4_000, vpn, InetAddress.getByName("198.51.100.7")))
        assertEquals("asked from the address the network is bound to", vpn, from.single())
        assertNull(t.reached(4_000, vpn, InetAddress.getByName("198.51.100.8")))
    }

    @Test fun theUsersOwnTestWaitsOnlyForTheOpening() {
        fun ms(run: () -> Unit) = System.nanoTime().let { t0 ->
            run()
            (System.nanoTime() - t0) / 1_000_000
        }
        val turn = OutsideTurn(400)
        assertTrue(ms { repeat(3) { turn.user() } } < 200)
        assertTrue(ms { turn.opening() } >= 350)
        assertTrue(ms { turn.user() } >= 350)
        assertTrue(ms { turn.user() } < 200)
    }

    @Test fun theCutClosesATestUnderWay() {
        val http = ServerSocket(0, 50, loop).also { toClose += it }
        val done = java.util.concurrent.FutureTask { OutsideTest("http://localhost:${http.localPort}/port/", OutsideTurn(0)).reached(4_000) }
        Thread(done).apply {
            isDaemon = true
            start()
        }
        http.accept().use {
            Thread.sleep(200)
            NetGuard.cut()
            assertNull(done.get(5, java.util.concurrent.TimeUnit.SECONDS))
        }
    }
}
