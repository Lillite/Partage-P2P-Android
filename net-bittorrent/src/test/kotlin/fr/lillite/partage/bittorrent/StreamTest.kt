package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

class StreamTest {
    private val seedPort = TestPorts.free()
    private val leechPort = TestPorts.free()

    @Test fun ranges() {
        assertEquals(0L to 99L, StreamServer.parseRange("bytes=0-", 100))
        assertEquals(10L to 19L, StreamServer.parseRange("bytes=10-19", 100))
        assertEquals(90L to 99L, StreamServer.parseRange("bytes=-10", 100))
        assertEquals(50L to 99L, StreamServer.parseRange("bytes=50-500", 100))
        assertNull(StreamServer.parseRange("bytes=100-", 100))
        assertNull(StreamServer.parseRange("items=0-1", 100))
    }

    /** A fake source whose pieces arrive one by one only when asked for: reads wait, then succeed. */
    @Test fun servesRangesAndWaitsForPieces() {
        val dir = Files.createTempDirectory("flux").toFile()
        val data = Random(5).nextBytes(1000)
        val file = File(dir, "film.mp4").apply { writeBytes(data) }
        val have = ConcurrentHashMap.newKeySet<Int>()
        val wanted = ConcurrentHashMap.newKeySet<Int>()
        val src = object : StreamSource {
            override fun file(id: String, index: Int) = if (id == "t" && index == 0) StreamFile(file, 1000, 300, 100, "dossier/film.mp4") else null
            override fun have(id: String, piece: Int) = piece in have
            override fun want(id: String, first: Int, count: Int) { wanted += first; have += first; have += first + 1 }
        }
        StreamServer(src, readAheadBytes = 200).use { srv ->
            val url = srv.url("t", 0, "dossier/film.mp4")
            assertTrue(url.endsWith("/t/0/film.mp4"))
            val c = URI(url).toURL().openConnection() as HttpURLConnection
            c.setRequestProperty("Range", "bytes=250-649")
            assertEquals(206, c.responseCode)
            assertEquals("video/mp4", c.contentType)
            assertEquals("bytes 250-649/1000", c.getHeaderField("Content-Range"))
            assertArrayEquals(data.copyOfRange(250, 650), c.inputStream.readBytes())
            assertTrue(5 in wanted) // byte 250 of the file is torrent byte 550: piece 5

            val bad = URI(url.replace(Regex("/[0-9a-f]{32}/"), "/0000/")).toURL().openConnection() as HttpURLConnection
            assertEquals(404, bad.responseCode)
        }
    }

    /** Streams a file that only exists on another peer: bytes come out as pieces arrive. */
    @Test fun streamsWhileDownloading() = runBlocking {
        val root = Files.createTempDirectory("fluxreel").toFile()
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        val data = Random(6).nextBytes(3_000_000)
        File(seedDl, "video.mkv").writeBytes(data)
        val torrent = TorrentBuilder().path(File(seedDl, "video.mkv")).pieceSize(64 * 1024).generate().entry().bencode()
        val opts = { p: Int -> BtSettings(listenPort = p, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false) }
        val seeder = TorrentEngine(File(root, "seed/data"), seedDl, opts(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), opts(leechPort))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            leecher.addTorrentBytesEx(torrent, AddOptions(startPaused = true))
            val url = leecher.streamUrl(id, 0)!!
            leecher.connectPeer(id, "127.0.0.1", TestPorts.listening(seeder))
            val c = URI(url).toURL().openConnection() as HttpURLConnection
            c.setRequestProperty("Range", "bytes=2000000-")
            assertEquals(206, c.responseCode)
            assertEquals("video/x-matroska", c.contentType)
            assertArrayEquals(data.copyOfRange(2_000_000, data.size), c.inputStream.readBytes())
        } finally {
            seeder.close(); leecher.close()
        }
    }

    /** Listing a torrent's files for the player downloads none of those left out; opening one downloads that one only. */
    @Test fun filesLeftOutStayOutUntilThePlayerOpensThem() = runBlocking {
        val root = Files.createTempDirectory("fluxdecoches").toFile()
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        val season = File(seedDl, "saison").apply { mkdirs() }
        val episodes = (1..3).map { Random(it).nextBytes((1 shl 20) + 10_000) } // the files share a piece where they meet
        episodes.forEachIndexed { i, bytes -> File(season, "e${i + 1}.mkv").writeBytes(bytes) }
        val torrent = TorrentBuilder().path(season).pieceSize(64 * 1024).flags(TorrentBuilder.V1_ONLY).generate().entry().bencode()
        // two peers with nothing left to exchange stay connected: no tracker here to bring them back
        val opts = { p: Int -> BtSettings(listenPort = p, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, closeRedundantConnections = false) }
        val seeder = TorrentEngine(File(root, "seed/data"), seedDl, opts(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), opts(leechPort))
        try {
            seeder.start()
            leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            leecher.addTorrentBytesEx(torrent, AddOptions(startPaused = true))
            val chosen = listOf(FilePriority.NORMAL, FilePriority.SKIP, FilePriority.SKIP)
            leecher.setFilePriorities(id, chosen)
            waitFor(10) { leecher.filePriorities(id) == chosen }

            // what the player asks for when it opens the torrent: an address and the parts already there
            val urls = (0..2).map { i -> leecher.streamUrl(id, i)!!.also { leecher.fileAvailability(id, i)!! } }
            // files lie in the torrent in the order the disk lists them
            val bytes = urls.map { u -> episodes[u.substringAfterLast('/').removePrefix("e").removeSuffix(".mkv").toInt() - 1] }
            Thread.sleep(1_000) // the engine applies a priority a moment later
            assertEquals(chosen, leecher.filePriorities(id))

            // the slices past the piece shared with the file before; asked twice, as a piece counts once flushed
            fun started(i: Int): Boolean {
                leecher.fileAvailability(id, i)
                Thread.sleep(1_000)
                return leecher.fileAvailability(id, i)!!.drop(20).dropLast(20).any { it }
            }

            // the first episode is played to its end: nothing of the ones left out comes
            leecher.connectPeer(id, "127.0.0.1", TestPorts.listening(seeder))
            assertArrayEquals(bytes[0], URI(urls[0]).toURL().readBytes())
            assertTrue(started(0))
            assertFalse(started(1))
            assertEquals(chosen, leecher.filePriorities(id))

            // the second one is really opened: it comes whole, its first bytes too, and the third stays out
            assertArrayEquals(bytes[1], URI(urls[1]).toURL().readBytes())
            assertEquals(listOf(FilePriority.NORMAL, FilePriority.NORMAL, FilePriority.SKIP), leecher.filePriorities(id))
            assertFalse(started(2))
        } finally {
            seeder.close()
            leecher.close()
        }
    }

    /** LG-32: the next episode's start and end come first; a paused torrent or a file left out stays as it is. */
    @Test fun preparesTheNextEpisode() = runBlocking {
        val root = Files.createTempDirectory("suite").toFile()
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        val season = File(seedDl, "saison").apply { mkdirs() }
        for (n in 1..3) File(season, "e$n.mkv").writeBytes(Random(n).nextBytes((if (n == 1) 80 else 20) shl 20))
        val torrent = TorrentBuilder().path(season).pieceSize(256 * 1024).generate().entry().bencode()
        val opts = { p: Int -> BtSettings(listenPort = p, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, limitLanPeers = true) }
        val seeder = TorrentEngine(File(root, "seed/data"), seedDl, opts(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), opts(leechPort).copy(downloadLimit = 4 shl 20))
        try {
            seeder.start()
            leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            leecher.addTorrentBytesEx(torrent, AddOptions(startPaused = true))
            val next = leecher.detail(id)!!.files.first { it.path.endsWith("e2.mkv") }.index
            val left = leecher.detail(id)!!.files.first { it.path.endsWith("e3.mkv") }.index
            leecher.setFilePriorities(id, leecher.filePriorities(id).mapIndexed { i, p -> if (i == left) FilePriority.SKIP else p })
            assertFalse("nothing there yet", leecher.prepareFile(id, next, 0.0, ask = true))
            // LG-32: the address of a file left out does not put it back in the download
            assertTrue(leecher.streamUrl(id, left) != null)
            assertFalse("a file left out", leecher.prepareFile(id, left, 0.0, ask = true))
            assertEquals(FilePriority.SKIP, leecher.filePriorities(id)[left])
            leecher.connectPeer(id, "127.0.0.1", TestPorts.listening(seeder))
            Thread.sleep(2_000)
            assertEquals("still paused", 0f, leecher.detail(id)!!.files[next].progress, 0f)
            leecher.resume(id)
            leecher.connectPeer(id, "127.0.0.1", TestPorts.listening(seeder))
            leecher.prepareFile(id, next, 0.0, ask = true)
            // twenty slices of 1 MiB: the first 8 and the last 2
            waitFor(60) { leecher.fileAvailability(id, next, 20)!!.let { a -> (0..7).all { a[it] } && a[18] && a[19] } }
            // its 10 MiB came before the 90 others: picked by chance, they would only be complete at the very end
            val done = leecher.detail(id)!!.files.filter { it.index != left }.sumOf { (it.progress * it.size).toLong() }
            assertTrue("${done shr 20} MiB of 100 there when the next episode was ready", done < 30L shl 20)
            // given up, then asked again: back to its own priority, and still complete in the end
            leecher.unprepareFile(id, next, -1)
            leecher.setFilePriorities(id, leecher.filePriorities(id).mapIndexed { i, p -> if (i == next) FilePriority.MAX else p })
            // all there, paused again: read through the stream, it stays paused
            waitFor(60) { leecher.prepareFile(id, next, 0.0, ask = false) }
            leecher.pause(id)
            waitFor(20) { leecher.transfers.value.first { it.id == id }.state == TransferState.PAUSED }
            val c = URI(leecher.streamUrl(id, next)!!).toURL().openConnection() as HttpURLConnection
            assertArrayEquals(File(season, "e2.mkv").readBytes(), c.inputStream.readBytes())
            Thread.sleep(1_500)
            assertEquals(TransferState.PAUSED, leecher.transfers.value.first { it.id == id }.state)
        } finally {
            seeder.close()
            leecher.close()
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
