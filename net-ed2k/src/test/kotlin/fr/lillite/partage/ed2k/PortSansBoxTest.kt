package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.OutsideFailure
import fr.lillite.partage.core.net.OutsidePort
import fr.lillite.partage.core.net.OutsideState
import fr.lillite.partage.core.net.OutsideWays
import fr.lillite.partage.core.net.SharedPort
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** TM-11 in eMule: the port opened without the box is the one the server, the clients and Kad get. */
class PortSansBoxTest {
    private val root: File = Files.createTempDirectory("sansbox").toFile()
    private val closers = mutableListOf<AutoCloseable>()
    private val ahead = AtomicLong()
    private val phone = InetAddress.getByName("127.0.0.5")

    @After fun tearDown() {
        closers.asReversed().forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private fun daemon(run: () -> Unit) = Thread { runCatching(run) }.apply {
        isDaemon = true
        start()
    }

    /** A STUN server over TCP that sees everyone at 198.51.100.7:[seen]; [from] holds the ports of its clients. */
    private inner class StunServer(@Volatile var seen: Int = PUBLIC) {
        val from = CopyOnWriteArrayList<Int>()
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val address = "127.0.0.1:${socket.localPort}"

        init {
            closers += socket
            daemon {
                while (true) {
                    val c = socket.accept()
                    daemon { serve(c) }
                }
            }
        }

        private fun serve(c: Socket) = c.use {
            from += c.port
            val input = DataInputStream(c.getInputStream())
            while (true) {
                val q = ByteArray(20).also { b -> input.readFully(b) }
                val magic = 0x2112A442
                c.getOutputStream().write(
                    ByteBuffer.allocate(32).putShort(0x0101).putShort(12).putInt(magic).put(q, 8, 12).putShort(0x0020).putShort(8).put(0).put(1)
                        .putShort((seen xor (magic ushr 16)).toShort()).putInt(0xC6336407.toInt() xor magic).array(),
                )
            }
        }
    }

    private fun engine(server: FakeEd2kServer, stun: List<StunServer>, on: Boolean = true, open: Boolean = true): Ed2kEngine {
        assumeTrue(SharedPort.supported)
        val list = ServerList(File(root, "data/server.met").apply { parentFile.mkdirs() }, { emptyList() })
        list.add(ServerEntry("Faux", "127.0.0.1", server.port, origin = ServerOrigin.USER))
        return Ed2kEngine(
            dataDir = File(root, "data"), downloadDir = File(root, "recus"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(
                tcpPort = ServerSocket(0, 1, phone).use { it.localPort }, kadPort = DatagramSocket(0, phone).use { it.localPort },
                kad = false, portMapping = false, openWithoutBox = on,
            ),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = false, stunServers = emptyList()) },
            bindAddress = { phone }, serverClock = { System.currentTimeMillis() + ahead.get() },
            outsideWays = OutsideWays(stun.map { it.address }, OutsidePort.Times(keepMs = 200, reconnectMs = 100, lostMs = 1_000, lookMs = 100, againMs = 60_000), test = { _, _, _ -> open }),
        ).also { closers += AutoCloseable { it.close() } }
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.nanoTime() + 30_000_000_000
        while (!ok()) {
            if (System.nanoTime() > until) throw AssertionError("$what : délai dépassé")
            Thread.sleep(50)
        }
    }

    private fun lowIdServer() = FakeEd2kServer("faux", bind = InetAddress.getByName("127.0.0.1"), lowIdFor = { 11 }).also { closers += it }

    @Test fun aLowIdOpensThePortAndTellsTheServerOnce() {
        val server = lowIdServer()
        val stun = listOf(StunServer(), StunServer())
        val e = engine(server, stun)
        e.start()
        waitFor("port ouvert") { e.state.value.externalTcpPort == PUBLIC }
        assertEquals("demandé depuis le port d'écoute", setOf(e.runningTcpPort), stun.flatMap { it.from }.toSet())
        assertEquals("annoncé aux clients et à Kad", PUBLIC, e.advertisedTcpPort())
        assertEquals(listOf(e.runningTcpPort), server.loginPorts.toList())
        ahead.addAndGet(200_000)
        waitFor("nouvelle connexion au serveur") { server.loginPorts.size == 2 }
        assertEquals(PUBLIC, server.loginPorts[1])
        ahead.addAndGet(200_000)
        Thread.sleep(2_500)
        assertEquals("une seule nouvelle connexion", 2, server.loginPorts.size)
        Socket(phone, e.runningTcpPort).use { assertTrue("le port d'écoute laisse toujours entrer", it.isConnected) }
        assertTrue(e.reachReport().last(), "ouvert ($PUBLIC)" in e.reachReport().last())
        assertEquals(HealthLevel.GOOD, PortPoints.portsPoint(HealthInput(enabled = true, serversOn = true, kadOn = false, onMobileData = true), e.state.value).level)

        e.reconfigure(e.currentOptions.copy(openWithoutBox = false))
        waitFor("port d'origine") { e.advertisedTcpPort() == e.runningTcpPort }
        waitFor("état") { e.state.value.outside == OutsideState.Idle }
    }

    @Test fun aLostPortIsToldToTheServerOnlyIfItStaysLost() {
        val server = lowIdServer()
        val stun = listOf(StunServer(), StunServer())
        val e = engine(server, stun)
        e.start()
        waitFor("port ouvert") { e.state.value.externalTcpPort == PUBLIC }
        ahead.addAndGet(200_000)
        waitFor("nouvelle connexion au serveur") { server.loginPorts.size == 2 }
        stun.forEach { it.seen = PUBLIC + 1 }
        waitFor("perdu") { e.state.value.outside == OutsideState.Failed(OutsideFailure.LOST) }
        assertEquals("port d'origine annoncé", e.runningTcpPort, e.advertisedTcpPort())
        ahead.addAndGet(300_000)
        Thread.sleep(2_500)
        assertEquals("pas encore", 2, server.loginPorts.size)
        ahead.addAndGet(400_000)
        waitFor("dit au serveur") { server.loginPorts.size == 3 }
        assertEquals(e.runningTcpPort, server.loginPorts[2])
    }

    @Test fun aHighIdNeedsNothing() {
        val server = FakeEd2kServer("faux", bind = InetAddress.getByName("127.0.0.1")).also { closers += it }
        val stun = listOf(StunServer(), StunServer())
        val e = engine(server, stun)
        e.start()
        waitFor("connecté") { server.logins.get() > 0 }
        Thread.sleep(1_500)
        assertTrue(stun.all { it.from.isEmpty() })
    }

    @Test fun offWithTheSetting() {
        val stun = listOf(StunServer(), StunServer())
        val server = lowIdServer()
        val e = engine(server, stun, on = false)
        e.start()
        waitFor("connecté") { server.logins.get() > 0 }
        Thread.sleep(1_500)
        assertTrue(stun.all { it.from.isEmpty() })
        assertFalse(e.reachReport().any { "sans la box" in it })
    }

    @Test fun aClosedPortKeepsTheLocalOne() {
        val e = engine(lowIdServer(), listOf(StunServer(), StunServer()), open = false)
        e.start()
        waitFor("essai fini") { e.state.value.outside == OutsideState.Failed(OutsideFailure.FILTERED) }
        assertEquals(e.runningTcpPort, e.advertisedTcpPort())
    }

    private companion object {
        const val PUBLIC = 40_123
    }
}
