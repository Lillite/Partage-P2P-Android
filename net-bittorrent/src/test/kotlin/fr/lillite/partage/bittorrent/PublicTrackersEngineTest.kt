package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.trackers.TrackerCatalog
import fr.lillite.partage.core.trackers.TrackerEntry
import fr.lillite.partage.core.trackers.TrackerFamily
import fr.lillite.partage.core.trackers.TrackerState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Public trackers in the engine (cahier des charges « trackers publics »): the catalogue goes on
 * public torrents at once and into created torrents; a tracker that knows nobody for a torrent
 * rests for that torrent only (and comes back when it lacks peers), one that knows it never does,
 * and a torrent we seed alone keeps every tracker. Two local UDP trackers (BEP 15) play the
 * catalogue: no real tracker is contacted.
 */
class PublicTrackersEngineTest {
    private val root = Files.createTempDirectory("trackers-publics").toFile()
    /** Knows nobody: one leecher (us), no seed, no peer. */
    private val empty = FakeUdpTracker(seeders = 0, leechers = 1)
    /** Knows the torrent: a seed and two leechers besides us, but gives no peer address. */
    private val knowing = FakeUdpTracker(seeders = 1, leechers = 3)
    private val emptyUrl = "udp://127.0.0.1:${empty.port}/announce"
    private val knowingUrl = "udp://127.0.0.1:${knowing.port}/announce"
    private lateinit var engine: TorrentEngine

    private fun start(settings: BtSettings = base()) {
        val data = File(root, "data").apply { mkdirs() }
        // a fresh cached catalogue: used as it is, nothing downloaded
        val now = System.currentTimeMillis() / 1000
        File(data, "trackers-catalogue.json").writeText(TrackerCatalog(generatedAt = now, origin = "test", entries = listOf(
            TrackerEntry(emptyUrl, TrackerFamily.UDP, sources = listOf("test"), state = TrackerState.ALIVE),
            TrackerEntry(knowingUrl, TrackerFamily.UDP, sources = listOf("test"), state = TrackerState.ALIVE),
        )).toJson())
        engine = TorrentEngine(data, File(root, "dl"), settings)
        engine.start()
    }

    private fun base() = BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
        addFallbackTrackers = true, addWebTorrentTrackers = false, fallbackTrackersUrl = "",
        boostBelowPeers = 0, publicTrackersRest = true, harvestTrackers = false,
    )

    @After fun tearDown() {
        if (::engine.isInitialized) engine.close()
        empty.close(); knowing.close()
        root.deleteTree()
    }

    private fun content(name: String, size: Int = 256 * 1024): File {
        val dir = File(root, "src").apply { mkdirs() }
        return File(dir, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(size)) }
    }

    private fun torrent(file: File, tracker: String? = null): ByteArray {
        val b = TorrentBuilder().path(file)
        if (tracker != null) b.addTracker(tracker, 0)
        return b.generate().entry().bencode()
    }

    private fun trackersOf(id: String): List<String> = engine.detail(id)?.trackers?.map { it.url }.orEmpty()

    private fun waitFor(what: String, seconds: Int = 30, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("délai dépassé : $what")
    }

    /** Announces again until each tracker has had [n] announces from this torrent. */
    private fun announce(id: String, n: Int) {
        while (empty.announces.get() < n || knowing.announces.get() < n) {
            val e = empty.announces.get()
            val k = knowing.announces.get()
            engine.reannounce(id)
            waitFor("annonce reçue") { empty.announces.get() > e || knowing.announces.get() > k || !trackersOf(id).contains(emptyUrl) }
            if (!trackersOf(id).contains(emptyUrl) && knowing.announces.get() >= n) return
            Thread.sleep(500)
        }
    }

    @Test fun catalogueOnAPublicTorrentAtOnce() = runBlocking {
        start()
        val id = engine.addTorrentBytes(torrent(content("ajout")))
        waitFor("trackers du catalogue ajoutés") { trackersOf(id).containsAll(listOf(emptyUrl, knowingUrl)) }
        assertEquals(setOf(emptyUrl, knowingUrl), engine.publicTrackers.addedTo(id))
        waitFor("annonces reçues") { empty.announces.get() >= 1 && knowing.announces.get() >= 1 }
    }

    @Test fun aTrackerThatKnowsNobodyRestsForThisTorrentOnlyAndComesBack() = runBlocking {
        start()
        // downloading (no data here), so not a seed alone
        val id = engine.addTorrentBytes(torrent(content("repos")), AddOptions(savePath = File(root, "vide").apply { mkdirs() }.absolutePath))
        waitFor("trackers ajoutés") { trackersOf(id).containsAll(listOf(emptyUrl, knowingUrl)) }
        announce(id, 3)
        waitFor("tracker vide mis au repos") { !trackersOf(id).contains(emptyUrl) }
        assertTrue("le tracker qui connaît le torrent reste", trackersOf(id).contains(knowingUrl))
        assertTrue(engine.publicTrackers.rest.isResting(id, emptyUrl))
        assertFalse(engine.publicTrackers.rest.isResting(id, knowingUrl))
        // still recorded as ours, so that it comes back
        assertTrue(emptyUrl in engine.publicTrackers.addedTo(id))
        // the torrent now lacks peers: every resting tracker comes back with the next boost (every 30 s)
        engine.apply(engine.settings.copy(boostBelowPeers = 50, boostIntervalMinutes = 1))
        waitFor("tracker rappelé", seconds = 45) { trackersOf(id).contains(emptyUrl) }
        assertFalse(engine.publicTrackers.rest.isResting(id, emptyUrl))
    }

    @Test fun aTorrentSeededAloneKeepsEveryTracker() = runBlocking {
        start()
        // from a seed's point of view: the tracker counts us as its only seed, nobody else
        empty.seeders = 1; empty.leechers = 0
        val file = content("seul")
        val id = engine.addTorrentBytes(torrent(file), AddOptions(savePath = file.parentFile!!.absolutePath, skipHashCheck = true))
        waitFor("en partage") { engine.torrents.value.firstOrNull { it.id == id }?.progress == 1f }
        waitFor("trackers ajoutés") { trackersOf(id).containsAll(listOf(emptyUrl, knowingUrl)) }
        announce(id, 4)
        Thread.sleep(1_000)
        assertTrue(trackersOf(id).containsAll(listOf(emptyUrl, knowingUrl)))
        assertFalse(engine.publicTrackers.rest.isResting(id, emptyUrl))
    }

    @Test fun restOffKeepsEveryTracker() = runBlocking {
        start(base().copy(publicTrackersRest = false))
        val id = engine.addTorrentBytes(torrent(content("sans-repos")), AddOptions(savePath = File(root, "vide2").apply { mkdirs() }.absolutePath))
        waitFor("trackers ajoutés") { trackersOf(id).containsAll(listOf(emptyUrl, knowingUrl)) }
        announce(id, 4)
        Thread.sleep(1_000)
        assertTrue(trackersOf(id).contains(emptyUrl))
    }

    @Test fun createdPublicTorrentCarriesThemOnePerTierPrivateOneNever() = runBlocking {
        start()
        val own = "udp://127.0.0.1:9/announce"
        val tiers = tiersOf(engine.createTorrent(CreateRequest(content("cree").parentFile!!, trackers = listOf(listOf(own))), seed = false))
        assertEquals(0, tiers[own])
        assertTrue(tiers.keys.containsAll(listOf(emptyUrl, knowingUrl)))
        assertEquals("un tracker par niveau", 3, tiers.values.toSet().size)
        val priv = tiersOf(engine.createTorrent(CreateRequest(content("cree-prive").parentFile!!, trackers = listOf(listOf(own)), isPrivate = true), seed = false))
        assertEquals(setOf(own), priv.keys)
        val none = tiersOf(engine.createTorrent(CreateRequest(content("cree-sans").parentFile!!, addPublicTrackers = false), seed = false))
        assertTrue(none.isEmpty())
    }

    private fun trs(magnet: String) = magnet.substringAfter('?').split('&').filter { it.startsWith("tr=") }
        .map { java.net.URLDecoder.decode(it.substring(3), "UTF-8") }

    /** Trackers of a .torrent with their tier. */
    private fun tiersOf(bytes: ByteArray): Map<String, Int> {
        val ec = org.libtorrent4j.swig.error_code()
        val atp = org.libtorrent4j.swig.add_torrent_params.load_torrent_buffer(org.libtorrent4j.Vectors.bytes2byte_vector(bytes), ec)
        assertEquals(0, ec.value())
        val t = atp.trackers
        val tiers = atp.tracker_tiers
        return (0 until t.size).associate { t.get(it) to if (it < tiers.size) tiers.get(it) else 0 }
    }

    @Test fun shortMagnetKeepsOwnTrackersAndTheBestOfOurs() = runBlocking {
        start()
        val own = "udp://127.0.0.1:9/announce"
        val id = engine.addTorrentBytes(torrent(content("magnet"), own))
        waitFor("trackers ajoutés") { trackersOf(id).containsAll(listOf(emptyUrl, knowingUrl)) }
        val short = engine.magnetShortOf(id)!!
        val full = engine.magnetOf(id)!!
        for (u in listOf(own, emptyUrl, knowingUrl)) {
            assertTrue(u, u in trs(full))
            assertTrue(u, u in trs(short))
        }
        assertTrue(short.startsWith("magnet:?xt=urn:btih:"))
    }

    /**
     * Tracker exchange (BEP 28, patch 0007): a seed tells a peer the trackers of a public torrent;
     * the peer harvests them (to test) instead of announcing to them at once. Never for a private one.
     */
    @Test fun trackerExchangeBetweenTwoPeers() = runBlocking {
        // a slow seed, so that the two peers stay connected (two seeds part at once)
        start(base().copy(uploadLimit = 8 * 1024, limitLanPeers = true))
        val file = content("tex", 2 * 1024 * 1024)
        val bytes = torrent(file, "udp://127.0.0.1:9/announce")
        val id = engine.addTorrentBytes(bytes, AddOptions(savePath = file.parentFile!!.absolutePath, skipHashCheck = true))
        waitFor("en partage") { engine.torrents.value.firstOrNull { it.id == id }?.progress == 1f }
        // a tracker the seed added itself, not in the .torrent nor in the catalogue, and that answers
        val extra = FakeUdpTracker(seeders = 1, leechers = 0)
        val own = "udp://127.0.0.1:${extra.port}/announce"
        assertTrue(engine.addTracker(id, own))
        engine.reannounce(id)
        waitFor("tracker du pair en service") { engine.detail(id)?.trackers?.any { it.url == own && it.working } == true }
        val peerRoot = File(root, "pair").apply { mkdirs() }
        val peer = TorrentEngine(File(peerRoot, "data"), File(peerRoot, "dl"), base().copy(harvestTrackers = true))
        try {
            peer.start()
            peer.addTorrentBytes(bytes)
            waitFor("ajouté") { peer.detail(id) != null }
            peer.connectPeer(id, "127.0.0.1", TestPorts.listening(engine))
            waitFor("tracker reçu par échange et mis en récolte", seconds = 150) { peer.publicTrackers.harvestedEntries().any { it.url == own } }
            // not added to the torrent as it came
            assertFalse(peer.detail(id)!!.trackers.any { it.url == own })
        } finally {
            peer.close()
            extra.close()
        }
    }

    /**
     * A magnet does not say whether its torrent is private: its trackers are harvested and the
     * public trackers added only once its file list shows it is public.
     */
    @Test fun aMagnetWaitsForItsFileListBeforeHarvestAndPublicTrackers() = runBlocking {
        start()
        val file = content("magnet-attente")
        val own = "udp://127.0.0.1:${TestPorts.free()}/announce"
        val id = engine.addTorrentBytes(torrent(file, own), AddOptions(savePath = file.parentFile!!.absolutePath, skipHashCheck = true))
        waitFor("en partage") { engine.torrents.value.firstOrNull { it.id == id }?.progress == 1f }
        val v1 = engine.detail(id)!!.v1Hash!!
        val peerRoot = File(root, "pair-magnet").apply { mkdirs() }
        File(peerRoot, "data").mkdirs()
        File(peerRoot, "data/trackers-catalogue.json").writeText(File(root, "data/trackers-catalogue.json").readText())
        val peer = TorrentEngine(File(peerRoot, "data"), File(peerRoot, "dl"), base().copy(harvestTrackers = true, boostBelowPeers = 0))
        try {
            peer.start()
            val r = peer.addMagnet("magnet:?xt=urn:btih:$v1&tr=" + java.net.URLEncoder.encode(own, "UTF-8"))
            waitFor("magnet ajouté") { peer.detail(r.id) != null }
            Thread.sleep(3_000)
            assertFalse("récolté avant la liste des fichiers", peer.publicTrackers.harvestedEntries().any { it.url == own })
            assertFalse("trackers publics avant la liste des fichiers", peer.detail(r.id)!!.trackers.any { it.url == emptyUrl })
            peer.connectPeer(r.id, "127.0.0.1", TestPorts.listening(engine))
            waitFor("liste des fichiers puis trackers publics") {
                peer.torrents.value.any { it.totalSize > 0 } && peer.publicTrackers.harvestedEntries().any { it.url == own } &&
                    peer.torrents.value.any { t -> peer.detail(t.id)?.trackers?.any { it.url == emptyUrl } == true }
            }
        } finally {
            peer.close()
        }
        Unit
    }

    @Test fun noTrackerExchangeForAPrivateTorrent() = runBlocking {
        start()
        val own = "udp://127.0.0.1:9/announce"
        val file = content("tex-prive")
        val b = TorrentBuilder().path(file).setPrivate(true)
        b.addTracker(own, 0)
        val bytes = b.generate().entry().bencode()
        val id = engine.addTorrentBytes(bytes, AddOptions(savePath = file.parentFile!!.absolutePath, skipHashCheck = true))
        waitFor("en partage") { engine.torrents.value.firstOrNull { it.id == id }?.progress == 1f }
        val peerRoot = File(root, "pair-prive").apply { mkdirs() }
        val peer = TorrentEngine(File(peerRoot, "data"), File(peerRoot, "dl"), base().copy(harvestTrackers = true))
        try {
            peer.start()
            peer.addTorrentBytes(bytes)
            waitFor("ajouté") { peer.detail(id) != null }
            peer.connectPeer(id, "127.0.0.1", TestPorts.listening(engine))
            waitFor("téléchargé") { peer.torrents.value.firstOrNull { it.id == id }?.progress == 1f }
            Thread.sleep(30_000)
            assertFalse(peer.publicTrackers.harvestedEntries().any { it.url == own })
        } finally {
            peer.close()
        }
    }

    /** A minimal UDP tracker (BEP 15) that gives fixed counts and no peer. */
    private class FakeUdpTracker(@Volatile var seeders: Int, @Volatile var leechers: Int) : AutoCloseable {
        private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port: Int = socket.localPort
        val announces = AtomicInteger()
        private val thread = Thread {
            val buf = ByteArray(2048)
            while (!socket.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { socket.receive(p) }.onFailure { return@Thread }
                val inb = ByteBuffer.wrap(p.data, 0, p.length)
                if (p.length < 16) continue
                val connection = inb.getLong(0)
                val action = inb.getInt(8)
                val tid = inb.getInt(12)
                val out = when {
                    action == 0 && connection == 0x41727101980L -> ByteBuffer.allocate(16).putInt(0).putInt(tid).putLong(Random.nextLong())
                    action == 1 && p.length >= 98 -> {
                        announces.incrementAndGet()
                        ByteBuffer.allocate(20).putInt(1).putInt(tid).putInt(1800).putInt(leechers).putInt(seeders)
                    }
                    else -> null
                } ?: continue
                runCatching { socket.send(DatagramPacket(out.array(), out.position(), p.socketAddress)) }
            }
        }.apply { isDaemon = true; start() }

        override fun close() { socket.close(); thread.join(2_000) }
    }
}
