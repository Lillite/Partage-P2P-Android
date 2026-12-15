package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.net.MapMethod
import fr.lillite.partage.core.net.PortMapper
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    private val fakes = java.util.concurrent.CopyOnWriteArrayList<FakeEd2kServer>()
    private val fakeEngines = java.util.concurrent.CopyOnWriteArrayList<Ed2kEngine>()

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun have(cmd: String) = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, cmd).canExecute() }

    @Before fun setUp() {
        assumeTrue("aMule absent : test d'interopérabilité ignoré", have("amuled") && have("amulecmd"))
        root = Files.createTempDirectory("amule-interop").toFile()
    }

    @After fun tearDown() {
        runCatching { engine?.close() }
        fakeEngines.forEach { runCatching { it.close() } }
        fakes.forEach { runCatching { it.close() } }
        amule?.let { p ->
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        if (::root.isInitialized) root.deleteRecursively()
    }

    /** Starts amuled sharing [shared]; returns its TCP port and the EC port used by amulecmd. */
    private fun startAmule(shared: File, servers: List<ServerEntry> = emptyList(), cryptRequired: Boolean = false, port: Int = 0, seeShare: Int = 2): Pair<Int, Int> {
        val cfg = File(root, "amule").apply { mkdirs() }
        if (servers.isNotEmpty()) File(cfg, "server.met").writeBytes(ServerMet.write(servers))
        val tmp = File(root, "amule-tmp").apply { mkdirs() }
        val tcp = if (port > 0) port else freePort()
        val ec = freePort()
        val password = MessageDigest.getInstance("MD5").digest(EC_PASSWORD.toByteArray()).joinToString("") { "%02x".format(it) }
        File(cfg, "amule.conf").writeText(
            """
            [eMule]
            Nick=interop
            Port=$tcp
            UDPPort=${freePort()}
            UDPEnable=1
            NewVersionCheck=0
            SeeShare=$seeShare
            GeoIPEnabled=0
            Ed2kServersUrl=
            KadNodesUrl=
            Autoconnect=0
            Reconnect=0
            ConnectToED2K=1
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
            [Obfuscation]
            IsClientCryptLayerSupported=1
            IsCryptLayerRequested=1
            IsClientCryptLayerRequired=${if (cryptRequired) 1 else 0}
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

    /**
     * VF-1 : aMule (« tout le monde peut voir mes fichiers ») partage 2 500 fichiers aux noms
     * longs ; sa liste (bien plus de 190 Ko) arrive entière. Avant le cahier VF, la connexion
     * était coupée et la demande restait « en cours » sans fin.
     */
    @Test fun browsesALargeAmuleList() {
        val shared = File(root, "partage-liste").apply { mkdirs() }
        val count = 2_500
        repeat(count) { i -> File(shared, "Fichier numero %04d d une tres longue liste de partage, avec un nom long comme on en voit souvent.txt".format(i)).writeText("contenu $i") }
        val (amulePort, ec) = startAmule(shared, seeShare = 0)
        sharedHash(ec, "Fichier numero %04d d une".format(count - 1), 300_000)
        val e = Ed2kEngine(
            dataDir = File(root, "ed2k"),
            downloadDir = File(root, "recus").apply { mkdirs() },
            serverList = ServerList(File(root, "ed2k/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freePort(), kad = false, portMapping = false),
        )
        engine = e
        e.start()
        // aMule may still be adding the last ones to its list: ask until all are there (3 tries)
        var got: RemoteFiles? = null
        repeat(3) {
            if (got?.files?.size == count) return@repeat
            e.community.askShared("127.0.0.1", amulePort, "aMule")
            val until = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < until && e.community.browse.value?.state == RemoteFiles.State.ASKING) Thread.sleep(200)
            got = e.community.browse.value
            if (got?.files?.size != count) Thread.sleep(5_000)
        }
        assertEquals("${got?.reason}\n" + amuleLog(), RemoteFiles.State.DONE, got?.state)
        assertEquals(count, got!!.files.size)
        assertEquals(0, got!!.unreadable)
    }

    /** Our MD4 and AICH match aMule's on the sizes where the tree layout matters. */
    @Test fun hashesMatchAmule() {
        val shared = File(root, "partage-hash").apply { mkdirs() }
        val sizes = listOf(1_000L, 184_320L, 3 * 184_320L + 5, 9_728_000L, 2 * 9_728_000L + 12_345L, 3 * 9_728_000L)
        val rnd = java.util.Random(7)
        sizes.forEachIndexed { i, n -> File(shared, "f$i.bin").writeBytes(ByteArray(n.toInt()).also { rnd.nextBytes(it) }) }
        val (_, ec) = startAmule(shared)
        sizes.indices.forEach { sharedHash(ec, "f$it.bin", 120_000) }
        // aMule writes known.met as it goes and on exit.
        amule!!.destroy()
        amule!!.waitFor(20, TimeUnit.SECONDS)
        val known = KnownMet.read(File(root, "amule/known.met").readBytes()).associateBy { it.name }
        sizes.forEachIndexed { i, n ->
            val f = File(shared, "f$i.bin")
            val ours = java.io.RandomAccessFile(f, "r").use { Ed2kHasher.hash(it.channel, n) }
            val theirs = known["f$i.bin"] ?: error("f$i.bin absent de known.met")
            assertEquals("MD4 de f$i ($n octets)", theirs.md4Hex, ours.md4Hex)
            assertEquals("parties de f$i", theirs.parts.map { it.toList() }, ours.parts.map { it.toList() })
            if (theirs.aich != null) assertEquals("AICH de f$i ($n octets)", Base32.encode(theirs.aich!!), ours.aichBase32)
        }
        assertTrue("aMule n'a écrit aucun AICH", known.values.any { it.aich != null })
    }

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

    /** The download limit (ED-74/75) holds against a fast aMule: 4 MB at 200 KiB/s takes about 20 s. */
    @Test fun respectsDownloadLimit() = runBlocking {
        val shared = File(root, "partage-limite").apply { mkdirs() }
        val data = ByteArray(4_000_000).also { java.util.Random(43).nextBytes(it) }
        File(shared, "limite.bin").writeBytes(data)
        val (amulePort, ec) = startAmule(shared)
        val hash = sharedHash(ec, "limite.bin")
        val downloads = File(root, "telechargements-limite")
        val limit = 200 * 1024L
        val e = Ed2kEngine(
            dataDir = File(root, "ed2k-limite"),
            downloadDir = downloads,
            serverList = ServerList(File(root, "ed2k-limite/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freePort(), kad = false, portMapping = false),
            rateConfig = { RateConfig(downLimit = limit) },
        )
        engine = e
        e.start()
        e.add(Links.parse("ed2k://|file|limite.bin|${data.size}|$hash|/|sources,127.0.0.1:$amulePort|/")!!)
        var started = 0L
        val until = System.currentTimeMillis() + 120_000
        var last = e.transfers.value.firstOrNull()
        while (System.currentTimeMillis() < until && last?.state != TransferState.FINISHED) {
            Thread.sleep(200)
            last = e.transfers.value.firstOrNull()
            if (started == 0L && (last?.doneBytes ?: 0) > 0) started = System.currentTimeMillis()
        }
        val took = System.currentTimeMillis() - started
        assertEquals("Téléchargement non terminé : $last\n" + amuleLog(), TransferState.FINISHED, last?.state)
        assertArrayEquals(data, File(downloads, "limite.bin").readBytes())
        val rate = data.size * 1000L / took.coerceAtLeast(1)
        println("Limite 200 Kio/s : ${took} ms, ${rate / 1024} Kio/s en moyenne")
        assertTrue("trop rapide pour la limite : ${rate / 1024} Kio/s", rate < limit * 13 / 10)
        assertTrue("limite trop sévère : ${rate / 1024} Kio/s", rate > limit / 2)
    }

    /**
     * We open an obfuscated connection to aMule (which requires it): the source comes
     * from OP_FOUNDSOURCES_OBFU with aMule's user hash, the RC4 key.
     */
    @Test fun downloadsFromAmuleObfuscated() = runBlocking {
        val shared = File(root, "partage").apply { mkdirs() }
        val data = ByteArray(3_000_000).also { java.util.Random(45).nextBytes(it) }
        File(shared, "secret.bin").writeBytes(data)
        val (amulePort, ec) = startAmule(shared, cryptRequired = true)
        val hash = sharedHash(ec, "secret.bin")
        // aMule's user hash: preferences.dat = version byte + 16 bytes.
        // aMule then marks it as an eMule hash (bytes 5 and 14), see CPreferences::BuildItemList.
        val amuleHash = File(root, "amule/preferences.dat").readBytes().copyOfRange(1, 17).also { it[5] = 14; it[14] = 111 }
        val fake = FakeEd2kServer("faux", sources = { listOf(byteArrayOf(127, 0, 0, 1) to amulePort) }, obfuscatedSourceHash = amuleHash)
        fakes += fake
        val list = ServerList(File(root, "ed2k/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("faux", "127.0.0.1", fake.port))
        val downloads = File(root, "telechargements")
        val e = Ed2kEngine(
            dataDir = File(root, "ed2k"),
            downloadDir = downloads,
            serverList = list,
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freePort(), kad = false, portMapping = false),
            security = { SecurityConfig(obfuscation = 3) },
        )
        engine = e
        e.start()
        e.add(Links.parse("ed2k://|file|secret.bin|${data.size}|$hash|/")!!)
        val until = System.currentTimeMillis() + 120_000
        var last = e.transfers.value.firstOrNull()
        while (System.currentTimeMillis() < until && last?.state != TransferState.FINISHED) {
            Thread.sleep(500)
            last = e.transfers.value.firstOrNull()
        }
        assertTrue("sources chiffrées demandées : ${fake.packets}", "obfu" in fake.packets)
        assertEquals("Téléchargement non terminé : $last\n" + amuleLog(), TransferState.FINISHED, last?.state)
        assertArrayEquals(data, File(downloads, "secret.bin").readBytes())
    }

    /**
     * AICH repair: a lying source (our second engine, sharing a corrupt copy under the real
     * hashes) and an honest aMule. Parts that fail their MD4 are repaired with aMule's AICH
     * recovery data: only the bad blocks are fetched again and the liar is banned.
     */
    @Test fun repairsCorruptPartsWithAmuleAich() = runBlocking {
        val lan = lanAddress()
        assumeTrue("aucune adresse privée locale : test ignoré", lan != null)
        fr.lillite.partage.core.Journal.open(File(System.getProperty("java.io.tmpdir"), "journal-interop"))
        fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
        val size = 2 * Ed2kHasher.PART_SIZE + 1_000_000
        val data = ByteArray(size.toInt()).also { java.util.Random(46).nextBytes(it) }
        val shared = File(root, "partage").apply { mkdirs() }
        File(shared, "aich.bin").writeBytes(data)
        val genuine = java.io.RandomAccessFile(File(shared, "aich.bin"), "r").use { Ed2kHasher.hash(it.channel, size) }
        val (amulePort, ec) = startAmule(shared)
        assertEquals(genuine.md4Hex, sharedHash(ec, "aich.bin"))

        // The liar: one byte changed in every 180 KiB block, announced with the real hashes.
        val liarDir = File(root, "menteur").apply { mkdirs() }
        val bad = data.clone()
        var o = 1000L
        while (o < size) { bad[o.toInt()] = (bad[o.toInt()].toInt() xor 0x5A).toByte(); o += Ed2kHasher.EMBLOCK_SIZE }
        val badFile = File(liarDir, "aich.bin").apply { writeBytes(bad) }
        val liarData = File(root, "ed2k-menteur").apply { mkdirs() }
        File(liarData, "known.met").writeBytes(KnownMet.write(listOf(
            KnownFile(badFile.absolutePath, "aich.bin", size, badFile.lastModified(), genuine.md4, genuine.parts, genuine.aich),
        )))
        val liarPort = freePort()
        val liar = Ed2kEngine(liarData, liarDir, ServerList(File(liarData, "server.met"), { emptyList() }), { null },
            Ed2kOptions(tcpPort = liarPort, kad = false, portMapping = false))
        fakeEngines += liar
        liar.start()
        val until0 = System.currentTimeMillis() + 30_000
        while (liar.shared.files.value.isEmpty() && System.currentTimeMillis() < until0) Thread.sleep(200)
        assertEquals("le menteur partage le faux fichier", genuine.md4Hex, liar.shared.files.value.single().known.md4Hex)

        val downloads = File(root, "telechargements")
        val ourPort = freePort()
        val e = Ed2kEngine(File(root, "ed2k"), downloads, ServerList(File(root, "ed2k/server.met"), { emptyList() }), { null },
            Ed2kOptions(tcpPort = ourPort, kad = false, portMapping = false))
        engine = e
        e.start()
        // The liar answers on 127.0.0.1, aMule on the LAN address: banning one leaves the other.
        e.add(Links.parse("ed2k://|file|aich.bin|$size|${genuine.md4Hex}|h=${genuine.aichBase32}|/|sources,127.0.0.1:$liarPort,${lan!!.hostAddress}:$amulePort|/")!!)
        // aMule's Asio bug (see AmuleStallWatch): if it stops reading one of our connections,
        // it would never answer the AICH requests sent there. On that exact signature aMule is
        // restarted on the same port (its shared file and known.met are kept).
        val watch = AmuleStallWatch(ourPort, amulePort = amulePort)
        var restarts = 0
        val until = System.currentTimeMillis() + 300_000
        var last = e.transfers.value.firstOrNull()
        while (System.currentTimeMillis() < until && last?.state != TransferState.FINISHED) {
            Thread.sleep(500)
            last = e.transfers.value.firstOrNull()
            if (restarts < 10 && watch.stalled()) {
                restarts++
                println("aMule ne lit plus sa connexion (bogue Asio d'aMule 2.3.3) : redémarrage $restarts")
                amule?.let { p -> p.destroy(); if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroyForcibly() }
                watch.reset()
                startAmule(shared, port = amulePort)
            }
        }
        val st = e.aich.stats()
        assertEquals(
            "Téléchargement non terminé : $last, AICH $st, redémarrages d'aMule : $restarts\n" + amuleLog() + "\n--- notre journal ---\n" +
                fr.lillite.partage.core.Journal.recent().filter { "AICH" in it || "eMule client" in it || "Ban" in it || "ban" in it }.takeLast(120).joinToString("\n"),
            TransferState.FINISHED, last?.state,
        )
        assertArrayEquals("fichier réparé", data, File(downloads, "aich.bin").readBytes())
        assertTrue("aucune partie corrompue reçue : $st", st.corruptParts > 0)
        assertTrue("aucune partie réparée par AICH : $st", st.repairedParts > 0)
        assertTrue("le menteur n'est pas banni : ${e.bans.list()}", e.bans.list().any { it.address == "127.0.0.1" })
    }

    private fun amulecmd(ec: Int, cmd: String): String {
        val p = ProcessBuilder("amulecmd", "-h", "127.0.0.1", "-p", ec.toString(), "-P", EC_PASSWORD, "-c", cmd)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        return out
    }

    /** aMule downloads from us: our answers, queue, slot and data (plain and zlib) are right. */
    @Test fun amuleDownloadsFromUs() = runBlocking {
        fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
        val ours = File(root, "nos-telechargements").apply { mkdirs() }
        val random = ByteArray(12_000_000).also { java.util.Random(43).nextBytes(it) }
        File(ours, "envoi.bin").writeBytes(random)
        // Compressible: exercises OP_COMPRESSEDPART.
        val text = buildString { var i = 0; while (length < 3_000_000) append("ligne ${i++} : partage pair à pair\n") }.toByteArray()
        File(ours, "notes.txt").writeBytes(text)
        val port = freePort()
        val e = Ed2kEngine(
            dataDir = File(root, "ed2k"),
            downloadDir = ours,
            serverList = ServerList(File(root, "ed2k/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
        )
        engine = e
        e.start()
        val until0 = System.currentTimeMillis() + 60_000
        while (e.shared.files.value.size < 2 && System.currentTimeMillis() < until0) Thread.sleep(200)
        val files = e.shared.files.value.associateBy { it.known.name }
        assertEquals("fichiers partagés", setOf("envoi.bin", "notes.txt"), files.keys)

        // aMule only contacts sources while connected to a network: a fake server gives it
        // a login and points every file to us.
        // aMule refuses reserved addresses (127/8, 192.0.2/24…) for servers and sources:
        // use a private (LAN) address of this machine.
        val lan = lanAddress()
        assumeTrue("aucune adresse privée locale : test ignoré", lan != null)
        val fake = FakeEd2kServer("faux", sources = { listOf(lan!!.address to port) }, bind = lan!!)
        fakes += fake
        val incoming = File(root, "amule-recus").apply { mkdirs() }
        // aMule's Asio bug (see AmuleStallWatch) can freeze one connection under load: when that
        // exact signature shows, aMule is restarted (its .part files are kept) and resumes from us.
        fun launchAmule(): Int {
            val (_, ec) = startAmule(incoming, listOf(ServerEntry("faux", lan.hostAddress, fake.port)))
            Thread.sleep(2_000)
            val logins = fake.logins.get()
            val c = amulecmd(ec, "connect ${lan.hostAddress}:${fake.port}")
            val until1 = System.currentTimeMillis() + 30_000
            while (fake.logins.get() == logins && System.currentTimeMillis() < until1) Thread.sleep(200)
            assertTrue("aMule ne s'est pas connecté au faux serveur : $c\n" + amuleLog(), fake.logins.get() > logins)
            for (name in listOf("envoi.bin", "notes.txt")) {
                val k = files.getValue(name).known
                // After a restart, a file aMule already finished is one of its shared files:
                // it refuses that link ("already on list"), rightly.
                if (File(incoming, name).length() == k.size) continue
                val out = amulecmd(ec, "add ed2k://|file|$name|${k.size}|${k.md4Hex}|/|sources,${lan.hostAddress}:$port|/")
                assertTrue("aMule a refusé le lien : $out", !out.contains("Invalid", ignoreCase = true))
            }
            return ec
        }
        var ec = launchAmule()
        val watch = AmuleStallWatch(port)
        val nudge = AmuleCompletionNudge(incoming, { amulecmd(ec, it) })
        var restarts = 0
        val until = System.currentTimeMillis() + 300_000
        while (System.currentTimeMillis() < until &&
            !(File(incoming, "envoi.bin").length() == random.size.toLong() && File(incoming, "notes.txt").length() == text.size.toLong())
        ) {
            Thread.sleep(1_000)
            nudge.check()
            if (restarts < 30 && watch.stalled()) {
                restarts++
                println("aMule ne lit plus sa connexion (bogue Asio d'aMule 2.3.3) : redémarrage $restarts")
                amule?.let { p -> p.destroy(); if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroyForcibly() }
                watch.reset()
                ec = launchAmule()
            }
        }
        assertArrayEquals("envoi.bin reçu par aMule (redémarrages pour le bogue d'aMule : $restarts, réveils de son ordonnanceur : ${nudge.nudges})\n" + amulecmd(ec, "show dl") + amuleLog() + "\n--- notre envoi ---\n" + e.uploadState.value +
            "\n--- notre journal ---\n" + fr.lillite.partage.core.Journal.recent().takeLast(150).joinToString("\n"), random, File(incoming, "envoi.bin").takeIf { it.isFile }?.readBytes())
        assertArrayEquals("notes.txt reçu par aMule (réveils de son ordonnanceur : ${nudge.nudges})\n" + amulecmd(ec, "show dl") + amuleLog(),
            text, File(incoming, "notes.txt").takeIf { it.isFile }?.readBytes())
        val up = e.uploadState.value
        assertTrue("octets envoyés : ${up.sessionSent}", up.sessionSent >= random.size)
        assertTrue("demandes comptées", files.getValue("envoi.bin").requests.get() >= 1)
        // aMule does secure identification: its signature checks out with our RSA code.
        assertEquals("identification sécurisée d'aMule : ${e.identity.all()}", listOf(IdentState.VERIFIED), e.identity.all().values.distinct())
    }

    /**
     * aMule set to *require* obfuscation: it only contacts us if our source entry
     * (OP_FOUNDSOURCES_OBFU) says we support it, then talks RC4 end to end.
     */
    @Test fun amuleDownloadsFromUsObfuscated() = runBlocking {
        val ours = File(root, "nos-telechargements").apply { mkdirs() }
        val random = ByteArray(4_000_000).also { java.util.Random(44).nextBytes(it) }
        File(ours, "chiffre.bin").writeBytes(random)
        val port = freePort()
        val e = Ed2kEngine(
            dataDir = File(root, "ed2k"),
            downloadDir = ours,
            serverList = ServerList(File(root, "ed2k/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
            security = { SecurityConfig(obfuscation = 3) },
        )
        engine = e
        e.start()
        val until0 = System.currentTimeMillis() + 60_000
        while (e.shared.files.value.isEmpty() && System.currentTimeMillis() < until0) Thread.sleep(200)
        val k = e.shared.files.value.single().known
        val lan = lanAddress()
        assumeTrue("aucune adresse privée locale : test ignoré", lan != null)
        val hash = e.userHashHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val fake = FakeEd2kServer("faux", sources = { listOf(lan!!.address to port) }, bind = lan!!, obfuscatedSourceHash = hash)
        fakes += fake
        val incoming = File(root, "amule-recus").apply { mkdirs() }
        fun launchAmule(): Int {
            val (_, ec) = startAmule(incoming, listOf(ServerEntry("faux", lan.hostAddress, fake.port)), cryptRequired = true)
            Thread.sleep(2_000)
            val logins = fake.logins.get()
            amulecmd(ec, "connect ${lan.hostAddress}:${fake.port}")
            val until1 = System.currentTimeMillis() + 30_000
            while (fake.logins.get() == logins && System.currentTimeMillis() < until1) Thread.sleep(200)
            assertTrue("aMule ne s'est pas connecté au faux serveur\n" + amuleLog(), fake.logins.get() > logins)
            amulecmd(ec, "add ed2k://|file|chiffre.bin|${k.size}|${k.md4Hex}|/")
            return ec
        }
        var ec = launchAmule()
        // Same aMule Asio bug as in amuleDownloadsFromUs: restart it only on that exact signature.
        val watch = AmuleStallWatch(port)
        val nudge = AmuleCompletionNudge(incoming, { amulecmd(ec, it) })
        var restarts = 0
        val until = System.currentTimeMillis() + 300_000
        while (System.currentTimeMillis() < until && File(incoming, "chiffre.bin").length() != random.size.toLong()) {
            Thread.sleep(1_000)
            nudge.check()
            if (restarts < 30 && watch.stalled()) {
                restarts++
                println("aMule ne lit plus sa connexion (bogue Asio d'aMule 2.3.3) : redémarrage $restarts")
                amule?.let { p -> p.destroy(); if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroyForcibly() }
                watch.reset()
                ec = launchAmule()
            }
        }
        // Tout reçu mais aMule encore en « Completing » (vérification et déplacement du fichier,
        // lents sur une CI chargée) : lui laisser finir au lieu d'échouer.
        val until3 = System.currentTimeMillis() + 120_000
        fun enFinition() = File(incoming, "chiffre.bin").length() != random.size.toLong() && "Completing" in amulecmd(ec, "show dl")
        while (System.currentTimeMillis() < until3 && enFinition()) Thread.sleep(2_000)
        assertTrue("aMule n'a pas demandé les sources chiffrées : ${fake.packets}", "obfu" in fake.packets)
        assertArrayEquals("chiffre.bin reçu par aMule (redémarrages : $restarts, réveils de son ordonnanceur : ${nudge.nudges})\n" + amulecmd(ec, "show dl") + amuleLog(), random, File(incoming, "chiffre.bin").takeIf { it.isFile }?.readBytes())
        // Every peer connection was obfuscated: the engine refuses plain ones in mode 3.
        val until2 = System.currentTimeMillis() + 15_000
        while (e.uploadState.value.sessionSent < random.size && System.currentTimeMillis() < until2) Thread.sleep(500)
        assertTrue("octets envoyés : ${e.uploadState.value.sessionSent}", e.uploadState.value.sessionSent >= random.size)
    }

    /**
     * CX-36, checked against aMule: the box forwards public port B to our listening port A (NAT-PMP
     * gave another port than the one asked). eMule announces B; aMule, which knows only B (from
     * the server's source list), downloads the whole file through the forwarding, as from a box.
     */
    @Test fun amuleDownloadsThroughAnotherPublicPort() = runBlocking {
        val ours = File(root, "nos-telechargements").apply { mkdirs() }
        val random = ByteArray(4_000_000).also { java.util.Random(45).nextBytes(it) }
        File(ours, "redirige.bin").writeBytes(random)
        val lan = lanAddress()
        assumeTrue("aucune adresse privée locale : test ignoré", lan != null)
        val port = freePort()
        val public = freePort()
        val nat = natPmpGiving(public)
        val forwarded = java.util.concurrent.atomic.AtomicLong()
        val forward = forwarder(lan!!, public, port, forwarded)
        try {
            val loopback = java.net.InetAddress.getLoopbackAddress()
            val e = Ed2kEngine(
                dataDir = File(root, "ed2k"),
                downloadDir = ours,
                serverList = ServerList(File(root, "ed2k/server.met"), { emptyList() }),
                bundledNodes = { null },
                options = Ed2kOptions(tcpPort = port, kad = false, portMapping = true, mapMethods = setOf(MapMethod.NAT_PMP)),
                gateway = { loopback },
            )
            e.mapper = PortMapper(gateway = { loopback }, natPort = nat.localPort, methods = { setOf(MapMethod.NAT_PMP) })
            engine = e
            e.start()
            val until0 = System.currentTimeMillis() + 60_000
            while ((e.shared.files.value.isEmpty() || e.advertisedTcpPort() != public) && System.currentTimeMillis() < until0) Thread.sleep(200)
            assertEquals("eMule annonce le port public donné par la box", public, e.advertisedTcpPort())
            val k = e.shared.files.value.single().known
            val fake = FakeEd2kServer("faux", sources = { listOf(lan.address to public) }, bind = lan)
            fakes += fake
            val incoming = File(root, "amule-recus").apply { mkdirs() }
            val target = File(incoming, "redirige.bin")
            val (ec, restarts) = amuleFetches(target, k.size, port) {
                val (_, ec) = startAmule(incoming, listOf(ServerEntry("faux", lan.hostAddress, fake.port)))
                Thread.sleep(2_000)
                val logins = fake.logins.get()
                amulecmd(ec, "connect ${lan.hostAddress}:${fake.port}")
                val until1 = System.currentTimeMillis() + 30_000
                while (fake.logins.get() == logins && System.currentTimeMillis() < until1) Thread.sleep(200)
                assertTrue("aMule ne s'est pas connecté au faux serveur\n" + amuleLog(), fake.logins.get() > logins)
                if (target.length() != k.size) amulecmd(ec, "add ed2k://|file|redirige.bin|${k.size}|${k.md4Hex}|/|sources,${lan.hostAddress}:$public|/")
                ec
            }
            val journal = fr.lillite.partage.core.Journal.recent().takeLast(100).joinToString("\n")
            assertArrayEquals(
                listOf("redirige.bin reçu par aMule par le port public $public (redémarrages : $restarts)", amulecmd(ec, "show dl") + amuleLog(), "--- notre journal ---", journal).joinToString("\n"),
                random, target.takeIf { it.isFile }?.readBytes(),
            )
            assertTrue("les octets sont passés par la redirection : ${forwarded.get()}", forwarded.get() >= random.size)
        } finally {
            runCatching { forward.close() }
            nat.close()
        }
    }

    /**
     * aMule downloads [target] ([size] bytes) from us; [launch] starts it and returns its EC port.
     * Restarted on aMule's own Asio stall (see [AmuleStallWatch]); left to finish its « Completing ».
     * Returns the last EC port and the restarts made.
     */
    private fun amuleFetches(target: File, size: Long, port: Int, launch: () -> Int): Pair<Int, Int> {
        var ec = launch()
        val watch = AmuleStallWatch(port)
        val nudge = AmuleCompletionNudge(target.parentFile, { amulecmd(ec, it) })
        var restarts = 0
        val until = System.currentTimeMillis() + 300_000
        while (System.currentTimeMillis() < until && target.length() != size) {
            Thread.sleep(1_000)
            nudge.check()
            if (restarts < 30 && watch.stalled()) {
                restarts++
                println("aMule ne lit plus sa connexion (bogue Asio d'aMule 2.3.3) : redémarrage $restarts")
                amule?.let { p -> p.destroy(); if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroyForcibly() }
                watch.reset()
                ec = launch()
            }
        }
        val until3 = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < until3 && target.length() != size && "Completing" in amulecmd(ec, "show dl")) Thread.sleep(2_000)
        return ec to restarts
    }

    /** A NAT-PMP « box » on the loopback that gives [public] for any TCP port asked (the UDP ones as asked). */
    private fun natPmpGiving(public: Int): java.net.DatagramSocket {
        val nat = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
        Thread({
            val buf = ByteArray(64)
            while (!nat.isClosed) {
                val pk = java.net.DatagramPacket(buf, buf.size)
                if (runCatching { nat.receive(pk) }.isFailure) break
                natPmpAnswer(buf.copyOf(pk.length), public)?.let { answer ->
                    runCatching { nat.send(java.net.DatagramPacket(answer, answer.size, pk.socketAddress)) }
                }
            }
        }, "faux-nat-pmp").apply { isDaemon = true; start() }
        return nat
    }

    private fun natPmpAnswer(req: ByteArray, public: Int): ByteArray? {
        if (req[0].toInt() != 0) return null
        if (req.size == 2) return java.nio.ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(5).put(byteArrayOf(198.toByte(), 51, 100, 9)).array()
        val b = java.nio.ByteBuffer.wrap(req)
        val ext = if (req[1].toInt() == 2) public.toShort() else b.getShort(6)
        return java.nio.ByteBuffer.allocate(16).put(0).put((128 + req[1]).toByte()).putShort(0).putInt(5).putShort(b.getShort(4)).putShort(ext).putInt(7200).array()
    }

    /** The box's forwarding: [lan]:[public] to [lan]:[port]; [count] adds the bytes sent back (our upload). */
    private fun forwarder(lan: java.net.InetAddress, public: Int, port: Int, count: java.util.concurrent.atomic.AtomicLong): ServerSocket {
        val forward = ServerSocket(public, 10, lan)
        Thread({
            while (!forward.isClosed) {
                val inside = runCatching { forward.accept() }.getOrNull() ?: break
                val to = runCatching { java.net.Socket(lan, port) }.getOrNull()
                if (to == null) inside.close() else { pump(inside, to, null); pump(to, inside, count) }
            }
        }, "redirection-accept").apply { isDaemon = true; start() }
        return forward
    }

    private fun pump(a: java.net.Socket, b: java.net.Socket, count: java.util.concurrent.atomic.AtomicLong?) = Thread({
        runCatching {
            val buf = ByteArray(65536)
            var n = a.getInputStream().read(buf)
            while (n >= 0) {
                b.getOutputStream().write(buf, 0, n)
                count?.addAndGet(n.toLong())
                n = a.getInputStream().read(buf)
            }
        }
        runCatching { a.close() }; runCatching { b.close() }
    }, "redirection").apply { isDaemon = true; start() }

    /**
     * A private IPv4 address (10/8, 172.16/12, 192.168/16) of this machine, if any. Never one
     * ending in .0 (some CI machines have 10.0.130.0): eD2k IDs are little-endian IPs, and an
     * ID below 2^24 is a low ID, so aMule drops such a source as unreachable. The addresses
     * the CI adds on lo (10.77.0.x) come first.
     */
    private fun lanAddress(): java.net.Inet4Address? =
        java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()).filter { it.isUp }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
            .filter { it.isSiteLocalAddress && it.address[3] != 0.toByte() }
            .sortedBy { if (it.hostAddress.startsWith("10.77.0.")) 0 else 1 }
            .firstOrNull()

    private companion object {
        const val EC_PASSWORD = "interop"
    }
}
