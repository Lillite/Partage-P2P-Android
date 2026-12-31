package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * LD-40/LD-42: the Vuze DHT only ever sees running public torrents. A private one (flag or known
 * private tracker), an I2P one, a paused one and one whose DHT the user turned off are never given.
 */
class VuzeTorrentsTest {
    private val root = Files.createTempDirectory("vuze").toFile()
    private val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false))

    @After fun tearDown() {
        engine.close()
        root.deleteTree()
    }

    private fun torrent(name: String, private: Boolean = false, tracker: String? = null): ByteArray {
        val src = File(root, "src-$name").apply { mkdirs() }
        val file = File(src, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(256 * 1024)) }
        val b = TorrentBuilder().path(file).setPrivate(private)
        if (tracker != null) b.addTracker(tracker, 0)
        return b.generate().entry().bencode()
    }

    @Test fun onlyRunningPublicTorrents() = runBlocking {
        engine.start()
        val public = engine.addTorrentBytes(torrent("public"))
        val flagged = engine.addTorrentBytes(torrent("drapeau", private = true))
        val knownPrivate = engine.addTorrentBytes(torrent("site", tracker = "https://tracker.prive.invalid/0123456789abcdef0123456789abcdef/announce"))
        val i2p = engine.addTorrentBytes(torrent("i2p"))
        val paused = engine.addTorrentBytes(torrent("pause"))
        val noDht = engine.addTorrentBytes(torrent("sansdht"))
        assertTrue(engine.setI2pOnly(i2p, true))
        engine.pause(paused)
        assertTrue(engine.setSources(noDht, dht = false, pex = true, lsd = true))
        val given = engine.vuzeTorrents()
        assertEquals("seul le torrent public en cours", listOf(public), given.map { it.id })
        val v1 = engine.preview(torrent("public")).v1Hash!!
        assertEquals(v1, given.single().infohash.joinToString("") { "%02x".format(it) })
        assertTrue("$flagged $knownPrivate jamais donnés", engine.isPrivate(flagged) && engine.isPrivate(knownPrivate))
    }
}
