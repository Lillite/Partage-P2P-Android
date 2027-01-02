package fr.lillite.partage.core.feed

/**
 * PF-E7: what [FeedStore] asks of where the Flux is kept: in SQLite on the phone's storage
 * ([FeedDb], the memory it takes does not grow with the Flux), or in memory with a log of JSON
 * lines ([FeedLog], where SQLite cannot open). Both give the same answers to the same calls.
 */
// One function per operation of the Flux (FX-1 to FX-26).
@Suppress("TooManyFunctions")
internal interface FeedBackend {
    val version: Long
    val size: Int
    val diskBytes: Long

    fun get(key: String): FeedItem?
    fun all(): List<FeedItem>
    fun add(incoming: List<FeedItem>): List<FeedItem>
    fun change(keys: Collection<String>, f: (FeedItem) -> FeedItem)
    fun markRead(keys: Collection<String>, read: Boolean)
    fun setHidden(keys: Collection<String>, on: Boolean)
    fun markAllRead(filter: FeedFilter, olderThan: Long, muted: Set<String>)
    fun query(filter: FeedFilter, sort: FeedSort, limit: Int): List<FeedItem>
    fun unreadBySource(): Map<String, Int>

    /** RS-148: the items of each source whose id starts with [prefix] (the servers of the eD2k origin). */
    fun countUnder(prefix: String): Map<String, Int>
    fun unread(muted: Set<String>): Int
    fun categories(): List<String>
    fun purge(retentionDays: Int): Int

    /**
     * RS-177: keeps at most [cap] items of each source, the oldest received leaving first; a
     * favourite or « à voir plus tard » always stays, and is not counted in the part. An item of several sources only loses the
     * provenance of the source over its part, and goes once no source holds it. Returns the items gone.
     */
    fun trimSources(cap: Int): Int

    /** RS-178: which of [keys] the Flux holds (read in one go). */
    fun keysPresent(keys: Collection<String>): Set<String>

    /** False when the base is too damaged for it now: done at the next start (PN-6). */
    fun clear(): Boolean
    fun remove(key: String): Boolean
    fun forgetSource(sourceId: String)

    /** RS-43: how many torrents of the Flux have their sources, size and files known. */
    fun completeness(): Completeness

    /** The list of the screen (FX-4, FX-5, FX-11, FX-12), read by pages. */
    fun rows(filter: FeedFilter, sort: FeedSort, muted: Set<String>, bySource: Boolean): FeedRows
}

/**
 * PF-E7: the list the Flux screen shows, the items read by pages as it scrolls: only the place of
 * each item is held (8 bytes), never the items themselves.
 */
interface FeedRows {
    val size: Int

    /** A key of the row at [index] that stays while the list is shown (for the screen's list). */
    fun key(index: Int): String

    /** The items of rows [from] to [from] + [count] (cut at the end); null for one gone since. */
    fun load(from: Int, count: Int): List<FeedItem?>

    /** Every item of the list in its order, read [page] at a time (those gone since left out). */
    fun items(page: Int = 500): Sequence<FeedItem> = sequence {
        var from = 0
        while (from < size) {
            load(from, page).forEach { if (it != null) yield(it) }
            from += page
        }
    }

    companion object {
        val EMPTY: FeedRows = ListRows(emptyList())
    }
}

/** Rows of a list already in memory (the Flux kept by [FeedLog], or a list made for a test). */
class ListRows(private val list: List<FeedItem>) : FeedRows {
    override val size: Int get() = list.size
    override fun key(index: Int): String = list[index].key
    override fun load(from: Int, count: Int): List<FeedItem?> = list.subList(from.coerceIn(0, list.size), (from + count).coerceIn(0, list.size))
}

/** The list of [FeedLog] (and the order of the screen): [query] then the masked sources, by source if asked (FX-11). */
internal fun FeedBackend.screenList(filter: FeedFilter, sort: FeedSort, muted: Set<String>, bySource: Boolean): List<FeedItem> {
    val shown = query(filter, sort, Int.MAX_VALUE).filter { feedShown(it, filter, muted) }
    return if (bySource) shown.sortedBy { it.firstSource.lowercase() } else shown
}

/** False for an item that only comes from sources masked from the list (FX-12), unless one is asked for. */
internal fun feedShown(i: FeedItem, filter: FeedFilter, muted: Set<String>) =
    // PF-E6: read in place, without a set made for each of the items at each count
    muted.isEmpty() || filter.sources.isNotEmpty() || i.noSource || i.hasSourceOutside(muted)

/** The sources of [new] that [known] lacks; RS-147: [LIVE_FEED_MAX_VIA] servers at most for one item, whatever comes back later. */
private fun newSeenOf(known: FeedItem, new: FeedItem): List<FeedSeen> {
    val fresh = new.seen.filter { s -> known.seen.none { k -> k.sourceId == s.sourceId } }
    if (fresh.none { LiveFeedConnector.parentOf(it.sourceId) != null }) return fresh
    var left = fr.lillite.partage.core.LIVE_FEED_MAX_VIA - known.seen.count { LiveFeedConnector.parentOf(it.sourceId) != null }
    return fresh.filter { LiveFeedConnector.parentOf(it.sourceId) == null || left-- > 0 }
}

/** [known] with what [new], a later sighting of the same release, adds to it. */
internal fun mergeFeedItems(known: FeedItem, new: FeedItem): FeedItem {
    val newSeen = newSeenOf(known, new)
    // a later source may know more: fill what the first one left empty
    // RS-79: a torrent first known by its name alone takes the full title and size when they come.
    val completes = known.title.endsWith(fr.lillite.partage.core.NAME_ONLY_MARK) && !new.title.endsWith(fr.lillite.partage.core.NAME_ONLY_MARK)
    return known.copy(
        title = if (completes) new.title else known.title,
        seen = known.seen + newSeen,
        size = if (known.size < 0 || (completes && new.size > 0)) new.size else known.size,
        magnet = known.magnet ?: new.magnet,
        torrentUrl = known.torrentUrl ?: new.torrentUrl,
        infoHash = known.infoHash ?: new.infoHash,
        page = known.page ?: new.page,
        seeders = maxOf(known.seeders, new.seeders),
        peers = maxOf(known.peers, new.peers),
        attrs = new.attrs + known.attrs,
        category = known.category.ifEmpty { new.category },
        description = known.description.ifEmpty { new.description },
        // RS-43: what the metadata gave stays; a hash once given by a private place (or a private
        // tracker's magnet, even one the known copy did not keep) stays private
        files = if (known.files >= 0) known.files else new.files,
        noCount = known.noCount || new.noCount || FeedEnrich.privateMagnet(new.magnet),
    )
}
