package fr.lillite.partage.bittorrent.social

import fr.lillite.partage.bittorrent.mutable.Bep44
import java.nio.ByteBuffer
import java.security.MessageDigest

/** A review of a torrent: 1 to 5 stars and a text, signed by its author's ed25519 key. */
data class TorrentReview(
    /** Info hash (v1, or the truncated v2 hash) of the torrent reviewed, hex. */
    val torrentKey: String,
    val stars: Int,
    val text: String,
    /** When it was written, epoch seconds. */
    val time: Long,
    /** The author's public key, hex: one review per author and torrent, the latest wins. */
    val author: String,
)

/**
 * LF-13, spec PP-09: the review record, the same bytes on every network that carries it (DHT Vuze,
 * BEP 44 item, Kad). Layout: version (1 byte, 1), stars (1), time (u32 BE, seconds), author's public
 * key (32), text length (u16 BE) and text (UTF-8), then the ed25519 signature (64) of
 * « partage-avis » + torrent key (20 bytes) + every byte before the signature.
 */
object ReviewCodec {
    const val VERSION = 1
    const val MAX_TEXT_CHARS = 400

    /** Largest record: the 512 bytes of a DHT Vuze value. */
    const val MAX_RECORD = 512
    private const val HEAD = 1 + 1 + 4 + Bep44.PUBLIC_KEY_SIZE + 2

    /** Bytes of text the record has room for. */
    const val MAX_TEXT_BYTES = MAX_RECORD - HEAD - Bep44.SIGNATURE_SIZE
    private const val TORRENT_KEY_SIZE = 20
    private val TAG = "partage-avis".toByteArray(Charsets.US_ASCII)

    /** The key of the reviews of [torrentKey] (20 bytes): « torrent key + partage-avis », whose SHA-1 is the DHT target. */
    fun dhtKey(torrentKey: ByteArray): ByteArray = torrentKey + TAG

    /** SHA-1(torrent key + « partage-avis »): where the reviews of a torrent are stored. */
    fun target(torrentKey: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(dhtKey(torrentKey))

    /** The text cut to what a record holds: [MAX_TEXT_CHARS] characters and [MAX_TEXT_BYTES] bytes, whole characters. */
    fun fit(text: String): String {
        var t = text.replace(CONTROL, " ").trim()
        if (t.codePointCount(0, t.length) > MAX_TEXT_CHARS) t = t.substring(0, t.offsetByCodePoints(0, MAX_TEXT_CHARS))
        while (t.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) {
            t = t.substring(0, t.offsetByCodePoints(0, t.codePointCount(0, t.length) - 1))
        }
        return t
    }

    /** The record of a review; [sign] signs the buffer with the author's secret key. */
    fun encode(torrentKey: ByteArray, stars: Int, text: String, time: Long, author: ByteArray, sign: (ByteArray) -> ByteArray): ByteArray {
        require(torrentKey.size == TORRENT_KEY_SIZE && author.size == Bep44.PUBLIC_KEY_SIZE)
        require(stars in 1..5) { "1 à 5 étoiles" }
        val body = fit(text).toByteArray(Charsets.UTF_8)
        val head = ByteBuffer.allocate(HEAD + body.size).put(VERSION.toByte()).put(stars.toByte()).putInt(time.toInt())
            .put(author).putShort(body.size.toShort()).put(body).array()
        val sig = sign(TAG + torrentKey + head)
        require(sig.size == Bep44.SIGNATURE_SIZE)
        return head + sig
    }

    /** The review in [record] when it is well formed for [torrentKey] and its signature is right; null otherwise. */
    fun decode(
        torrentKey: ByteArray,
        record: ByteArray,
        verify: (sig: ByteArray, message: ByteArray, publicKey: ByteArray) -> Boolean,
        now: Long = System.currentTimeMillis() / 1000,
    ): TorrentReview? {
        if (record.size < HEAD + Bep44.SIGNATURE_SIZE || record.size > MAX_RECORD) return null
        val b = ByteBuffer.wrap(record)
        val version = b.get().toInt()
        val stars = b.get().toInt()
        val time = b.int.toLong() and 0xffffffffL
        val author = ByteArray(Bep44.PUBLIC_KEY_SIZE).also { b.get(it) }
        val n = b.short.toInt() and 0xffff
        // a date in the future would keep an old review on top: refused beyond a day ahead (clocks differ)
        val shaped = version == VERSION && stars in 1..5 && record.size == HEAD + n + Bep44.SIGNATURE_SIZE
        if (!shaped || time > now + FUTURE_S) return null
        val body = ByteArray(n).also { b.get(it) }
        val sig = ByteArray(Bep44.SIGNATURE_SIZE).also { b.get(it) }
        val signed = TAG + torrentKey + record.copyOfRange(0, HEAD + n)
        val text = String(body, Charsets.UTF_8).replace(CONTROL, " ")
        val ok = text.codePointCount(0, text.length) <= MAX_TEXT_CHARS && runCatching { verify(sig, signed, author) }.getOrDefault(false)
        return if (ok) TorrentReview(Bep44.hex(torrentKey), stars, text, time, Bep44.hex(author)) else null
    }

    /** The stars and text of a record of the user's own (kept here, its signature already known good), to change it. */
    fun mineOf(record: ByteArray): Pair<Int, String>? {
        if (record.size < HEAD + Bep44.SIGNATURE_SIZE) return null
        val n = ((record[HEAD - 2].toInt() and 0xff) shl 8) or (record[HEAD - 1].toInt() and 0xff)
        if (record.size != HEAD + n + Bep44.SIGNATURE_SIZE) return null
        return record[1].toInt() to String(record, HEAD, n, Charsets.UTF_8)
    }

    /** The reviews kept: one per author (the latest), the unwanted ones left out, newest first. */
    fun keep(reviews: List<TorrentReview>, unwanted: (String) -> Boolean): List<TorrentReview> =
        reviews.groupBy { it.author }.map { (_, l) -> l.maxBy { it.time } }.filterNot { unwanted(it.text) }.sortedByDescending { it.time }

    private const val FUTURE_S = 86_400L

    private val CONTROL = Regex("[\\p{Cntrl}&&[^\\n]]")
}
