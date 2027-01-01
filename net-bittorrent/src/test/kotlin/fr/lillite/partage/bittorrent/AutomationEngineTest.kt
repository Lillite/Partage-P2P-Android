package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** Lot 3b in the real engine (libtorrent): trackers, priority, µTP class, phone state, VPN cut. */
class AutomationEngineTest {
    private val port = TestPorts.free()
    private val old = "http://old.example.org:6969/announce"
    private val own = "http://private.example.org:6969/announce/cle1"
    private val mine = "udp://mine.example.org:6969/announce"

    private fun options(a: BtAutomationSettings, iface: String = "") = BtSettings(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        automation = a, networkInterface = iface,
    )

    private fun torrent(root: File, name: String, private: Boolean, tracker: String = old): Pair<File, ByteArray> {
        val dir = File(root, "seed").apply { mkdirs() }
        val f = File(dir, name).apply { writeBytes(Random(name.hashCode()).nextBytes(256 * 1024 + 11)) }
        return dir to TorrentBuilder().path(f).addTracker(tracker).setPrivate(private).generate().entry().bencode()
    }

    private fun urls(e: TorrentEngine, id: String) = e.detail(id)?.trackers.orEmpty().map { it.url }

    /**
     * LD-3, LD-4, LD-6, LD-36: replace a host everywhere, user trackers, a rule per tracker. A
     * private torrent gets no tracker from the app, and is changed only when the old address is
     * already its own (a new passkey).
     */
    @Test fun ld3Ld4Ld6Ld36TrackersOnPublicOnly() = runBlocking {
        val root = Files.createTempDirectory("bt3b").toFile()
        val (dir, pub) = torrent(root, "public.bin", false)
        val (_, priv) = torrent(root, "prive.bin", true, own)
        val a = BtAutomationSettings(userTrackers = listOf(mine), trackerRules = listOf(TrackerRule("old.example.org", category = "Films")))
        val e = TorrentEngine(File(root, "data"), dir, options(a))
        try {
            e.start()
            val p = e.addTorrentBytes(pub)
            val q = e.addTorrentBytes(priv)
            waitFor(30) { urls(e, p).isNotEmpty() && urls(e, q).isNotEmpty() }
            waitFor(60) { mine in urls(e, p) }
            assertFalse("aucun tracker ajouté au privé", mine in urls(e, q))
            waitFor(10) { e.torrents.value.first { it.id == p }.category == "Films" }
            assertEquals("aperçu", 1, e.replaceTracker("old.example.org", "new.example.org", dryRun = true))
            assertTrue("aperçu sans effet", old in urls(e, p))
            assertEquals(1, e.replaceTracker("old.example.org", "new.example.org"))
            assertTrue(urls(e, p).any { "new.example.org" in it })
            assertFalse(urls(e, p).any { "old.example.org" in it })
            assertTrue("le privé garde son tracker", own in urls(e, q))
            assertFalse(urls(e, q).any { "new.example.org" in it })
            // its own tracker with a new key: only the private torrent is changed
            assertEquals(1, e.replaceTracker(own, "http://private.example.org:6969/announce/cle2"))
            assertEquals(listOf("http://private.example.org:6969/announce/cle2"), urls(e, q))
            assertTrue(urls(e, p).none { "private.example.org" in it })
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    /** LD-8, LD-11: the priority is kept per torrent; the µTP class carries its own limits. */
    @Test fun ld8Ld11PriorityAndUtpClass() = runBlocking {
        val root = Files.createTempDirectory("bt3b").toFile()
        val (dir, pub) = torrent(root, "public.bin", false)
        val a = BtAutomationSettings(utpDownloadLimit = 200 * 1024, utpUploadLimit = 50 * 1024)
        val e = TorrentEngine(File(root, "data"), dir, options(a).copy(uploadLimit = 1024 * 1024))
        try {
            e.start()
            val p = e.addTorrentBytes(pub)
            waitFor(30) { e.torrents.value.any { it.id == p && it.state == fr.lillite.partage.core.TransferState.SEEDING } }
            assertEquals(BandwidthPriority.NORMAL, e.priorityOf(p))
            e.setPriority(p, BandwidthPriority.HIGH)
            assertEquals(BandwidthPriority.HIGH, e.priorityOf(p))
            // the share of the general upload limit is set on the torrent; its own limit (none) is what the screen shows
            waitFor(15) { (e.handleLimits(p)?.second ?: 0) > 0 }
            assertTrue("aucune limite propre", (e.advanced(p)?.uploadLimit ?: 1) <= 0)
            // back to « normal »: its own limit comes back
            e.setPriority(p, BandwidthPriority.NORMAL)
            waitFor(15) { (e.handleLimits(p)?.second ?: 1) <= 0 }
            waitFor(15) { e.utpClassLimits() == (200 * 1024 to 50 * 1024) }
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    /** LD-14, LD-16: roaming set to pause pauses everything and resumes after; upload only on Wi-Fi stops the upload on mobile. */
    @Test fun ld14Ld16PhoneState() = runBlocking {
        val root = Files.createTempDirectory("bt3b").toFile()
        val net = NetworkLimits(roaming = NetworkLimits.Roaming.PAUSE, uploadOnlyOnWifi = true)
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), options(BtAutomationSettings(network = net)))
        try {
            e.start()
            e.setPhoneState(NetworkLimits.Now(wifi = false, mobile = true, roaming = true, charging = true, inCall = false))
            waitFor(15) { e.automation.value.pausedBy.isNotEmpty() }
            e.setPhoneState(NetworkLimits.Now(wifi = false, mobile = true, roaming = false, charging = true, inCall = false))
            waitFor(15) { e.automation.value.pausedBy.isEmpty() }
            waitFor(15) { e.sessionRateLimits().third == 0 }
            e.setPhoneState(NetworkLimits.Now(wifi = true, mobile = false, roaming = false, charging = true, inCall = false))
            waitFor(15) { e.sessionRateLimits().third != 0 }
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    /** LD-30: the chosen interface goes away (VPN cut): everything pauses; it comes back: everything resumes. */
    @Test fun ld30VpnKillSwitch() = runBlocking {
        val root = Files.createTempDirectory("bt3b").toFile()
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), options(BtAutomationSettings(vpnKillSwitch = true), iface = "lo"))
        try {
            e.start()
            e.setInterfaces(setOf("wlan0"))
            waitFor(15) { e.automation.value.vpn == VpnGuard.State.DOWN && e.automation.value.pausedBy.isNotEmpty() }
            e.setInterfaces(setOf("lo", "wlan0"))
            waitFor(15) { e.automation.value.vpn == VpnGuard.State.UP && e.automation.value.pausedBy.isEmpty() }
        } finally {
            e.close()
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
