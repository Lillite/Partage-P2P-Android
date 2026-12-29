package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import org.dkf.jed2k.Constants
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * ED-79 à ED-81 : ce qui freinait la réception eMule.
 *
 * 1. ED-79. Trois blocs demandés d'un coup, puis rien avant l'arrivée des trois : la source attendait un
 *    aller-retour tous les 540 Ko. Trois restent maintenant demandés en permanence, comme eMule et aMule.
 * 2. ED-80. Tous les tampons pris (blocs arrivés dans le désordre, beaucoup de sources) : la source suivante
 *    était fermée et perdue. Elle attend maintenant un tampon.
 * 3. ED-81. Au redémarrage, les blocs reçus au-delà du nombre de tampons étaient oubliés et téléchargés de nouveau.
 */
class DebitEmuleTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess

    @Before fun setUp() {
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", listOf(SOURCE, US).all { bindable(it) })
        root = Files.createTempDirectory("debit-emule").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteRecursively()
    }

    /** [diskBufferMb] 4 is the smallest setting: 21 buffers. */
    private fun engine(diskBufferMb: Int): Ed2kEngine {
        val e = Ed2kEngine(
            dataDir = File(root, "data"),
            downloadDir = File(root, "recus").apply { mkdirs() },
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(
                tcpPort = ServerSocket().use { s -> s.bind(InetSocketAddress(US, 0))
                    s.localPort },
                kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
                kad = false, portMapping = false, diskBufferMb = diskBufferMb,
            ),
            bindAddress = { InetAddress.getByName(US) },
        )
        engines += e
        e.start()
        return e
    }

    private fun add(e: Ed2kEngine, f: Content, sources: List<Source>) {
        val from = sources.joinToString(",") { "$SOURCE:${it.port}" }
        kotlinx.coroutines.runBlocking { e.add(Links.parse("ed2k://|file|debit.bin|${f.data.size}|${f.hex}|/|sources,$from|/")!!) }
    }

    private fun waitFor(what: String, timeoutMs: Long, state: () -> String = { "" }, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(20)
        }
        throw AssertionError("$what : délai dépassé ${state()}")
    }

    private fun received(f: Content) = File(root, "recus/debit.bin").takeIf { it.length() == f.data.size.toLong() }

    private fun waitForTheFile(e: Ed2kEngine, f: Content, timeoutMs: Long) {
        waitFor("fichier entier", timeoutMs, { e.transfers.value.toString() }) { e.transfers.value.any { it.progress >= 1f } && received(f) != null }
        assertArrayEquals("contenu", f.data, received(f)!!.readBytes())
    }

    private fun source(f: Content, id: Int, delayMs: Long = 0, blocks: Int = Int.MAX_VALUE, pauseMs: Long = 0, port: Int = 0, rate: Int = 0) =
        Source(f, id, delayMs, blocks, pauseMs, port, rate).also { closers += it }

    @Test fun aNewBlockIsAskedAsSoonAsOneCame() {
        val f = Content(6 * BLOCK)
        // only the first block is sent: the next request must not wait for the two others
        val s = source(f, 1, blocks = 1)
        add(engine(32), f, listOf(s))
        waitFor("quatrième bloc demandé", 20_000, { "demandés : ${s.asked}" }) { s.asked.size >= 4 }
        assertEquals("trois blocs en attente, pas davantage", 4, s.asked.size)
        assertEquals("aucun bloc demandé deux fois", s.asked.toSet().size, s.asked.size)
    }

    @Test fun aFarSourceIsNotLeftIdle() {
        val f = Content(32 * BLOCK)
        val s = source(f, 1, delayMs = 300, rate = 1 shl 20)
        val e = engine(32)
        add(e, f, listOf(s))
        waitFor("premier bloc demandé", 20_000) { s.asked.isNotEmpty() }
        val t0 = System.nanoTime()
        waitForTheFile(e, f, 60_000)
        val ms = (System.nanoTime() - t0) / 1_000_000
        // a round trip lost for every three blocks left it idle 3 s
        println("ED-79 : 32 blocs (6,2 Mo) d'une source de 1 Mio/s à 300 ms en $ms ms, ${f.data.size / 1024 * 1000L / ms} Kio/s, source sans demande ${s.idleMs} ms")
        assertTrue("source sans demande pendant ${s.idleMs} ms", s.idleMs < 1_500)
    }

    @Test fun moreSourcesThanBuffersAreAllKept() {
        val f = Content(Ed2kHasher.PART_SIZE.toInt() * 4)
        // each block comes in two halves, so that 40 sources hold one each: twice the buffers there are
        val sources = (1..40).map { source(f, it, pauseMs = 700) }
        val e = engine(4)
        add(e, f, sources)
        // counted while blocks are left to ask: once there are none, a source with nothing more to give is closed on purpose
        val all = (f.data.size + BLOCK - 1) / BLOCK
        waitFor("tous les blocs demandés", 90_000, { e.transfers.value.toString() }) { sources.flatMap { it.asked }.toSet().size >= all }
        val lost = sources.count { it.lostWhileSending }
        waitForTheFile(e, f, 60_000)
        assertEquals("sources perdues faute de tampon", 0, lost)
        assertTrue("sources utilisées : ${sources.count { it.asked.isNotEmpty() }}", sources.count { it.asked.isNotEmpty() } > 25)
    }

    @Test fun everyBlockReceivedIsKeptAfterARestart() {
        val f = Content(Ed2kHasher.PART_SIZE.toInt() * 2)
        val first = source(f, 1, blocks = 45)
        val e = engine(32)
        add(e, f, listOf(first))
        waitFor("45 blocs reçus", 40_000, { "${first.sent.size}" }) { first.sent.size == 45 && first.asked.size >= 47 }
        e.close()
        engines.clear()
        first.close()
        // the same source, whole this time (the engine knows it from before)
        val again = source(f, 1, port = first.port)
        // 21 buffers for the 45 blocks of an unfinished part to read back
        val e2 = engine(4)
        e2.addSources(f.hex, listOf("$SOURCE:${again.port}"))
        waitForTheFile(e2, f, 60_000)
        // the last ones may still have been on their way to the disk when the engine closed
        val twice = again.sent.filter { it in first.sent.take(43) }
        assertEquals("blocs téléchargés deux fois : $twice", 0, twice.size)
    }

    private class Content(size: Int) {
        val data: ByteArray = Random(5).nextBytes(size)
        val parts: List<ByteArray> = (0 until size step Ed2kHasher.PART_SIZE.toInt()).map { from ->
            MD4().apply { update(data, from, minOf(Ed2kHasher.PART_SIZE.toInt(), size - from)) }.digest()
        }.let { if (size % Ed2kHasher.PART_SIZE.toInt() == 0) it + listOf(MD4().digest()) else it }
        val hash: ByteArray = if (parts.size == 1) parts[0] else MD4().apply { parts.forEach { update(it) } }.digest()
        val hex: String = hash.joinToString("") { "%02x".format(it) }
    }

    /**
     * A complete source that gives a slot at once and sends the blocks asked, [delayMs] after each
     * request (the round trip), [blocks] at most; [pauseMs] in the middle of each block; [rate] bytes per second (0: no limit).
     */
    private class Source(private val f: Content, private val id: Int, private val delayMs: Long, private val blocks: Int, private val pauseMs: Long, at: Int, private val rate: Int) : AutoCloseable {
        private val server = ServerSocket().apply { reuseAddress = true
            bind(InetSocketAddress(SOURCE, at)) }
        val port: Int = server.localPort

        /** Start of every block asked, and of every one sent whole, in order. */
        val asked = ConcurrentLinkedQueue<Int>()
        val sent = ConcurrentLinkedQueue<Int>()

        @Volatile var lostWhileSending = false

        /** Time spent between two blocks with nothing to send: every request had come too late. */
        @Volatile var idleMs = 0L
            private set

        @Volatile private var closing = false

        private val sockets = ConcurrentLinkedQueue<Socket>()
        private val left = AtomicInteger(blocks)

        private class Due(val at: Long, val from: Int, val to: Int)

        init {
            Thread {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    sockets += s
                    Thread { runCatching { serve(s) } }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }.start()
        }

        private fun ask(d: Due, due: LinkedBlockingQueue<Due>) {
            due.add(d)
            asked.add(d.from)
        }

        private fun startSending(s: Socket, due: LinkedBlockingQueue<Due>) {
            Thread { runCatching { sendAll(s, due) }.onFailure { if (!closing && !s.isClosed) lostWhileSending = true } }.apply { isDaemon = true }.start()
        }

        private fun serve(s: Socket) {
            val due = LinkedBlockingQueue<Due>()
            startSending(s, due)
            val input = DataInputStream(s.getInputStream().buffered())
            while (true) {
                val proto = input.readUnsignedByte()
                val body = ByteArray(Integer.reverseBytes(input.readInt())).also { input.readFully(it) }
                when ((proto shl 8) or (body[0].toInt() and 0xFF)) {
                    0xE301 -> send(s, helloAnswer())
                    0xE358 -> send(s, byteArrayOf(0x59) + f.hash + byteArrayOf(9, 0) + "debit.bin".toByteArray())
                    0xE34F -> send(s, byteArrayOf(0x50) + f.hash + byteArrayOf(0, 0))
                    0xE351 -> send(s, byteArrayOf(0x52) + f.hash + byteArrayOf(f.parts.size.toByte(), 0) + f.parts.reduce { a, b -> a + b })
                    0xE354 -> send(s, byteArrayOf(0x55))
                    0xE347 -> ranges(body, 4).forEach { ask(it, due) }
                    0xC5A3 -> ranges(body, 8).forEach { ask(it, due) }
                }
            }
        }

        private fun ranges(body: ByteArray, width: Int): List<Due> {
            val b = ByteBuffer.wrap(body, 17, 6 * width).order(ByteOrder.LITTLE_ENDIAN)
            val v = List(6) { if (width == 4) b.int else b.long.toInt() }
            return (0 until 3).filter { v[it + 3] > v[it] }.map { Due(System.currentTimeMillis() + delayMs, v[it], v[it + 3]) }
        }

        private fun sendAll(s: Socket, due: LinkedBlockingQueue<Due>) {
            var next = System.nanoTime()
            while (true) {
                val from = System.currentTimeMillis()
                val d = due.take()
                if (left.getAndDecrement() <= 0) continue
                pause((d.at - System.currentTimeMillis()) * 1_000_000)
                if (sent.isNotEmpty()) idleMs += System.currentTimeMillis() - from
                next = sendBlock(s, d, next)
                sent.add(d.from)
            }
        }

        private fun pause(ns: Long) {
            if (ns > 0) Thread.sleep(ns / 1_000_000, (ns % 1_000_000).toInt())
        }

        /** Sends one block in packets of 10 KB; [start] and the value returned: when the next packet may leave, for [rate]. */
        private fun sendBlock(s: Socket, d: Due, start: Long): Long {
            var next = start
            for (at in d.from until d.to step 10_240) {
                val end = minOf(at + 10_240, d.to)
                val head = ByteBuffer.allocate(1 + 16 + 8).order(ByteOrder.LITTLE_ENDIAN).put(0x46).put(f.hash).putInt(at).putInt(end).array()
                send(s, head + f.data.copyOfRange(at, end))
                if (rate > 0) next = maxOf(next, System.nanoTime() - 5_000_000) + (end - at) * 1_000_000_000L / rate
                pause(next - System.nanoTime())
                if (at - d.from in 92_160..102_399) Thread.sleep(pauseMs)
            }
            return next
        }

        /** OP_HELLOANSWER: user hash, id (its address), port, no tag, no server. */
        private fun helloAnswer(): ByteArray = ByteBuffer.allocate(1 + 16 + 4 + 2 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x4C).put(ByteArray(16) { (it * 3 + id).toByte() })
            .put(InetAddress.getByName(SOURCE).address).putShort(port.toShort()).putInt(0)
            .putInt(0).putShort(0).array()

        private fun send(s: Socket, body: ByteArray) {
            val out = ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(0xE3.toByte()).putInt(body.size).put(body).array()
            synchronized(s) { s.getOutputStream().write(out)
                s.getOutputStream().flush() }
        }

        override fun close() {
            closing = true
            runCatching { server.close() }
            sockets.forEach { runCatching { it.close() } }
        }
    }

    private companion object {
        val SOURCE: String = System.getProperty("vf.a", "10.77.0.1")
        val US: String = System.getProperty("vf.c", "10.77.0.4")
        const val BLOCK = Constants.BLOCK_SIZE_INT
    }
}
