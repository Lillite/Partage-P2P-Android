package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files

/**
 * Dashboard of the single plan, eMule side, on the real networks (mesures-sources.yml, MESURES=1,
 * MESURES_BANC=tableau): the files and the twenty searches of config/mesures-fixes.txt, the same before
 * and after each step, with the default settings. Files each network finds and finds alone; sources found,
 * reached, and told by one origin only (BD-13); memory and processor. While no file is chosen yet, the
 * most shared legal ones found are proposed, with their links.
 *
 * GitHub's machines cannot be reached from outside: this is the app behind closed ports (LowID).
 */
class MesuresTableauEmuleTest {
    private val assets = File("../app/src/main/assets")

    /** Files found by each network, all searches together. */
    private class Found {
        val byNetwork = linkedMapOf<String, MutableSet<String>>("serveurs" to HashSet(), "kad" to HashSet(), "udp" to HashSet())
        val hits = HashMap<String, SearchHit>()
        val perSearch = LinkedHashMap<String, Int>()

        @Synchronized fun add(network: String, h: SearchHit) {
            val key = h.id?.key ?: h.link
            byNetwork.getValue(network) += key
            if ((hits[key]?.sources ?: -1) < h.sources) hits[key] = h
        }

        fun alone(network: String): Int = byNetwork.getValue(network).count { k -> byNetwork.none { (n, l) -> n != network && k in l } }
    }

    /** A link that no longer reads would only be seen on the real networks, minutes into the run. */
    @Test fun fixedListIsReadable() {
        val links = MesuresFixes.links()
        assertEquals(10, links.size)
        assertEquals(10, links.mapNotNull { Links.parse(it) }.distinct().size)
        assertEquals(20, MesuresFixes.searches().distinct().size)
    }

    @Test fun dashboard() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc « tableau » non demandé", System.getenv("MESURES_BANC") == "tableau")
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 20).coerceIn(2, 60)
        val root = Files.createTempDirectory("mesure-tableau").toFile()
        val list = ServerList(File(root, "server.met"), { ServerMet.read(File(assets, "server.met").readBytes(), ServerOrigin.BUNDLED) })
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list,
            bundledNodes = { File(assets, "nodes.dat").readBytes() },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = true, portMapping = false),
        )
        try {
            list.ensureLoaded()
            e.start()
            val links = MesuresFixes.links()
            links.forEach { l -> runBlocking { e.add(checkNotNull(Links.parse(l)) { l }) } }
            val watched = if (links.isEmpty()) 3 else minutes
            val sources = watch(e, watched)
            val memory = MesuresFixes.memoryMb()
            val cpu = MesuresFixes.cpuSeconds()
            val kad = e.state.value.kad
            val found = Found()
            MesuresFixes.searches().forEach { search(e, it, found) }
            val state = "Mémoire : $memory Mo ; processeur : $cpu s en $watched min ; Kad : ${kad?.contacts ?: 0} contacts, ${if (kad?.firewalled == false) "ouvert" else "fermé"} ; état : ${e.status.value}\n"
            val table = table(found, sources, watched) + state + if (links.isEmpty()) proposed(found) else ""
            MesuresFixes.note("ed2k_kad_contacts" to (kad?.contacts ?: 0))
            if (links.isNotEmpty()) note(found, sources, memory, cpu)
            println(table)
            File("build/mesures/tableau-emule.md").writeText(table)
            System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
        } finally {
            e.close()
            root.deleteTree()
        }
    }

    /** Every source seen in [minutes], by file name then address: a finished or dropped one still counts. */
    private fun watch(e: Ed2kEngine, minutes: Int): Map<String, Map<String, SourceInfo>> {
        val seen = LinkedHashMap<String, MutableMap<String, SourceInfo>>()
        val end = System.currentTimeMillis() + minutes * 60_000L
        while (System.currentTimeMillis() < end) {
            Thread.sleep(10_000)
            for (d in e.downloads.value) {
                val his = seen.getOrPut(d.name) { HashMap() }
                for (s in e.sources(d.id)) his.merge("${s.address}:${s.port}", s) { a, b -> b.copy(origins = (a.origins + b.origins).distinct(), reached = a.reached || b.reached) }
            }
        }
        return seen
    }

    private fun search(e: Ed2kEngine, words: String, found: Found) {
        val q = SearchQuery(words)
        val before = found.hits.size
        runBlocking {
            val s = async {
                runCatching {
                    val p = (e.serverSearch as PagedSearchSource).pager(q)
                    if (p.next { found.add("serveurs", it) }) p.next { found.add("serveurs", it) }
                }
            }
            val k = async { runCatching { (e.kadSearch as PagedSearchSource).pager(q).next { found.add("kad", it) } } }
            val u = async { withTimeoutOrNull(60_000) { runCatching { e.globalSearch.search(q).collect { found.add("udp", it) } } } }
            listOf(s, k, u).forEach { it.await() }
        }
        found.perSearch[words] = found.hits.size - before
        // the pace of one user: no burst on the servers or on Kad
        Thread.sleep(15_000)
    }

    private fun note(found: Found, sources: Map<String, Map<String, SourceInfo>>, memory: Long, cpu: Long) {
        val all = sources.values.flatMap { it.values }
        MesuresFixes.note(
            "ed2k_sources_trouvees" to all.size, "ed2k_sources_jointes" to all.count { it.reached },
            "ed2k_recherche_fichiers" to found.hits.size, "ed2k_memoire_mo" to memory, "ed2k_processeur_s" to cpu,
            *found.byNetwork.keys.map { "ed2k_recherche_seul_$it" to found.alone(it) }.toTypedArray(),
            *SourceTally.of(all).map { "ed2k_seul_${it.origin.name.lowercase()}" to it.alone }.toTypedArray(),
        )
    }

    private fun table(found: Found, sources: Map<String, Map<String, SourceInfo>>, minutes: Int) = buildString {
        appendLine("### Tableau de bord eMule (${sources.size} fichiers fixes, $minutes min)")
        appendLine()
        appendLine("| Fichier | Sources trouvées | Jointes |")
        appendLine("| --- | --- | --- |")
        sources.forEach { (name, l) -> appendLine("| ${name.replace('|', '/')} | ${l.size} | ${l.values.count { it.reached }} |") }
        appendLine()
        appendLine("| Origine | Trouvées | Jointes | Trouvées par elle seule | Jointes par elle seule |")
        appendLine("| --- | --- | --- | --- | --- |")
        SourceTally.of(sources.values.flatMap { it.values }).forEach { t -> appendLine("| ${t.origin.label} | ${t.found} | ${t.reached} | ${t.alone} | ${t.aloneReached} |") }
        appendLine()
        appendLine("| Recherches (${found.perSearch.size}) | Fichiers trouvés | Par lui seul |")
        appendLine("| --- | --- | --- |")
        found.byNetwork.forEach { (n, l) -> appendLine("| $n | ${l.size} | ${found.alone(n)} |") }
        appendLine("| ensemble | ${found.hits.size} | |")
        appendLine()
        appendLine("Nouveaux fichiers par recherche : " + found.perSearch.entries.joinToString { "${it.key} ${it.value}" })
    }

    private fun proposed(found: Found) = buildString {
        appendLine()
        appendLine("Fichiers légaux les plus partagés, pour config/mesures-fixes.txt :")
        appendLine()
        // hashes starting with ed2b01 are torrents published on eMule: many sources told, none on eMule
        found.hits.values.filter { h -> LEGAL.containsMatchIn(h.title) && "|ed2b01" !in h.link.lowercase() }.sortedByDescending { it.sources }.take(60).forEach { appendLine("- ${it.sources} sources, ${it.size} octets, `${it.link}`") }
    }

    private companion object {
        val LEGAL = Regex("ubuntu|debian|fedora|knoppix|linux.*iso|libre.?office|open.?office|gimp|blender|big.?buck|sintel|elephants?.?dream|tears.of.steel|librivox|gutenberg|emule.*(0\\.[45]|install)|wikipedia", RegexOption.IGNORE_CASE)
    }
}
