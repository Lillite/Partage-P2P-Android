package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.Constants
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.hash.MD4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random

/**
 * ED-82 : une source eMule envoie environ une partie, dit que le tour est fini (OP_OUTOFPARTREQS), nous remet
 * dans sa file et donne notre rang sur la même connexion. C'était compté comme un échec, jamais effacé : après
 * plus de dix tours, une bonne source n'était plus jamais contactée. Elle nous garde maintenant dans sa file,
 * comme pour eMule et aMule.
 */
class FinDeTourTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use {
        it.bind(InetSocketAddress(a, 0))
        it.localPort
    }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", listOf(SOURCE, US).all { bindable(it) })
        root = Files.createTempDirectory("fin-de-tour").toFile()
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
    private fun downloadFrom(source: FakeSource): Pair<Ed2kEngine, String> {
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
        val link = Links.parse("ed2k://|file|tour.bin|${DATA.size}|$HASH|/|sources,$SOURCE:${source.port}|/")!!
        kotlinx.coroutines.runBlocking { e.add(link) }
        return e to HASH
    }

    private fun failures(e: Ed2kEngine, id: String) = e.sources(id).single().failures

    @Test fun aGoodSourceIsKeptTurnAfterTurn() {
        val source = FakeSource(turns = Int.MAX_VALUE).also { closers += it }
        val (e, id) = downloadFrom(source)
        waitFor("fichier entier, un bloc par tour", 60_000) { File(root, "d/recus/tour.bin").length() == DATA.size.toLong() && e.transfers.value.any { it.progress >= 1f } }
        assertArrayEquals("contenu", DATA, File(root, "d/recus/tour.bin").readBytes())
        assertTrue("tours donnés : ${source.turnsGiven}", source.turnsGiven > 11)
        assertEquals("une seule connexion", 1, source.connections)
        assertEquals("échecs comptés", 0, e.sources(id).firstOrNull()?.failures ?: 0)
    }

    @Test fun nothingIsAskedBetweenTwoTurns() {
        val source = FakeSource(turns = 1, lateData = true).also { closers += it }
        val (e, id) = downloadFrom(source)
        waitFor("tour fini", 30_000) { source.turnOver }
        // the block asked as the first one came, just before the end of the turn
        waitFor("demande partie avant la fin du tour", 10_000) { source.asked.size >= 4 }
        val asked = source.asked.size
        waitFor("connexion fermée après l'attente", PeerConnection.QUEUE_LINGER + 10_000) { source.closed }
        assertEquals("blocs demandés hors de notre tour", asked, source.asked.size)
        // the old code came back after 20 s: eMule bans who asks again within 10 minutes
        Thread.sleep(22_000)
        assertEquals("source recontactée avant l'heure", 1, source.connections)
        assertEquals("échecs comptés", 0, failures(e, id))
        assertEquals("rang gardé", 7, e.sources(id).single().queueRank)
    }

    @Test fun aSourceThatClosesAfterOurTurnDidNotFail() {
        val source = FakeSource(turns = 1, closesAfter = true).also { closers += it }
        val (e, id) = downloadFrom(source)
        waitFor("tour fini", 30_000) { source.turnOver && source.closed }
        waitFor("fermeture vue", 10_000) { e.sources(id).none { it.connected } }
        assertEquals("échecs comptés", 0, failures(e, id))
    }

    /** ED-99: the source list says which parts each one is sending. */
    @Test fun thePartsAskedFromASourceAreShown() {
        val source = FakeSource(turns = 1, holds = true).also { closers += it }
        val (e, id) = downloadFrom(source)
        waitFor("partie demandée affichée", 30_000) { e.sources(id).singleOrNull()?.askedParts == listOf(0) }
        source.close()
        waitFor("plus rien après la fermeture", 30_000) { e.sources(id).singleOrNull()?.askedParts?.isEmpty() == true }
    }

    /**
     * A complete source with one slot: each turn it sends the first block asked, says the turn is over
     * (OP_OUTOFPARTREQS) and our rank, 7, then gives the next turn on the same connection, [turns] in all.
     * [lateData]: the second block asked still comes after the end of the turn. [closesAfter]: it closes after its last turn. [holds]: it never sends what it is asked.
     */
    private class FakeSource(private val turns: Int, private val lateData: Boolean = false, private val closesAfter: Boolean = false, private val holds: Boolean = false) : AutoCloseable {
        private val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }
        val port: Int get() = server.localPort

        /** Start of every block asked. */
        val asked = ConcurrentLinkedQueue<Int>()

        @Volatile var connections = 0
            private set

        @Volatile var turnsGiven = 0
            private set

        @Volatile var turnOver = false
            private set

        @Volatile var closed = false
            private set

        private val sockets = ConcurrentLinkedQueue<Socket>()

        init {
            Thread {
                while (true) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    sockets += s
                    connections++
                    Thread {
                        runCatching { serve(s) }
                        closed = true
                    }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }.start()
        }

        private fun serve(s: Socket) {
            val input = DataInputStream(s.getInputStream())
            var inTurn = false
            while (true) {
                val proto = input.readUnsignedByte()
                val body = ByteArray(Integer.reverseBytes(input.readInt())).also { input.readFully(it) }
                // protocol byte, then opcode
                when ((proto shl 8) or (body[0].toInt() and 0xFF)) {
                    0xE301 -> send(s, 0xE3, helloAnswer())

                    0xE358 -> send(s, 0xE3, byteArrayOf(0x59) + HASH_BYTES + byteArrayOf(8, 0) + "tour.bin".toByteArray())

                    0xE34F -> send(s, 0xE3, byteArrayOf(0x50) + HASH_BYTES + byteArrayOf(0, 0))

                    0xE354 -> if (connections == 1) inTurn = give(s)

                    0xE347, 0xC5A3 -> {
                        val blocks = ranges(body, if (proto == 0xE3) 4 else 8)
                        asked += blocks.map { it.first }
                        if (!inTurn) continue
                        inTurn = false
                        oneTurn(s, blocks)
                        if (turnsGiven < turns) inTurn = give(s) else if (closesAfter) return s.close()
                    }
                }
            }
        }

        private fun give(s: Socket): Boolean {
            turnsGiven++
            send(s, 0xE3, byteArrayOf(0x55))
            return true
        }

        private fun oneTurn(s: Socket, blocks: List<IntRange>) {
            if (holds) return
            sendBlock(s, blocks.first())
            send(s, 0xE3, byteArrayOf(0x57))
            if (lateData) sendBlock(s, blocks[1])
            send(s, 0xC5, byteArrayOf(0x60, 7, 0) + ByteArray(10))
            turnOver = true
        }

        private fun sendBlock(s: Socket, r: IntRange) {
            for (at in r step 10_240) {
                val end = minOf(at + 10_240, r.last + 1)
                val head = ByteBuffer.allocate(1 + 16 + 8).order(ByteOrder.LITTLE_ENDIAN).put(0x46).put(HASH_BYTES).putInt(at).putInt(end).array()
                send(s, 0xE3, head + DATA.copyOfRange(at, end))
            }
        }

        private fun ranges(body: ByteArray, width: Int): List<IntRange> {
            val b = ByteBuffer.wrap(body, 17, 6 * width).order(ByteOrder.LITTLE_ENDIAN)
            val v = List(6) { if (width == 4) b.int else b.long.toInt() }
            return (0 until 3).filter { v[it + 3] > v[it] }.map { v[it] until v[it + 3] }
        }

        /** OP_HELLOANSWER: user hash, id (its address), port, no tag, no server. */
        private fun helloAnswer(): ByteArray = ByteBuffer.allocate(1 + 16 + 4 + 2 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x4C).put(ByteArray(16) { (it + 7).toByte() })
            .put(InetAddress.getByName(SOURCE).address).putShort(port.toShort()).putInt(0)
            .putInt(0).putShort(0).array()

        private fun send(s: Socket, proto: Int, body: ByteArray) {
            val out = ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(proto.toByte()).putInt(body.size).put(body).array()
            s.getOutputStream().write(out)
            s.getOutputStream().flush()
        }

        override fun close() {
            runCatching { server.close() }
            sockets.forEach { runCatching { it.close() } }
        }
    }

    private companion object {
        val SOURCE: String = System.getProperty("vf.a", "10.77.0.1")
        val US: String = System.getProperty("vf.c", "10.77.0.4")

        /** 14 blocks, one part: as many turns, more than the ten failures after which a source is dropped. */
        val DATA: ByteArray = Random(8).nextBytes(14 * Constants.BLOCK_SIZE_INT - 1_000)
        val HASH_BYTES: ByteArray = MD4().apply { update(DATA) }.digest()
        val HASH: String = HASH_BYTES.joinToString("") { "%02x".format(it) }
    }
}
