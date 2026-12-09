package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Measured throughput between two real sessions on this machine (NF-02 of the specification:
 * 300 Mbit/s at least), with the multi-threaded pread disk back-end and the single-threaded one.
 * The numbers are printed for the CI log; the floor is the specification's target.
 * uTP is measured on its own: without our libtorrent patch (native/patches/libtorrent/0001)
 * the UDP socket's small default receive buffer dropped packets and uTP fell to a median of
 * 89 Mbit/s; with it, 800 Mbit/s (9 Dec. 2026).
 */
class PerformanceTest {
    private fun options(port: Int, disk: DiskIo) = BtSettings.preset(BtProfile.MAX_SPEED).copy(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        diskIo = disk, encryption = Encryption.PREFERRED, utpOutgoing = false, utpIncoming = false,
    )

    private fun measure(disk: DiskIo): Pair<Double, Double> = runBlocking {
        val root = Files.createTempDirectory("perf").toFile()
        val seedDir = File(root, "seed/dl/film").apply { mkdirs() }
        val rnd = Random(7)
        val total = 8 * 32L * 1024 * 1024
        repeat(8) { i -> File(seedDir, "partie$i.bin").outputStream().use { o -> repeat(32) { o.write(rnd.nextBytes(1024 * 1024)) } } }
        val torrent = TorrentBuilder().path(seedDir).generate().entry().bencode()
        val seedPort = TestPorts.free(); val leechPort = TestPorts.free()
        val seeder = TorrentEngine(File(root, "seed/data"), File(root, "seed/dl"), options(seedPort, disk))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), options(leechPort, disk))
        try {
            seeder.start(); leecher.start()
            val t0 = System.nanoTime()
            val id = seeder.addTorrentBytes(torrent, AddOptions(skipHashCheck = false))
            waitFor(300) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            val checkSeconds = (System.nanoTime() - t0) / 1e9
            val t1 = System.nanoTime()
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:$seedPort")!!)
            waitFor(600) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            val seconds = (System.nanoTime() - t1) / 1e9
            val mbits = total * 8 / 1e6 / seconds
            val checkMBps = total / 1e6 / checkSeconds
            println("Performance ($disk) : transfert ${"%.0f".format(mbits)} Mbit/s, vérification ${"%.0f".format(checkMBps)} Mo/s")
            mbits to checkMBps
        } finally {
            seeder.close(); leecher.close()
            root.deleteRecursively()
        }
    }

    @Test fun throughputMeetsTheTarget() {
        val pread = measure(DiskIo.PREAD)
        val posix = measure(DiskIo.POSIX)
        println("pread / mono-fil : transfert x${"%.2f".format(pread.first / posix.first)}, vérification x${"%.2f".format(pread.second / posix.second)}")
        assertTrue("Débit ${pread.first} Mbit/s sous les 300 Mbit/s visés", pread.first >= 300)
    }

    /** uTP only: TCP switched off on both sides, 96 MB, one connection. */
    private fun measureUtp(): Double = measureUtpWith(emptyMap())

    private fun measureUtpWith(raw: Map<String, String>): Double = runBlocking {
        val root = Files.createTempDirectory("perfutp").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val total = 96L * 1024 * 1024
        File(seedDir, "f.bin").outputStream().use { o -> val r = Random(1); repeat(96) { o.write(r.nextBytes(1024 * 1024)) } }
        val torrent = TorrentBuilder().path(File(seedDir, "f.bin")).generate().entry().bencode()
        fun utpOnly(port: Int) = options(port, DiskIo.PREAD).copy(
            utpOutgoing = true, utpIncoming = true,
            rawOverrides = mapOf("enable_outgoing_tcp" to "false", "enable_incoming_tcp" to "false") + raw,
        )
        val seedPort = TestPorts.free(); val leechPort = TestPorts.free()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, utpOnly(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), utpOnly(leechPort))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(120) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            val t = System.nanoTime()
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:$seedPort")!!)
            waitFor(600) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            total * 8 / 1e6 / ((System.nanoTime() - t) / 1e9)
        } finally {
            seeder.close(); leecher.close(); root.deleteRecursively()
        }
    }

    @Test fun utpIsNotHeldBackByTheUdpBuffer() {
        val runs = (1..3).map { measureUtp() }.sorted()
        println("Performance (uTP) : ${runs.joinToString { "%.0f".format(it) }} Mbit/s")
        assertTrue("uTP à ${runs[1]} Mbit/s (médiane), sous les 300 Mbit/s visés", runs[1] >= 300)
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (condition()) return; Thread.sleep(100) }
        error("Délai dépassé ($seconds s)")
    }
}
