package fr.lillite.partage.ed2k

import fr.lillite.partage.core.IndexPeer
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SharedIndex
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
) : ClientExtension {
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<ByteArray>>()
    private val ids = AtomicInteger((Math.random() * 1_000_000).toInt())
    private val pending = ConcurrentHashMap<String, MutableList<Pair<RawPacket, Int>>>()
    private val limit = SharedIndex.RateLimit(20)
    @Volatile var served = 0L
        private set

    /** A directory member as a peer for [fr.lillite.partage.core.RemoteIndexSource]. */
    fun peer(e: DirectoryEntry): IndexPeer = object : IndexPeer {
        override val id = e.userHash
        override suspend fun ask(request: ByteArray): ByteArray = this@IndexExchange.ask(e.host, e.port, request)
    }

    /** Sends a request and waits for its answer (the caller's timeout ends the wait). */
    suspend fun ask(host: String, port: Int, request: ByteArray): ByteArray {
        val id = ids.incrementAndGet()
        val d = CompletableDeferred<ByteArray>()
        waiting[id] = d
        try {
            toClient(host, port, packet(KIND_REQUEST, id, request), id)
            return d.await()
        } finally {
            waiting.remove(id)
        }
    }

    override fun onHelloDone(c: PeerConnection) {
        val ip = c.socketAddress()?.address?.hostAddress ?: return
        val list = pending.remove("$ip:${c.getEndpoint().port}") ?: return
        // A plain eMule client would not understand: drop what we meant to send.
        if (!partage(c)) { list.forEach { failFor(it.second) }; return }
        list.forEach { c.send(it.first) }
    }

    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) {
        if (protocol != EMULE || opcode != OP_SHAREDINDEX || payload.size < 5) return
        if (!partage(c)) return
        val kind = payload[0]
        val id = ByteBuffer.wrap(payload, 1, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        val body = payload.copyOfRange(5, payload.size)
        when (kind) {
            KIND_REQUEST -> {
                val who = c.remote().userHash.getValue().joinToString("") { "%02x".format(it) }
                val s = serve
                val answer = if (s == null || !limit.allow(who)) null else runCatching { s(body) }.getOrNull()
                if (answer == null) { c.send(packet(KIND_REFUSED, id, ByteArray(0))); return }
                served++
                c.send(packet(KIND_ANSWER, id, answer))
            }
            KIND_ANSWER -> if (body.size <= SharedIndex.MAX_ANSWER) waiting.remove(id)?.complete(body)
            KIND_REFUSED -> waiting.remove(id)?.completeExceptionally(IllegalStateException("index non partagé"))
        }
    }

    private fun partage(c: PeerConnection) = runCatching { c.remote().named.containsKey(Ed2kLinks.TAG_VERSION) }.getOrDefault(false)

    private fun failFor(id: Int) {
        waiting.remove(id)?.completeExceptionally(IllegalStateException("pas un client Partage P2P"))
    }

    private fun toClient(host: String, port: Int, packet: RawPacket, id: Int) {
        val s = session() ?: error("eMule n'est pas démarré")
        val addr = InetSocketAddress(host, port)
        val ip = addr.address?.hostAddress ?: error("Adresse introuvable : $host")
        s.post {
            val point = Endpoint.fromInet(addr)
            val live = s.findPeerConnection(point)?.takeIf { !it.isClosed && it.remote().handshake }
            if (live != null) { if (partage(live)) live.send(packet) else failFor(id); return@post }
            pending.getOrPut("$ip:$port") { ArrayList() }.add(packet to id)
            if (pending.size > 50) pending.keys.firstOrNull()?.let { k -> pending.remove(k)?.forEach { failFor(it.second) } }
            runCatching { s.connectForUpload(point) }.onFailure { Journal.d(TAG, "Connexion impossible à $ip:$port") }
        }
    }

    private fun packet(kind: Byte, id: Int, body: ByteArray): RawPacket {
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
    }
}
