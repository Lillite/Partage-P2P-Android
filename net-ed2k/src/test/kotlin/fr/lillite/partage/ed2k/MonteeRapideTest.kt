package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.StatChannelAccess
import org.junit.After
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

/** VT-E7 et VT-E24 à VT-E27 : ce qui séparait l'ajout d'un fichier eMule de sa pleine vitesse. */
class MonteeRapideTest {
    private lateinit var root: File
    private val closers = mutableListOf<AutoCloseable>()

    @Before fun setUp() {
        val there = listOf(SOURCE, US).all { a -> runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess }
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", there)
        root = Files.createTempDirectory("montee-rapide").toFile()
    }

    @After fun tearDown() {
        closers.asReversed().forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(perSecond: Int, halfOpen: Int): Ed2kEngine {
        val e = Ed2kEngine(
            File(root, "data"), File(root, "recus").apply { mkdirs() }, ServerList(File(root, "data/server.met"), { emptyList() }), { null },
            options = Ed2kOptions(
                tcpPort = ServerSocket().use { s ->
                    s.bind(InetSocketAddress(US, 0))
                    s.localPort
                },
                kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
                kad = false, portMapping = false, connections = 2_000, connectionsPerSecond = perSecond, halfOpen = halfOpen,
            ),
            bindAddress = { InetAddress.getByName(US) },
        )
        closers += AutoCloseable { e.close() }
        e.start()
        Thread.sleep(1_500)
        return e
    }

    private fun source(f: ContenuFactice, id: Int, how: Envoi = Envoi(blocks = 0)) = FausseSource(SOURCE, f, id, how).also { closers += it }

    private fun mute() = SourceMuette(SOURCE).also { closers += it }

    private fun give(e: Ed2kEngine, f: ContenuFactice, all: List<String>) = all.chunked(100).forEach { e.addSources(f.hex, it) }

    private fun add(e: Ed2kEngine, f: ContenuFactice) = kotlinx.coroutines.runBlocking {
        e.add(checkNotNull(Links.parse("ed2k://|file|debit.bin|${f.data.size}|${f.hex}|/")))
    }

    private fun tried(e: Ed2kEngine, f: ContenuFactice) = e.sources(f.hex).count { it.connected || it.failures > 0 }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean): Long {
        val from = System.nanoTime()
        while ((System.nanoTime() - from) / 1_000_000 < timeoutMs) {
            if (ok()) return (System.nanoTime() - from) / 1_000_000
            Thread.sleep(20)
        }
        throw AssertionError("$what : délai dépassé")
    }

    /** VT-E7: ten silent sources hold the ten places; the good one came after them and waited 30 s. */
    @Test fun e7SilentSourcesGiveTheirPlaceToOneNeverTried() {
        val f = ContenuFactice(6 * BLOCK)
        val e = engine(perSecond = 20, halfOpen = 10)
        add(e, f)
        e.addSources(f.hex, List(10) { mute() }.map { "${it.host}:${it.port}" })
        Thread.sleep(1_500)
        val good = source(f, 1)
        e.addSources(f.hex, listOf("${good.host}:${good.port}"))
        waitFor("la bonne source est contactée", 8_000) { good.asked.isNotEmpty() }
        assertTrue("une seule place rendue", e.sources(f.hex).count { it.failures > 0 } <= 1)
    }

    /** VT-E7: nobody waits for their place: they keep the whole delay. */
    @Test fun e7SilentSourcesKeepTheirDelayWhenNobodyWaits() {
        val f = ContenuFactice(6 * BLOCK)
        val e = engine(perSecond = 20, halfOpen = 10)
        add(e, f)
        e.addSources(f.hex, List(10) { mute() }.map { "${it.host}:${it.port}" })
        Thread.sleep(8_000)
        assertEquals(0, e.sources(f.hex).count { it.failures > 0 })
    }

    /** VT-E7: the places given for a file's new source are not taken by the other files' second tries. */
    @Test fun e7TheOtherFilesDoNotTakeThePlaceGiven() {
        val silent = List(3) { ContenuFactice((6 + it) * BLOCK) }
        val f = ContenuFactice(5 * BLOCK)
        val e = engine(perSecond = 20, halfOpen = 5)
        silent.forEach { s ->
            add(e, s)
            give(e, s, List(10) { mute() }.map { "${it.host}:${it.port}" })
        }
        // every silent source had its first try: only second tries are left
        waitFor("premiers essais", 60_000) { silent.sumOf { s -> e.sources(s.hex).count { it.failures > 0 } } >= 25 }
        add(e, f)
        val good = source(f, 1)
        give(e, f, listOf("${good.host}:${good.port}"))
        waitFor("la bonne source est contactée", 13_000) { good.asked.isNotEmpty() }
    }

    /** VT-E25: two questions at once, two refusals at once: eMule bans at six, so such a source is left alone. */
    @Test fun e25ASourceWithoutTheFileIsNotAskedAgainSoon() {
        val f = ContenuFactice(2 * Ed2kHasher.PART_SIZE.toInt())
        val s = source(f, 1, Envoi(blocks = 0, gone = true))
        val e = engine(perSecond = 20, halfOpen = 10)
        add(e, f)
        give(e, f, listOf("${s.host}:${s.port}"))
        waitFor("question", 5_000) { s.questions.any { it.first == 0xE358 } }
        Thread.sleep(25_000)
        assertEquals("un seul contact", 1, s.questions.count { it.first == 0xE358 })
    }

    /** VT-E24: the pace of five seconds is used at once, and never passed. */
    @Test fun e24TheContactsOfFiveSecondsStartTogetherAndNoMore() {
        val f = ContenuFactice(6 * BLOCK)
        val e = engine(perSecond = 4, halfOpen = 100)
        val all = List(40) { source(f, it + 1) }
        add(e, f)
        e.addSources(f.hex, all.map { "${it.host}:${it.port}" })
        val first = waitFor("vingt contacts", 3_000) { tried(e, f) >= 20 }
        Thread.sleep(maxOf(0, 3_500 - first))
        assertEquals("pas plus que l'allure réglée", 20, tried(e, f))
        waitFor("les autres ensuite", 4_500) { tried(e, f) >= 40 }
    }

    /** VT-E25: name and part status are asked together, as eMule does; the status once only. */
    @Test fun e25TheStatusIsAskedWithTheName() {
        val f = ContenuFactice(2 * Ed2kHasher.PART_SIZE.toInt())
        val s = source(f, 1, Envoi(blocks = 0, answerMs = 400))
        val e = engine(perSecond = 20, halfOpen = 10)
        add(e, f)
        e.addSources(f.hex, listOf("${s.host}:${s.port}"))
        waitFor("bloc demandé", 10_000) { s.asked.isNotEmpty() }
        val name = s.questions.single { it.first == 0xE358 }
        val status = s.questions.single { it.first == 0xE34F }
        assertTrue("état demandé ${(status.second - name.second) / 1_000_000} ms après le nom", status.second - name.second < 200_000_000)
    }

    /** VT-E26: the rate shown is the one since the traffic began, then the mean of the last five seconds. */
    @Test fun e26TheRateDoesNotCountTheSecondsBeforeTheTraffic() {
        val c = StatChannelAccess()
        repeat(3) { c.second(0) }
        assertEquals(0, c.rate())
        assertEquals("seconde entamée", 300, c.second(300))
        assertEquals("pleine vitesse dès la première seconde entière", 1_000, c.second(1_000))
        repeat(3) { assertEquals(1_000, c.second(1_000)) }
        assertEquals(1_000, c.second(1_000))
        assertEquals("puis la moyenne des cinq dernières", 800, c.second(0))
        repeat(4) { c.second(0) }
        assertEquals(0, c.rate())
        assertEquals("nouveau départ", 500, c.second(500))
        assertEquals("rien la seconde d'après : pas zéro d'un coup", 250, c.second(0))
    }

    /** VT-E27: five sources one after the other, each contacted at once and not at the next second. */
    @Test fun e27ASourceIsContactedAsSoonAsItIsKnown() {
        val f = ContenuFactice(6 * BLOCK)
        val e = engine(perSecond = 20, halfOpen = 10)
        add(e, f)
        Thread.sleep(1_200)
        val waits = List(5) { i ->
            val s = source(f, i + 1)
            e.addSources(f.hex, listOf("${s.host}:${s.port}"))
            waitFor("source ${i + 1}", 5_000) { s.questions.isNotEmpty() }.also { Thread.sleep(330) }
        }
        assertTrue("attentes $waits ms", waits.sorted()[2] < 400)
    }

    private companion object {
        const val SOURCE = "10.77.0.1"
        const val US = "10.77.0.4"
        const val BLOCK = 180 * 1024
    }
}
