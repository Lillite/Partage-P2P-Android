package fr.lillite.partage.bittorrent.vuze

import java.io.Closeable
import java.security.SecureRandom
import java.util.TreeMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * LF-18 (BU-150): calls between two nodes of the Vuze/BiglyBT DHT over its DATA packets, as BiglyBT's
 * DHTTransferHandler makes them (the transport of the azmsgsync chat). A handler is registered under
 * a transfer key; a call writes bytes to the other node's handler and waits for the bytes it writes
 * back, matched by the random call key. Up to [VuzeNet.maxData] bytes go in one packet with no
 * acknowledgement; more go in pieces, each sender resending until the receiver acknowledges the
 * whole. Everything is bounded: transfers in progress, their size, their age and the work queue.
 */
// DHTTransferHandler's steps (calls, writes in pieces, reads, acknowledgements, tidying), kept side by side
@Suppress("TooManyFunctions")
class VuzeTransfer(
    private val node: VuzeNet,
    private val clock: () -> Long = System::currentTimeMillis,
    private val resendMs: Long = RESEND_MS,
) : Closeable {
    /** What a registered handler answers to a write ([key] = the call key); null answers nothing. */
    fun interface Handler {
        fun write(from: VuzeContact, key: ByteArray, data: ByteArray): ByteArray?
    }

    /** What a registered handler gives to a read request (azmsgsync's « peek »); null gives nothing. */
    fun interface Reader {
        fun read(from: VuzeContact, key: ByteArray): ByteArray?
    }

    private class Registered(val write: Handler, val read: Reader?)

    private class Call(val connection: Long) {
        val reply = CompletableFuture<ByteArray>()
    }

    /** A write in several pieces being received: gathered until every byte of [total] came. */
    private class Incoming(val from: VuzeContact, val transferKey: ByteArray, val key: ByteArray, val total: Int, val started: Long) {
        val parts = TreeMap<Int, ByteArray>()
        var got = 0

        /** Adds a piece; true when the whole is there. Overlapping pieces are ignored, as BiglyBT does. */
        fun add(start: Int, bytes: ByteArray): Boolean {
            val end = start + bytes.size
            val overlaps = parts.entries.any { (s, b) -> s < end && s + b.size > start }
            if (!overlaps && start >= 0 && end <= total) {
                parts[start] = bytes
                got += bytes.size
            }
            return got == total
        }

        fun whole(): ByteArray = ByteArray(total).also { out -> parts.forEach { (s, b) -> b.copyInto(out, s) } }
    }

    private val random = SecureRandom()
    private val handlers = ConcurrentHashMap<String, Registered>()
    private val calls = ConcurrentHashMap<String, Call>()
    private val incoming = ConcurrentHashMap<String, Incoming>()

    /** Our writes in pieces, by connection: their total length, done when the other side acknowledges all of it. */
    private class Write(val total: Int) {
        val done = CompletableFuture<Boolean>()
    }

    private val writes = ConcurrentHashMap<Long, Write>()

    @Volatile private var closed = false

    /** Our writes in pieces of which the other side acknowledged a piece (it is alive: only the first piece goes again). */
    private val pieceAcknowledged = ConcurrentHashMap.newKeySet<Long>()

    // the handlers' work (decryption, signatures) never runs on the DHT's reading thread; a full queue drops the packet
    private val workers = ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS, ArrayBlockingQueue(QUEUE)) { r ->
        Thread(r, "dht-vuze-transferts").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    // answers in several pieces wait for their acknowledgements (up to a minute) on their own threads, one at a time
    // per address: a forged sender can never hold the workers nor make us send to one address more than once at a time
    private val replies = ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS, ArrayBlockingQueue(REPLY_QUEUE)) { r ->
        Thread(r, "dht-vuze-reponses").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val replying = ConcurrentHashMap.newKeySet<String>()

    private val sweeper = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "dht-vuze-transferts-menage").apply { isDaemon = true } }.apply {
        scheduleWithFixedDelay({ sweep() }, SWEEP_MS, SWEEP_MS, TimeUnit.MILLISECONDS)
    }

    init {
        node.onData = ::onData
    }

    fun register(transferKey: ByteArray, handler: Handler, reader: Reader? = null) {
        handlers[VuzeIds.hex(transferKey)] = Registered(handler, reader)
    }

    fun unregister(transferKey: ByteArray) {
        handlers.remove(VuzeIds.hex(transferKey))
    }

    /** Transfers being received now (for the tests and the diagnostics). */
    fun receiving(): Int = incoming.size

    /**
     * Writes [data] to the handler [transferKey] of [to] and waits for its answer: the bytes, or null
     * after [timeoutMs] or when nothing could be sent. Blocks the calling thread.
     */
    fun call(to: VuzeContact, transferKey: ByteArray, data: ByteArray, timeoutMs: Long = CALL_MS): ByteArray? {
        if (data.size > MAX_TRANSFER) return null
        val callKey = ByteArray(CALL_KEY).also(random::nextBytes)
        val c = Call(node.newConnection())
        val name = VuzeIds.hex(callKey)
        calls[name] = c
        val end = clock() + timeoutMs
        try {
            val sent = if (data.size <= node.maxData) sendOnce(to, c, transferKey, callKey, data, end) else write(to, c.connection, transferKey, callKey, data, end - clock())
            return if (sent) waitFor(c.reply, end - clock()) else null
        } finally {
            calls.remove(name)
        }
    }

    /** One packet, sent again once if nothing came (DHTTransferHandler.writeReadTransfer, no acks); false when it could not go. */
    private fun sendOnce(to: VuzeContact, c: Call, transferKey: ByteArray, callKey: ByteArray, data: ByteArray, end: Long): Boolean {
        repeat(2) {
            if (!node.sendData(to, c.connection, piece(VuzeWire.DATA_WRITE_REQUEST, transferKey, callKey, data, 0, data.size))) return false
            if (waitFor(c.reply, minOf(resendMs, end - clock())) != null || end - clock() < MIN_RETRY_MS) return true
        }
        return true
    }

    /** One write in pieces to [to]; true once it acknowledged the whole (DHTTransferHandler.writeTransfer). */
    private fun write(to: VuzeContact, connection: Long, transferKey: ByteArray, key: ByteArray, data: ByteArray, timeoutMs: Long): Boolean {
        val w = Write(data.size)
        writes[connection] = w
        val end = clock() + timeoutMs
        var acknowledged = false
        try {
            while (!closed && clock() < end) {
                // after a first acknowledgement only the first piece goes again: it asks the other side where it is
                val starts = (0 until data.size step node.maxData).let { if (acknowledged) it.take(1) else it.toList() }
                starts.forEach { s ->
                    val n = minOf(node.maxData, data.size - s)
                    node.sendData(to, connection, piece(VuzeWire.DATA_WRITE_REQUEST, transferKey, key, data.copyOfRange(s, s + n), s, data.size))
                }
                // false when the transfers close: nothing goes again
                waitFor(w.done, minOf(resendMs, end - clock()))?.let { return it }
                acknowledged = acknowledged || pieceAcknowledged.remove(connection)
            }
            return false
        } finally {
            writes.remove(connection)
            pieceAcknowledged.remove(connection)
        }
    }

    private fun piece(type: Int, transferKey: ByteArray, key: ByteArray, bytes: ByteArray, start: Int, total: Int) =
        VuzeAsk.Data(type, transferKey, key, start, bytes.size, total, bytes)

    private fun <T> waitFor(f: CompletableFuture<T>, ms: Long): T? = if (ms <= 0) {
        f.getNow(null)
    } else {
        try {
            f.get(ms, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        } catch (_: ExecutionException) {
            null
        }
    }

    /** Called on the DHT's reading thread: sorts the packet, the work goes to [workers]. */
    internal fun onData(d: VuzeAsk.Data, from: VuzeContact, connection: Long) {
        if (!sane(d)) return
        when (d.type) {
            VuzeWire.DATA_WRITE_REQUEST -> onWrite(d, from, connection)

            // the acknowledgement carries the connection of our write (DHTTransferHandler.sendWriteReply); the whole ends it
            VuzeWire.DATA_WRITE_REPLY -> writes[connection]?.let { w ->
                if (d.start == 0 && d.length == w.total) w.done.complete(true) else pieceAcknowledged += connection
            }

            VuzeWire.DATA_READ_REQUEST -> onRead(d, from, connection)

            else -> Unit // we never read from others: their read replies have no reader
        }
    }

    private fun sane(d: VuzeAsk.Data): Boolean {
        val bounds = d.total in 0..MAX_TRANSFER && d.start >= 0 && d.length >= 0
        // pieces carry their bytes; acknowledgements and read requests carry none (start and length only)
        val carries = d.type == VuzeWire.DATA_WRITE_REQUEST || d.type == VuzeWire.DATA_READ_REPLY
        return bounds && (!carries || d.length == d.data.size)
    }

    private fun onWrite(d: VuzeAsk.Data, from: VuzeContact, connection: Long) {
        val call = calls[VuzeIds.hex(d.key)]
        if (call != null && call.connection != connection) {
            // the answer to one of our calls, written back under its call key with a connection of its own
            if (d.start == 0 && d.length == d.total) call.reply.complete(d.data) else gather(d, from, connection) { call.reply.complete(it) }
            return
        }
        val h = handlers[VuzeIds.hex(d.transferKey)] ?: return
        if (d.start == 0 && d.length == d.total) {
            work { answer(h, from, d.transferKey, d.key, d.data) }
        } else {
            gather(d, from, connection) { whole -> work { answer(h, from, d.transferKey, d.key, whole) } }
        }
    }

    /** Gathers a write in pieces, acknowledging each piece and, at the end, the whole. */
    private fun gather(d: VuzeAsk.Data, from: VuzeContact, connection: Long, whole: (ByteArray) -> Unit) {
        val name = "${from.address}/$connection"
        if (!incoming.containsKey(name) && incoming.size >= MAX_INCOMING) return
        val inc = incoming.getOrPut(name) { Incoming(from, d.transferKey, d.key, d.total, clock()) }
        if (inc.total != d.total) return
        val complete = synchronized(inc) { inc.got < inc.total && inc.add(d.start, d.data) }
        node.sendData(from, connection, ack(d.transferKey, d.key, d.start, d.length))
        if (!complete) return
        incoming.remove(name)
        node.sendData(from, connection, ack(d.transferKey, d.key, 0, d.total))
        whole(inc.whole())
    }

    /** An acknowledgement as BiglyBT writes it (sendWriteReply): no bytes, the span received, total 0. */
    private fun ack(transferKey: ByteArray, key: ByteArray, start: Int, length: Int) =
        VuzeAsk.Data(VuzeWire.DATA_WRITE_REPLY, transferKey, key, start, length, 0, ByteArray(0))

    /** Runs a handler and writes its answer back under the same call key, with a new connection. */
    private fun answer(h: Registered, from: VuzeContact, transferKey: ByteArray, key: ByteArray, data: ByteArray) {
        val reply = runCatching { h.write.write(from, key, data) }.getOrNull() ?: return
        val connection = node.newConnection()
        if (reply.size <= node.maxData) {
            node.sendData(from, connection, piece(VuzeWire.DATA_WRITE_REQUEST, transferKey, key, reply, 0, reply.size))
        } else {
            val to = from.address.toString()
            if (!replying.add(to)) return
            try {
                replies.execute {
                    try {
                        write(from, connection, transferKey, key, reply, REPLY_MS)
                    } catch (_: InterruptedException) {
                        // the transfers close
                    } finally {
                        replying.remove(to)
                    }
                }
            } catch (_: RejectedExecutionException) {
                replying.remove(to)
            }
        }
    }

    private fun onRead(d: VuzeAsk.Data, from: VuzeContact, connection: Long) {
        val r = handlers[VuzeIds.hex(d.transferKey)]?.read ?: return
        work {
            val bytes = runCatching { r.read(from, d.key) }.getOrNull() ?: return@work
            if (bytes.isEmpty()) {
                node.sendData(from, connection, piece(VuzeWire.DATA_READ_REPLY, d.transferKey, d.key, bytes, 0, 0))
                return@work
            }
            for (s in 0 until bytes.size step node.maxData) {
                val n = minOf(node.maxData, bytes.size - s)
                node.sendData(from, connection, piece(VuzeWire.DATA_READ_REPLY, d.transferKey, d.key, bytes.copyOfRange(s, s + n), s, bytes.size))
            }
        }
    }

    private fun work(job: () -> Unit) {
        try {
            workers.execute(job)
        } catch (_: RejectedExecutionException) {
            // too much at once: this packet is dropped, its sender tries again
        }
    }

    private fun sweep() {
        val now = clock()
        incoming.entries.removeIf { now - it.value.started > INCOMING_MS }
    }

    override fun close() {
        closed = true
        if (node.onData == ::onData) node.onData = null
        calls.values.forEach { it.reply.complete(null) }
        writes.values.forEach { it.done.complete(false) }
        workers.shutdownNow()
        replies.shutdownNow()
        sweeper.shutdownNow()
    }

    companion object {
        /** azmsgsync gives each call 30 s. */
        const val CALL_MS = 30_000L

        /** A packet with no answer is sent again after 12.5 s (WRITE_XFER_RESEND_DELAY_BASE). */
        const val RESEND_MS = 12_500L
        const val MIN_RETRY_MS = 1_000L

        /** An answer in pieces is given 60 s (WRITE_REPLY_TIMEOUT_BASE). */
        const val REPLY_MS = 60_000L
        const val CALL_KEY = 20

        /** Bounds: 256 KiB a transfer (a chat answer is ≤ 4 KiB of messages), 64 at once, 60 s each. */
        const val MAX_TRANSFER = 256 * 1024
        const val MAX_INCOMING = 64
        const val INCOMING_MS = 60_000L
        const val SWEEP_MS = 10_000L
        const val WORKERS = 2
        const val QUEUE = 64
        const val REPLY_QUEUE = 8
    }
}
