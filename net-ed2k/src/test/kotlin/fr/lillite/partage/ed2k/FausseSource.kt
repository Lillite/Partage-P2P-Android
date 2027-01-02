package fr.lillite.partage.ed2k

import org.dkf.jed2k.hash.MD4
import java.io.DataInputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import kotlin.random.Random

/** A made-up file with its eMule hash, the same at every run; [compressible]: packed, it takes about half its size. */
internal class ContenuFactice(size: Int, compressible: Boolean = false) {
    val data: ByteArray = Random(5).nextBytes(size).also { d -> if (compressible) for (i in d.indices) d[i] = (d[i].toInt() and 0x0F).toByte() }
    val parts: List<ByteArray> = (0 until size step Ed2kHasher.PART_SIZE.toInt()).map { from ->
        MD4().apply { update(data, from, minOf(Ed2kHasher.PART_SIZE.toInt(), size - from)) }.digest()
    }.let { if (size % Ed2kHasher.PART_SIZE.toInt() == 0) it + listOf(MD4().digest()) else it }
    val hash: ByteArray = if (parts.size == 1) parts[0] else MD4().apply { parts.forEach { update(it) } }.digest()
    val hex: String = hash.joinToString("") { "%02x".format(it) }

    /** Its link, given with [sources]. */
    fun link(sources: List<FausseSource>): String =
        "ed2k://|file|debit.bin|${data.size}|$hex|/|sources,${sources.joinToString(",") { "${it.host}:${it.port}" }}|/"
}

/** How a [FausseSource] sends. */
internal data class Envoi(
    /** The round trip: a block leaves that long after it was asked. */
    val delayMs: Long = 0,
    /** It sends that many blocks, then nothing more. */
    val blocks: Int = Int.MAX_VALUE,
    /** Wait in the middle of each block. */
    val pauseMs: Long = 0,
    /** Bytes per second, as they go over the network; 0: no limit. */
    val rate: Int = 0,
    /** Blocks sent compressed (OP_COMPRESSEDPART), as eMule does for most files that are not already. */
    val packed: Boolean = false,
    /** Round trip of the questions that come before the first block (hello, name, parts, slot). */
    val answerMs: Long = 0,
    /** It no longer has the file: OP_FILEREQANSNOFIL to each question about it. */
    val gone: Boolean = false,
    /** The parts it has, told as eMule does (first part: lowest bit); null: the whole file. */
    val has: Set<Int>? = null,
    /**
     * As a real eMule: its name and versions in its greeting (eMuleAI drops a source without them), and a
     * block already sent over a connection is not sent there again (eMule's uploader keeps the list of those done).
     */
    val named: Boolean = false,
)

/** An eMule source on [host] that gives a slot at once and sends the blocks asked, as [how] says. */
internal class FausseSource(val host: String, private val f: ContenuFactice, private val id: Int, private val how: Envoi = Envoi(), at: Int = 0) : AutoCloseable {
    private val server = listening(at)
    val port: Int = server.localPort

    /** Start of every block asked (once while it waits), and of every one sent whole, in order. */
    val asked = ConcurrentLinkedQueue<Int>()
    val sent = ConcurrentLinkedQueue<Int>()

    /** Every request, those for a block it had not sent yet included. */
    val requested = ConcurrentLinkedQueue<Int>()

    /** System.nanoTime() of the first block asked and of the last one sent; 0: none yet. */
    @Volatile var firstAsked = 0L
        private set

    @Volatile var lastSent = 0L
        private set

    @Volatile var lostWhileSending = false
        private set

    /** Time spent between two blocks with nothing to send: every request had come too late. */
    @Volatile var idleMs = 0L
        private set

    /** Every question received (protocol and opcode), with its System.nanoTime(). */
    val questions = ConcurrentLinkedQueue<Pair<Int, Long>>()

    @Volatile private var closing = false

    private val sockets = ConcurrentLinkedQueue<Socket>()
    private val left = AtomicInteger(how.blocks)

    /** Connections taken since the start. */
    val links: Int get() = sockets.size

    /** Every connection cut at once, as when a network goes away. */
    fun cut() = sockets.forEach {
        runCatching {
            it.setSoLinger(true, 0)
            it.close()
        }
    }

    private class Due(val at: Long, val from: Int, val to: Int)

    /** One connection: the blocks it waits for. */
    private class Link(val socket: Socket) {
        val due = LinkedBlockingQueue<Due>()
        val waiting: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    }

    init {
        Thread {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                sockets += s
                Thread { Link(s).let { l -> runCatching { serve(l) }.also { l.due.add(END) } } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    /** [at] was a source closed just before: its connections may take a moment to leave the port. */
    private fun listening(at: Int): ServerSocket {
        val until = System.currentTimeMillis() + 5_000
        while (true) {
            val s = ServerSocket().apply { reuseAddress = true }
            try {
                return s.apply { bind(InetSocketAddress(host, at)) }
            } catch (e: BindException) {
                s.close()
                if (at == 0 || System.currentTimeMillis() > until) throw e
                Thread.sleep(50)
            }
        }
    }

    /** aMule and eMule repeat the blocks they still wait for in each request: sent once, as an eMule source does. */
    private fun ask(l: Link, d: Due) {
        if (firstAsked == 0L) firstAsked = System.nanoTime()
        requested.add(d.from)
        if (!l.waiting.add(d.from)) return
        l.due.add(d)
        asked.add(d.from)
    }

    private fun startSending(l: Link) {
        Thread { runCatching { sendAll(l) }.onFailure { if (!closing && !l.socket.isClosed) lostWhileSending = true } }.apply { isDaemon = true }.start()
    }

    private fun serve(l: Link) {
        val s = l.socket
        startSending(l)
        val input = DataInputStream(s.getInputStream().buffered())
        while (true) {
            val proto = input.readUnsignedByte()
            val body = ByteArray(Integer.reverseBytes(input.readInt())).also { input.readFully(it) }
            val question = (proto shl 8) or (body[0].toInt() and 0xFF)
            questions.add(question to System.nanoTime())
            when (question) {
                0xE301 -> answer(s, helloAnswer())
                0xE358 -> if (how.gone) answer(s, byteArrayOf(0x48) + f.hash) else answer(s, byteArrayOf(0x59) + f.hash + byteArrayOf(9, 0) + "debit.bin".toByteArray())
                0xE34F -> if (how.gone) answer(s, byteArrayOf(0x48) + f.hash) else answer(s, byteArrayOf(0x50) + f.hash + status())
                0xE351 -> answer(s, byteArrayOf(0x52) + f.hash + byteArrayOf(f.parts.size.toByte(), 0) + f.parts.reduce { a, b -> a + b })
                0xE354 -> answer(s, byteArrayOf(0x55))
                0xE347 -> ranges(body, 4).forEach { ask(l, it) }
                0xC5A3 -> ranges(body, 8).forEach { ask(l, it) }
            }
        }
    }

    /** As eMule's WritePartStatus: the count of parts, then a bit for each; a count of 0: complete. */
    private fun status(): ByteArray {
        val has = how.has ?: return byteArrayOf(0, 0)
        val count = f.data.size / Ed2kHasher.PART_SIZE.toInt() + 1
        val bits = ByteArray((count + 7) / 8)
        has.forEach { bits[it / 8] = (bits[it / 8].toInt() or (1 shl (it % 8))).toByte() }
        return byteArrayOf(count.toByte(), 0) + bits
    }

    private fun ranges(body: ByteArray, width: Int): List<Due> {
        val b = ByteBuffer.wrap(body, 17, 6 * width).order(ByteOrder.LITTLE_ENDIAN)
        val v = List(6) { if (width == 4) b.int else b.long.toInt() }
        return (0 until 3).filter { v[it + 3] > v[it] }.map { Due(System.currentTimeMillis() + how.delayMs, v[it], v[it + 3]) }
    }

    private fun sendAll(l: Link) {
        var next = System.nanoTime()
        while (true) {
            val from = System.currentTimeMillis()
            val d = l.due.take()
            if (d === END) return
            if (left.getAndDecrement() <= 0) continue
            pause((d.at - System.currentTimeMillis()) * 1_000_000)
            if (sent.isNotEmpty()) idleMs += System.currentTimeMillis() - from
            next = if (how.packed) sendPacked(l.socket, d, next) else sendPlain(l.socket, d, next)
            if (!how.named) l.waiting.remove(d.from)
            lastSent = System.nanoTime()
            sent.add(d.from)
        }
    }

    private fun pause(ns: Long) {
        if (ns > 0) Thread.sleep(ns / 1_000_000, (ns % 1_000_000).toInt())
    }

    /** Sends one block in packets of 10 KB; [start] and the value returned: when the next packet may leave, for [Envoi.rate]. */
    private fun sendPlain(s: Socket, d: Due, start: Long): Long {
        var next = start
        for (at in d.from until d.to step PACKET) {
            val end = minOf(at + PACKET, d.to)
            val head = ByteBuffer.allocate(1 + 16 + 8).order(ByteOrder.LITTLE_ENDIAN).put(0x46).put(f.hash).putInt(at).putInt(end).array()
            send(s, head + f.data.copyOfRange(at, end))
            next = paced(next, end - at)
            if (at - d.from in 92_160..102_399) Thread.sleep(how.pauseMs)
        }
        return next
    }

    /** OP_COMPRESSEDPART: the block compressed whole, its slices each with its start and its packed size. */
    private fun sendPacked(s: Socket, d: Due, start: Long): Long {
        var next = start
        val packed = ByteArray(d.to - d.from + 1024)
        val size = Deflater().run {
            setInput(f.data, d.from, d.to - d.from)
            finish()
            deflate(packed).also { end() }
        }
        for (at in 0 until size step PACKET) {
            val end = minOf(at + PACKET, size)
            val head = ByteBuffer.allocate(1 + 16 + 8).order(ByteOrder.LITTLE_ENDIAN).put(0x40).put(f.hash).putInt(d.from).putInt(size).array()
            send(s, head + packed.copyOfRange(at, end), 0xC5)
            next = paced(next, end - at)
        }
        return next
    }

    private fun paced(next: Long, bytes: Int): Long {
        val after = if (how.rate > 0) maxOf(next, System.nanoTime() - 5_000_000) + bytes * 1_000_000_000L / how.rate else next
        pause(after - System.nanoTime())
        return after
    }

    /** OP_HELLOANSWER: user hash, id (its address), port, tags ([Envoi.named]), no server. */
    private fun helloAnswer(): ByteArray {
        val tags = if (how.named) NAME_AND_VERSION else ByteArray(0)
        return ByteBuffer.allocate(1 + 16 + 4 + 2 + 4 + tags.size + 6).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x4C).put(ByteArray(16) { (it * 3 + id).toByte() })
            .put(InetAddress.getByName(host).address).putShort(port.toShort()).putInt(if (how.named) 3 else 0).put(tags)
            .putInt(0).putShort(0).array()
    }

    private val later by lazy { Executors.newSingleThreadScheduledExecutor { Thread(it).apply { isDaemon = true } } }

    private fun answer(s: Socket, body: ByteArray) {
        if (how.answerMs == 0L) send(s, body) else later.schedule({ runCatching { send(s, body) } }, how.answerMs, TimeUnit.MILLISECONDS)
    }

    private fun send(s: Socket, body: ByteArray, proto: Int = 0xE3) {
        val out = ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(proto.toByte()).putInt(body.size).put(body).array()
        synchronized(s) {
            s.getOutputStream().write(out)
            s.getOutputStream().flush()
        }
    }

    override fun close() {
        closing = true
        runCatching { server.close() }
        if (how.answerMs > 0) later.shutdownNow()
        sockets.forEach { runCatching { it.close() } }
    }

    private companion object {
        const val PACKET = 10_240

        /** CT_NAME « banc », CT_VERSION 60 (eD2k) and CT_EMULE_VERSION 0.50a, as eMule writes them: without the last, eMule asks another way. */
        val NAME_AND_VERSION = byteArrayOf(2, 1, 0, 1, 4, 0) + "banc".toByteArray() + byteArrayOf(3, 1, 0, 0x11, 60, 0, 0, 0) +
            byteArrayOf(3, 1, 0, 0xFB.toByte(), 0, 0xC8.toByte(), 0, 0)

        /** The connection is over: its sending thread ends too, else it would keep the whole file in memory. */
        val END = Due(0, 0, 0)
    }
}
