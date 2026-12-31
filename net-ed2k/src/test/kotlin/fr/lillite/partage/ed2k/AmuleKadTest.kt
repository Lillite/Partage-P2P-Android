package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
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
 * Kad against a real aMule: three nodes on a private network made of loopback aliases
 * (aMule on 10.77.0.1, our engines on 10.77.0.2 and 10.77.0.3; aMule keeps one contact per
 * address). Skipped without aMule or without the aliases (see emule-avancement in the notes:
 * `lo:7`…`lo:9` created with SIOCSIFADDR).
 */
class AmuleKadTest {
    private lateinit var root: File
    private var amule: Process? = null
    private val engines = java.util.concurrent.CopyOnWriteArrayList<Ed2kEngine>()

    private fun have(cmd: String) = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, cmd).canExecute() }
    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("aMule absent : test Kad ignoré", have("amuled") && have("amulecmd"))
        assumeTrue("adresses 10.77.0.1-3 absentes : test Kad ignoré", listOf(AMULE, NODE_A, NODE_B).all { bindable(it) })
        root = Files.createTempDirectory("amule-kad").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        amule?.let { p ->
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        if (::root.isInitialized) {
            // aMule's logs of the last run, for diagnosis
            runCatching {
                val keep = File(System.getProperty("java.io.tmpdir"), "amule-kad-last").apply { deleteTree()
                    mkdirs() }
                File(root, "amuled.log").copyTo(File(keep, "amuled.log"), true)
                File(root, "amule/logfile").copyTo(File(keep, "logfile"), true)
            }
            root.deleteTree()
        }
    }

    /** amuled with Kad only, bound to [AMULE]; returns its Kad (UDP) port and EC port. */
    private fun startAmule(): Pair<Int, Int> {
        val cfg = File(root, "amule").apply { mkdirs() }
        val incoming = File(root, "amule-recus").apply { mkdirs() }
        val tmp = File(root, "amule-tmp").apply { mkdirs() }
        val udp = freeUdp(AMULE)
        val ec = freeTcp("127.0.0.1")
        val password = MessageDigest.getInstance("MD5").digest(EC_PASSWORD.toByteArray()).joinToString("") { "%02x".format(it) }
        File(cfg, "amule.conf").writeText(
            """
            [eMule]
            Nick=kad
            Address=$AMULE
            Port=${AmulePorts.tcp(AMULE, reserved = setOf(udp))}
            UDPPort=$udp
            UDPEnable=1
            NewVersionCheck=0
            GeoIPEnabled=0
            Ed2kServersUrl=
            KadNodesUrl=
            Autoconnect=1
            Reconnect=1
            ConnectToED2K=0
            ConnectToKad=1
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
            VerboseDebug=1
            VerboseDebugLogfile=1
            [Debug]
            Cat_General=1
            Cat_ED2k Client=1
            Cat_Local Client Protocol=1
            Cat_Remote Client Protocol=1
            Cat_ListenSocket=1
            Cat_Client Kademlia UDP=1
            Cat_Kademlia Main Thread=1
            Cat_Kademlia Preferences=1
            Cat_Kademlia Indexing=1
            Cat_Kademlia Search=1
            [ExternalConnect]
            AcceptExternalConnections=1
            ECAddress=127.0.0.1
            ECPort=$ec
            ECPassword=$password
            [WebServer]
            Enabled=0
            """.trimIndent() + "\n",
        )
        val cmd = listOf("amuled", "-c", cfg.absolutePath, "-o")
        // AMULE_STRACE=file traces aMule's connects (diagnosis only)
        val trace = System.getenv("AMULE_STRACE")?.let { listOf("strace", "-f", "-e", "trace=connect,sendto", "-o", it) } ?: emptyList()
        amule = ProcessBuilder(trace + cmd)
            .redirectErrorStream(true)
            .redirectOutput(File(root, "amuled.log"))
            .start()
        return udp to ec
    }

    private fun amulecmd(ec: Int, cmd: String): String {
        val p = ProcessBuilder("amulecmd", "-h", "127.0.0.1", "-p", ec.toString(), "-P", EC_PASSWORD, "-c", cmd)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        return out
    }

    private fun amuleLog(): String = runCatching { File(root, "amule/logfile").readText().takeLast(4_000) }.getOrDefault("(pas de journal aMule)")

    private fun engine(name: String, address: String, security: SecurityConfig = SecurityConfig()): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(address), kadPort = freeUdp(address), kad = true, portMapping = false, kadLan = true),
            bindAddress = { InetAddress.getByName(address) },
            security = { security },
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
     * The Partage P2P directory: A signs up (country shown, file count hidden), aMule stores the
     * profile under the directory keyword with the tags it does not know, and B lists A.
     */
    @Test fun directoryProfileThroughAmule() = runBlocking {
        val (amuleKad, _) = startAmule()
        Thread.sleep(3_000)
        val profile = DirectoryConfig(enabled = true, pseudo = "Lecteur du soir", showFileCount = false, showCountry = true, country = "FR", openList = true)
        val a = engine("a", NODE_A, SecurityConfig(directory = profile))
        val b = engine("b", NODE_B)
        a.kadPublisher.minContacts = 1
        b.start()
        a.start()
        assertTrue(b.kadBootstrap(AMULE, amuleKad))
        Thread.sleep(2_000)
        assertTrue(a.kadBootstrap(AMULE, amuleKad))
        waitFor("adresse de A vue par Kad", 90_000, { amuleLog() }) { a.kadExternalAddress == NODE_A }
        waitFor("fiche de A publiée", 120_000, { a.directory.state.value.toString() + "\n" + amuleLog() }) { a.directory.state.value.storedOn >= 1 }
        val found = b.directoryRefresh()
        val me = found.singleOrNull { it.pseudo == "Lecteur du soir" }
        assertTrue("B trouve A dans l'annuaire : $found", me != null)
        assertEquals(NODE_A, me!!.host)
        assertEquals("FR", me.country)
        assertEquals(null, me.fileCount)
        assertTrue(me.openList)
    }

    /**
     * A shares a file; Kad tells A its TCP port is open (aMule and B connect and acknowledge);
     * A publishes keywords and source; aMule stores them; B finds the file by keyword and
     * downloads it from A with Kad as its only source.
     */
    @Test fun publishesFindsAndDownloadsThroughKad() = runBlocking {
        val (amuleKad, ec) = startAmule()
        Thread.sleep(3_000)

        val a = engine("a", NODE_A)
        val data = ByteArray(3_000_000).also { java.util.Random(7).nextBytes(it) }
        File(root, "a/recus/kad-publication-alpha.bin").writeBytes(data)
        val b = engine("b", NODE_B)
        a.kadPublisher.minContacts = 1
        b.start()
        a.start()
        waitFor("hachage chez A", 60_000) { a.shared.files.value.isNotEmpty() }
        val known = a.shared.files.value.single().known

        assertTrue(b.kadBootstrap(AMULE, amuleKad))
        Thread.sleep(2_000)
        assertTrue(a.kadBootstrap(AMULE, amuleKad))

        // Firewall check: aMule connects to A's TCP port and acknowledges over UDP.
        waitFor("test de pare-feu Kad de A", 90_000, { "état ${a.kadTcpFirewalled}\n" + amuleLog() }) { a.kadTcpFirewalled == false }
        assertEquals("adresse vue par Kad", NODE_A, a.kadExternalAddress)

        // Publishing: keywords "kad", "publication", "alpha" and the source, stored on aMule (and B).
        waitFor("publication Kad de A", 120_000, { a.kadPublisher.stats().toString() + "\n" + amuleLog() }) {
            val st = a.kadPublisher.stats()
            st.keywordsPublished == 3 && st.sourcesPublished == 1
        }
        val st = a.kadPublisher.stats()
        assertTrue("stockés par au moins un nœud : ${st.recent}", st.recent.all { it.stored >= 1 })

        // B searches with two words: Kad asks for one and filters on the other.
        val hits = b.kadSearch.search(SearchQuery("publication alpha")).toList()
        assertTrue("B trouve le fichier par Kad : $hits", hits.any { it.link.contains(known.md4Hex, ignoreCase = true) })

        // The search expression and our own filter: a missing word or the wrong type finds nothing.
        // aMule answers 3 keyword searches a minute per IP (PacketTracking.cpp), and ours keep 22 s apart: hence the pause.
        assertTrue(b.kadSearch.search(SearchQuery("publication beta")).toList().isEmpty())
        assertTrue(b.kadSearch.search(SearchQuery("publication", category = Category.VIDEO)).toList().isEmpty())
        Thread.sleep(70_000)
        assertTrue(b.kadSearch.search(SearchQuery("alpha", extension = "bin", minSize = 1_000_000)).toList().isNotEmpty())
        assertTrue(b.kadSearch.search(SearchQuery("alpha NOT beta")).toList().isNotEmpty())

        // Notes: A rates and comments its file, aMule stores the note, B reads it.
        a.setNote(known.md4Hex, 4, "Très bonne copie")
        waitFor("publication des notes", 60_000, { a.kadPublisher.stats().toString() }) { a.kadPublisher.stats().notesPublished == 1 }
        val notes = b.kadNotes(known.md4Hex, known.size)
        assertEquals("notes lues par B : $notes", listOf(4 to "Très bonne copie"), notes.map { it.rating to it.comment })

        // B downloads with Kad as the only source.
        b.add(Links.parse(known.link())!!)
        val got = File(root, "b/recus/kad-publication-alpha.bin")
        waitFor("téléchargement par les sources Kad", 180_000, { b.transfers.value.toString() }) { b.transfers.value.firstOrNull()?.state == TransferState.FINISHED }
        assertArrayEquals(data, got.readBytes())
    }

    /**
     * Buddies and callbacks between our own nodes (aMule 2.3.3 never puts private addresses in
     * its Kad table, so it cannot be a buddy on this test network): A is firewalled (forced) and
     * takes B as buddy; A publishes a type 3 source pointing to B; C finds it, sends
     * KADEMLIA_CALLBACK_REQ to B, B relays OP_CALLBACK to A over TCP, A connects to C, and C
     * downloads. The packet layouts are aMule's (KademliaUDPListener.cpp, ClientList.cpp).
     */
    @Test fun firewalledSourceThroughBuddy() = runBlocking {
        val a = engine("a", AMULE)
        val data = ByteArray(2_000_000).also { java.util.Random(11).nextBytes(it) }
        File(root, "a/recus/buddy-rappel-gamma.bin").writeBytes(data)
        val b = engine("b", NODE_A)
        val c = engine("c", NODE_B)
        a.kadPublisher.minContacts = 1
        c.buddy.enabled = false // B must be the buddy
        a.buddy.searchEvery = 20_000
        listOf(a, b, c).forEach { it.start() }
        a.kadForceFirewalled(true)
        waitFor("hachage chez A", 60_000) { a.shared.files.value.isNotEmpty() }
        val known = a.shared.files.value.single().known
        val ports = mapOf(a to (AMULE to a.kadUdpPort), b to (NODE_A to b.kadUdpPort), c to (NODE_B to c.kadUdpPort))
        for (x in ports.keys) for (y in ports.keys) if (x !== y) assertTrue(x.kadBootstrap(ports.getValue(y).first, ports.getValue(y).second))

        waitFor("B joignable", 90_000) { b.kadTcpFirewalled == false }
        waitFor("C joignable", 90_000) { c.kadTcpFirewalled == false }
        waitFor("buddy de A", 120_000, { a.buddy.state().toString() + " / " + b.buddy.state() }) { a.buddy.state().ourBuddy?.startsWith(NODE_A) == true }
        assertTrue("B sert A : ${b.buddy.state()}", b.buddy.state().servedClient?.startsWith(AMULE) == true)
        waitFor("source publiée par A (type 3)", 120_000, { a.kadPublisher.stats().toString() }) { a.kadPublisher.stats().sourcesPublished == 1 }

        c.add(Links.parse(known.link())!!)
        val got = File(root, "c/recus/buddy-rappel-gamma.bin")
        waitFor("téléchargement par rappel via le buddy", 180_000, { c.transfers.value.toString() + " " + a.buddy.state() + " " + b.buddy.state() }) {
            c.transfers.value.firstOrNull()?.state == TransferState.FINISHED
        }
        assertArrayEquals(data, got.readBytes())
        assertTrue("rappel relayé par B : ${b.buddy.state()}", b.buddy.state().callbacksRelayed >= 1)
        assertTrue("rappel reçu par A : ${a.buddy.state()}", a.buddy.state().callbacksReceived >= 1)
    }

    private companion object {
        const val EC_PASSWORD = "kad"
        const val AMULE = "10.77.0.1"
        const val NODE_A = "10.77.0.2"
        const val NODE_B = "10.77.0.3"
    }
}
