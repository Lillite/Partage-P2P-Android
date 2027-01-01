package fr.lillite.partage.ed2k

import fr.lillite.partage.core.IndexPeer
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SharedIndex
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.CompletableDeferred
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.Session
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.RawPacket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Transport of the shared DHT indexes between users of the app (core [SharedIndex]): one private
 * eMule-protocol opcode, never sent to nor answered for a client that is not Partage P2P (its
 * Hello carries [Ed2kLinks.TAG_VERSION]). Payload: kind (1 request, 2 answer, 3 refused),
 * request id (u32 LE), then the core message.
 *
 * Serving is opt-in ([serve] null = refused); each peer may ask 20 times a minute.
 */
class IndexExchange(
    private val session: () -> Session?,
    /** Answers a request from our own index; null when we do not share it. */
    @Volatile var serve: ((ByteArray) -> ByteArray?)? = null,
    /** RS-143: answers a page of the public part of our eMule index; null when we do not share it. */
    @Volatile var serveEd2k: ((ByteArray) -> ByteArray?)? = null,
) : ClientExtension {
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<ByteArray>>()
    private val ids = AtomicInteger((Math.random() * 1_000_000).toInt())
    private val pending = ConcurrentHashMap<String, MutableList<Pair<RawPacket, Int>>>()

    /** Requests written on a connection and not answered yet: they fail if it closes (#121). */
    private val sentOn = ConcurrentHashMap<Int, PeerConnection>()

    /** Our outgoing connection opened for the requests of [pending] (key "ip:port"). */
    private val opening = ConcurrentHashMap<String, PeerConnection>()

    private val limit = SharedIndex.RateLimit(20)

    /**
     * RS-143: pages of the eMule index, counted apart (a member receiving the index asks 20 a
     * minute): per member, per address (a member may change its user hash) and for everyone.
     */
    private val ed2kLimit = SharedIndex.RateLimit(ED2K_PER_MINUTE)
    private val ed2kAll = SharedIndex.RateLimit(ED2K_ALL_PER_MINUTE)

    /** RS-143: where the pages of the eMule index are read: one at a time, off the session thread, a few waiting at most. */
    private val worker = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue(ED2K_WAITING),
    ) { r -> Thread(r, "eMule index partagé").apply { isDaemon = true } }
    @Volatile var served = 0L
        private set

    /** A directory member as a peer for [fr.lillite.partage.core.RemoteIndexSource]. */
    fun peer(e: DirectoryEntry): IndexPeer = object : IndexPeer {
        override val id = e.userHash
        override suspend fun ask(request: ByteArray): ByteArray = this@IndexExchange.ask(e.host, e.port, request)
    }

    /**
     * Sends a request and waits for its answer (the caller's timeout ends the wait); [kind]
     * [KIND_ED2K_REQUEST] asks for a page of the member's public eMule index (RS-143).
     */
    suspend fun ask(host: String, port: Int, request: ByteArray, kind: Byte = KIND_REQUEST): ByteArray {
        val id = ids.incrementAndGet()
        val d = CompletableDeferred<ByteArray>()
        waiting[id] = d
        try {
            toClient(host, port, packet(kind, id, request), id)
            return d.await()
        } finally {
            // ended (answer, failure or the caller's timeout): nothing of it stays queued (#121).
            // On the session thread, after the job of toClient, like every use of pending.
            waiting.remove(id)
            val s = session()
            if (s == null) { sentOn.remove(id); forget(id) } else s.post { sentOn.remove(id); forget(id) }
        }
    }

    override fun onHelloDone(c: PeerConnection) {
        val ip = c.socketAddress()?.address?.hostAddress ?: return
        val key = "$ip:${c.getEndpoint().port}"
        opening.remove(key)
        val list = pending.remove(key) ?: return
        // A plain eMule client would not understand: drop what we meant to send.
        if (!Ed2kLinks.isPartage(c)) { list.forEach { failFor(it.second) }; return }
        list.forEach { (p, id) -> sentOn[id] = c; c.send(p) }
    }

    /**
     * A connection closes (#121): the requests sent on it get no answer any more, and those
     * waiting for it to open (connection refused or cut before the Hello) cannot leave.
     */
    override fun onDisconnect(c: PeerConnection) {
        sentOn.filterValues { it === c }.keys.forEach { id ->
            sentOn.remove(id, c)
            fail(id, Texts.get("ed2k.indexExchange.connexionCoupeeAvant"))
        }
        if (c.remote().handshake || !c.hasEndpoint()) return
        val point = c.getEndpoint()
        val ip = runCatching { point.toInetSocketAddress().address.hostAddress }.getOrNull() ?: return
        val key = "$ip:${point.port}"
        // only our own connection: an incoming one closed before its Hello says nothing of it
        if (!opening.remove(key, c)) return
        pending.remove(key)?.forEach { fail(it.second, Texts.get("ed2k.indexExchange.clientInjoignable")) }
    }

    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) {
        if (protocol != EMULE || opcode != OP_SHAREDINDEX || payload.size < 5) return
        if (!Ed2kLinks.isPartage(c)) return
        val kind = payload[0]
        val id = ByteBuffer.wrap(payload, 1, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        val body = payload.copyOfRange(5, payload.size)
        when (kind) {
            KIND_REQUEST -> answer(c, id, body, ed2k = false)
            KIND_ED2K_REQUEST -> answer(c, id, body, ed2k = true)
            KIND_ANSWER, KIND_ED2K_ANSWER -> if (body.size <= SharedIndex.MAX_ANSWER) waiting.remove(id)?.complete(body)
            KIND_REFUSED -> waiting.remove(id)?.completeExceptionally(IllegalStateException(Texts.get("ed2k.indexExchange.indexNonPartage")))
        }
    }

    /**
     * Answers a request ([ed2k]: a page of the eMule index, RS-143) or refuses it. A page of the
     * eMule index reads the base on disk: it is made on [worker], never on the session thread, and
     * sent from the session thread once ready.
     */
    private fun answer(c: PeerConnection, id: Int, body: ByteArray, ed2k: Boolean) {
        val who = c.remote().userHash.getValue().joinToString("") { "%02x".format(it) }
        val s = if (ed2k) serveEd2k else serve
        val allowed = if (ed2k) ed2kAllowed(c, who) else limit.allow(who)
        if (s == null || !allowed) { c.send(packet(KIND_REFUSED, id, ByteArray(0))); return }
        val reply = { a: ByteArray? ->
            if (a == null) c.send(packet(KIND_REFUSED, id, ByteArray(0))) else { served++; c.send(packet(if (ed2k) KIND_ED2K_ANSWER else KIND_ANSWER, id, a)) }
        }
        if (!ed2k) { reply(runCatching { s(body) }.getOrNull()); return }
        val session = session() ?: return
        // too many pages waiting: refused, never queued without end
        val queued = runCatching {
            worker.execute {
                val a = runCatching { s(body) }.getOrNull()
                session.post { if (!c.isClosed) reply(a) }
            }
        }
        if (queued.isFailure) c.send(packet(KIND_REFUSED, id, ByteArray(0)))
    }

    /** RS-143: a page for this member, from this address, within what everyone may ask. */
    private val ed2kAllowed = { c: PeerConnection, who: String ->
        val ip = c.socketAddress()?.address?.hostAddress
        if (ip == null) false else ed2kLimit.allow(who) && ed2kLimit.allow("ip:$ip") && ed2kAll.allow("*")
    }

    private fun failFor(id: Int) = fail(id, Texts.get("ed2k.indexExchange.clientPartage"))

    private fun fail(id: Int, reason: String) {
        waiting.remove(id)?.completeExceptionally(IllegalStateException(reason))
    }

    /** Takes [id] out of the requests waiting for a connection (session thread). */
    private fun forget(id: Int) {
        pending.values.forEach { l -> l.removeAll { it.second == id } }
        val empty = pending.filterValues { it.isEmpty() }.keys
        empty.forEach { pending.remove(it); opening.remove(it) }
    }

    private fun toClient(host: String, port: Int, packet: RawPacket, id: Int) {
        val s = session() ?: error(Texts.get("ed2k.indexExchange.emuleDemarre"))
        val addr = InetSocketAddress(host, port)
        val ip = addr.address?.hostAddress ?: error("Adresse introuvable : $host")
        s.post {
            val point = Endpoint.fromInet(addr)
            val live = s.findPeerConnection(point)?.takeIf { !it.isClosed && it.remote().handshake }
            if (live != null) {
                if (Ed2kLinks.isPartage(live)) { sentOn[id] = live; live.send(packet) } else failFor(id)
                return@post
            }
            if (!waiting.containsKey(id)) return@post // the caller gave up before this job ran
            pending.getOrPut("$ip:$port") { ArrayList() }.add(packet to id)
            if (pending.size > 50) pending.keys.firstOrNull()?.let { k -> opening.remove(k); pending.remove(k)?.forEach { failFor(it.second) } }
            // the connection cannot even start: the request fails now, with the reason (#121)
            val started = runCatching { s.connectForUpload(point) }
                .onFailure { e -> Journal.d(TAG, "Connexion impossible à $ip:$port : ${e.message}") }
            val conn = s.findPeerConnection(point)
            if (conn == null) {
                // refused at once, blocked address or no connection made: no waiting (#121)
                val why = if (started.isFailure) Texts.get("ed2k.indexExchange.connexionImpossible", ip, port) else Texts.get("ed2k.indexExchange.clientInjoignableBloque", ip, port)
                pending.remove("$ip:$port")?.forEach { fail(it.second, why) }
            } else if (!conn.remote().handshake) {
                opening.putIfAbsent("$ip:$port", conn)
            }
        }
    }

    internal fun packet(kind: Byte, id: Int, body: ByteArray): RawPacket {
        val b = ByteBuffer.allocate(5 + body.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put(kind).putInt(id).put(body)
        return RawPacket(EMULE, OP_SHAREDINDEX, b.array())
    }

    companion object {
        private const val TAG = "eMule index"
        const val EMULE = 0xC5.toByte()
        /** Free in eMule 0.50 and aMule 2.3.3 (their opcodes stop at 0xA6). */
        const val OP_SHAREDINDEX = 0xE7.toByte()
        const val KIND_REQUEST: Byte = 1
        const val KIND_ANSWER: Byte = 2
        const val KIND_REFUSED: Byte = 3

        /** RS-143: a page of the public eMule index (a cursor), and its answer. */
        const val KIND_ED2K_REQUEST: Byte = 4
        const val KIND_ED2K_ANSWER: Byte = 5

        /** RS-143: pages of the eMule index one member (and one address) may ask a minute, all members together, and waiting at most. */
        const val ED2K_PER_MINUTE = 30
        const val ED2K_ALL_PER_MINUTE = 90
        const val ED2K_WAITING = 8
    }
}
