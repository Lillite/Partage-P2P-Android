package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** FTP web seeds (BEP 19, P-2) against a small FTP server on this machine. */
class FtpSeedsTest {
    private val closers = CopyOnWriteArrayList<AutoCloseable>()
    @After fun tearDown() = closers.forEach { runCatching { it.close() } }

    /** Anonymous FTP over [root]: EPSV (or PASV only), REST, RETR; no TLS (AUTH refused). */
    private class FakeFtp(val root: File, val epsv: Boolean = true) : AutoCloseable {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val commands = CopyOnWriteArrayList<String>()
        val bytesSent = AtomicLong()
        init { thread(isDaemon = true) { while (!server.isClosed) { val c = runCatching { server.accept() }.getOrNull() ?: break; thread(isDaemon = true) { serve(c) } } } }
        val port get() = server.localPort

        private fun serve(c: Socket) = c.use {
            val r = c.getInputStream().bufferedReader(); val w = c.getOutputStream()
            fun say(s: String) { w.write("$s\r\n".toByteArray()); w.flush() }
            say("220-Bienvenue"); say("220 prêt")
            var data: ServerSocket? = null; var rest = 0L
            while (true) {
                val line = r.readLine() ?: break
                commands += line
                val cmd = line.substringBefore(' ').uppercase(); val arg = line.substringAfter(' ', "")
                when (cmd) {
                    "AUTH" -> say("502 pas de TLS ici")
                    "USER" -> say("331 mot de passe")
                    "PASS" -> say("230 entré")
                    "TYPE" -> say("200 binaire")
                    "EPSV" -> if (!epsv) say("500 inconnu") else { data = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); say("229 Entering Extended Passive Mode (|||${data!!.localPort}|)") }
                    "PASV" -> { data = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); val p = data!!.localPort; say("227 Entering Passive Mode (10,0,0,9,${p / 256},${p % 256})") }
                    "REST" -> { rest = arg.toLong(); say("350 reprise à $rest") }
                    "RETR" -> {
                        val f = File(root, arg.removePrefix("/"))
                        if (!f.isFile) { say("550 introuvable"); continue }
                        say("150 envoi")
                        val d = data!!.accept(); data!!.close()
                        var aborted = false
                        runCatching {
                            f.inputStream().use { inp ->
                                inp.skip(rest)
                                val buf = ByteArray(16 * 1024)
                                while (true) { val n = inp.read(buf); if (n < 0) break; d.getOutputStream().write(buf, 0, n); bytesSent.addAndGet(n.toLong()) }
                            }
                        }.onFailure { aborted = true }
                        runCatching { d.close() }
                        rest = 0
                        say(if (aborted) "426 transfert interrompu" else "226 fini")
                    }
                    "QUIT" -> { say("221 au revoir"); break }
                    else -> say("502 non")
                }
            }
        }
        override fun close() { server.close() }
    }

    @Test fun clientReadsRanges() {
        val root = Files.createTempDirectory("ftp").toFile()
        val payload = Random(7).nextBytes(300_000)
        File(root, "dossier").mkdirs(); File(root, "dossier/f.bin").writeBytes(payload)
        for (epsv in listOf(true, false)) {
            val ftp = FakeFtp(root, epsv).also { closers += it }
            FtpClient("127.0.0.1", ftp.port).use { c ->
                assertArrayEquals(payload.copyOfRange(0, 1000), c.read("/dossier/f.bin", 0, 1000))
                assertArrayEquals(payload.copyOfRange(123_456, 223_456), c.read("/dossier/f.bin", 123_456, 100_000))
                // One control connection for every read, resumed with REST.
                assertTrue(ftp.commands.contains("REST 123456"))
                assertEquals(1, ftp.commands.count { it.startsWith("USER") })
                // Past the end: an error, not short data.
                val e = runCatching { c.read("/dossier/f.bin", 299_000, 5_000) }.exceptionOrNull()
                assertTrue(e?.message, e?.message?.contains("trop court") == true)
                val missing = runCatching { c.read("/absent.bin", 0, 10) }.exceptionOrNull()
                assertTrue(missing is FtpClient.FtpException && missing.code == 550)
                // Still usable after errors.
                assertArrayEquals(payload.copyOfRange(5, 10), c.read("/dossier/f.bin", 5, 5))
            }
        }
        root.deleteTree()
    }

    @Test fun pathsFollowBep19() {
        fun l(multi: Boolean) = FtpSeeds.Layout("id", emptyList(), "Mon dossier", multi, emptyList(), 16384, 0)
        val f = FtpSeeds.FileEntry("Mon dossier/sous/a.bin", 0, 1, false)
        assertEquals("/pub/x.iso", FtpSeeds.pathOf(java.net.URI("ftp://h/pub/x.iso"), l(false), f))
        assertEquals("/pub/Mon dossier", FtpSeeds.pathOf(java.net.URI("ftp://h/pub/"), l(false), f))
        assertEquals("/pub/Mon dossier/sous/a.bin", FtpSeeds.pathOf(java.net.URI("ftp://h/pub"), l(true), f))
        assertEquals("/pub/Mon dossier/sous/a.bin", FtpSeeds.pathOf(java.net.URI("ftp://h/pub/"), l(true), f))
    }

    /** A multi-file torrent whose only source is an FTP mirror: it completes, every piece checked. */
    @Test fun torrentCompletesFromAnFtpMirror() = runBlocking {
        val root = Files.createTempDirectory("ftpbt").toFile()
        val content = File(root, "srv/Lot").apply { mkdirs() }
        val a = Random(1).nextBytes(700_000); val b = Random(2).nextBytes(333_333)
        File(content, "a.bin").writeBytes(a); File(content, "b.bin").writeBytes(b)
        val ftp = FakeFtp(File(root, "srv")).also { closers += it }
        val torrent = TorrentBuilder().path(content).pieceSize(64 * 1024)
            .addUrlSeed("ftp://127.0.0.1:${ftp.port}/").generate().entry().bencode()
        val dl = File(root, "dl")
        val engine = TorrentEngine(File(root, "data"), dl, BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        ))
        try {
            engine.start()
            val id = engine.addTorrentBytes(torrent)
            val end = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < end && engine.transfers.value.none { it.id == id && it.progress >= 1f }) Thread.sleep(250)
            println("FTP : ${engine.ftpSeeds.piecesDelivered} morceaux reçus du miroir, ${ftp.bytesSent.get()} octets envoyés par le serveur")
            assertTrue(engine.transfers.value.first { it.id == id }.let { it.progress >= 1f && it.state != TransferState.ERROR })
            assertArrayEquals(a, File(dl, "Lot/a.bin").readBytes())
            assertArrayEquals(b, File(dl, "Lot/b.bin").readBytes())
            assertTrue(engine.ftpSeeds.piecesDelivered > 0)
            // Few requests and little waste: runs of pieces, the server stopped after each range.
            val retr = ftp.commands.count { it.startsWith("RETR") }
            assertTrue("$retr RETR", retr <= 8)
        } finally {
            engine.close()
            root.deleteTree()
        }
    }
}
