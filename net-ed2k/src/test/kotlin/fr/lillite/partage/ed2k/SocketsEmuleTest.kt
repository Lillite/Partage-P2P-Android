package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.ServerConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        root.deleteTree()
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

    /**
     * Coupures « Serveur eMule perdu » (26 déc.): a server that never answers OP_GETSERVERLIST is
     * asked once, then kept alive as aMule does (an empty OP_OFFERFILES), and never cut for that.
     */
    @Test fun serverThatNeverAnswersTheListStaysConnected() {
        val srv = FakeEd2kServer("A").also { closers += it }
        srv.answersServerList = false
        val e = engine(srv, Ed2kOptions(tcpPort = freeBlock(), kad = false, portMapping = false, serverPingSeconds = 2))
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        val offersAtLogin = srv.packets.count { it == "15" }
        Thread.sleep(12_000)
        assertNotNull("serveur muet aux demandes de liste : le lien reste", e.state.value.server)
        assertEquals("un seul login", 1, srv.logins.get())
        assertEquals("une seule demande de liste", 1, srv.packets.count { it == "14" })
        assertTrue("maintien en vie comme aMule", srv.packets.count { it == "15" } - offersAtLogin >= 2)
    }

    /** Review of the 26 Dec.: a server that answers the list once, then never, is not cut either. */
    @Test fun serverThatAnswersTheListOnceStaysConnected() {
        val srv = FakeEd2kServer("A").also { closers += it }
        srv.listAnswersLeft = 1
        val e = engine(srv, Ed2kOptions(tcpPort = freeBlock(), kad = false, portMapping = false, serverPingSeconds = 2))
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        Thread.sleep(16_000)
        assertNotNull("serveur qui ne répond qu'une fois : le lien reste", e.state.value.server)
        assertEquals("un seul login", 1, srv.logins.get())
        assertEquals("deux demandes de liste, puis maintien en vie seul", 2, srv.packets.count { it == "14" })
    }

    /** A server link that goes silent (dead on the way) is dropped after 1.5 pings; an answering one is kept. */
    @Test fun deadServerLinkIsSeen() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(srv, Ed2kOptions(tcpPort = freeBlock(), kad = false, portMapping = false, serverPingSeconds = 2))
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        Thread.sleep(12_000)
        assertNotNull("pings répondus : le lien reste", e.state.value.server)
        assertTrue("trois contrôles répondus avant de faire confiance au serveur", srv.packets.count { it == "14" } >= 3)
        assertEquals("un seul login", 1, srv.logins.get())
        val t0 = System.currentTimeMillis()
        srv.silent = true
        waitFor(15_000, "lien mort vu") { e.serverLinkSocket() == null || e.state.value.server == null }
        val ms = System.currentTimeMillis() - t0
        println("Mesure CX-41 : lien serveur muet coupé en $ms ms (ping toutes les 2 s ; 60 s dans l'appli, coupure vers 2 min après deux contrôles sans réponse)")
        assertTrue(ms < 10_000)
    }

    /**
     * Ticket #268: with pings every 2 s on one-second ticks, the next ping can leave just after 3 s
     * of silence; the link stays until a ping goes unanswered, and dies when one does.
     */
    @Test fun serverLinkWaitsForAnUnansweredPing() {
        val t = 100_000L
        // last answer 3.1 s ago, the next ping not sent yet: alive (the old rule cut it here)
        assertFalse(ServerConnection.linkTimedOut(t, t - 3_100, t - 3_100, 2))
        // a ping sent 1 s ago, still unanswered: alive (a slow machine answers late)
        assertFalse(ServerConnection.linkTimedOut(t, t - 4_000, t - 1_000, 2))
        // a ping unanswered for 2.5 s after 5 s of silence: dead
        assertTrue(ServerConnection.linkTimedOut(t, t - 5_000, t - 2_500, 2))
        // the app's interval: a ping unanswered for 31 s after 91 s of silence, as before (90 s)
        assertTrue(ServerConnection.linkTimedOut(t + 91_000, t, t + 60_000, 60))
        assertFalse(ServerConnection.linkTimedOut(t + 89_000, t, t + 60_000, 60))
        // silent past 90 s but the ping just left: wait for its answer
        assertFalse(ServerConnection.linkTimedOut(t + 91_000, t, t + 80_000, 60))
        // pings off: never
        assertFalse(ServerConnection.linkTimedOut(t + 1_000_000, t, t, 0))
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
