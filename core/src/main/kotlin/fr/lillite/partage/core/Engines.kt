package fr.lillite.partage.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Anything that answers a title search: an eD2k server, Kad, a Torznab indexer… */
interface SearchSource {
    /** Stable identifier, also shown to the user. */
    val name: String
    val network: NetworkId

    /** Emits hits as they arrive and completes when this source has nothing more. */
    fun search(query: SearchQuery): Flow<SearchHit>

    /**
     * How often a live search (screen open) asks this source again for files published since;
     * null: never. Sites with accounts and heavy network searches ask far less often.
     */
    val liveEveryMillis: Long? get() = LiveSearch.PUBLIC_MS

    /**
     * How many titles of a work this source is asked at most, main title included, one after the
     * other (OE-7). Sites with accounts (private trackers, careful sites) and heavy network
     * searches get 3: their budget is for the user's own searches. Other sites get 12 at most,
     * whatever the setting says, so that no public site gets a burst of requests.
     */
    val maxTitles: Int get() = when (liveEveryMillis) {
        LiveSearch.CAREFUL_MS, LiveSearch.HEAVY_MS -> CAREFUL_TITLES
        else -> PUBLIC_TITLES
    }

    /**
     * A site with an account (private tracker, careful site): its titles of a work follow the user's
     * setting (OE-45, 3 by default, [CAREFUL_TITLES_MAX] at most), the next one only when the ones
     * before found nothing, [CAREFUL_GAP_MS] apart.
     */
    val withAccount: Boolean get() = liveEveryMillis == LiveSearch.CAREFUL_MS

    /** Whether the other titles of a work also get their further pages (OE-6); never on careful sites. */
    val variantPages: Boolean get() = liveEveryMillis != LiveSearch.CAREFUL_MS && liveEveryMillis != LiveSearch.HEAVY_MS

    /**
     * RS-26, RS-27: whether the hashes of its results without sources may be counted on the public
     * trackers and the DHT. Never for a site with an account; sources that may front private sites
     * (Torznab indexers) say no too.
     */
    val countable: Boolean get() = !withAccount

    /**
     * RS-187: further requests « Chercher encore plus » may make to this source in one round (the
     * user's setting applies below it). None for a site with an account, a source that may front one
     * and the phone's own indexes (read whole by their pages); one for the heavy network searches.
     */
    val furtherQueries: Int get() = when {
        withAccount || !countable || liveEveryMillis == LiveSearch.LOCAL_MS -> 0
        liveEveryMillis == LiveSearch.HEAVY_MS -> 1
        else -> SearchFurther.QUERIES_MAX
    }

    /** Pause between two requests of « Chercher encore plus », on top of the source's own pace. */
    val furtherGapMillis: Long get() = when {
        liveEveryMillis == LiveSearch.LOCAL_MS -> 0

        // a personal indexer may front a site with an account
        withAccount || !countable -> CAREFUL_GAP_MS

        liveEveryMillis == LiveSearch.HEAVY_MS -> HEAVY_GAP_MS

        else -> TITLE_GAP_MS
    }

    companion object {
        /** RS-190: between two heavy network searches of « Chercher encore plus ». */
        const val HEAVY_GAP_MS = 10_000L

        /** Titles of a work asked of a site with an account, main title included (OE-7). */
        const val CAREFUL_TITLES = 3

        /** Highest setting for the titles sent to a site with an account (OE-45, anti-ban). */
        const val CAREFUL_TITLES_MAX = 6

        /** Pause between two titles of a work on a site with an account (OE-45), on top of the site's own pace. */
        const val CAREFUL_GAP_MS = 5_000L

        /** Titles of a work asked of any other source at most, main title included (OE-7). */
        const val PUBLIC_TITLES = 12

        /** Pause between two titles of a work on the same source (anti-flood). */
        const val TITLE_GAP_MS = 1_000L
    }
}

/** Rhythms of the live search: what a site or a network can bear without being bothered. */
object LiveSearch {
    /** Public sites: one request per site every 10 minutes per open search (RSS readers do the same). */
    const val PUBLIC_MS = 10 * 60_000L
    /** Sites with accounts: every 20 minutes, inside their care budget anyway. */
    const val CAREFUL_MS = 20 * 60_000L
    /** Network searches that cost the network something (eD2k global search). */
    const val HEAVY_MS = 30 * 60_000L
    /** Our own indexes on the phone: free, every minute. */
    const val LOCAL_MS = 60_000L
}

/**
 * A site wants a person in front of it (Cloudflare check, captcha, login): the app opens [url] in
 * its own page, the user passes the check once, and the cookies are reused by the searches.
 * [pageOnly] (RS-218): the app never reads this site; [url] is its page of results, for the user.
 */
class NeedsVerification(val url: String, message: String, val pageOnly: Boolean = false) : java.io.IOException(message)

/** The source needs something only the user has (an API key, a passkey…) in the settings of [site]. */
class NeedsSettings(val site: String, message: String) : java.io.IOException(message)

/**
 * Walks through a source's results one page at a time. A pager belongs to one search; it keeps
 * only its position (page number, offset, cursor), never the results it already gave.
 */
fun interface SearchPager {
    /** Fetches the next page, handing each hit to [emit]; false once the source has nothing after it. */
    suspend fun next(emit: suspend (SearchHit) -> Unit): Boolean
}

/**
 * A source that can give the results after the first page on demand: the next page of a site,
 * eD2k's « more results », Kad's start position. [search] gives the first page only.
 */
interface PagedSearchSource : SearchSource {
    fun pager(query: SearchQuery): SearchPager

    override fun search(query: SearchQuery): Flow<SearchHit> = kotlinx.coroutines.flow.flow { pager(query).next { emit(it) } }
}

/**
 * A pager for numbered pages (page 1, 2, 3… or an offset): stops at an empty page, at a page that
 * brings nothing new (sites that repeat their last page), or after [maxPages].
 */
class NumberedPager(
    private var maxPages: Int = 500,
    /** False when [maxPages] is a rule of the site or of the anti-ban care, never to be passed. */
    private val extendable: Boolean = false,
    private val fetch: suspend (page: Int) -> List<SearchHit>,
) : SearchPager, ExtendablePager {
    private var page = 0
    /** Keys already given, so a site that loops back cannot keep the search going forever. */
    private val seen = HashSet<String>()

    override suspend fun next(emit: suspend (SearchHit) -> Unit): Boolean {
        if (page >= maxPages) return false
        // RS-185: a page that fails is the one asked again, none is skipped
        val hits = fetch(page)
        page++
        var fresh = 0
        for (h in hits) if (seen.add(h.id?.key ?: h.link)) { fresh++; emit(h) }
        stoppedShort = fresh > 0 && page >= maxPages
        return fresh > 0 && page < maxPages
    }

    private var stoppedShort = false

    override val canExtend: Boolean get() = extendable && stoppedShort

    override fun extend(): Boolean {
        if (!canExtend) return false
        maxPages += step
        stoppedShort = false
        return true
    }

    private val step = maxPages
}

/** RS-186: a pager that the app's own page limit may have stopped. */
interface ExtendablePager {
    /** The pages ended by the app's limit alone. */
    val canExtend: Boolean

    /** Lifts the limit when it alone ended the pages; false when the source had nothing more. */
    fun extend(): Boolean
}

/** A network that downloads (and shares) files. */
interface TransferEngine {
    val network: NetworkId
    val status: StateFlow<EngineStatus>
    val transfers: StateFlow<List<TransferInfo>>

    fun start()
    fun stop()

    /** True when this engine can download [link]. */
    fun accepts(link: ParsedLink): Boolean

    /** Queues a download and returns its transfer id. */
    suspend fun add(link: ParsedLink): String

    fun pause(id: String)
    fun resume(id: String)
    fun remove(id: String, deleteFiles: Boolean)
}
