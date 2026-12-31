package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** DG-51, DG-54, DG-55 et DG-65 : ce que le journal du 30 décembre a montré côté serveurs eMule. */
class SansReseauTest {
    private val root: File = Files.createTempDirectory("sans-reseau").toFile()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        engine?.close()
        root.deleteTree()
    }

    private fun waitFor(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(50)
        }
    }

    private fun engine(list: ServerList, udp: Boolean = false, clock: () -> Long = System::currentTimeMillis) = Ed2kEngine(
        File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
        options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
        serverPolicy = { ServerPolicy(connect = !udp, secondary = 0, udpSources = udp) }, serverClock = clock,
    ).also { engine = it }

    private fun list(vararg ports: Int) = ServerList(File(root, "data/server.met"), { emptyList() }).apply {
        load()
        ports.forEach { add(ServerEntry("Serveur $it", "127.0.0.1", it)) }
    }

    /** The servers of the test, without the catalogue of less safe ones (shown, never used by themselves). */
    private fun mine(l: ServerList) = l.servers.value.filter { it.host == "127.0.0.1" }

    /** Sans réseau : aucun serveur appelé, aucun échec compté ; au retour du réseau, connexion seule. */
    @Test fun offlineTheServersAreLeftAlone() {
        // nobody listens on these ports: each login tried is a failure of the server
        val dead = List(3) { ServerSocket(0).use { s -> s.localPort } }
        FakeEd2kServer("A").use { a ->
            val l = list(*dead.toIntArray())
            val e = engine(l)
            var online = false
            e.online = { online }
            e.start()
            Thread.sleep(4_000)
            assertEquals(listOf(0, 0, 0), mine(l).map { it.fails })
            l.add(ServerEntry("Serveur A", "127.0.0.1", a.port, priority = ServerPriority.HIGH))
            Thread.sleep(1_500)
            assertEquals(0, a.logins.get())
            online = true
            waitFor("connexion au retour du réseau") { e.state.value.server?.server?.name == "Serveur A" }
        }
    }

    /** Coupé par la perte du réseau : au retour, le même serveur reprend tout de suite (avant : 2 min d'attente). */
    @Test fun aLinkCutWithTheNetworkComesBackWithIt() {
        val a = FakeEd2kServer("A")
        val port = a.port
        val l = list(port)
        val e = engine(l)
        var online = true
        e.online = { online }
        e.start()
        waitFor("connexion") { e.state.value.server != null }
        online = false
        a.close()
        waitFor("lien fermé") { e.state.value.server == null }
        FakeEd2kServer("A", port = port).use {
            online = true
            waitFor("le même serveur reprend") { e.state.value.server != null }
            assertEquals(0, mine(l).single().fails)
        }
    }

    /** Réseau perdu pendant la connexion : pas un échec du serveur ; un choix fait hors réseau est suivi au retour. */
    @Test fun aLoginCutWithTheNetworkIsNoFailure() {
        FakeEd2kServer("B").use { b ->
            val a = FakeEd2kServer("A").apply { silent = true }
            val l = list(a.port)
            val e = engine(l)
            var online = true
            e.online = { online }
            e.start()
            waitFor("connexion en cours") { a.logins.get() > 0 || a.packets.isNotEmpty() }
            online = false
            a.close()
            Thread.sleep(3_000)
            assertEquals(0, mine(l).single().fails)
            e.disconnectServers()
            val chosen = ServerEntry("Serveur B", "127.0.0.1", b.port)
            l.add(chosen)
            online = true
            e.connect(chosen)
            waitFor("serveur choisi") { e.state.value.server?.server?.name == "Serveur B" }
        }
    }

    /** DG-65 : un serveur qui répond à la demande d'état n'est pas compté en panne une minute plus tard. */
    @Test fun anAnsweredStatusRequestIsNoFailure() {
        val tcp = generateSequence { ServerSocket(0).use { it.localPort } }.first { it < 65_000 }
        val offset = AtomicLong()
        val asked = AtomicInteger()
        DatagramSocket(tcp + 4, InetAddress.getByName("127.0.0.1")).use { udp ->
            Thread {
                val buf = ByteArray(256)
                while (true) {
                    val p = DatagramPacket(buf, buf.size)
                    if (runCatching { udp.receive(p) }.isFailure) break
                    // any request gets a status: only the status one has a challenge the app waits for
                    if (buf[1] == 0x96.toByte()) asked.incrementAndGet()
                    val out = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN).put(0xE3.toByte()).put(0x97.toByte()).put(buf, 2, 4).putInt(1000).putInt(2000)
                    runCatching { udp.send(DatagramPacket(out.array(), 14, p.socketAddress)) }
                }
            }.apply { isDaemon = true }.start()
            val l = list(tcp)
            val e = engine(l, udp = true) { System.currentTimeMillis() + offset.get() }
            e.start()
            waitFor("réponse à la demande d'état") { mine(l).single().users == 1000L }
            offset.set(90_000)
            Thread.sleep(3_000)
            assertEquals(1, asked.get())
            assertEquals("il a répondu", 0, mine(l).single().fails)
        }
    }

    /** DG-55 : l'état de la session est connu dès le départ, sans attendre celui de l'écran. */
    @Test fun theSessionIsKnownToBeOpenAtOnce() {
        val e = engine(list())
        assertFalse(e.sessionOpen)
        e.start()
        assertTrue(e.sessionOpen)
        e.stop()
        assertFalse(e.sessionOpen)
    }

    /** DG-54 : jamais 5 min de silence vers le relais Kad (lien oublié en route), jamais plus d'un signe par 3 min (règle d'eMule). */
    @Test fun theBuddyHearsUsOftenEnoughAndNotTooOften() {
        val s = 1_000L
        val pings = ArrayList<Long>().apply { add(0) }
        for (t in 0..3_600 * s step 5 * s) if (Ed2kBuddy.pingDue(pings.last(), t)) pings += t
        val gaps = pings.zipWithNext { a, b -> b - a }
        assertTrue(gaps.size >= 12)
        assertTrue(gaps.all { it < 300 * s && it > 180 * s })
    }
}
