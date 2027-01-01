package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.PeerConnection
import org.junit.After
import org.junit.Assert.assertTrue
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

/**
 * Ticket #127 : aMule met en file un client même avec un créneau libre quand un autre créneau
 * vient de démarrer, puis le lui donne au passage suivant (moins d'une seconde) par
 * OP_ACCEPTUPLOADREQ sur la connexion qu'il croit ouverte. Joignable, on fermait cette
 * connexion dès le rang reçu : le créneau était perdu. Elle reste maintenant ouverte
 * [PeerConnection.QUEUE_LINGER], puis se ferme si rien ne vient.
 */
class CreneauApresRangTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", listOf(SOURCE, US).all { bindable(it) })
        root = Files.createTempDirectory("creneau-rang").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun waitFor(what: String, timeoutMs: Long, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(100)
        }
        throw AssertionError("$what : délai dépassé")
    }

    /** Our engine, reachable (Kad says its TCP port is open): it does not keep a queued source's connection. */
    private fun downloadFrom(source: FakeSource) {
        val dir = File(root, "d").apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(US), kadPort = freeUdp(US), kad = true, portMapping = false, kadLan = true),
            bindAddress = { InetAddress.getByName(US) },
        )
        engines += e
        e.start()
        e.kadForceFirewalled(false)
        assertTrue("moteur joignable (sinon la connexion est gardée et le test ne prouve rien)", e.kadTcpFirewalled == false)
        val link = Links.parse("ed2k://|file|creneau.bin|$SIZE|$HASH|/|sources,$SOURCE:${source.port}|/")!!
        kotlinx.coroutines.runBlocking { e.add(link) }
    }

    @Test fun aSlotGivenRightAfterTheRankIsTaken() {
        val source = FakeSource(SOURCE, acceptAfterMs = 500).also { closers += it }
        downloadFrom(source)
        waitFor("rang envoyé", 30_000) { source.ranked }
        waitFor("créneau pris : parties demandées après OP_ACCEPTUPLOADREQ", 5_000) { source.partsAsked }
    }

    @Test fun withoutASlotTheConnectionClosesAfterTheWait() {
        val source = FakeSource(SOURCE, acceptAfterMs = -1).also { closers += it }
        downloadFrom(source)
        waitFor("rang envoyé", 30_000) { source.ranked }
        val rankedAt = System.currentTimeMillis()
        waitFor("connexion fermée après l'attente", PeerConnection.QUEUE_LINGER + 10_000) { source.closed }
        val open = System.currentTimeMillis() - rankedAt
        assertTrue("fermée trop tôt ($open ms) : le créneau donné juste après le rang serait perdu", open >= PeerConnection.QUEUE_LINGER - 1_500)
    }

    /**
     * The smallest eMule-like source: answers the hello, the file name and status requests, puts
     * us in its queue at rank 1 on OP_STARTUPLOADREQ and, [acceptAfterMs] later (never when
     * negative), gives the slot on the same connection, as aMule's AddUpNextClient does.
     */
    private class FakeSource(address: String, private val acceptAfterMs: Long) : AutoCloseable {
        private val server = ServerSocket().apply { bind(InetSocketAddress(address, 0)) }
        val port: Int get() = server.localPort

        @Volatile var ranked = false

        @Volatile var partsAsked = false

        @Volatile var closed = false

        private var socket: Socket? = null

        init {
            Thread {
                runCatching {
                    val s = server.accept()
                    socket = s
                    runCatching { serve(s) }
                    closed = true
                }
            }.apply { isDaemon = true }.start()
        }

        private fun serve(s: Socket) {
            val input = DataInputStream(s.getInputStream())
            while (true) {
                val proto = input.readUnsignedByte()
                val size = Integer.reverseBytes(input.readInt())
                val body = ByteArray(size).also { input.readFully(it) }
                // protocol byte, then opcode
                when ((proto shl 8) or (body[0].toInt() and 0xFF)) {
                    0xE301 -> send(s, 0xE3, helloAnswer())
                    0xE358 -> send(s, 0xE3, fileAnswer())
                    0xE34F -> send(s, 0xE3, byteArrayOf(0x50) + hash() + byteArrayOf(0, 0))
                    0xE354 -> rank(s)
                    0xE347, 0xC5A3 -> partsAsked = true
                }
            }
        }

        private fun rank(s: Socket) {
            send(s, 0xC5, byteArrayOf(0x60, 1, 0) + ByteArray(10))
            ranked = true
            if (acceptAfterMs < 0) return
            Thread {
                Thread.sleep(acceptAfterMs)
                runCatching { send(s, 0xE3, byteArrayOf(0x55)) }
            }.apply { isDaemon = true }.start()
        }

        /** OP_HELLOANSWER: user hash, id (its address), port, no tag, no server. */
        private fun helloAnswer(): ByteArray = ByteBuffer.allocate(1 + 16 + 4 + 2 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x4C).put(ByteArray(16) { (it + 7).toByte() })
            .put(InetAddress.getByName(SOURCE).address).putShort(port.toShort()).putInt(0)
            .putInt(0).putShort(0).array()

        /** OP_REQFILENAMEANSWER: hash, name. */
        private fun fileAnswer(): ByteArray {
            val name = "creneau.bin".toByteArray()
            return ByteBuffer.allocate(1 + 16 + 2 + name.size).order(ByteOrder.LITTLE_ENDIAN)
                .put(0x59).put(hash()).putShort(name.size.toShort()).put(name).array()
        }

        private fun hash(): ByteArray = ByteArray(16) { HASH.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        private fun send(s: Socket, proto: Int, body: ByteArray) {
            val out = ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(proto.toByte()).putInt(body.size).put(body).array()
            synchronized(s) { s.getOutputStream().write(out); s.getOutputStream().flush() }
        }

        override fun close() {
            runCatching { server.close() }
            runCatching { socket?.close() }
        }
    }

    private companion object {
        val SOURCE: String = System.getProperty("vf.a", "10.77.0.1")
        val US: String = System.getProperty("vf.c", "10.77.0.4")
        const val SIZE = 300_000
        const val HASH = "0123456789abcdef0123456789abcdef"
    }
}
