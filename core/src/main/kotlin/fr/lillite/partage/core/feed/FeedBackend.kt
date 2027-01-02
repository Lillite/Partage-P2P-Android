package fr.lillite.partage.core.feed

import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.SearchHit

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
    fun unread(muted: Set<String>): Int
    fun categories(): List<String>
    fun purge(retentionDays: Int): Int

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

/** [known] with what [new], a later sighting of the same release, adds to it. */
internal fun mergeFeedItems(known: FeedItem, new: FeedItem): FeedItem {
    val newSeen = new.seen.filter { s -> known.seen.none { k -> k.sourceId == s.sourceId } }
    // a later source may know more: fill what the first one left empty
    // RS-79: a torrent first known by its name alone takes the full title and size when they come.
    val completes = known.title.endsWith(fr.lillite.partage.core.NAME_ONLY_MARK) && !new.title.endsWith(fr.lillite.partage.core.NAME_ONLY_MARK)
    // the links a private place gave are never filled nor replaced by those of a public copy
    val own = listOf(known, new).filter { it.ofAnAccount && it.leadsSomewhere }
    val links = own.ifEmpty { listOf(known, new) }
    return known.copy(
        title = if (completes) new.title else known.title,
        seen = known.seen + newSeen,
        size = if (known.size < 0 || (completes && new.size > 0)) new.size else known.size,
        // one that a place gave, rather than one made here from the hash
        magnet = links.mapNotNull { it.magnet }.let { m -> m.firstOrNull { !PrivateTrackers.madeHere(it) } ?: m.firstOrNull() },
        torrentUrl = links.firstNotNullOfOrNull { it.torrentUrl },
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
        noCount = known.noCount || known.closed || new.keptApart,
        // said of the links kept: a public copy's are not private
        closed = own.any { it.closed },
    )
}

/** Its links come from a site with an account; [FeedItem.noCount] alone may be a public indexer. */
private val FeedItem.ofAnAccount: Boolean get() = closed || FeedEnrich.privateMagnet(magnet)

/** The release comes from a place that keeps its hashes private (RS-43). */
private val FeedItem.keptApart: Boolean get() = noCount || closed || FeedEnrich.privateMagnet(magnet) || seen.any { it.sourceId == FeedEnrich.PRIVATE_LIVE }

/** It has a link that leads to the torrent without the DHT. */
private val FeedItem.leadsSomewhere: Boolean get() = torrentUrl != null || magnet?.let(SearchHit::namesATracker) == true

/**
 * What to download [this] release with: its magnet, its .torrent, else its hash. From a site with an
 * account, its .torrent first. When its hash is never counted, only what was given, never a magnet made from
 * the hash (an earlier version made some for these sites); null when nothing was.
 */
fun FeedItem.torrentLink(): String? {
    if (!keptApart) return magnet ?: torrentUrl ?: infoHash?.let { "magnet:?xt=urn:btih:$it" }
    val given = magnet?.takeIf { !PrivateTrackers.madeHere(it) }
    val link = if (ofAnAccount) torrentUrl ?: given else given ?: torrentUrl
    if (closed && link != null) PrivateTrackers.keepClosed(link)
    return link
}
