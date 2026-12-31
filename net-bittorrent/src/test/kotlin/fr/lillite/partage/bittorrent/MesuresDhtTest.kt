package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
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
        } finally { e.close()
            root.deleteTree() }
    }

    /** Which bench runs: lot1, lot2, lot11 or tout (MESURES_BANC; all by default). */
    private fun wanted(lot: String) = (System.getenv("MESURES_BANC") ?: "tout").let { it == "tout" || it == lot }

    @Test fun dhtIndexAndPace() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 1 non demandé", wanted("lot1"))
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4).coerceAtMost(maxOf(1, budgetMin() / (2 * (minutes + 2))))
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
        } finally { e.close()
            root.deleteTree() }
    }

    @Test fun scrapeAndQueueOrder() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 2 non demandé", wanted("lot2"))
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        // A round is 3 runs (minutes + 2 for the probes) and the scrapes of B (about 15 min): the job has 300 min.
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4).coerceAtMost(maxOf(1, budgetMin() / (3 * (minutes + 2) + 15)))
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

    data class Row11(val variant: String, val minutes: Int, val indexed: Int, val sampled: Long, val funnel: IndexFunnel.Snapshot, val workers: Int, val rate: Int)

    /**
     * Lot 11. E is lot 2's pace (libtorrent fetches, 8 workers, 10 requests per second; it shares lot 11's larger
     * queue and its re-ask interval, so F/E measures the reader and the adaptive pace); F is the whole
     * lot 11 at full power (our BEP 9 reader, adaptive workers and pace, RS-53); G is F without our reader
     * (RS-50 off), to tell the reader's gain from the pace's.
     */
    private fun run11(variant: Char, minutes: Int): Row11 = runBlocking {
        val root = Files.createTempDirectory("mesure11").toFile()
        val s = BtSettings(
            listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false, addFallbackTrackers = false, addWebTorrentTrackers = false,
            dhtIndexer = true, dhtUploadRateLimitKiB = 64, dhtFastMetadata = variant != 'E' && variant != 'G',
        )
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        e.appForeground = { true }
        if (variant == 'E') e.fixedPace(META_WORKERS_BOOSTED, CRAWL_RATE_BOOSTED)
        try {
            e.start()
            Thread.sleep(minutes * 60_000L)
            val c = e.crawl.value
            Row11(variant.toString(), minutes, e.dhtIndex.size, c.sampled, c.funnel, c.workers, c.rate)
        } finally { e.close()
            root.deleteTree() }
    }

    @Test fun fullPowerIndex() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 11 non demandé", wanted("lot11"))
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4).coerceAtMost(maxOf(1, budgetMin() / (3 * (minutes + 1))))
        val rows = ArrayList<Row11>()
        val order = "EFG"
        repeat(rounds) { r -> order.indices.forEach { i -> rows += run11(order[(i + r) % order.length], minutes) } }
        writeLot11(rows)
        val table = lot11Table(rows, minutes, rounds)
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun writeLot11(rows: List<Row11>) {
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs-lot11.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { r ->
            val f = r.funnel
            """  {"variante":"${r.variant}","minutes":${r.minutes},"indexes":${r.indexed},"echantillons":${r.sampled},"enFile":${f.queued},""" +
                """"essais":${f.tried},"avecPairs":${f.withPeers},"sansPairs":${f.noPeers},"lusAppli":${f.fastOk},"lusLibtorrent":${f.slowOk},""" +
                """"parSource":${f.fromSource},"parAnnonceur":${f.fromAnnouncer},"recherchesCompletes":${f.fullSearches},"dhtEnvoyes":${f.dhtOut},"dhtRecus":${f.dhtIn},"dhtIgnores":${f.dhtInDropped},"pertesAlertes":${f.alertsDropped},""" +
                """"ouvriers":${r.workers},"rythme":${r.rate},"echecs":{${f.failures.entries.joinToString(",") { "\"${it.key}\":${it.value}" }}}}"""
        })
    }

    private fun lot11Table(rows: List<Row11>, minutes: Int, rounds: Int): String {
        fun med(v: String) = rows.filter { it.variant == v }.map { it.indexed }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        return buildString {
            appendLine("### Banc RS lot 11 (DHT réelle, $minutes min par variante, $rounds tours)")
            appendLine()
            appendLine(
                "| Variante | Indexés | Indexés/heure | Échantillons | En file | Essais | Avec pairs | Sans pairs | Lus appli | Lus libtorrent | " +
                    "Par la source | Par l'annonceur | Recherches complètes | DHT envoyés | DHT reçus | DHT ignorés | Pertes d'alertes | Ouvriers | Requêtes/s | Échecs |",
            )
            appendLine("|" + " --- |".repeat(20))
            rows.forEach { r ->
                val f = r.funnel
                appendLine(
                    "| ${r.variant} | ${r.indexed} | ${r.indexed * 60 / r.minutes} | ${r.sampled} | ${f.queued} | ${f.tried} | ${f.withPeers} | ${f.noPeers} | " +
                        "${f.fastOk} | ${f.slowOk} | ${f.fromSource} | ${f.fromAnnouncer} | ${f.fullSearches} | ${f.dhtOut} | ${f.dhtIn} | ${f.dhtInDropped} | " +
                        "${f.alertsDropped} | ${r.workers} | ${r.rate} | ${f.failures.entries.joinToString(" ") { "${it.key}=${it.value}" }} |",
                )
            }
            val e = med("E")
            val f = med("F")
            val g = med("G")
            appendLine()
            appendLine("Médiane des indexés : E (lot 2) = $e, F (lot 11) = $f, G (lot 11 sans lecteur maison) = $g.")
            appendLine("Gain F/E = ${if (e > 0) "${(f - e) * 100 / e} %" else "n.c."} ; part du lecteur maison F/G = ${if (g > 0) "${(f - g) * 100 / g} %" else "n.c."} (seuil de garde : 10 %).")
        }
    }

    /**
     * Lot 13. F is lot 11 as merged (12 full DHT searches at once); H gives the workers 32 full
     * searches at once (the lot 11 funnel showed them waiting for those); I is H fed at start by the
     * full scrape of the public trackers that offer one (RS-57).
     */
    private fun run13(variant: Char, minutes: Int): Row11 = runBlocking {
        val root = Files.createTempDirectory("mesure13").toFile()
        val s = BtSettings(
            listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false, addFallbackTrackers = false, addWebTorrentTrackers = false,
            dhtIndexer = true, dhtUploadRateLimitKiB = 64, trackerFullScrape = variant == 'I',
        )
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        e.appForeground = { true }
        // One state for the whole job: each tracker is asked once, whatever the rounds.
        e.fullScrapeDir = scrapeState
        if (variant != 'F') e.fixedFullSearches(LOT13_FULL_SEARCHES)
        try {
            e.start()
            if (variant == 'I') {
                Thread({
                    if (scraped.isEmpty()) {
                        runCatching { e.publicTrackers.refresh(force = true) }
                        val kept = runCatching { e.fullScrapeRound(maxTrackers = 40) { scraped += it } }.getOrDefault(-1)
                        println("Scrape complet : $kept torrents gardés, ${e.fullScrape.summary()} (trackers, torrents)")
                    } else {
                        // Later rounds reuse the first answers (no tracker asked twice).
                        scraped.forEach { e.keepScraped(it) }
                        e.drainScrapeBacklog()
                    }
                }, "banc-scrape").apply { isDaemon = true }.start()
            }
            Thread.sleep(minutes * 60_000L)
            val c = e.crawl.value
            Row11(variant.toString(), minutes, e.dhtIndex.size, c.sampled, c.funnel, c.workers, c.rate)
        } finally { e.close()
            root.deleteTree() }
    }

    /** Lot 13: the full scrape's state and answers, kept for the whole job. */
    private val scrapeState: File by lazy { Files.createTempDirectory("scrape-banc").toFile() }
    private val scraped: MutableList<FullScrape.Torrent> = java.util.Collections.synchronizedList(ArrayList())

    @Test fun indexCoverage() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 13 non demandé", wanted("lot13"))
        torrentsCsvCheck()
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4).coerceAtMost(maxOf(1, budgetMin() / (3 * (minutes + 1))))
        val rows = ArrayList<Row11>()
        val order = "FHI"
        repeat(rounds) { r -> order.indices.forEach { i -> rows += run13(order[(i + r) % order.length], minutes) } }
        val table = lot13Table(rows, minutes, rounds)
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    /** RS-30: the torrents-csv address answers, and what it sends looks like the expected file (its first bytes only). */
    private fun torrentsCsvCheck() {
        val text = runCatching {
            val c = java.net.URI(TORRENTS_CSV_URL).toURL().openConnection() as java.net.HttpURLConnection
            c.setRequestProperty("Range", "bytes=0-299")
            c.connectTimeout = 20_000
            c.readTimeout = 20_000
            val head = c.inputStream.use { it.readNBytes(300) }.toString(Charsets.UTF_8).lineSequence().first()
            "torrents-csv : HTTP ${c.responseCode}, taille ${c.getHeaderField("Content-Range") ?: c.contentLengthLong}, en-tête « $head »"
        }.getOrElse { "torrents-csv injoignable : ${it.message}" }
        println(text)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(buildString { appendLine(); appendLine(text); appendLine() }) }
    }

    private fun lot13Table(rows: List<Row11>, minutes: Int, rounds: Int): String {
        fun med(v: String) = rows.filter { it.variant == v }.map { it.indexed }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        fun gain(a: Int, b: Int) = if (b > 0) "${(a - b) * 100 / b} %" else "n.c."
        return buildString {
            appendLine("### Banc RS lot 13 (DHT réelle, $minutes min par variante, $rounds tours)")
            appendLine()
            appendLine("| Variante | Indexés | Indexés/heure | Échantillons | En file | Essais | Avec pairs | Lus appli | Lus libtorrent | Par la source | Recherches complètes | Scrape complet | Ouvriers | Échecs |")
            appendLine("|" + " --- |".repeat(14))
            rows.forEach { r ->
                val f = r.funnel
                appendLine(
                    "| ${r.variant} | ${r.indexed} | ${r.indexed * 60 / r.minutes} | ${r.sampled} | ${f.queued} | ${f.tried} | ${f.withPeers} | ${f.fastOk} | ${f.slowOk} | " +
                        "${f.fromSource} | ${f.fullSearches} | ${f.fromFullScrape} | ${r.workers} | ${f.failures.entries.joinToString(" ") { "${it.key}=${it.value}" }} |",
                )
            }
            val (f, h, i) = listOf(med("F"), med("H"), med("I"))
            appendLine()
            appendLine("Médiane des indexés : F (lot 11) = $f, H ($LOT13_FULL_SEARCHES recherches complètes) = $h, I (H + scrape complet) = $i.")
            appendLine("Gain H/F = ${gain(h, f)} ; gain du scrape complet I/H = ${gain(i, h)} (seuil de garde : 10 %).")
        }
    }

    /**
     * Minutes each bench may take: 135 alone, 58 when the four run (« tout »), so they and the
     * offline bench of lot 14 (MesuresActifsTest, at most about 40 min) fit in the job's 300.
     */
    private fun budgetMin() = if ((System.getenv("MESURES_BANC") ?: "tout") == "tout") 58 else 135
}

/** Lot 13 bench: full DHT searches at once in variants H and I. */
private const val LOT13_FULL_SEARCHES = 32
