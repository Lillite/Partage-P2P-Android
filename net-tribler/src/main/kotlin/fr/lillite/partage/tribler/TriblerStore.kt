package fr.lillite.partage.tribler

/**
 * LH-6: the torrents this network told us, bounded (the oldest seen go first), searched by words as
 * Tribler's FTS does (every word of the query in the title). Only what came from Tribler is here:
 * our own downloads are never added, so answering others from it says nothing about what we fetch.
 */
class TriblerStore(
    private val capacity: Int = DEFAULT_CAPACITY,
    /** Characters of text kept at most: peers choose the length of theirs. */
    private val maxText: Long = MAX_TEXT,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val byHash = LinkedHashMap<String, TorrentMetadata>(16, 0.75f, false)

    // titles folded once (a search reads them all, on the network thread)
    private val folded = HashMap<String, String>()
    private var text = 0L

    /** A check dated in the future would never be replaced by a true one. */
    private fun credible(lastCheck: Long) = lastCheck in 0..now() + CLOCK_GAP_S

    private fun forget(k: String): TorrentMetadata? = byHash.remove(k)?.also { text -= it.textSize() + (folded.remove(k)?.length ?: 0) }

    private fun TorrentMetadata.textSize() = title.length + tags.length + trackerInfo.length

    @Synchronized
    fun addAll(entries: List<TorrentMetadata>) {
        for (e in entries) add(e)
    }

    @Synchronized
    fun add(received: TorrentMetadata) {
        if (received.title.isBlank() || received.infohash.size != 20) return
        val e = if (credible(received.lastCheck)) received else received.copy(seeders = 0, leechers = 0, lastCheck = 0)
        val k = e.infohashHex
        val old = forget(k)
        // keep the freshest health and a signed entry over an unsigned one
        val keep = if (old != null && !old.unsigned && e.unsigned) old else e
        val merged = if (old != null && old.lastCheck > keep.lastCheck) keep.copy(seeders = old.seeders, leechers = old.leechers, lastCheck = old.lastCheck) else keep
        byHash[k] = merged
        val title = fold(merged.title)
        folded[k] = title
        text += merged.textSize() + title.length
        while (byHash.size > capacity || text > maxText) forget(byHash.keys.first())
    }

    @Synchronized
    fun size() = byHash.size

    @Synchronized
    fun byInfohash(ih: ByteArray): TorrentMetadata? = byHash[ih.hex()]

    @Synchronized
    fun updateHealth(ih: ByteArray, seeders: Int, leechers: Int, lastCheck: Long): Boolean {
        val e = byHash[ih.hex()] ?: return false
        if (credible(lastCheck) && lastCheck >= e.lastCheck && seeders >= 0 && leechers >= 0) byHash[ih.hex()] = e.copy(seeders = seeders, leechers = leechers, lastCheck = lastCheck)
        return true
    }

    @Synchronized
    fun alive(): List<TorrentMetadata> = byHash.values.filter { it.seeders > 0 }

    @Synchronized
    fun recent(n: Int): List<TorrentMetadata> = byHash.values.toList().takeLast(n).reversed()

    /** Every word, case and accents aside, in the title; best seeded first. */
    @Synchronized
    fun search(words: List<String>, limit: Int = ContentDiscovery.MAX_RESPONSE): List<TorrentMetadata> {
        if (words.isEmpty()) return emptyList()
        val ws = words.map { fold(it) }
        return byHash.values.filter { e ->
            val t = folded[e.infohashHex] ?: return@filter false
            ws.all { it in t }
        }.sortedByDescending { it.seeders }.take(limit)
    }

    companion object {
        const val DEFAULT_CAPACITY = 20_000

        /** 400 characters for each of the 20 000 entries, far more than real ones take. */
        const val MAX_TEXT = 8_000_000L

        /** As Tribler (TORRENT_CHECK_WINDOW): a minute of difference between two clocks. */
        private const val CLOCK_GAP_S = 60L
        private val MARKS = Regex("""\p{M}+""")
        private val XXX = Regex("""\b(xxx|porn|sex)\b""", RegexOption.IGNORE_CASE)

        fun fold(s: String): String = MARKS.replace(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD), "").lowercase()

        fun looksXxx(title: String) = XXX.containsMatchIn(title)
    }
}
