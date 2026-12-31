package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.DataInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import kotlin.random.Random

/**
 * Private torrents (maintainer's rule, 9 Dec. 2026): a torrent with the private flag, or from a known
 * private tracker even without it, talks to its own tracker only. Each feature of ours that
 * finds peers elsewhere is checked here, with a public torrent as the control.
 */
class PrivateTorrentTest {
    private val root = Files.createTempDirectory("prive").toFile()
    private val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
        addFallbackTrackers = true, boostBelowPeers = 50, boostIntervalMinutes = 1,
        webtorrent = true, addWebTorrentTrackers = true, i2pMixed = true,
    ))

    @After fun tearDown() {
        engine.close()
        root.deleteTree()
    }

    private fun torrent(name: String, private: Boolean, tracker: String?): ByteArray {
        val src = File(root, "src-$name").apply { mkdirs() }
        val file = File(src, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(512 * 1024)) }
        val b = TorrentBuilder().path(file).setPrivate(private)
        if (tracker != null) b.addTracker(tracker, 0)
        return b.generate().entry().bencode()
    }

    // A private site unknown to the list, recognised by the passkey in its address (the list of
    // known domains is checked in core's PrivateTrackersTest; no real tracker is contacted here).
    private val privateTracker = "https://tracker.prive.invalid/0123456789abcdef0123456789abcdef/announce"
    private val publicTracker = "http://127.0.0.1:9/announce"

    private fun trackersOf(id: String): List<String> = engine.detail(id)?.trackers?.map { it.url }.orEmpty()

    /** Waits for the status loop (it adds the fallback trackers to a starving torrent). */
    private fun waitFor(what: String, seconds: Int = 20, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("délai dépassé : $what")
    }

    /** Every tracker of the torrent that its file or magnet did not bring: added by the app. */
    private fun appAdded(id: String): List<String> = trackersOf(id).filter { it != publicTracker && it != privateTracker }

    @Test fun publicTorrentGetsOurExtras() = runBlocking {
        engine.start()
        val bytes = torrent("public", private = false, tracker = publicTracker)
        val id = engine.addTorrentBytes(bytes)
        // control: the public trackers (UDP, HTTP(S), WebTorrent) at once, recorded as the app's
        waitFor("trackers ajoutés au torrent public", seconds = 60) {
            appAdded(id).any { it.startsWith("udp://") } && appAdded(id).any { it.startsWith("wss://") } && appAdded(id).any { it.startsWith("http") }
        }
        assertTrue("chaque ajout est enregistré comme le nôtre", engine.publicTrackers.addedTo(id).containsAll(appAdded(id)))
        assertTrue("le catalogue entier, pas une poignée", appAdded(id).size >= 100)
        assertFalse(engine.isPrivate(id))
        assertFalse(engine.hasPrivateFlags(id))
        assertTrue(engine.i2pDhtHost.torrents().any { it.first == id })
        assertTrue(hasHolepunch(id, engine.preview(bytes).v1Hash!!))
    }

    private fun checkPrivate(name: String, flag: Boolean, tracker: String?) = runBlocking {
        engine.start()
        val bytes = torrent(name, private = flag, tracker = tracker)
        val preview = engine.preview(bytes)
        assertTrue("l'écran d'ajout le montre privé", preview.isPrivate)
        val id = engine.addTorrentBytes(bytes)
        waitFor("torrent ajouté") { engine.detail(id) != null }
        assertTrue(engine.isPrivate(id))
        // DHT, local discovery and PEX off (libtorrent does it alone only for the flag)
        assertTrue(engine.hasPrivateFlags(id))
        // let the status loop run long enough to boost it if it were public (every 30 s)
        Thread.sleep(35_000)
        assertEquals("aucun tracker ajouté (secours, WebTorrent)", emptyList<String>(), appAdded(id))
        // the I2P DHT never sees it, nor gives it peers
        assertFalse(engine.i2pDhtHost.torrents().any { it.first == id })
        assertTrue("la liste le montre privé", engine.torrents.value.first { it.id == id }.isPrivate)
        // no hole punching (patch 0005): the extension is not offered for it
        assertFalse(hasHolepunch(id, preview.v1Hash!!))
        // the same torrent added again brings no tracker to it
        engine.addMagnet("magnet:?xt=urn:btih:${preview.v1Hash}&tr=${java.net.URLEncoder.encode("udp://tracker.opentrackr.org:1337/announce", "UTF-8")}")
        assertFalse(trackersOf(id).contains("udp://tracker.opentrackr.org:1337/announce"))
    }

    @Test fun flaggedPrivateTorrent() = checkPrivate("drapeau", flag = true, tracker = publicTracker)

    @Test fun knownPrivateTrackerWithoutTheFlag() = checkPrivate("tracker", flag = false, tracker = privateTracker)

    @Test fun magnetOfAPrivateTrackerIsPrivateFromTheStart() = runBlocking {
        engine.start()
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val r = engine.addMagnet("magnet:?xt=urn:btih:$hash&tr=" + java.net.URLEncoder.encode(privateTracker, "UTF-8"))
        waitFor("magnet ajouté") { engine.detail(r.id) != null }
        assertTrue(engine.isPrivate(r.id))
        assertTrue(engine.hasPrivateFlags(r.id))
        Thread.sleep(35_000)
        assertEquals(emptyList<String>(), appAdded(r.id))
        assertFalse(engine.i2pDhtHost.torrents().any { it.first == r.id })
    }

    /**
     * Connects as a peer and reads the extension handshake (BEP 10) the engine sends for this
     * torrent: true when it offers ut_holepunch.
     */
    private fun hasHolepunch(id: String, v1: String): Boolean {
        waitFor("torrent prêt") { engine.detail(id) != null }
        Thread.sleep(1_000)
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", engine.listenPort), 5_000)
            s.soTimeout = 10_000
            val out = s.getOutputStream()
            val hs = ByteArray(68)
            hs[0] = 19
            "BitTorrent protocol".toByteArray().copyInto(hs, 1)
            hs[1 + 19 + 5] = 0x10 // extension protocol
            v1.chunked(2).map { it.toInt(16).toByte() }.toByteArray().copyInto(hs, 28)
            "-TS0001-".toByteArray().copyInto(hs, 48)
            Random.nextBytes(12).copyInto(hs, 56)
            out.write(hs); out.flush()
            val input = DataInputStream(s.getInputStream())
            val back = ByteArray(68); input.readFully(back)
            repeat(10) {
                val len = input.readInt()
                if (len == 0) return@repeat
                val msg = ByteArray(len); input.readFully(msg)
                if (msg[0] == 20.toByte() && msg[1] == 0.toByte()) {
                    return String(msg, 2, len - 2, Charsets.ISO_8859_1).contains("12:ut_holepunch")
                }
            }
        }
        throw AssertionError("pas de poignée de main d'extension")
    }
}
