package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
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
import java.util.concurrent.atomic.AtomicBoolean

/** CX-66 : le temps qu'eMule met à recevoir de nouveau après un changement de réseau. */
class RepriseSourcesTest {
    private lateinit var root: File
    private val closers = mutableListOf<AutoCloseable>()
    private val online = AtomicBoolean(true)
    private val gone = AtomicBoolean(false)

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess

    @Before fun setUp() {
        assumeTrue("adresses $US et ${HOSTS[0]} absentes : test ignoré", (HOSTS + US).all { bindable(it) })
        root = Files.createTempDirectory("reprise-emule").toFile()
    }

    @After fun tearDown() {
        closers.asReversed().forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(): Ed2kEngine = Ed2kEngine(
        dataDir = File(root, "data"),
        downloadDir = File(root, "recus").apply { mkdirs() },
        serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
        bundledNodes = { null },
        options = Ed2kOptions(
            tcpPort = ServerSocket().use { s ->
                s.bind(InetSocketAddress(US, 0))
                s.localPort
            },
            kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
            kad = false, portMapping = false,
        ),
        bindAddress = { InetAddress.getByName(US) },
        liveAddresses = { setOf(InetAddress.getByName(if (gone.get()) "10.9.8.7" else US)) },
    ).also {
        closers.add(AutoCloseable { it.close() })
        it.online = { online.get() }
        it.start()
    }

    private fun waitFor(what: String, ms: Long = 60_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("délai dépassé : $what")
            Thread.sleep(10)
        }
    }

    private fun downloading(f: ContenuFactice, sources: List<FausseSource>): Ed2kEngine {
        closers.addAll(sources)
        val e = engine()
        kotlinx.coroutines.runBlocking { e.add(checkNotNull(Links.parse(f.link(sources)))) }
        waitFor("toutes les sources") { sources.all { it.sent.isNotEmpty() } }
        return e
    }

    /** ms until every source is called again. */
    private fun measure(e: Ed2kEngine, sources: List<FausseSource>, what: String): Long {
        val before = sources.map { it.links }
        val t = System.nanoTime()
        fun ms() = (System.nanoTime() - t) / 1_000_000
        e.networkChanged()
        waitFor("une source") { sources.withIndex().any { (i, s) -> s.links > before[i] } }
        val first = ms()
        waitFor("toutes les sources") { sources.withIndex().all { (i, s) -> s.links > before[i] } }
        return ms().also { println("Mesure reprise eMule, $what : 1re source $first ms, toutes $it ms") }
    }

    @Test fun sourcesOfTheOldNetworkAreCalledAgain() {
        val f = ContenuFactice(SIZE)
        val sources = HOSTS.mapIndexed { i, h -> FausseSource(h, f, i + 1, Envoi(rate = RATE)) }
        val e = downloading(f, sources)
        gone.set(true)
        assertTrue(measure(e, sources, "ancienne adresse") < LIMIT)
        assertEquals(1, e.networkChanges)
    }

    /** Android cuts the connections itself, then there is nothing for three seconds. */
    @Test fun sourcesCutWithTheNetworkAreCalledAgain() {
        val f = ContenuFactice(SIZE)
        val sources = HOSTS.mapIndexed { i, h -> FausseSource(h, f, i + 1, Envoi(rate = RATE)) }
        val e = downloading(f, sources)
        val before = sources.map { it.links }
        online.set(false)
        e.networkLost()
        sources.forEach { it.cut() }
        Thread.sleep(3_000)
        assertEquals("personne n'est appelé sans réseau", before, sources.map { it.links })
        online.set(true)
        gone.set(true)
        assertTrue(measure(e, sources, "3 s sans réseau") < LIMIT)
    }

    /** A source given while there is no network waits for it, without a failure. */
    @Test fun nobodyIsCalledWithoutANetwork() {
        val f = ContenuFactice(SIZE)
        val source = FausseSource(HOSTS[0], f, 1, Envoi(rate = RATE))
        closers.add(source)
        val e = engine()
        online.set(false)
        e.networkLost()
        kotlinx.coroutines.runBlocking { e.add(checkNotNull(Links.parse(f.link(listOf(source))))) }
        Thread.sleep(4_000)
        assertEquals(0, source.links)
        online.set(true)
        waitFor("la source, dès qu'il y a un réseau", 5_000) { source.links > 0 }
    }

    private companion object {
        const val US = "10.77.0.2"
        val HOSTS = listOf("10.77.0.1", "10.77.0.3", "10.77.0.4")
        const val SIZE = 60_000_000
        const val RATE = 400_000
        const val LIMIT = 2_500L
    }
}
