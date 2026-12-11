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

    @Test fun dhtIndexAndPace() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4)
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
}
