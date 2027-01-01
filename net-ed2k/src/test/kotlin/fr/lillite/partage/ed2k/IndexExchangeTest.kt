package fr.lillite.partage.ed2k

import fr.lillite.partage.core.SharedIndex
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.index.Ed2kIndexShare
import fr.lillite.partage.core.index.Ed2kStoredFile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

/** Two of our clients: one serves its DHT index, the other searches it over the eD2k link. */
class IndexExchangeTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val root: File = Files.createTempDirectory("index").toFile()
    private val engines = mutableListOf<Ed2kEngine>()

    @After fun tearDown() { engines.forEach { runCatching { it.close() } }
        root.deleteTree() }

    private fun freeTcp(): Int = ServerSocket(0, 1, lo).use { it.localPort }

    private fun engine(name: String, port: Int): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"), downloadDir = File(dir, "dl"),
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = false) },
        )
        engines += e
        return e
    }

    @Test fun searchesAnotherUsersIndex() = runBlocking {
        val portB = freeTcp()
        val b = engine("b", portB)
        val a = engine("a", freeTcp())
        val entries = listOf(
            SharedIndex.Entry("aa".repeat(20), "Ubuntu 24.04 desktop", 6_000_000_000, 1),
            SharedIndex.Entry("bb".repeat(20), "Debian 13 netinst", 700_000_000, 1),
        )
        var asked = 0
        b.indexExchange.serve = { req -> asked++; SharedIndex.serve(req) { t, l, o -> entries.filter { it.name.contains(t, true) }.drop(o).take(l) } }
        b.start(); a.start()
        // B must listen before A asks: otherwise the connection is refused (#121)
        listening(portB)
        val bytes = withTimeout(30_000) { a.indexExchange.ask("127.0.0.1", portB, SharedIndex.encodeRequest(SharedIndex.Request("ubuntu", 0, 50))) }
        val answer = SharedIndex.decodeAnswer(bytes)!!
        assertEquals(listOf("Ubuntu 24.04 desktop"), answer.entries.map { it.name })
        assertEquals(1, asked)
        // Not shared any more: refused, never answered.
        b.indexExchange.serve = null
        val refused = runCatching { withTimeout(30_000) { a.indexExchange.ask("127.0.0.1", portB, SharedIndex.encodeRequest(SharedIndex.Request("debian", 0, 50))) } }
        assertTrue(refused.toString(), refused.exceptionOrNull()?.message?.contains("non partagé") == true)
    }

    /** Waits until something accepts TCP connections on [port] (the engine starts in the background). */
    private fun listening(port: Int) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            val ok = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(lo, port), 500) } }.isSuccess
            if (ok) return
            Thread.sleep(100)
        }
        error("le port $port n'écoute pas")
    }

    /** #121: nobody listens on the port: the request fails at once with the reason, never after 30 s. */
    @Test fun unreachableClientFailsAtOnce() = runBlocking {
        val a = engine("a", freeTcp())
        a.start()
        val closed = freeTcp()
        val t0 = System.currentTimeMillis()
        val r = runCatching { withTimeout(30_000) { a.indexExchange.ask("127.0.0.1", closed, SharedIndex.encodeRequest(SharedIndex.Request("ubuntu", 0, 50))) } }
        val took = System.currentTimeMillis() - t0
        val msg = r.exceptionOrNull()?.message.orEmpty()
        assertTrue(r.toString(), msg.contains("injoignable") || msg.contains("Connexion impossible"))
        assertTrue("échec en $took ms", took < 15_000)
        // a second request to the same address fails too: nothing stayed queued
        val again = runCatching { withTimeout(30_000) { a.indexExchange.ask("127.0.0.1", closed, SharedIndex.encodeRequest(SharedIndex.Request("debian", 0, 50))) } }
        val again2 = again.exceptionOrNull()?.message.orEmpty()
        assertTrue(again.toString(), again2.contains("injoignable") || again2.contains("Connexion impossible"))
        assertTrue("échec en ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 25_000)
    }

    @Test fun profileCarriesTheIndexSize() {
        val m = DirectoryMe(org.dkf.jed2k.protocol.Hash.random(true), "203.0.113.9", 4662, 10, false)
        val parsed = Directory.parse(listOf(Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "x", sharedIndex = 10_000), m)))
        assertEquals(10_000, parsed.single().indexEntries)
        val none = Directory.parse(listOf(Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "x"), m)))
        assertEquals(0, none.single().indexEntries)
    }

    /** RS-143: a page of the public eMule index goes over the link, made off the session thread; refused when not shared. */
    @Test fun rs143EmuleIndexPagesGoOverTheLink() = runBlocking {
        val portB = freeTcp()
        val b = engine("b", portB)
        val a = engine("a", freeTcp())
        val rows = (1..3).map { it.toLong() to Ed2kStoredFile("%032x".format(it), "Fichier $it.mkv", 1_000L + it, 2, 1, 1_700_000_000_000L) }
        var thread = ""
        b.indexExchange.serveEd2k = { req ->
            thread = Thread.currentThread().name
            Ed2kIndexShare.serve(req, { after, n -> rows.filter { it.first > after }.take(n) }, emptySet())
        }
        b.start(); a.start()
        listening(portB)
        val bytes = withTimeout(30_000) { a.indexExchange.ask("127.0.0.1", portB, Ed2kIndexShare.encodeRequest(0), IndexExchange.KIND_ED2K_REQUEST) }
        val answer = Ed2kIndexShare.decodeAnswer(bytes, 0)!!
        assertEquals(listOf("Fichier 1.mkv", "Fichier 2.mkv", "Fichier 3.mkv"), answer.entries.map { it.name })
        assertEquals("eMule index partagé", thread)
        // the DHT index is another service: not answered from the eMule one
        val dht = runCatching { withTimeout(30_000) { a.indexExchange.ask("127.0.0.1", portB, SharedIndex.encodeRequest(SharedIndex.Request("fichier", 0, 50))) } }
        assertTrue(dht.toString(), dht.isFailure)
        b.indexExchange.serveEd2k = null
        val refused = runCatching { withTimeout(30_000) { a.indexExchange.ask("127.0.0.1", portB, Ed2kIndexShare.encodeRequest(0), IndexExchange.KIND_ED2K_REQUEST) } }
        assertTrue(refused.toString(), refused.exceptionOrNull()?.message?.contains("non partagé") == true)
    }
}
