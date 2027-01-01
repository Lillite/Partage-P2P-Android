package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/**
 * TM-1 end to end: two whole engines with a low ID on the same server, no Kad contact between them,
 * a server that introduces them (0x60, 0x37, 0x61 as ed2k-server's README describes them): the file
 * comes over uTP on the client UDP port. The server is simulated: ed2k-server itself is not run here.
 */
class ServeurIdBasseTest {
    private val root: File = Files.createTempDirectory("idbasse").toFile()
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private fun engine(name: String, host: String, server: FakeEd2kServer, downloads: File): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val ip = InetAddress.getByName(host)
        val list = ServerList(File(dir, "data/server.met").apply { parentFile.mkdirs() }, { emptyList() })
        list.add(ServerEntry("Faux", "127.0.0.1", server.port, origin = ServerOrigin.USER))
        val e = Ed2kEngine(
            dataDir = File(dir, "data"), downloadDir = downloads, serverList = list, bundledNodes = { null },
            options = Ed2kOptions(
                tcpPort = ServerSocket(0, 1, ip).use { it.localPort }, kadPort = DatagramSocket(0, ip).use { it.localPort },
                kad = true, portMapping = false, kadLan = true,
            ),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = true, stunServers = emptyList()) },
            bindAddress = { ip },
        )
        engines += e
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(200)
        }
        throw AssertionError("$what : délai dépassé")
    }

    @Test fun downloadsFromALowIdThroughTheServer() = runBlocking {
        val ids = mapOf("127.0.0.2" to 11, "127.0.0.3" to 13)
        val port = ConcurrentHashMap<String, Int>()
        val server = FakeEd2kServer(
            "faux", bind = InetAddress.getByName("127.0.0.1"), lowIdFor = { ids[it.hostAddress] }, plainSources = true, holePunch = true,
            sources = { listOf(byteArrayOf(13, 0, 0, 0) to (port["b"] ?: 4662)) },
        )
        closers += server
        val shareDir = File(root, "partage-b").apply { mkdirs() }
        val data = ByteArray(3_000_000).also { java.util.Random(11).nextBytes(it) }
        File(shareDir, "bloque.bin").writeBytes(data)
        val received = File(root, "recus-a").apply { mkdirs() }
        val b = engine("b", "127.0.0.3", server, shareDir)
        val a = engine("a", "127.0.0.2", server, received)
        b.start()
        a.start()
        waitFor("B partage son fichier", 60_000) { b.shared.files.value.isNotEmpty() }
        waitFor("les deux ont une ID basse", 60_000) { server.udpEndpoints.size == 2 }
        val known = b.shared.files.value.single().known
        a.add(Links.parse("ed2k://|file|bloque.bin|${data.size}|${known.md4Hex}|/")!!)
        runCatching { waitFor("fichier reçu", 120_000) { a.transfers.value.firstOrNull()?.state == TransferState.FINISHED } }
            .onFailure { throw AssertionError("${it.message} ; ${a.transfers.value} ; ${a.joins()} ; ${b.joins()} ; serveur ${server.punches}") }
        assertArrayEquals(data, File(received, "bloque.bin").readBytes())
        assertTrue(server.punches.isNotEmpty())
        assertEquals("rejoint par le serveur", 1, a.joins()[JoinWay.SERVER]?.joined)
        // the server's two repeats (up to 3 s later) must not open a second stream
        Thread.sleep(4_000)
        assertEquals(JoinCount(asked = 1, joined = 1), a.joins()[JoinWay.SERVER])
        assertEquals(JoinCount(joined = 1, received = 1), b.joins()[JoinWay.SERVER])
    }
}
