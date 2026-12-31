package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * The engine feeds the BitTorrent history (maintainer's rule, 9 Dec. 2026): every torrent added is kept with
 * its origin, its own trackers and a copy of its .torrent, still there after removal and after a
 * restart, and can be added again from it.
 */
class TorrentHistoryEngineTest {
    private val root = Files.createTempDirectory("historique-moteur").toFile()
    private fun engine() = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
        addFallbackTrackers = false, webtorrent = false, addWebTorrentTrackers = false,
    ))
    private var engine = engine()

    @After fun tearDown() {
        engine.close()
        root.deleteTree()
    }

    private fun torrent(name: String, tracker: String): ByteArray {
        val src = File(root, "src-$name").apply { mkdirs() }
        val file = File(src, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(256 * 1024)) }
        return TorrentBuilder().path(file).addTracker(tracker, 0).generate().entry().bencode()
    }

    private fun waitFor(what: String, seconds: Int = 20, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("délai dépassé : $what")
    }

    @Test fun keptWithItsOriginAfterRemovalAndAddedAgain() = runBlocking {
        engine.start()
        val bytes = torrent("trouve-dans-la-dht", "http://127.0.0.1:9/announce")
        val id = engine.addTorrentBytesEx(bytes, AddOptions(origin = TorrentOrigin.DHT, originDetail = DhtIndexSource.NAME)).id
        waitFor("torrent ajouté") { engine.detail(id) != null }
        val e = engine.history[id]
        assertNotNull(e)
        assertEquals("trouve-dans-la-dht.bin", e!!.name)
        assertEquals(256 * 1024L, e.size)
        assertEquals(TorrentOrigin.DHT, e.origin)
        assertEquals(listOf("http://127.0.0.1:9/announce"), e.trackers)
        assertArrayEquals(bytes, engine.history.torrentFile(id))

        engine.remove(id, deleteFiles = false)
        waitFor("torrent retiré") { engine.detail(id) == null }
        assertTrue(engine.history[id]!!.removedAt > 0)

        // after a restart, the line and its .torrent are still there
        engine.close()
        engine = engine()
        engine.start()
        assertEquals(TorrentOrigin.DHT, engine.history[id]!!.origin)
        val again = engine.addFromHistory(id)
        assertFalse(again.duplicate)
        waitFor("torrent rajouté depuis l'historique") { engine.detail(id) != null }
        assertEquals(0, engine.history[id]!!.removedAt)
        // the first origin stays: it is still the torrent found through the DHT
        assertEquals(TorrentOrigin.DHT, engine.history[id]!!.origin)
    }

    @Test fun magnetWithoutMetadataIsKeptAndPrivateOneNeverSharesItsPasskey() = runBlocking {
        engine.start()
        val hash = "1111111111111111111111111111111111111111"
        val passkey = "9f8e7d6c5b4a39281706f5e4d3c2b1a0"
        engine.addMagnet("magnet:?xt=urn:btih:$hash&dn=Jamais%20vu&tr=" + java.net.URLEncoder.encode("https://tracker.prive.invalid/$passkey/announce", "UTF-8"), AddOptions(origin = TorrentOrigin.SEARCH, originDetail = "Knaben"))
        waitFor("magnet noté") { engine.history[hash] != null }
        val e = engine.history[hash]!!
        assertEquals("Jamais vu", e.name)
        assertTrue("tracker à clé personnelle : privé", e.isPrivate)
        assertFalse(TorrentHistory.shareMagnet(e).contains(passkey))
        assertFalse(e.hasTorrentFile)
    }
}
