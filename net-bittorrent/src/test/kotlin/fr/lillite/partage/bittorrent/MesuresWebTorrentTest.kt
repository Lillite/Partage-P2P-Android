package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * RS-28 bench (lot 9b), on the real networks. Runs only from mesures-sources.yml (MESURES=1,
 * MESURES_BANC rs28 only: about an hour more would not fit in the weekly « tout » pass of the job).
 *
 * A few public, legal torrents that browsers share (the WebTorrent demo films, Creative Commons),
 * added as bare magnets (no tracker of their own). A is the app without the WebTorrent trackers of
 * the catalogue (DHT and public trackers only), B with them, as by default. Everything else is the
 * app's default. Each variant gets a fresh engine for [minutes] minutes; A and B alternate their
 * order from one round to the next. Measured every 10 s: connected peers that came over WebRTC
 * (browsers), per torrent. Downloads are held at 32 KiB/s per torrent: the bench counts peers, it
 * does not fetch films.
 */
class MesuresWebTorrentTest {
    data class Row(val round: Int, val variant: String, val torrent: String, val meanRtc: Double, val maxRtc: Int, val meanPeers: Double, val wss: Int)

    private val magnets = mapOf(
        "Sintel" to "08ada5a7a6183aae1e09d831df6748d566095a10",
        "Big Buck Bunny" to "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c",
        "Tears of Steel" to "209c8226b299b308beaf2b9cd3fb49212dbd13ec",
        "Cosmos Laundromat" to "c9e15763f722f23e98a29decdfae341b98d53056",
    )

    @Test fun browserPeersPerTorrent() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc RS-28 non demandé", System.getenv("MESURES_BANC") == "rs28")
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4)
        val rows = ArrayList<Row>()
        repeat(rounds) { r ->
            val order = if (r % 2 == 0) listOf("A", "B") else listOf("B", "A")
            for (v in order) rows += runVariant(r + 1, v, minutes)
        }
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs28.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { x ->
            """  {"tour":${x.round},"variante":"${x.variant}","torrent":"${x.torrent}",""" +
                """"pairsWebRtcMoyens":${two(x.meanRtc)},"pairsWebRtcMax":${x.maxRtc},"pairsMoyens":${two(x.meanPeers)},"trackersWss":${x.wss}}"""
        })
        val table = table(rows, minutes, rounds)
        println(table)
        File(out, "rs28.md").writeText(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun runVariant(round: Int, variant: String, minutes: Int): List<Row> = runBlocking {
        val root = Files.createTempDirectory("mesure-rs28").toFile()
        val s = BtSettings(listenPort = TestPorts.free(), upnp = false, natpmp = false, addWebTorrentTrackers = variant == "B")
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s)
        e.onCharger = { true }
        val samples = HashMap<String, MutableList<Pair<Int, Int>>>()
        val wss = HashMap<String, Int>()
        try {
            e.start()
            val ids = magnets.mapValues { (_, h) -> e.addMagnet("magnet:?xt=urn:btih:$h", AddOptions(downloadLimit = 32 * 1024)).id }
            val end = System.currentTimeMillis() + minutes * 60_000L
            while (System.currentTimeMillis() < end) {
                Thread.sleep(10_000)
                for ((name, id) in ids) {
                    val d = e.detail(id) ?: continue
                    val share = WebTorrentShare.of(d.peers.map { it.connection })
                    samples.getOrPut(name) { ArrayList() } += share.webTorrent to share.peers
                    wss[name] = d.trackers.count { isWebTorrentTracker(it.url) }
                }
            }
        } finally {
            e.close()
            root.deleteTree()
        }
        magnets.keys.map { name ->
            val l = samples[name].orEmpty()
            Row(
                round, variant, name, l.map { it.first }.average().takeIf { !it.isNaN() } ?: 0.0, l.maxOfOrNull { it.first } ?: 0,
                l.map { it.second }.average().takeIf { !it.isNaN() } ?: 0.0, wss[name] ?: 0,
            )
        }
    }

    private fun two(x: Double) = "%.2f".format(java.util.Locale.ROOT, x)

    /**
     * Keep or cut the catalogue's WSS trackers. A (without them) finds almost no browser peer, so a
     * relative gain alone means little: B must find browser peers on at least 2 of the 4 torrents
     * (mean over the rounds above 0) and, in all, at least 10 % more than A plus one peer.
     */
    data class Verdict(val totalA: Double, val totalB: Double, val torrentsWithB: Int, val torrents: Int) {
        val keep: Boolean get() = torrentsWithB >= 2 && totalB >= totalA * 1.1 + 1
    }

    companion object {
        fun verdict(rows: List<Row>): Verdict {
            fun perTorrent(v: String) = rows.filter { it.variant == v }.groupBy { it.torrent }.mapValues { (_, l) -> l.sumOf { it.meanRtc } / l.size }
            val a = perTorrent("A")
            val b = perTorrent("B")
            return Verdict(a.values.sum(), b.values.sum(), b.values.count { it > 0 }, (a.keys + b.keys).size)
        }
    }

    private fun table(rows: List<Row>, minutes: Int, rounds: Int): String {
        val v = verdict(rows)
        val a = v.totalA
        val b = v.totalB
        val gain = if (a > 0) "%+.0f %%".format(java.util.Locale.ROOT, (b - a) * 100 / a) else if (b > 0) "B seul en trouve" else "aucun"
        return buildString {
            appendLine("### Banc RS-28 (pairs WebTorrent des navigateurs, $minutes min par variante, $rounds tours)")
            appendLine()
            appendLine("| Tour | Variante | Torrent | Pairs WebRTC (moyenne) | Pairs WebRTC (max) | Pairs (moyenne) | Trackers WSS |")
            appendLine("| --- | --- | --- | --- | --- | --- | --- |")
            rows.forEach { r ->
                appendLine("| ${r.round} | ${r.variant} | ${r.torrent} | ${"%.1f".format(java.util.Locale.ROOT, r.meanRtc)} | ${r.maxRtc} | ${"%.1f".format(java.util.Locale.ROOT, r.meanPeers)} | ${r.wss} |")
            }
            appendLine()
            appendLine(
                "Pairs WebRTC, somme des moyennes par torrent : A (sans trackers WSS) = ${two(a)}, B (avec) = ${two(b)}, écart $gain ; " +
                    "B en trouve sur ${v.torrentsWithB} torrent(s) sur ${v.torrents}.",
            )
            appendLine("Seuil de garde : B trouve des pairs WebRTC sur au moins 2 des ${v.torrents} torrents et B ≥ A × 1,1 + 1 (seuil ${two(a * 1.1 + 1)}).")
            appendLine()
            appendLine(if (v.keep) "**Verdict : garder** les trackers WSS du catalogue." else "**Verdict : couper** les trackers WSS du catalogue (gain trop faible).")
        }
    }
}
