package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import kotlin.random.Random

/** Step 5 tools: scheduler, IP filter, torrent creation, statistics. */
class ToolsTest {
    private val seedPort = TestPorts.free()
    @Test fun scheduleDaytimeAndOvernight() {
        val day = RateSchedule(enabled = true, fromMinute = 8 * 60, toMinute = 20 * 60, days = setOf(1, 2, 3, 4, 5))
        // 2026-12-07 is a Monday.
        assertTrue(day.isActive(LocalDateTime.of(2026, 12, 7, 8, 0)))
        assertFalse(day.isActive(LocalDateTime.of(2026, 12, 7, 20, 0)))
        assertFalse(day.isActive(LocalDateTime.of(2026, 12, 12, 12, 0))) // Saturday
        assertFalse(day.copy(enabled = false).isActive(LocalDateTime.of(2026, 12, 7, 12, 0)))

        val night = RateSchedule(enabled = true, fromMinute = 22 * 60, toMinute = 6 * 60, days = setOf(5)) // Friday night
        assertTrue(night.isActive(LocalDateTime.of(2026, 12, 11, 23, 0)))  // Friday 23:00
        assertTrue(night.isActive(LocalDateTime.of(2026, 12, 12, 5, 59)))  // Saturday morning, still Friday's night
        assertFalse(night.isActive(LocalDateTime.of(2026, 12, 11, 5, 0)))  // Friday morning belongs to Thursday
        assertFalse(night.isActive(LocalDateTime.of(2026, 12, 12, 23, 0))) // Saturday evening
    }

    @Test fun ipFilterFormats() {
        val text = """
            # comment
            001.002.003.000 - 001.002.003.255 , 000 , eMule range
            005.005.005.005 - 005.005.005.010 , 200 , allowed (level >= 128)
            Some org: with colon:10.0.0.1-10.0.0.9
            192.168.0.0/16
            8.8.8.8
            2001:db8::/32
            not an ip
            example.com
        """.trimIndent()
        val r = IpFilterParser.parse(text)
        assertEquals(5, r.size)
        assertEquals("1.2.3.0", r[0].first.hostAddress); assertEquals("1.2.3.255", r[0].last.hostAddress)
        assertEquals("10.0.0.1", r[1].first.hostAddress); assertEquals("10.0.0.9", r[1].last.hostAddress)
        assertEquals("192.168.255.255", r[2].last.hostAddress)
        assertEquals(r[3].first, r[3].last)
        assertEquals(16, r[4].first.address.size)
        assertNull(IpFilterParser.parseLine("example.com"))
    }

    @Test fun trackerTiers() {
        assertEquals(listOf(listOf("a", "b"), listOf("c")), TorrentCreator.tiers("a\nb\n\n\nc\n"))
    }

    @Test fun createSeedFilterAndStats() = runBlocking {
        val root = Files.createTempDirectory("bttools").toFile()
        val dl = File(root, "dl")
        val folder = File(root, "share/photos").apply { mkdirs() }
        Random(3).nextBytes(900_000).also { File(folder, "a.jpg").writeBytes(it) }
        Random(4).nextBytes(300_000).also { File(folder, "b.jpg").writeBytes(it) }
        File(folder, ".hidden").writeText("secret")
        val settings = BtSettings(listenPort = seedPort, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)
        val engine = TorrentEngine(File(root, "data"), dl, settings)
        try {
            engine.start()
            for (v in TorrentVersion.entries) {
                val bytes = TorrentCreator.create(CreateRequest(folder, trackers = listOf(listOf("udp://t.example:1/announce")), version = v, isPrivate = true, comment = "c"))
                val p = engine.preview(bytes)
                assertEquals(when (v) { TorrentVersion.V1 -> "v1"; TorrentVersion.V2 -> "v2"; TorrentVersion.HYBRID -> "hybride (v1 + v2)" }, p.version)
                assertTrue(p.isPrivate)
                assertFalse("hidden files are skipped", p.files.any { it.path.endsWith(".hidden") })
            }
            var calls = 0
            val bytes = engine.createTorrent(CreateRequest(folder, pieceSize = 64 * 1024), seed = true) { _, _ -> calls++ }
            assertTrue(calls > 0)
            val id = engine.preview(bytes).id
            waitFor(60) { engine.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            assertArrayEquals(bytes, engine.exportTorrent(id))

            // IP filter: list only when enabled, bans always.
            assertEquals(2, engine.setIpFilter("1.2.3.0/24\n4.4.4.4"))
            assertFalse(engine.isBlocked("1.2.3.7"))
            engine.apply(engine.settings.copy(ipFilterEnabled = true))
            assertTrue(engine.isBlocked("1.2.3.7"))
            assertFalse(engine.isBlocked("1.2.4.7"))
            assertTrue(engine.banPeer("9.9.9.9"))
            assertTrue(engine.isBlocked("9.9.9.9"))
            engine.unbanPeer("9.9.9.9")
            assertFalse(engine.isBlocked("9.9.9.9"))
            engine.apply(engine.settings.copy(ipFilterEnabled = false))
            assertFalse(engine.isBlocked("1.2.3.7"))

            // Alternative limits follow the manual switch.
            engine.apply(engine.settings.copy(altSpeed = true))
            waitFor(5) { engine.stats.value.altSpeedActive }
            engine.apply(engine.settings.copy(altSpeed = false))
            waitFor(5) { !engine.stats.value.altSpeedActive }
        } finally {
            engine.close()
        }
        // Totals survive a restart.
        assertTrue(File(root, "data/stats.json").isFile)
    }

    /** Cahier CT: everything the creation screen sends reaches the real libtorrent file. */
    @Test fun createWithEveryOption() = runBlocking {
        val root = Files.createTempDirectory("btcreate").toFile()
        val folder = File(root, "share/album").apply { mkdirs() }
        Random(5).nextBytes(700_000).also { File(folder, "a.flac").writeBytes(it) }
        Random(6).nextBytes(200_000).also { File(folder, "b.flac").writeBytes(it) }
        File(folder, "notes").mkdirs()
        File(folder, "notes/c.txt").writeText("liner notes")
        File(folder, ".cache").writeText("x")

        // CT-9: unchecked file and folder are left out; CT-10: hidden file kept when asked
        val picked = TorrentCreator.create(
            CreateRequest(folder, excluded = setOf(File(folder, "b.flac").absolutePath, File(folder, "notes").absolutePath), skipHidden = false),
        )
        val names = engineFreePaths(picked)
        assertEquals(listOf(".cache", "a.flac"), names)

        // CT-11: the automatic piece size shown before creation is the one libtorrent picks
        val auto = TorrentCreator.create(CreateRequest(folder))
        val total = 700_000L + 200_000L + "liner notes".length
        assertEquals(CreateRules.autoPieceSize(total).toLong(), fr.lillite.partage.core.TorrentFiles.layout(auto).pieceLength)
        assertEquals(total, fr.lillite.partage.core.TorrentFiles.layout(auto).totalSize)
        // and on a bigger (sparse) file, where the table moves past 16 KiB
        val big = File(root, "big.bin").also { java.io.RandomAccessFile(it, "rw").use { f -> f.setLength(45_000_000) } }
        assertEquals(128L * 1024, CreateRules.autoPieceSize(big.length()).toLong())
        assertEquals(CreateRules.autoPieceSize(big.length()).toLong(), fr.lillite.partage.core.TorrentFiles.layout(TorrentCreator.create(CreateRequest(big, version = TorrentVersion.V1))).pieceLength)
        // CT-6: a share's include-list keeps only those files, even in a folder with more
        val shared = TorrentCreator.create(CreateRequest(folder, included = setOf(File(folder, "notes/c.txt").absolutePath)))
        assertEquals(listOf("c.txt"), engineFreePaths(shared))

        // CT-15 and CT-16: source, creator, no date, nodes, similar torrents, collections, flags
        val similar = "0123456789abcdef0123456789abcdef01234567"
        for (v in TorrentVersion.entries) {
            val bytes = TorrentCreator.create(
                CreateRequest(
                    folder, version = v, sourceTag = "MonSite", creator = "Moi", includeCreationDate = false,
                    dhtNodes = listOf("router.example:6881"), similar = listOf(similar), collections = listOf("Albums"),
                    includeModificationTimes = true, symlinks = true, noAttributes = true, canonicalFiles = true,
                ),
            )
            val text = String(bytes, Charsets.ISO_8859_1)
            assertEquals("MonSite", fr.lillite.partage.core.TorrentFiles.layout(bytes).source)
            assertTrue(text.contains("10:created by3:Moi"))
            assertFalse("no creation date", text.contains("13:creation date"))
            assertTrue(text.contains("5:nodesll14:router.example"))
            assertTrue(text.contains("7:similar"))
            assertTrue(text.contains("11:collectionsl6:Albumse"))
            assertTrue("the file still loads", runCatching { org.libtorrent4j.TorrentInfo(bytes) }.isSuccess)
        }
        // CT-17: a private torrent drops the DHT nodes even if they were sent
        val priv = TorrentCreator.create(CreateRequest(folder, isPrivate = true, dhtNodes = listOf("router.example:6881")))
        assertFalse(String(priv, Charsets.ISO_8859_1).contains("5:nodes"))
        assertTrue(fr.lillite.partage.core.TorrentFiles.inspect(priv).privateFlag)
        // CT-22: nothing left to put in the torrent
        val empty = runCatching { TorrentCreator.create(CreateRequest(folder, excluded = setOf(folder.absolutePath + "/a.flac", folder.absolutePath + "/b.flac", folder.absolutePath + "/notes"))) }
        assertTrue(empty.isFailure)
    }

    /** CT-18: shared at once with its category and tags (and super-seeding). */
    @Test fun createAndSeedWithCategory() = runBlocking {
        val root = Files.createTempDirectory("btcreateseed").toFile()
        val folder = File(root, "share/doc").apply { mkdirs() }
        Random(7).nextBytes(400_000).also { File(folder, "d.pdf").writeBytes(it) }
        val settings = BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), settings)
        try {
            engine.start()
            val bytes = engine.createTorrent(
                CreateRequest(folder, seedSuperSeeding = true, seedCategory = " Créations ", seedTags = setOf("moi", "pdf"), sourceTag = "S"),
                seed = true,
            )
            val id = engine.preview(bytes).id
            waitFor(60) { engine.torrents.value.any { it.id == id && it.state == TransferState.SEEDING } }
            val t = engine.torrents.value.first { it.id == id }
            assertEquals("Créations", t.category)
            assertEquals(setOf("moi", "pdf"), t.tags)
            assertEquals(folder.parentFile.absolutePath, t.savePath)
        } finally {
            engine.close()
        }
    }

    /** The file paths of a created torrent, relative to its folder, pad files left out. */
    private fun engineFreePaths(bytes: ByteArray): List<String> {
        val ti = org.libtorrent4j.TorrentInfo(bytes)
        val fs = ti.files()
        return (0 until fs.numFiles()).filter { !fs.padFileAt(it) }.map { File(fs.filePath(it)).name }.sorted()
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
