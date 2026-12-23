package fr.lillite.partage.ed2k

import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.dkf.jed2k.kad.KadTuning
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files

/**
 * Bench of the lot 3 eMule searches (RS-1 to RS-7, RS-34) on the real networks, run only by the
 * workflow mesures-sources.yml (MESURES=1, MESURES_BANC lot3): the usual tests never touch the
 * Internet. A is the search of before ([SearchTuning.BEFORE]), B every addition of lot 3 ([SearchTuning.ALL]).
 * Each variant gets the same 20 legal queries (free software, public domain, free licences), each
 * one through the servers (2 pages), Kad (1 page) and the UDP global search together, after
 * MESURES_CHAUFFE minutes (3 by default) so that Kad and the servers are up. A then B, B then A.
 * Distinct files found are counted, and what each addition brought alone ([SearchGains],
 * [KadTuning] counters). Kept only if B finds at least 10 % more distinct files.
 */
class MesuresRechercheEmuleTest {
    private val assets = File("../app/src/main/assets")

    data class Row(
        val variant: String,
        val files: Int,
        val server: Int,
        val kad: Int,
        val udp: Int,
        val gains: Map<String, Long>,
        val seconds: Long,
    )

    private fun query(e: Ed2kEngine, q: SearchQuery, server: MutableSet<String>, kad: MutableSet<String>, udp: MutableSet<String>) = runBlocking {
        val key = { h: SearchHit -> h.id?.key ?: h.link }
        val s = async {
            runCatching {
                val p = (e.serverSearch as PagedSearchSource).pager(q)
                if (p.next { server += key(it) }) p.next { server += key(it) }
            }
        }
        val k = async { runCatching { (e.kadSearch as PagedSearchSource).pager(q).next { kad += key(it) } } }
        val u = async { withTimeoutOrNull(60_000) { runCatching { e.globalSearch.search(q).collect { udp += key(it) } } } }
        s.await()
        k.await()
        u.await()
    }

    private fun run(after: Boolean, warmUp: Int): Row {
        val root = Files.createTempDirectory("mesure-recherche").toFile()
        val list = ServerList(File(root, "server.met"), { ServerMet.read(File(assets, "server.met").readBytes(), ServerOrigin.BUNDLED) })
        val tuning = if (after) SearchTuning.ALL else SearchTuning.BEFORE
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list,
            bundledNodes = { File(assets, "nodes.dat").readBytes() },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = true, portMapping = false),
            kadConfig = { KadConfig(harvest = HarvestConfig(kad = false, servers = false), search = tuning) },
        )
        val counters = listOf(KadTuning.moreAsked, KadTuning.directOutside, KadTuning.muteRetried)
        val before = counters.map { it.get() }
        try {
            list.ensureLoaded()
            e.start()
            Thread.sleep(warmUp * 60_000L)
            val server = HashSet<String>()
            val kad = HashSet<String>()
            val udp = HashSet<String>()
            val started = System.currentTimeMillis()
            QUERIES.forEach { q ->
                query(e, SearchQuery(q), server, kad, udp)
                // eMule's pace between two searches of one user (no burst on the servers or on Kad)
                Thread.sleep(GAP_MS)
            }
            val g = e.searchGains
            val after3 = counters.map { it.get() }.zip(before) { a, b -> a - b }
            return Row(
                if (after) "B (lot 3)" else "A (avant)",
                (server + kad + udp).size, server.size, kad.size, udp.size,
                linkedMapOf(
                    "RS-1 serveurs secondaires" to g.secondaryServers.get(),
                    "RS-2 autres mots" to g.otherWords.get(),
                    "RS-6 autres graphies" to g.otherSpellings.get(),
                    "RS-5 réponses tardives" to g.lateAnswers.get(),
                    "RS-7 serveurs du second envoi" to g.udpSecondSend.get(),
                    "RS-3 demandes de contacts" to after3[0],
                    "RS-4 nœuds lointains évités" to after3[1],
                    "RS-34 nœuds muets relancés" to after3[2],
                ),
                (System.currentTimeMillis() - started) / 1000,
            )
        } finally {
            e.close()
            root.deleteRecursively()
        }
    }

    @Test fun ed2kSearches() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 3 non demandé", (System.getenv("MESURES_BANC") ?: "tout").let { it == "tout" || it == "lot3" })
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4)
        val warmUp = (System.getenv("MESURES_CHAUFFE")?.toIntOrNull() ?: 3).coerceIn(0, 15)
        val rows = ArrayList<Row>()
        repeat(rounds) { r -> (if (r % 2 == 0) listOf(false, true) else listOf(true, false)).forEach { rows += run(it, warmUp) } }
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs-recherche-emule.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { r ->
            val gains = r.gains.entries.joinToString(",") { (k, v) -> "\"$k\":$v" }
            """  {"variante":"${r.variant}","fichiers":${r.files},"serveurs":${r.server},"kad":${r.kad},"udp":${r.udp},"secondes":${r.seconds},"apports":{$gains}}"""
        })
        val table = table(rows, rounds)
        File(out, "rs-recherche-emule.md").writeText(table)
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun table(rows: List<Row>, rounds: Int) = buildString {
        appendLine("### Banc RS lot 3 (recherches eMule, vrais réseaux, ${QUERIES.size} recherches par variante, $rounds tours)")
        appendLine()
        appendLine("| Variante | Fichiers distincts | Serveurs (TCP) | Kad | Serveurs (UDP) | Durée (s) |")
        appendLine("| --- | --- | --- | --- | --- | --- |")
        rows.forEach { r -> appendLine("| ${r.variant} | ${r.files} | ${r.server} | ${r.kad} | ${r.udp} | ${r.seconds} |") }
        appendLine()
        appendLine("| Variante | " + rows.first().gains.keys.joinToString(" | ") + " |")
        appendLine("| --- |" + " --- |".repeat(rows.first().gains.size))
        rows.forEach { r -> appendLine("| ${r.variant} | " + r.gains.values.joinToString(" | ") + " |") }
        fun med(v: String) = rows.filter { it.variant.startsWith(v) }.map { it.files }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val a = med("A")
        val b = med("B")
        appendLine()
        appendLine("Médiane des fichiers distincts : A = $a, B = $b, gain = ${if (a > 0) "${(b - a) * 100 / a} %" else "n.c. (A = 0)"} (seuil de garde : 10 %).")
    }

    companion object {
        /** Legal content only: free software, public domain works, free licences. */
        val QUERIES = listOf(
            "ubuntu", "debian", "linux iso", "libreoffice", "gimp", "blender", "big buck bunny", "sintel",
            "elephants dream", "tears of steel", "librivox", "gutenberg", "creative commons", "domaine public",
            "musique libre", "été", "noël", "opéra", "nasa", "wikipedia",
        )
        private const val GAP_MS = 15_000L
    }
}
