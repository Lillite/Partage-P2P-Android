package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Real exchange with aMule (the reference eD2k client on Linux), on 127.0.0.1 only.
 * Runs when `amuled` and `amulecmd` are installed (the CI installs them); skipped otherwise.
 * Each new layer of the engine (upload, credits, obfuscation…) adds its own case here.
 */
class AmuleInteropTest {
    private lateinit var root: File
    private var amule: Process? = null
    private var engine: Ed2kEngine? = null

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun have(cmd: String) = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, cmd).canExecute() }

    @Before fun setUp() {
        assumeTrue("aMule absent : test d'interopérabilité ignoré", have("amuled") && have("amulecmd"))
        root = Files.createTempDirectory("amule-interop").toFile()
    }

    @After fun tearDown() {
        runCatching { engine?.close() }
        amule?.let { p ->
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        if (::root.isInitialized) root.deleteRecursively()
    }

    /** Starts amuled sharing [shared]; returns its TCP port and the EC port used by amulecmd. */
    private fun startAmule(shared: File): Pair<Int, Int> {
        val cfg = File(root, "amule").apply { mkdirs() }
        val tmp = File(root, "amule-tmp").apply { mkdirs() }
        val tcp = freePort()
        val ec = freePort()
        val password = MessageDigest.getInstance("MD5").digest(EC_PASSWORD.toByteArray()).joinToString("") { "%02x".format(it) }
        File(cfg, "amule.conf").writeText(
            """
            [eMule]
            Nick=interop
            Port=$tcp
            UDPPort=${freePort()}
            UDPEnable=1
            Autoconnect=0
            Reconnect=0
            ConnectToED2K=0
            ConnectToKad=0
            TempDir=${tmp.absolutePath}
            IncomingDir=${shared.absolutePath}
            FilterLanIPs=0
            IPFilterClients=0
            IPFilterServers=0
            ParanoidFiltering=0
            IPFilterAutoLoad=0
            UPnPEnabled=0
            MaxUpload=100000
            MaxDownload=0
            UploadCapacity=100000
            DownloadCapacity=100000
            SlotAllocation=100000
            AddServersFromServer=0
            AddServersFromClient=0
            [ExternalConnect]
            AcceptExternalConnections=1
            ECAddress=127.0.0.1
            ECPort=$ec
            ECPassword=$password
            [WebServer]
            Enabled=0
            """.trimIndent() + "\n",
        )
        amule = ProcessBuilder("amuled", "-c", cfg.absolutePath, "-o")
            .redirectErrorStream(true)
            .redirectOutput(File(root, "amuled.log"))
            .start()
        return tcp to ec
    }

    /** Asks aMule (through amulecmd) for the hash of a shared file; waits for hashing to finish. */
    private fun sharedHash(ec: Int, name: String, timeoutMs: Long = 60_000): String {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val p = ProcessBuilder("amulecmd", "-h", "127.0.0.1", "-p", ec.toString(), "-P", EC_PASSWORD, "-c", "show shared")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor(20, TimeUnit.SECONDS)
            Regex("""([0-9A-Fa-f]{32})\s+\S*${Regex.escape(name)}""").find(out)?.let { return it.groupValues[1].lowercase() }
            Thread.sleep(1_000)
        }
        error("aMule n'a pas partagé $name à temps :\n" + amuleLog())
    }

    /** aMule's own log (its config folder), the place where it says why it refused a client. */
    private fun amuleLog(): String = runCatching { File(root, "amule/logfile").readText().takeLast(4_000) }.getOrDefault("(pas de journal aMule)")

    @Test fun downloadsAMultiPartFileFromAmule() = runBlocking {
        val shared = File(root, "partage").apply { mkdirs() }
        // 12 MB: two eD2k parts of 9.28 MB, so the hash set exchange is exercised too.
        val data = ByteArray(12_000_000).also { java.util.Random(42).nextBytes(it) }
        File(shared, "interop.bin").writeBytes(data)
        val (amulePort, ec) = startAmule(shared)
        val hash = sharedHash(ec, "interop.bin")

        val downloads = File(root, "telechargements")
        val e = Ed2kEngine(
            dataDir = File(root, "ed2k"),
            downloadDir = downloads,
            serverList = ServerList(File(root, "ed2k/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freePort(), kad = false, portMapping = false),
        )
        engine = e
        e.start()
        val link = "ed2k://|file|interop.bin|${data.size}|$hash|/|sources,127.0.0.1:$amulePort|/"
        e.add(Links.parse(link)!!)

        val until = System.currentTimeMillis() + 120_000
        var last = e.transfers.value.firstOrNull()
        while (System.currentTimeMillis() < until && last?.state != TransferState.FINISHED) {
            Thread.sleep(500)
            last = e.transfers.value.firstOrNull()
        }
        assertEquals(
            "Téléchargement non terminé : $last\n" + amuleLog(),
            TransferState.FINISHED, last?.state,
        )
        assertArrayEquals(data, File(downloads, "interop.bin").readBytes())
    }

    private companion object {
        const val EC_PASSWORD = "interop"
    }
}
