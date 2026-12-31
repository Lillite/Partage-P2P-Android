package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.dkf.jed2k.protocol.Hash
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files

/**
 * Two of our clients that cannot reach each other over TCP (both "firewalled": no server,
 * no Kad) still exchange a file: NAT traversal over UDP, the bridge, and jed2k's usual protocol.
 */
class PartageLinksTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val root: File = Files.createTempDirectory("liens").toFile()
    private val engines = mutableListOf<Ed2kEngine>()

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        root.deleteRecursively()
    }

    private fun freeTcp(): Int = ServerSocket(0, 1, lo).use { it.localPort }
    private fun freeUdp(): Int = DatagramSocket(0, lo).use { it.localPort }

    private fun engine(name: String, downloads: File): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val natPort = freeUdp()
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = downloads,
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(), kad = false, portMapping = false),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = true, natPort = natPort, stunServers = emptyList()) },
        )
        engines += e
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what : délai dépassé")
    }

    /** VP-4: muted, eMule closes its NAT traversal at once and does not open it again by itself; the next start does. */
    @Test fun mutedClosesTheNatTraversalUntilTheNextStart() {
        val e = engine("c", File(root, "recus-c").apply { mkdirs() })
        e.start()
        waitFor("traversée de NAT prête", 20_000) { (e.links.natTraversal()?.localPort ?: 0) > 0 }
        val port = e.links.natTraversal()!!.localPort
        e.mute()
        DatagramSocket(port, lo).close()
        e.links.tick()
        DatagramSocket(port, lo).close()
        e.stop()
        e.start()
        waitFor("traversée de NAT rouverte", 20_000) { (e.links.natTraversal()?.localPort ?: 0) > 0 }
    }

    /** VP-4: cut while Kad opens, just before the engine knows it: Kad closes all the same. */
    @Test fun mutedWhileKadOpens() {
        val dir = File(root, "d").apply { mkdirs() }
        val kadPort = freeUdp()
        var engine: Ed2kEngine? = null
        var cutInKad = true
        val e = Ed2kEngine(
            dataDir = File(dir, "data"), downloadDir = File(dir, "recus"),
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }), bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(), kadPort = kadPort, kad = true, portMapping = false),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = false) },
            kadConfig = {
                if (cutInKad && Thread.currentThread().stackTrace.any { it.methodName == "startKad" }) engine!!.mute()
                KadConfig()
            },
        )
        engine = e
        engines += e
        e.start()
        assertTrue(e.muted)
        fun free() = runCatching { DatagramSocket(kadPort).close() }.isSuccess
        waitFor("port de Kad fermé", 5_000) { free() }
        Thread.sleep(1_500) // not only before it opened
        assertTrue("Kad ouvert malgré la coupure", free())
        // muted while it runs: closed at once, not at its next round
        cutInKad = false
        e.stop()
        e.start()
        waitFor("Kad ouvert", 10_000) { !free() }
        e.mute()
        waitFor("port de Kad fermé aussitôt", 500) { free() } // its thread is woken; a round lasts one second
    }

    @Test fun downloadsThroughNatTraversal() = runBlocking {
        val shareDir = File(root, "partage-b").apply { mkdirs() }
        val data = ByteArray(5_000_000).also { java.util.Random(9).nextBytes(it) }
        File(shareDir, "traversée.bin").writeBytes(data)
        val received = File(root, "recus-a").apply { mkdirs() }
        val b = engine("b", shareDir)
        val a = engine("a", received)
        b.start(); a.start()
        waitFor("B partage son fichier", 60_000) { b.shared.files.value.isNotEmpty() }
        waitFor("traversée de NAT prête", 20_000) { a.links.natTraversal() != null && b.links.natTraversal() != null }
        // No STUN here: each side's "public" address is its loopback port.
        val natA = a.links.natTraversal()!!
        val natB = b.links.natTraversal()!!
        natA.setExternal(InetSocketAddress(lo, natA.localPort))
        natB.setExternal(InetSocketAddress(lo, natB.localPort))

        val known = b.shared.files.value.single().known
        a.add(Links.parse("ed2k://|file|traversée.bin|${data.size}|${known.md4Hex}|/")!!)
        waitFor("A connaît le téléchargement", 10_000) { a.transfers.value.isNotEmpty() }
        a.links.reachSource(Hash.fromString(known.md4Hex.uppercase()), Hash(), null, InetSocketAddress(lo, natB.localPort), null, null)

        val until = System.currentTimeMillis() + 120_000
        var last = a.transfers.value.firstOrNull()
        while (System.currentTimeMillis() < until && last?.state != TransferState.FINISHED) {
            Thread.sleep(500)
            last = a.transfers.value.firstOrNull()
        }
        assertEquals("Téléchargement non terminé : $last", TransferState.FINISHED, last?.state)
        assertArrayEquals(data, File(received, "traversée.bin").readBytes())
        assertTrue("passage NAT ouvert", natA.punched >= 1)
        assertTrue("B a vu un client par la traversée", natB.punched >= 1)
    }
}
