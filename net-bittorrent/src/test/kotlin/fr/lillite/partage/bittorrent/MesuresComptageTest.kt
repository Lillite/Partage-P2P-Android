package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.SourceCounting
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * RS-26, RS-27 bench (lot 4b), on the real public trackers and the real DHT. Runs only from
 * mesures-sources.yml (MESURES=1, MESURES_BANC lot4b or tout).
 *
 * Public hashes heard on the DHT stand for the results of a site that gives a magnet only (no
 * sources). A is the search as before: none of them has sources. B1 counts them with the UDP scrape
 * of the public trackers only (RS-27), B2 adds the DHT scrape for the rest (RS-26). Each round
 * takes a fresh set of hashes; B1 and B2 run on the same set, in alternating order.
 */
class MesuresComptageTest {
    data class Row(val round: Int, val variant: String, val asked: Int, val withSources: Int, val millis: Long)

    private val probes = listOf("dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c", "08ada5a7a6183aae1e09d831df6748d566095a10")

    @Test fun sourcesOfResultsWithoutAny() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 4b non demandé", (System.getenv("MESURES_BANC") ?: "tout").let { it == "tout" || it == "lot4b" })
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4)
        val rows = ArrayList<Row>()
        val root = Files.createTempDirectory("mesure4b").toFile()
        // public trackers on, as in the app by default: the search counts ask the trackers the catalogue
        // allows (a first bench ran with them off, 0 UDP trackers, and measured nothing for RS-27)
        val s = BtSettings(
            listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false, addWebTorrentTrackers = false,
            dhtIndexer = true,
        )
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        e.onCharger = { true }
        val heard = java.util.Collections.synchronizedList(ArrayList<String>())
        e.onDhtFound = { heard += it.hash }
        var trackers = 0
        try {
            e.start()
            repeat(rounds) { r ->
                // the hashes heard during this round only: a fresh set each time
                synchronized(heard) { heard.clear() }
                Thread.sleep(minutes * 60_000L)
                val set = (probes + synchronized(heard) { heard.distinct().take(2 * SourceCounting.BATCH) }).distinct()
                val udpOnly = SearchSourceCounter(e::searchTrackers, { null }, { true })
                val both = SearchSourceCounter(e::searchTrackers, { h -> e.dhtScrape(h, 6_000) }, { true }).apply { dhtOn = { true } }
                trackers = e.searchTrackers().count { it.startsWith("udp://") }
                check(trackers > 0) { "aucun tracker UDP au catalogue : le banc ne mesurerait rien pour RS-27" }
                val order = if (r % 2 == 0) listOf("B1" to udpOnly, "B2" to both) else listOf("B2" to both, "B1" to udpOnly)
                rows += Row(r + 1, "A", set.size, 0, 0)
                for ((name, c) in order) {
                    rows += runBlocking {
                        val t0 = System.currentTimeMillis()
                        val found = set.chunked(SourceCounting.BATCH).flatMap { c.count(it).keys }.toSet()
                        Row(r + 1, name, set.size, found.size, System.currentTimeMillis() - t0)
                    }
                }
            }
        } finally {
            e.close()
            root.deleteRecursively()
        }
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs-lot4b.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { r ->
            """  {"tour":${r.round},"variante":"${r.variant}","demandes":${r.asked},"avecSources":${r.withSources},"ms":${r.millis}}"""
        })
        val table = table(rows, minutes, rounds, trackers)
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun table(rows: List<Row>, minutes: Int, rounds: Int, trackers: Int): String {
        fun med(v: String) = rows.filter { it.variant == v }.map { it.withSources * 100 / maxOf(1, it.asked) }.sorted()
            .let { if (it.isEmpty()) 0 else it[it.size / 2] }
        return buildString {
            appendLine("### Banc RS lot 4b (sources des résultats sans sources, $minutes min d'écoute DHT par tour, $rounds tours, $trackers trackers UDP au catalogue)")
            appendLine()
            appendLine("| Tour | Variante | Empreintes | Avec sources | Part | Durée (ms) |")
            appendLine("| --- | --- | --- | --- | --- | --- |")
            rows.forEach { r -> appendLine("| ${r.round} | ${r.variant} | ${r.asked} | ${r.withSources} | ${r.withSources * 100 / maxOf(1, r.asked)} % | ${r.millis} |") }
            appendLine()
            appendLine("Médiane de la part avec sources : A = ${med("A")} %, B1 (RS-27, trackers UDP) = ${med("B1")} %, B2 (B1 + RS-26, DHT) = ${med("B2")} %.")
            appendLine("Seuil de garde : 10 points de plus que la variante d'avant (RS-27 : B1 contre A ; RS-26 : B2 contre B1, en part des empreintes).")
        }
    }
}
