package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.MeasureLog
import fr.lillite.partage.core.files.deleteTree
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.nio.file.Files

/**
 * VT-M5: qBittorrent, with its own default settings, against the very swarms of [BancVitesseTest]. Only
 * with BANCS_COMPARAISON=1 (performances.yml, on Mondays), where the program is installed. Nothing is
 * refused here: the gaps are published, and one against the app becomes a line of the plan.
 */
class ComparaisonQbittorrentTest {
    @Test fun sameSwarms() {
        assumeTrue("Comparaison : BANCS_COMPARAISON=1", System.getenv("BANCS_COMPARAISON") == "1")
        for ((name, how) in BancVitesseTest.SWARMS) {
            val speed = Essaim(how.first, how.second).use { swarm -> download(swarm) }
            println("COMPARAISON qBittorrent $name : $speed")
            assertTrue("$name : rien reçu", speed.steady > 0.1)
            // not finished in time: said so, apart from the real figures
            if (speed.finished) MeasureLog.note("vt_qb_${name}_mio_s" to speed.steady, "vt_qb_${name}_moyenne_mio_s" to speed.mean) else MeasureLog.note("vt_qb_${name}_incomplet_mio_s" to speed.mean)
        }
    }

    private fun download(swarm: Essaim): Vitesse {
        val root = Files.createTempDirectory("qbittorrent").toFile()
        val port = TestPorts.free()
        File(root, "qBittorrent/config").mkdirs()
        // its defaults, apart from what would look for peers elsewhere
        File(root, "qBittorrent/config/qBittorrent.conf").writeText(
            """
            [BitTorrent]
            Session\DHTEnabled=false
            Session\LSDEnabled=false
            Session\PeXEnabled=false
            Session\Port=${TestPorts.free()}
            Session\DefaultSavePath=$root/recus

            [LegalNotice]
            Accepted=true

            [Network]
            PortForwardingEnabled=false

            [Preferences]
            WebUI\Address=127.0.0.1
            WebUI\LocalHostAuth=false
            WebUI\Port=$port
            """.trimIndent(),
        )
        val torrent = File(root, "banc.torrent").apply { writeBytes(swarm.torrent) }
        val said = File(root, "sortie.txt")
        val program = ProcessBuilder("qbittorrent-nox", "--profile=$root", "--webui-port=$port").redirectErrorStream(true).redirectOutput(said).start()
        try {
            waitForIt(program, port, said)
            post(port, torrent)
            return Suivi(swarm.mebibytes).follow(180) {
                val t = Json.parseToJsonElement(get(port, "torrents/info")).jsonArray.firstOrNull()?.jsonObject
                fun of(key: String) = t?.get(key)?.jsonPrimitive?.double ?: 0.0
                // « progress » is rounded: what is left tells the end
                val done = t != null && of("amount_left") == 0.0 && of("completed") > 0
                of("dlspeed") / Essaim.MIB to if (done) 1.0 else of("progress").coerceAtMost(0.999)
            }
        } finally {
            program.destroy()
            if (!program.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) program.destroyForcibly().waitFor()
            // a link to a folder would be followed: qBittorrent makes none, checked before
            check(Files.walk(root.toPath()).use { all -> all.noneMatch { Files.isSymbolicLink(it) && Files.isDirectory(it) } }) { "Lien vers un dossier dans $root" }
            root.deleteTree()
        }
    }

    private fun waitForIt(program: Process, port: Int, said: File) {
        val end = System.nanoTime() + 30_000_000_000
        while (runCatching { get(port, "app/version") }.isFailure) {
            check(program.isAlive && System.nanoTime() < end) { "qBittorrent n'a pas démarré : ${said.readText()}" }
            Thread.sleep(100)
        }
    }

    private fun open(port: Int, path: String) =
        (URI("http://127.0.0.1:$port/api/v2/$path").toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 10_000
        }

    private fun get(port: Int, path: String): String = open(port, path).inputStream.use { it.readBytes().decodeToString() }

    private fun post(port: Int, torrent: File) {
        val mark = "----banc"
        val c = open(port, "torrents/add").apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$mark")
        }
        c.outputStream.use {
            fun line(s: String) = it.write("$s\r\n".toByteArray())
            line("--$mark")
            line("""Content-Disposition: form-data; name="torrents"; filename="banc.torrent"""")
            line("Content-Type: application/x-bittorrent")
            line("")
            it.write(torrent.readBytes())
            line("")
            line("--$mark--")
        }
        check(c.responseCode == 200) { "Torrent refusé : ${c.responseCode}" }
    }
}
