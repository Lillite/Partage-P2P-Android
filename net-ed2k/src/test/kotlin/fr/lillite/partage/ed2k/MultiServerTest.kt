package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Two fake eD2k servers on 127.0.0.1: the engine logs on to both (primary and
 * secondary), asks both for sources, takes the servers they announce, and moves
 * to the secondary when the primary goes away.
 */
class MultiServerTest {
    private val root: File = Files.createTempDirectory("multi").toFile()
    private val fakes = CopyOnWriteArrayList<FakeServer>()
    private var engine: Ed2kEngine? = null

    class FakeServer(val name: String, private val announce: ByteArray? = null) : AutoCloseable {
        private val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        val port get() = server.localPort
        val logins = java.util.concurrent.atomic.AtomicInteger()
        val sourceRequests = ConcurrentHashMap.newKeySet<String>()
        private val clients = CopyOnWriteArrayList<Socket>()
        @Volatile private var closed = false

        init {
            Thread({
                while (!closed) {
                    val c = runCatching { server.accept() }.getOrNull() ?: break
                    clients += c
                    Thread({ serve(c) }, "fake-$name").apply { isDaemon = true; start() }
                }
            }, "fake-$name-accept").apply { isDaemon = true; start() }
        }

        private fun send(out: OutputStream, opcode: Int, body: ByteBuffer.() -> Unit) {
            val b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
            b.put(0xE3.toByte()).putInt(0).put(opcode.toByte()); b.body()
            b.putInt(1, b.position() - 5)
            out.write(b.array(), 0, b.position()); out.flush()
        }

        private fun serve(c: Socket) = runCatching {
            val input = DataInputStream(c.getInputStream())
            val out = c.getOutputStream()
            while (true) {
                if (input.readUnsignedByte() != 0xE3) return@runCatching
                val len = Integer.reverseBytes(input.readInt())
                val data = ByteArray(len).also { input.readFully(it) }
                when (data[0].toInt() and 0xFF) {
                    0x01 -> { // OP_LOGINREQUEST
                        logins.incrementAndGet()
                        send(out, 0x38) { val m = "Bienvenue sur $name".toByteArray(); putShort(m.size.toShort()).put(m) }
                        send(out, 0x40) { putInt(0x0A0A0A0A).putInt(0).putInt(0) } // OP_IDCHANGE, high ID
                        send(out, 0x34) { putInt(1234).putInt(56789) } // OP_SERVERSTATUS
                        announce?.let { a -> send(out, 0x32) { put(1).put(a).putShort(4661) } } // OP_SERVERLIST
                    }
                    0x19 -> { // OP_GETSOURCES
                        val hash = data.copyOfRange(1, 17)
                        sourceRequests += hash.joinToString("") { "%02x".format(it) }
                        send(out, 0x42) { put(hash).put(1).put(byteArrayOf(10, 1, 2, 3)).putShort(4662) }
                    }
                    else -> Unit
                }
            }
        }

        fun dropClients() { clients.forEach { runCatching { it.close() } }; clients.clear() }

        override fun close() { closed = true; runCatching { server.close() }; dropClients() }
    }

    @After fun tearDown() {
        engine?.close()
        fakes.forEach { it.close() }
        root.deleteRecursively()
    }

    private fun waitFor(ms: Long = 15_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(100)
        }
    }

    @Test fun primaryAndSecondaryServers() {
        val a = FakeServer("A").also { fakes += it }
        val b = FakeServer("B", announce = byteArrayOf(8, 8, 4, 4)).also { fakes += it }
        val list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Serveur A", "127.0.0.1", a.port, priority = ServerPriority.HIGH))
        list.add(ServerEntry("Serveur B", "127.0.0.1", b.port))
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 1, udpSources = false) },
        )
        engine = e
        e.start()

        waitFor(what = "connexion principale") { e.state.value.server != null }
        assertEquals("Serveur A", e.state.value.server!!.server.name)
        assertTrue(e.state.value.server!!.highId)
        waitFor(what = "connexion secondaire") { e.state.value.secondary.isNotEmpty() }
        assertEquals("Serveur B", e.state.value.secondary.single().server.name)

        val hex = "0123456789abcdef0123456789abcdef"
        runBlocking { e.add(Links.parse("ed2k://|file|test.bin|1000000|$hex|/")!!) }
        waitFor(what = "sources demandées aux deux serveurs") { hex in a.sourceRequests && hex in b.sourceRequests }

        // The server B announced is in the list, marked as such.
        waitFor(what = "serveur annoncé") { list.get("8.8.4.4:4661") != null }
        assertEquals(ServerOrigin.SERVER, list.get("8.8.4.4:4661")!!.origin)
        assertTrue(e.serverMessages.any { it.contains("Bienvenue sur A") })

        // The primary goes away: B takes over at once.
        a.close()
        waitFor(what = "bascule sur B") { e.state.value.server?.server?.name == "Serveur B" }
        assertNotNull(list.get("127.0.0.1:${b.port}")!!.lastSeen.takeIf { it > 0 })
        assertTrue(b.logins.get() >= 2)
    }
}
