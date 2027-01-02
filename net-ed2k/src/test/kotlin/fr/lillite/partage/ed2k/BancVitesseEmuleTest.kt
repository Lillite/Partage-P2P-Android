package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.MeasureLog
import fr.lillite.partage.core.SpeedFloors
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files

/** One case of the eMule bench: a file of [parts] parts and its [sources]; [bufferMb]: our disk buffers. */
internal class CasEmule(val parts: Int, val bufferMb: Int = 32, val compressible: Boolean = false, val sources: List<Envoi>) {
    fun content() = ContenuFactice(parts * Ed2kHasher.PART_SIZE.toInt(), compressible)

    /** [named]: for another program, the sources greet as a real eMule does ([Envoi.named]). */
    fun start(host: String, f: ContenuFactice, named: Boolean = false): List<FausseSource> = sources.mapIndexed { i, how -> FausseSource(host, f, i + 1, how.copy(named = named)) }

    companion object {
        private const val KIB = 1024

        /** The cases, by name: the same for the app and for the other programs (VT-M5). Without limit, the file is large: a short one ends within half a second. */
        val ALL = mapOf(
            "lointaine" to CasEmule(5, sources = listOf(Envoi(delayMs = 100))),
            "rapides" to CasEmule(80, sources = List(20) { Envoi() }),
            "petits_tampons" to CasEmule(80, bufferMb = 4, sources = List(20) { Envoi() }),
            "egales" to CasEmule(10, sources = List(40) { Envoi(delayMs = 60, rate = 256 * KIB) }),
            "melange" to CasEmule(10, sources = List(50) { Envoi(delayMs = 60, rate = 64 * KIB * listOf(1, 5, 50)[it % 3] / 5) }),
            "compresse" to CasEmule(10, compressible = true, sources = List(20) { Envoi(delayMs = 60, rate = 256 * KIB, packed = true) }),
        )
    }
}

/** What the sources saw: MiB/s from the first block asked to the last sent, and blocks asked or sent more than once, in %. */
internal data class ResultatEmule(val mean: Double, val seconds: Double, val askedTwice: Double, val sentTwice: Double, val useful: Int, val whole: Boolean) {
    override fun toString(): String =
        "%.1f Mio/s en %.1f s, %.1f %% demandé et %.1f %% envoyé en double, %d sources utiles".format(java.util.Locale.ROOT, mean, seconds, askedTwice, sentTwice, useful) +
            if (whole) "" else ", INCOMPLET"

    companion object {
        fun of(f: ContenuFactice, sources: List<FausseSource>, whole: Boolean): ResultatEmule {
            val all = (f.data.size + BLOCK - 1) / BLOCK
            val sent = sources.flatMap { it.sent }
            val from = sources.map { it.firstAsked }.filter { it != 0L }.minOrNull() ?: 0L
            val seconds = ((sources.maxOf { it.lastSent } - from) / 1e9).coerceAtLeast(0.001)
            val received = minOf(f.data.size.toLong(), sent.toSet().size.toLong() * BLOCK)
            fun twice(n: Int, distinct: Int) = (n - distinct) * 100.0 / all
            return ResultatEmule(
                received / 1048576.0 / seconds, seconds, twice(sources.sumOf { it.requested.size }, sources.flatMap { it.requested }.toSet().size),
                twice(sent.size, sent.toSet().size), sources.count { it.sent.isNotEmpty() }, whole,
            )
        }

        private const val BLOCK = org.dkf.jed2k.Constants.BLOCK_SIZE_INT
    }
}

/**
 * VT-M2, VT-M3, VT-M4: eMule speed against fake sources, the same at every run, each value checked against
 * config/vitesse.txt; one refused is measured once more, and only one refused twice fails. Only with
 * BANCS_VITESSE=1 (performances.yml), and the addresses 10.77.0.1 and 10.77.0.4 on this machine.
 */
class BancVitesseEmuleTest {
    @Before fun onlyWhenAsked() {
        assumeTrue("Banc de vitesse : BANCS_VITESSE=1", System.getenv("BANCS_VITESSE") == "1")
        // asked for: a machine without the addresses is a fault, not a reason to skip
        listOf(HOST, US).forEach { a -> ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }
    }

    /** VT-M2: one source, unlimited but far. */
    @Test fun oneFarSource() = watched("lointaine")

    /** VT-M2: twenty sources without limit: what the app itself can take. */
    @Test fun fastSources() = watched("rapides")

    /** VT-M2: the same with the smallest disk buffers. */
    @Test fun smallBuffers() = watched("petits_tampons")

    /** VT-M2: forty equal sources. */
    @Test fun equalSources() = watched("egales", twice = true)

    /** VT-M2: sources fifty times faster than others. */
    @Test fun unequalSources() = watched("melange", twice = true)

    /** VT-M3: blocks sent compressed. */
    @Test fun packedBlocks() = watched("compresse")

    /** VT-M4: an engine held at 10 MiB/s is refused; small buffers no longer slow it down (VT-E1). */
    @Test fun aSlowerEngineIsRefused() {
        val r = measure(CasEmule(12, sources = List(20) { Envoi() }), downLimit = 10L * 1024 * 1024)
        println("BANC eMule rapides, ralenti exprès : $r")
        assertTrue("arrêt complet, pas un ralentissement", r.whole && r.mean > 1)
        assertEquals(1, SpeedFloors.ofTheRepository().refused(mapOf("vt_ed2k_rapides_moyenne_mio_s" to r.mean)).size)
    }

    private fun watched(name: String, twice: Boolean = false) {
        fun values(): Map<String, Double> {
            val r = measure(CasEmule.ALL.getValue(name))
            println("BANC eMule $name : $r")
            assertTrue("Fichier incomplet", r.whole)
            return buildMap {
                put("vt_ed2k_${name}_moyenne_mio_s", r.mean)
                if (twice) put("vt_ed2k_${name}_en_double_pct", r.sentTwice)
            }
        }
        val floors = SpeedFloors.ofTheRepository()
        var values = values()
        val first = floors.refused(values)
        if (first.isNotEmpty()) {
            println("BANC à confirmer : $first")
            val again = values()
            values = values.mapValues { (k, v) -> if (floors.refused(mapOf(k to v)).isEmpty()) v else again.getValue(k) }
        }
        MeasureLog.note(*values.toList().toTypedArray())
        assertEquals("Vitesse en baisse, deux fois de suite (config/vitesse.txt)", emptyList<String>(), floors.refused(values))
    }

    private fun measure(c: CasEmule, downLimit: Long = 0): ResultatEmule {
        val root = Files.createTempDirectory("banc-emule").toFile()
        val f = c.content()
        val sources = c.start(HOST, f)
        val e = engine(root, c.bufferMb, downLimit)
        try {
            e.start()
            // the engine reads its limits every few seconds: the download waits for this one
            val ready = System.nanoTime() + 30_000_000_000
            while (downLimit > 0 && e.rateStatus.value.downLimit != downLimit && System.nanoTime() < ready) Thread.sleep(50)
            kotlinx.coroutines.runBlocking { e.add(checkNotNull(Links.parse(f.link(sources)))) }
            val end = System.nanoTime() + 180_000_000_000
            while (e.transfers.value.none { it.progress >= 1f } && System.nanoTime() < end) Thread.sleep(50)
            return ResultatEmule.of(f, sources, whole = e.transfers.value.any { it.progress >= 1f })
        } finally {
            e.close()
            sources.forEach { it.close() }
            // only plain files of the engine in there
            root.deleteTree()
        }
    }

    private fun engine(root: File, bufferMb: Int, downLimit: Long) = Ed2kEngine(
        dataDir = File(root, "data"),
        downloadDir = File(root, "recus").apply { mkdirs() },
        serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
        bundledNodes = { null },
        options = Ed2kOptions(
            tcpPort = ServerSocket().use { s ->
                s.bind(InetSocketAddress(US, 0))
                s.localPort
            },
            kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
            kad = false, portMapping = false, diskBufferMb = bufferMb,
        ),
        rateConfig = { RateConfig(downLimit = downLimit) },
        bindAddress = { InetAddress.getByName(US) },
    )

    private companion object {
        const val HOST = "10.77.0.1"
        const val US = "10.77.0.4"
    }
}
