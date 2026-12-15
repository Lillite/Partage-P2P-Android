package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** The add screen's metadata fetch: file list from a peer, nothing left behind, cancellable before a real add. */
class MetadataTest {
    private val seedPort = TestPorts.free()
    private val leechPort = TestPorts.free()
    private fun opts(p: Int) = BtSettings(listenPort = p, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)

    @Test fun fetchThenCancelThenAdd() = runBlocking {
        val root = Files.createTempDirectory("btmeta").toFile()
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        val folder = File(seedDl, "pack").apply { mkdirs() }
        Random(7).nextBytes(400_000).also { File(folder, "a.bin").writeBytes(it) }
        Random(8).nextBytes(200_000).also { File(folder, "b.bin").writeBytes(it) }
        val torrent = TorrentBuilder().path(folder).generate().entry().bencode()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDl, opts(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), opts(leechPort))
        try {
            seeder.start(); leecher.start()
            val p = seeder.preview(torrent)
            val id = seeder.addTorrentBytes(torrent)
            val v1 = p.v1Hash!!
            val magnet = "magnet:?xt=urn:btih:$v1&dn=pack&x.pe=127.0.0.1:${TestPorts.listening(seeder)}"

            val got = leecher.fetchMetadata(magnet, 60)
            assertNotNull(got)
            assertEquals(listOf("pack/a.bin", "pack/b.bin"), got!!.files.filter { !it.padding }.map { it.path.replace('\\', '/') })
            delay(1500)
            assertTrue("temporary torrent must not stay", leecher.torrents.value.isEmpty())

            // Cancel a fetch that cannot finish (no peer for this hash), then add the real one: not a duplicate.
            val other = "magnet:?xt=urn:btih:" + "ab".repeat(20) + "&dn=x"
            val job = async { leecher.fetchMetadata(other, 60) }
            delay(1000)
            job.cancel(); job.join()
            val r = leecher.addMagnet(other)
            assertFalse(r.duplicate)

            // The first one, for real this time.
            val r2 = leecher.addMagnet(magnet)
            assertFalse(r2.duplicate)
            val end = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < end && leecher.transfers.value.none { it.id == id && it.state == TransferState.SEEDING }) Thread.sleep(250)
            assertTrue(leecher.transfers.value.any { it.id == id && it.state == TransferState.SEEDING })
            assertEquals(2, leecher.torrents.value.size)
        } finally {
            seeder.close(); leecher.close()
        }
    }
}
