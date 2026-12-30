package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.net.WhileOpen
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** STUN (RFC 5389) binding request: our public address as a server sees it. */
object Stun {
    private const val MAGIC = 0x2112A442

    fun request(txId: ByteArray): ByteArray =
        ByteBuffer.allocate(20).putShort(0x0001).putShort(0).putInt(MAGIC).put(txId).array()

    fun isStun(p: ByteArray, len: Int): Boolean =
        len >= 20 && (p[0].toInt() and 0xC0) == 0 && ByteBuffer.wrap(p, 4, 4).int == MAGIC

    /** XOR-MAPPED-ADDRESS (or MAPPED-ADDRESS) of a binding success for [txId]; null otherwise. */
    fun parse(p: ByteArray, len: Int, txId: ByteArray): InetSocketAddress? {
        if (!isStun(p, len)) return null
        val b = ByteBuffer.wrap(p, 0, len)
        if (b.getShort(0).toInt() and 0xFFFF != 0x0101) return null
        if (!p.copyOfRange(8, 20).contentEquals(txId)) return null
        var pos = 20
        var plain: InetSocketAddress? = null
        while (pos + 4 <= len) {
            val type = b.getShort(pos).toInt() and 0xFFFF
            val l = b.getShort(pos + 2).toInt() and 0xFFFF
            val v = pos + 4
            if (v + l > len) break
            if ((type == 0x0020 || type == 0x0001) && l >= 8 && p[v + 1].toInt() == 1) {
                var port = b.getShort(v + 2).toInt() and 0xFFFF
                val ip = p.copyOfRange(v + 4, v + 8)
                if (type == 0x0020) {
                    port = port xor (MAGIC ushr 16)
                    val m = ByteBuffer.allocate(4).putInt(MAGIC).array()
                    for (i in 0..3) ip[i] = (ip[i].toInt() xor m[i].toInt()).toByte()
                    return InetSocketAddress(InetAddress.getByAddress(ip), port)
                }
                plain = InetSocketAddress(InetAddress.getByAddress(ip), port)
            }
            pos = v + ((l + 3) and 3.inv())
        }
        return plain
    }
}

/**
 * UDP NAT traversal between Partage P2P clients (step 9), in the spirit of NeoMule's NAT-T:
 * two clients behind NATs (low ID, CGNAT) exchange UDP packets until both NATs let them
 * through ("hole punching"), then carry an ordinary eD2k TCP stream over a small reliable
 * transport (sequence numbers, acknowledgements, retransmission, congestion window).
 * Our public UDP address comes from STUN; the other side learns it through its Kad buddy
 * (OP_CALLBACK) and from our Kad sources and Hello.
 */
class NatTraversal(
    private val bind: InetAddress?,
    private val port: Int,
    private val myHash: ByteArray,
    private val stunServers: () -> List<String>,
    /** A client punched through to us: hand its stream to jed2k. */
    private val onIncoming: (UdpStream) -> Unit,
    /** Largest UDP payload we send (Réglages › eMule › Avancé; 1300 stays under every usual MTU). */
    packetSize: Int = 1_300,
) {
    /** Data bytes per segment: the packet less our 10-byte header. */
    internal val segment: Int = packetSize.coerceIn(576, 1_472) - 10
    private val random = SecureRandom()
    private var socket: DatagramSocket? = null
    private val conns = ConcurrentHashMap<String, UdpStream>()
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "nat-t").apply { isDaemon = true } }
    @Volatile private var stunTx: ByteArray? = null
    @Volatile private var stunAnswer: InetSocketAddress? = null
    @Volatile var external: InetSocketAddress? = null
        private set
    @Volatile var punched = 0
        private set
    @Volatile var failed = 0
        private set
    val localPort: Int get() = socket?.localPort ?: 0

    /** "ip:port" for our Hello and Kad sources, null until STUN answered. */
    fun advertised(): String? = external?.let { "${it.address.hostAddress}:${it.port}" }

    fun start() {
        if (socket != null) return
        val at = InetSocketAddress(bind ?: InetAddress.getByName("0.0.0.0"), port)
        val s = DatagramSocket(null).apply {
            reuseAddress = true
            runCatching { receiveBufferSize = 1 shl 20; sendBufferSize = 1 shl 20 }
            bind(at)
        }
        socket = s
        Thread({ receiveLoop(s) }, "nat-t-réception").apply { isDaemon = true; start() }
        timer.scheduleWithFixedDelay({ runCatching { tick() } }, 20, 20, TimeUnit.MILLISECONDS)
        // STUN at once, then every 4 minutes: it also keeps the NAT mapping alive.
        timer.scheduleWithFixedDelay({ runCatching { refreshExternal() } }, 0, 240, TimeUnit.SECONDS)
    }

    fun close() {
        conns.values.forEach { it.close() }
        conns.clear()
        timer.shutdownNow()
        socket?.close()
        socket = null
    }

    /** Asks the STUN servers in turn; blocking, a few seconds at most. */
    fun refreshExternal(): InetSocketAddress? {
        val s = socket ?: return null
        for (server in stunServers()) {
            val host = server.substringBeforeLast(':')
            val p = server.substringAfterLast(':').toIntOrNull() ?: 3478
            val to = runCatching { InetSocketAddress(InetAddress.getByName(host), p) }.getOrNull() ?: continue
            val tx = ByteArray(12).also(random::nextBytes)
            stunTx = tx; stunAnswer = null
            repeat(3) {
                runCatching { s.send(DatagramPacket(Stun.request(tx), 20, to)) }
                val until = System.currentTimeMillis() + 700
                while (stunAnswer == null && System.currentTimeMillis() < until) Thread.sleep(20)
                stunAnswer?.let { a ->
                    if (a != external) Journal.i(TAG, "NAT-T : adresse publique ${a.address.hostAddress}:${a.port} (STUN $host)")
                    external = a
                    return a
                }
            }
        }
        return external
    }

    /** Test hook: our address when there is no STUN server (a LAN). */
    fun setExternal(a: InetSocketAddress) { external = a }

    /**
     * Punches through to [remote] and opens a stream; null after [timeoutMs] without answer.
     * Blocking: call it off the session thread.
     */
    fun connect(remote: InetSocketAddress, timeoutMs: Long = 15_000): UdpStream? {
        val id = random.nextInt()
        val c = UdpStream(this, remote, id, initiator = true)
        conns[key(remote, id)] = c
        val until = System.currentTimeMillis() + timeoutMs
        while (!c.established && !c.closed && System.currentTimeMillis() < until) {
            sendRaw(remote, packet(PUNCH, id) { put(myHash).put(ROLE_INIT) })
            Thread.sleep(200)
        }
        if (!c.established) {
            failed++
            conns.remove(key(remote, id))
            c.close()
            Journal.d(TAG, "NAT-T : pas de réponse de ${remote.address.hostAddress}:${remote.port}")
            return null
        }
        punched++
        Journal.i(TAG, "NAT-T : passage ouvert vers ${remote.address.hostAddress}:${remote.port}")
        return c
    }

    /** Opens our NAT towards [remote] (it will punch to us): a few probes over 10 s. */
    fun probe(remote: InetSocketAddress) {
        // closed meanwhile (network change): there is no way to open any more
        runCatching {
            for (i in 0 until 20) {
                timer.schedule({ sendRaw(remote, packet(PUNCH, 0) { put(myHash).put(ROLE_PROBE) }) }, i * 500L, TimeUnit.MILLISECONDS)
            }
        }
    }

    val connections: Int get() = conns.size

    // ---- wire ----

    /** Share of packets dropped on purpose (tests of the retransmissions). */
    @Volatile internal var lossForTests = 0.0

    internal fun sendRaw(to: InetSocketAddress, data: ByteArray) {
        if (lossForTests > 0 && random.nextDouble() < lossForTests) return
        runCatching { socket?.send(DatagramPacket(data, data.size, to)) }
    }

    internal fun packet(type: Byte, id: Int, body: ByteBuffer.() -> Unit = {}): ByteArray {
        val b = ByteBuffer.allocate(segment + 32).put(MAGIC).put(type).putInt(id)
        b.body()
        return b.array().copyOf(b.position())
    }

    private fun key(a: InetSocketAddress, id: Int) = "${a.address.hostAddress}:${a.port}/$id"

    internal fun forget(c: UdpStream) { conns.remove(key(c.peer, c.id)) }

    private fun receiveLoop(s: DatagramSocket) {
        val buf = ByteArray(2048)
        while (!s.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            WhileOpen.next("Traversée de NAT eMule", s::isClosed) { s.receive(p) } ?: return
            val from = p.socketAddress as InetSocketAddress
            val len = p.length
            if (Stun.isStun(buf, len)) {
                stunTx?.let { tx -> Stun.parse(buf, len, tx)?.let { stunAnswer = it } }
                continue
            }
            if (len < 6 || buf[0] != MAGIC) continue
            runCatching { onPacket(from, buf[1], ByteBuffer.wrap(buf, 2, 4).int, buf.copyOfRange(6, len)) }
        }
    }

    private fun onPacket(from: InetSocketAddress, type: Byte, id: Int, body: ByteArray) {
        when (type) {
            PUNCH -> {
                if (body.size < 17 || body[16] != ROLE_INIT) return // a probe only opens the NAT
                val k = key(from, id)
                if (!conns.containsKey(k)) {
                    if (conns.size >= MAX_CONNS) return
                    val c = UdpStream(this, from, id, initiator = false)
                    c.established = true
                    conns[k] = c
                    punched++
                    Journal.i(TAG, "NAT-T : un client passe par ${from.address.hostAddress}:${from.port}")
                    Thread({ onIncoming(c) }, "nat-t-entrant").apply { isDaemon = true; start() }
                }
                sendRaw(from, packet(PUNCH_ACK, id) { put(myHash) })
            }
            else -> conns[key(from, id)]?.onPacket(type, body)
        }
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        for (c in conns.values) c.tick(now)
    }

    companion object {
        private const val TAG = "eMule client"
        const val KIND = "NAT-T"
        const val MAGIC: Byte = 0xA9.toByte()
        const val PUNCH: Byte = 1
        const val PUNCH_ACK: Byte = 2
        const val DATA: Byte = 3
        const val ACK: Byte = 4
        const val FIN: Byte = 5
        const val KEEP: Byte = 6
        const val ROLE_INIT: Byte = 0
        const val ROLE_PROBE: Byte = 1
        const val SEGMENT = 1200
        const val MAX_PACKET = SEGMENT + 16
        const val MAX_CONNS = 32
        val DEFAULT_STUN = listOf("stun.l.google.com:19302", "stun.cloudflare.com:3478", "stun.nextcloud.com:443")
    }
}

/**
 * One reliable byte stream over UDP: segments numbered from 0, cumulative acknowledgements
 * with the receive window, retransmission after RTO (Karn's rule for RTT samples) or three
 * duplicate acks, and a TCP-like congestion window (slow start, then +1 per window, halved
 * on loss). Keep-alives every 15 s keep the NAT mappings; 60 s of silence ends the stream.
 */
class UdpStream internal constructor(
    private val owner: NatTraversal,
    val peer: InetSocketAddress,
    val id: Int,
    val initiator: Boolean,
) : PeerStream {
    override val kind: String get() = NatTraversal.KIND
    override val remote: String get() = "${peer.address.hostAddress}:${peer.port}"
    @Volatile var established = false
    @Volatile var closed = false
        private set

    private val lock = ReentrantLock()
    private val readable = lock.newCondition()
    private val writable = lock.newCondition()

    // send side
    private class Seg(val seq: Int, val data: ByteArray, var sentAt: Long = 0, var retries: Int = 0)
    private val pending = ArrayDeque<Seg>()
    private val inflight = TreeMap<Int, Seg>()
    private var nextSeq = 0
    private var pendingBytes = 0
    private var cwnd = 4.0
    private var ssthresh = 64.0
    private var peerWindow = 64
    private var srtt = 0.0
    private var rttvar = 0.0
    private var rto = 1_000L
    private var lastAck = 0
    private var dupAcks = 0
    private var recoverUntil = 0
    private var finQueued = false
    private var finSeq = -1

    // receive side
    private var expected = 0
    private val outOfOrder = TreeMap<Int, ByteArray>()
    private val rx = ArrayDeque<ByteArray>()
    private var outOfOrderBytes = 0
    private var rxHead = 0
    private var rxBytes = 0
    private var eof = false

    /** The peer was told of a full window, and not yet that it opened again. */
    private var shut = false
    private var lastHeard = System.currentTimeMillis()
    private var lastSent = 0L

    internal fun onPacket(type: Byte, body: ByteArray) {
        lock.withLock {
            lastHeard = System.currentTimeMillis()
            when (type) {
                NatTraversal.PUNCH_ACK -> { established = true }
                NatTraversal.DATA, NatTraversal.FIN -> if (body.size >= 4) {
                    established = true
                    val seq = ByteBuffer.wrap(body, 0, 4).int
                    val payload = body.copyOfRange(4, body.size)
                    if (seq - expected in 0 until RX_SEGMENTS && seq !in outOfOrder && room(seq, payload.size)) {
                        outOfOrder[seq] = if (type == NatTraversal.FIN) FIN_MARK else payload.also { outOfOrderBytes += it.size }
                        while (true) {
                            val d = outOfOrder.remove(expected) ?: break
                            expected++
                            outOfOrderBytes -= d.size
                            if (d === FIN_MARK) { eof = true; break }
                            if (d.isNotEmpty()) { rx.addLast(d); rxBytes += d.size }
                        }
                        readable.signalAll()
                    }
                    sendAck()
                }
                NatTraversal.ACK -> if (body.size >= 6) {
                    val b = ByteBuffer.wrap(body)
                    onAck(b.getInt(0), b.getShort(4).toInt() and 0xFFFF, if (body.size >= 14) b.getLong(6) else 0L)
                }
                NatTraversal.KEEP -> Unit
                else -> Unit
            }
        }
        flush()
    }

    /**
     * Beyond [RX_LIMIT] a segment is dropped, not acknowledged: a peer that ignores our window cannot
     * fill the memory, an honest one sends it again. The next one expected frees the ones after it, and
     * an older version always keeps one under way even when told of a full window: it has some room more.
     */
    private fun room(seq: Int, size: Int): Boolean =
        size == 0 || if (seq == expected) rxBytes + size <= RX_LIMIT / 2 * 3 else rxBytes + outOfOrderBytes + size <= RX_LIMIT

    private fun sendAck() {
        val window = ((RX_LIMIT - rxBytes - outOfOrderBytes).coerceAtLeast(0) / LARGEST_SEGMENT).coerceAtMost(0xFFFF)
        // Selective acknowledgement: bit i = segment expected + 1 + i already here.
        if (window < SHUT_WINDOW) shut = true
        var sack = 0L
        for (k in outOfOrder.keys) {
            val d = k - expected - 1
            if (d in 0..63) sack = sack or (1L shl d)
        }
        owner.sendRaw(peer, owner.packet(NatTraversal.ACK, id) { putInt(expected).putShort(window.toShort()); if (sack != 0L) putLong(sack) })
        lastSent = System.currentTimeMillis()
    }

    private fun onAck(cum: Int, window: Int, sack: Long) {
        peerWindow = window
        val now = System.currentTimeMillis()
        var acked = 0
        while (inflight.isNotEmpty() && inflight.firstKey() - cum < 0) {
            val s = inflight.pollFirstEntry()!!.value
            if (s.retries == 0 && s.sentAt > 0) sample(now - s.sentAt)
            acked++
        }
        var highest = -1
        if (sack != 0L) {
            for (i in 0..63) if ((sack ushr i) and 1L != 0L) {
                val seq = cum + 1 + i
                inflight.remove(seq)?.let { s -> acked++; if (s.retries == 0 && s.sentAt > 0) sample(now - s.sentAt) }
                highest = seq
            }
        }
        if (acked > 0) {
            if (inflight.isEmpty() || cum != lastAck) dupAcks = 0
            lastAck = cum
            if (cwnd < ssthresh) cwnd += acked else cwnd += acked / cwnd
            cwnd = cwnd.coerceAtMost(MAX_CWND)
            writable.signalAll()
        }
        if (cum == lastAck && inflight.isNotEmpty() && highest < 0) dupAcks++
        // Holes below the highest selectively acknowledged segment are lost: resend them, once per RTT.
        val holeAge = (if (srtt > 0) srtt.toLong() else rto / 2).coerceAtLeast(20)
        var lost = false
        for (s in inflight.values) {
            val below = highest >= 0 && s.seq - highest < 0
            val dup = dupAcks >= 3 && s.seq == inflight.firstKey()
            if (!(below || dup)) break
            if (now - s.sentAt >= holeAge) { resend(s, now); lost = true }
        }
        if (lost && lastAck - recoverUntil >= 0) {
            // one window reduction per loss episode
            ssthresh = (cwnd / 2).coerceAtLeast(2.0)
            cwnd = ssthresh
            recoverUntil = nextSeq
            dupAcks = 0
        }
        if (finQueued && finSeq >= 0 && cum - finSeq > 0) { closed = true; readable.signalAll(); writable.signalAll() }
    }

    private fun sample(rtt: Long) {
        if (srtt == 0.0) { srtt = rtt.toDouble(); rttvar = rtt / 2.0 }
        else { rttvar = 0.75 * rttvar + 0.25 * kotlin.math.abs(srtt - rtt); srtt = 0.875 * srtt + 0.125 * rtt }
        rto = (srtt + 4 * rttvar).toLong().coerceIn(MIN_RTO, MAX_RTO)
    }

    private fun resend(s: Seg, now: Long) {
        s.retries++
        s.sentAt = now
        owner.sendRaw(peer, owner.packet(if (s.data === FIN_MARK) NatTraversal.FIN else NatTraversal.DATA, id) { putInt(s.seq); if (s.data !== FIN_MARK) put(s.data) })
        lastSent = now
    }

    /** Sends what the window allows. */
    private fun flush() {
        lock.withLock {
            if (!established || closed) return
            val now = System.currentTimeMillis()
            while (pending.isNotEmpty() && inflight.size < minOf(cwnd.toInt().coerceAtLeast(1), peerWindow.coerceAtLeast(1))) {
                val s = pending.removeFirst()
                if (s.data !== FIN_MARK) pendingBytes -= s.data.size
                inflight[s.seq] = s
                s.sentAt = now
                owner.sendRaw(peer, owner.packet(if (s.data === FIN_MARK) NatTraversal.FIN else NatTraversal.DATA, id) { putInt(s.seq); if (s.data !== FIN_MARK) put(s.data) })
                lastSent = now
            }
            writable.signalAll()
        }
    }

    internal fun tick(now: Long) {
        lock.withLock {
            if (closed) return
            val first = inflight.firstEntry()?.value
            if (first != null && now - first.sentAt > rto) {
                // a peer whose window is full is alive, only slow to read: its silence, not our retries, ends the stream
                if (first.retries >= MAX_RETRIES && peerWindow > 0) { fail(Texts.get("ed2k.natTraversal.plusReponse")); return }
                // Timeout: the window collapses, every segment sent before is resent.
                ssthresh = (cwnd / 2).coerceAtLeast(2.0)
                cwnd = 2.0
                rto = (rto * 2).coerceAtMost(MAX_RTO)
                recoverUntil = nextSeq
                var n = 0
                for (s in inflight.values) { if (now - s.sentAt > rto / 2 && n++ < 2) resend(s, now) }
            }
            if (established && now - lastSent > KEEPALIVE) { owner.sendRaw(peer, owner.packet(NatTraversal.KEEP, id)); lastSent = now }
            if (established && now - lastHeard > SILENCE) { fail("silence"); return }
        }
        flush()
    }

    private fun fail(why: String) {
        Journal.d("eMule client", "NAT-T : fin avec ${peer.address.hostAddress}:${peer.port} ($why)")
        closed = true
        eof = true
        readable.signalAll()
        writable.signalAll()
        owner.forget(this)
    }

    override fun close() {
        lock.withLock {
            if (closed) return
            if (established && !finQueued) {
                finQueued = true
                finSeq = nextSeq
                pending.addLast(Seg(nextSeq++, FIN_MARK))
            } else {
                closed = true
            }
            readable.signalAll()
            writable.signalAll()
        }
        flush()
        // Let the FIN go; the stream is forgotten when acknowledged or after a few seconds.
        Thread {
            Thread.sleep(5_000)
            lock.withLock { closed = true; eof = true; readable.signalAll() }
            owner.forget(this)
        }.apply { isDaemon = true; start() }
    }

    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            var ackNeeded = false
            val n = lock.withLock {
                while (rx.isEmpty() && !eof && !closed) readable.await(1, TimeUnit.SECONDS)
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
                // The window reopens: tell the sender (it may have stopped on a full window).
                ackNeeded = shut && rxBytes < RX_LIMIT / 2
                if (ackNeeded) shut = false
                copied
            }
            if (ackNeeded) lock.withLock { sendAck() }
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
                    if (closed || finQueued) throw IOException(Texts.get("ed2k.natTraversal.fluxNatFerme"))
                    val k = minOf(left, owner.segment)
                    pending.addLast(Seg(nextSeq++, b.copyOfRange(o, o + k)))
                    pendingBytes += k
                    o += k; left -= k
                }
                // the stream's flush, not OutputStream.flush() (a no-op that left data for the next tick)
                this@UdpStream.flush()
            }
        }
    }

    private companion object {
        val FIN_MARK = ByteArray(0)
        const val RX_SEGMENTS = 2048
        const val RX_LIMIT = 2 * 1024 * 1024
        const val SHUT_WINDOW = 4

        /** The window is counted in segments: of the largest size a peer may use, so that what is announced always fits. */
        const val LARGEST_SEGMENT = 1_472
        const val TX_LIMIT = 512 * 1024
        const val MAX_CWND = 512.0
        const val MIN_RTO = 200L
        const val MAX_RTO = 10_000L
        const val MAX_RETRIES = 12
        const val KEEPALIVE = 15_000L
        const val SILENCE = 60_000L
    }
}
