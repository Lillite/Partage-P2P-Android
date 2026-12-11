package fr.lillite.partage.bittorrent

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * RS-0, bench on the real BitTorrent DHT (lot 1: RS-8, RS-9, RS-12, RS-13). Runs only from the
 * workflow mesures-sources.yml (MESURES=1): the usual tests never touch the Internet.
 *
 * Variant A is the engine as before the RS lot for what can be switched off (no passive harvest, normal
 * pace, 8 Kio/s DHT; the IPv6 bootstrap filter, the queue fix and the routing-table start stay on in both);
 * variant B is the RS lot. They run one after the other, in alternating order, [rounds] times, each
 * on a fresh DHT node and an empty index. Only metadata is fetched: no content is downloaded.
 */
class MesuresDhtTest {
    data class Row(val variant: String, val minutes: Int, val indexed: Int, val sampled: Long, val passive: Long, val fetched: Long, val sampledV6: Long, val liveNodes: Long, val firstPeerMs: List<Long?>)

    /** Freely licensed test torrents (WebTorrent's samples: Big Buck Bunny, Sintel), for the time to the first peer. */
    private val probes = listOf("dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c", "08ada5a7a6183aae1e09d831df6748d566095a10")

    private fun run(b: Boolean, minutes: Int): Row = runBlocking {
        val root = Files.createTempDirectory("mesure").toFile()
        val s = BtSettings(
            listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false, addFallbackTrackers = false, addWebTorrentTrackers = false,
            dhtIndexer = true, dhtPassiveHarvest = b, dhtCrawlBoost = b, dhtUploadRateLimitKiB = if (b) 64 else BtSettings.MOBILE_DHT_KIB,
        )
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        e.onCharger = { true }
        try {
            e.start()
            val first = probes.map { h ->
                val t0 = System.nanoTime()
                runCatching { e.fetchMetadata("magnet:?xt=urn:btih:$h", 120) }.getOrNull()?.let { (System.nanoTime() - t0) / 1_000_000 }
            }
            Thread.sleep(minutes * 60_000L)
            val c = e.crawl.value
            Row(if (b) "B (lot RS)" else "A (avant)", minutes, e.dhtIndex.size, c.sampled, c.passive, c.fetched, c.sampledV6, e.liveNodesSeen.get(), first)
        } finally { e.close(); root.deleteRecursively() }
    }

    /** Which bench runs: lot1, lot2 or tout (MESURES_BANC; all by default). */
    private fun wanted(lot: String) = (System.getenv("MESURES_BANC") ?: "tout").let { it == "tout" || it == lot }

    @Test fun dhtIndexAndPace() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 1 non demandé", wanted("lot1"))
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4).coerceAtMost(maxOf(1, BUDGET_MIN / (2 * (minutes + 2))))
        val rows = ArrayList<Row>()
        repeat(rounds) { r -> (if (r % 2 == 0) listOf(false, true) else listOf(true, false)).forEach { rows += run(it, minutes) } }
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs-dht.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { r ->
            val firstPeer = r.firstPeerMs.joinToString(",") { it?.toString() ?: "null" }
            """  {"variante":"${r.variant}","minutes":${r.minutes},"indexes":${r.indexed},"echantillons":${r.sampled},""" +
                """"entendus":${r.passive},"metadonnees":${r.fetched},"echantillonsV6":${r.sampledV6},"departsTable":${r.liveNodes},"premierPairMs":[$firstPeer]}"""
        })
        val table = buildString {
            appendLine("### Banc RS lot 1 (DHT réelle, $minutes min par variante, $rounds tours)")
            appendLine()
            appendLine("| Variante | Indexés | Indexés/heure | Échantillons | Entendus (RS-8) | Métadonnées | Échantillons IPv6 | Départs (table DHT) | 1er pair (ms) |")
            appendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- |")
            rows.forEach { r ->
                val firstPeer = r.firstPeerMs.joinToString(" / ") { it?.toString() ?: "—" }
                appendLine("| ${r.variant} | ${r.indexed} | ${r.indexed * 60 / r.minutes} | ${r.sampled} | ${r.passive} | ${r.fetched} | ${r.sampledV6} | ${r.liveNodes} | $firstPeer |")
            }
            fun med(v: String) = rows.filter { it.variant.startsWith(v) }.map { it.indexed }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
            val a = med("A"); val b = med("B")
            appendLine()
            appendLine("Médiane des indexés : A = $a, B = $b, gain = ${if (a > 0) "${(b - a) * 100 / a} %" else "n.c."} (seuil de garde : 10 %).")
        }
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    data class Row2(
        val variant: String, val minutes: Int, val indexed: Int, val tried: Long, val fetched: Long, val sampled: Long,
        val firstPeerMs: List<Long?>, val scrapes: List<Pair<Int, Int>>,
    )

    /**
     * Lot 2. B is the whole RS lot (most seen first, 64 Kio/s DHT, BEP 33 scrape); C is B with the metadata
     * queue in arrival order (RS-11 off); D is B with the DHT ceiling at 8 Kio/s (RS-12 off). At the end of each
     * B run, up to 20 torrents of its index are scraped (RS-10) and compared with the distinct peers a full DHT
     * get_peers lookup returns for them.
     */
    private fun run2(variant: Char, minutes: Int): Row2 = runBlocking {
        val root = Files.createTempDirectory("mesure2").toFile()
        val s = BtSettings(
            listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false, addFallbackTrackers = false, addWebTorrentTrackers = false,
            dhtIndexer = true, dhtUploadRateLimitKiB = if (variant == 'D') BtSettings.MOBILE_DHT_KIB else 64,
        )
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        e.onCharger = { true }
        if (variant == 'C') e.arrivalOrderIndex()
        val found = java.util.Collections.synchronizedList(ArrayList<String>())
        e.onDhtFound = { found += it.hash }
        try {
            e.start()
            val first = probes.map { h ->
                val t0 = System.nanoTime()
                runCatching { e.fetchMetadata("magnet:?xt=urn:btih:$h", 120) }.getOrNull()?.let { (System.nanoTime() - t0) / 1_000_000 }
            }
            Thread.sleep(minutes * 60_000L)
            val c = e.crawl.value
            val sample = synchronized(found) { found.take(20) }
            val scrapes = if (variant != 'B') emptyList() else (probes + sample).map { h ->
                (e.dhtScrape(h)?.total ?: 0) to e.dhtPeerCount(h)
            }
            Row2(variant.toString(), minutes, e.dhtIndex.size, e.metaTried.get(), c.fetched, c.sampled, first, scrapes)
        } finally { e.close(); root.deleteRecursively() }
    }

    @Test fun scrapeAndQueueOrder() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 2 non demandé", wanted("lot2"))
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        // A round is 3 runs (minutes + 2 for the probes) and the scrapes of B (about 15 min): the job has 300 min.
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4).coerceAtMost(maxOf(1, BUDGET_MIN / (3 * (minutes + 2) + 15)))
        val rows = ArrayList<Row2>()
        val order = "BCD"
        repeat(rounds) { r -> order.indices.forEach { i -> rows += run2(order[(i + r) % order.length], minutes) } }
        writeLot2(rows)
        val table = lot2Table(rows, minutes, rounds)
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun writeLot2(rows: List<Row2>) {
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs-lot2.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { r ->
            val sc = r.scrapes.joinToString(",") { "[${it.first},${it.second}]" }
            """  {"variante":"${r.variant}","minutes":${r.minutes},"indexes":${r.indexed},"essais":${r.tried},"metadonnees":${r.fetched},""" +
                """"echantillons":${r.sampled},"premierPairMs":[${r.firstPeerMs.joinToString(",") { it?.toString() ?: "null" }}],"scrapes":[$sc]}"""
        })
    }

    private fun lot2Table(rows: List<Row2>, minutes: Int, rounds: Int): String {
        fun rate(r: Row2) = if (r.tried > 0) r.fetched * 100 / r.tried else 0
        fun med(v: String, f: (Row2) -> Long) = rows.filter { it.variant == v }.map(f).sorted().let { if (it.isEmpty()) 0L else it[it.size / 2] }
        val pairs = rows.flatMap { it.scrapes }.filter { it.second > 0 }
        val ratios = pairs.map { it.first.toDouble() / it.second }.sorted()
        return buildString {
            appendLine("### Banc RS lot 2 (DHT réelle, $minutes min par variante, $rounds tours)")
            appendLine()
            appendLine("| Variante | Indexés | Essais de métadonnées | Réussis | Taux | Échantillons | 1er pair (ms) |")
            appendLine("| --- | --- | --- | --- | --- | --- | --- |")
            rows.forEach { r ->
                val firstPeer = r.firstPeerMs.joinToString(" / ") { it?.toString() ?: "—" }
                appendLine("| ${r.variant} | ${r.indexed} | ${r.tried} | ${r.fetched} | ${rate(r)} % | ${r.sampled} | $firstPeer |")
            }
            appendLine()
            appendLine("RS-11 (B contre C) : taux médian de réussite des métadonnées B = ${med("B", ::rate)} %, C = ${med("C", ::rate)} %.")
            appendLine("RS-12 (B contre D) : échantillons médians B = ${med("B") { it.sampled }}, D = ${med("D") { it.sampled }} ; indexés B = ${med("B") { it.indexed.toLong() }}, D = ${med("D") { it.indexed.toLong() }}.")
            val withSwarm = rows.flatMap { it.scrapes }.count { it.first > 0 }
            appendLine(
                "RS-10 : ${rows.flatMap { it.scrapes }.size} scrapes, $withSwarm avec un essaim estimé ; rapport estimé / pairs vus par get_peers " +
                    "(médiane sur ${ratios.size}) = ${if (ratios.isEmpty()) "n.c." else "%.2f".format(ratios[ratios.size / 2])}.",
            )
        }
    }

    private companion object {
        /** Minutes each bench may take, so both fit in the job's 300 (with the build). */
        const val BUDGET_MIN = 135
    }
}
