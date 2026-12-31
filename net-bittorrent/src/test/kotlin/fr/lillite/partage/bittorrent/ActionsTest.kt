package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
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

/** Add screen choices and the actions on one torrent, against real libtorrent sessions. */
class ActionsTest {
    private val seedPort = TestPorts.free()
    private val leechPort = TestPorts.free()
    private fun settings(port: Int) = BtSettings(listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)

    @Test fun previewSkippedFileQueueDuplicateAndExport() = runBlocking {
        val root = Files.createTempDirectory("btact").toFile()
        val seedRoot = File(root, "seed/dl").apply { mkdirs() }
        val folder = File(seedRoot, "album").apply { mkdirs() }
        val a = Random(1).nextBytes(600_000).also { File(folder, "a.bin").writeBytes(it) }
        Random(2).nextBytes(700_000).also { File(folder, "b.bin").writeBytes(it) }
        val torrent = TorrentBuilder().path(folder).addTracker("udp://tracker.example.org:1337/announce").generate().entry().bencode()

        val seeder = TorrentEngine(File(root, "seed/data"), seedRoot, settings(seedPort))
        val leechDl = File(root, "leech/dl")
        val leecher = TorrentEngine(File(root, "leech/data"), leechDl, settings(leechPort))
        try {
            seeder.start(); leecher.start()
            val preview = leecher.preview(torrent)
            assertEquals("album", preview.name)
            assertEquals(listOf("album/a.bin", "album/b.bin"), preview.files.filter { !it.padding }.map { it.path.replace('\\', '/') })
            assertEquals("hybride (v1 + v2)", preview.version)

            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }

            // Leecher keeps a.bin only, starts paused, then is pointed at the seeder.
            val prios = preview.files.map { if (it.path.endsWith("b.bin")) FilePriority.SKIP else FilePriority.NORMAL }
            val r = leecher.addTorrentBytesEx(torrent, AddOptions(filePriorities = prios, startPaused = true, category = "Musique", tags = setOf("test")))
            assertFalse(r.duplicate)
            waitFor(30) { leecher.transfers.value.any { it.id == id && it.state == TransferState.PAUSED } }
            assertEquals(FilePriority.SKIP, leecher.filePriorities(id)[prios.indexOf(FilePriority.SKIP)])

            leecher.forceStart(id)
            leecher.connectPeer(id, "127.0.0.1", TestPorts.listening(seeder))
            waitFor(120) { File(leechDl, "album/a.bin").let { it.isFile && it.length() == a.size.toLong() && it.readBytes().contentEquals(a) } }
            waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            assertFalse("b.bin must not be downloaded", File(leechDl, "album/b.bin").let { it.isFile && it.length() == 700_000L && it.readBytes().any { b -> b != 0.toByte() } })
            assertArrayEquals(a, File(leechDl, "album/a.bin").readBytes())

            val t = leecher.torrents.value.single { it.id == id }
            assertEquals("Musique", t.category)
            assertEquals(setOf("test"), t.tags)
            assertTrue(t.trackerHosts.contains("tracker.example.org"))
            assertTrue(t.addedAt > 0)

            val d = leecher.detail(id)!!
            assertEquals(2, d.files.size)
            assertEquals(FilePriority.SKIP, d.files.single { it.path.endsWith("b.bin") }.priority)
            assertEquals(1f, d.files.single { it.path.endsWith("a.bin") }.progress, 0f)
            assertTrue(d.trackers.any { it.url == "udp://tracker.example.org:1337/announce" })
            assertTrue(d.pieceMap.isNotEmpty() && d.pieces > 0 && d.v1Hash != null && d.v2Hash != null)
            assertTrue(leecher.addTracker(id, "udp://autre.example.org:6969/announce"))
            assertFalse(leecher.addTracker(id, "javascript:alert(1)"))
            leecher.removeTracker(id, "udp://tracker.example.org:1337/announce")
            val urls = leecher.detail(id)!!.trackers.map { it.url }
            assertTrue("udp://autre.example.org:6969/announce" in urls && "udp://tracker.example.org:1337/announce" !in urls)

            // Adding again merges trackers instead of duplicating.
            val again = leecher.addTorrentBytesEx(torrent)
            assertTrue(again.duplicate)
            assertEquals(1, leecher.transfers.value.count { it.id == id })

            assertTrue(leecher.queuePosition(id) >= -1)
            leecher.reannounce(id)
            leecher.recheck(id)

            leecher.stop() // writes resume data
            leecher.start()
            waitFor(30) { leecher.transfers.value.any { it.id == id } }
            val exported = leecher.exportTorrent(id)
            assertNotNull(leecher.lastExportError ?: "fichier de reprise absent", exported)
            assertEquals(id, leecher.preview(exported!!).id)

            // Safe start after a crash: the running torrent comes back paused and out of the queue.
            leecher.stop()
            leecher.startPaused = true
            leecher.start()
            waitFor(30) { leecher.transfers.value.any { it.id == id && it.state in setOf(TransferState.PAUSED, TransferState.FINISHED) } }
            assertEquals(1, leecher.safeModePaused)
            assertFalse(leecher.torrents.value.single { it.id == id }.autoManaged)
            assertFalse("used once", leecher.startPaused)
        } finally {
            seeder.close(); leecher.close()
            root.deleteTree()
        }
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(250)
        }
        throw AssertionError("Délai dépassé")
    }
}
