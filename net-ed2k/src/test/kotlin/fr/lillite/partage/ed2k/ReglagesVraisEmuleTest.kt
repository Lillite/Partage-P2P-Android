package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

/** ED-83 : le moteur applique le maximum que l'écran accepte (1 000 par 5 s, 1 000 en cours d'ouverture), au lieu de la moitié. */
class ReglagesVraisEmuleTest {
    private lateinit var root: File
    private lateinit var engine: Ed2kEngine

    @Before fun setUp() {
        root = Files.createTempDirectory("reglages-vrais").toFile()
        engine = Ed2kEngine(
            dataDir = File(root, "data"),
            downloadDir = File(root, "recus").apply { mkdirs() },
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            bindAddress = { InetAddress.getLoopbackAddress() },
        )
        engine.start()
    }

    @After fun tearDown() {
        runCatching { engine.close() }
        root.deleteTree()
    }

    private fun session() = Ed2kEngine::class.java.getDeclaredField("session").apply { isAccessible = true }.get(engine) as org.dkf.jed2k.Session

    /** The settings the running session ends up with after [change], once a rate tick has applied it. */
    private fun applied(mark: String, change: (Ed2kOptions) -> Ed2kOptions): org.dkf.jed2k.Settings {
        engine.reconfigure(change(engine.options).copy(nickname = mark))
        val until = System.currentTimeMillis() + 20_000
        while (session().settings.clientName != mark) {
            check(System.currentTimeMillis() < until) { "réglages pas appliqués" }
            Thread.sleep(100)
        }
        return session().settings
    }

    @Test fun newConnectionsUpToTheMaximumShown() {
        assertEquals(200, applied("max") { it.copy(connectionsPerSecond = 200) }.maxConnectionsPerSecond)
        assertEquals("au-delà", 200, applied("trop") { it.copy(connectionsPerSecond = 900) }.maxConnectionsPerSecond)
        assertEquals("choix de l'utilisateur", 20, applied("choix") { it.copy(connectionsPerSecond = 20) }.maxConnectionsPerSecond)
    }

    @Test fun halfOpenConnectionsUpToTheMaximumShown() {
        assertEquals(1_000, applied("max") { it.copy(halfOpen = 1_000) }.maxHalfOpen)
        assertEquals("au-delà", 1_000, applied("trop") { it.copy(halfOpen = 9_000) }.maxHalfOpen)
        assertEquals("choix de l'utilisateur", 100, applied("choix") { it.copy(halfOpen = 100) }.maxHalfOpen)
    }
}
