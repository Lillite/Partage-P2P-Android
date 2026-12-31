package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

/**
 * Ticket #156 : quand le port TCP d'eMule est déjà pris, jed2k ne le dit que par une alerte.
 * Le moteur l'écrit maintenant dans le Journal (avant : silence, et eMule injoignable de
 * l'extérieur sans aucune trace). CX-41 passe d'habitude au port libre suivant ; restent les cas
 * où il ne le fait pas (réglage coupé, ports transférés par un VPN, port pris juste après sa
 * vérification) : ce test coupe donc CX-41.
 */
class PortPrisTest {
    private val root: File = Files.createTempDirectory("port-pris").toFile()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() { runCatching { engine?.close() }
        root.deleteTree() }

    @Test fun aPortAlreadyTakenIsLogged() {
        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { taken ->
            val e = Ed2kEngine(
                dataDir = File(root, "data"), downloadDir = File(root, "dl"),
                serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
                bundledNodes = { null },
                options = Ed2kOptions(tcpPort = taken.localPort, kad = false, portMapping = false, portBusyNext = false),
                bindAddress = { loopback },
            )
            engine = e
            e.start()
            val wanted = "Port TCP ${taken.localPort} : eMule n'écoute pas"
            val until = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < until && Journal.recent().none { wanted in it }) Thread.sleep(100)
            assertTrue("échec d'écoute absent du Journal", Journal.recent().any { wanted in it })
        }
    }
}
