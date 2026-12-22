package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import org.dkf.jed2k.ServerConnection
import org.dkf.jed2k.ServerNatTHook
import org.dkf.jed2k.protocol.Hash
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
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
) {
    override fun equals(other: Any?) = other is NatRendezvous && peer == other.peer && dial == other.dial && via == other.via
    override fun hashCode() = peer.hashCode() * 31 + via.hashCode()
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

    /** What happened, for the diagnostic screen. */
    data class Stats(val requests: Int = 0, val answers: Int = 0, val failures: Int = 0, val wakes: Int = 0, val keepalives: Int = 0)
    @Volatile var stats = Stats(); private set

    private class Pending(val target: Int, val file: ByteArray, val firstAt: Long, var sentAt: Long, var tries: Int)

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
        val holePunch get() = flags and ServerConnection.SRV_TCPFLG_LOWID_HOLEPUNCH != 0
    }

    private val servers = IdentityHashMap<Any, ServerState>()

    private fun stateOf(sc: ServerConnection): ServerState = synchronized(servers) { servers.getOrPut(sc) { ServerState(ScLink(sc)) } }
    internal fun stateOf(link: Link): Any = synchronized(servers) { servers.getOrPut(link) { ServerState(link) }; link }
    private fun st(key: Any): ServerState? = synchronized(servers) { servers[key] }
    private val counter = AtomicInteger(0)
    private val timer by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "nat-t-server").apply { isDaemon = true } }
    }

    val active: Boolean get() = udpSend != null && transport != null && udpPort() in 1..65535

    override fun clientUdpPort(): Int = if (active) udpPort() else 0

    override fun onLogin(sc: ServerConnection, clientId: Int, tcpFlags: Int, longAnswer: Boolean) {
        stateOf(sc); login(sc, clientId, tcpFlags, longAnswer)
    }

    internal fun login(key: Any, clientId: Int, tcpFlags: Int, longAnswer: Boolean) {
        val st = st(key) ?: return
        st.clientId = clientId
        st.flags = tcpFlags
        st.longAnswer = longAnswer
        if (st.holePunch && active && isLowId(clientId)) keepalive(st)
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

    override fun onTick(sc: ServerConnection, now: Long) = tick(sc, now)

    internal fun tick(key: Any, now: Long) {
        val st = st(key) ?: return
        if (!active || !st.holePunch || !isLowId(st.clientId)) return
        if (now - st.lastKeepalive >= KEEPALIVE_MS) keepalive(st)
        val it = st.pending.values.iterator()
        while (it.hasNext()) {
            val p = it.next()
            when {
                now - p.firstAt > GIVE_UP_MS -> it.remove()
                p.tries < REQUEST_TRIES && now - p.sentAt >= REQUEST_RESEND_MS -> {
                    keepalive(st)
                    request(st, p.target)
                    p.sentAt = now; p.tries++
                }
            }
        }
    }

    override fun lowToLow(sc: ServerConnection, lowId: Int, file: Hash): Boolean = ask(sc, lowId, file)

    internal fun ask(key: Any, lowId: Int, file: Hash): Boolean {
        if (!active) return false
        val st = st(key) ?: return false
        if (!st.holePunch || !isLowId(st.clientId) || lowId == st.clientId || lowId == 0) return false
        if (st.pending.containsKey(lowId)) return true
        val t = now()
        val last = st.asked[lowId]
        if (last != null && t - last < ASK_AGAIN_MS) return false
        st.asked[lowId] = t
        if (st.asked.size > 4096) st.asked.entries.iterator().let { e -> e.next(); e.remove() }
        // one 0x9F right before each 0x60, so the server has our fresh port
        keepalive(st)
        request(st, lowId)
        st.pending[lowId] = Pending(lowId, file.value.clone(), t, t, 1)
        stats = stats.copy(requests = stats.requests + 1)
        Journal.debug(TAG) { "Demande de perçage vers l'ID basse $lowId (${serverName(st)})" }
        return true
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
        // a requester matches the answer by the peer's ID, else by its hash, else the only request
        val mine = info.peerId?.let { st.pending.remove(it) }
            ?: st.pending.values.singleOrNull()?.takeIf { info.peerId == null }?.also { st.pending.remove(it.target) }
        if (!cryptCompatible(info.peerCrypt)) {
            Journal.d(TAG, "Perçage abandonné : chiffrement incompatible avec ${info.peer}")
            return
        }
        hand(
            NatRendezvous(
                peer = info.peer, peerTcpPort = info.tcpPort, peerHash = info.hash, fileHash = mine?.file,
                dial = info.role == 0, binding = info.peerCrypt >= 0, peerCrypt = info.peerCrypt.coerceAtLeast(0),
                ownEndpoint = info.own, via = "ed2k-server ${serverName(st)}",
            ),
        )
    }

    private fun onWake(st: ServerState, p: ByteArray) {
        val wake = parseWake(p) ?: return
        if (wake.requesterId != 0 && wake.requesterId == st.clientId) return // our own mapped port, reflected
        stats = stats.copy(wakes = stats.wakes + 1)
        if (!cryptCompatible(wake.crypt and 0x07)) return
        // as the target: 0x9F at 0, 0.5 and 1 s so the server learns our fresh port, punch at once,
        // and wait for the 0x61 (or, after a foreign wake, to be dialled)
        keepalive(st)
        timer.schedule({ keepalive(st) }, 500, TimeUnit.MILLISECONDS)
        timer.schedule({ keepalive(st) }, 1000, TimeUnit.MILLISECONDS)
        hand(
            NatRendezvous(
                peer = wake.peer, peerTcpPort = 0, peerHash = wake.hash, fileHash = null, dial = false, binding = false,
                peerCrypt = wake.crypt and 0x07, ownEndpoint = null,
                via = if (wake.requesterId == 0) Texts.get("ed2k.serverNatT.rappelAutreServeur", serverName(st)) else Texts.get("ed2k.serverNatT.reveil", serverName(st)),
            ),
        )
    }

    private fun onFail(st: ServerState, p: ByteArray) {
        if (p.size < 5) return
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val target = b.int
        val reason = b.get().toInt() and 0xFF
        st.pending.remove(target)
        stats = stats.copy(failures = stats.failures + 1)
        Journal.debug(TAG) { "Perçage vers l'ID basse $target refusé par ${serverName(st)} : ${failReason(reason)}" }
    }

    private fun hand(r: NatRendezvous) {
        val t = transport ?: return
        runCatching { t.punch(r) }.onFailure { Journal.w(TAG, "Perçage vers ${r.peer} impossible", it) }
    }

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
            1 -> Texts.get("ed2k.serverNatT.sourceHaute")
            2 -> Texts.get("ed2k.serverNatT.sourcePlusConnectee")
            3 -> Texts.get("ed2k.serverNatT.sessionSourceMorte")
            4 -> Texts.get("ed2k.serverNatT.sourcePortUdp")
            5 -> Texts.get("ed2k.serverNatT.deuxSessionsIpv")
            else -> "raison $r"
        }
    }
}
