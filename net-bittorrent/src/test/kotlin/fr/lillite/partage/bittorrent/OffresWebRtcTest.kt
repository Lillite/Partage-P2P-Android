package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * OPT-14 (correctif 0018) : chaque offre WebRTC en attente tient un socket UDP pendant deux minutes. Beaucoup de
 * torrents annoncés à plusieurs trackers WebTorrent en ouvraient des milliers à la fois (environ 195 par torrent
 * mesurés avec les trackers du catalogue injoignables), jusqu'à épuiser les descripteurs de l'appli. Le total est
 * maintenant borné pour toute l'appli, et chaque torrent continue de s'annoncer.
 */
class OffresWebRtcTest {
    private fun sockets(): Int = File("/proc/self/fd").listFiles().orEmpty()
        .count { runCatching { Files.readSymbolicLink(it.toPath()).toString().startsWith("socket:") }.getOrDefault(false) }

    private fun rssMiB() = ActiveLimits.processRssKiB() / 1024

    @Test fun lesOffresEnAttenteSontBorneesPourTousLesTorrents() {
        assumeTrue("/proc absent", File("/proc/self/fd").isDirectory)
        val trackers = List(TRACKERS) { FermetureWebRtcTest.TrackerWebTorrent() }
        val root = Files.createTempDirectory("offres-bornees").toFile()
        val dir = File(root, "dl").apply { mkdirs() }
        val e = TorrentEngine(
            File(root, "data"), dir,
            BtSettings(
                listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, queueing = false,
                addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
                webtorrentStunServer = "", announceToAllTrackers = true, announceToAllTiers = true,
            ),
        )
        try {
            e.start()
            Thread.sleep(1_000)
            val before = sockets()
            val rss = rssMiB()
            for (i in 1..TORRENTS) {
                val file = File(dir, "f$i.bin").apply { writeBytes(Random(i).nextBytes(16 * 1024)) }
                val b = TorrentBuilder().path(file)
                trackers.forEach { b.addTracker(it.url, 0) }
                runBlocking { e.addTorrentBytes(b.generate().entry().bencode()) }
            }
            var most = 0
            val end = System.currentTimeMillis() + 40_000
            while (System.currentTimeMillis() < end) {
                most = maxOf(most, sockets() - before)
                Thread.sleep(200)
            }
            val announces = trackers.sumOf { it.annonces }
            val offers = trackers.sumOf { it.offresRecues }
            // the bound of patch 0018
            val bound = minOf(1024L, ActiveLimits.fdLimit() / 8)
            println("OPT-14 : $TORRENTS torrents, $TRACKERS trackers : $most sockets au plus, $announces annonces, $offers offres, mémoire +${rssMiB() - rss} Mio")
            assertTrue("$most sockets ouverts à la fois", most <= bound + 100)
            assertTrue("offres envoyées : $offers", offers >= bound / 2)
            assertTrue("chaque torrent s'annonce à chaque tracker : $announces", announces >= TORRENTS * TRACKERS)
        } finally {
            e.close()
            trackers.forEach { it.close() }
            root.deleteTree()
        }
    }

    private companion object {
        const val TORRENTS = 60
        const val TRACKERS = 4
    }
}
