package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * RS-92a, bench of the number of torrents active at once (lot 14). Runs only from the workflow
 * mesures-sources.yml (MESURES=1, banc lot14 or tout): it creates up to 2 000 torrents.
 *
 * Offline on purpose: DHT, LSD, UPnP, NAT-PMP and every added tracker off, queueing off (every
 * torrent active), so nothing reaches the network and only the cost of an active torrent in the
 * engine is measured. Steps of 50, 100, 200, 500, 1 000 and 2 000 torrents seeded from small local
 * files; at each step: resident memory (VmRSS), Java heap, open descriptors (/proc/self/fd) and
 * the gap between two updates of the transfers list (the engine reads every torrent each second:
 * past one second, the gap is the time that reading takes). The table gives the cost of one torrent
 * (slope between the first and last step) and [ActiveLimits.safe] computed from it for the usual
 * phone sizes; the constants of [ActiveLimits.MEASURED] are copied from this table.
 */
class MesuresActifsTest {
    data class Step(val torrents: Int, val seeding: Int, val rssKiB: Long, val heapKiB: Long, val fds: Int, val gapMs: Long)

    @Test fun activeTorrents(): Unit = runBlocking {
        assumeTrue("banc des torrents actifs : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 14 non demandé", (System.getenv("MESURES_BANC") ?: "tout").let { it == "tout" || it == "lot14" })
        val root = Files.createTempDirectory("mesure-actifs").toFile()
        val s = BtSettings(
            listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false, dht = false, addFallbackTrackers = false,
            addWebTorrentTrackers = false, queueing = false, dhtIndexer = false,
        )
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        val steps = ArrayList<Step>()
        try {
            e.start()
            steps += measure(e, 0)
            var made = 0
            for (target in STEPS) {
                while (made < target) {
                    val f = File(root, "f/$made.bin")
                    f.parentFile.mkdirs()
                    f.writeBytes(ByteArray(FILE_BYTES) { (it * 31 + made).toByte() })
                    e.createTorrent(CreateRequest(f, pieceSize = FILE_BYTES, addPublicTrackers = false), seed = true)
                    made++
                }
                val end = System.currentTimeMillis() + SETTLE_MS
                while (System.currentTimeMillis() < end && e.transfers.value.count { it.state == TransferState.SEEDING } < target) Thread.sleep(200)
                steps += measure(e, target)
            }
        } finally {
            e.close()
            root.deleteRecursively()
        }
        val table = table(steps)
        println(table)
        File("build/mesures").apply { mkdirs() }.resolve("actifs.md").writeText(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun measure(e: TorrentEngine, n: Int): Step {
        // let the step settle (no explicit garbage collection: the resident memory is what the phone pays)
        Thread.sleep(SETTLE_STEP_MS)
        val gaps = ArrayList<Long>()
        var last = e.transfers.value
        var at = System.nanoTime()
        val end = System.currentTimeMillis() + GAP_WINDOW_MS
        while (System.currentTimeMillis() < end) {
            val now = e.transfers.value
            if (now !== last) {
                val t = System.nanoTime()
                gaps += (t - at) / 1_000_000
                at = t
                last = now
            }
            Thread.sleep(5)
        }
        val rt = Runtime.getRuntime()
        return Step(
            torrents = n, seeding = e.transfers.value.count { it.state == TransferState.SEEDING },
            rssKiB = ActiveLimits.processRssKiB(), heapKiB = (rt.totalMemory() - rt.freeMemory()) / 1024,
            fds = ActiveLimits.openDescriptors(), gapMs = gaps.drop(1).sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] },
        )
    }

    private fun table(steps: List<Step>): String = buildString {
        appendLine("### Banc RS-92 : torrents actifs en même temps (hors ligne, file d'attente coupée)")
        appendLine()
        appendLine("| Torrents | En partage | Mémoire résidente (Kio) | Tas Java (Kio) | Descripteurs | Écart entre deux lectures (ms) |")
        appendLine("|" + " --- |".repeat(6))
        steps.forEach { appendLine("| ${it.torrents} | ${it.seeding} | ${it.rssKiB} | ${it.heapKiB} | ${it.fds} | ${it.gapMs} |") }
        val a = steps.first()
        val b = steps.last()
        val n = (b.torrents - a.torrents).coerceAtLeast(1)
        val cost = ActiveLimits.Cost(
            ramBytes = ((b.rssKiB - a.rssKiB) * 1024 / n).coerceAtLeast(1),
            fds = (b.fds - a.fds).toDouble() / n,
            loopMicros = ((b.gapMs - LOOP_PERIOD_MS).coerceAtLeast(0) - (a.gapMs - LOOP_PERIOD_MS).coerceAtLeast(0)).coerceAtLeast(0) * 1000.0 / n,
        )
        appendLine()
        appendLine("Coût mesuré d'un torrent actif : ${cost.ramBytes / 1024} Kio de mémoire, ${"%.3f".format(cost.fds)} descripteur, ${"%.1f".format(cost.loopMicros)} µs de lecture par seconde.")
        appendLine()
        appendLine("| Téléphone | Valeur sûre (min de 25 % de la RAM, moitié des descripteurs, lecture < 100 ms) | Limite atteinte |")
        appendLine("| --- | --- | --- |")
        for (gib in listOf(4, 6, 8, 12, 16)) {
            val ram = gib * 1024L * 1024 * 1024
            appendLine("| $gib Go | ${ActiveLimits.safe(ram, ANDROID_FDS, cost)} | ${ActiveLimits.bound(ram, ANDROID_FDS, cost)} |")
        }
    }

    private companion object {
        val STEPS = listOf(50, 100, 200, 500, 1000, 2000)
        const val FILE_BYTES = 16 * 1024
        const val SETTLE_MS = 120_000L
        const val GAP_WINDOW_MS = 12_000L
        const val LOOP_PERIOD_MS = 1000L
        const val SETTLE_STEP_MS = 3_000L

        /** RLIMIT_NOFILE of an Android app (soft limit given by zygote since Android 9). */
        const val ANDROID_FDS = 32_768L
    }
}
