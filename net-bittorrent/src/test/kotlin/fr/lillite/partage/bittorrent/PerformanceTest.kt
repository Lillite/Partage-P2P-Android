package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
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
            val seedAt = TestPorts.listening(seeder)
            val t1 = System.nanoTime()
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:$seedAt")!!)
            waitFor(600) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            val seconds = (System.nanoTime() - t1) / 1e9
            val mbits = total * 8 / 1e6 / seconds
            val checkMBps = total / 1e6 / checkSeconds
            println("Performance ($disk) : transfert ${"%.0f".format(mbits)} Mbit/s, vérification ${"%.0f".format(checkMBps)} Mo/s")
            mbits to checkMBps
        } finally {
            seeder.close(); leecher.close()
            root.deleteTree()
        }
    }

    @Test fun throughputMeetsTheTarget() {
        val pread = measure(DiskIo.PREAD)
        val posix = measure(DiskIo.POSIX)
        noter("tcp_pread_mbit_s" to pread.first, "tcp_posix_mbit_s" to posix.first, "verification_pread_mo_s" to pread.second)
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
            val seedAt = TestPorts.listening(seeder)
            val t = System.nanoTime()
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:$seedAt")!!)
            waitFor(600) { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            total * 8 / 1e6 / ((System.nanoTime() - t) / 1e9)
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    @Test fun utpIsNotHeldBackByTheUdpBuffer() {
        val runs = (1..3).map { measureUtp() }.sorted()
        println("Performance (uTP) : ${runs.joinToString { "%.0f".format(it) }} Mbit/s")
        noter("utp_mbit_s" to runs[1])
        assertTrue("uTP à ${runs[1]} Mbit/s (médiane), sous les 300 Mbit/s visés", runs[1] >= 300)
    }

    /** MB/s to check [dir] (already on disk) with [hashing] checking threads (0 = automatic). */
    private fun checkSpeed(hashing: Int, dir: File, torrent: ByteArray, megabytes: Int): Double = runBlocking {
        val e = TorrentEngine(Files.createTempDirectory("chk").toFile(), dir.parentFile, BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
            hashingThreads = hashing,
        ))
        try {
            e.start()
            val t = System.nanoTime()
            val id = e.addTorrentBytes(torrent, AddOptions(skipHashCheck = false))
            val end = System.currentTimeMillis() + 300_000
            while (e.havePieces(id)?.all { it } != true && System.currentTimeMillis() < end) Thread.sleep(10)
            megabytes / ((System.nanoTime() - t) / 1e9)
        } finally { e.close() }
    }

    /** OPT-4: checking threads follow the processor (one per core) instead of a fixed 2. */
    @Test fun checkingUsesEveryCore() {
        val cores = Runtime.getRuntime().availableProcessors()
        val root = Files.createTempDirectory("perfchk").toFile()
        try {
            val dir = File(root, "dl/d").apply { mkdirs() }
            val rnd = Random(2)
            repeat(4) { i -> File(dir, "p$i").outputStream().use { o -> repeat(128) { o.write(rnd.nextBytes(1 shl 20)) } } }
            val torrent = TorrentBuilder().path(dir).generate().entry().bencode()
            checkSpeed(1, dir, torrent, 512) // warms the page cache: both runs read from memory
            val one = (1..2).maxOf { checkSpeed(1, dir, torrent, 512) }
            val auto = (1..2).maxOf { checkSpeed(0, dir, torrent, 512) }
            noter("verification_1fil_mo_s" to one, "verification_auto_mo_s" to auto)
            println("Performance (vérification) : 1 fil ${"%.0f".format(one)} Mo/s, automatique ($cores cœurs) ${"%.0f".format(auto)} Mo/s")
            assertTrue("automatique = ${BtSettings().effectiveHashingThreads} fils", BtSettings().effectiveHashingThreads == cores.coerceIn(1, 8))
            if (cores >= 2) assertTrue("vérification automatique ${auto} Mo/s, pas plus rapide qu'un fil (${one})", auto >= one * 1.3)
        } finally { root.deleteTree() }
    }

    /**
     * Public performance dashboard (cahier TP-2): with PERF_RESULTATS set, the measured numbers are
     * also written there as JSON (merged with the other tests of this class). Thresholds unchanged.
     */
    private fun noter(vararg mesures: Pair<String, Double>) {
        synchronized(PerformanceTest::class.java) { noterVerrouille(*mesures) }
    }

    private fun noterVerrouille(vararg mesures: Pair<String, Double>) {
        val chemin = System.getenv("PERF_RESULTATS")?.takeIf { it.isNotBlank() } ?: return
        val f = File(chemin)
        val valeurs = sortedMapOf<String, Double>()
        if (f.isFile) Regex(""""([a-z0-9_]+)"\s*:\s*([0-9.eE+-]+)""").findAll(f.readText()).forEach { m ->
            m.groupValues[2].toDoubleOrNull()?.let { valeurs[m.groupValues[1]] = it }
        }
        mesures.forEach { (k, v) -> if (v.isFinite()) valeurs[k] = v }
        f.absoluteFile.parentFile?.mkdirs()
        f.writeText(valeurs.entries.joinToString(",\n", "{\n", "\n}\n") { (k, v) -> "  \"$k\": ${"%.2f".format(java.util.Locale.ROOT, v)}" })
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (condition()) return; Thread.sleep(100) }
        error("Délai dépassé ($seconds s)")
    }
}
