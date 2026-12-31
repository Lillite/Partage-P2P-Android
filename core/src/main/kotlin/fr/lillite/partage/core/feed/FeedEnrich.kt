package fr.lillite.partage.core.feed

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.LocalHosts
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.SourceCounting

/**
 * RS-43: what the Flux learns about its public torrents by itself, so that it can be sorted by real
 * popularity and show size and files before anything is opened: the sources counted as the search
 * counts them (RS-10, RS-27: public trackers' UDP scrape, then the DHT's BEP 33 scrape when that
 * setting is on), and the metadata (BEP 9) of the entries a feed gave as a magnet only.
 *
 * Never for a private torrent: nothing a site with an account, a source flagged not countable, a
 * place reached over I2P or a private tracker's magnet gave, even if a public site gives the same
 * hash too (as [SourceCounting.keptPrivate] for the search); a torrent whose metadata shows the
 * private flag is never asked again. What it writes into an entry is in [FeedFacts], the passes
 * in [FeedEnricher].
 */
// The choices of the enrichment (RS-43), each in the list of the Flux and read by pages (PF-E7).
@Suppress("TooManyFunctions")
object FeedEnrich {
    /**
     * Between two passes on Wi-Fi: the RSS readers' rhythm ([fr.lillite.partage.core.FeedRhythm.PUBLIC_MS]).
     * A pass counts at most what one search counts ([SourceCounting.MAX_PER_SEARCH]).
     */
    const val PASS_MS = fr.lillite.partage.core.FeedRhythm.PUBLIC_MS

    /** Counted entries are counted again after this long, while they are recent or on screen. */
    const val RECOUNT_MS = 6 * 3_600_000L

    /** Entries counted when they arrived within this long (or are on screen). */
    const val COUNT_RECENT_MS = 7 * 24 * 3_600_000L

    /** BEP 9: entries asked for their metadata when they arrived within this long (or are on screen). */
    const val META_RECENT_MS = 48 * 3_600_000L

    /** BEP 9: an entry whose peers did not answer is asked again after this long, once recent or on screen. */
    const val META_RETRY_MS = 24 * 3_600_000L

    /** BEP 9: torrents asked per pass at most. */
    const val META_PER_PASS = 8

    /** BEP 9: torrents asked at once at most. */
    const val META_AT_ONCE = 2

    /** Entries of the list on screen that go first (the first ones of the list as sorted). */
    const val VISIBLE = 60

    /** The live feed's sites with an account: their hashes stay private. */
    val PRIVATE_LIVE: String = LiveFeedConnector.sourceId(FeedOrigin.ACCOUNTS)

    /**
     * The hash to count or to ask peers for, or null: a public BitTorrent entry only. [privateSources]
     * are the ids of the feeds that keep their hashes private (a site with an account, a key in the
     * address), the live feed's sites with an account always among them.
     */
    fun countable(item: FeedItem, privateSources: Set<String>): String? {
        val hex = item.infoHash?.let { Links.btih(it)?.hex }
        if (hex == null || item.network != FeedNetwork.TORRENT || item.noCount) return null
        val shut = item.seen.any { it.sourceId in privateSources || it.sourceId == PRIVATE_LIVE } || onI2p(item) || privateMagnet(item.magnet)
        return hex.takeUnless { shut }
    }

    /** [magnet] names a private tracker (a key in its announce address): its hash stays private. */
    fun privateMagnet(magnet: String?): Boolean {
        val m = magnet?.let { Links.parse(it) as? ParsedLink.Magnet } ?: return false
        return PrivateTrackers.isPrivate(false, m.trackers)
    }

    /** Something of [item] lives on I2P: its page, its .torrent, a feed or a tracker of its magnet. */
    fun onI2p(item: FeedItem): Boolean {
        val urls = listOfNotNull(item.page, item.torrentUrl) + item.seen.flatMap { listOfNotNull(it.link, it.sourceId) } + item.links
        if (urls.any { LocalHosts.isI2pHost(hostOf(it)) }) return true
        val trackers = item.magnet?.let { (Links.parse(it) as? ParsedLink.Magnet)?.trackers }.orEmpty()
        return trackers.any { LocalHosts.isI2pHost(hostOf(it)) }
    }

    private fun hostOf(url: String): String? = runCatching { java.net.URI(url.trim()).host }.getOrNull()

    /** On screen or recent enough for [window]. */
    private fun wanted(i: FeedItem, visible: Set<String>, now: Long, window: Long) = i.key in visible || now - i.received <= window

    /**
     * The entries to count now, those on screen ([visible], in that order) first, then the newest:
     * never counted and without sources from their feed, or counted by us more than
     * [RECOUNT_MS] ago. At most [max] (one search's worth). With [metaFirst] (BEP 9 may be asked in
     * this pass) a magnet-only entry not yet asked for its metadata waits: a torrent with the
     * private flag is never scraped before its metadata marks it.
     */
    fun toCount(
        items: List<FeedItem>,
        privateSources: Set<String>,
        now: Long,
        visible: List<String> = emptyList(),
        max: Int = SourceCounting.MAX_PER_SEARCH,
        metaFirst: Boolean = false,
    ): List<Pair<String, FeedItem>> {
        val shown = visible.toHashSet()
        return firstCountable(items.filter { countDue(it, shown, now, metaFirst) }, visible, privateSources, max)
    }

    /**
     * PF-E7: [toCount] on the Flux read by pages: [ordered] = the entries on screen in the order of
     * [visible], then the others the newest received first (ties in the order they came), as
     * [toCount] sorts them; read only until [max] are found.
     */
    fun toCountOrdered(
        ordered: Sequence<FeedItem>,
        privateSources: Set<String>,
        now: Long,
        visible: List<String> = emptyList(),
        max: Int = SourceCounting.MAX_PER_SEARCH,
        metaFirst: Boolean = false,
    ): List<Pair<String, FeedItem>> {
        val shown = visible.toHashSet()
        return firstOrdered(ordered.filter { countDue(it, shown, now, metaFirst) }, privateSources, max)
    }

    private fun countDue(i: FeedItem, shown: Set<String>, now: Long, metaFirst: Boolean) =
        !i.hidden && (i.seeders < 0 || i.countedAt > 0) && (i.countedAt == 0L || Due.passed(i.countedAt, RECOUNT_MS, now)) &&
            !(metaFirst && magnetOnly(i) && i.metaTriedAt == 0L) && wanted(i, shown, now, COUNT_RECENT_MS)

    /**
     * The entries to ask peers for their metadata (BEP 9): a magnet only (no .torrent to read),
     * files unknown, on screen or arrived within [META_RECENT_MS], never asked or asked more than
     * [META_RETRY_MS] ago. At most [max], those on screen first.
     */
    fun toFetch(
        items: List<FeedItem>,
        privateSources: Set<String>,
        now: Long,
        visible: List<String> = emptyList(),
        max: Int = META_PER_PASS,
    ): List<Pair<String, FeedItem>> {
        val shown = visible.toHashSet()
        return firstCountable(items.filter { fetchDue(it, shown, now) }, visible, privateSources, max)
    }

    /** PF-E7: [toFetch] on the Flux read by pages, [ordered] as for [toCountOrdered]. */
    fun toFetchOrdered(
        ordered: Sequence<FeedItem>,
        privateSources: Set<String>,
        now: Long,
        visible: List<String> = emptyList(),
        max: Int = META_PER_PASS,
    ): List<Pair<String, FeedItem>> {
        val shown = visible.toHashSet()
        return firstOrdered(ordered.filter { fetchDue(it, shown, now) }, privateSources, max)
    }

    private fun fetchDue(i: FeedItem, shown: Set<String>, now: Long) =
        !i.hidden && magnetOnly(i) && (i.metaTriedAt == 0L || Due.passed(i.metaTriedAt, META_RETRY_MS, now)) && wanted(i, shown, now, META_RECENT_MS)

    /** A magnet only, its files unknown: its metadata can come from peers only. */
    private fun magnetOnly(i: FeedItem) = i.files < 0 && i.magnet != null && i.torrentUrl == null

    /** The [max] first public hashes of [due], those on screen first; the checks stop once [max] are found. */
    private fun firstCountable(due: List<FeedItem>, visible: List<String>, privateSources: Set<String>, max: Int): List<Pair<String, FeedItem>> {
        val rank = HashMap<String, Int>()
        visible.forEachIndexed { n, k -> rank.putIfAbsent(k, n) }
        return firstOrdered(due.sortedWith(compareBy<FeedItem> { rank[it.key] ?: Int.MAX_VALUE }.thenByDescending { it.received }).asSequence(), privateSources, max)
    }

    /** The [max] first public hashes of [ordered], already in the order they are wanted. */
    private fun firstOrdered(ordered: Sequence<FeedItem>, privateSources: Set<String>, max: Int): List<Pair<String, FeedItem>> =
        ordered
            .mapNotNull { i -> countable(i, privateSources)?.let { it to i } }
            .distinctBy { it.first }
            .take(max)
            .toList()

    /**
     * How much slower than [PASS_MS] the passes run: 0 for not at all (offline, transfers held, or
     * the Flux reading sites off in the background and its screen closed), 3 on mobile data, 2 on a
     * poor link, else 1, as the Flux's background reading ([FeedBackground.factor]).
     */
    fun factor(mode: String, online: Boolean, mobile: Boolean, held: Boolean, screenOpen: Boolean, poorLink: Boolean): Int = when {
        !online || held -> 0
        FeedBackground.mode(mode) != FeedBackground.CONTINUOUS && !screenOpen -> 0
        mobile -> 3
        poorLink -> 2
        else -> 1
    }
}


/** What a torrent's metadata says (BEP 9, or the local DHT index). */
data class FeedMeta(val name: String, val size: Long, val files: Int, val isPrivate: Boolean = false)
