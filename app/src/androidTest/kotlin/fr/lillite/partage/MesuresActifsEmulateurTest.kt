package fr.lillite.partage

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.ActiveLimits
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * RS-92, the same bench as net-bittorrent's MesuresActifsTest, on a real Android (emulator, API 37):
 * the cost of one active torrent where the app runs, to check the JVM figures behind
 * [ActiveLimits.MEASURED]. Runs only when asked (instrumentation argument « mesures=1 », workflow
 * mesures-sources.yml, banc rs92): the usual emulator tests skip it.
 *
 * Offline: DHT, LSD, UPnP, NAT-PMP and trackers off, queueing off (every torrent active), in a
 * engine of its own (the app's engine object exists in the process but its session is not started
 * under the tests; the slope between the first and the last step leaves out any constant baseline). Steps of 50 to 1 000 torrents seeded from small files; at
 * each step: resident memory (VmRSS), open descriptors, and the time to read every torrent.
 */
@RunWith(AndroidJUnit4::class)
class MesuresActifsEmulateurTest {
    data class Step(val torrents: Int, val seeding: Int, val rssKiB: Long, val fds: Int, val readMicros: Long)

    @Test fun rs92ActiveTorrentsOnAndroid(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("banc RS-92 sur Android : seulement avec l'argument mesures=1", args.getString("mesures") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "mesure-actifs").apply {
            deleteTree()
            mkdirs()
        }
        val s = BtSettings(
            listenPort = 20_000 + (System.nanoTime() % 30_000).toInt(), upnp = false, natpmp = false, lsd = false, dht = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, queueing = false, dhtIndexer = false,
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
                    f.parentFile?.mkdirs()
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
            root.deleteTree()
        }
        val table = table(steps)
        // the workflow reads these lines in the log; the file goes to the test's additional output
        table.lines().forEach { Log.i(TAG, it) }
        TestStorage().openOutputFile("mesures/actifs-android.md").use { it.write(table.toByteArray()) }
    }

    private fun measure(e: TorrentEngine, n: Int): Step {
        Thread.sleep(SETTLE_STEP_MS)
        val reads = ArrayList<Long>()
        val end = System.currentTimeMillis() + GAP_WINDOW_MS
        while (System.currentTimeMillis() < end) {
            Thread.sleep(1000)
            reads += e.refreshMicros
        }
        return Step(
            torrents = n, seeding = e.transfers.value.count { it.state == TransferState.SEEDING },
            rssKiB = ActiveLimits.processRssKiB(), fds = ActiveLimits.openDescriptors(),
            readMicros = reads.drop(1).sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] },
        )
    }

    private fun table(steps: List<Step>): String = buildString {
        appendLine("### Banc RS-92 sur Android (émulateur) : torrents actifs en même temps")
        appendLine()
        appendLine("| Torrents | En partage | Mémoire résidente (Kio) | Descripteurs | Lecture de tous les torrents (µs, médiane) |")
        appendLine("|" + " --- |".repeat(5))
        steps.forEach { appendLine("| ${it.torrents} | ${it.seeding} | ${it.rssKiB} | ${it.fds} | ${it.readMicros} |") }
        val a = steps.first()
        val b = steps.last()
        val n = (b.torrents - a.torrents).coerceAtLeast(1)
        val cost = ActiveLimits.Cost(
            ramBytes = ((b.rssKiB - a.rssKiB) * 1024 / n).coerceAtLeast(1),
            fds = (b.fds - a.fds).toDouble() / n,
            loopMicros = (b.readMicros - a.readMicros).coerceAtLeast(0).toDouble() / n,
        )
        val m = ActiveLimits.MEASURED
        appendLine()
        appendLine(
            "Coût mesuré d'un torrent actif sur Android : ${cost.ramBytes / 1024} Kio, ${"%.3f".format(cost.fds)} descripteur, " +
                "${"%.1f".format(cost.loopMicros)} µs (valeurs retenues dans l'appli : ${m.ramBytes / 1024} Kio, ${m.fds}, ${m.loopMicros} µs).",
        )
        appendLine()
        appendLine("| Téléphone | Valeur sûre d'après Android | Valeur sûre de l'appli |")
        appendLine("| --- | --- | --- |")
        for (gib in listOf(4, 6, 8, 12, 16)) {
            val ram = gib * 1024L * 1024 * 1024
            appendLine("| $gib Go | ${ActiveLimits.safe(ram, ANDROID_FDS, cost)} | ${ActiveLimits.safe(ram, ANDROID_FDS)} |")
        }
        val verdict = if (cost.ramBytes <= m.ramBytes && cost.fds <= m.fds + 0.001 && cost.loopMicros <= m.loopMicros) "dans les valeurs retenues"
        else "AU-DESSUS des valeurs retenues : corriger ActiveLimits.MEASURED"
        appendLine()
        appendLine("Verdict : $verdict.")
    }

    private companion object {
        const val TAG = "PartageMesures"
        val STEPS = listOf(50, 100, 200, 500, 1000)
        const val FILE_BYTES = 16 * 1024
        const val SETTLE_MS = 120_000L
        const val GAP_WINDOW_MS = 12_000L
        const val SETTLE_STEP_MS = 3_000L
        const val ANDROID_FDS = 32_768L
    }
}
