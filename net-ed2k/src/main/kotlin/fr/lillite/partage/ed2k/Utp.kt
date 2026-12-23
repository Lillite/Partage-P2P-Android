package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * uTP (BEP 29) as libutp speaks it, for eMuleAI's NAT traversal: eMuleAI carries libutp packets
 * in its client UDP frames (0xB2 0x00) and runs the ordinary eD2k TCP protocol over the stream.
 *
 * libutp's rules followed here: a SYN carries the connector's receive ID and its first sequence
 * number; the connector sends with ID + 1, the acceptor with the SYN's ID and receives on ID + 1.
 * Every packet carries the next sequence number to be sent (ST_STATE does not consume one) and
 * the last one received in order. ST_DATA and ST_FIN consume a number. Extensions are skipped,
 * the selective acknowledgement (extension 1) is read and sent.
 *
 * Congestion control is a TCP-like window (slow start, halved on loss): libutp does not care
 * how the other side paces itself, only that it respects the advertised receive window.
 */
class UtpEndpoint(
    /** Sends one uTP packet to the peer (the caller wraps it in eMuleAI's frame). */
    private val send: (InetSocketAddress, ByteArray) -> Unit,
    /** An incoming SYN from [from]: return what to do with the connection, null to ignore it. */
    private val accept: (from: InetSocketAddress) -> ((UtpConnection) -> Unit)?,
    /** Largest payload per packet: 2 frame bytes + 20 header bytes + this stay under 1 200. */
    internal val segment: Int = 1_150,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()
    private val conns = ConcurrentHashMap<String, UtpConnection>()

    val connections: Int get() = conns.size

    private fun key(a: InetSocketAddress, recvId: Int) = "${a.address.hostAddress}:${a.port}/$recvId"

    internal fun now(): Long = clock()

    internal fun micros(): Int = (System.nanoTime() / 1_000).toInt()

    internal fun sendPacket(to: InetSocketAddress, data: ByteArray) {
        runCatching { send(to, data) }
    }

    internal fun forget(c: UtpConnection) { conns.remove(key(c.peer, c.recvId), c) }

    /**
     * Starts a connection to [to]; [onResult] gets the stream once the SYN is acknowledged, or
     * null after [timeoutMs]. The SYN is repeated every [synEvery] ms: the first ones usually die
     * in a NAT that the other side has not opened yet.
     */
    fun connect(to: InetSocketAddress, timeoutMs: Long = 20_000, synEvery: Long = 700, onResult: (UtpConnection?) -> Unit): UtpConnection? {
        // the same ceiling as incoming streams: hole punches from many ports cannot multiply ours
        if (conns.size >= MAX_CONNS) { onResult(null); return null }
        var recv: Int
        do { recv = random.nextInt(0x10000) } while (conns.containsKey(key(to, recv)))
        val c = UtpConnection(this, to, recvId = recv, sendId = (recv + 1) and 0xFFFF, initiator = true)
        c.startConnect(random.nextInt(0x10000), timeoutMs, synEvery, onResult)
        conns[key(to, recv)] = c
        c.sendSyn()
        return c
    }

    /** One uTP packet from [from] (without eMuleAI's two frame bytes). */
    fun onPacket(from: InetSocketAddress, p: ByteArray, off: Int = 0, len: Int = p.size - off) {
        if (len < HEADER) return
        val b = ByteBuffer.wrap(p, off, len)
        val tv = b.get(off).toInt() and 0xFF
        if (tv and 0x0F != VERSION) return
        val type = tv ushr 4
        val id = b.getShort(off + 2).toInt() and 0xFFFF
        when (type) {
            ST_RESET -> {
                // The ID is our receive or send ID: initiator sends on recv+1, acceptor on recv-1.
                (conns[key(from, id)] ?: conns[key(from, (id - 1) and 0xFFFF)]?.takeIf { it.sendId == id }
                    ?: conns[key(from, (id + 1) and 0xFFFF)]?.takeIf { it.sendId == id })?.onReset()
            }
            ST_SYN -> {
                val existing = conns[key(from, (id + 1) and 0xFFFF)]
                if (existing != null) { existing.onPacket(p, off, len); return }
                if (conns.size >= MAX_CONNS) return
                val handler = accept(from) ?: return
                val c = UtpConnection(this, from, recvId = (id + 1) and 0xFFFF, sendId = id, initiator = false)
                conns[key(from, c.recvId)] = c
                c.onSyn(p, off, len, random.nextInt(0x10000))
                Thread({ runCatching { handler(c) }.onFailure { c.close() } }, "utp-entrant").apply { isDaemon = true; start() }
            }
            else -> conns[key(from, id)]?.onPacket(p, off, len)
        }
    }

    /** About every 20 ms: retransmissions, keep-alives, time-outs. */
    fun tick() {
        val t = now()
        for (c in conns.values) runCatching { c.tick(t) }
    }

    fun close() {
        conns.values.forEach { it.close() }
        conns.clear()
    }

    companion object {
        const val VERSION = 1
        const val ST_DATA = 0
        const val ST_FIN = 1
        const val ST_STATE = 2
        const val ST_RESET = 3
        const val ST_SYN = 4
        const val HEADER = 20
        const val MAX_CONNS = 256
        const val KIND = "NAT-T eMuleAI"

        /** a - b on 16-bit sequence numbers, in -32768..32767. */
        fun seqDiff(a: Int, b: Int): Int = ((a - b + 0x8000) and 0xFFFF) - 0x8000
    }
}

/** One uTP stream (a [PeerStream] for [PeerBridge]). */
class UtpConnection internal constructor(
    private val owner: UtpEndpoint,
    val peer: InetSocketAddress,
    val recvId: Int,
    val sendId: Int,
    val initiator: Boolean,
) : PeerStream {
    override val kind: String get() = UtpEndpoint.KIND
    override val remote: String get() = "${peer.address.hostAddress}:${peer.port}"
    @Volatile var connected = false
        private set
    @Volatile var closed = false
        private set
    /** True once the peer sent us payload: a RESET before that means it never took the stream. */
    @Volatile var gotData = false
        private set
    /** Called when the peer resets the stream (eMuleAI resets a SYN that came before the rendezvous). */
    @Volatile var whenReset: (() -> Unit)? = null

    private val lock = ReentrantLock()
    private val readable = lock.newCondition()
    private val writable = lock.newCondition()

    // connect
    private var connectUntil = 0L
    private var synEvery = 700L
    private var lastSyn = 0L
    private var synSeq = 0
    private var onConnect: ((UtpConnection?) -> Unit)? = null

    // send side
    private class Seg(val seq: Int, val type: Int, val data: ByteArray, var sentAt: Long = 0, var retries: Int = 0)
    private val pending = ArrayDeque<Seg>()
    private val inflight = TreeMap<Int, Seg>(compareBy { UtpEndpoint.seqDiff(it, base) })
    /** Sequence numbers are compared relative to the oldest one still in flight. */
    private var base = 0
    private var seqNr = 0
    private var pendingBytes = 0
    private var inflightBytes = 0
    private var cwnd = 10.0
    private var ssthresh = 256.0
    private var peerWindow = 64 * 1024
    private var srtt = 0.0
    private var rttvar = 0.0
    private var rto = 1_000L
    private var dupAcks = 0
    private var lastAckNr = -1
    private var recoverUntil = 0
    private var finQueued = false
    private var finSeq = -1
    private var finAcked = false

    // receive side
    private var ackNr = 0
    private val outOfOrder = HashMap<Int, ByteArray>()
    private var oooBytes = 0
    /** The receive window in our last packet: a reader that frees room reopens it (libutp waits). */
    private var advertised = RX_LIMIT
    private var peerFin = -1
    private val rx = ArrayDeque<ByteArray>()
    private var rxHead = 0
    private var rxBytes = 0
    private var eof = false
    private var replyMicro = 0
    private var lastHeard = owner.now()
    private var lastSent = 0L

    // ---- connection set-up ----

    internal fun startConnect(seq: Int, timeoutMs: Long, every: Long, done: (UtpConnection?) -> Unit) {
        synSeq = seq
        seqNr = (seq + 1) and 0xFFFF
        base = seqNr
        connectUntil = owner.now() + timeoutMs
        synEvery = every
        onConnect = done
    }

    internal fun sendSyn() {
        lastSyn = owner.now()
        owner.sendPacket(peer, header(UtpEndpoint.ST_SYN, recvId, synSeq, 0))
    }

    internal fun onSyn(p: ByteArray, off: Int, len: Int, ourSeq: Int) {
        lock.withLock {
            val b = ByteBuffer.wrap(p, off, len)
            ackNr = b.getShort(off + 16).toInt() and 0xFFFF
            seqNr = ourSeq
            base = seqNr
            replyMicro = owner.micros() - b.getInt(off + 4)
            peerWindow = b.getInt(off + 12).takeIf { it > 0 } ?: peerWindow
            connected = true
            lastHeard = owner.now()
            sendState()
        }
    }

    // ---- receiving ----

    internal fun onReset() {
        lock.withLock { fail(Texts.get("ed2k.utp.refuseePairReset")) }
        finishConnect(null)
        whenReset?.let { runCatching { it() } }
    }

    internal fun onPacket(p: ByteArray, off: Int, len: Int) {
        var justConnected = false
        lock.withLock {
            if (closed && !finQueued) return
            val b = ByteBuffer.wrap(p, off, len)
            val type = (p[off].toInt() and 0xFF) ushr 4
            val tv = b.getInt(off + 4)
            val wnd = b.getInt(off + 12)
            val seq = b.getShort(off + 16).toInt() and 0xFFFF
            val ack = b.getShort(off + 18).toInt() and 0xFFFF
            lastHeard = owner.now()
            replyMicro = owner.micros() - tv
            if (wnd >= 0) peerWindow = wnd
            // extensions
            var ext = p[off + 1].toInt() and 0xFF
            var at = off + UtpEndpoint.HEADER
            var sack: ByteArray? = null
            while (ext != 0) {
                if (at + 2 > off + len) return
                val next = p[at].toInt() and 0xFF
                val l = p[at + 1].toInt() and 0xFF
                if (at + 2 + l > off + len) return
                if (ext == 1) sack = p.copyOfRange(at + 2, at + 2 + l)
                ext = next
                at += 2 + l
            }
            if (type == UtpEndpoint.ST_SYN) {
                // our SYN-ACK was lost: say it again
                if (!initiator) sendState()
                return
            }
            if (!connected) {
                // libutp takes any packet acknowledging the SYN: eMuleAI says Hello first, so its
                // data may come before (or instead of a lost) bare SYN-ACK.
                if (!initiator || ack != synSeq || type == UtpEndpoint.ST_RESET) return
                // SYN acknowledged: their next packet is seq, the last "received" seq - 1
                connected = true
                ackNr = (seq - 1) and 0xFFFF
                justConnected = true
            }
            onAck(ack, sack)
            when (type) {
                UtpEndpoint.ST_DATA, UtpEndpoint.ST_FIN -> {
                    val d = UtpEndpoint.seqDiff(seq, (ackNr + 1) and 0xFFFF)
                    val size = off + len - at
                    // A peer that ignores our window cannot make us buffer more than the window
                    // (dropped, not acknowledged: it sends again); nor send oversized packets.
                    val fits = type == UtpEndpoint.ST_FIN ||
                        (size <= MAX_PAYLOAD && (outOfOrder.containsKey(seq) || rxBytes + oooBytes + size <= RX_LIMIT))
                    if (d in 0 until RX_PACKETS && fits) {
                        if (type == UtpEndpoint.ST_FIN) peerFin = seq
                        else if (!outOfOrder.containsKey(seq)) { outOfOrder[seq] = p.copyOfRange(at, off + len); oooBytes += size }
                        var delivered = false
                        while (true) {
                            val nextSeq = (ackNr + 1) and 0xFFFF
                            if (nextSeq == peerFin) { ackNr = nextSeq; eof = true; break }
                            val data = outOfOrder.remove(nextSeq) ?: break
                            oooBytes -= data.size
                            ackNr = nextSeq
                            if (data.isNotEmpty()) { rx.addLast(data); rxBytes += data.size; delivered = true; gotData = true }
                        }
                        if (delivered || eof) readable.signalAll()
                    }
                    sendState()
                }
                else -> Unit
            }
        }
        if (justConnected) finishConnect(this)
        pump()
    }

    private fun finishConnect(c: UtpConnection?) {
        val cb = lock.withLock { onConnect.also { onConnect = null } } ?: return
        runCatching { cb(c) }
    }

    private fun onAck(ack: Int, sack: ByteArray?) {
        val t = owner.now()
        var acked = 0
        // cumulative
        while (inflight.isNotEmpty()) {
            val first = inflight.firstKey()
            if (UtpEndpoint.seqDiff(ack, first) < 0) break
            val s = inflight.remove(first)!!
            ackedSeg(s, t)
            acked++
        }
        if (inflight.isEmpty()) base = seqNr else base = inflight.firstKey()
        // selective: bit i (LSB first) of byte j = ack + 2 + 8j + i
        var highest = -1
        if (sack != null) {
            for (j in sack.indices) for (i in 0 until 8) {
                if ((sack[j].toInt() ushr i) and 1 == 0) continue
                val seq = (ack + 2 + j * 8 + i) and 0xFFFF
                inflight.remove(seq)?.let { ackedSeg(it, t); acked++ }
                highest = seq
            }
        }
        if (finSeq >= 0 && UtpEndpoint.seqDiff(ack, finSeq) >= 0) finAcked = true
        if (acked > 0) {
            dupAcks = 0
            if (cwnd < ssthresh) cwnd += acked else cwnd += acked / cwnd
            cwnd = cwnd.coerceAtMost(MAX_CWND)
            writable.signalAll()
        } else if (ack == lastAckNr && inflight.isNotEmpty()) {
            dupAcks++
        }
        lastAckNr = ack
        // Holes below the highest selectively acknowledged packet, or three duplicate acks: lost.
        val holeAge = (if (srtt > 0) srtt.toLong() else rto / 2).coerceAtLeast(20)
        var lost = false
        for (s in inflight.values.toList()) {
            val below = highest >= 0 && UtpEndpoint.seqDiff(s.seq, highest) < 0
            val dup = dupAcks >= 3 && s === inflight.firstEntry()?.value
            if (!(below || dup)) break
            if (t - s.sentAt >= holeAge) { resend(s, t); lost = true }
        }
        if (lost && UtpEndpoint.seqDiff(ack, recoverUntil) >= 0) {
            ssthresh = (cwnd / 2).coerceAtLeast(2.0)
            cwnd = ssthresh
            recoverUntil = seqNr
            dupAcks = 0
        }
    }

    private fun ackedSeg(s: Seg, t: Long) {
        if (s.retries == 0 && s.sentAt > 0) sample(t - s.sentAt)
        inflightBytes -= s.data.size
    }

    private fun sample(rtt: Long) {
        if (srtt == 0.0) { srtt = rtt.toDouble(); rttvar = rtt / 2.0 }
        else { rttvar = 0.75 * rttvar + 0.25 * kotlin.math.abs(srtt - rtt); srtt = 0.875 * srtt + 0.125 * rtt }
        rto = (srtt + 4 * rttvar).toLong().coerceIn(MIN_RTO, MAX_RTO)
    }

    // ---- sending ----

    private fun header(type: Int, connId: Int, seq: Int, ack: Int, ext: Int = 0, extra: Int = 0): ByteArray {
        val b = ByteBuffer.allocate(UtpEndpoint.HEADER + extra)
        b.put(((type shl 4) or UtpEndpoint.VERSION).toByte())
        b.put(ext.toByte())
        b.putShort(connId.toShort())
        b.putInt(owner.micros())
        b.putInt(replyMicro)
        val w = window()
        advertised = w
        b.putInt(w)
        b.putShort(seq.toShort())
        b.putShort(ack.toShort())
        return b.array()
    }

    private fun window(): Int = (RX_LIMIT - rxBytes - oooBytes).coerceAtLeast(0)

    /** ST_STATE, with a selective acknowledgement when packets wait behind a hole. */
    private fun sendState() {
        val p = if (outOfOrder.isEmpty()) {
            header(UtpEndpoint.ST_STATE, sendId, seqNr, ackNr)
        } else {
            val mask = ByteArray(4)
            for (k in outOfOrder.keys) {
                val d = UtpEndpoint.seqDiff(k, (ackNr + 2) and 0xFFFF)
                if (d in 0 until 32) mask[d / 8] = (mask[d / 8].toInt() or (1 shl (d % 8))).toByte()
            }
            val h = header(UtpEndpoint.ST_STATE, sendId, seqNr, ackNr, ext = 1, extra = 6)
            h[UtpEndpoint.HEADER] = 0 // no further extension
            h[UtpEndpoint.HEADER + 1] = 4
            System.arraycopy(mask, 0, h, UtpEndpoint.HEADER + 2, 4)
            h
        }
        owner.sendPacket(peer, p)
        lastSent = owner.now()
    }

    private fun transmit(s: Seg, t: Long) {
        val h = header(s.type, sendId, s.seq, ackNr, extra = s.data.size)
        System.arraycopy(s.data, 0, h, UtpEndpoint.HEADER, s.data.size)
        s.sentAt = t
        owner.sendPacket(peer, h)
        lastSent = t
    }

    private fun resend(s: Seg, t: Long) {
        s.retries++
        transmit(s, t)
    }

    /** Sends what the windows allow. */
    private fun pump() {
        lock.withLock {
            if (!connected || (closed && !finQueued)) return
            val t = owner.now()
            while (pending.isNotEmpty()) {
                val s = pending.first()
                if (inflight.size >= cwnd.toInt().coerceAtLeast(1)) break
                if (inflight.isNotEmpty() && inflightBytes + s.data.size > peerWindow) break
                pending.removeFirst()
                pendingBytes -= s.data.size
                if (inflight.isEmpty()) base = s.seq
                inflight[s.seq] = s
                inflightBytes += s.data.size
                transmit(s, t)
            }
            writable.signalAll()
        }
    }

    internal fun tick(t: Long) {
        var timedOut = false
        lock.withLock {
            if (closed && (!finQueued || finAcked || inflight.isEmpty() && pending.isEmpty())) {
                if (finQueued) owner.forget(this)
                return
            }
            if (!connected) {
                if (initiator && t > connectUntil) { fail(Texts.get("ed2k.utp.reponse")); timedOut = true }
                else if (initiator && t - lastSyn >= synEvery) sendSyn()
                return@withLock
            }
            val first = inflight.firstEntry()?.value
            if (first != null && t - first.sentAt > rto) {
                if (first.retries >= MAX_RETRIES) { fail(Texts.get("ed2k.natTraversal.plusReponse")); return }
                ssthresh = (cwnd / 2).coerceAtLeast(2.0)
                cwnd = 2.0
                rto = (rto * 2).coerceAtMost(MAX_RTO)
                recoverUntil = seqNr
                resend(first, t)
            }
            // A zero window that reopened silently: probe with the oldest pending packet.
            if (inflight.isEmpty() && pending.isNotEmpty() && t - lastSent > rto) {
                peerWindow = maxOf(peerWindow, owner.segment)
            }
            if (t - lastSent > KEEPALIVE) {
                // libutp's keep-alive: an ST_STATE acknowledging one less (harmless duplicate)
                owner.sendPacket(peer, header(UtpEndpoint.ST_STATE, sendId, seqNr, (ackNr - 1) and 0xFFFF))
                lastSent = t
            }
            if (t - lastHeard > SILENCE) { fail("silence"); return }
        }
        if (timedOut) finishConnect(null) else pump()
    }

    private fun fail(why: String) {
        if (!closed) Journal.d("eMule client", "uTP : fin avec ${peer.address.hostAddress}:${peer.port} ($why)")
        closed = true
        finQueued = false
        eof = true
        readable.signalAll()
        writable.signalAll()
        owner.forget(this)
    }

    override fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            if (connected) {
                finQueued = true
                finSeq = seqNr
                pending.addLast(Seg(seqNr, UtpEndpoint.ST_FIN, ByteArray(0)))
                seqNr = (seqNr + 1) and 0xFFFF
            } else {
                owner.forget(this)
            }
            eof = true
            readable.signalAll()
            writable.signalAll()
        }
        finishConnect(null)
        pump()
    }

    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            var reopen = false
            val n = lock.withLock {
                while (rx.isEmpty() && !eof) readable.await(1, TimeUnit.SECONDS)
                if (rx.isEmpty()) return@withLock -1
                var copied = 0
                while (copied < len && rx.isNotEmpty()) {
                    val head = rx.first()
                    val k = minOf(len - copied, head.size - rxHead)
                    System.arraycopy(head, rxHead, b, off + copied, k)
                    copied += k; rxHead += k
                    if (rxHead == head.size) { rx.removeFirst(); rxHead = 0 }
                }
                rxBytes -= copied
                // The window reopens: tell the sender, which may have stopped on a small window
                // (libutp then waits for our next packet or its zero-window probe, ~15 s).
                val w = window()
                reopen = (advertised < 4 * owner.segment && w >= 4 * owner.segment) || w - advertised >= RX_LIMIT / 4
                copied
            }
            if (reopen) lock.withLock { if (connected && !closed) sendState() }
            return n
        }
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                lock.withLock {
                    while (pendingBytes >= TX_LIMIT && !closed) writable.await(1, TimeUnit.SECONDS)
                    if (closed) throw IOException(Texts.get("ed2k.utp.fluxUtpFerme"))
                    val k = minOf(left, owner.segment)
                    pending.addLast(Seg(seqNr, UtpEndpoint.ST_DATA, b.copyOfRange(o, o + k)))
                    seqNr = (seqNr + 1) and 0xFFFF
                    pendingBytes += k
                    o += k; left -= k
                }
                this@UtpConnection.pump()
            }
        }
    }

    private companion object {
        const val RX_PACKETS = 1_000
        const val RX_LIMIT = 1024 * 1024
        /** libutp sends at most one UDP datagram of payload (about 1.4 KB). */
        const val MAX_PAYLOAD = 4096
        const val TX_LIMIT = 512 * 1024
        const val MAX_CWND = 600.0
        const val MIN_RTO = 300L
        const val MAX_RTO = 10_000L
        const val MAX_RETRIES = 10
        const val KEEPALIVE = 20_000L
        const val SILENCE = 90_000L
    }
}
