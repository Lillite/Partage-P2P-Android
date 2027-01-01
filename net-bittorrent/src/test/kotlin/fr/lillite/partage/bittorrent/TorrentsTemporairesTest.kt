package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.TorrentBuilder
import org.libtorrent4j.swig.create_flags_t
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * The torrents opened only to read a file list (index, Flux, add screen) never become downloads:
 * not in the list while they are read, not in the resume folder, not back after a restart.
 */
class TorrentsTemporairesTest {
    private val seedPort = TestPorts.free()
    private val leechPort = TestPorts.free()
    private fun opts(p: Int) = BtSettings(listenPort = p, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)

    private fun torrent(dir: File, i: Int, flags: create_flags_t?): ByteArray {
        val folder = File(dir, "pack$i").apply { mkdirs() }
        File(folder, "a.bin").writeBytes(Random(i).nextBytes(60_000))
        File(folder, "b.bin").writeBytes(Random(100 + i).nextBytes(30_000))
        val b = TorrentBuilder().path(folder)
        if (flags != null) b.flags(flags)
        return b.generate().entry().bencode()
    }

    private fun resumeFiles(data: File) = File(data, "resume").list().orEmpty().filter { it.endsWith(".resume") }

    private fun magnetOf(seeder: TorrentEngine, p: TorrentPreview) =
        "magnet:?xt=urn:btih:${p.v1Hash!!}&dn=${p.name}&x.pe=127.0.0.1:${TestPorts.listening(seeder)}"

    @Test fun readingFileListsLeavesNoDownloadBehind() = runBlocking {
        val root = Files.createTempDirectory("bttemp").toFile()
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        // hybrid torrents (their id changes when the file list comes) and v1 ones
        val torrents = (0 until 6).map { torrent(seedDl, it, if (it % 2 == 0) null else TorrentBuilder.V1_ONLY) }
        val data = File(root, "leech/data")
        val seeder = TorrentEngine(File(root, "seed/data"), seedDl, opts(seedPort))
        var leecher = TorrentEngine(data, File(root, "leech/dl"), opts(leechPort))
        try {
            seeder.start()
            leecher.start()
            val previews = torrents.map { seeder.preview(it) }
            torrents.forEach { seeder.addTorrentBytes(it) }
            val seen = ConcurrentHashMap.newKeySet<String>()
            val watch = launch { leecher.torrents.collect { l -> l.forEach { seen += it.name } } }
            val got = previews.map { p -> async { leecher.fetchMetadata(magnetOf(seeder, p), 60) } }.awaitAll()
            got.forEach { assertNotNull(it) }
            delay(2_500)
            watch.cancel()
            assertEquals("shown in the list while read", emptySet<String>(), seen.toSet())
            assertEquals("resume data written", emptyList<String>(), resumeFiles(data))

            leecher.close()
            leecher = TorrentEngine(data, File(root, "leech/dl"), opts(leechPort))
            leecher.start()
            assertEquals("given back to libtorrent", emptyList<String>(), leecher.lastRestoreOrder)
            Thread.sleep(2_500)
            assertEquals("back as downloads after a restart", emptyList<String>(), leecher.torrents.value.map { it.name })
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    @Test fun aTorrentAddedWhileItsFileListWasReadIsKept() = runBlocking {
        val root = Files.createTempDirectory("bttemp2").toFile()
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        val t = torrent(seedDl, 20, null)
        val data = File(root, "leech/data")
        val seeder = TorrentEngine(File(root, "seed/data"), seedDl, opts(seedPort))
        var leecher = TorrentEngine(data, File(root, "leech/dl"), opts(leechPort))
        try {
            seeder.start()
            leecher.start()
            val p = seeder.preview(t)
            seeder.addTorrentBytes(t)
            val magnet = magnetOf(seeder, p)
            // two readings of the same torrent at once (index and Flux), then the real add straight after
            listOf(async { leecher.fetchMetadata(magnet, 30) }, async { leecher.fetchMetadata(magnet, 30) }).awaitAll().forEach { assertNotNull(it) }
            assertFalse(leecher.addMagnet(magnet).duplicate)
            assertTrue("shown in the list", waitFor { leecher.torrents.value.any { it.id == p.id && it.progress >= 1f } })
            // a reading now gives the real one's files and leaves it alone
            assertNotNull(leecher.fetchMetadata(magnet, 30))
            leecher.saveResumeNow()
            assertTrue(waitFor { resumeFiles(data) == listOf("${p.id}.resume") })

            leecher.close()
            leecher = TorrentEngine(data, File(root, "leech/dl"), opts(leechPort))
            leecher.start()
            assertTrue("back after a restart", waitFor { leecher.torrents.value.any { it.id == p.id && it.progress >= 1f } })
            assertEquals(File(root, "leech/dl").absolutePath, File(leecher.torrents.value.single().savePath).absolutePath)
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    @Test fun aRemovedMagnetNeverComesBack() = runBlocking {
        val root = Files.createTempDirectory("bttemp3").toFile()
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        val t = torrent(seedDl, 30, null)
        val data = File(root, "leech/data")
        val seeder = TorrentEngine(File(root, "seed/data"), seedDl, opts(seedPort))
        var leecher = TorrentEngine(data, File(root, "leech/dl"), opts(leechPort))
        try {
            seeder.start()
            leecher.start()
            val p = seeder.preview(t)
            seeder.addTorrentBytes(t)
            leecher.addMagnet(magnetOf(seeder, p))
            assertTrue(waitFor { leecher.torrents.value.any { it.id == p.id && it.progress >= 1f } })
            // files as an earlier version left them: a null id, and the magnet's first id
            leecher.close()
            val kept = File(data, "resume/${p.id}.resume").readBytes()
            File(data, "resume/${"0".repeat(40)}.resume").writeBytes(kept)
            File(data, "resume/${p.v1Hash}.resume").writeBytes(magnetResume(p.v1Hash!!))
            leecher = TorrentEngine(data, File(root, "leech/dl"), opts(leechPort))
            leecher.start()
            assertTrue(waitFor { leecher.torrents.value.map { it.id } == listOf(p.id) && leecher.torrents.value.single().progress >= 1f })
            assertEquals(listOf("${p.id}.resume"), resumeFiles(data))
            // its resume data is asked for, then it is removed before the answer
            leecher.saveResumeNow()
            leecher.remove(p.id, deleteFiles = false)
            Thread.sleep(1_500)
            assertEquals(emptyList<String>(), resumeFiles(data))
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    @Test fun aFileUnderANullIdTakesItsTorrentsName() = runBlocking {
        val root = Files.createTempDirectory("bttemp4").toFile()
        val data = File(root, "data")
        val hash = "cd".repeat(20)
        File(data, "resume").mkdirs()
        File(data, "resume/${"0".repeat(40)}.resume").writeBytes(magnetResume(hash))
        val e = TorrentEngine(data, File(root, "dl"), opts(leechPort))
        try {
            e.start()
            // never dropped without the user: it may be a real download
            assertTrue(waitFor { e.torrents.value.map { it.id } == listOf(hash) })
            e.remove(hash, deleteFiles = false)
            assertTrue(waitFor { resumeFiles(data).isEmpty() })
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    @Test fun aHybridTorrentAddedDuringItsReadingIsAdded() = runBlocking {
        val root = Files.createTempDirectory("bttemp5").toFile()
        val t = torrent(File(root, "src").apply { mkdirs() }, 40, null)
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), opts(leechPort))
        try {
            e.start()
            val p = e.preview(t)
            // read by its v1 id, without any peer; the .torrent is known by its v2 id
            val reading = async { e.fetchMetadata("magnet:?xt=urn:btih:${p.v1Hash}", 60) }
            delay(1_000)
            val r = e.addTorrentBytesEx(t, AddOptions(category = "Films"))
            assertFalse(r.duplicate)
            assertTrue(waitFor { e.torrents.value.any { it.id == p.id && it.category == "Films" } })
            reading.await()
            delay(1_500)
            assertEquals(listOf(p.id), e.torrents.value.map { it.id })
            assertEquals(File(root, "dl").absolutePath, File(e.torrents.value.single().savePath).absolutePath)
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    @Test fun aReadingByAnotherIdLeavesTheUsersMagnetAlone() = runBlocking {
        val root = Files.createTempDirectory("bttemp6").toFile()
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), opts(leechPort))
        val v1 = "ef".repeat(20)
        try {
            e.start()
            e.addMagnet("magnet:?xt=urn:btih:$v1")
            assertTrue(waitFor { e.torrents.value.map { it.id } == listOf(v1) })
            assertNull(e.fetchMetadata("magnet:?xt=urn:btih:$v1&xt=urn:btmh:1220" + "12".repeat(32), 2))
            delay(1_500)
            assertEquals(1, e.torrents.value.size)
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    @Test fun aTorrentStaysClaimedUntilItsLastReadingEnds() {
        for (lastFirst in listOf(true, false)) {
            val c = MetadataClaims()
            val clear = Any()
            val one = MetadataClaims.Reading(clear)
            val two = MetadataClaims.Reading(clear)
            val anonymous = MetadataClaims.Reading(Any())
            listOf(one, two, anonymous).forEach { c.claim("a", it) }
            assertTrue(c.shared(one))
            assertFalse("not the same torrent as the clear one", c.shared(anonymous))
            val order = if (lastFirst) listOf(anonymous, two, one) else listOf(one, two, anonymous)
            order.dropLast(1).forEach { c.release(it) }
            assertTrue("a" in c)
            assertFalse(c.shared(order.last()))
            c.release(order.last())
            assertTrue(c.isEmpty)
        }
        val c = MetadataClaims()
        val place = Any()
        val gone = MetadataClaims.Reading(place)
        val next = MetadataClaims.Reading(place)
        c.claim("a", gone)
        c.end(gone)
        c.claim("a", next)
        assertFalse("the next reading has its own copy to remove", c.shared(next))
        assertTrue("hidden until the first copy is gone", "a" in c)
        c.drop(listOf("a"))
        assertFalse("a" in c)
        assertTrue(c.isEmpty)
    }

    private fun magnetResume(hash: String): ByteArray =
        AddTorrentParams.writeResumeDataBuf(AddTorrentParams.parseMagnetUri("magnet:?xt=urn:btih:$hash"))

    private fun waitFor(seconds: Int = 40, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(100)
        }
        return ok()
    }
}
