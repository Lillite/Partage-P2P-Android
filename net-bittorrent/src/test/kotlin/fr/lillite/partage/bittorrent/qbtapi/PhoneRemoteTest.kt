package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TestPorts
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.bittorrent.web.WebAccess
import fr.lillite.partage.bittorrent.web.WebAuth
import fr.lillite.partage.bittorrent.web.WebServer
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.SendOptions
import fr.lillite.partage.search.seedbox.remote.RemoteClient
import fr.lillite.partage.search.seedbox.remote.RemotePriority
import fr.lillite.partage.search.seedbox.remote.RemoteState
import fr.lillite.partage.search.seedbox.remote.Remotes
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * LE-43: the page « Clients distants » drives another phone running Partage P2P: the same
 * qBittorrent remote that drives qBittorrent, against this app's API (lot 4a), on the real
 * engine. CI only: needs the native engine.
 */
class PhoneRemoteTest {
    private lateinit var root: File
    private lateinit var engine: TorrentEngine
    private lateinit var server: WebServer

    @Before fun up() {
        root = Files.createTempDirectory("telephone").toFile()
        engine = TorrentEngine(
            File(root, "data"),
            File(root, "dl"),
            BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false),
        )
        engine.start()
        val auth = WebAuth(WebAccess("motdepasse"))
        val api = QbtApi(QbtContext(engine, object : QbtHooks {}, File(root, "state")), auth)
        server = WebServer(0, bindAll = false, auth = auth, router = Router(api.routes))
    }

    @After fun down() {
        server.close()
        engine.stop()
        root.deleteTree()
    }

    // the test's own thread: the engine and the server run in real time
    @Test fun thePageDrivesAnotherPhone() = runBlocking {
        val c = Remotes.client(SeedboxConfig("tel", "Téléphone", SeedboxKind.QBITTORRENT, "http://127.0.0.1:${server.port}", "admin", "motdepasse"), http = OkHttpClient())!!
        assertTrue(c.status().version.isNotBlank())
        drive(c)
    }

    private suspend fun drive(c: RemoteClient) {
        val (bytes, hash) = smallTorrent()
        c.addTorrent(bytes, "essai.torrent", SendOptions(paused = true))
        val t = until("ajouté") { c.torrents().firstOrNull { it.hash.equals(hash, true) } }
        assertEquals("essai", t.name)
        assertEquals(listOf("a.bin", "b.bin"), c.files(t.hash).map { it.name.substringAfterLast('/') })
        c.setPriority(t.hash, listOf(1), RemotePriority.SKIP)
        until("fichier ignoré") { c.files(t.hash).getOrNull(1)?.takeIf { it.priority == RemotePriority.SKIP } }
        c.start(listOf(t.hash))
        until("démarré") { c.torrents().firstOrNull { it.hash == t.hash }?.takeIf { it.state != RemoteState.STOPPED } }
        c.stop(listOf(t.hash))
        until("arrêté") { c.torrents().firstOrNull { it.hash == t.hash }?.takeIf { it.state == RemoteState.STOPPED } }
        c.setTorrentLimits(listOf(t.hash), 200_000, 100_000)
        c.setGlobalLimits(500_000, 0)
        until("limite globale") { c.status().takeIf { it.downLimit == 500_000L } }
        c.setAltSpeed(true)
        until("tortue") { c.status().takeIf { it.altSpeed } }
        c.setAltSpeed(false)
        c.setGlobalLimits(0, 0)
        c.trackers(t.hash)
        c.peers(t.hash)
        c.remove(listOf(t.hash), deleteFiles = true)
        until("supprimé") { c.torrents().takeIf { l -> l.none { it.hash == t.hash } } }
    }

    private suspend fun <T : Any> until(what: String, check: suspend () -> T?): T {
        repeat(60) {
            check()?.let { return it }
            delay(500)
        }
        error("pas atteint en 30 s : $what")
    }

    /** A small two-file .torrent (v1) and its info hash; no data exists. */
    private fun smallTorrent(): Pair<ByteArray, String> {
        val piece = 16384
        val data = ByteArray(30_000)
        val pieces = ByteArrayOutputStream()
        for (off in data.indices step piece) pieces.write(MessageDigest.getInstance("SHA-1").digest(data.copyOfRange(off, minOf(off + piece, data.size))))
        val info = ByteArrayOutputStream().apply {
            write("d5:filesld6:lengthi20000e4:pathl5:a.binee".toByteArray())
            write("d6:lengthi10000e4:pathl5:b.bineee".toByteArray())
            write("4:name5:essai12:piece lengthi${piece}e6:pieces${pieces.size()}:".toByteArray())
            write(pieces.toByteArray())
            write("e".toByteArray())
        }.toByteArray()
        val hash = MessageDigest.getInstance("SHA-1").digest(info).joinToString("") { "%02x".format(it) }
        return ByteArrayOutputStream().apply {
            write("d4:info".toByteArray())
            write(info)
            write("e".toByteArray())
        }.toByteArray() to hash
    }
}
