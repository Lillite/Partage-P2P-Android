package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.vuze.VuzeDht
import fr.lillite.partage.bittorrent.vuze.VuzeNode
import fr.lillite.partage.bittorrent.vuze.VuzeTransfer
import org.junit.After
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
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * LF-18: our chat against a real BiglyBT chat node: BiglyBT's DHT and the real azmsgsync
 * MsgSyncHandler (compiled from their sources by net-bittorrent/interop/biglybt-dht.sh, driven by
 * interop/biglybt-chat/BbtChat.java). Both ways in one room: a message written in BiglyBT reaches
 * us, signed and checked; ours reaches BiglyBT's listener. Skipped when the classes are absent.
 */
class ChatBiglyBtInteropTest {
    private val classes = File(System.getProperty("biglybt.classes", "build/biglybt/classes"))
    private lateinit var biglybt: Process
    private lateinit var toBiglyBt: PrintWriter
    private val lines = LinkedBlockingQueue<String>()
    private val fromBiglyBt = Collections.synchronizedList(ArrayList<String>())
    private var node: VuzeNode? = null
    private var transfer: VuzeTransfer? = null
    private val pool = Executors.newFixedThreadPool(MsgSyncRoom.MAX_CONCURRENT + 1)
    private val port = DatagramSocket(0).use { it.localPort }

    @Before
    fun start() {
        assumeTrue("BiglyBT et azmsgsync absents : lancer net-bittorrent/interop/biglybt-dht.sh", File(classes, "com/vuze/plugins/azmsgsync/BbtChat.class").isFile)
        val home = Files.createTempDirectory("biglybt-chat").toFile()
        val java = File(System.getProperty("java.home"), "bin/java").path
        biglybt = ProcessBuilder(java, "--add-opens", "java.base/java.net=ALL-UNNAMED", "-Duser.home=${home.path}", "-cp", classes.path, "com.vuze.plugins.azmsgsync.BbtChat", "$port", ROOM)
            .redirectError(File(home, "biglybt.log")).start()
        toBiglyBt = PrintWriter(biglybt.outputStream.bufferedWriter(Charsets.UTF_8), true)
        val reader = BufferedReader(InputStreamReader(biglybt.inputStream, Charsets.UTF_8))
        Thread({
            reader.forEachLine { l ->
                if (l.startsWith("MSG ")) fromBiglyBt += l.removePrefix("MSG ")
                lines.put(l)
            }
        }, "biglybt-chat-sortie").apply { isDaemon = true }.start()
        while (lines.poll(STARTUP_S, TimeUnit.SECONDS)?.startsWith("READY") != true) Unit
    }

    @After
    fun stop() {
        pool.shutdownNow()
        transfer?.close()
        node?.close()
        if (::biglybt.isInitialized) biglybt.destroyForcibly()
    }

    @Test
    fun aMessageGoesBothWaysWithBiglyBt() {
        val n = VuzeNode(DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.2"), 0))).also { node = it }
        val dht = VuzeDht(n)
        assertTrue("BiglyBT répond au ping", dht.join(listOf(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))) >= 1)
        val t = VuzeTransfer(n).also { transfer = it }
        val got = Collections.synchronizedList(ArrayList<ChatPayload>())
        val room = MsgSyncRoom(ROOM.toByteArray(Charsets.UTF_8), VuzeMsgSyncNet(dht, t), MsgSyncRoom.Identity.create()) { m ->
            if (!m.mine) ChatPayload.decode(m.content)?.let { got += it }
        }
        t.register(room.listenKey, { from, _, data -> room.handle(from, data) })

        toBiglyBt.println("send bbt Bonjour depuis BiglyBT é")
        assertTrue(room.post(ChatPayload("Bonjour depuis Partage P2P ü", "partage").encode()) == MsgSyncRoom.Sent.SENT)
        room.checkDht()

        // BiglyBT reads the room's entries again within its minute of node checks: it then finds us
        val end = System.currentTimeMillis() + WAIT_MS
        var count = 0
        while (System.currentTimeMillis() < end) {
            room.tick(++count, anonymous = false) { job -> pool.submit(job).let { true } }
            val ours = synchronized(fromBiglyBt) { fromBiglyBt.any { it == "partage Bonjour depuis Partage P2P ü" } }
            val theirs = synchronized(got) { got.any { it.nick == "bbt" && it.message == "Bonjour depuis BiglyBT é" } }
            if (ours && theirs) return
            Thread.sleep(MsgSyncRoom.TICK_MS)
        }
        error("échange incomplet : reçu de BiglyBT ${got.map { it.message }}, BiglyBT a reçu $fromBiglyBt, nœuds ${room.nodeCount()}")
    }

    companion object {
        const val ROOM = "BiglyBT: General: Partage P2P interop"
        const val STARTUP_S = 60L
        const val WAIT_MS = 240_000L
    }
}
