package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * UDP trackers over I2P (https://geti2p.net/spec/proposals/160-udp-trackers, implemented by
 * zzzot and opentracker-i2p). libtorrent fails such trackers at once (it has no datagram
 * sessions): this client announces to them through the SAM subsessions of patch 0004.
 *
 * Connect requests are repliable Datagram2, announces Datagram3; every reply is a raw datagram
 * on our tracker port, matched by its transaction ID. The I2CP from-port of the announce must
 * equal the port field of the request.
 */
class I2pUdpTracker(
    private val link: Link,
    private val fromPort: Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun interface Link {
        /** [datagram]: 2 = Datagram2 (connect), 3 = Datagram3 (announce). */
        fun send(datagram: Int, dest: String, toPort: Int, payload: ByteArray)
    }

    enum class Event(val code: Int) { NONE(0), COMPLETED(1), STARTED(2), STOPPED(3) }

    data class Request(
        val infoHash: ByteArray,
        val peerId: ByteArray,
        val downloaded: Long,
        val left: Long,
        val uploaded: Long,
        val event: Event,
    )

    sealed interface Result {
        /** [peers]: 32-byte destination hashes. */
        data class Peers(val interval: Int, val leechers: Int, val seeders: Int, val peers: List<ByteArray>) : Result
        data class Error(val message: String) : Result
        data object Timeout : Result
    }

    private class Conn(val id: Long, val until: Long)

    private val random = SecureRandom()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<ByteArray>>()
    private val connections = ConcurrentHashMap<String, Conn>()

    /** A raw datagram that arrived on the tracker port (signed datagrams are not for us). */
    fun onRaw(b: ByteArray) {
        if (b.size < 8) return
        val bb = ByteBuffer.wrap(b)
        val action = bb.int
        if (action !in 0..3) return
        pending.remove(bb.int)?.complete(b)
    }

    /** Announces once; tries again after 15, 30 and 60 s without an answer (I2P round trips are slow). */
    suspend fun announce(host: String, port: Int, r: Request, waits: List<Long> = WAITS): Result {
        require(r.infoHash.size == 20 && r.peerId.size == 20)
        for ((n, wait) in waits.withIndex()) {
            val cid = when (val c = connect(host, port, wait)) {
                null -> continue
                is Connected -> c.id
                is Refused -> return c.error
            }
            val tid = random.nextInt()
            val p = ByteBuffer.allocate(98)
                .putLong(cid).putInt(1).putInt(tid)
                .put(r.infoHash).put(r.peerId)
                .putLong(r.downloaded).putLong(r.left).putLong(r.uploaded)
                .putInt(r.event.code)
                .putInt(0) // IP: ignored over I2P
                .putInt(0) // key: ignored
                .putInt(-1) // num_want: tracker default
                .putShort(fromPort.toShort())
                .array()
            val reply = exchange(3, host, port, tid, p, wait)
            if (reply == null) {
                // the connection ID may be gone: ask a new one on the next try
                if (n > 0) connections.remove(key(host, port))
                continue
            }
            return parseAnnounce(reply)
        }
        return Result.Timeout
    }

    private sealed interface ConnResult
    private class Connected(val id: Long) : ConnResult
    private class Refused(val error: Result.Error) : ConnResult

    private suspend fun connect(host: String, port: Int, wait: Long): ConnResult? {
        val k = key(host, port)
        connections[k]?.takeIf { it.until > clock() }?.let { return Connected(it.id) }
        val tid = random.nextInt()
        val p = ByteBuffer.allocate(16).putLong(PROTOCOL_ID).putInt(0).putInt(tid).array()
        val reply = exchange(2, host, port, tid, p, wait) ?: return null
        val bb = ByteBuffer.wrap(reply)
        return when (bb.int) {
            0 -> {
                if (reply.size < 16) return null
                bb.int
                val id = bb.long
                val life = if (reply.size >= 18) (bb.short.toInt() and 0xFFFF).coerceIn(60, 65_535) else 60
                // keep a margin: the request travels for seconds
                connections[k] = Conn(id, clock() + (life - 10) * 1000L)
                Connected(id)
            }
            3 -> Refused(error(reply))
            else -> null
        }
    }

    private suspend fun exchange(datagram: Int, host: String, port: Int, tid: Int, payload: ByteArray, wait: Long): ByteArray? {
        val d = CompletableDeferred<ByteArray>()
        pending[tid] = d
        return try {
            link.send(datagram, host, port, payload)
            withTimeoutOrNull(wait) { d.await() }
        } finally {
            pending.remove(tid)
        }
    }

    companion object {
        const val PROTOCOL_ID = 0x41727101980L
        const val DEFAULT_PORT = 6969
        val WAITS = listOf(15_000L, 30_000L, 60_000L)

        private fun key(host: String, port: Int) = "${host.lowercase()}:$port"

        fun parseAnnounce(b: ByteArray): Result {
            val bb = ByteBuffer.wrap(b)
            return when (bb.int) {
                1 -> {
                    if (b.size < 20) return Result.Error(Texts.get("bt.i2pUdpTracker.reponseTronquee"))
                    bb.int
                    val interval = bb.int
                    val leechers = bb.int
                    val seeders = bb.int
                    val peers = ArrayList<ByteArray>()
                    while (bb.remaining() >= 32) {
                        val h = ByteArray(32).also { bb.get(it) }
                        if (h.all { it == 0.toByte() }) break
                        peers += h
                    }
                    Result.Peers(interval, leechers, seeders, peers)
                }
                3 -> error(b)
                else -> Result.Error(Texts.get("bt.i2pUdpTracker.reponseInattendue"))
            }
        }

        private fun error(b: ByteArray): Result.Error =
            Result.Error(if (b.size > 8) String(b, 8, b.size - 8, Charsets.UTF_8).trim() else Texts.get("bt.i2pUdpTracker.erreurTracker"))

        /** host and port of a udp://host.i2p[:port]/ URL, or null when it is not an I2P UDP tracker. */
        fun parseUrl(url: String): Pair<String, Int>? {
            if (!url.startsWith("udp://", ignoreCase = true)) return null
            val hostPort = url.substring(6).substringBefore('/').substringBefore('?')
            val host = hostPort.substringBefore(':').lowercase()
            if (!host.endsWith(".i2p") || host.length <= 4) return null
            val port = if (':' in hostPort) hostPort.substringAfter(':').toIntOrNull() ?: return null else DEFAULT_PORT
            if (port !in 1..65_535) return null
            return host to port
        }

        /**
         * I2P hosts that also have an HTTP tracker in the list. The spec forbids announcing to both:
         * libtorrent already announces over HTTP, so the UDP one is left out.
         */
        fun httpHosts(urls: List<String>): Set<String> = urls.mapNotNull { u ->
            if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return@mapNotNull null
            u.substringAfter("://").substringBefore('/').substringBefore(':').lowercase().takeIf { it.endsWith(".i2p") }
        }.toSet()
    }
}
