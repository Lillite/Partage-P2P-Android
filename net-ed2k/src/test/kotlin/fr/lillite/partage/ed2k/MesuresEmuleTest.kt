package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files

/**
 * RS-83: bench of the eMule side of the live feed on the real networks, run only by the workflow
 * mesures-sources.yml (MESURES=1, MESURES_BANC lot15): the usual tests never touch the Internet.
 * A is the feed before lot 15 (only what other clients publish at our Kad node); B adds the harvest
 * (Kad keyword searches every 20 s, servers once a minute and UDP every 3 min, unnamed sources named
 * by their notes). Same bundled server list and nodes.dat, A then B, B then A, so that the hour of
 * the day weighs the same on both. Kept only if B brings at least 10 % more distinct files.
 * With MESURES_VARIANTES=kad (RS-74): S (servers only) against B, each after MESURES_CHAUFFE minutes
 * (3 by default) of Kad alone, so that the routing table is full before the clock starts: the Kad
 * harvest is kept only if B brings at least 10 % more distinct files than S. S has no Kad harvest at
 * all, so B against S measures the Kad keyword searches and the naming by notes together (RS-74, RS-78).
 * With MESURES_VARIANTES=lot19b (RS-139, RS-140): R (the server harvest of RS-76: one word for every
 * server, the list of RS-74 in its order) against V (a word for each server, the productive words
 * sooner), Kad harvest off in both; V is kept only with at least 10 % more distinct files than R.
 * The bench has no BitTorrent engine nor Flux: the words of their names (RS-139) are not measured here.
 * With MESURES_VARIANTES=lot19d (RS-146): P (one page of answers a word) against M (the next pages
 * while the server has more, up to 4), RS-139, RS-140 and the Kad harvest off in both; M is kept only
 * with at least 10 % more distinct files than P.
 * The variants A, B and S keep RS-139 and RS-140 off, so that they stay comparable with the runs before.
 */
class MesuresEmuleTest {
    private val assets = File("../app/src/main/assets")

    @Volatile private var warming = false

    data class Row(
        val variant: String,
        val minutes: Int,
        val files: Int,
        val published: Long,
        val kadFiles: Long,
        val serverFiles: Long,
        val named: Long,
        val server: Boolean,
        val kadOpen: Boolean,
        /** Kad diagnostics: harvest searches made and contacts in the routing table at the end. */
        val kadSearches: Long = 0,
        val kadContacts: Int = 0,
    )

    private fun run(harvest: Boolean, minutes: Int, kadHarvest: Boolean = harvest, warmUp: Int = 0, lot19b: Boolean? = null, more: Boolean? = null): Row {
        val root = Files.createTempDirectory("mesure-emule").toFile()
        val list = ServerList(File(root, "server.met"), { ServerMet.read(File(assets, "server.met").readBytes(), ServerOrigin.BUNDLED) })
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list,
            bundledNodes = { File(assets, "nodes.dat").readBytes() },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = true, portMapping = false),
            kadConfig = {
                KadConfig(
                    harvest = HarvestConfig(
                        kad = kadHarvest, servers = harvest, held = warming,
                        variedWords = lot19b ?: false, serverRound = lot19b ?: false,
                        // RS-146: off but in its own A/B (lot19d)
                        serverMore = more ?: false,
                    ),
                )
            },
        )
        warming = warmUp > 0
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val key = { h: fr.lillite.partage.core.SearchHit -> h.id?.key ?: h.link }
        e.onKadPublished = { seen += key(it) }
        e.onKadSeen = { seen += key(it) }
        e.onServerSeen = { seen += key(it) }
        try {
            list.ensureLoaded()
            e.start()
            var publishedBefore = 0L
            if (warmUp > 0) {
                // the Kad table fills up first; what came meanwhile is not counted
                Thread.sleep(warmUp * 60_000L)
                seen.clear()
                publishedBefore = e.harvest.status().publishedLastHour
                warming = false
            }
            Thread.sleep(minutes * 60_000L)
            val s = e.harvest.status()
            return Row(
                variantOf(harvest, kadHarvest, lot19b, more),
                minutes, seen.size, s.publishedLastHour - publishedBefore, s.kadFiles, s.serverFiles,
                s.unnamedNamed, e.state.value.server != null, e.kadOpenForPublishes,
                s.kadSearches, e.state.value.kad?.contacts ?: 0,
            )
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    @Test fun ed2kLiveFeed() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc du lot 15 non demandé", (System.getenv("MESURES_BANC") ?: "tout").let { it == "tout" || it == "lot15" })
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val rounds = (System.getenv("MESURES_TOURS")?.toIntOrNull() ?: 2).coerceIn(1, 4)
        val rows = rowsOf(minutes, rounds)
        val out = File("build/mesures").apply { mkdirs() }
        File(out, "rs-emule.json").writeText(rows.joinToString(",\n", "[\n", "\n]\n") { r ->
            """  {"variante":"${r.variant}","minutes":${r.minutes},"fichiers":${r.files},"publiesChezNous":${r.published},""" +
                """"moissonKad":${r.kadFiles},"moissonServeurs":${r.serverFiles},"nommes":${r.named},"serveur":${r.server},"kadOuvert":${r.kadOpen},"recherchesKad":${r.kadSearches},"contactsKad":${r.kadContacts}}"""
        })
        val table = table(rows, minutes, rounds)
        File(out, "rs-emule.md").writeText(table)
        println(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    /** The variants of MESURES_VARIANTES, A then B, then B then A (the hour of the day weighs the same). */
    private fun rowsOf(minutes: Int, rounds: Int): List<Row> {
        val rows = ArrayList<Row>()
        val order = { r: Int -> if (r % 2 == 0) listOf(false, true) else listOf(true, false) }
        when (System.getenv("MESURES_VARIANTES")) {
            "lot19b" -> repeat(rounds) { r -> order(r).forEach { rows += run(true, minutes, kadHarvest = false, lot19b = it) } }

            "lot19d" -> repeat(rounds) { r -> order(r).forEach { rows += run(true, minutes, kadHarvest = false, more = it) } }

            "kad" -> {
                val warmUp = (System.getenv("MESURES_CHAUFFE")?.toIntOrNull() ?: 3).coerceIn(0, 15)
                repeat(rounds) { r -> order(r).forEach { rows += run(true, minutes, kadHarvest = it, warmUp = warmUp) } }
            }

            else -> repeat(rounds) { r -> order(r).forEach { rows += run(it, minutes) } }
        }
        return rows
    }

    private fun table(rows: List<Row>, minutes: Int, rounds: Int) = buildString {
        appendLine("### Banc RS lot 15 (Flux eMule, vrais réseaux, $minutes min par variante, $rounds tours)")
        appendLine()
        appendLine("| Variante | Fichiers distincts | Par heure | Publiés chez nous | Moisson Kad | Moisson serveurs | Nommés par les notes | Serveur connecté | Kad ouvert | Recherches Kad | Contacts Kad |")
        appendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |")
        rows.forEach { r ->
            val yes = { b: Boolean -> if (b) "oui" else "non" }
            appendLine("| ${r.variant} | ${r.files} | ${r.files * 60 / r.minutes} | ${r.published} | ${r.kadFiles} | ${r.serverFiles} | ${r.named} | ${yes(r.server)} | ${yes(r.kadOpen)} | ${r.kadSearches} | ${r.kadContacts} |")
        }
        fun med(v: String) = rows.filter { it.variant.startsWith(v) }.map { it.files }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val ref = when {
            rows.any { it.variant.startsWith("P") } -> "P"
            rows.any { it.variant.startsWith("R") } -> "R"
            rows.any { it.variant.startsWith("S") } -> "S"
            else -> "A"
        }
        val top = when (ref) {
            "P" -> "M"
            "R" -> "V"
            else -> "B"
        }
        val a = med(ref)
        val b = med(top)
        appendLine()
        appendLine("Médiane des fichiers distincts : $ref = $a, $top = $b, gain = ${if (a > 0) "${(b - a) * 100 / a} %" else "n.c. ($ref = 0)"} (seuil de garde : 10 %).")
    }
}

/** The name of a variant of [MesuresEmuleTest] from what it turns on. */
private fun variantOf(harvest: Boolean, kadHarvest: Boolean, lot19b: Boolean?, more: Boolean?): String = when {
    more != null -> if (more) "M (pages suivantes)" else "P (une page)"
    lot19b != null -> if (lot19b) "V (un mot par serveur)" else "R (un mot pour tous)"
    !harvest -> "A (avant)"
    kadHarvest -> "B (moisson)"
    else -> "S (serveurs seuls)"
}
