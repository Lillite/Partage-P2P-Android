package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files

/**
 * SV-41, on the real servers (mesures-sources.yml, MESURES=1, MESURES_BANC=serveurs): the same files with
 * 3, 10, then all the servers beside the main one. Servers that took us in, refusals, links cut, sources
 * told by servers, memory, processor and traffic. Kad is off: only what servers bring is compared. The
 * downloads are held to 1 KiB/s, so that the traffic counted is the one of the servers and of the queues.
 */
class MesuresServeursTest {
    private val assets = File("../app/src/main/assets")

    private class Arm(val name: String) {
        val joined = HashMap<String, Long>()
        val together = ArrayList<Int>()
        var cuts = 0
        val sources = HashMap<String, SourceInfo>()
        var rests: List<ServerRest> = emptyList()
        var messages: List<String> = emptyList()
        var known = 0
        var memory = 0L
        var cpu = 0L
        var bytes = 0L

        fun saw(key: String, s: SourceInfo) {
            sources.merge(key, s) { a, b -> b.copy(origins = (a.origins + b.origins).distinct(), reached = a.reached || b.reached) }
        }
    }

    @Test fun threeTenThenAll() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        assumeTrue("banc « serveurs » non demandé", System.getenv("MESURES_BANC") == "serveurs")
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 20).coerceIn(2, 60)
        val arms = listOf("3" to 3, "10" to 10, "tous" to ServerPolicy.ALL_SERVERS).map { (name, n) -> measure(name, n, minutes) }
        val table = table(arms, minutes)
        println(table)
        File("build/mesures").mkdirs()
        File("build/mesures/serveurs.md").writeText(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun measure(name: String, secondary: Int, minutes: Int): Arm {
        val root = Files.createTempDirectory("mesure-serveurs").toFile()
        val list = ServerList(File(root, "server.met"), { ServerMet.read(File(assets, "server.met").readBytes(), ServerOrigin.BUNDLED) })
        val arm = Arm(name)
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = secondary) }, rateConfig = { RateConfig(downLimit = 1_024) },
        )
        try {
            list.ensureLoaded()
            val cpu0 = MesuresFixes.cpuSeconds()
            val bytes0 = traffic()
            e.start()
            MesuresFixes.links().forEach { l -> runBlocking { e.add(checkNotNull(Links.parse(l)) { l }) } }
            var before = emptySet<String>()
            val end = System.currentTimeMillis() + minutes * 60_000L
            while (System.currentTimeMillis() < end) {
                Thread.sleep(5_000)
                val st = e.state.value
                val now = (listOfNotNull(st.server) + st.secondary).map { it.server.id }.toSet()
                now.forEach { arm.joined.merge(it, 5L, Long::plus) }
                arm.cuts += (before - now).size
                arm.together += now.size
                before = now
                e.downloads.value.forEach { d -> e.sources(d.id).forEach { arm.saw("${d.id} ${it.address}:${it.port}", it) } }
            }
            arm.rests = e.state.value.restingServers
            arm.messages = e.serverMessages
            arm.known = list.candidates().size
            arm.memory = MesuresFixes.memoryMb()
            arm.cpu = MesuresFixes.cpuSeconds() - cpu0
            arm.bytes = traffic() - bytes0
        } finally {
            e.close()
            root.deleteTree()
        }
        return arm
    }

    /** Bytes in and out of the machine, its own loop left out. */
    private fun traffic(): Long = File("/proc/net/dev").readLines().drop(2).map { it.trim().split(Regex("[:\\s]+")) }
        .filter { it[0] != "lo" }.sumOf { it[1].toLong() + it[9].toLong() }

    private fun table(arms: List<Arm>, minutes: Int) = buildString {
        fun row(name: String, f: (Arm) -> Any) = appendLine("| $name | " + arms.joinToString(" | ") { f(it).toString() } + " |")
        appendLine("### Serveurs eMule en plus du principal (10 fichiers fixes, $minutes min chacun, Kad éteint)")
        appendLine()
        row("Serveurs demandés") { it.name }
        appendLine("| --- |" + " --- |".repeat(arms.size))
        row("Serveurs utilisables dans la liste") { it.known }
        row("Ont accepté la connexion") { it.joined.size }
        row("Connectés ensemble au plus") { it.together.maxOrNull() ?: 0 }
        row("Connectés ensemble à la fin") { it.together.lastOrNull() ?: 0 }
        row("Liens coupés") { it.cuts }
        row("Au repos (muets)") { a -> a.rests.count { it.kind == RefusalKind.SILENT } }
        row("Au repos (refus, coupure, bannissement)") { a -> a.rests.count { it.kind != RefusalKind.SILENT } }
        row("Sources trouvées") { it.sources.size }
        row("Sources jointes") { a -> a.sources.values.count { it.reached } }
        row("Sources des serveurs") { a -> SourceTally.of(a.sources.values.toList()).joinToString { "${it.origin.label} ${it.found}" } }
        row("Mémoire (Mo)") { it.memory }
        row("Processeur (s)") { it.cpu }
        row("Trafic (Kio)") { it.bytes / 1024 }
        appendLine()
        arms.forEach { a ->
            appendLine("Refus à ${a.name} : " + a.rests.joinToString { "${it.id} ${it.kind.name} ${it.said}".trim() }.ifEmpty { "aucun" })
            appendLine()
            appendLine("Messages à ${a.name} : " + a.messages.distinct().joinToString(" / ") { it.replace(Regex("\\s+"), " ").take(160) })
            appendLine()
        }
    }
}
