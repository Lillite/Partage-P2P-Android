package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import org.dkf.jed2k.QueuedSources
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Waiting in a real aMule's queue: aMule has two upload slots (40 Ko/s, 20 Ko/s a slot); B and
 * C take them, D is queued (OP_QUEUERANKING), keeps its place by UDP reasks (OP_REASKFILEPING,
 * answered by OP_REASKACK) and gets the file when aMule connects back with OP_ACCEPTUPLOADREQ.
 * Addresses 10.77.0.1-4 on loopback (see AmuleKadTest).
 */
class AmuleQueueTest {
    private lateinit var root: File
    private var amule: Process? = null
    private val engines = java.util.concurrent.CopyOnWriteArrayList<Ed2kEngine>()

    private fun have(cmd: String) = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, cmd).canExecute() }
    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("aMule absent : test ignoré", have("amuled") && have("amulecmd"))
        assumeTrue("adresses 10.77.0.1-4 absentes : test ignoré", listOf(AMULE, "10.77.0.2", "10.77.0.3", "10.77.0.4").all { bindable(it) })
        root = Files.createTempDirectory("amule-queue").toFile()
        QueuedSources.REASK = 20_000
        fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
    }

    @After fun tearDown() {
        QueuedSources.REASK = QueuedSources.REASK_DEFAULT
        engines.forEach { runCatching { it.close() } }
        amule?.let { p ->
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        if (::root.isInitialized) {
            runCatching {
                val keep = File(System.getProperty("java.io.tmpdir"), "amule-queue-last").apply { deleteRecursively(); mkdirs() }
                File(root, "amule/logfile").copyTo(File(keep, "logfile"), true)
            }
            root.deleteRecursively()
        }
    }

    private fun startAmule(shared: File): Pair<Int, Int> {
        val cfg = File(root, "amule").apply { mkdirs() }
        val tmp = File(root, "amule-tmp").apply { mkdirs() }
        val tcp = freeTcp(AMULE)
        val ec = freeTcp("127.0.0.1")
        val password = MessageDigest.getInstance("MD5").digest(EC_PASSWORD.toByteArray()).joinToString("") { "%02x".format(it) }
        File(cfg, "amule.conf").writeText(
            """
            [eMule]
            Nick=file
            Address=$AMULE
            Port=$tcp
            UDPPort=${freeUdp(AMULE)}
            UDPEnable=1
            NewVersionCheck=0
            GeoIPEnabled=0
            Ed2kServersUrl=
            KadNodesUrl=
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
            MaxUpload=40
            MaxDownload=0
            UploadCapacity=40
            DownloadCapacity=100000
            SlotAllocation=20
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

    private fun amulecmd(ec: Int, cmd: String): String {
        val p = ProcessBuilder("amulecmd", "-h", "127.0.0.1", "-p", ec.toString(), "-P", EC_PASSWORD, "-c", cmd)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        return out
    }

    private fun sharedHash(ec: Int, name: String): String {
        val until = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < until) {
            val p = ProcessBuilder("amulecmd", "-h", "127.0.0.1", "-p", ec.toString(), "-P", EC_PASSWORD, "-c", "show shared")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor(20, TimeUnit.SECONDS)
            Regex("""([0-9A-Fa-f]{32})\s+\S*${Regex.escape(name)}""").find(out)?.let { return it.groupValues[1].lowercase() }
            Thread.sleep(1_000)
        }
        error("aMule n'a pas partagé $name")
    }

    private fun engine(name: String, address: String, kad: Boolean): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(address), kadPort = freeUdp(address), kad = kad, portMapping = false, kadLan = true),
            bindAddress = { InetAddress.getByName(address) },
        )
        engines += e
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long, detail: () -> String = { "" }, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(500)
        }
        throw AssertionError("$what : délai dépassé. ${detail()}")
    }

    /**
     * aMule's log and ours, for a failure. Without the lines each amulecmd call adds to aMule's
     * log and the block requests of our journal: they used to fill the whole report (#127).
     */
    private fun amuleLog(): String = runCatching {
        File(root, "amule/logfile").readLines().filterNot { l -> AMULECMD_NOISE.any { it in l } }.joinToString("\n").takeLast(3_000)
    }.getOrDefault("") + "\n--- journal ---\n" +
        fr.lillite.partage.core.Journal.recent().filterNot { "Demande de " in it && " · en cours" in it }.takeLast(80).joinToString("\n")

    /** What [e] knows of its download and of aMule as a source, for a failure (#127). */
    private fun sourceState(e: Ed2kEngine): String {
        val t = e.transfers.value.firstOrNull() ?: return "aucun téléchargement"
        return "$t\nsources : " + e.sources(t.id).joinToString { s ->
            "${s.address}:${s.port} ${s.software} connectée=${s.connected} rang=${s.queueRank} file pleine=${s.queueFull} " +
                "rien d'utile=${s.noNeededParts} échecs=${s.failures} reçu=${s.downloaded}"
        } + "\nfile d'attente : " + e.queuedSources()
    }

    @Test fun waitsInAmuleQueueThenGetsTheFile() {
        val shared = File(root, "partage").apply { mkdirs() }
        val data = ByteArray(1_200_000).also { java.util.Random(11).nextBytes(it) }
        File(shared, "file-attente.bin").writeBytes(data)
        val (port, ec) = startAmule(shared)
        val hash = sharedHash(ec, "file-attente.bin")
        val link = Links.parse("ed2k://|file|file-attente.bin|${data.size}|$hash|/|sources,$AMULE:$port|/")!!

        val b = engine("b", "10.77.0.2", kad = false)
        val c = engine("c", "10.77.0.3", kad = false)
        val d = engine("d", "10.77.0.4", kad = true)
        listOf(b, c, d).forEach { it.start() }
        // D's Kad says its TCP port is open, as aMule sees it (high ID): it waits by UDP, connection closed
        d.kadForceFirewalled(false)
        kotlinx.coroutines.runBlocking {
            b.add(link); c.add(link)
        }
        // aMule serves B and C, at once or one after the other (B may well finish before C gets
        // its slot): each one's data counts once received, whatever the order. aMule's Asio bug
        // (see AmuleStallWatch) shows in the report if it froze a connection meanwhile.
        val stall = AmuleStallWatch(0, amulePort = port)
        waitFor("B et C reçoivent des données", 180_000, {
            "bogue Asio d'aMule vu : ${stall.seen} fois\n" + b.transfers.value.toString() + c.transfers.value + "\n" + amulecmd(ec, "show ul") + amuleLog()
        }) {
            stall.stalled()
            (b.transfers.value.firstOrNull()?.doneBytes ?: 0) > 0 && (c.transfers.value.firstOrNull()?.doneBytes ?: 0) > 0
        }
        kotlinx.coroutines.runBlocking { d.add(link) }

        waitFor("D mis en file par aMule", 60_000, {
            "bogue Asio d'aMule vu : ${stall.seen} fois\nD : " + runCatching { sourceState(d) }.getOrElse { "état illisible : $it" } +
                "\n" + runCatching { amulecmd(ec, "show ul") }.getOrDefault("") + amuleLog()
        }) {
            stall.stalled()
            d.queuedSources().isNotEmpty()
        }
        val q = d.queuedSources().single()
        assertTrue("rang donné par aMule : $q", q.rank >= 1)
        assertTrue("aMule a un port UDP : $q", q.udp)
        // A UDP reask 20 s later, answered by aMule with our rank.
        waitFor("réponse d'aMule à la relance UDP", 60_000, {
            d.queuedSources().toString() + "\nD : " + d.transfers.value + "\nB : " + b.transfers.value + "\nC : " + c.transfers.value +
                "\n" + runCatching { amulecmd(ec, "show ul") }.getOrDefault("") + "\n" + amuleLog()
        }) {
            d.queuedSources().any { it.udpAnswers > 0 } || d.transfers.value.firstOrNull()?.state == TransferState.FINISHED
        }

        // B and C done: aMule connects to D and gives it the slot.
        waitFor("téléchargement de D après l'attente", 240_000, { d.transfers.value.toString() + " " + d.queuedSources() + "\n" + amuleLog() }) {
            d.transfers.value.firstOrNull()?.state == TransferState.FINISHED
        }
        assertArrayEquals(data, File(root, "d/recus/file-attente.bin").readBytes())
    }

    private companion object {
        const val AMULE = "10.77.0.1"
        const val EC_PASSWORD = "partage"
        val AMULECMD_NOISE = listOf("New external connection accepted", "Connecting client: aMulecmd", "Access granted.", "External connection closed.")
    }
}
