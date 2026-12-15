package fr.lillite.partage.ed2k

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** CX-41: eMule's sockets: a taken port, the server link's keep-alive and ping, the buffers. */
class SocketsEmuleTest {
    private val root: File = Files.createTempDirectory("cx41").toFile()
    private val closers = CopyOnWriteArrayList<AutoCloseable>()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        engine?.close()
        for (c in closers) {
            try { c.close() } catch (_: Exception) { }
        }
        root.deleteRecursively()
    }

    private fun waitFor(ms: Long = 20_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(50)
        }
    }

    private fun serverList(srv: FakeEd2kServer): ServerList {
        val list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Serveur ${srv.name}", "127.0.0.1", srv.port, priority = ServerPriority.HIGH))
        return list
    }

    private fun engine(srv: FakeEd2kServer, o: Ed2kOptions, moved: (Int, Int) -> Unit = { _, _ -> }) = Ed2kEngine(
        File(root, "data"), File(root, "dl"), serverList = serverList(srv), bundledNodes = { null },
        options = o, serverPolicy = { ServerPolicy(secondary = 0, udpSources = false) }, gateway = { null },
        onPortsMoved = moved,
    ).also { engine = it }

    /** A TCP port, its UDP port + 4 and the 10 following ones free on every address. */
    private fun freeBlock(): Int {
        while (true) {
            val p = (20_000..60_000).random()
            if ((0..14).all { PortProbe.tcpFree(p + it) && PortProbe.udpFree(p + it) }) return p
        }
    }

    /** The kept TCP port and the Kad port are taken by another app: the next free ones are used, announced and kept. */
    @Test fun takenPortMovesToTheNextOne() {
        val p = freeBlock()
        closers += ServerSocket().apply { bind(InetSocketAddress(p)) }
        val kadPort = p + 12
        closers += DatagramSocket(InetSocketAddress(kadPort))
        val srv = FakeEd2kServer("A").also { closers += it }
        val moved = CopyOnWriteArrayList<Pair<Int, Int>>()
        val e = engine(srv, Ed2kOptions(tcpPort = p, kadPort = kadPort, kad = true, portMapping = false)) { t, u -> moved += t to u }
        e.start()
        waitFor(what = "connexion au serveur") { e.state.value.server != null }
        assertEquals(p + 1, e.runningTcpPort)
        assertEquals("le port UDP suivant libre (le port + 4 du TCP évité)", kadPort + 1, e.currentOptions.kadPort)
        assertEquals("gardés par l'appli", listOf((p + 1) to (kadPort + 1)), moved.toList())
        assertEquals("le serveur reçoit le nouveau port", listOf(p + 1), srv.loginPorts.toList())
    }

    /** The ports a VPN forwards (restartOnPorts) are never moved, even taken. */
    @Test fun vpnPortsAreNeverMoved() {
        val p = freeBlock()
        val srv = FakeEd2kServer("A").also { closers += it }
        val moved = CopyOnWriteArrayList<Pair<Int, Int>>()
        val e = engine(srv, Ed2kOptions(tcpPort = p, kad = false, portMapping = false)) { t, u -> moved += t to u }
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        val q = freeBlock()
        closers += ServerSocket().apply { bind(InetSocketAddress(q)) }
        e.restartOnPorts(q, q + 12)
        assertEquals(q, e.runningTcpPort)
        assertTrue(moved.isEmpty())
    }

    /** Free ports are kept as they are; with the setting off a taken port is not moved. */
    @Test fun freeOrSettingOffKeepsThePort() {
        val p = freeBlock()
        val srv = FakeEd2kServer("A").also { closers += it }
        val moved = CopyOnWriteArrayList<Pair<Int, Int>>()
        val e = engine(srv, Ed2kOptions(tcpPort = p, kad = false, portMapping = false)) { t, u -> moved += t to u }
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        assertEquals(p, e.runningTcpPort)
        e.close(); engine = null
        val q = freeBlock()
        closers += ServerSocket().apply { bind(InetSocketAddress(q)) }
        val e2 = engine(srv, Ed2kOptions(tcpPort = q, kad = false, portMapping = false, portBusyNext = false)) { t, u -> moved += t to u }
        e2.start()
        waitFor(what = "connexion sur le port pris") { srv.loginPorts.size == 2 }
        assertEquals("le port gardé est annoncé tel quel", q, srv.loginPorts.last())
        assertTrue(moved.isEmpty())
    }

    /** A server link that goes silent (dead on the way) is dropped after 1.5 pings; an answering one is kept. */
    @Test fun deadServerLinkIsSeen() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(srv, Ed2kOptions(tcpPort = freeBlock(), kad = false, portMapping = false, serverPingSeconds = 2))
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        Thread.sleep(6_000)
        assertNotNull("pings répondus : le lien reste", e.state.value.server)
        assertEquals("un seul login", 1, srv.logins.get())
        val t0 = System.currentTimeMillis()
        srv.silent = true
        waitFor(15_000, "lien mort vu") { e.serverLinkSocket() == null || e.state.value.server == null }
        val ms = System.currentTimeMillis() - t0
        println("Mesure CX-41 : lien serveur muet coupé en $ms ms (ping toutes les 2 s ; 60 s dans l'appli, coupure en 90 s)")
        assertTrue(ms < 10_000)
    }

    /** Keep-alive on the server link by default, off with the setting; buffers set when chosen. */
    @Test fun serverLinkKeepAliveAndBuffers() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(srv, Ed2kOptions(tcpPort = freeBlock(), kad = false, portMapping = false, socketSendKb = 512, socketReceiveKb = 512))
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        val (keep, snd, rcv) = e.serverLinkSocket()!!
        assertEquals(true, keep)
        // the system caps a chosen size at its own ceiling (wmem_max, rmem_max)
        fun ceiling(f: String) = runCatching { File("/proc/sys/net/core/$f").readText().trim().toInt() }.getOrDefault(Int.MAX_VALUE)
        assertTrue("tampon d'envoi choisi ($snd)", (snd ?: 0) >= minOf(512 * 1024, ceiling("wmem_max")))
        assertTrue("tampon de réception choisi ($rcv)", (rcv ?: 0) >= minOf(512 * 1024, ceiling("rmem_max")))
        e.close(); engine = null
        val e2 = engine(srv, Ed2kOptions(tcpPort = freeBlock(), kad = false, portMapping = false, serverKeepAlive = false))
        e2.start()
        waitFor(what = "connexion") { e2.state.value.server != null }
        assertEquals(false, e2.serverLinkSocket()!!.first)
    }
}
