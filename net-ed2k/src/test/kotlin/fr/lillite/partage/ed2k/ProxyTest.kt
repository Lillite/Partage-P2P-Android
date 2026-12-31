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
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A download through a SOCKS5 proxy with a login: every outgoing connection goes through it. */
class ProxyTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val root: File = Files.createTempDirectory("proxy").toFile()
    private val engines = mutableListOf<Ed2kEngine>()
    private val proxy = ServerSocket(0, 50, lo)
    private val tunnels = AtomicInteger()
    private val badLogins = AtomicInteger()

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        runCatching { proxy.close() }
        root.deleteTree()
    }

    private fun freeTcp(): Int = ServerSocket(0, 1, lo).use { it.localPort }

    /** Minimal SOCKS5 server (login "moi" / "secret", CONNECT to IPv4 only). */
    private fun runProxy() = thread(isDaemon = true) {
        while (!proxy.isClosed) {
            val c = runCatching { proxy.accept() }.getOrNull() ?: break
            thread(isDaemon = true) { runCatching { serve(c) }; runCatching { c.close() } }
        }
    }

    private fun serve(c: Socket) {
        val i = DataInputStream(c.getInputStream()); val o = c.getOutputStream()
        check(i.readByte().toInt() == 5)
        val methods = ByteArray(i.readUnsignedByte()).also { i.readFully(it) }
        check(2.toByte() in methods)
        o.write(byteArrayOf(5, 2))
        check(i.readByte().toInt() == 1)
        val u = String(ByteArray(i.readUnsignedByte()).also { i.readFully(it) })
        val p = String(ByteArray(i.readUnsignedByte()).also { i.readFully(it) })
        if (u != "moi" || p != "secret") { badLogins.incrementAndGet(); o.write(byteArrayOf(1, 1)); return }
        o.write(byteArrayOf(1, 0))
        val head = ByteArray(4).also { i.readFully(it) }
        check(head[1].toInt() == 1 && head[3].toInt() == 1)
        val ip = ByteArray(4).also { i.readFully(it) }
        val port = i.readUnsignedShort()
        val t = Socket(InetAddress.getByAddress(ip), port)
        tunnels.incrementAndGet()
        o.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); o.flush()
        val a = thread(isDaemon = true) { runCatching { c.getInputStream().copyTo(t.getOutputStream()) }; runCatching { t.shutdownOutput() } }
        runCatching { t.getInputStream().copyTo(o) }
        runCatching { c.shutdownOutput() }
        a.join(5_000)
        t.close()
    }

    private fun engine(name: String, downloads: File, port: Int, proxyCfg: ProxyConfig): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = downloads,
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = false) },
            proxyConfig = { proxyCfg },
        )
        engines += e
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what : délai dépassé")
    }

    @Test fun downloadsThroughSocks5() = runBlocking {
        runProxy()
        val shareDir = File(root, "partage-b").apply { mkdirs() }
        val data = ByteArray(3_000_000).also { java.util.Random(4).nextBytes(it) }
        File(shareDir, "proxy.bin").writeBytes(data)
        val received = File(root, "recus-a").apply { mkdirs() }
        val portB = freeTcp()
        val b = engine("b", shareDir, portB, ProxyConfig())
        val a = engine("a", received, freeTcp(), ProxyConfig(true, "127.0.0.1", proxy.localPort, "moi", "secret", localToo = true))
        b.start(); a.start()
        waitFor("B partage son fichier", 60_000) { b.shared.files.value.isNotEmpty() }
        val known = b.shared.files.value.single().known
        a.add(Links.parse("ed2k://|file|proxy.bin|${data.size}|${known.md4Hex}|/")!!)
        waitFor("A connaît le téléchargement", 10_000) { a.transfers.value.isNotEmpty() }
        a.addSources(known.md4Hex, listOf("127.0.0.1:$portB"))
        val until = System.currentTimeMillis() + 120_000
        var last = a.transfers.value.firstOrNull()
        while (System.currentTimeMillis() < until && last?.state != TransferState.FINISHED) {
            Thread.sleep(500)
            last = a.transfers.value.firstOrNull()
        }
        assertEquals("Téléchargement non terminé : $last", TransferState.FINISHED, last?.state)
        assertArrayEquals(data, File(received, "proxy.bin").readBytes())
        assertTrue("passé par le proxy", tunnels.get() >= 1)
        assertEquals(0, badLogins.get())
    }
}
