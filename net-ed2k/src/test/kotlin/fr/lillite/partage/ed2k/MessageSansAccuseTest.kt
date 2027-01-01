package fr.lillite.partage.ed2k

import fr.lillite.partage.core.chat.ChatCodec
import fr.lillite.partage.core.chat.MessageState
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ticket #109 : un message écrit à un autre Partage P2P reste « en attente » tant que son
 * accusé n'est pas arrivé. Si la connexion se ferme avant (l'autre côté vient de s'arrêter),
 * il redevient « en attente » et repart à l'essai suivant, au lieu de rester « envoyé » sans
 * jamais arriver.
 */
class MessageSansAccuseTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses $B et $C absentes : test ignoré", listOf(B, C).all { bindable(it) })
        root = Files.createTempDirectory("sans-accuse").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(): Ed2kEngine {
        val dir = File(root, "b").apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(B), kadPort = freeUdp(B), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(B) },
            security = { SecurityConfig(community = CommunityConfig(captcha = false)) },
        )
        engines += e
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(100)
        }
        throw AssertionError("$what : délai dépassé")
    }

    @Test fun aMessageWithoutReceiptGoesBackToWaitingAndLeavesAgain() {
        val b = engine()
        b.start()
        // the first connection takes the message and closes without a receipt, like a client that just stopped
        val peer = FakePartage(C).also { closers += it }
        val id = b.community.send(C, peer.port, "C", "Tu es là ?", emptyList())
        fun state() = b.community.conversations.value.single().messages.single { it.id == id }.state
        waitFor("le message part une première fois", 30_000) { peer.messages.size == 1 }
        waitFor("connexion fermée sans accusé : de nouveau en attente", 10_000) { state() == MessageState.QUEUED }
        // the next try (at the engine's next round) reaches it; this time it acknowledges
        waitFor("le message repart", 150_000) { peer.messages.size >= 2 }
        waitFor("B voit « reçu »", 20_000) { state() == MessageState.RECEIVED }
        assertEquals(listOf(id, id), peer.messages.take(2))
    }

    /**
     * The smallest Partage P2P client: answers the Hello with our version tag, then takes our
     * messages. On its first connection it closes without a receipt; later ones answer the
     * Hello one second late (« en attente » lasts long enough to be seen), then acknowledge.
     */
    private class FakePartage(address: String) : AutoCloseable {
        private val server = ServerSocket().apply { bind(InetSocketAddress(address, 0)) }
        val port: Int get() = server.localPort
        val messages = CopyOnWriteArrayList<Long>()
        private val open = CopyOnWriteArrayList<Socket>()

        @Volatile private var connections = 0

        init {
            Thread {
                runCatching {
                    while (true) {
                        val s = server.accept()
                        open += s
                        val first = connections++ == 0
                        Thread { runCatching { serve(s, first) } }.apply { isDaemon = true }.start()
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        private fun serve(s: Socket, first: Boolean) {
            val input = DataInputStream(s.getInputStream())
            while (true) {
                val proto = input.readUnsignedByte()
                val size = Integer.reverseBytes(input.readInt())
                val body = ByteArray(size).also { input.readFully(it) }
                if (proto == 0xE3 && body[0] == 0x01.toByte()) {
                    if (!first) Thread.sleep(1_000)
                    send(s, 0xE3, helloAnswer())
                }
                val f = if (proto == 0xC5 && body[0] == Community.OP_PPCHAT) ChatCodec.decode(body.copyOfRange(1, body.size)) else null
                if (f != null && f.kind == ChatCodec.KIND_MESSAGE) {
                    messages += f.id
                    if (first) { s.close(); return }
                    send(s, 0xC5, byteArrayOf(Community.OP_PPCHAT) + ChatCodec.receipt(ChatCodec.KIND_RECEIVED, listOf(f.id)))
                }
            }
        }

        /** OP_HELLOANSWER: user hash, id, port, one string-named tag « PPx » (Partage P2P), server. */
        private fun helloAnswer(): ByteArray {
            val name = Ed2kLinks.TAG_VERSION.toByteArray(Charsets.US_ASCII)
            return ByteBuffer.allocate(1 + 16 + 4 + 2 + 4 + (1 + 2 + name.size + 4) + 6).order(ByteOrder.LITTLE_ENDIAN)
                .put(0x4C).put(ByteArray(16) { (it + 3).toByte() }).putInt(0x0100007F).putShort(port.toShort()).putInt(1)
                .put(0x03).putShort(name.size.toShort()).put(name).putInt(Ed2kLinks.VERSION)
                .putInt(0).putShort(0).array()
        }

        private fun send(s: Socket, proto: Int, body: ByteArray) {
            val out = ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(proto.toByte()).putInt(body.size).put(body).array()
            synchronized(s) { s.getOutputStream().write(out); s.getOutputStream().flush() }
        }

        override fun close() {
            runCatching { server.close() }
            open.forEach { runCatching { it.close() } }
        }
    }

    private companion object {
        val B: String = System.getProperty("vf.b", "10.77.0.3")
        val C: String = System.getProperty("vf.c", "10.77.0.4")
    }
}
