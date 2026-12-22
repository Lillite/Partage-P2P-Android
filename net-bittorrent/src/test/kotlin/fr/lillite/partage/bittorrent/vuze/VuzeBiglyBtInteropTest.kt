package fr.lillite.partage.bittorrent.vuze

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * LD-40: our Vuze DHT against a real BiglyBT 4.2 node (its own DHT code, compiled from its sources by
 * net-bittorrent/interop/biglybt-dht.sh, driven by interop/biglybt-dht/BbtNode.java). Both ways:
 * BiglyBT reads the peer we write, we read the peer BiglyBT writes. Skipped when the classes are absent.
 */
class VuzeBiglyBtInteropTest {
    private val classes = File(System.getProperty("biglybt.classes", "build/biglybt/classes"))
    private lateinit var biglybt: Process
    private lateinit var toBiglyBt: PrintWriter
    private val lines = LinkedBlockingQueue<String>()
    private var ours: VuzeNode? = null
    private val port = DatagramSocket(0).use { it.localPort }

    @Before
    fun start() {
        assumeTrue("BiglyBT absent : lancer net-bittorrent/interop/biglybt-dht.sh", File(classes, "BbtNode.class").isFile)
        val home = Files.createTempDirectory("biglybt").toFile()
        val java = File(System.getProperty("java.home"), "bin/java").path
        biglybt = ProcessBuilder(java, "--add-opens", "java.base/java.net=ALL-UNNAMED", "-Duser.home=${home.path}", "-cp", classes.path, "BbtNode", "$port")
            .redirectError(File(home, "biglybt.log")).start()
        toBiglyBt = PrintWriter(biglybt.outputStream.bufferedWriter(), true)
        val reader = BufferedReader(InputStreamReader(biglybt.inputStream))
        Thread({ reader.forEachLine { lines.put(it) } }, "biglybt-sortie").apply { isDaemon = true }.start()
        // BiglyBT writes its own notices on the same output: only our driver's lines count
        while (!next(STARTUP_S).startsWith("READY")) Unit
    }

    @After
    fun stop() {
        ours?.close()
        if (::biglybt.isInitialized) biglybt.destroyForcibly()
    }

    private fun next(seconds: Long): String = lines.poll(seconds, TimeUnit.SECONDS) ?: error("BiglyBT ne répond plus")

    /** Sends [command] and returns BiglyBT's lines until [end]. */
    private fun command(command: String, end: String): List<String> {
        toBiglyBt.println(command)
        val got = ArrayList<String>()
        while (true) {
            val l = next(COMMAND_S)
            if (l == end) return got
            if (l.substringBefore(' ') in ANSWERS) got += l
        }
    }

    @Test
    fun bothWays() {
        val node = VuzeNode(DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.2"), 0))).also { ours = it }
        val dht = VuzeDht(node)
        val seed = InetSocketAddress(InetAddress.getByName("127.0.0.1"), port)
        assertTrue("BiglyBT répond au ping et entre dans notre table", dht.join(listOf(seed)) >= 1)
        assertTrue("BiglyBT nous a ajoutés à sa table", command("contacts", "CONTACTS-DONE").any { "127.0.0.2:${node.external.port}" in it })

        // we write, BiglyBT reads (its DHTTrackerPlugin format)
        val ourTorrent = ByteArray(20) { (it + 1).toByte() }
        assertTrue("BiglyBT a gardé notre valeur", dht.announce(ourTorrent, VuzePeers.encode(51413, 51413, node.external.port, true), VuzePeers.SEEDING) >= 1)
        val read = command("get ${VuzeIds.hex(ourTorrent)}", "GET-DONE")
        assertTrue("BiglyBT lit notre pair : $read", read.any { it.startsWith("VALUE 51413;C;51413 2 ") && "127.0.0.2" in it })

        // BiglyBT writes (at us too), we read
        val itsTorrent = ByteArray(20) { (it * 3).toByte() }
        val wrote = command("put ${VuzeIds.hex(itsTorrent)} 6881;C 1", "PUT-DONE")
        assertTrue("BiglyBT a écrit chez nous : $wrote", wrote.any { "127.0.0.2" in it })
        val peers = dht.peers(itsTorrent)
        assertEquals(listOf(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 6881)), peers.map { it.address })
        assertTrue(peers[0].cryptoOnly && !peers[0].seed)
    }

    private companion object {
        const val STARTUP_S = 60L
        const val COMMAND_S = 90L
        val ANSWERS = setOf("WROTE", "VALUE", "CONTACT")
    }
}
