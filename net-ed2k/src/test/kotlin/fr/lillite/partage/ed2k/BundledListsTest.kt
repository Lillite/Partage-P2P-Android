package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * EM-6: on the very first start, with no network and nothing downloaded yet, eMule already has
 * servers to connect to (the bundled server.met) and Kad contacts (the bundled nodes.dat).
 */
class BundledListsTest {
    private val serverMet = File("../app/src/main/assets/server.met")
    private val nodesDat = File("../app/src/main/assets/nodes.dat")

    private fun freePort() = java.net.ServerSocket(0).use { it.localPort }
    private fun freeUdpPort() = java.net.DatagramSocket(0).use { it.localPort }

    @Test fun firstStartOfflineHasServersAndKadContacts() {
        val root = Files.createTempDirectory("ed2k-premier").toFile()
        val bundled = ServerMet.read(serverMet.readBytes(), ServerOrigin.BUNDLED)
        val list = ServerList(File(root, "data/server.met"), { bundled })
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { nodesDat.readBytes() },
            options = Ed2kOptions(tcpPort = freePort(), kadPort = freeUdpPort(), kad = true, portMapping = false),
        )
        try {
            list.load()
            assertTrue("serveurs livrés chargés : ${list.servers.value.size}", list.servers.value.size >= 10)
            // Kad keeps a contact once it answers a hello: offline, the bundled nodes are only
            // asked. What must hold: the file gives contacts, and Kad starts with them.
            val nodes = org.dkf.jed2k.protocol.kad.KadNodesDat()
            nodes.get(java.nio.ByteBuffer.wrap(nodesDat.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN))
            val count = nodes.contacts.size + (nodes.bootstrapEntries?.list?.size ?: 0)
            assertTrue("contacts Kad livrés : $count", count >= 50)
            e.start()
            assertTrue("Kad démarré", e.kadDetails() != null)
            // EM-14, EM-18: the shipped contacts can be given to Kad again at any time
            assertTrue("contacts livrés rechargés", e.kadReloadBundled() >= 50)
        } finally {
            e.close()
            root.deleteTree()
        }
    }
}
