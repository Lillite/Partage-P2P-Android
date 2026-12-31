package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TestPorts
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.bittorrent.web.ApiKey
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.bittorrent.web.WebAccess
import fr.lillite.partage.bittorrent.web.WebAuth
import fr.lillite.partage.bittorrent.web.WebServer
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * LE-26: our qBittorrent-compatible API driven by the real qbittorrent-api library (Python), as
 * scripts and tools use it. The library comes from net-bittorrent/interop/qbittorrent-api.sh;
 * without it the test is skipped (never failed). CI only: needs the native engine.
 */
class QbtApiInteropTest {
    @Test fun qbittorrentApiDrivesOurApi() {
        val python = File(System.getProperty("qbtapi.python").orEmpty())
        assumeTrue("qbittorrent-api absent (net-bittorrent/interop/qbittorrent-api.sh)", python.canExecute())
        val script = listOf(File("interop/qbittorrent-api/client.py"), File("net-bittorrent/interop/qbittorrent-api/client.py")).first { it.isFile }
        val root = Files.createTempDirectory("qbtinterop").toFile()
        val engine = TorrentEngine(
            File(root, "data"),
            File(root, "dl"),
            BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false),
        )
        val key = WebAccess.newKey()
        val auth = WebAuth(WebAccess("motdepasse", apiKeys = listOf(ApiKey(key, true))))
        try {
            engine.start()
            WebServer(0, bindAll = false, auth = auth, router = Router(QbtApi(QbtContext(engine, object : QbtHooks {}, File(root, "state")), auth).routes)).use { srv ->
                val pack = File(root, "src/pack").apply { mkdirs() }
                File(pack, "a.bin").writeBytes(Random(5).nextBytes(300_000))
                File(pack, "b.bin").writeBytes(Random(6).nextBytes(90_000))
                val torrent = File(root, "pack.torrent").apply { writeBytes(TorrentBuilder().path(pack).generate().entry().bencode()) }
                // the client adds it with savepath unset: the data must be where the engine saves by default
                pack.copyRecursively(File(root, "dl/pack"))
                val p = ProcessBuilder(python.path, script.path, srv.port.toString(), "motdepasse", torrent.path, key).redirectErrorStream(true).start()
                // read on its own thread: a client that hangs is stopped after 5 minutes instead of holding the build
                var out = ""
                val reader = Thread { out = p.inputStream.bufferedReader().readText() }.apply { start() }
                if (!p.waitFor(5, TimeUnit.MINUTES)) {
                    p.destroyForcibly()
                    reader.join(10_000)
                    throw AssertionError("qbittorrent-api n'a pas fini en 5 minutes :\n$out")
                }
                reader.join(10_000)
                println(out)
                val failed = out.lines().filter { it.startsWith("ÉCHEC") }
                assertEquals(out, emptyList<String>(), failed)
                assertEquals(out, 0, p.exitValue())
                assertEquals(11, out.lines().count { it.startsWith("OK ") })
            }
        } finally {
            engine.stop()
            root.deleteTree()
        }
    }
}
