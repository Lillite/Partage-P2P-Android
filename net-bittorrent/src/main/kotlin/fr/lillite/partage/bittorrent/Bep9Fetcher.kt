package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.dict
import fr.lillite.partage.bittorrent.i2p.long
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest

/**
 * RS-50: fetches the info dictionary of a torrent from one peer (BEP 9, ut_metadata over the
 * BEP 10 extension protocol), without creating a libtorrent torrent. Used by the DHT index only:
 * plain TCP, no encryption, so the engine falls back to libtorrent whenever the user asked for
 * forced encryption, a proxy, a bound interface or anonymous mode.
 *
 * Only what the standard asks: our handshake, our extension handshake, one request per piece.
 * The received dictionary is checked against the info-hash (SHA-1, or truncated SHA-256 for v2).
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

    /** Blocking: call it from an IO thread. [hash] is the 20-byte info-hash. */
    fun fetch(hash: ByteArray, host: String, port: Int): Result {
        require(hash.size == 20)
        val socket = Socket()
        return try {
            runCatching { socket.connect(InetSocketAddress(host, port), connectTimeoutMs) }.getOrElse { return Result.Failed(Failure.CONNECT) }
            socket.soTimeout = readTimeoutMs
            socket.tcpNoDelay = true
            Result.Ok(exchange(socket, hash))
        } catch (f: Fail) {
            Result.Failed(f.why)
        } catch (_: SocketTimeoutException) {
            Result.Failed(Failure.TIMEOUT)
        } catch (_: EOFException) {
            Result.Failed(Failure.PROTOCOL)
        } catch (_: java.io.IOException) {
            Result.Failed(Failure.PROTOCOL)
        } catch (_: Bencode.Malformed) {
            Result.Failed(Failure.PROTOCOL)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun exchange(socket: Socket, hash: ByteArray): ByteArray {
        val end = System.nanoTime() / 1_000_000 + totalTimeoutMs
        val out = socket.getOutputStream()
        val input = DataInputStream(socket.getInputStream().buffered())
        out.write(handshake(hash, peerId()))
        out.flush()
        val theirs = ByteArray(68)
        input.readFully(theirs)
        if (theirs[0].toInt() != 19 || String(theirs, 1, 19, Charsets.ISO_8859_1) != PROTOCOL) throw Fail(Failure.HANDSHAKE)
        if (!theirs.copyOfRange(28, 48).contentEquals(hash)) throw Fail(Failure.HANDSHAKE)
        if (theirs[25].toInt() and 0x10 == 0) throw Fail(Failure.NO_EXTENSION)
        sendExtended(out, 0, Bencode.encode(mapOf("m" to mapOf("ut_metadata" to OUR_UT_METADATA))))

        var theirId = -1
        var pieces: Array<ByteArray?> = emptyArray()
        var size = 0
        while (true) {
            if (System.nanoTime() / 1_000_000 > end) throw Fail(Failure.TIMEOUT)
            val len = input.readInt()
            if (len == 0) continue // keep-alive
            if (len < 0 || len > MAX_MESSAGE) throw Fail(Failure.PROTOCOL)
            val id = input.readUnsignedByte()
            val body = ByteArray(len - 1).also { input.readFully(it) }
            if (id != EXTENDED || body.isEmpty()) continue // bitfield, have, unchoke…: not needed
            val ext = body[0].toInt() and 0xff
            val payload = body.copyOfRange(1, body.size)
            if (ext == 0) {
                if (theirId >= 0) continue
                @Suppress("UNCHECKED_CAST")
                val hs = Bencode.decodePrefix(payload).first as? Map<String, Any> ?: throw Fail(Failure.PROTOCOL)
                theirId = hs.dict("m")?.long("ut_metadata")?.toInt()?.takeIf { it in 1..255 } ?: throw Fail(Failure.NO_METADATA)
                size = hs.long("metadata_size")?.takeIf { it > 0 }?.let { if (it > maxMetadata) throw Fail(Failure.TOO_BIG) else it.toInt() }
                    ?: throw Fail(Failure.NO_METADATA)
                pieces = arrayOfNulls((size + PIECE - 1) / PIECE)
                for (i in pieces.indices) sendExtended(out, theirId, Bencode.encode(mapOf("msg_type" to 0, "piece" to i)))
            } else if (ext == OUR_UT_METADATA && pieces.isNotEmpty()) {
                val (head, at) = Bencode.decodePrefix(payload)
                @Suppress("UNCHECKED_CAST")
                val m = head as? Map<String, Any> ?: throw Fail(Failure.PROTOCOL)
                when (m.long("msg_type")) {
                    1L -> {
                        val i = m.long("piece")?.toInt()?.takeIf { it in pieces.indices } ?: throw Fail(Failure.PROTOCOL)
                        val data = payload.copyOfRange(at, payload.size)
                        val want = if (i == pieces.size - 1) size - i * PIECE else PIECE
                        if (data.size != want) throw Fail(Failure.PROTOCOL)
                        pieces[i] = data
                        if (pieces.all { it != null }) return verified(hash, pieces)
                    }
                    2L -> throw Fail(Failure.REJECTED)
                }
            }
        }
    }

    private fun verified(hash: ByteArray, pieces: Array<ByteArray?>): ByteArray {
        val info = java.io.ByteArrayOutputStream().also { o -> pieces.forEach { o.write(it!!) } }.toByteArray()
        if (!matches(hash, info)) throw Fail(Failure.BAD_HASH)
        return info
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
        /** Info dictionaries above 8 MiB are refused (the largest real ones are a few MiB). */
        const val MAX_METADATA = 8 * 1024 * 1024
        /** A bitfield of a huge torrent or one metadata piece fits; anything larger is not BitTorrent. */
        private const val MAX_MESSAGE = 1 shl 20

        fun handshake(hash: ByteArray, peerId: ByteArray): ByteArray {
            val reserved = ByteArray(8).also { it[5] = 0x10 } // BEP 10 extension protocol
            return byteArrayOf(19) + PROTOCOL.toByteArray(Charsets.ISO_8859_1) + reserved + hash + peerId
        }

        /** The info dictionary belongs to [hash]: SHA-1 (v1, hybrid) or the first 20 bytes of SHA-256 (v2 as sampled). */
        fun matches(hash: ByteArray, info: ByteArray): Boolean =
            MessageDigest.getInstance("SHA-1").digest(info).contentEquals(hash) ||
                MessageDigest.getInstance("SHA-256").digest(info).copyOf(20).contentEquals(hash)
    }
}
