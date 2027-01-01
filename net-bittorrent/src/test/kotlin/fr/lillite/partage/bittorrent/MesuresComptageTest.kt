package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.SourceCounting
import fr.lillite.partage.core.feed.FeedEnrich
import fr.lillite.partage.core.feed.FeedEnricher
import fr.lillite.partage.core.feed.FeedFacts
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.FeedSeen
import fr.lillite.partage.core.feed.FeedStore
import fr.lillite.partage.core.files.deleteTree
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
            root.deleteTree()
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

    data class FluxRow(
        val round: Int,
        val variant: String,
        val entries: Int,
        val withSources: Int,
        val withFiles: Int,
        val complete: Int,
        val millis: Long,
        /** Complete if the feed had given the size (a magnet's xl): sources and files known. */
        val completeWithSize: Int = 0,
    )

    /**
     * RS-43 bench (lot 8b, MESURES_BANC rs43 only, never in the weekly « tout »): Flux entries as a
     * feed gives them when it gives a magnet only: no seeders, no files, the size only if the magnet
     * carries xl. The hashes are those the DHT node heard (sampled, or announced to it) and queued for
     * their metadata, taken as they are heard, before any metadata: a choice blind to whether peers
     * answer, as a feed's is. They come without dn nor xl (the DHT gives a hash only), so A has no
     * name nor size; the column « complètes, taille donnée » reads the result as if every magnet had
     * its xl. Hashes from a real feed are not used: the bench must not depend on a site, and the
     * indexed hashes (onDhtFound) would favour torrents whose metadata already came.
     *
     * A is the Flux as before: nothing enriches the entries. B runs the enrichment as the app does
     * (the metadata first, BEP 9 bounded per pass, then the search's own counter: public trackers,
     * the DHT part off as in the app by default), the local index left out, for [FLUX_PASSES] passes
     * (an hour of the Flux on Wi-Fi, the 15 min between passes left out). The measure is the share
     * of complete entries.
     */
    @Test fun fluxEntriesEnriched() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc RS-43 non demandé", System.getenv("MESURES_BANC") == "rs43")
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4)
        val rows = ArrayList<FluxRow>()
        val root = Files.createTempDirectory("mesure43").toFile()
        val s = BtSettings(listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false, addWebTorrentTrackers = false, dhtIndexer = true)
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        e.onCharger = { true }
        val heard = java.util.Collections.synchronizedList(ArrayList<String>())
        e.onDhtHeard = { heard += it }
        var trackers = 0
        try {
            e.start()
            repeat(rounds) { r ->
                synchronized(heard) { heard.clear() }
                Thread.sleep(minutes * 60_000L)
                trackers = e.searchTrackers().count { it.startsWith("udp://") }
                check(trackers > 0) { "aucun tracker UDP au catalogue : le banc ne mesurerait rien pour RS-43" }
                val set = synchronized(heard) { heard.distinct().take(FeedEnrich.VISIBLE) }
                val now = System.currentTimeMillis()
                val items = set.map { h ->
                    FeedItem(
                        key = FeedItem.keyOf("", -1, infoHash = h), network = FeedNetwork.TORRENT, title = h, published = now, received = now,
                        magnet = "magnet:?xt=urn:btih:$h", infoHash = h, seen = listOf(FeedSeen("banc", "banc", now)),
                    )
                }
                rows += row(r + 1, "A", items, 0)
                val store = FeedStore(File(root, "flux-$r.jsonl")).also { it.add(items) }
                val counter = SearchSourceCounter(e::searchTrackers, { null }, { true })
                val enricher = FeedEnricher(store, counter = { counter }, metadata = { e::feedMetadata }, privateSources = { emptySet() })
                val t0 = System.currentTimeMillis()
                runBlocking { repeat(FLUX_PASSES) { enricher.pass(items.map { it.key }) } }
                rows += row(r + 1, "B", store.all(), System.currentTimeMillis() - t0)
            }
        } finally {
            e.close()
            root.deleteTree()
        }
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs-43.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { r ->
            """  {"tour":${r.round},"variante":"${r.variant}","entrees":${r.entries},"avecSources":${r.withSources},"avecFichiers":${r.withFiles},"completes":${r.complete},"completesTailleDonnee":${r.completeWithSize},"ms":${r.millis}}"""
        })
        val table = fluxTable(rows, minutes, rounds, trackers)
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun row(round: Int, variant: String, items: List<FeedItem>, millis: Long): FluxRow {
        val c = FeedFacts.completeness(items)
        val withSize = items.count { it.seeders >= 0 && it.files > 0 }
        return FluxRow(round, variant, c.total, c.withSources, c.withFiles, c.complete, millis, withSize)
    }

    private fun fluxTable(rows: List<FluxRow>, minutes: Int, rounds: Int, trackers: Int): String {
        fun pct(n: Int, of: Int) = n * 100 / maxOf(1, of)
        fun med(v: String, f: (FluxRow) -> Int) = rows.filter { it.variant == v }.map { pct(f(it), it.entries) }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val gain = med("B") { it.complete } - med("A") { it.complete }
        return buildString {
            appendLine("### Banc RS-43 (entrées du Flux enrichies, $minutes min d'écoute DHT par tour, $rounds tours, $FLUX_PASSES passes, $trackers trackers UDP au catalogue)")
            appendLine()
            appendLine("| Tour | Variante | Entrées | Avec sources | Avec fichiers | Complètes | Part complète | Complètes, taille donnée | Durée (ms) |")
            appendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- |")
            rows.forEach { r ->
                appendLine("| ${r.round} | ${r.variant} | ${r.entries} | ${r.withSources} | ${r.withFiles} | ${r.complete} | ${pct(r.complete, r.entries)} % | ${pct(r.completeWithSize, r.entries)} % | ${r.millis} |")
            }
            appendLine()
            appendLine(
                "Médiane de la part des entrées complètes : A = ${med("A") { it.complete }} %, B = ${med("B") { it.complete }} % " +
                    "(sources seules : B = ${med("B") { it.withSources }} % ; si le flux donne la taille par xl : B = ${med("B") { it.completeWithSize }} %).",
            )
            appendLine(
                "Verdict RS-43 : " + if (gain >= 10) "gain de $gain points, au moins 10 : fluxEnrich peut être activé par défaut."
                else "gain de $gain points, moins de 10 : fluxEnrich reste coupé par défaut.",
            )
        }
    }

    private companion object {
        /** RS-43: passes of the bench, an hour of the Flux on Wi-Fi (one every 15 min). */
        const val FLUX_PASSES = 4
    }
}
