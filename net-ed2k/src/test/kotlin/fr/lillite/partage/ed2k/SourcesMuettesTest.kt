package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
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
 * ED-100: sources that gave a slot and send nothing hold every block of the few parts started; a good source
 * that only has those parts must get their blocks, without waiting for five parts to be started. Seen with any
 * order of the parts; "in order" makes the parts held the same at every run.
 */
class SourcesMuettesTest {
    private lateinit var root: File
    private val closers = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess

    @Before fun setUp() {
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", listOf(SOURCE, US).all { bindable(it) })
        root = Files.createTempDirectory("ordre-emule").toFile()
    }

    @After fun tearDown() {
        closers.reversed().forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine() = Ed2kEngine(
        dataDir = File(root, "data"), downloadDir = File(root, "recus").apply { mkdirs() },
        serverList = ServerList(File(root, "data/server.met"), { emptyList() }), bundledNodes = { null },
        options = Ed2kOptions(
            tcpPort = ServerSocket().use { s ->
                s.bind(InetSocketAddress(US, 0))
                s.localPort
            },
            kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
            kad = false, portMapping = false, diskBufferMb = 32,
        ),
        bindAddress = { InetAddress.getByName(US) },
    ).also { e -> closers += AutoCloseable { e.close() } }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(20)
        }
        throw AssertionError("$what : délai dépassé")
    }

    @Test fun aGoodSourceTakesTheBlocksOfSilentOnes() {
        // six parts, the last one of two blocks: 50 + 2 + 50 blocks for the first, the last and the second
        val f = ContenuFactice(5 * PART + 2 * BLOCK)
        val silent = List(SILENT) { FausseSource(SOURCE, f, it + 1, Envoi(blocks = 0)).also { s -> closers += s } }
        val good = FausseSource(SOURCE, f, 200, Envoi(has = setOf(0, 1))).also { closers += it }
        val e = engine()
        e.start()
        kotlinx.coroutines.runBlocking { e.add(checkNotNull(Links.parse(f.link(silent))), AddOptions(sequential = true)) }
        fun held() = silent.flatMap { it.asked }.toSet()
        waitFor("deux premières parties tenues par les sources muettes", 30_000) { held().count { it < 2 * PART } >= 2 * 50 }
        assertTrue("quatre parties commencées au plus", held().map { it / PART }.toSet().size <= 4)
        e.addSources(f.hex, listOf("${good.host}:${good.port}"))
        // silent for 8 s, they are replaced: before, the good source was let go after 30 s, having got nothing
        waitFor("blocs envoyés par la bonne source", 25_000) { good.sent.size >= 2 * 50 }
    }

    private companion object {
        const val SOURCE = "10.77.0.1"
        const val US = "10.77.0.4"
        const val SILENT = 36
        const val BLOCK = org.dkf.jed2k.Constants.BLOCK_SIZE_INT
        val PART = Ed2kHasher.PART_SIZE.toInt()
    }
}
