package fr.lillite.partage.tribler

/**
 * LH-3: a torrent as Tribler's network passes it (database/serialization.py, type 300 «
 * REGULAR_TORRENT »), signed by whoever published it. Unsigned entries (key and signature all zeros)
 * are what Tribler makes for torrents it only heard of; both are taken, a false signature never.
 */
data class TorrentMetadata(
    val publicKey: ByteArray,
    val id: Long,
    val originId: Long,
    val timestamp: Long,
    val infohash: ByteArray,
    val size: Long,
    val torrentDate: Long,
    val title: String,
    val tags: String,
    val trackerInfo: String,
    val signature: ByteArray,
    val seeders: Int = 0,
    val leechers: Int = 0,
    val lastCheck: Long = 0,
    /** The « reserved flags » as received: signed with the rest, so kept as they came. */
    val flags: Int = 0,
) {
    val infohashHex: String get() = infohash.joinToString("") { "%02x".format(it) }

    /** The signed part, as Tribler serializes it (the signature goes after). */
    fun signedPart(): ByteArray = WireWriter()
        .u16(REGULAR_TORRENT).u16(flags).bytes(publicKey)
        .u64(id).u64(originId).u64(timestamp)
        .bytes(infohash).u64(size).u32(torrentDate)
        .utf8I(title).utf8I(tags).utf8I(trackerInfo)
        .toByteArray()

    fun serialized(): ByteArray = signedPart() + signature

    val unsigned: Boolean get() = publicKey.all { it == 0.toByte() } && signature.all { it == 0.toByte() }

    /** Unsigned, or signed by its key. */
    fun valid(): Boolean = unsigned ||
        (Ipv8PublicKey.fromRaw64(publicKey)?.verify(signedPart(), signature) == true)

    fun magnet(): String = buildString {
        append("magnet:?xt=urn:btih:").append(infohashHex)
        append("&dn=").append(java.net.URLEncoder.encode(title, "UTF-8").replace("+", "%20"))
        if (size > 0) append("&xl=").append(size)
        trackerInfo.takeIf { it.isNotBlank() && (it.startsWith("udp://") || it.startsWith("http")) }?.let {
            append("&tr=").append(java.net.URLEncoder.encode(it, "UTF-8"))
        }
    }

    override fun equals(other: Any?) = other is TorrentMetadata && other.infohash.contentEquals(infohash) && other.publicKey.contentEquals(publicKey) && other.id == id

    override fun hashCode() = infohash.contentHashCode()

    companion object {
        const val REGULAR_TORRENT = 300
        const val DELETED = 500
        private const val KEY_LEN = 64
        private const val SIG_LEN = 64
        private const val MAX_TEXT = 4096

        /** An entry signed by [key], as Tribler makes the ones its user publishes (tests, LH-3). */
        fun signedBy(key: Ipv8PrivateKey, id: Long, infohash: ByteArray, size: Long, title: String, trackerInfo: String, torrentDate: Long, timestamp: Long): TorrentMetadata {
            val pk = key.public.bin.copyOfRange(Ipv8PublicKey.PREFIX_LEN, Ipv8PublicKey.BIN_LEN)
            val draft = TorrentMetadata(pk, id, 0, timestamp, infohash, size, torrentDate, title, "", trackerInfo, ByteArray(SIG_LEN))
            return draft.copy(signature = key.sign(draft.signedPart()))
        }

        /** Unsigned (« free-for-all ») entry, as we make for torrents we learned without a signature. */
        fun unsignedOf(infohash: ByteArray, size: Long, title: String, trackerInfo: String, torrentDate: Long) = TorrentMetadata(
            ByteArray(KEY_LEN), 0, 0, 0, infohash, size, torrentDate, title, "", trackerInfo, ByteArray(SIG_LEN),
        )

        /**
         * Reads the entries one after the other (process_squashed_mdblob); a type we do not take
         * (deleted entries, the old channels) is skipped when its length is known, else reading stops.
         */
        fun readAll(data: ByteArray, max: Int = MAX_ENTRIES): List<TorrentMetadata> {
            val r = WireReader(data)
            val out = ArrayList<TorrentMetadata>()
            while (r.remaining > 0 && out.size < max) {
                val type = r.u16()
                when (type) {
                    REGULAR_TORRENT -> out += readTorrent(r)
                    DELETED -> {
                        r.u16()
                        r.bytes(KEY_LEN)
                        r.bytes(SIG_LEN) // delete_signature (DeletedMetadataPayload: 64s)
                        r.bytes(SIG_LEN)
                    }
                    else -> break
                }
            }
            return out
        }

        private fun readTorrent(r: WireReader): TorrentMetadata {
            val flags = r.u16()
            val key = r.bytes(KEY_LEN)
            val id = r.u64()
            val origin = r.u64()
            val ts = r.u64()
            val ih = r.bytes(20)
            val size = r.u64()
            val date = r.u32()
            val title = r.utf8I().take(MAX_TEXT)
            val tags = r.utf8I().take(MAX_TEXT)
            val tracker = r.utf8I().take(MAX_TEXT)
            val sig = r.bytes(SIG_LEN)
            return TorrentMetadata(key, id, origin, ts, ih, size, date, title, tags, tracker, sig, flags = flags)
        }

        const val MAX_ENTRIES = 200
    }
}

/**
 * LH-3, LH-5: the health that follows the LZ4 frame in an answer (HealthItemsPayload): varlenI of
 * « seeders,leechers,last_check; » items, one per entry, in the same order.
 */
object HealthItems {
    fun read(data: ByteArray, offset: Int): List<Triple<Int, Int, Long>> {
        if (offset >= data.size) return emptyList()
        val r = WireReader(data, offset)
        val text = r.varlenI().toString(Charsets.US_ASCII)
        return text.split(';').dropLast(1).map { item ->
            val parts = item.split(',')
            val s = parts.getOrNull(0)?.toIntOrNull() ?: 0
            val l = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val c = parts.getOrNull(2)?.toLongOrNull() ?: 0
            if (s < 0 || l < 0 || c < 0) Triple(0, 0, 0L) else Triple(s, l, c)
        }
    }

    fun write(entries: List<TorrentMetadata>): ByteArray =
        WireWriter().varlenI(entries.joinToString("") { "${it.seeders},${it.leechers},${it.lastCheck};" }.toByteArray(Charsets.US_ASCII)).toByteArray()
}
