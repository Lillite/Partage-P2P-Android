package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.i2p.SamPrimarySession
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncRoom
import fr.lillite.partage.bittorrent.vuze.chat.VuzeChat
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
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * LF-19: our anonymous chat against a real BiglyBT anonymous chat node: the I2P DHT of BiglyBT's I2P
 * extension (azneti2phelper) and the real azmsgsync MsgSyncHandler of one room, compiled from their
 * sources by net-bittorrent/interop/biglybt-dht.sh and driven by interop/biglybt-i2p/BbtI2pChat.java.
 * Our side is the app's own: VuzeI2pChat opens its destination through SamPrimarySession on the
 * driver's SAM bridge, where only the I2P router's delivery is simulated (real destinations and real
 * signed datagrams). Both ways in one room. Skipped when the classes are absent.
 */
class ChatBiglyBtI2pInteropTest {
    private val classes = File(System.getProperty("biglybt.classes", "build/biglybt/classes"))
    private val i2pClasses = File(classes.parentFile, "i2p-classes")
    private val i2pLib = File(classes.parentFile, "i2p-lib")
    private lateinit var biglybt: Process
    private lateinit var toBiglyBt: PrintWriter
    private val lines = LinkedBlockingQueue<String>()
    private val fromBiglyBt = Collections.synchronizedList(ArrayList<String>())
    private var chat: VuzeI2pChat? = null
    private lateinit var ready: List<String>
    private val samPort = freePorts()

    private class Kept : VuzeChat.Identities {
        val map = ConcurrentHashMap<String, ByteArray>()

        override fun load(room: String) = map[room]

        override fun save(room: String, identity: ByteArray) {
            map[room] = identity
        }
    }

    @Before
    fun start() {
        assumeTrue(
            "BiglyBT et son extension I2P absents : lancer net-bittorrent/interop/biglybt-dht.sh",
            File(i2pClasses, "com/vuze/plugins/azmsgsync/BbtI2pChat.class").isFile,
        )
        val home = Files.createTempDirectory("biglybt-i2p").toFile()
        val java = File(System.getProperty("java.home"), "bin/java").path
        val cp = listOf(classes.path, i2pClasses.path, File(i2pLib, "*").path).joinToString(File.pathSeparator)
        biglybt = ProcessBuilder(java, "--add-opens", "java.base/java.net=ALL-UNNAMED", "-Duser.home=${home.path}", "-cp", cp, "com.vuze.plugins.azmsgsync.BbtI2pChat", "$samPort", ROOM)
            .redirectError(File(home, "biglybt.log")).start()
        toBiglyBt = PrintWriter(biglybt.outputStream.bufferedWriter(Charsets.UTF_8), true)
        val reader = BufferedReader(InputStreamReader(biglybt.inputStream, Charsets.UTF_8))
        Thread({
            reader.forEachLine { l ->
                if (l.startsWith("MSG ")) fromBiglyBt += l.removePrefix("MSG ")
                lines.put(l)
            }
        }, "biglybt-i2p-sortie").apply { isDaemon = true }.start()
        while (true) {
            val l = lines.poll(STARTUP_S, TimeUnit.SECONDS) ?: error("BiglyBT n'a pas démarré (journal : ${home.path}/biglybt.log)")
            if (l.startsWith("READY ")) {
                ready = l.split(' ')
                break
            }
        }
    }

    @After
    fun stop() {
        chat?.close()
        if (::biglybt.isInitialized) biglybt.destroyForcibly()
    }

    @Test
    fun aMessageGoesBothWaysWithBiglyBtOverI2p() {
        // BiglyBT's node to start from, as the saved table of a first run: NID, destination hash, port, destination
        val (nid, hash, port, dest) = ready.drop(1)
        val seed = VuzeAz.encodeContact(VuzeAz.contactOf(nid.unhex(), hash.unhex(), port.toInt(), VuzeAz.VERSION)) + mapOf("d" to dest)
        assertTrue("destination de BiglyBT valide", I2pAddr.hashOf(dest)?.contentEquals(hash.unhex()) == true)
        val kept = Kept().apply { map[VuzeI2pChat.STATE_KEY] = Bencode.encode(mapOf("c" to listOf(seed))) }
        val opener: (String?) -> SamPrimarySession = { key ->
            SamPrimarySession.open(InetAddress.getLoopbackAddress(), samPort, samPort - 1, VuzeI2pChat.SESSION_ID, VuzeI2pNode.CHAT_PORT, key)
        }
        val c = VuzeI2pChat(kept, log = { println(it) }, opener = opener).also { chat = it }
        c.start()
        waitFor("chat anonyme lancé : ${c.status()}", STARTUP_S * 1000) { c.chat() != null }
        waitFor("BiglyBT dans notre table : ${c.status()}", STARTUP_S * 1000) { c.status().nodes >= 1 }
        val ours = c.chat()!!
        assertTrue("salon anonyme", ours.anonymous)
        assertTrue(ours.open(ROOM))

        toBiglyBt.println("send bbt Bonjour depuis BiglyBT par I2P é")
        assertEquals(MsgSyncRoom.Sent.SENT, ours.post(ROOM, "partage", "Bonjour depuis Partage P2P par I2P ü"))

        // msg-sync finds the other node through the room's entry in the DHT, then syncs (anonymous: every other tick)
        val end = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < end) {
            val reached = synchronized(fromBiglyBt) { fromBiglyBt.any { it == "partage Bonjour depuis Partage P2P par I2P ü" } }
            val got = ours.lines(ROOM).any { !it.mine && it.nick == "bbt" && it.text == "Bonjour depuis BiglyBT par I2P é" }
            if (reached && got) return
            Thread.sleep(POLL_MS)
        }
        toBiglyBt.println("nodes")
        error("échange incomplet : reçu de BiglyBT ${ours.lines(ROOM).map { it.text }}, BiglyBT a reçu $fromBiglyBt, état ${c.status()}")
    }

    private fun waitFor(what: String, ms: Long, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !ok()) Thread.sleep(POLL_MS)
        assertTrue(what, ok())
    }

    private fun String.unhex(): ByteArray = ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    companion object {
        const val ROOM = "BiglyBT: General: Partage P2P interop I2P"
        const val STARTUP_S = 90L
        const val WAIT_MS = 300_000L
        const val POLL_MS = 500L

        /** A TCP port for the SAM bridge whose UDP port (one less) is free too. */
        fun freePorts(): Int {
            repeat(50) {
                val p = ServerSocket(0).use { it.localPort }
                if (runCatching { DatagramSocket(p - 1).close() }.isSuccess) return p
            }
            error("aucun port libre")
        }
    }
}
