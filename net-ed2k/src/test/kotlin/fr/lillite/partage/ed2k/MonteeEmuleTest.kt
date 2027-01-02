package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.channels.SocketChannel
import java.nio.file.Files
import kotlin.random.Random

/** An address that never answers: its queue is full, so that Linux drops every new connection, as a phone switched off. */
internal class SourceMuette(val host: String) : AutoCloseable {
    private val server = ServerSocket().apply { bind(InetSocketAddress(host, 0), 1) }
    val port: Int = server.localPort
    private val fill = List(4) {
        SocketChannel.open().apply {
            configureBlocking(false)
            connect(InetSocketAddress(host, port))
        }
    }

    override fun close() {
        fill.forEach { runCatching { it.close() } }
        runCatching { server.close() }
    }
}

/** VT-E7 : du lien ajouté à la pleine vitesse, avec des sources qui ne répondent pas. À lancer à la main (BANCS_VITESSE=1). */
class MonteeEmuleTest {
    @Before fun onlyWhenAsked() = assumeTrue(System.getenv("BANCS_VITESSE") == "1")

    @Test fun vivantes() = montee(40, 0)

    @Test fun muettes() = montee(40, 160)

    @Test fun beaucoup() = montee(40, 400)

    private val seconds = System.getenv("DUREE")?.toInt() ?: 45

    private fun montee(alive: Int, mute: Int) {
        val f = ContenuFactice(18 * Ed2kHasher.PART_SIZE.toInt())
        val good = List(alive) { FausseSource(SOURCE, f, it + 1, Envoi(delayMs = 150, rate = RATE, answerMs = 150)) }
        val dead = List(mute) { SourceMuette(SOURCE) }
        val all = (good.map { "${it.host}:${it.port}" } + dead.map { "${it.host}:${it.port}" }).shuffled(Random(3))
        val root = Files.createTempDirectory("montee").toFile()
        val e = engine(root)
        try {
            e.start()
            Thread.sleep(3_000)
            val from = System.nanoTime()
            runBlocking { e.add(checkNotNull(Links.parse("ed2k://|file|debit.bin|${f.data.size}|${f.hex}|/"))) }
            // a link, as one call, takes a hundred sources at most
            all.chunked(100).forEach { e.addSources(f.hex, it) }
            println("MONTEE $alive vivantes $mute muettes : " + watch(e, good, from))
        } finally {
            e.close()
            good.forEach { it.close() }
            dead.forEach { it.close() }
            root.deleteTree()
        }
    }

    /** The app's factory values. */
    private fun engine(root: File) = Ed2kEngine(
        File(root, "data"), File(root, "recus").apply { mkdirs() }, ServerList(File(root, "data/server.met"), { emptyList() }), { null },
        options = Ed2kOptions(
            tcpPort = ServerSocket().use {
                it.bind(InetSocketAddress(US, 0))
                it.localPort
            },
            kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
            kad = false, portMapping = false, connections = 2_000, connectionsPerSecond = 20, halfOpen = 100,
        ),
        bindAddress = { InetAddress.getByName(US) },
    )

    /** When 1, 50, 90 and 100 % of the [good] sources were asked for data, and when 90 % of their speed was shown. */
    private fun watch(e: Ed2kEngine, good: List<FausseSource>, from: Long): String {
        val reached = sortedMapOf<Int, Double>()
        var shown = -1.0
        do {
            Thread.sleep(250)
            val t = (System.nanoTime() - from) / 1e9
            val busy = good.count { it.firstAsked != 0L }
            listOf(1, 50, 90, 100).filter { busy * 100 >= good.size * it }.forEach { reached.putIfAbsent(it, t) }
            val rate = e.transfers.value.firstOrNull()?.downRate ?: 0
            if (shown < 0 && rate >= 0.9 * good.size * RATE) shown = t
        } while (t < seconds && (shown < 0 || reached.size < 4))
        return reached.entries.joinToString { (p, t) -> "$p %% des sources en %.1f s".format(t) } + " ; 90 %% affichés en %.1f s".format(shown)
    }

    private companion object {
        const val SOURCE = "10.77.0.1"
        const val US = "10.77.0.4"
        const val RATE = 128 * 1024
    }
}
