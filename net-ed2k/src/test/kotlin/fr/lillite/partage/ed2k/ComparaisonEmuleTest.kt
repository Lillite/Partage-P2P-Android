package fr.lillite.partage.ed2k

import fr.lillite.partage.core.MeasureLog
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * VT-M5: eMule under Wine (eMuleAI, from that project's own Docker image), with its usual
 * settings, against the sources of [BancVitesseEmuleTest], which greet it as a real eMule and, like one, never send a
 * block twice over a connection ([Envoi.named]). Only with BANCS_COMPARAISON=1 and
 * EMULEAI_IMAGE (performances.yml, on Mondays). Nothing is refused here: the gaps are published.
 *
 * The container shares no folder with this machine: its settings are copied in, and what Wine writes
 * (with a link to the root of the disk) stays in the container and goes with it.
 */
class ComparaisonEmuleTest {
    private val image = System.getenv("EMULEAI_IMAGE").orEmpty()

    @Test fun sameSources() {
        assumeTrue("Comparaison : BANCS_COMPARAISON=1 et EMULEAI_IMAGE", System.getenv("BANCS_COMPARAISON") == "1" && image.isNotEmpty())
        clean()
        // eMule throws away the private addresses of a link: this public one only exists on this machine, without a way out
        docker("network", "create", "--internal", "--subnet", "$NET.0/24", "--gateway", HOST, NAME)
        val missed = mutableListOf<String>()
        var secondChances = 2
        var unfinished = 0
        try {
            // eMule has no such buffers
            for ((name, c) in CasEmule.ALL - "petits_tampons") {
                // eMule does not work today: the robot has other things to do
                if (missed.size + unfinished >= 2) {
                    missed += "$name : pas essayé"
                    continue
                }
                runCatching {
                    // seen once: everything sent, the file never finished; two second chances in all, for the time it takes
                    val first = once(c)
                    if (first.whole || secondChances-- <= 0) first else runCatching { once(c) }.getOrDefault(first).also { if (it.whole) MeasureLog.note("vt_em_${name}_essais" to 2.0) }
                }.onFailure { missed += "$name : ${it.message}" }.onSuccess { r ->
                    println("COMPARAISON eMule $name : $r")
                    if (r.useful > 0 && !r.whole) unfinished++
                    if (r.useful == 0) missed += "$name : rien reçu" else MeasureLog.note((if (r.whole) "vt_em_${name}_moyenne_mio_s" else "vt_em_${name}_incomplet_mio_s") to r.mean)
                }
            }
        } finally {
            clean()
        }
        assertEquals("cas non mesurés", emptyList<String>(), missed)
    }

    /** A new eMule for each case: two of them share the same file, which it would take as already there. */
    private fun once(c: CasEmule): ResultatEmule {
        val f = c.content()
        val sources = c.start(HOST, f, named = true)
        val server = FakeEd2kServer("banc", bind = InetAddress.getByName(HOST), plainSources = true, sources = { sources.map { InetAddress.getByName(it.host).address to it.port } })
        try {
            docker("create", "--name", NAME, "--network", NAME, "-e", "DISPLAY_MODE=novnc", image)
            settings(server.port)
            docker("start", NAME)
            // eMule only asks its sources once connected
            wait("eMule connecté", 180) { server.logins.get() > 0 }
            wait("fichier ajouté", 120) {
                docker("exec", "-u", "emuleai", "-e", "DISPLAY=:0", NAME, "timeout", "20", "wine", "/opt/emuleai/eMuleAI.exe", f.link(sources), check = false)
                // given again only if nothing was asked: eMule would note each link
                (1..40).any {
                    Thread.sleep(250)
                    sources.any { it.firstAsked != 0L }
                }
            }
            return follow(f, sources)
        } finally {
            docker("rm", "-f", "-v", NAME, check = false)
            server.close()
            sources.forEach { it.close() }
        }
    }

    /** Until the file is whole in eMule's folder, or nothing has come for a minute. */
    private fun follow(f: ContenuFactice, sources: List<FausseSource>): ResultatEmule {
        fun received() = docker("exec", NAME, "stat", "-c", "%s", "/data/Incoming/debit.bin", check = false) == "${f.data.size}"
        val all = (f.data.size + BLOCK - 1) / BLOCK
        var done = 0
        var moved = System.nanoTime()
        while (System.nanoTime() - moved < 60_000_000_000) {
            val now = sources.flatMap { it.sent }.toSet().size
            if (now > done) moved = System.nanoTime()
            done = now
            if (done >= all && received()) return ResultatEmule.of(f, sources, whole = true)
            Thread.sleep(250)
        }
        println("COMPARAISON eMule : fichier jamais fini, « ${docker("exec", NAME, "ls", "-l", "/data/Incoming", "/data/Temp", check = false)} »")
        return ResultatEmule.of(f, sources, whole = false)
    }

    /** Its own default files, with what keeps it on the test network and away from its first-run questions. */
    private fun settings(serverPort: Int) {
        val root = Files.createTempDirectory("comparaison-emule").toFile()
        try {
            docker("cp", "$NAME:/opt/emuleai/config", root.path)
            File(root, "config/preferences.ini").writeText(
                """
                [eMule]
                AppVersion=1.6.0
                Nick=banc
                RandomizePortsOnStartup=0
                IncomingDir=Z:\data\Incoming
                TempDir=Z:\data\Temp
                MigrationWizardHandled=1
                MigrationWizardRunOnNextStart=0
                Autoconnect=1
                Reconnect=1
                NetworkKademlia=0
                NetworkED2K=1
                FilterBadIPs=0
                CheckDiskspace=0
                ConnectionChecker=0
                BindAddr=$EMULE
                [UPnP]
                EnableUPnP=0
                [eMuleAI]
                ConnectionChecker=0
                """.trimIndent().replace("\n", "\r\n") + "\r\n",
            )
            File(root, "config/server.met").writeBytes(ServerMet.write(listOf(ServerEntry("banc", HOST, serverPort))))
            // the program runs under another account in there
            Files.walk(File(root, "config").toPath()).use { all ->
                all.filter { !Files.isSymbolicLink(it) }.map { it.toFile() }.forEach {
                    it.setReadable(true, false)
                    it.setWritable(true, false)
                    if (it.isDirectory) it.setExecutable(true, false)
                }
            }
            docker("cp", File(root, "config").path, "$NAME:/data/")
        } finally {
            root.deleteTree()
        }
    }

    private fun clean() {
        docker("rm", "-f", "-v", NAME, check = false)
        docker("network", "rm", NAME, check = false)
    }

    private fun wait(what: String, seconds: Int, ok: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!ok()) {
            check(System.nanoTime() < end) { "$what : délai dépassé\n${docker("logs", "--tail", "40", NAME, check = false)}" }
            Thread.sleep(500)
        }
    }

    private fun docker(vararg args: String, check: Boolean = true): String {
        val said = File.createTempFile("docker", ".txt")
        try {
            val p = ProcessBuilder(listOf("docker") + args).redirectErrorStream(true).redirectOutput(said).start()
            val over = p.waitFor(120, TimeUnit.SECONDS)
            if (!over) p.destroyForcibly()
            if (check) check(over && p.exitValue() == 0) { "docker ${args.joinToString(" ")} : ${said.readText()}" }
            return said.readText().trim()
        } finally {
            said.delete()
        }
    }

    private companion object {
        const val NAME = "partage-banc-emule"
        const val NET = "11.13.0"
        const val HOST = "$NET.1"
        const val EMULE = "$NET.2"
        const val BLOCK = org.dkf.jed2k.Constants.BLOCK_SIZE_INT
    }
}
