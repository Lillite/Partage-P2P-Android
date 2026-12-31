package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Two fake eD2k servers on 127.0.0.1: the engine logs on to both (primary and
 * secondary), asks both for sources, takes the servers they announce, and moves
 * to the secondary when the primary goes away.
 */
class MultiServerTest {
    private val root: File = Files.createTempDirectory("multi").toFile()
    private val fakes = CopyOnWriteArrayList<FakeEd2kServer>()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        engine?.close()
        fakes.forEach { it.close() }
        root.deleteTree()
    }

    private fun waitFor(ms: Long = 15_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(100)
        }
    }

    @Test fun primaryAndSecondaryServers() {
        val a = FakeEd2kServer("A").also { fakes += it }
        val b = FakeEd2kServer("B", announce = byteArrayOf(8, 8, 4, 4)).also { fakes += it }
        val list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Serveur A", "127.0.0.1", a.port, priority = ServerPriority.HIGH))
        list.add(ServerEntry("Serveur B", "127.0.0.1", b.port))
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 1, udpSources = false) },
        )
        engine = e
        e.start()

        waitFor(what = "connexion principale") { e.state.value.server != null }
        assertEquals("Serveur A", e.state.value.server!!.server.name)
        assertTrue(e.state.value.server!!.highId)
        waitFor(what = "connexion secondaire") { e.state.value.secondary.isNotEmpty() }
        assertEquals("Serveur B", e.state.value.secondary.single().server.name)

        val hex = "0123456789abcdef0123456789abcdef"
        runBlocking { e.add(Links.parse("ed2k://|file|test.bin|1000000|$hex|/")!!) }
        waitFor(what = "sources demandées aux deux serveurs") { hex in a.sourceRequests && hex in b.sourceRequests }

        // The server B announced is in the list, marked as such.
        waitFor(what = "serveur annoncé") { list.get("8.8.4.4:4661") != null }
        assertEquals(ServerOrigin.SERVER, list.get("8.8.4.4:4661")!!.origin)
        assertTrue(e.serverMessages.any { it.contains("Bienvenue sur A") })

        // The primary goes away: B takes over at once.
        a.close()
        waitFor(what = "bascule sur B") { e.state.value.server?.server?.name == "Serveur B" }
        assertNotNull(list.get("127.0.0.1:${b.port}")!!.lastSeen.takeIf { it > 0 })
        assertTrue(b.logins.get() >= 2)
    }

    /** Coupures du 26 déc.: while the primary (re)connects, the secondary links stay (none dropped). */
    @Test fun secondariesStayWhileThePrimaryConnects() {
        val a = FakeEd2kServer("A").also { fakes += it }
        val b = FakeEd2kServer("B").also { fakes += it }
        val c = FakeEd2kServer("C").also { fakes += it }
        c.silent = true // its login hangs: the primary stays « connecting »
        val list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Serveur A", "127.0.0.1", a.port, priority = ServerPriority.HIGH))
        list.add(ServerEntry("Serveur B", "127.0.0.1", b.port))
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 1, udpSources = false) },
        )
        engine = e
        e.start()
        waitFor(what = "connexion secondaire") { e.state.value.server != null && e.state.value.secondary.isNotEmpty() }
        val secondary = e.state.value.secondary.single().server.name
        val fake = if (secondary == "Serveur B") b else a
        e.connect(ServerEntry("Serveur C", "127.0.0.1", c.port))
        waitFor(what = "principal en connexion") { e.state.value.server == null }
        Thread.sleep(3_000)
        assertEquals("le secondaire reste pendant la connexion du principal", listOf(secondary), e.state.value.secondary.map { it.server.name })
        assertEquals(1, fake.logins.get())
        // the hanging login gives up (20 s): the secondary already logged in becomes the primary
        waitFor(40_000, "le secondaire reprend la place du principal") { e.state.value.server?.server?.name == secondary }
    }
}
