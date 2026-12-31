package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.trackers.TrackerCatalog
import fr.lillite.partage.core.trackers.TrackerEntry
import fr.lillite.partage.core.trackers.TrackerFamily
import fr.lillite.partage.core.trackers.TrackerState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * RS-28 in the engine: the WebTorrent trackers of the catalogue go on every public torrent,
 * whatever way it came in (a .torrent, a magnet once its file list is in, a torrent restored at
 * start, a torrent added before the setting was on), and never on a private torrent, a torrent
 * kept on I2P or in anonymous mode; those the app added leave when they are no longer allowed.
 * A catalogue with one wss:// tracker on this machine: nothing real is contacted.
 */
class WebTorrentTrackersEngineTest {
    private val root = Files.createTempDirectory("rs28").toFile()
    private val wss = "wss://127.0.0.1:${TestPorts.free()}/announce"
    private lateinit var engine: TorrentEngine

    private fun writeCatalogue(data: File) {
        data.mkdirs()
        File(data, "trackers-catalogue.json").writeText(TrackerCatalog(generatedAt = System.currentTimeMillis() / 1000, origin = "test", entries = listOf(
            TrackerEntry(wss, TrackerFamily.WSS, sources = listOf("test"), state = TrackerState.ALIVE),
        )).toJson())
    }

    private fun start(settings: BtSettings = base(), dir: String = "data"): TorrentEngine {
        val data = File(root, dir)
        writeCatalogue(data)
        return TorrentEngine(data, File(root, "dl"), settings).also { it.start() }
    }

    private fun base() = BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
        addFallbackTrackers = false, webtorrent = true, addWebTorrentTrackers = true, fallbackTrackersUrl = "",
        boostBelowPeers = 0, publicTrackersRest = false, harvestTrackers = false,
    )

    @After fun tearDown() {
        if (::engine.isInitialized) engine.close()
        root.deleteTree()
    }

    private fun content(name: String, size: Int = 256 * 1024): File {
        val dir = File(root, "src").apply { mkdirs() }
        return File(dir, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(size)) }
    }

    private fun torrent(file: File, private: Boolean = false, trackers: List<String> = emptyList()): ByteArray =
        TorrentBuilder().path(file).setPrivate(private).also { b -> trackers.forEach { b.addTracker(it, 0) } }.generate().entry().bencode()

    private fun has(e: TorrentEngine, id: String, url: String) = e.detail(id)?.trackers?.any { it.url == url } == true

    private fun hasWss(e: TorrentEngine, id: String) = e.detail(id)?.trackers?.any { it.url == wss } == true

    private fun waitFor(what: String, seconds: Int = 30, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (ok()) return
            Thread.sleep(200)
        }
        throw AssertionError("délai dépassé : $what")
    }

    private fun emptyDir(name: String) = File(root, name).apply { mkdirs() }.absolutePath

    @Test fun aPublicTorrentFileGetsThem() = runBlocking {
        engine = start()
        val id = engine.addTorrentBytes(torrent(content("public")), AddOptions(savePath = emptyDir("v1")))
        waitFor("tracker WebTorrent ajouté") { hasWss(engine, id) }
    }

    @Test fun aPrivateTorrentNever() = runBlocking {
        engine = start()
        val id = engine.addTorrentBytes(torrent(content("prive"), private = true), AddOptions(savePath = emptyDir("v2")))
        waitFor("ajouté") { engine.detail(id) != null }
        Thread.sleep(3_000)
        assertFalse(hasWss(engine, id))
    }

    @Test fun anonymousModeNeverThenBackWhenItIsOff() = runBlocking {
        engine = start(base().copy(anonymousMode = true))
        val id = engine.addTorrentBytes(torrent(content("anonyme")), AddOptions(savePath = emptyDir("v3")))
        waitFor("ajouté") { engine.detail(id) != null }
        Thread.sleep(3_000)
        assertFalse("mode anonyme", hasWss(engine, id))
        // a torrent added before the setting allowed them gets them at once, not 6 hours later
        engine.apply(engine.settings.copy(anonymousMode = false))
        waitFor("ajouté après le réglage") { hasWss(engine, id) }
        engine.apply(engine.settings.copy(anonymousMode = true))
        waitFor("retiré en mode anonyme") { !hasWss(engine, id) }
    }

    @Test fun anI2pTorrentLosesThemAndGetsThemBack() = runBlocking {
        engine = start()
        val id = engine.addTorrentBytes(torrent(content("i2p")), AddOptions(savePath = emptyDir("v4")))
        waitFor("ajouté") { hasWss(engine, id) }
        assertTrue(engine.setI2pOnly(id, true))
        waitFor("retiré du torrent I2P") { !hasWss(engine, id) }
        assertTrue(engine.setI2pOnly(id, false))
        waitFor("remis") { hasWss(engine, id) }
    }

    @Test fun aTorrentRestoredAtStartGetsThem() = runBlocking {
        val first = start(base().copy(addWebTorrentTrackers = false))
        val id = first.addTorrentBytes(torrent(content("reprise")), AddOptions(savePath = emptyDir("v5")))
        waitFor("ajouté") { first.detail(id) != null }
        Thread.sleep(2_000)
        assertFalse(hasWss(first, id))
        first.close()
        engine = start()
        waitFor("repris puis complété", seconds = 90) { hasWss(engine, id) }
    }

    @Test fun aMagnetGetsThemOnceItsFileListIsIn() = runBlocking {
        val seedRoot = File(root, "graine")
        val file = content("magnet")
        val seeder = TorrentEngine(File(seedRoot, "data"), File(seedRoot, "dl"), base().copy(addWebTorrentTrackers = false))
        try {
            seeder.start()
            val sid = seeder.addTorrentBytes(torrent(file), AddOptions(savePath = file.parentFile!!.absolutePath, skipHashCheck = true))
            waitFor("en partage") { seeder.torrents.value.firstOrNull { it.id == sid }?.progress == 1f }
            val v1 = seeder.detail(sid)!!.v1Hash!!
            engine = start()
            val r = engine.addMagnet("magnet:?xt=urn:btih:$v1")
            waitFor("magnet ajouté") { engine.detail(r.id) != null }
            engine.connectPeer(r.id, "127.0.0.1", TestPorts.listening(seeder))
            waitFor("liste des fichiers puis tracker WebTorrent", seconds = 90) {
                engine.torrents.value.any { t -> t.totalSize > 0 && hasWss(engine, t.id) }
            }
        } finally {
            seeder.close()
        }
        Unit
    }

    /**
     * Only the WebTorrent trackers the app added from the catalogue leave: the torrent's own wss://
     * tracker and the user's own (LD-4) stay, in anonymous mode as on a torrent marked I2P.
     */
    @Test fun theTorrentsOwnAndTheUsersOwnStay() = runBlocking {
        val own = "wss://127.0.0.1:${TestPorts.free()}/announce"
        val user = "wss://127.0.0.1:${TestPorts.free()}/user"
        engine = start(base().copy(automation = BtAutomationSettings(userTrackers = listOf(user))))
        val id = engine.addTorrentBytes(torrent(content("siens"), trackers = listOf(own)), AddOptions(savePath = emptyDir("v6")))
        waitFor("catalogue et liste personnelle ajoutés") { hasWss(engine, id) && has(engine, id, user) }
        assertTrue("le tracker du torrent", has(engine, id, own))
        engine.apply(engine.settings.copy(anonymousMode = true))
        waitFor("tracker du catalogue retiré en mode anonyme") { !hasWss(engine, id) }
        assertTrue("le tracker du torrent reste (mode anonyme)", has(engine, id, own))
        assertTrue("celui de l'utilisateur reste (mode anonyme)", has(engine, id, user))
        engine.apply(engine.settings.copy(anonymousMode = false))
        waitFor("remis hors mode anonyme") { hasWss(engine, id) }
        assertTrue(engine.setI2pOnly(id, true))
        waitFor("tracker du catalogue retiré du torrent I2P") { !hasWss(engine, id) }
        assertTrue("le tracker du torrent reste (torrent I2P)", has(engine, id, own))
        assertTrue("celui de l'utilisateur reste (torrent I2P)", has(engine, id, user))
    }

    /**
     * A torrent without the private flag but with a private site's tracker: never a WebTorrent
     * tracker, even after a settings change runs a new pass. The site is unknown to the list and
     * recognised by the passkey in its address (as in PrivateTorrentTest); nothing is contacted.
     */
    @Test fun aTorrentPrivateByItsTrackerNever() = runBlocking {
        val privateTracker = "https://tracker.prive.invalid/0123456789abcdef0123456789abcdef/announce"
        engine = start()
        val pub = engine.addTorrentBytes(torrent(content("temoin")), AddOptions(savePath = emptyDir("v7")))
        val id = engine.addTorrentBytes(torrent(content("prive-tracker"), trackers = listOf(privateTracker)), AddOptions(savePath = emptyDir("v8")))
        waitFor("le torrent public témoin les reçoit") { hasWss(engine, pub) }
        assertTrue("privé par son tracker", engine.isPrivate(id))
        assertFalse(hasWss(engine, id))
        engine.apply(engine.settings.copy(anonymousMode = true))
        waitFor("retiré du témoin") { !hasWss(engine, pub) }
        engine.apply(engine.settings.copy(anonymousMode = false))
        waitFor("remis au témoin") { hasWss(engine, pub) }
        Thread.sleep(3_000)
        assertFalse("jamais sur le torrent privé par son tracker", hasWss(engine, id))
        assertTrue("son tracker reste", has(engine, id, privateTracker))
    }
}
