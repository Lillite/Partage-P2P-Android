package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Source exchange with a real aMule, both ways. B shares a 3-part file slowly; aMule downloads it
 * from B (found through a fake server). C only knows aMule: aMule has no complete part yet, so C
 * asks it for its sources (SX2 in OP_MULTIPACKET), gets B and downloads from B. aMule, which took
 * C as a source when C asked for the file, asks C for sources in turn and C answers.
 * Addresses 10.77.0.1-3 on loopback (see AmuleKadTest).
 */
class AmuleSxTest {
    private lateinit var root: File
    private var amule: Process? = null
    private val engines = java.util.concurrent.CopyOnWriteArrayList<Ed2kEngine>()
    private val fakes = mutableListOf<FakeEd2kServer>()

    private fun have(cmd: String) = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, cmd).canExecute() }
    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("aMule absent : test ignoré", have("amuled") && have("amulecmd"))
        assumeTrue("adresses 10.77.0.1-4 absentes : test ignoré", listOf(AMULE, B, C, D).all { bindable(it) })
        root = Files.createTempDirectory("amule-sx").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        fakes.forEach { runCatching { it.close() } }
        amule?.let { p ->
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        if (::root.isInitialized) {
            runCatching {
                val keep = File(System.getProperty("java.io.tmpdir"), "amule-sx-last").apply { deleteTree()
                    mkdirs() }
                File(root, "amule/logfile").copyTo(File(keep, "logfile"), true)
            }
            root.deleteTree()
        }
    }

    private fun startAmule(server: ServerEntry): Pair<Int, Int> {
        val cfg = File(root, "amule").apply { mkdirs() }
        File(cfg, "server.met").writeBytes(ServerMet.write(listOf(server)))
        val tmp = File(root, "amule-tmp").apply { mkdirs() }
        val incoming = File(root, "amule-recus").apply { mkdirs() }
        val tcp = AmulePorts.tcp(AMULE) // #318: its server UDP port (+3) free too, or amuled crashes
        val ec = freeTcp("127.0.0.1")
        val password = MessageDigest.getInstance("MD5").digest(EC_PASSWORD.toByteArray()).joinToString("") { "%02x".format(it) }
        File(cfg, "amule.conf").writeText(
            """
            [eMule]
            Nick=sx
            Address=$AMULE
            Port=$tcp
            UDPPort=${AmulePorts.udp(tcp, AMULE)}
            UDPEnable=1
            NewVersionCheck=0
            GeoIPEnabled=0
            Ed2kServersUrl=
            KadNodesUrl=
            Autoconnect=0
            Reconnect=0
            ConnectToED2K=1
            ConnectToKad=0
            TempDir=${tmp.absolutePath}
            IncomingDir=${incoming.absolutePath}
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
            VerboseDebug=1
            VerboseDebugLogfile=1
            [ExternalConnect]
            AcceptExternalConnections=1
            ECAddress=127.0.0.1
            ECPort=$ec
            ECPassword=$password
            [WebServer]
            Enabled=0
            [Debug]
            Cat_Local Client Protocol=1
            Cat_Remote Client Protocol=1
            Cat_ED2k Client=1
            Cat_PartFiles=1
            Cat_DownloadQueue=1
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

    private fun engine(name: String, address: String, shareDir: File? = null, upload: () -> UploadConfig = { UploadConfig() }): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = shareDir ?: File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(address), kadPort = freeUdp(address), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(address) },
            uploadConfig = upload,
            sourceConfig = { SourceConfig(lanSources = true) },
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

    /** aMule's temporary and finished files (a download stuck at completion shows there). */
    private fun amuleFiles(): String = listOf("amule-tmp", "amule-recus").joinToString("\n") { d ->
        "$d : " + (File(root, d).listFiles()?.joinToString { "${it.name} ${it.length()}" } ?: "absent")
    }

    /** Linux only: TCP connections touching [port] (state, queues), to tell who stopped reading. */
    private fun tcpTo(port: Int): String = listOf("/proc/net/tcp", "/proc/net/tcp6").flatMap { n ->
        runCatching { File(n).readLines().drop(1) }.getOrDefault(emptyList())
    }.map { it.trim().split(Regex("\\s+")) }.filter { p ->
        p.size > 4 && (p[1].substringAfterLast(':').toIntOrNull(16) == port || p[2].substringAfterLast(':').toIntOrNull(16) == port)
    }.joinToString("\n") { p -> "${p[1]} -> ${p[2]} état ${p[3]} files ${p[4]}" }

    /** aMule's whole log, amulecmd's connections included: whether a command ever reached it. */
    private fun amuleLogWithEc(): String = runCatching { File(root, "amule/logfile").readText().takeLast(4_000) }.getOrDefault("")

    // amulecmd's own connections (one every few seconds) would push aMule's real lines out of the 4 000 characters
    private fun amuleLog(): String = runCatching {
        File(root, "amule/logfile").readLines().filterNot { l -> AmuleInteropTest.AMULECMD_NOISE.any { it in l } }.joinToString("\n").takeLast(4_000)
    }.getOrDefault("")

    @Test fun exchangesSourcesWithAmule() {
        // B: the only complete source, 300 Ko/s so that everybody is still downloading later
        val shareB = File(root, "b-partage").apply { mkdirs() }
        val data = ByteArray(25_000_000).also { java.util.Random(21).nextBytes(it) }
        File(shareB, "echange.bin").writeBytes(data)
        var bRate = 300 * 1024L
        val b = engine("b", B, shareB) { UploadConfig(maxRate = bRate) }
        b.start()
        waitFor("B a haché son fichier", 120_000) { b.shared.files.value.isNotEmpty() }
        val k = b.shared.files.value.single().known
        val bPort = b.state.value.ports.tcp
        val id = k.md4Hex.lowercase()
        fun link(vararg sources: String) = "ed2k://|file|echange.bin|${k.size}|${k.md4Hex}|/|sources," + sources.joinToString(",") + "|/"

        // C downloads from B
        val c = engine("c", C)
        c.start()
        kotlinx.coroutines.runBlocking { c.add(Links.parse(link("$B:$bPort"))!!) }
        waitFor("C reçoit des données de B", 60_000, { c.transfers.value.toString() }) { (c.transfers.value.firstOrNull()?.doneBytes ?: 0) > 0 }

        // aMule (on a fake server: it only downloads while connected) gets B from the link and
        // asks it for sources: B answers with C, which downloads the complete file from it
        val fake = FakeEd2kServer("faux", sources = { emptyList() }, bind = InetAddress.getByName(AMULE))
        fakes += fake
        val (amulePort, ec) = startAmule(ServerEntry("faux", AMULE, fake.port))
        Thread.sleep(2_000)
        amulecmd(ec, "connect $AMULE:${fake.port}")
        waitFor("aMule connecté au faux serveur", 30_000, { amuleLog() }) { fake.logins.get() > 0 }
        val out = amulecmd(ec, "add " + link("$B:$bPort"))
        assertTrue("aMule a refusé le lien : $out", !out.contains("Invalid", ignoreCase = true))
        waitFor("B donne ses sources à aMule", 60_000, { b.sourceExchangeStats().toString() + "\n" + amuleLog() }) {
            (b.sourceExchangeStats()?.sourcesSent ?: 0) > 0
        }
        // aMule contacts C, found through B, and asks it in turn: C answers about its download
        waitFor("C donne ses sources à aMule", 90_000, { c.sourceExchangeStats().toString() + "\n" + amuleLog() }) {
            (c.sourceExchangeStats()?.answersSent ?: 0) > 0
        }

        // B stays slow until D got its answer: at full speed aMule finishes in seconds, and aMule
        // then answers for a complete file with its uploaders only, not B or C (race seen in CI).
        // D only knows aMule: it asks aMule for its sources (SX2 in OP_MULTIPACKET) and gets B and C
        val d = engine("d", D)
        d.start()
        kotlinx.coroutines.runBlocking { d.add(Links.parse(link("$AMULE:$amulePort"))!!) }
        waitFor("D reçoit des sources d'aMule par échange", 90_000, { d.sources(id).toString() + "\n" + d.sourceExchangeStats() + "\n" + amuleLog() }) {
            d.sources(id).any { SourceOrigin.SX in it.origins && it.address in setOf(B, C) }
        }
        val stats = d.sourceExchangeStats()!!
        assertTrue("demandes et réponses comptées : $stats", stats.requestsSent >= 1 && stats.answersReceived >= 1)
        bRate = 0 // the exchanges are checked: full speed for the end of the test

        waitFor("D a le fichier", 300_000, { d.transfers.value.toString() + " " + d.sources(id) }) {
            d.transfers.value.firstOrNull()?.state == TransferState.FINISHED
        }
        assertArrayEquals(data, File(root, "d/recus/echange.bin").readBytes())
    }


    /**
     * aMule has a low ID (the fake server says so) and waits in B's queue, its connection
     * closed. When its slot comes up, B asks the server for a callback (OP_CALLBACKREQUEST);
     * aMule connects to B and gets the file.
     */
    @Test fun callsBackLowIdInQueue() {
        fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
        val shareB = File(root, "b-partage").apply { mkdirs() }
        val data = ByteArray(5_000_000).also { java.util.Random(41).nextBytes(it) }
        File(shareB, "rappel.bin").writeBytes(data)
        // Slow at first, so that C keeps B's only slot while aMule waits in the queue and
        // hangs up: B then has to ask the server to make aMule call back.
        var bRate = 20 * 1024L
        val b = engine("b", B, shareB) { UploadConfig(maxRate = bRate, slots = 1) }
        b.start()
        waitFor("B a haché son fichier", 120_000) { b.shared.files.value.isNotEmpty() }
        val k = b.shared.files.value.single().known
        val bPort = b.state.value.ports.tcp
        val link = "ed2k://|file|rappel.bin|${k.size}|${k.md4Hex}|/|sources,$B:$bPort|/"

        val fake = FakeEd2kServer("faux", sources = { emptyList() }, bind = InetAddress.getByName(AMULE),
            lowIdFor = { if (it.hostAddress == AMULE) 5 else null })
        fakes += fake
        b.connect(ServerEntry("faux", AMULE, fake.port))
        waitFor("B connecté au faux serveur", 30_000) { b.state.value.server != null }

        // C takes B's only slot.
        val c = engine("c", C)
        c.start()
        kotlinx.coroutines.runBlocking { c.add(Links.parse(link)!!) }
        waitFor("C reçoit des données de B", 60_000, { c.transfers.value.toString() }) { (c.transfers.value.firstOrNull()?.doneBytes ?: 0) > 0 }

        var ec = 0
        fun launchAmule() {
            val logins = fake.logins.get()
            ec = startAmule(ServerEntry("faux", AMULE, fake.port)).second
            Thread.sleep(2_000)
            val said = amulecmd(ec, "connect $AMULE:${fake.port}")
            waitFor("aMule connecté au faux serveur", 30_000, { "amulecmd : $said\n" + amuleLogWithEc() }) { fake.logins.get() > logins }
            amulecmd(ec, "add $link")
        }
        launchAmule()
        // Diagnostics: every change of the TCP connections to B and to the server, timestamped.
        val tcpLog = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val sampler = Thread {
            var last = ""
            while (!Thread.currentThread().isInterrupted) {
                val now = "B:\n" + tcpTo(bPort) + "\nserveur:\n" + tcpTo(fake.port)
                if (now != last) { tcpLog += java.time.LocalTime.now().toString() + "\n" + now; last = now }
                try { Thread.sleep(100) } catch (_: InterruptedException) { break }
            }
        }.apply { isDaemon = true; start() }
        waitFor("aMule dans la file de B", 60_000, { b.uploadState.value.toString() + "\n" + amuleLog() }) {
            b.uploadState.value.queue.any { it.lowId && it.software.contains("aMule", ignoreCase = true) }
        }
        // Once aMule has hung up, C's slot ends quickly: B can only reach aMule through the server.
        waitFor("aMule raccroche", 180_000, { b.uploadState.value.toString() }) {
            b.uploadState.value.queue.any { it.software.contains("aMule", ignoreCase = true) && it.lowId && !it.connected }
        }
        bRate = 0
        waitFor("B demande le rappel d'aMule au serveur", 300_000, { b.uploadState.value.toString() + "\nJOURNAL\n" + fr.lillite.partage.core.Journal.recent().filter { "eMule client" in it || "Slot" in it }.takeLast(200).joinToString("\n") }) { 5 in fake.callbacks }
        // The callback itself: aMule connects to B and data flows on that connection.
        // #289: when it times out, what each side did with the callback (the server relayed it or
        // not, the TCP connections to B, B's own log), not only B's queue.
        waitFor("aMule rappelle B et reçoit des données", 120_000, {
            b.uploadState.value.toString() + "\nRAPPELS (faux serveur)\n" + fake.callbackLog.joinToString("\n") +
                "\nCONNEXIONS TCP (changements)\n" + tcpLog.joinToString("\n") + "\nJOURNAL\n" +
                fr.lillite.partage.core.Journal.recent().filter { "eMule client" in it || "eMule serveur" in it || "10.77.0." in it || "Slot" in it || "Rappel" in it }
                    .takeLast(200).joinToString("\n") + "\n" + amuleLog()
        }) {
            // C took the whole file from B first: anything beyond went to aMule.
            b.uploadState.value.uploads.any { it.client == "sx" && it.sent > 0 } || b.uploadState.value.sessionSent > data.size
        }
        val got = File(root, "amule-recus/rappel.bin")
        // aMule 2.3.3 faults, each with its own report. Its Asio bug can freeze its end of the
        // connection: B would time it out, keep it in its queue and call it back, but aMule only
        // drops that socket itself about 100 s later; on that exact signature aMule is restarted
        // instead (same user hash and .part), and connects to B by itself. Its task scheduler
        // race can leave the finished file "Completing" (see AmuleCompletionNudge).
        val stall = AmuleStallWatch(bPort)
        var restarts = 0
        val nudge = AmuleCompletionNudge(File(root, "amule-recus"), { amulecmd(ec, it) })
        waitFor("aMule a le fichier", 300_000, {
            listOf(
                "redémarrages pour le bogue Asio d'aMule : $restarts, réveils de son ordonnanceur : ${nudge.nudges}",
                b.uploadState.value.toString(), "CONNEXIONS TCP (changements)", tcpLog.joinToString("\n"), "JOURNAL",
                // « eMule sécurité »: a ban or a failed secure identification takes aMule out of B's queue (#289)
                fr.lillite.partage.core.Journal.recent().filter { "eMule client" in it || "eMule serveur" in it || "eMule sécurité" in it || "10.77.0." in it }
                    .takeLast(300).joinToString("\n"),
                amuleFiles(), amuleLog(),
            ).joinToString("\n")
        }) {
            if (restarts < 10 && stall.stalled()) {
                restarts++
                println("aMule ne lit plus sa connexion (bogue Asio d'aMule 2.3.3) : redémarrage $restarts")
                amule?.let { p -> p.destroy(); if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroyForcibly() }
                stall.reset()
                launchAmule()
            }
            nudge.check()
            got.isFile && got.length() == data.size.toLong()
        }
        sampler.interrupt()
        assertArrayEquals(data, got.readBytes())
    }

    /**
     * A download started in aMule goes on here: aMule downloads part of a file from B, stops
     * (it writes 001.part.met), and C imports 001.part + 001.part.met, then finishes from B.
     */
    @Test fun importsAnAmulePartFile() {
        fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
        val shareB = File(root, "b-partage").apply { mkdirs() }
        val data = ByteArray(25_000_000).also { java.util.Random(31).nextBytes(it) }
        File(shareB, "reprise.bin").writeBytes(data)
        var bRate = 400 * 1024L
        val b = engine("b", B, shareB) { UploadConfig(maxRate = bRate) }
        b.start()
        waitFor("B a haché son fichier", 120_000) { b.shared.files.value.isNotEmpty() }
        val k = b.shared.files.value.single().known
        val bPort = b.state.value.ports.tcp

        val fake = FakeEd2kServer("faux", sources = { emptyList() }, bind = InetAddress.getByName(AMULE))
        fakes += fake
        fun launchAmule() {
            val logins = fake.logins.get()
            val (_, ec) = startAmule(ServerEntry("faux", AMULE, fake.port))
            Thread.sleep(2_000)
            val said = amulecmd(ec, "connect $AMULE:${fake.port}")
            waitFor("aMule connecté au faux serveur", 30_000, { "amulecmd : $said\n" + amuleLogWithEc() }) { fake.logins.get() > logins }
            // Again after a restart: aMule keeps its .part, and takes the link's source anew.
            amulecmd(ec, "add ed2k://|file|reprise.bin|${k.size}|${k.md4Hex}|/|sources,$B:$bPort|/")
        }
        launchAmule()
        // aMule's Asio bug (see AmuleStallWatch) can freeze its end of the connection to B: on
        // that exact signature aMule is restarted (its .part is kept) and goes on from B.
        val stall = AmuleStallWatch(bPort)
        var restarts = 0
        // a bit more than one part (9.28 MB): one complete part and a partial one
        waitFor("aMule a reçu plus d'une partie", 180_000, {
            "redémarrages pour le bogue d'aMule : $restarts\n" + amuleLog() + "\n--- journal ---\n" +
                fr.lillite.partage.core.Journal.recent().filter { "eMule client" in it || "10.77.0." in it }.takeLast(150).joinToString("\n")
        }) {
            if (restarts < 10 && stall.stalled()) {
                restarts++
                println("aMule ne lit plus sa connexion (bogue Asio d'aMule 2.3.3) : redémarrage $restarts")
                amule?.let { p -> p.destroy(); if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroyForcibly() }
                stall.reset()
                launchAmule()
            }
            b.uploadState.value.sessionSent > 13_000_000
        }
        amule!!.destroy()
        assertTrue("aMule ne s'arrête pas", amule!!.waitFor(30, TimeUnit.SECONDS))
        val tmp = File(root, "amule-tmp")
        val met = tmp.listFiles { f -> f.name.endsWith(".part.met") }!!.single()
        val part = File(tmp, met.name.removeSuffix(".met"))
        assertTrue("fichier .part absent", part.isFile)

        val c = engine("c", C)
        c.start()
        val copy = File(root, "c/recus/import.part").also { part.copyTo(it) }
        val id = kotlinx.coroutines.runBlocking { c.importPart(met.readBytes(), copy) }
        assertEquals(k.md4Hex.lowercase(), id)
        waitFor("parties importées visibles", 10_000, { c.downloads.value.toString() }) {
            c.downloads.value.firstOrNull { it.id == id }?.parts?.count { it == 2.toByte() }?.let { it >= 1 } == true
        }
        assertEquals("reprise.bin", c.downloads.value.first { it.id == id }.name)
        bRate = 0
        c.addSources(id, listOf("$B:$bPort"))
        waitFor("C termine le fichier", 120_000, { c.downloads.value.toString() }) {
            c.downloads.value.any { it.id == id && it.finishedAt > 0 }
        }
        assertArrayEquals(data, File(root, "c/recus/reprise.bin").readBytes())
    }

    private companion object {
        const val AMULE = "10.77.0.1"
        const val B = "10.77.0.2"
        const val C = "10.77.0.3"
        const val D = "10.77.0.4"
        const val EC_PASSWORD = "partage"
    }
}
