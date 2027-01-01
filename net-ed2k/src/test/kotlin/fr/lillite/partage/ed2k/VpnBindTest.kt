package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/**
 * eMule tied to one address (a VPN's): outgoing connections leave from it and the
 * listening port answers on it only. Uses a private address of this machine as the "VPN".
 */
class VpnBindTest {
    private fun lanAddress(): java.net.Inet4Address? =
        java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()).filter { it.isUp }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    @Test fun everySocketUsesTheBoundAddress() = runBlocking {
        val vpn = lanAddress()
        assumeTrue("aucune adresse privée locale : test ignoré", vpn != null)
        val root = Files.createTempDirectory("ed2k-vpn").toFile()
        val port = freePort()
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), ServerList(File(root, "data/server.met"), { emptyList() }), { null },
            Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
            bindAddress = { vpn },
        )
        val source = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).apply { soTimeout = 20_000 }
        try {
            e.start()
            assertEquals(vpn!!.hostAddress, e.boundTo)
            // Listening: on the VPN address only (start() returns before the session listens, #156).
            awaitListening(vpn.hostAddress, port)
            Socket().use { s -> s.connect(InetSocketAddress(vpn, port), 2_000) }
            val viaLoopback = runCatching { Socket().use { s -> s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2_000) } }
            assertTrue("le port ne doit pas répondre hors du VPN", viaLoopback.isFailure)
            // Outgoing: from the VPN address, even towards 127.0.0.1.
            e.add(Links.parse("ed2k://|file|vpn.bin|1000000|0123456789abcdef0123456789abcdef|/|sources,127.0.0.1:${source.localPort}|/")!!)
            val peer = source.accept()
            assertNotNull(peer)
            assertEquals("adresse de départ", vpn.hostAddress, (peer.remoteSocketAddress as InetSocketAddress).address.hostAddress)
            peer.close()
        } finally {
            source.close()
            e.close()
            root.deleteTree()
        }
    }
}
