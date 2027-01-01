package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** Lot 16 of the RS specification (more peers and sources), one test per behaviour, on the engine. */
class SourcesLot16Test {
    private val root = Files.createTempDirectory("rs16").toFile()
    private val engines = ArrayList<TorrentEngine>()

    private fun engine(s: BtSettings = BtSettings()): TorrentEngine =
        TorrentEngine(File(root, "data${engines.size}"), File(root, "dl${engines.size}"), s.copy(listenPort = TestPorts.free(), upnp = false, natpmp = false))
            .also { engines += it }

    @After fun tearDown() {
        engines.forEach { it.close() }
        root.deleteTree()
    }

    private fun torrent(name: String): ByteArray {
        val src = File(root, "src-$name").apply { mkdirs() }
        val file = File(src, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(16 * 1024)) }
        return TorrentBuilder().path(file).generate().entry().bencode()
    }

    private fun waitFor(what: String, seconds: Int, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000L
        while (System.currentTimeMillis() < end) {
            if (ok()) return
            Thread.sleep(200)
        }
        throw AssertionError("délai dépassé : $what")
    }

    /**
     * RS-85: libtorrent announced at most 88 auto-managed torrents to the DHT and 60 to the local
     * network; with the queue off and 100 active torrents, every one now announces itself everywhere.
     * (With the default queue, 13 active torrents, the caps were never reached.)
     */
    @Test fun rs85EveryActiveTorrentAnnouncesItself() = runBlocking {
        val e = engine(BtSettings(lsd = true, queueing = false))
        e.start()
        val ids = (1..100).map { e.addTorrentBytes(torrent("rs85-$it")) }
        // libtorrent's flags start true: only the auto-manager (every 15 s) turns them off past its
        // caps. So the check comes once every torrent is checked and two auto-manager rounds passed.
        waitFor("les 100 torrents vérifiés", 60) {
            val st = e.torrents.value.filter { it.id in ids }
            st.size == 100 && st.none { it.state == fr.lillite.partage.core.TransferState.CHECKING }
        }
        Thread.sleep(35_000)
        val off = ids.filter { e.announcing(it) != Triple(true, true, true) }
        assertEquals("torrents qui ne s'annoncent plus partout : $off", emptyList<String>(), off)
        assertEquals(100, ids.count { e.announcing(it)?.first == true })
    }

    /** RS-87: a peer heard announcing a public torrent we have is given to it; never to a private one, nor for an unknown torrent. */
    @Test fun rs87HeardPeersGoToOurPublicTorrents() = runBlocking {
        val e = engine()
        e.start()
        val pub = e.addTorrentBytes(torrent("rs87-public"))
        val priv = e.addTorrentBytes(privateTorrent("rs87-prive"))
        waitFor("torrents dans la liste", 20) { e.torrents.value.map { it.id }.containsAll(listOf(pub, priv)) }
        assertTrue(e.giveHeardPeer(pub, "93.184.216.34", 6881))
        assertFalse("torrent privé : jamais", e.giveHeardPeer(priv, "93.184.216.34", 6881))
        assertFalse("torrent inconnu", e.giveHeardPeer("0".repeat(40), "93.184.216.34", 6881))
        assertEquals(1L, e.funnel.snapshot().heardPeersGiven)
        assertFalse("DHT coupée : rien", engine(BtSettings(dht = false)).giveHeardPeer(pub, "93.184.216.34", 6881))
    }

    private fun privateTorrent(name: String): ByteArray {
        val src = File(root, "src-$name").apply { mkdirs() }
        val file = File(src, "$name.bin").apply { writeBytes(Random(name.hashCode()).nextBytes(16 * 1024)) }
        return TorrentBuilder().path(file).setPrivate(true).generate().entry().bencode()
    }
}
