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

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(250)
        }
        throw AssertionError("Délai dépassé")
    }
}
