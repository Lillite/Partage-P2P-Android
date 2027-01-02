package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ed2k.SourceDirigee.Companion.BLOCK
import org.dkf.jed2k.Peer
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.PeerConnection.PeerSpeed
import org.dkf.jed2k.PiecePicker
import org.dkf.jed2k.Policy
import org.dkf.jed2k.QueuedSources
import org.dkf.jed2k.Session
import org.dkf.jed2k.Time
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.data.PieceBlock
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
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
import kotlin.concurrent.thread

/** VT-E1 à VT-E6 et VT-E20 à VT-E22 : ce qui plafonnait la réception eMule, un essai par comportement. */
class VitesseEmuleTest {
    private lateinit var root: File
    private val closers = mutableListOf<AutoCloseable>()

    @Before fun setUp() {
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", listOf(SOURCE, US).all { a -> runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess })
        root = Files.createTempDirectory("vitesse-emule").toFile()
    }

    @After fun tearDown() {
        closers.asReversed().forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private val tcp by lazy {
        ServerSocket().use { s ->
            s.bind(InetSocketAddress(US, 0))
            s.localPort
        }
    }

    private fun engine(bufferMb: Int = 32, kad: Boolean = false): Ed2kEngine = Ed2kEngine(
        dataDir = File(root, "data"),
        downloadDir = File(root, "recus").apply { mkdirs() },
        serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
        bundledNodes = { null },
        options = Ed2kOptions(
            tcpPort = tcp, kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
            kad = kad, kadLan = kad, portMapping = false, diskBufferMb = bufferMb,
        ),
        bindAddress = { InetAddress.getByName(US) },
    ).also {
        closers += AutoCloseable { it.close() }
        it.start()
        // joignable : la connexion d'une source qui nous met en file n'est pas gardée
        if (kad) it.kadForceFirewalled(false)
    }

    private fun session(e: Ed2kEngine) = Ed2kEngine::class.java.getDeclaredField("session").apply { isAccessible = true }.get(e) as Session

    private fun source(f: FichierInvente, id: Int = 1, onAsk: (SourceDirigee.Lien, List<IntRange>) -> Unit) = SourceDirigee(SOURCE, f, id, onAsk).also { closers += it }

    private fun add(e: Ed2kEngine, f: FichierInvente, vararg from: SourceDirigee) = kotlinx.coroutines.runBlocking { e.add(checkNotNull(Links.parse(f.link(from.toList())))) }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < until) {
            if (ok()) return
            Thread.sleep(20)
        }
        throw AssertionError("$what : délai dépassé")
    }

    private fun waitForTheFile(e: Ed2kEngine, f: FichierInvente, timeoutMs: Long) {
        waitFor("fichier entier", timeoutMs) { e.transfers.value.any { it.progress >= 1f } }
        assertArrayEquals("contenu", f.data, File(root, "recus/vitesse.bin").readBytes())
    }

    @Test fun e1BuffersComeBackAsSoonAsTheyAreWritten() {
        val f = FichierInvente(3 * PART)
        val e = engine(bufferMb = 4)
        val t0 = System.nanoTime()
        add(e, f, *Array(4) { i -> source(f, i) { l, r -> r.forEach { l.plain(it) } } })
        waitForTheFile(e, f, 60_000)
        val ms = (System.nanoTime() - t0) / 1_000_000
        // 27,8 Mio par 4 Mio de tampons : au moins 7 s quand ils revenaient une fois par seconde
        assertTrue("reçu en $ms ms", ms < 6_500)
    }

    @Test fun e2TheFasterTheSourceTheMoreIsAskedAhead() {
        val kib = 1024L
        assertEquals("inconnue : trois, comme avant", 3, PeerConnection.requestDepth(0, false))
        assertEquals("lente", 1, PeerConnection.requestDepth(3 * kib, true))
        assertEquals("un peu moins lente", 2, PeerConnection.requestDepth(8 * kib, true))
        assertEquals("ordinaire", 3, PeerConnection.requestDepth(100 * kib, true))
        assertEquals("une seconde d'avance", 7, PeerConnection.requestDepth(1024 * kib, true))
        assertEquals("jamais plus que les neuf d'eMule", 9, PeerConnection.requestDepth(1 shl 30, true))
    }

    @Test fun e2AFastFarSourceIsAskedUpToNineBlocks() {
        val f = FichierInvente(4 * PART)
        var waiting = 0
        var most = 0
        val lock = Any()
        val s = source(f) { l, r ->
            synchronized(lock) {
                waiting += r.size
                most = maxOf(most, waiting)
            }
            // chaque bloc part 100 ms après sa demande, sans attendre les autres
            thread(isDaemon = true) {
                Thread.sleep(100)
                runCatching {
                    r.forEach {
                        // compté parti avant l'envoi : la demande suivante peut arriver avant la fin de celui-ci
                        synchronized(lock) { waiting-- }
                        synchronized(l.socket) { l.plain(it) }
                    }
                }
            }
        }
        val e = engine()
        add(e, f, s)
        waitForTheFile(e, f, 60_000)
        assertTrue("blocs demandés d'avance : $most", most in 6..9)
        assertEquals("aucun bloc demandé deux fois", s.asked.size, s.asked.toSet().size)
    }

    private fun peer(n: Int) = Peer(Endpoint.fromString("10.77.0.$n", 4662))
    private fun PiecePicker.ask(n: Int, blocks: Int, speed: PeerSpeed) = ArrayList<PieceBlock>().also { pickPieces(it, blocks, peer(n), speed) }

    @Test fun e3ANewPartComesBeforeAskingTwice() {
        val picker = PiecePicker(8, 50)
        // cinq parties entamées, tous leurs blocs demandés à des sources lentes
        val first = (1..5).flatMap { picker.ask(it, 50, PeerSpeed.SLOW) }.toSet()
        assertEquals(250, first.size)
        val fast = picker.ask(9, 9, PeerSpeed.FAST)
        assertEquals(9, fast.size)
        assertTrue("blocs déjà en route demandés de nouveau : $fast", fast.none { it in first })
        // plus rien de neuf : alors seulement, ceux des sources lentes
        picker.ask(6, 141, PeerSpeed.SLOW)
        assertEquals("dernier recours", 9, picker.ask(10, 9, PeerSpeed.FAST).size)
    }

    @Test fun e4MemoryRunningOutLosesNoSource() {
        val f = FichierInvente(4 * PART)
        val e = engine(bufferMb = 32)
        val pool = session(e).buffers()
        val asked = pool.maxBuffersCount
        pool.memoryForTests = 6
        val sources = Array(20) { i -> source(f, i) { l, r -> r.forEach { l.plain(it, rate = 2 shl 20) } } }
        add(e, f, *sources)
        waitFor("mémoire à bout", 20_000) { pool.maxBuffersCount < asked }
        assertTrue("limite ramenée à ce que la mémoire permet : ${pool.maxBuffersCount}", pool.maxBuffersCount <= 8)
        waitFor("tous les blocs demandés", 60_000) { sources.flatMap { it.asked }.toSet().size >= f.data.size / BLOCK }
        assertEquals("sources perdues", 0, sources.sumOf { s -> maxOf(0, s.connections - 1) })
        waitForTheFile(e, f, 60_000)
    }

    @Test fun e5SlowSourcesShareTheBuffers() {
        val f = FichierInvente(8 * PART)
        // 60 sources à 20 Kio/s pour 21 tampons : chacune gardait le sien 10 s par bloc
        val sources = Array(60) { i -> source(f, i) { l, r -> r.forEach { l.plain(it, rate = 20 * 1024) } } }
        val e = engine(bufferMb = 4)
        add(e, f, *sources)
        waitFor("60 sources qui envoient", 20_000) { sources.all { it.asked.isNotEmpty() } }
        Thread.sleep(6_000)
        val fed = e.sources(f.hex).count { it.downloaded > 40 * 1024 }
        assertTrue("sources reçues en même temps : $fed", fed >= 55)
    }

    @Test fun e5ABlockReceivedInPiecesIsWhole() {
        val f = FichierInvente(90 * BLOCK)
        val sources = Array(30) { i -> source(f, i) { l, r -> r.forEach { l.plain(it, rate = 60 * 1024) } } }
        val e = engine(bufferMb = 4)
        add(e, f, *sources)
        waitForTheFile(e, f, 60_000)
        assertTrue("aucun tampon prêté", session(e).partsWritten > 0)
    }

    @Test fun e5PausingWhileBuffersAreLentLosesNothing() {
        val f = FichierInvente(60 * BLOCK)
        val sources = Array(40) { i -> source(f, i) { l, r -> r.forEach { l.plain(it, rate = 100 * 1024) } } }
        val e = engine(bufferMb = 4)
        add(e, f, *sources)
        repeat(4) {
            Thread.sleep(1_500)
            e.pause(f.hex)
            Thread.sleep(200)
            e.resume(f.hex)
        }
        waitForTheFile(e, f, 90_000)
        val pool = session(e).buffers()
        waitFor("tampons tous rendus : $pool", 10_000) { pool.allocatedBuffersCount == 0 }
    }

    @Test fun e6BuffersNeverTakeMoreThanHalfTheMemory() {
        val pool = session(engine(bufferMb = 512)).buffers()
        assertTrue("${pool.maxBuffersCount} tampons", pool.maxBuffersCount.toLong() * BLOCK <= Runtime.getRuntime().maxMemory() / 2)
    }

    @Test fun e20TheRestOfACompressedBlockAfterANewTurnIsSkipped() {
        val f = FichierInvente(6 * BLOCK, mou = true)
        var turns = 0
        val s = source(f) { l, r ->
            if (turns == 0 && r.isNotEmpty()) {
                turns = 1
                l.packed(r[0]) { it < 3 }
                l.endOfTurn(rank = 2)
                l.accept()
                // le reste du bloc, encore en route, arrive après la nouvelle place
                Thread.sleep(300)
                l.packed(r[0]) { it >= 3 }
            } else {
                r.forEach { l.packed(it) }
            }
        }
        val e = engine()
        add(e, f, s)
        waitForTheFile(e, f, 30_000)
        assertEquals("une seule connexion", 1, s.connections)
    }

    @Test fun e20TheDelayIsKeptWhenTheSourceCameToUs() {
        val f = FichierInvente(6 * BLOCK)
        val s = source(f) { l, r ->
            l.plain(r[0])
            l.endOfTurn(rank = 4)
        }
        val e = engine(kad = true)
        add(e, f, s)
        waitFor("premier tour fini", 20_000) { session(e).queued.size() == 1 }
        waitFor("connexion fermée", 20_000) { s.links.all { it.closed } }
        s.callUs(InetSocketAddress(US, tcp))
        waitFor("second tour", 20_000) { s.connections == 2 && s.asked.size > 4 }
        waitFor("de nouveau en file", 20_000) { session(e).queued.size() == 1 }
        val next = listed(e, f, s).nextConnection
        assertTrue("prochain contact dans ${(next - Time.currentTime()) / 1000} s", next > Time.currentTime() + QueuedSources.MIN_REQUEST)
    }

    /** La fiche de la source à l'adresse où nous la joignons. */
    private fun listed(e: Ed2kEngine, f: FichierInvente, s: SourceDirigee): Peer {
        val all = Session::class.java.getDeclaredField("transfers").apply { isAccessible = true }.get(session(e)) as Map<*, *>
        val policy = Transfer::class.java.getDeclaredField("policy").apply { isAccessible = true }.get(all[Hash.fromString(f.hex)]) as Policy
        return checkNotNull(policy.findPeer(Endpoint.fromString(s.host, s.port)))
    }

    @Test fun e20AnAnswerOverUdpPutsOffTheTcpAsk() {
        val f = FichierInvente(6 * BLOCK)
        val s = source(f) { l, r ->
            l.plain(r[0])
            l.endOfTurn(rank = 4)
        }
        val e = engine(kad = true)
        add(e, f, s)
        waitFor("en file", 20_000) { session(e).queued.size() == 1 }
        val q = session(e).queued.snapshot().single().apply { udpPort = 4672 }
        val from = InetSocketAddress(SOURCE, 4672)
        val onUdp = QueuedSources::class.java.getDeclaredMethod("onUdp", java.lang.Byte.TYPE, ByteArray::class.java, InetSocketAddress::class.java).apply { isAccessible = true }
        for (op in listOf(QueuedSources.OP_REASKACK, QueuedSources.OP_QUEUEFULL)) {
            // l'heure prévue au moment du rang, une demande UDP plus tard
            listed(e, f, s).nextConnection = Time.currentTime() + Time.minutes(1)
            assertEquals(true, onUdp.invoke(session(e).queued, op, byteArrayOf(0, 0, 3, 0), from))
            assertTrue("redemande TCP après les essais UDP", listed(e, f, s).nextConnection > q.nextReask + Time.seconds(90))
        }
    }

    @Test fun e21ASilentSourceDoesNotHoldTheEndOfTheFile() {
        val f = FichierInvente(4 * BLOCK)
        val mute = source(f, 1) { _, _ -> }
        val e = engine()
        add(e, f, mute)
        waitFor("trois blocs chez la source muette", 20_000) { mute.asked.size == 3 }
        // aussi lente que l'autre aux yeux du moteur : elle n'avait jamais ces blocs
        val slow = source(f, 2) { l, r -> r.forEach { l.plain(it, rate = 200 * 1024) } }
        e.addSources(f.hex, listOf("${slow.host}:${slow.port}"))
        waitFor("dernier bloc libre reçu", 20_000) { slow.asked.isNotEmpty() }
        // la source muette n'est coupée qu'au bout de son délai, bien plus long
        waitForTheFile(e, f, 15_000)
        assertEquals("gardée en attendant, pas recontactée", 1, slow.connections)
    }

    @Test fun e22ABlockCutShortIsFinishedNotStartedAgain() {
        val f = FichierInvente(3 * BLOCK)
        val cut = source(f, 1) { l, r ->
            l.plain(r[0].first until r[0].first + 100_000)
            Thread.sleep(500)
            l.socket.close()
        }
        val e = engine()
        add(e, f, cut)
        waitFor("coupure", 20_000) { cut.links.any { it.closed } }
        Thread.sleep(500)
        val other = source(f, 2) { l, r -> r.forEach { l.plain(it) } }
        e.addSources(f.hex, listOf("${other.host}:${other.port}"))
        waitForTheFile(e, f, 30_000)
        val rest = other.asked.first { it.last == BLOCK - 1 }
        assertEquals("seule la fin du bloc est demandée", 100_000, rest.first)
    }

    @Test fun e21AnIdleSourceTakesOverFromAMuchSlowerOne() {
        val f = FichierInvente(8 * BLOCK)
        // 10 Kio/s : une minute pour ses trois blocs, sans jamais se taire
        val slow = source(f, 1) { l, r -> r.forEach { l.plain(it, rate = 10 * 1024) } }
        val e = engine()
        add(e, f, slow)
        waitFor("trois blocs chez la source lente", 20_000) { slow.asked.size == 3 }
        val better = source(f, 2) { l, r -> r.forEach { l.plain(it, rate = 200 * 1024) } }
        e.addSources(f.hex, listOf("${better.host}:${better.port}"))
        waitForTheFile(e, f, 30_000)
        assertEquals("gardée jusqu'au bout", 1, better.connections)
    }

    @Test fun e21AnIdleSourceThatQueuesUsIsAskedNothing() {
        val f = FichierInvente(4 * BLOCK)
        val mute = source(f, 1) { _, _ -> }
        val e = engine(kad = true)
        add(e, f, mute)
        waitFor("trois blocs chez la source muette", 20_000) { mute.asked.size == 3 }
        // elle donne le bloc libre, puis notre rang, sans dire que le tour est fini
        val other = source(f, 2) { l, r ->
            r.forEach { l.plain(it) }
            Thread.sleep(500)
            l.send(0xC5, byteArrayOf(0x60, 9, 0) + ByteArray(10))
        }
        e.addSources(f.hex, listOf("${other.host}:${other.port}"))
        waitFor("en file", 20_000) { session(e).queued.size() == 1 }
        mute.close()
        Thread.sleep(3_000)
        assertEquals("demandes hors de notre tour : ${other.asked}", 1, other.asked.size)
    }

    @Test fun e22TheEndOfACutBlockMayComeCompressed() {
        val f = FichierInvente(3 * BLOCK, mou = true)
        val cut = source(f, 1) { l, r ->
            l.plain(r[0].first until r[0].first + 100_000)
            Thread.sleep(500)
            l.socket.close()
        }
        val e = engine()
        add(e, f, cut)
        waitFor("coupure", 20_000) { cut.links.any { it.closed } }
        Thread.sleep(500)
        val other = source(f, 2) { l, r -> r.forEach { l.packed(it) } }
        e.addSources(f.hex, listOf("${other.host}:${other.port}"))
        waitForTheFile(e, f, 30_000)
        assertEquals("fin du bloc seulement", 100_000, other.asked.first { it.last == BLOCK - 1 }.first)
    }

    private companion object {
        const val SOURCE = "10.77.0.1"
        const val US = "10.77.0.4"
        val PART = Ed2kHasher.PART_SIZE.toInt()
    }
}
