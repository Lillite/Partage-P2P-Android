package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.dict
import fr.lillite.partage.bittorrent.i2p.long
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * RS-50: fetches the info dictionary of a torrent from one peer (BEP 9, ut_metadata over the
 * BEP 10 extension protocol), without creating a libtorrent torrent. Used by the DHT index only:
 * plain TCP, no encryption, so the engine falls back to libtorrent whenever the user asked for
 * forced encryption, a proxy, a bound interface or anonymous mode.
 *
 * Only what the standard asks: our handshake, our extension handshake, one request per piece.
 * The received dictionary is checked against the info-hash (SHA-1, or truncated SHA-256 for v2).
 * A peer never holds a thread longer than [totalTimeoutMs]: a watchdog closes the socket then.
 */
class Bep9Fetcher(
    private val peerIdPrefix: String = "-LT2130-",
    private val connectTimeoutMs: Int = 4_000,
    private val readTimeoutMs: Int = 6_000,
    private val totalTimeoutMs: Long = 12_000,
    private val maxMetadata: Int = MAX_METADATA,
) {
    /** Why a fetch failed, counted by the index funnel (RS-49). */
    enum class Failure { CONNECT, HANDSHAKE, NO_EXTENSION, NO_METADATA, REJECTED, TOO_BIG, BAD_HASH, TIMEOUT, PROTOCOL }

    sealed class Result {
        class Ok(val info: ByteArray) : Result()
        class Failed(val why: Failure) : Result()
    }

    private class Fail(val why: Failure) : Exception(why.name)

    private fun fail(why: Failure): Nothing = throw Fail(why)

    /**
     * Blocking: call it from an IO thread. [hash] is the 20-byte info-hash. [sockets] receives the
     * socket while it is open, so the caller can close it early (another peer already answered).
     */
    fun fetch(hash: ByteArray, host: String, port: Int, sockets: MutableSet<Socket>? = null): Result {
        require(hash.size == 20)
        if (fr.lillite.partage.core.net.NetGuard.why() != null) return Result.Failed(Failure.CONNECT)
        val socket = Socket()
        sockets?.add(socket)
        val watchdog = WATCHDOG.schedule({ runCatching { socket.close() } }, totalTimeoutMs, TimeUnit.MILLISECONDS)
        return try {
            if (runCatching { socket.connect(InetSocketAddress(host, port), connectTimeoutMs) }.isFailure) return Result.Failed(Failure.CONNECT)
            socket.soTimeout = readTimeoutMs
            socket.tcpNoDelay = true
            // Closed by the watchdog, reset, malformed bencoding, absurd lengths: never more than a failure.
            runCatching<Result> { Result.Ok(Exchange(socket, hash).run()) }.getOrElse { Result.Failed(failureOf(it, watchdog.isDone)) }
        } finally {
            watchdog.cancel(false)
            runCatching { socket.close() }
            sockets?.remove(socket)
        }
    }

    private fun failureOf(e: Throwable, timedOut: Boolean): Failure = when {
        e is Fail -> e.why
        e is SocketTimeoutException || timedOut -> Failure.TIMEOUT
        else -> Failure.PROTOCOL
    }

    /** One conversation with one peer. */
    private inner class Exchange(socket: Socket, private val hash: ByteArray) {
        private val out = socket.getOutputStream()
        private val input = DataInputStream(socket.getInputStream().buffered())
        private var theirId = -1
        private var size = 0
        private var pieces: Array<ByteArray?> = emptyArray()

        fun run(): ByteArray {
            out.write(handshake(hash, peerId()))
            out.flush()
            readHandshake()
            sendExtended(out, 0, Bencode.encode(mapOf("m" to mapOf("ut_metadata" to OUR_UT_METADATA))))
            var info: ByteArray? = null
            while (info == null) {
                val (ext, payload) = nextExtended()
                info = if (ext == 0) onHandshake(payload) else if (ext == OUR_UT_METADATA) onData(payload) else null
            }
            return info
        }

        private fun readHandshake() {
            val theirs = ByteArray(68)
            input.readFully(theirs)
            val sameProtocol = theirs[0].toInt() == 19 && String(theirs, 1, 19, Charsets.ISO_8859_1) == PROTOCOL
            if (!sameProtocol || !theirs.copyOfRange(28, 48).contentEquals(hash)) fail(Failure.HANDSHAKE)
            if (theirs[25].toInt() and 0x10 == 0) fail(Failure.NO_EXTENSION)
        }

        /** The next extended message; keep-alives and the other messages are skipped without being kept. */
        private fun nextExtended(): Pair<Int, ByteArray> {
            while (true) {
                val len = input.readInt()
                if (len < 0 || len > MAX_MESSAGE) fail(Failure.PROTOCOL)
                val id = if (len == 0) -1 else input.readUnsignedByte()
                if (id == EXTENDED && len >= 2) {
                    if (len > MAX_EXTENDED) fail(Failure.PROTOCOL)
                    val ext = input.readUnsignedByte()
                    return ext to ByteArray(len - 2).also { input.readFully(it) }
                }
                if (len > 1) skip(len - 1)
            }
        }

        /** Skips [n] bytes (skipBytes may skip fewer: a byte read tells the end of the stream). */
        private fun skip(n: Int) {
            var left = n
            while (left > 0) {
                val s = input.skipBytes(left)
                left -= if (s > 0) s else { input.readByte(); 1 }
            }
        }

        /** Their extension handshake: their ut_metadata number and the size; then every piece is asked. */
        private fun onHandshake(payload: ByteArray): ByteArray? {
            if (theirId >= 0) return null
            @Suppress("UNCHECKED_CAST")
            val hs = Bencode.decodePrefix(payload).first as? Map<String, Any> ?: fail(Failure.PROTOCOL)
            theirId = hs.dict("m")?.long("ut_metadata")?.toInt()?.takeIf { it in 1..255 } ?: fail(Failure.NO_METADATA)
            val announced = hs.long("metadata_size") ?: 0L
            if (announced <= 0) fail(Failure.NO_METADATA)
            if (announced > maxMetadata) fail(Failure.TOO_BIG)
            size = announced.toInt()
            pieces = arrayOfNulls((size + PIECE - 1) / PIECE)
            for (i in pieces.indices) sendExtended(out, theirId, Bencode.encode(mapOf("msg_type" to 0, "piece" to i)))
            return null
        }

        /** A piece (msg_type 1), a refusal (2) or anything else; the whole dictionary once complete. */
        private fun onData(payload: ByteArray): ByteArray? {
            if (pieces.isEmpty()) return null
            val (head, at) = Bencode.decodePrefix(payload)
            @Suppress("UNCHECKED_CAST")
            val m = head as? Map<String, Any> ?: fail(Failure.PROTOCOL)
            return when (m.long("msg_type")) {
                1L -> onPiece(m.long("piece"), payload.copyOfRange(at, payload.size))
                2L -> fail(Failure.REJECTED)
                else -> null
            }
        }

        private fun onPiece(index: Long?, data: ByteArray): ByteArray? {
            val i = index?.toInt()?.takeIf { it in pieces.indices } ?: fail(Failure.PROTOCOL)
            val want = if (i == pieces.size - 1) size - i * PIECE else PIECE
            if (data.size != want) fail(Failure.PROTOCOL)
            pieces[i] = data
            if (pieces.any { it == null }) return null
            val info = java.io.ByteArrayOutputStream(size).also { o -> pieces.forEach { o.write(it!!) } }.toByteArray()
            if (!matches(hash, info)) fail(Failure.BAD_HASH)
            return info
        }
    }

    private fun sendExtended(out: OutputStream, ext: Int, payload: ByteArray) {
        val len = 2 + payload.size
        out.write(byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte(), EXTENDED.toByte(), ext.toByte()))
        out.write(payload)
        out.flush()
    }

    private fun peerId(): ByteArray {
        val prefix = peerIdPrefix.toByteArray(Charsets.ISO_8859_1).take(8)
        val rnd = ByteArray(20 - prefix.size).also { java.security.SecureRandom().nextBytes(it) }
        return prefix.toByteArray() + rnd
    }

    companion object {
        const val PROTOCOL = "BitTorrent protocol"
        const val PIECE = 16 * 1024
        const val EXTENDED = 20
        const val OUR_UT_METADATA = 3

        /** Info dictionaries above 4 MiB are refused (the largest real ones are a few hundred KiB to 2 MiB). */
        const val MAX_METADATA = 4 * 1024 * 1024

        /** A bitfield of a huge torrent fits (it is skipped, never kept); anything larger is not BitTorrent. */
        private const val MAX_MESSAGE = 1 shl 20

        /** An extended message holds one 16 KiB piece and a small dictionary. */
        private const val MAX_EXTENDED = 64 * 1024

        /** Closes a socket whose peer took longer than the total time, whatever it was waiting for. */
        private val WATCHDOG = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "bep9-delais").apply { isDaemon = true } }

        fun handshake(hash: ByteArray, peerId: ByteArray): ByteArray {
            val reserved = ByteArray(8).also { it[5] = 0x10 } // BEP 10 extension protocol
            return byteArrayOf(19) + PROTOCOL.toByteArray(Charsets.ISO_8859_1) + reserved + hash + peerId
        }

        /** The info dictionary belongs to [hash]: SHA-1 (v1, hybrid) or the first 20 bytes of SHA-256 (v2 as sampled). */
        fun matches(hash: ByteArray, info: ByteArray): Boolean =
            MessageDigest.getInstance("SHA-1").digest(info).contentEquals(hash) ||
                MessageDigest.getInstance("SHA-256").digest(info).copyOf(20).contentEquals(hash)

        /**
         * Only public addresses are asked: a DHT node could give the phone itself, the home network,
         * link-local or multicast addresses to make us probe them.
         */
        fun isPublic(host: String): Boolean = runCatching {
            val a = java.net.InetAddress.getByName(host)
            val local = a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress
            // IPv6 unique local addresses (fc00::/7) are private too.
            !local && !(a is java.net.Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc)
        }.getOrDefault(false)
    }
}
