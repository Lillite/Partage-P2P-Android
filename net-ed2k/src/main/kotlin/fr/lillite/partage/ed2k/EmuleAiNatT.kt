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
@Suppress("TooManyFunctions") // one protocol, both sides of each of its exchanges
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
    /**
     * TM-1, TM-10: a uTP stream we opened to a client met without a Kad relay: [file] is what we want
     * from it, null when it is the one that downloads from us; [userHash] null when nobody named it.
     */
    private val onMet: (UtpConnection, userHash: Hash?, file: Hash?, way: JoinWay) -> Unit = { c, u, f, _ -> if (u != null && f != null) onOutgoing(c, u, f) else c.close() },
    /** The client [userHash] will open the stream itself, and we want [file] from it. */
    private val onAwaited: (userHash: Hash, file: Hash) -> Unit = { _, _ -> },
    /** A uTP stream from a client met without a Kad relay ([userHash] null when nobody named it). */
    private val onMetIncoming: (UtpConnection, userHash: Hash?) -> Unit = { c, u -> if (u != null) onIncoming(c, u) else c.close() },
    /** TM-10: asks a UDP-open source straight for a meeting (OP_DIRECTCALLBACKREQ content). */
    private val directRequest: () -> ByteArray? = { null },
    /** An address a server may send us to: never one of the home network (tests allow the loopback). */
    private val outside: (InetAddress) -> Boolean = { true },
) : ClientExtension, NatPunchTransport {

    /** What each way of meeting gave (diagnostic). */
    val counters = JoinCounters()

    @Volatile var enabled = true

    /** Requester side: one rendezvous per source (user hash, hex). */
    private class Attempt(
        val key: String,
        /** Null when the server did not name the client. */
        val user: Hash?,
        /** Null when the client downloads from us. */
        val file: Hash?,
        val ip: InetAddress,
        val until: Long,
        /** Ports tried on [ip]; a new one (hole punch, hint) gets its own uTP SYN. */
        val ports: MutableSet<Int> = ConcurrentHashMap.newKeySet(),
        @Volatile var done: Boolean = false,
        /** New streams opened after the source reset one it had not taken yet. */
        @Volatile var resets: Int = 0,
        val way: JoinWay = JoinWay.KAD_RELAY,
        /** The other one asked for this meeting and dials too: its stream is taken if it comes first. */
        val yields: Boolean = false,
    ) {
        /** The source punched towards us: its real port is known. */
        @Volatile var heard: Boolean = false

        /** Its user hash: the server's word, else its own (it says it just before its SYN). */
        @Volatile var peer: Hash? = user
    }

    /** Target side: a rendezvous relayed by our buddy, waiting for the requester's SYN. */
    private class Expect(
        val key: String, val user: Hash?, val ip: InetAddress, val port: Int, val hintIp: InetAddress?, val hintPort: Int, val until: Long,
        val way: JoinWay = JoinWay.KAD_RELAY,
        /** Its stream has come and is being opened. */
        @Volatile var taken: Boolean = false,
    )

    private val attempts = ConcurrentHashMap<String, Attempt>()
    private val expects = ConcurrentHashMap<String, Expect>()

    /** Streams open now, by the client's user hash and by its address: it is never given a second one. */
    private val joined = ConcurrentHashMap<String, UtpConnection>()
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
        joined.values.removeIf { it.closed }
    }

    private fun at(a: InetSocketAddress) = "@${a.address.hostAddress}:${a.port}"

    private fun remember(key: String, c: UtpConnection) {
        joined[key] = c
        joined[at(c.peer)] = c
    }

    private fun isLinked(key: String) = joined[key]?.closed == false

    /** A stream to this client is open: eMule's clients drop the first one, or both, when a second comes. */
    fun linked(peer: InetSocketAddress, userHash: ByteArray?): Boolean =
        isLinked(at(peer)) || (userHash != null && userHash.size == 16 && isLinked(hex(Hash.fromBytes(userHash))))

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
        if (isLinked(key) || attempts[key]?.let { it.until > now } == true) return true
        val a = Attempt(key, user, file, target.address, now + ATTEMPT_MS)
        attempts[key] = a
        requested++
        counters.asked(JoinWay.KAD_RELAY)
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
        sendCaps(to, a.user ?: NO_HASH, a.file ?: NO_HASH, ack = false)
        utp.connect(to, timeoutMs = (a.until - clock()).coerceAtLeast(5_000)) { c ->
            if (c == null) return@connect
            if (late(a)) { c.close(); return@connect }
            a.done = true
            remember(a.key, c)
            attempts.remove(a.key, a)
            opened++
            counters.joined(a.way)
            c.whenReset = { retryAfterReset(a, port, c) }
            Journal.i(TAG, "NAT-T : connexion uTP ouverte vers ${to.address.hostAddress}:${to.port} (${a.way})")
            runCatching {
                if (a.way == JoinWay.KAD_RELAY && a.user != null && a.file != null) onOutgoing(c, a.user, a.file) else onMet(c, a.user, a.file, a.way)
            }.onFailure { c.close() }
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
        attempts.putIfAbsent(a.key, a)
        Journal.d(TAG, "NAT-T eMuleAI : flux uTP refusé avant le rendez-vous, nouvel essai (${a.resets}/$MAX_RESETS)")
        timer.schedule({ tryPort(a, port) }, RESET_RETRY_MS, TimeUnit.MILLISECONDS)
    }

    private fun attemptAt(ip: InetAddress): Attempt? = attempts.values.firstOrNull { !it.done && it.ip == ip }

    // ---- introduced by a server (TM-1), or asked straight over UDP (TM-10, AE-1) ----

    /** Meets the client a server introduced: we punch towards it, and open the uTP stream or wait for its own. */
    override fun punch(r: NatRendezvous) {
        if (!usable() || !allowed(r.peer.address) || linked(r.peer, r.peerHash)) return
        if (r.peerCrypt and 0x04 != 0) {
            Journal.debug(TAG) { "NAT-T : ${r.peer} exige le chiffrement, que ce transport n'a pas" }
            return
        }
        val user = named(r.peerHash)
        val file = r.fileHash?.let { Hash.fromBytes(it) }
        // the bare endpoint names a client the server did not: found again when its hash comes later
        val key = user?.let(::hex) ?: at(r.peer)
        if (opening(key)) return
        // a server may name the same client twice (its wake-up, then its answer): one meeting
        val known = expects.containsKey(key) || running(key)
        if (file != null) counters.asked(r.way) else if (!known) counters.received(r.way)
        Journal.d(TAG, "NAT-T : rencontre avec ${r.peer.address.hostAddress}:${r.peer.port} par ${r.via}" + if (r.dial) "" else ", en attente")
        if (r.dial) { dial(key, user, file, r.peer, r.way, r.woken); return }
        await(key, user, file, r.peer, r.way, r.dialAfterMs)
    }

    /** A server that does not know the client's user hash says zeros. */
    private fun named(hash: ByteArray?) = hash?.takeIf { h -> h.size == 16 && h.any { it != 0.toByte() } }?.let { Hash.fromBytes(it) }

    /** The stream has no encryption: nothing to try when the user requires it. */
    private fun usable() = enabled && cryptOptions() and 0x04 == 0

    private fun allowed(ip: InetAddress) = ip is Inet4Address && !blocked(ip) && outside(ip)

    private fun dial(key: String, user: Hash?, file: Hash?, peer: InetSocketAddress, way: JoinWay, yields: Boolean) {
        val now = clock()
        attempts[key]?.let { if (it.until > now && !it.done) { tryPort(it, peer.port); return } }
        if (attempts.size >= MAX_PENDING) return
        // from now on its own stream is judged by [acceptWhileDialling], so that one only stays
        expects.remove(key)
        val a = Attempt(key, user, file, peer.address, now + ATTEMPT_MS, way = way, yields = yields)
        attempts[key] = a
        train(peer) { !a.done && attempts[key] === a }
        timer.schedule({ tryPort(a, peer.port) }, DIAL_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun await(key: String, user: Hash?, file: Hash?, peer: InetSocketAddress, way: JoinWay, dialAfterMs: Long) {
        if (expects.size >= MAX_PENDING) return
        // our own dial to it runs already: a second stream would only compete with it
        if (running(key)) return
        val e = Expect(key, user, peer.address, peer.port, null, 0, clock() + EXPECT_MS, way)
        expects[key] = e
        if (user != null && file != null) onAwaited(user, file)
        sendCaps(peer, user ?: NO_HASH, file ?: NO_HASH, ack = false)
        train(peer) { !e.taken && expects[key] === e }
        if (dialAfterMs > 0) {
            timer.schedule({ if (!e.taken && expects.remove(key, e)) dial(key, user, file, peer, way, yields = true) }, dialAfterMs, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Hole punches as the other clients time them: five in half a second, the nearby ports once a
     * second in when the other side is still silent (NATs that shift ports), then one every 5 s so
     * that our NAT stays open while [wanted].
     */
    private fun train(peer: InetSocketAddress, wanted: () -> Boolean) {
        punch(peer, 1)
        for (i in 1..4) timer.schedule({ if (wanted()) punch(peer, 1) }, i * 100L, TimeUnit.MILLISECONDS)
        timer.schedule({ if (wanted() && attemptAt(peer.address)?.heard != true) sweepPorts(peer, SWEEP) }, 1_000, TimeUnit.MILLISECONDS)
        for (s in 5L..30L step 5L) timer.schedule({ if (wanted()) punch(peer, 1) }, s, TimeUnit.SECONDS)
    }

    /**
     * TM-10: a source whose TCP port is closed but whose UDP port is open (Kad type 6), while ours is
     * closed too: eMule's direct callback would make it dial a port nothing reaches. It is asked for
     * a meeting instead (the NAT-T bit of the options), then dialled over uTP.
     */
    override fun onDirectKadSource(t: Transfer, userHash: Hash, ip: Int, udpPort: Int, cryptOptions: Int): Boolean {
        val at = runCatching { Endpoint(ip, udpPort).toInetSocketAddress() }.getOrNull() ?: return false
        return direct(userHash, t.hash, at, cryptOptions)
    }

    fun direct(user: Hash, file: Hash, at: InetSocketAddress, cryptOptions: Int): Boolean {
        // it speaks uTP NAT traversal, and does not require the encryption this transport has not
        val speaks = cryptOptions >= 0 && cryptOptions and CONNECT_OPT_NAT_TRAVERSAL_UTP != 0 && cryptOptions and 0x04 == 0
        if (!usable() || !speaks || !firewalled()) return false
        val key = hex(user)
        if (running(key) || isLinked(key)) return true
        val body = if (blocked(at.address) || attempts.size >= MAX_PENDING) null else directRequest()
        if (body == null) return false
        ask(key, user, file, at, body)
        return true
    }

    /** Another stream to this client came first. */
    private fun late(a: Attempt) = a.done || (a.way != JoinWay.KAD_RELAY && isLinked(a.key))

    /** Its stream is there, and about to be known as [joined]. */
    private fun opening(key: String) = expects[key]?.taken == true || attempts[key]?.done == true

    private fun running(key: String) = attempts[key]?.let { !it.done && it.until > clock() } == true

    private fun ask(key: String, user: Hash, file: Hash, at: InetSocketAddress, body: ByteArray) {
        val a = Attempt(key, user, file, at.address, clock() + ATTEMPT_MS, way = JoinWay.DIRECT_UDP)
        attempts[key] = a
        requested++
        counters.asked(JoinWay.DIRECT_UDP)
        for (i in 0L..2L) {
            timer.schedule({ if (!a.done && !a.heard && attempts[key] === a) sendClientUdp(OP_DIRECTCALLBACKREQ, body, at) }, i * DIRECT_EVERY_MS, TimeUnit.MILLISECONDS)
        }
        train(at) { !a.done && attempts[key] === a }
        timer.schedule({ tryPort(a, at.port) }, 1_000, TimeUnit.MILLISECONDS)
    }

    /** TM-10, the other side: a client nobody can connect to asks us for a meeting; it dials. */
    fun onDirectRequest(user: Hash, from: InetSocketAddress) {
        if (!usable() || blocked(from.address)) return
        received++
        counters.received(JoinWay.DIRECT_UDP)
        await(hex(user), user, null, from, JoinWay.DIRECT_UDP, 0)
    }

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
        counters.received(JoinWay.KAD_RELAY)
        expects[hex(userHash)] = Expect(hex(userHash), userHash, observed.address, observed.port, hintIp, hintPort, clock() + EXPECT_MS)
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
        val e = expects.values.firstOrNull { !it.taken && it.until > now && it.ip == from.address && kotlin.math.abs(it.port - from.port) <= PORT_WINDOW }
            ?: expects.values.firstOrNull { !it.taken && it.until > now && it.hintIp == from.address && kotlin.math.abs(it.hintPort - from.port) <= PORT_WINDOW }
            ?: return acceptWhileDialling(from, now)
        e.taken = true
        return { c ->
            opened++
            remember(e.key, c)
            expects.remove(e.key, e)
            counters.joined(e.way)
            Journal.i(TAG, "NAT-T : connexion uTP reçue de ${from.address.hostAddress}:${from.port} (${e.way})")
            if (e.way == JoinWay.KAD_RELAY && e.user != null) onIncoming(c, e.user) else onMetIncoming(c, e.user)
        }
    }

    /**
     * Both sides dial: one stream only must stay, and both must choose the same. The one with the
     * higher user hash takes the other's stream, the other keeps its own. Without the other's hash
     * (its frame was lost), the one that was asked for the meeting takes it.
     */
    private fun acceptWhileDialling(from: InetSocketAddress, now: Long): ((UtpConnection) -> Unit)? {
        val a = attempts.values.firstOrNull { a ->
            !a.done && a.until > now && a.way != JoinWay.KAD_RELAY && a.ip == from.address && a.ports.any { kotlin.math.abs(it - from.port) <= PORT_WINDOW }
        } ?: return null
        val takes = a.peer?.let { hex(it) < hex(Hash.fromBytes(userHash())) } ?: a.yields
        if (!takes) return null
        a.done = true
        return { c ->
            opened++
            remember(a.key, c)
            attempts.remove(a.key, a)
            counters.joined(a.way)
            Journal.i(TAG, "NAT-T : connexion uTP reçue de ${from.address.hostAddress}:${from.port} pendant notre essai (${a.way})")
            if (a.user != null && a.file != null) onAwaited(a.user, a.file)
            onMetIncoming(c, a.user)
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
        if (a != null && a.peer == null) a.peer = senderHash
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
                attemptAt(from.address)?.let { it.heard = true; tryPort(it, from.port) }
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
        const val OP_DIRECTCALLBACKREQ: Byte = 0x95.toByte()
        private val NO_HASH: Hash = Hash.fromBytes(ByteArray(16))
        /** Meetings under way at once, each way. */
        const val MAX_PENDING = 64
        /** Let the other side's first punches leave before we knock. */
        const val DIAL_DELAY_MS = 300L
        const val DIRECT_EVERY_MS = 2_000L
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
