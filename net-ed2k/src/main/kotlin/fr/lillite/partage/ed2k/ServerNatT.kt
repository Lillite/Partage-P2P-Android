package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.ServerConnection
import org.dkf.jed2k.ServerNatTHook
import org.dkf.jed2k.crypt.UdpObfuscation
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Where two LowID clients meet, handed to the transport that punches and carries the eD2k stream
 * (uTP or QUIC on the client UDP socket, `0xB2` frames as eMuleAI and emule-qt).
 *
 * [dial]: we open the transport (role 0); otherwise we punch and wait to be dialled. [binding]:
 * the server's role is binding (a 30-byte `0x61` of the extension), else advisory. [peerHash] is
 * null after a hashless wake-up; [fileHash] is known on the requester's side only.
 */
data class NatRendezvous(
    val peer: InetSocketAddress,
    val peerTcpPort: Int,
    val peerHash: ByteArray?,
    val fileHash: ByteArray?,
    val dial: Boolean,
    val binding: Boolean,
    val peerCrypt: Int,
    val ownEndpoint: InetSocketAddress?,
    val via: String,
    /** When we wait to be dialled ([dial] false): dial all the same after this long without a stream; 0 never. */
    val dialAfterMs: Long = 0,
    val way: JoinWay = JoinWay.SERVER,
    /** The other one asked for this meeting: if both dial, its stream is the one that stays. */
    val woken: Boolean = false,
) {
    override fun equals(other: Any?) = other is NatRendezvous && peer == other.peer && dial == other.dial && via == other.via
    override fun hashCode() = peer.hashCode() * 31 + via.hashCode()
}

/**
 * How to write to a server « its way » (obfuscated UDP): the key it gave our current address, its
 * obfuscation port, and what it offers. [address] holds its TCP port.
 */
data class ServerUdpAccess(val address: InetSocketAddress, val key: Int, val obfuscationPort: Int, val flags: Long) {
    val port: InetSocketAddress get() = InetSocketAddress(address.address, obfuscationPort)

    /** It introduces a client logged in elsewhere to one of its low IDs. */
    val foreign: Boolean get() = flags and UDP_FLAG_FOREIGN_CALLBACK != 0L

    companion object {
        const val UDP_FLAG_FOREIGN_CALLBACK = 0x100000L
    }
}

/** The transport side: opens the NAT mapping toward [NatRendezvous.peer] and, if asked, dials. */
fun interface NatPunchTransport {
    fun punch(r: NatRendezvous)
}

/**
 * LowID to LowID through the server (SE-19): the signalling of ed2k-server's hole punch
 * (README « Implementing a compatible client », opcodes `0x60`/`0x61`/`0x62`, UDP keepalive
 * `0x9F` with the session token's proof) and Lugdunum's wake-up `0x37`, as emule-qt reads them
 * (docs/protocol/natt-rendezvous.md). The server never carries data: it only gives each side the
 * other's public UDP endpoint.
 *
 * TM-1 adds the two other introductions the current servers and clients agree on:
 * - Lugdunum's NAT callback (`0xA6` from us, `0x37` or UDP `0xA7` to the other): each side asks the
 *   server to give the other its address, for servers that do not know `0x60`;
 * - the callback through a server where we are NOT logged in (ed2k-server, flag `0x100000` of its
 *   status answer): only servers of our own list are asked, never an address learnt from a peer.
 * Both are written « the server's way »: obfuscated with the key the server gave our address.
 * Every limit is below the servers' own ones (10 requests at once then one a second, 60 targets in
 * 10 minutes): asking more would only get us refused.
 *
 * Nothing is announced to servers while [udpSend] or [transport] is missing: the login flags
 * (`0x1000 | 0x100000`) would make servers wake us for punches we could not finish.
 */
class ServerNatT(
    private val userHash: () -> ByteArray?,
    private val udpPort: () -> Int,
    private val cryptMode: () -> Int,
    private val now: () -> Long = System::currentTimeMillis,
) : ServerNatTHook {
    /** Sends a datagram from the client UDP socket (the Kad socket): protocol, opcode, payload. */
    @Volatile var udpSend: ((protocol: Byte, opcode: Byte, payload: ByteArray, to: InetSocketAddress) -> Unit)? = null
    @Volatile var transport: NatPunchTransport? = null

    /** Sends a datagram as it is (already obfuscated) from the same socket. */
    @Volatile var rawSend: ((datagram: ByteArray, to: InetSocketAddress) -> Unit)? = null

    /** A request waits for the key of this server (its address and TCP port): ask it for its status soon. */
    @Volatile var wantKey: (server: InetSocketAddress) -> Unit = {}

    /** A stream to this client is open already: no second introduction. */
    @Volatile var linked: (peer: InetSocketAddress, userHash: ByteArray?) -> Boolean = { _, _ -> false }

    /** What happened, for the diagnostic screen. */
    data class Stats(val requests: Int = 0, val answers: Int = 0, val failures: Int = 0, val wakes: Int = 0, val keepalives: Int = 0,
        /** Lugdunum callbacks and callbacks through other servers: asked, answered. */
        val callbacks: Int = 0,
        val callbackAnswers: Int = 0,
        val foreign: Int = 0,
        val foreignAnswers: Int = 0,
    )
    @Volatile var stats = Stats(); private set

    /** A client introduced to us, as [linked] knows it. */
    private class Met(val peer: InetSocketAddress, val hash: ByteArray?)

    /** An introduction seen at [at]; the reverse requests we may still repeat for it. */
    private class Seen(val at: Long, var reverses: Int)

    private class Pending(val target: Int, val file: ByteArray?, val firstAt: Long, var sentAt: Long, var tries: Int, val callback: Boolean = false)

    /** A callback asked of a server where we are not logged in. */
    private class Foreign(val server: ServerUdpAccess, val target: Int, val file: ByteArray?, val firstAt: Long, var sentAt: Long, var tries: Int)

    /** A burst, then one every [everyMs]. */
    internal class Pacer(private val burst: Int, private val everyMs: Long) {
        private var tokens = burst.toDouble()
        private var at = Long.MIN_VALUE
        fun take(now: Long, keep: Int = 0): Boolean {
            if (at != Long.MIN_VALUE) tokens = minOf(burst.toDouble(), tokens + (now - at).coerceAtLeast(0).toDouble() / everyMs)
            at = now
            if (tokens < 1 + keep) return false
            tokens -= 1
            return true
        }
    }

    /** The server connection as this class uses it (a fake one in tests). */
    internal interface Link {
        val address: InetSocketAddress?
        val name: String
        fun sendRaw(opcode: Byte, payload: ByteArray)
    }

    private class ScLink(val sc: ServerConnection) : Link {
        override val address: InetSocketAddress? get() = sc.address
        override val name: String get() = sc.identifier
        override fun sendRaw(opcode: Byte, payload: ByteArray) = sc.sendRaw(opcode, payload)
    }

    private class ServerState(val sc: Link) {
        var clientId = 0
        var flags = 0
        var longAnswer = false
        var token: ByteArray? = null
        var proof = false
        var lastKeepalive = 0L
        val pending = LinkedHashMap<Int, Pending>()
        val asked = LinkedHashMap<Int, Long>()
        val pacer = Pacer(CALLBACK_BURST, CALLBACK_EVERY_MS)

        /** Clients a 0x61 named, and when: their wake-up needs no other way. */
        val informed = LinkedHashMap<Int, Long>()

        /** Who the low IDs we asked for are. */
        val met = LinkedHashMap<Int, Met>()
        val holePunch get() = flags and ServerConnection.SRV_TCPFLG_LOWID_HOLEPUNCH != 0
        val extension get() = flags and ServerConnection.SRVCAP_HOLEPUNCH_EXT != 0

        /** It introduces low IDs to each other, one way or the other. */
        val introduces get() = holePunch || lugdunum

        /** Both server families give the clients that read a callback an odd low ID. */
        fun callsBack(lowId: Int) = lugdunum && lowId and 1 == 1

        fun isOther(lowId: Int) = lowId != clientId && lowId != 0

        /** Lugdunum's callback runs for this session: announced, and our 0x1000 was read (long answer). */
        val lugdunum get() = longAnswer && flags and ServerConnection.SRVCAP_NATTRAVERSAL != 0
    }

    private val servers = IdentityHashMap<Any, ServerState>()

    private fun stateOf(sc: ServerConnection): ServerState = synchronized(servers) { servers.getOrPut(sc) { ServerState(ScLink(sc)) } }
    internal fun stateOf(link: Link): Any = synchronized(servers) { servers.getOrPut(link) { ServerState(link) }; link }
    private fun st(key: Any): ServerState? = synchronized(servers) { servers[key] }
    private val counter = AtomicInteger(0)
    private val timer by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "nat-t-server").apply { isDaemon = true } }
    }

    /** The key and ports of the servers that answered us on this network, by "ip:tcpPort". */
    private val access = ConcurrentHashMap<String, ServerUdpAccess>()
    private val wantedAt = ConcurrentHashMap<String, Long>()
    private val foreign = LinkedHashMap<String, Foreign>()
    private val foreignPacers = HashMap<String, Pacer>()

    /** Targets asked per server lately ("ip:port" → low ID → when). */
    private val foreignAsked = HashMap<String, LinkedHashMap<Int, Long>>()

    /** Introductions we did not ask for: at most [ACTIONS_PER_MINUTE], and the same one once in 10 s. */
    private val actions = ArrayDeque<Long>()
    private val recent = LinkedHashMap<String, Seen>()

    /** Who the low IDs of other servers are ("ip:port/low ID"). */
    private val foreignMet = LinkedHashMap<String, Met>()
    private val random = SecureRandom()
    @Volatile private var foreignTicking = false

    private fun keyOf(a: InetSocketAddress) = "${a.address?.hostAddress}:${a.port}"

    /** A server's status answer: how to write to it its way, from the address we have now. */
    fun onServerStatus(a: ServerUdpAccess) {
        if (a.key != 0 && a.obfuscationPort in 1..65535) access[keyOf(a.address)] = a
    }

    /** Our address changed: every key was made for the old one. */
    fun networkChanged() {
        access.clear()
        wantedAt.clear()
        synchronized(servers) { foreign.clear() }
    }

    private fun accessOf(server: InetSocketAddress): ServerUdpAccess? {
        access[keyOf(server)]?.let { return it }
        val t = now()
        val k = keyOf(server)
        if (t - (wantedAt[k] ?: Long.MIN_VALUE / 2) >= WANT_KEY_EVERY_MS) {
            if (wantedAt.size > 512) wantedAt.clear()
            wantedAt[k] = t
            runCatching { wantKey(server) }
        }
        return null
    }

    /** Off too when encryption is required: the uTP stream has none, every introduction would be in vain. */
    val active: Boolean get() = udpSend != null && transport != null && cryptMode() < 3 && udpPort() in 1..65535

    private fun isLinked(m: Met?) = m != null && linked(m.peer, m.hash)

    private fun <K> LinkedHashMap<K, Met>.note(key: K, m: Met) {
        remove(key)
        put(key, m)
        if (size > 1024) remove(keys.first())
    }

    override fun clientUdpPort(): Int = if (active) udpPort() else 0

    override fun onLogin(sc: ServerConnection, clientId: Int, tcpFlags: Int, longAnswer: Boolean) {
        stateOf(sc); login(sc, clientId, tcpFlags, longAnswer)
    }

    internal fun login(key: Any, clientId: Int, tcpFlags: Int, longAnswer: Boolean) {
        val st = st(key) ?: return
        synchronized(servers) {
            st.clientId = clientId
            st.flags = tcpFlags
            st.longAnswer = longAnswer
            if (!active || !isLowId(clientId)) return
            if (st.holePunch) keepalive(st)
            // its key, before the first source needs it
            if (st.lugdunum) st.sc.address?.let { accessOf(it) }
        }
    }

    override fun onServerIdent(sc: ServerConnection, token: ByteArray?, proof: Boolean) {
        stateOf(sc); ident(sc, token, proof)
    }

    internal fun ident(key: Any, token: ByteArray?, proof: Boolean) {
        val st = st(key) ?: return
        if (token != null && token.size == 16) st.token = token.clone()
        st.proof = proof
    }

    override fun onClosed(sc: ServerConnection) {
        synchronized(servers) { servers.remove(sc) }
    }

    /** eMule stopped: no server connection is left. */
    internal fun stopped() = synchronized(servers) { foreign.clear(); servers.clear() }
    internal val tracked: Int get() = synchronized(servers) { servers.size }

    override fun onTick(sc: ServerConnection, now: Long) = tick(sc, now)

    internal fun tick(key: Any, now: Long) {
        val st = st(key) ?: return
        synchronized(servers) {
            if (!active || !st.introduces || !isLowId(st.clientId)) return
            if (st.holePunch && now - st.lastKeepalive >= KEEPALIVE_MS) keepalive(st)
            st.pending.values.removeIf { now - it.firstAt > GIVE_UP_MS }
            st.pending.values.forEach { again(st, it, now) }
        }
    }

    /** The answer may be lost, or the server's key was not known yet: asked again, a few times. */
    private fun again(st: ServerState, p: Pending, now: Long) {
        val waited = now - p.sentAt
        if (p.callback) {
            if (p.tries < CALLBACK_TRIES && waited >= CALLBACK_RESEND_MS) callback(st, p, now)
        } else if (p.tries < REQUEST_TRIES && waited >= REQUEST_RESEND_MS) {
            keepalive(st)
            request(st, p.target)
            p.sentAt = now
            p.tries++
        }
    }

    override fun lowToLow(sc: ServerConnection, lowId: Int, file: Hash): Boolean = ask(sc, lowId, file)

    override fun lowToLowUpload(sc: ServerConnection, lowId: Int): Boolean = ask(sc, lowId, null)

    /** [file] null: a client of our upload queue, which downloads from us once we meet. */
    internal fun ask(key: Any, lowId: Int, file: Hash?): Boolean {
        if (!active) return false
        val st = st(key) ?: return false
        synchronized(servers) {
            val byCallback = !st.holePunch && st.callsBack(lowId)
            if (!st.holePunch && !byCallback) return false
            if (!isLowId(st.clientId) || !st.isOther(lowId)) return false
            if (isLinked(st.met[lowId])) return file != null
            if (st.pending.containsKey(lowId)) return true
            val t = now()
            if (t - (st.asked[lowId] ?: (Long.MIN_VALUE / 2)) < ASK_AGAIN_MS) return false
            st.asked[lowId] = t
            if (st.asked.size > 4096) st.asked.remove(st.asked.keys.first())
            if (byCallback) {
                val p = Pending(lowId, file?.value?.clone(), t, Long.MIN_VALUE / 2, 0, callback = true)
                st.pending[lowId] = p
                stats = stats.copy(callbacks = stats.callbacks + 1)
                callback(st, p, t)
                Journal.debug(TAG) { "Rappel NAT demandé pour l'ID basse $lowId (${serverName(st)})" }
                return true
            }
            // one 0x9F right before each 0x60, so the server has our fresh port
            keepalive(st)
            request(st, lowId)
            st.pending[lowId] = Pending(lowId, file?.value?.clone(), t, t, 1)
            stats = stats.copy(requests = stats.requests + 1)
        }
        Journal.debug(TAG) { "Demande de perçage vers l'ID basse $lowId (${serverName(st)})" }
        return true
    }

    /** Lugdunum's `0xA6` for [p], held back (tried at the next tick) without the server's key or over the pace. */
    private fun callback(st: ServerState, p: Pending, now: Long) {
        // one request is kept for the reverse callback of someone who asks for us
        if (sendCallback(st, p.target, now, keep = 1)) { p.sentAt = now; p.tries++ }
    }

    @Suppress("ReturnCount") // one guard after the other: nothing to send without each of them
    private fun sendCallback(st: ServerState, target: Int, now: Long, keep: Int): Boolean {
        val send = rawSend ?: return false
        val a = accessOf(st.sc.address ?: return false) ?: return false
        if (!st.pacer.take(now, keep)) return false
        val b = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        b.put(PROT_EDONKEY).put(OP_NAT_CALLBACKREQUEST).putInt(target).putInt(st.clientId)
        val d = UdpObfuscation.encryptToServer(b.array(), a.key, random) ?: return false
        runCatching { send(d, a.port) }
        return true
    }

    // ---- a client of a server where we are not logged in ----

    override fun foreignLowId(server: Endpoint, lowId: Int, file: Hash?): Boolean =
        runCatching { server.toInetSocketAddress() }.getOrNull()?.let { askForeign(it, lowId, file) } ?: false

    /** Asks [server] (address and TCP port) to introduce us to its client [lowId]. */
    @Suppress("ReturnCount") // each limit refuses in turn
    fun askForeign(server: InetSocketAddress, lowId: Int, file: Hash?): Boolean {
        // an even low ID belongs to a client that does not read callbacks
        val reads = isLowId(lowId) && lowId and 1 == 1
        if (!active || rawSend == null || !reads) return false
        val a = accessOf(server) ?: return false
        if (!a.foreign) return false
        val k = keyOf(server)
        val t = now()
        synchronized(servers) {
            if (isLinked(foreignMet["$k/$lowId"])) return file != null
            if (foreign.containsKey("$k/$lowId")) return true
            val targets = foreignAsked.getOrPut(k) { LinkedHashMap() }
            targets.values.removeIf { t - it >= FOREIGN_WINDOW_MS }
            if (lowId in targets || targets.size >= FOREIGN_TARGETS) return false
            if (!foreignPacers.getOrPut(k) { Pacer(FOREIGN_BURST, FOREIGN_EVERY_MS) }.take(t)) return false
            targets[lowId] = t
            val f = Foreign(a, lowId, file?.value?.clone(), t, t, 1)
            foreign["$k/$lowId"] = f
            stats = stats.copy(foreign = stats.foreign + 1)
            sendForeign(f)
        }
        Journal.debug(TAG) { "Rappel demandé au serveur $k pour son ID basse $lowId" }
        ensureForeignTick()
        return true
    }

    private fun sendForeign(f: Foreign) {
        val hash = userHash() ?: return
        val b = ByteBuffer.allocate(27).order(ByteOrder.LITTLE_ENDIAN)
        b.put(PROT_EDONKEY).put(OP_NAT_CALLBACKREQUEST).putInt(f.target).putInt(0).put(ourCrypt().toByte()).put(hash, 0, 16)
        val d = UdpObfuscation.encryptToServer(b.array(), f.server.key, random) ?: return
        runCatching { rawSend?.invoke(d, f.server.port) }
    }

    private fun ensureForeignTick() {
        synchronized(servers) {
            if (foreignTicking || foreign.isEmpty()) return
            foreignTicking = true
        }
        timer.schedule({
            foreignTicking = false
            runCatching { foreignTick(now()) }
            ensureForeignTick()
        }, 1, TimeUnit.SECONDS)
    }

    /** The answer may be lost: asked again twice, then given up (the server never says no). */
    internal fun foreignTick(t: Long) {
        synchronized(servers) {
            val it = foreign.values.iterator()
            while (it.hasNext()) {
                val f = it.next()
                when {
                    t - f.firstAt > FOREIGN_GIVE_UP_MS -> it.remove()
                    f.tries < FOREIGN_TRIES && t - f.sentAt >= CALLBACK_RESEND_MS -> { f.sentAt = t; f.tries++; sendForeign(f) }
                }
            }
        }
    }

    /**
     * A datagram on the client UDP socket: true when it is a server's callback (`0xA7`), decrypted
     * with the key of a server we are logged in to or asked. Nothing else can be read by that key.
     */
    fun onServerDatagram(d: ByteArray, from: InetSocketAddress): Boolean {
        if (!active || access.isEmpty() || d.size < 8 + 2 + 11) return false
        val ip = from.address ?: return false
        val candidates = access.values.filter { it.address.address == ip }
        for (a in candidates) {
            val p = UdpObfuscation.decryptFromServer(d, d.size, a.key) ?: continue
            if (p.size >= 13 && p[0] == PROT_EDONKEY && p[1] == OP_NAT_CALLBACKREQUESTED_UDP) callbackUdp(a, p.copyOfRange(2, p.size))
            return true
        }
        return false
    }

    private fun callbackUdp(a: ServerUdpAccess, p: ByteArray) {
        val w = parseWake(p) ?: return
        val k = keyOf(a.address)
        val f = synchronized(servers) { if (p.size == 27) foreign.remove("$k/${w.requesterId}") else null }
        if (f != null) { onForeignAnswer(k, f, w); return }
        val st = synchronized(servers) { servers.values.firstOrNull { s -> s.sc.address?.let(::keyOf) == k } } ?: return
        onWake(st, p)
    }

    /** The other server gave us its client's address and user hash: that client expects us, we dial. */
    private fun onForeignAnswer(server: String, f: Foreign, w: Wake) {
        stats = stats.copy(foreignAnswers = stats.foreignAnswers + 1)
        synchronized(servers) { foreignMet.note("$server/${f.target}", Met(w.peer, w.hash)) }
        if (!cryptCompatible(w.crypt and 0x07)) return
        hand(
            NatRendezvous(
                peer = w.peer, peerTcpPort = 0, peerHash = w.hash, fileHash = f.file, dial = true, binding = true,
                peerCrypt = w.crypt and 0x07, ownEndpoint = null, via = "autre serveur $server", way = JoinWay.OTHER_SERVER,
            ),
        )
    }

    override fun onServerPacket(sc: ServerConnection, opcode: Byte, payload: ByteArray) {
        stateOf(sc); packet(sc, opcode, payload)
    }

    internal fun packet(key: Any, opcode: Byte, payload: ByteArray) {
        val st = st(key) ?: return
        runCatching {
            when (opcode) {
                ServerConnection.OP_HOLEPUNCH_INFO -> onInfo(st, payload)
                ServerConnection.OP_NATT_WAKE -> onWake(st, payload)
                ServerConnection.OP_HOLEPUNCH_FAIL -> onFail(st, payload)
            }
        }.onFailure { Journal.debug(TAG) { "Paquet NAT-T illisible de ${serverName(st)} : ${it.message}" } }
    }

    private fun onInfo(st: ServerState, p: ByteArray) {
        val info = parseInfo(p) ?: return
        stats = stats.copy(answers = stats.answers + 1)
        val mine = synchronized(servers) {
            info.peerId?.let {
                st.informed[it] = now()
                if (st.informed.size > 256) st.informed.entries.iterator().let { e -> e.next(); e.remove() }
            }
            // a requester matches the answer by the peer's ID, else by its hash, else the only request
            info.peerId?.let { st.pending.remove(it) }
                ?: st.pending.values.singleOrNull()?.takeIf { info.peerId == null }?.also { st.pending.remove(it.target) }
        }
        if (mine != null) synchronized(servers) {
            st.met.note(mine.target, Met(info.peer, info.hash))
            // the server sends each answer three times: the next ones are not new introductions
            recent["i:${info.peer}"] = Seen(now(), 0)
        }
        if (!cryptCompatible(info.peerCrypt)) {
            Journal.d(TAG, "Perçage abandonné : chiffrement incompatible avec ${info.peer}")
            return
        }
        // the server resends each answer twice: the same peer again within 10 s changes nothing
        if (mine == null && !unasked("i:${info.peer}")) return
        hand(
            NatRendezvous(
                peer = info.peer, peerTcpPort = info.tcpPort, peerHash = info.hash, fileHash = mine?.file,
                dial = info.role == 0, binding = info.peerCrypt >= 0, peerCrypt = info.peerCrypt.coerceAtLeast(0),
                ownEndpoint = info.own, via = "ed2k-server ${serverName(st)}",
            ),
        )
    }

    /** An introduction nobody here asked for: true unless it repeats, or too many came this minute. */
    private fun unasked(what: String): Boolean = synchronized(servers) {
        val t = now()
        recent.values.removeIf { t - it.at >= REPEAT_MS }
        if (recent.containsKey(what)) return false
        while (actions.isNotEmpty() && t - actions.first() >= 60_000) actions.removeFirst()
        if (actions.size >= ACTIONS_PER_MINUTE) return false
        recent[what] = Seen(t, REVERSE_RESENDS)
        actions.addLast(t)
        true
    }

    /** May the reverse request of [what] be repeated? Twice at most, or two apps would answer each other forever. */
    private fun again(what: String): Boolean = synchronized(servers) {
        val s = recent[what]
        if (s == null || s.reverses == 0 || now() - s.at < REVERSE_AGAIN_MS) return false
        s.reverses--
        true
    }

    private fun onWake(st: ServerState, p: ByteArray) {
        val wake = parseWake(p) ?: return
        if (wake.requesterId != 0 && wake.requesterId == st.clientId) return // our own mapped port, reflected
        onWake(st, wake)
    }

    private fun onWake(st: ServerState, wake: Wake) {
        if (!cryptCompatible(wake.crypt and 0x07) || answered(st, wake) || linked(wake.peer, wake.hash)) return
        val what = "w:${wake.requesterId}:${wake.peer}"
        if (unasked(what)) {
            woken(st, wake)
        } else if (!st.extension && again(what)) {
            // it asks again: our reverse request was lost, or the server's key was not known yet
            reverse(st, wake)
        }
    }

    private fun answered(st: ServerState, wake: Wake): Boolean {
        // the client we asked for asks for us in return: that is Lugdunum's answer, and we dial
        val mine = synchronized(servers) { st.pending[wake.requesterId]?.takeIf { it.callback }?.also { st.pending.remove(it.target) } }
        if (mine == null) return false
        synchronized(servers) {
            st.met.note(mine.target, Met(wake.peer, wake.hash))
            recent["w:${wake.requesterId}:${wake.peer}"] = Seen(now(), 0)
        }
        stats = stats.copy(callbackAnswers = stats.callbackAnswers + 1)
        handWake(st, wake, file = mine.file, dial = true, via = "rappel NAT ${serverName(st)}")
        return true
    }

    private fun woken(st: ServerState, wake: Wake) {
        stats = stats.copy(wakes = stats.wakes + 1)
        // as the target: 0x9F at 0, 0.5 and 1 s so a server that coordinates punches has our fresh port
        if (st.holePunch) for (at in longArrayOf(0, 500, 1_000)) {
            if (at == 0L) keepalive(st) else timer.schedule({ keepalive(st) }, at, TimeUnit.MILLISECONDS)
        }
        if (!st.extension) {
            // Lugdunum's callback: the requester learns our address by the reverse request, and dials;
            // one that only waits to be dialled gets our stream a little later.
            handWake(st, wake, dial = wake.requesterId == 0, woken = true, dialAfterMs = WAKE_DIAL_MS, via = "rappel NAT ${serverName(st)}")
            reverse(st, wake)
            return
        }
        // punch at once, and wait for the 0x61 (or, after a foreign wake, to be dialled)
        handWake(
            st, wake, dial = false, way = if (wake.requesterId == 0) JoinWay.OTHER_SERVER else JoinWay.SERVER,
            via = if (wake.requesterId == 0) "rappel d'un autre serveur ${serverName(st)}" else "réveil ${serverName(st)}",
        )
        if (wake.requesterId != 0) timer.schedule({ runCatching { afterSilentWake(st, wake) } }, WAKE_INFO_MS, TimeUnit.MILLISECONDS)
    }

    /** No `0x61` followed a wake-up: it came from a plain Lugdunum request, answered Lugdunum's way. */
    internal fun afterSilentWake(st: Any, wakePayload: ByteArray) { parseWake(wakePayload)?.let { w -> st(st)?.let { afterSilentWake(it, w) } } }

    private fun afterSilentWake(st: ServerState, wake: Wake) {
        val at = synchronized(servers) { st.informed[wake.requesterId] }
        if (at != null && now() - at < 2 * WAKE_INFO_MS) return
        reverse(st, wake)
        handWake(st, wake, dial = true, woken = true, via = "rappel NAT ${serverName(st)}")
    }

    private fun reverse(st: ServerState, wake: Wake) {
        if (wake.requesterId == 0 || wake.requesterId and 1 == 0) return
        synchronized(servers) { sendCallback(st, wake.requesterId, now(), keep = 0) }
    }

    private fun handWake(st: ServerState, w: Wake, dial: Boolean, via: String, file: ByteArray? = null, dialAfterMs: Long = 0, way: JoinWay = JoinWay.SERVER, woken: Boolean = false) = hand(
        NatRendezvous(
            peer = w.peer, peerTcpPort = 0, peerHash = w.hash, fileHash = file, dial = dial, binding = false,
            peerCrypt = w.crypt and 0x07, ownEndpoint = null, via = via, dialAfterMs = dialAfterMs, way = way, woken = woken,
        ),
    )

    private fun onFail(st: ServerState, p: ByteArray) {
        if (p.size < 5) return
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val target = b.int
        val reason = b.get().toInt() and 0xFF
        synchronized(servers) { st.pending.remove(target) }
        stats = stats.copy(failures = stats.failures + 1)
        Journal.debug(TAG) { "Perçage vers l'ID basse $target refusé par ${serverName(st)} : ${failReason(reason)}" }
    }

    private fun hand(r: NatRendezvous) {
        val t = transport ?: return
        runCatching { t.punch(r) }.onFailure { Journal.w(TAG, "Perçage vers ${r.peer} impossible", it) }
    }

    /** What we say of the encryption: supports 1, asks 2, requires 4. */
    private fun ourCrypt(): Int = when (cryptMode()) { 0 -> 0; 1 -> 1; 2 -> 3; else -> 7 }

    /** Ours (0 off, 1 support, 2 request, 3 require) against the peer's support/request/require bits. */
    private fun cryptCompatible(peer: Int): Boolean {
        if (peer < 0) return true
        val mode = cryptMode()
        val peerSupports = peer and 0x01 != 0
        val peerRequires = peer and 0x04 != 0
        if (peerRequires && mode < 1) return false
        if (mode >= 3 && !peerSupports) return false
        return true
    }

    private fun request(st: ServerState, target: Int) {
        val b = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).putInt(target).putShort(udpPort().toShort())
        st.sc.sendRaw(ServerConnection.OP_HOLEPUNCH_REQUEST, b.array())
    }

    /** `0x9F` from the client UDP socket to the server's TCP port + 4. */
    private fun keepalive(st: ServerState) {
        val send = udpSend ?: return
        val hash = userHash() ?: return
        val a = st.sc.address ?: return
        val ip = a.address as? Inet4Address ?: return
        val payload = keepalivePayload(hash, st.token, st.proof, counter.incrementAndGet())
        st.lastKeepalive = now()
        stats = stats.copy(keepalives = stats.keepalives + 1)
        runCatching { send(PROT_EDONKEY, OP_NATT_KEEPALIVE, payload, InetSocketAddress(ip, (a.port + 4) and 0xFFFF)) }
    }

    private fun serverName(st: ServerState): String = st.sc.address?.let { "${it.hostString}:${it.port}" } ?: st.sc.name

    internal data class Info(
        val peer: InetSocketAddress, val tcpPort: Int, val hash: ByteArray, val role: Int,
        val peerId: Int?, val peerCrypt: Int, val own: InetSocketAddress?,
    )

    internal data class Wake(val peer: InetSocketAddress, val requesterId: Int, val crypt: Int, val hash: ByteArray?)

    companion object {
        private const val TAG = "eMule NAT-T"
        const val PROT_EDONKEY: Byte = 0xE3.toByte()
        const val OP_NATT_KEEPALIVE: Byte = 0x9F.toByte()
        /** Lugdunum's NAT callback: our request, and its forward by UDP (server-way obfuscated both). */
        const val OP_NAT_CALLBACKREQUEST: Byte = 0xA6.toByte()
        const val OP_NAT_CALLBACKREQUESTED_UDP: Byte = 0xA7.toByte()
        /** Servers take 10 at once, then one a second. */
        const val CALLBACK_BURST = 9
        const val CALLBACK_EVERY_MS = 1_000L
        const val CALLBACK_RESEND_MS = 5_000L
        const val CALLBACK_TRIES = 5
        /** Other servers: 5 at once then one every 2 s, 30 clients in 10 minutes, each asked once (they take twice that). */
        const val FOREIGN_BURST = 5
        const val FOREIGN_EVERY_MS = 2_000L
        const val FOREIGN_TARGETS = 30
        const val FOREIGN_WINDOW_MS = 600_000L
        const val FOREIGN_TRIES = 3
        const val FOREIGN_GIVE_UP_MS = 30_000L
        /** A server's status is asked for its key at most this often. */
        const val WANT_KEY_EVERY_MS = 5 * 60_000L
        const val ACTIONS_PER_MINUTE = 20
        const val REPEAT_MS = 10_000L
        const val REVERSE_RESENDS = 2
        const val REVERSE_AGAIN_MS = 3_000L
        /** Woken by a plain Lugdunum request: dial if the requester did not within this time. */
        const val WAKE_DIAL_MS = 6_000L
        /** A server with the extension names both sides (0x61) within 3 s of a wake-up. */
        const val WAKE_INFO_MS = 5_000L
        /** The server trusts an observed port 600 s; 60 s gives a tenfold margin. */
        const val KEEPALIVE_MS = 60_000L
        const val REQUEST_RESEND_MS = 10_000L
        const val REQUEST_TRIES = 3
        /** No endpoint after this long: the request is over (another path may serve the source). */
        const val GIVE_UP_MS = 45_000L
        /** The same LowID is not asked again sooner (sources come back every reask). */
        const val ASK_AGAIN_MS = 300_000L

        private fun isLowId(id: Int) = id != 0 && (id.toLong() and 0xFFFFFFFFL) < 0x1000000L

        /** `0x9F`: user hash, or with the token its proof (0.9.88) or the token itself (0.9.87). */
        fun keepalivePayload(userHash: ByteArray, token: ByteArray?, proof: Boolean, counter: Int): ByteArray = when {
            token == null -> userHash.copyOf(16)
            proof -> ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
                .put(userHash, 0, 16).putInt(counter).put(mac(token, userHash, counter)).array()
            else -> userHash.copyOf(16) + token
        }

        /** First 16 bytes of HMAC-SHA256(token, user hash ‖ counter LE). */
        fun mac(token: ByteArray, userHash: ByteArray, counter: Int): ByteArray {
            val m = Mac.getInstance("HmacSHA256")
            m.init(SecretKeySpec(token, "HmacSHA256"))
            m.update(userHash, 0, 16)
            m.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(counter).array())
            return m.doFinal().copyOf(16)
        }

        /** IPv4 as eD2k writes it: the octets in order. */
        private fun ipv4(b: ByteBuffer): InetAddress? {
            val o = ByteArray(4).also { b.get(it) }
            return if (o.all { it.toInt() == 0 }) null else InetAddress.getByAddress(o)
        }

        /** `0x61`: 25 bytes, 29 with the peer's ID, 30 with its crypt bits, 36 with our own endpoint. */
        internal fun parseInfo(p: ByteArray): Info? {
            if (p.size < 25) return null
            val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
            val ip = ipv4(b)
            val tcp = b.short.toInt() and 0xFFFF
            val udp = b.short.toInt() and 0xFFFF
            val hash = ByteArray(16).also { b.get(it) }
            val role = b.get().toInt() and 0xFF
            val peerId = if (p.size >= 29) b.int else null
            val crypt = if (p.size >= 30) b.get().toInt() and 0x07 else -1
            val own = if (p.size >= 36) {
                val oip = ipv4(b)
                val oport = b.short.toInt() and 0xFFFF
                if (oip != null && oport != 0) InetSocketAddress(oip, oport) else null
            } else null
            if (ip == null || udp == 0) return null
            return Info(InetSocketAddress(ip, udp), tcp, hash, role, peerId, crypt, own)
        }

        /** `0x37`: requester IP, UDP port, ID, crypt byte, and its hash when `0x80` is set. */
        internal fun parseWake(p: ByteArray): Wake? {
            if (p.size < 11) return null
            val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
            val ip = ipv4(b) ?: return null
            val udp = b.short.toInt() and 0xFFFF
            val id = b.int
            val crypt = b.get().toInt() and 0xFF
            val hash = if (p.size >= 27) ByteArray(16).also { b.get(it) } else null
            if (udp == 0) return null
            return Wake(InetSocketAddress(ip, udp), id, crypt, hash)
        }

        fun failReason(r: Int) = when (r) {
            1 -> "la source a une ID haute"
            2 -> "la source n'est plus connectée"
            3 -> "session de la source morte"
            4 -> "la source n'a pas de port UDP"
            5 -> "une des deux sessions n'est pas en IPv4"
            else -> "raison $r"
        }
    }
}
