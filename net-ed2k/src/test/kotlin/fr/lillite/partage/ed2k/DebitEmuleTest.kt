package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.Constants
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

/**
 * ED-79 à ED-81 : ce qui freinait la réception eMule.
 *
 * 1. ED-79. Trois blocs demandés d'un coup, puis rien avant l'arrivée des trois : la source attendait un
 *    aller-retour tous les 540 Ko. Trois restent maintenant demandés en permanence, comme eMule et aMule.
 * 2. ED-80. Tous les tampons pris (blocs arrivés dans le désordre, beaucoup de sources) : la source suivante
 *    était fermée et perdue. Elle attend maintenant un tampon.
 * 3. ED-81. Au redémarrage, les blocs reçus au-delà du nombre de tampons étaient oubliés et téléchargés de nouveau.
 */
class DebitEmuleTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess

    @Before fun setUp() {
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", listOf(SOURCE, US).all { bindable(it) })
        root = Files.createTempDirectory("debit-emule").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    /** [diskBufferMb] 4 is the smallest setting: 21 buffers. */
    private fun engine(diskBufferMb: Int): Ed2kEngine {
        val e = Ed2kEngine(
            dataDir = File(root, "data"),
            downloadDir = File(root, "recus").apply { mkdirs() },
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(
                tcpPort = ServerSocket().use { s -> s.bind(InetSocketAddress(US, 0))
                    s.localPort },
                kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
                kad = false, portMapping = false, diskBufferMb = diskBufferMb,
            ),
            bindAddress = { InetAddress.getByName(US) },
        )
        engines += e
        e.start()
        return e
    }

    private fun add(e: Ed2kEngine, f: ContenuFactice, sources: List<FausseSource>) {
        kotlinx.coroutines.runBlocking { e.add(checkNotNull(Links.parse(f.link(sources)))) }
    }

    private fun waitFor(what: String, timeoutMs: Long, state: () -> String = { "" }, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(20)
        }
        throw AssertionError("$what : délai dépassé ${state()}")
    }

    private fun received(f: ContenuFactice) = File(root, "recus/debit.bin").takeIf { it.length() == f.data.size.toLong() }

    private fun waitForTheFile(e: Ed2kEngine, f: ContenuFactice, timeoutMs: Long) {
        waitFor("fichier entier", timeoutMs, { e.transfers.value.toString() }) { e.transfers.value.any { it.progress >= 1f } && received(f) != null }
        assertArrayEquals("contenu", f.data, received(f)!!.readBytes())
    }

    private fun source(f: ContenuFactice, id: Int, delayMs: Long = 0, blocks: Int = Int.MAX_VALUE, pauseMs: Long = 0, port: Int = 0, rate: Int = 0) =
        FausseSource(SOURCE, f, id, Envoi(delayMs, blocks, pauseMs, rate), port).also { closers += it }

    @Test fun aNewBlockIsAskedAsSoonAsOneCame() {
        val f = ContenuFactice(6 * BLOCK)
        // only the first block is sent: the next request must not wait for the two others
        val s = source(f, 1, blocks = 1)
        add(engine(32), f, listOf(s))
        waitFor("quatrième bloc demandé", 20_000, { "demandés : ${s.requested}" }) { s.requested.size >= 4 }
        assertEquals("trois blocs en attente, pas davantage", 4, s.requested.size)
        assertEquals("aucun bloc demandé deux fois", s.requested.toSet().size, s.requested.size)
    }

    /** BD-13, AE-6: a real source is counted for its origin once it answered, and its answer is dated by the calendar. */
    @Test fun aSourceThatAnswersIsCountedAndDated() {
        val f = ContenuFactice(6 * BLOCK)
        val s = source(f, 1, blocks = 1)
        val e = engine(32)
        val before = System.currentTimeMillis()
        add(e, f, listOf(s))
        waitFor("bloc demandé", 20_000) { s.asked.isNotEmpty() }
        assertEquals(listOf(SourceTally(SourceOrigin.LINK, 1, 1, 1, 1)), SourceTally.of(e.sources(f.hex)))
        e.close()
        engines.clear()
        val (_, answered, counted) = File(root, "data/sources-suivi/${f.hex}.src").readText().trim().split(' ')
        // the engine's own clock moves once a second
        assertTrue("dernière réponse : $answered", answered.toLong() in before - 2_000..System.currentTimeMillis())
        assertEquals("0", counted)
    }

    /** ED-90: a source that answered is known again after a restart, with the date of its answer. */
    @Test fun aSourceThatAnsweredIsKeptForTheNextRun() {
        val f = ContenuFactice(6 * BLOCK)
        val s = source(f, 1, blocks = 1)
        val before = System.currentTimeMillis()
        val e = engine(32)
        add(e, f, listOf(s))
        waitFor("bloc demandé", 20_000) { s.asked.isNotEmpty() }
        e.close()
        engines.clear()
        s.close()
        val again = engine(32)
        waitFor("source retrouvée", 20_000) { again.sources(f.hex).isNotEmpty() }
        val known = again.sources(f.hex).single()
        assertEquals(s.port, known.port)
        assertEquals(listOf(SourceOrigin.SAVED), known.origins)
        assertEquals("rien répondu depuis le redémarrage", false, known.reached)
        assertTrue("dernière réponse : ${known.lastSeen}", known.lastSeen in before - 2_000..System.currentTimeMillis())
    }

    /** ED-92: a source with a part of the file is asked for that part only, and the others for theirs. */
    @Test fun anIncompleteSourceIsAskedForWhatItHas() {
        val f = ContenuFactice(2 * Ed2kHasher.PART_SIZE.toInt() + 3 * BLOCK)
        val first = FausseSource(SOURCE, f, 1, Envoi(has = setOf(0))).also { closers += it }
        val others = FausseSource(SOURCE, f, 2, Envoi(has = setOf(1, 2))).also { closers += it }
        val e = engine(32)
        add(e, f, listOf(first, others))
        waitForTheFile(e, f, 60_000)
        fun parts(s: FausseSource) = s.requested.map { it / Ed2kHasher.PART_SIZE.toInt() }.toSet()
        assertEquals("première source", setOf(0), parts(first))
        assertEquals("seconde source", setOf(1, 2), parts(others))
    }

    @Test fun aFarSourceIsNotLeftIdle() {
        val f = ContenuFactice(32 * BLOCK)
        val s = source(f, 1, delayMs = 300, rate = 1 shl 20)
        val e = engine(32)
        add(e, f, listOf(s))
        waitFor("premier bloc demandé", 20_000) { s.asked.isNotEmpty() }
        val t0 = System.nanoTime()
        waitForTheFile(e, f, 60_000)
        val ms = (System.nanoTime() - t0) / 1_000_000
        // a round trip lost for every three blocks left it idle 3 s
        println("ED-79 : 32 blocs (6,2 Mo) d'une source de 1 Mio/s à 300 ms en $ms ms, ${f.data.size / 1024 * 1000L / ms} Kio/s, source sans demande ${s.idleMs} ms")
        assertTrue("source sans demande pendant ${s.idleMs} ms", s.idleMs < 1_500)
    }

    @Test fun moreSourcesThanBuffersAreAllKept() {
        val f = ContenuFactice(Ed2kHasher.PART_SIZE.toInt() * 4)
        // each block comes in two halves, so that 40 sources hold one each: twice the buffers there are
        val sources = (1..40).map { source(f, it, pauseMs = 700) }
        val e = engine(4)
        add(e, f, sources)
        // counted while blocks are left to ask: once there are none, a source with nothing more to give is closed on purpose
        val all = (f.data.size + BLOCK - 1) / BLOCK
        waitFor("tous les blocs demandés", 90_000, { e.transfers.value.toString() }) { sources.flatMap { it.asked }.toSet().size >= all }
        val lost = sources.count { it.lostWhileSending }
        waitForTheFile(e, f, 60_000)
        assertEquals("sources perdues faute de tampon", 0, lost)
        assertTrue("sources utilisées : ${sources.count { it.asked.isNotEmpty() }}", sources.count { it.asked.isNotEmpty() } > 25)
    }

    @Test fun everyBlockReceivedIsKeptAfterARestart() {
        val f = ContenuFactice(Ed2kHasher.PART_SIZE.toInt() * 2)
        val first = source(f, 1, blocks = 45)
        val e = engine(32)
        add(e, f, listOf(first))
        waitFor("45 blocs reçus", 40_000, { "${first.sent.size}" }) { first.sent.size == 45 && first.asked.size >= 47 }
        e.close()
        engines.clear()
        first.close()
        // the same source, whole this time (the engine knows it from before)
        val again = source(f, 1, port = first.port)
        // 21 buffers for the 45 blocks of an unfinished part to read back
        val e2 = engine(4)
        e2.addSources(f.hex, listOf("$SOURCE:${again.port}"))
        waitForTheFile(e2, f, 60_000)
        // the last ones may still have been on their way to the disk when the engine closed
        val twice = again.sent.filter { it in first.sent.take(43) }
        assertEquals("blocs téléchargés deux fois : $twice", 0, twice.size)
    }

    private companion object {
        val SOURCE: String = System.getProperty("vf.a", "10.77.0.1")
        val US: String = System.getProperty("vf.c", "10.77.0.4")
        const val BLOCK = Constants.BLOCK_SIZE_INT
    }
}
