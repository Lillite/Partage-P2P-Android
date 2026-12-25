package fr.lillite.partage.bittorrent.social

import fr.lillite.partage.bittorrent.mutable.Bep44

/** One public torrent of a member's list: its info hash (hex), size and name. */
data class ListedTorrent(val infoHash: String, val size: Long, val name: String)

/** A page read: the number of pages, its torrents, and on the first page the member's review key (hex, or ""). */
data class ListPage(val pages: Int, val torrents: List<ListedTorrent>, val reviewKey: String)

/**
 * LF-14, spec PP-09: a member's list of public torrents, as BEP 44 mutable items under the member's
 * directory key, one page per item (salt « partage-torrents-N »), each value at most 1000 bytes:
 * a dictionary { « n »: number of pages, « t »: list of [info hash (20 bytes), size, name] }, and
 * on the first page « a »: the member's review key (32 bytes), so that their reviews are read too.
 */
object TorrentListCodec {
    const val MAX_PAGES = 64
    const val MAX_NAME_BYTES = 60
    private const val HASH_SIZE = 20

    fun salt(page: Int): ByteArray = "partage-torrents-$page".toByteArray(Charsets.US_ASCII)

    /** The pages of [list] (bencoded values), each under [Bep44.MAX_VALUE]; at most [MAX_PAGES]. */
    fun pages(list: List<ListedTorrent>, reviewKey: ByteArray? = null): List<ByteArray> {
        val entries = list.mapNotNull { t -> Bep44.unhex(t.infoHash)?.takeIf { it.size == HASH_SIZE }?.let { listOf(it, t.size, cut(t.name)) } }
        val groups = ArrayList<List<List<Any>>>()
        var current = ArrayList<List<Any>>()
        for (e in entries) {
            if (current.isNotEmpty() && size(current + listOf(e), groups.isEmpty() && reviewKey != null) > Bep44.MAX_VALUE) {
                groups += current
                current = ArrayList()
            }
            current += e
        }
        if (current.isNotEmpty() || groups.isEmpty()) groups += current
        val kept = groups.take(MAX_PAGES)
        return kept.mapIndexed { i, t -> encode(kept.size, t, reviewKey?.takeIf { i == 0 }) }
    }

    /** Page [value] (the bencoded value of the item); null when it is not one. */
    fun read(value: ByteArray): ListPage? = runCatching {
        val d = MiniBencode.decode(value) as? Map<*, *> ?: return null
        val n = (d["n"] as? Long)?.toInt()?.takeIf { it in 1..MAX_PAGES } ?: return null
        val t = (d["t"] as? List<*>).orEmpty().mapNotNull { e ->
            val l = e as? List<*> ?: return@mapNotNull null
            val ih = (l.getOrNull(0) as? ByteArray)?.takeIf { it.size == HASH_SIZE } ?: return@mapNotNull null
            val size = (l.getOrNull(1) as? Long)?.takeIf { it > 0 } ?: return@mapNotNull null
            val name = (l.getOrNull(2) as? ByteArray)?.let { String(it, Charsets.UTF_8) }.orEmpty()
            ListedTorrent(Bep44.hex(ih), size, cut(name))
        }
        val a = (d["a"] as? ByteArray)?.takeIf { it.size == Bep44.PUBLIC_KEY_SIZE }?.let(Bep44::hex).orEmpty()
        ListPage(n, t, a)
    }.getOrNull()

    private fun encode(n: Int, entries: List<List<Any>>, reviewKey: ByteArray?): ByteArray =
        MiniBencode.encode(
            buildMap {
                put("n", n.toLong())
                put("t", entries)
                reviewKey?.let { put("a", it) }
            },
        )

    private fun size(entries: List<List<Any>>, withKey: Boolean) = encode(MAX_PAGES, entries, if (withKey) ByteArray(Bep44.PUBLIC_KEY_SIZE) else null).size

    private fun cut(name: String): String {
        var t = name.replace(Regex("\\p{Cntrl}"), " ").trim()
        while (t.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) t = t.substring(0, t.offsetByCodePoints(0, t.codePointCount(0, t.length) - 1))
        return t
    }
}
