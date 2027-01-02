package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/**
 * Tickets #254 and #306: the aMule tests reserve a port with [AmuleInteropTest.freePort], which
 * lets it go before the engine takes it. When something takes it meanwhile, the engine moves to
 * the next free one (CX-41); [AmuleInteropTest.startedOn] gives the port the engine really
 * listens on, the one every source and forwarding of those tests now uses.
 */
class PortSuiviTest {
    private val root: File = Files.createTempDirectory("port-suivi").toFile()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        runCatching { engine?.close() }
        root.deleteTree()
    }

    @Test fun theTestsFollowThePortTheEngineMovedTo() {
        val asked = AmuleInteropTest().freePort()
        // taken between the reservation and the start, as by any other socket of the machine
        ServerSocket(asked).use {
            val e = Ed2kEngine(
                dataDir = File(root, "data"), downloadDir = File(root, "dl"),
                serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
                bundledNodes = { null },
                options = Ed2kOptions(tcpPort = asked, kad = false, portMapping = false),
            )
            engine = e
            val port = AmuleInteropTest().startedOn(e)
            assertNotEquals("le moteur a quitté le port pris", asked, port)
            // a source given on this port reaches the engine
            val until = System.currentTimeMillis() + 15_000
            var reached = false
            while (!reached && System.currentTimeMillis() < until) {
                reached = runCatching { Socket().use { s -> s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1_000) } }.isSuccess
                if (!reached) Thread.sleep(100)
            }
            assertTrue("le moteur écoute sur le port $port", reached)
        }
    }
}
