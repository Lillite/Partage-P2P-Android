package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What the eMuleAI NAT traversal did, for the screens and the tests. */
data class EmuleAiNatTState(
    val enabled: Boolean,
    /** Rendezvous we asked for (we download from a low ID eMuleAI). */
    val requested: Int,
    /** Rendezvous relayed to us by our buddy (an eMuleAI downloads from us). */
    val received: Int,
    /** uTP streams opened, both ways. */
    val opened: Int,
    val active: Int,
)

/**
 * eMuleAI's NAT traversal between two low IDs (P-7), on our client UDP port (the Kad socket),
 * exactly as eMuleAI 1.6 writes it (ClientUDPSocket.cpp, BaseClient.cpp):
 *
 * - we download from a low ID eMuleAI: OP_REASKCALLBACKUDP to its Kad buddy with eMuleAI's
 *   rendezvous payload (null hash marker, OP_RENDEZVOUS, our hash, options, file, our address,
 *   transport hint uTP), OP_HOLEPUNCH towards it, then a uTP connection to its Kad port; the
 *   buddy's OP_NATT_ENDPOINT_HINT and the source's own hole punches correct the port;
 * - an eMuleAI downloads from us: our buddy relays its rendezvous in OP_REASKCALLBACKTCP
 *   ([Ed2kBuddy]); we punch towards the address the buddy saw, announce our capabilities
 *   (uTP only: eMuleAI falls back to uTP when we do not answer QUIC) and accept its uTP SYN;
 * - the stream carries ordinary eD2k (not obfuscated, as eMuleAI does over uTP), bridged to
 *   jed2k through [PeerBridge] like our own NAT traversal.
 *
 * eMuleAI's QUIC transport is not offered: it needs ngtcp2 and TLS for no gain once uTP works.
 */
class EmuleAiNatT(
    /** Sends eMule client UDP (0xC5) from our client UDP (Kad) socket at once; false when Kad is off. */
    private val sendClientUdp: (opcode: Byte, payload: ByteArray, to: InetSocketAddress) -> Boolean,
    /** Sends an eMuleAI frame (0xB2) from the same socket. */
    private val sendFrame: (type: Byte, payload: ByteArray, to: InetSocketAddress) -> Boolean,
    private val userHash: () -> ByteArray,
    /** Our connect options without the NAT-T bits (crypt support / request / require). */
    private val cryptOptions: () -> Int,
    /** Our public IPv4 as Kad sees it, null while unknown. */
    private val publicIp: () -> InetAddress?,
    private val kadPort: () -> Int,
    /** True when other clients cannot connect to us over TCP (low ID). */
    private val firewalled: () -> Boolean,
    private val blocked: (InetAddress) -> Boolean,
    /** A uTP stream to a source of [file] (we asked): hand it to jed2k. */
    private val onOutgoing: (UtpConnection, userHash: Hash, file: Hash) -> Unit,
    /** A uTP stream from a client that asked through our buddy: hand it to jed2k. */
    private val onIncoming: (UtpConnection, userHash: Hash) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : ClientExtension {

    @Volatile var enabled = true

    /** Requester side: one rendezvous per source (user hash, hex). */
    private class Attempt(
        val user: Hash,
        val file: Hash,
        val ip: InetAddress,
        val until: Long,
        /** Ports tried on [ip]; a new one (hole punch, hint) gets its own uTP SYN. */
        val ports: MutableSet<Int> = ConcurrentHashMap.newKeySet(),
        @Volatile var done: Boolean = false,
        /** New streams opened after the source reset one it had not taken yet. */
        @Volatile var resets: Int = 0,
    )

    /** Target side: a rendezvous relayed by our buddy, waiting for the requester's SYN. */
    private class Expect(val user: Hash, val ip: InetAddress, val port: Int, val hintIp: InetAddress?, val hintPort: Int, val until: Long)

    private val attempts = ConcurrentHashMap<String, Attempt>()
    private val expects = ConcurrentHashMap<String, Expect>()
    @Volatile private var requested = 0
    @Volatile private var received = 0
    @Volatile private var opened = 0

    private val utp = UtpEndpoint(
        send = { to, p -> sendFrame(FRAME_UTP, p, to) },
        accept = ::acceptSyn,
        clock = clock,
    )
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "natt-emuleai").apply { isDaemon = true } }

    init {
        timer.scheduleWithFixedDelay({ runCatching { sweep() } }, 1, 1, TimeUnit.SECONDS)
    }

    private val ticking = java.util.concurrent.atomic.AtomicBoolean(false)

    /** uTP's clock (retransmissions, keep-alives), every 20 ms only while a stream exists. */
    private fun ensureTicking() {
        if (utp.connections == 0 || !ticking.compareAndSet(false, true)) return
        runCatching { timer.schedule(::tick, TICK_MS, TimeUnit.MILLISECONDS) }.onFailure { ticking.set(false) }
    }

    private fun tick() {
        runCatching { utp.tick() }
        if (utp.connections > 0) {
            runCatching { timer.schedule(::tick, TICK_MS, TimeUnit.MILLISECONDS) }.onFailure { ticking.set(false) }
        } else {
            ticking.set(false)
            ensureTicking() // a stream opened meanwhile
        }
    }

    fun state() = EmuleAiNatTState(enabled, requested, received, opened, utp.connections)

    /** Our connect options with eMuleAI's uTP bit, for the Kad sources and callbacks we publish. */
    fun options(): Int = cryptOptions() or (if (enabled) CONNECT_OPT_NAT_TRAVERSAL_UTP else 0)

    /** eMule stops: every stream and pending rendezvous ends (the timer stays for the next start). */
    fun reset() {
        utp.close()
        attempts.clear()
        expects.clear()
    }

    fun close() {
        reset()
        timer.shutdownNow()
    }

    private fun sweep() {
        val t = clock()
        attempts.entries.removeIf { it.value.until < t }
        expects.entries.removeIf { it.value.until < t }
    }

    private fun hex(h: Hash) = h.toString().lowercase()

    // ---- requester: we download from a low ID eMuleAI ----

    override fun onFirewalledKadSource(
        t: Transfer, userHash: Hash, ip: Int, tcpPort: Int, udpPort: Int,
        buddy: Endpoint?, buddyId: KadId?, cryptOptions: Int,
    ): Boolean {
        // Only when both are low IDs and the source says it speaks uTP NAT traversal; otherwise
        // jed2k's usual Kad callback (the source connects to us) is the right way.
        if (!enabled || !firewalled() || cryptOptions < 0 || cryptOptions and CONNECT_OPT_NAT_TRAVERSAL_UTP == 0) return false
        if (buddy == null || buddyId == null || buddy.ip == 0 || ip == 0 || udpPort == 0) return false
        val target = runCatching { Endpoint(ip, udpPort).toInetSocketAddress() }.getOrNull() ?: return false
        val buddyAt = runCatching { buddy.toInetSocketAddress() }.getOrNull() ?: return false
        return rendezvous(userHash, t.hash, target, buddyAt, buddyId.getValue())
    }

    /**
     * Asks [buddyAt] to relay our rendezvous to the source [user] (Kad address [target]), then
     * punches and connects. True when started (or already running).
     */
    fun rendezvous(user: Hash, file: Hash, target: InetSocketAddress, buddyAt: InetSocketAddress, buddyId: ByteArray): Boolean {
        if (blocked(target.address) || blocked(buddyAt.address)) return false
        val key = hex(user)
        val now = clock()
        attempts[key]?.let { if (it.until > now) return true }
        val a = Attempt(user, file, target.address, now + ATTEMPT_MS)
        attempts[key] = a
        requested++
        val b = ByteBuffer.allocate(16 + 16 + 1 + 16 + 1 + 16 + 7).order(ByteOrder.LITTLE_ENDIAN)
        b.put(buddyId, 0, 16)
        b.put(ByteArray(16)) // null hash: eMuleAI's marker of a custom payload
        b.put(OP_RENDEZVOUS)
        b.put(userHash(), 0, 16)
        b.put((options() or CONNECT_OPT_NATT_ENDPOINT_HINT).toByte())
        b.put(file.getValue(), 0, 16)
        val me = publicIp() as? Inet4Address
        if (me != null) {
            b.put(me.address) // network order, as eMuleAI writes htonl(ip) little-endian
            b.putShort(kadPort().toShort())
            b.put(TRANSPORT_UTP)
        }
        val payload = b.array().copyOf(b.position())
        if (!sendClientUdp(OP_REASKCALLBACKUDP, payload, buddyAt)) { attempts.remove(key, a); return false }
        punch(target, 6)
        Journal.d(TAG, "NAT-T eMuleAI : rendez-vous demandé à ${target.address.hostAddress}:${target.port} par son buddy ${buddyAt.address.hostAddress}:${buddyAt.port}")
        // Let the rendezvous reach the source (it then expects us), then knock.
        timer.schedule({ tryPort(a, target.port) }, 400, TimeUnit.MILLISECONDS)
        return true
    }

    private fun punch(to: InetSocketAddress, n: Int) {
        repeat(n) { sendClientUdp(OP_HOLEPUNCH, ByteArray(0), to) }
    }

    /** A uTP connection to the source on [port] (once per port). */
    private fun tryPort(a: Attempt, port: Int) {
        if (a.done || port !in 1..65535 || a.until < clock()) return
        // a source (or someone spoofing it) punching from many ports gets a few attempts, no more
        if (a.ports.size >= MAX_PORTS || !a.ports.add(port)) return
        val to = InetSocketAddress(a.ip, port)
        sendCaps(to, a.user, a.file, ack = false)
        utp.connect(to, timeoutMs = (a.until - clock()).coerceAtLeast(5_000)) { c ->
            if (c == null) return@connect
            if (a.done) { c.close(); return@connect }
            a.done = true
            attempts.remove(hex(a.user), a)
            opened++
            c.whenReset = { retryAfterReset(a, port, c) }
            Journal.i(TAG, "NAT-T eMuleAI : connexion uTP ouverte vers ${to.address.hostAddress}:${to.port}")
            runCatching { onOutgoing(c, a.user, a.file) }.onFailure { c.close() }
        }
        ensureTicking()
    }

    /**
     * A SYN that reaches eMuleAI before the relayed rendezvous is acknowledged by libutp, then
     * closed by eMuleAI (no expected peer yet): the next packet gets a RESET. The source then
     * waits for us, so we open a new stream (new connection ID) on the same port.
     */
    private fun retryAfterReset(a: Attempt, port: Int, c: UtpConnection) {
        if (c.gotData || a.resets >= MAX_RESETS || a.until < clock()) return
        a.resets++
        a.done = false
        a.ports.remove(port)
        attempts.putIfAbsent(hex(a.user), a)
        Journal.d(TAG, "NAT-T eMuleAI : flux uTP refusé avant le rendez-vous, nouvel essai (${a.resets}/$MAX_RESETS)")
        timer.schedule({ tryPort(a, port) }, RESET_RETRY_MS, TimeUnit.MILLISECONDS)
    }

    private fun attemptAt(ip: InetAddress): Attempt? = attempts.values.firstOrNull { !it.done && it.ip == ip }

    // ---- target: our buddy relayed an eMuleAI's rendezvous ----

    /**
     * OP_REASKCALLBACKTCP from our buddy with eMuleAI's marker: [observed] is the requester's
     * UDP address as the buddy saw it, [body] what follows OP_RENDEZVOUS (its hash, options,
     * file, its own idea of its address, transport hint).
     */
    fun onRendezvous(observed: InetSocketAddress, body: ByteArray) {
        if (!enabled || body.size < 17) return
        if (blocked(observed.address)) return
        val b = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        val user = ByteArray(16).also { b.get(it) }
        b.get() // its connect options: it asked us, so it speaks NAT traversal
        val file = if (b.remaining() >= 16) ByteArray(16).also { b.get(it) } else ByteArray(16)
        var hintIp: InetAddress? = null
        var hintPort = 0
        if (b.remaining() >= 6) {
            val ip = ByteArray(4).also { b.get(it) }
            val port = b.short.toInt() and 0xFFFF
            if (ip.any { it != 0.toByte() } && port != 0) { hintIp = InetAddress.getByAddress(ip); hintPort = port }
        }
        if (hintIp != null && blocked(hintIp)) hintIp = null
        val userHash = Hash.fromBytes(user)
        received++
        expects[hex(userHash)] = Expect(userHash, observed.address, observed.port, hintIp, hintPort, clock() + EXPECT_MS)
        Journal.d(TAG, "NAT-T eMuleAI : un client demande un rendez-vous (${observed.address.hostAddress}:${observed.port})")
        val fileHash = Hash.fromBytes(file)
        sendCaps(observed, userHash, fileHash, ack = false)
        punch(observed, 12)
        sweepPorts(observed, SWEEP)
        if (hintIp != null && (hintIp != observed.address || hintPort != observed.port)) {
            val h = InetSocketAddress(hintIp, hintPort)
            sendCaps(h, userHash, fileHash, ack = false)
            punch(h, 12)
        }
    }

    /** eMuleAI's port sweep around a symmetric NAT's last mapping. */
    private fun sweepPorts(at: InetSocketAddress, span: Int) {
        for (off in 1..span) {
            if (at.port - off > 0) sendClientUdp(OP_HOLEPUNCH, ByteArray(0), InetSocketAddress(at.address, at.port - off))
            if (at.port + off <= 65535) sendClientUdp(OP_HOLEPUNCH, ByteArray(0), InetSocketAddress(at.address, at.port + off))
        }
    }

    /** An incoming uTP SYN: only from a client whose rendezvous we got (eMuleAI does the same). */
    private fun acceptSyn(from: InetSocketAddress): ((UtpConnection) -> Unit)? {
        if (!enabled || blocked(from.address)) return null
        val now = clock()
        val e = expects.values.firstOrNull { it.until > now && it.ip == from.address && kotlin.math.abs(it.port - from.port) <= PORT_WINDOW }
            ?: expects.values.firstOrNull { it.until > now && it.hintIp == from.address && kotlin.math.abs(it.hintPort - from.port) <= PORT_WINDOW }
            ?: return null
        expects.remove(hex(e.user), e)
        return { c ->
            opened++
            Journal.i(TAG, "NAT-T eMuleAI : connexion uTP reçue de ${from.address.hostAddress}:${from.port}")
            onIncoming(c, e.user)
        }
    }

    // ---- UDP ----

    /** An eMuleAI NAT-T frame (protocol 0xB2) on the Kad socket. */
    fun onNatFrame(type: Byte, payload: ByteArray, from: InetSocketAddress) {
        if (!enabled || blocked(from.address)) return
        when (type) {
            FRAME_UTP -> { utp.onPacket(from, payload); ensureTicking() }
            FRAME_CAPS, FRAME_CAPS_ACK -> onCaps(payload, from, ack = type == FRAME_CAPS_ACK)
            else -> Unit // KEY (their hash, to encrypt to them: we send in clear), QUIC (not offered)
        }
    }

    private fun onCaps(p: ByteArray, from: InetSocketAddress, ack: Boolean) {
        if (p.size < 4 + 2 + 48) return
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        if (b.int != CAPS_MAGIC || b.get().toInt() != 1) return
        b.get() // their options
        val sender = ByteArray(16).also { b.get(it) }
        val expected = ByteArray(16).also { b.get(it) }
        val file = ByteArray(16).also { b.get(it) }
        if (expected.any { it != 0.toByte() } && !expected.contentEquals(userHash())) return
        val senderHash = Hash.fromBytes(sender)
        val a = attempts[hex(senderHash)]?.takeIf { !it.done && it.ip == from.address } ?: attemptAt(from.address)
        val e = expects[hex(senderHash)] ?: expects.values.firstOrNull { it.ip == from.address }
        if (a == null && e == null) return
        if (!ack) sendCaps(from, senderHash, Hash.fromBytes(file), ack = true)
        // The source answers from its NAT's mapping towards us: knock there too.
        if (a != null && from.port != 0) tryPort(a, from.port)
    }

    private fun sendCaps(to: InetSocketAddress, peer: Hash, file: Hash, ack: Boolean) {
        val b = ByteBuffer.allocate(4 + 2 + 48).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(CAPS_MAGIC)
        b.put(1)
        b.put(options().toByte())
        b.put(userHash(), 0, 16)
        b.put(peer.getValue(), 0, 16)
        b.put(file.getValue(), 0, 16)
        sendFrame(if (ack) FRAME_CAPS_ACK else FRAME_CAPS, b.array(), to)
    }

    /** eMule client UDP (0xC5) that concerns us: hole punches and the buddy's endpoint hint. */
    fun onClientUdp(opcode: Byte, payload: ByteArray, from: InetSocketAddress): Boolean {
        if (!enabled) return false
        when (opcode) {
            OP_HOLEPUNCH -> {
                // Opens NATs; from a source we try to reach, its port is the one to knock on.
                attemptAt(from.address)?.let { tryPort(it, from.port) }
                return true
            }
            OP_NATT_ENDPOINT_HINT -> {
                if (payload.size != 1 + 48 + 7 || payload[0].toInt() != 1) return true
                val b = ByteBuffer.wrap(payload, 1, payload.size - 1).order(ByteOrder.LITTLE_ENDIAN)
                val target = ByteArray(16).also { b.get(it) }
                b.position(b.position() + 32) // buddy ID, file
                val ip = ByteArray(4).also { b.get(it) }
                val port = b.short.toInt() and 0xFFFF
                val a = attempts[hex(Hash.fromBytes(target))] ?: return true
                val at = InetAddress.getByAddress(ip)
                if (at != a.ip || blocked(at)) return true
                tryPort(a, port)
                return true
            }
        }
        return false
    }

    companion object {
        private const val TAG = "eMule client"
        const val OP_REASKCALLBACKUDP: Byte = 0x94.toByte()
        const val OP_REASKCALLBACKTCP: Byte = 0x9A.toByte()
        const val OP_RENDEZVOUS: Byte = 0xA0.toByte()
        const val OP_HOLEPUNCH: Byte = 0xA1.toByte()
        const val OP_NATT_ENDPOINT_HINT: Byte = 0xAA.toByte()
        const val FRAME_UTP: Byte = 0x00
        const val FRAME_QUIC: Byte = 0x01
        const val FRAME_CAPS: Byte = 0x02
        const val FRAME_CAPS_ACK: Byte = 0x03
        const val FRAME_KEY: Byte = 0xFF.toByte()
        const val CAPS_MAGIC = 0x43514145 // "EAQC"
        const val CONNECT_OPT_NATT_ENDPOINT_HINT = 0x20
        const val CONNECT_OPT_NAT_TRAVERSAL_QUIC = 0x40
        const val CONNECT_OPT_NAT_TRAVERSAL_UTP = 0x80
        const val TRANSPORT_UTP: Byte = 1
        const val ATTEMPT_MS = 40_000L
        const val EXPECT_MS = 60_000L
        /** eMuleAI accepts a SYN from a nearby port (NATs that shift ports); so do we. */
        const val PORT_WINDOW = 16
        const val SWEEP = 4
        const val MAX_RESETS = 3
        /** Ports tried per source: the one it told us, its hint, its punches (NATs shift a little). */
        const val MAX_PORTS = 16
        const val TICK_MS = 20L
        const val RESET_RETRY_MS = 1_000L
    }
}
