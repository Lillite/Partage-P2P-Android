package fr.lillite.partage.core.feed

/**
 * How a network plugs into the Flux (cahier, architecture multi-réseaux). A connector reads the
 * sources of its network at their own pace (the site's rhythm and its anti-overload rules stay
 * its business) and hands over [FeedItem]s; the screen, the search, the alerts and the rules then
 * work the same for every network. BitTorrent is the first; Usenet, DDL, IRC and eMule follow.
 */
interface FeedConnector {
    val network: FeedNetwork

    /** The sources it currently reads, for the filters, folders and health (FX-12, FX-15). */
    fun sources(): List<FeedSourceInfo>

    /** The items it holds now (already fetched by its own schedule), for [FeedHub.collect]. */
    fun latest(): List<FeedItem>
}

/** A source as the Flux shows it: name, state, last and next reading, last error (FX-15). */
data class FeedSourceInfo(
    val id: String,
    val name: String,
    val network: FeedNetwork,
    val enabled: Boolean = true,
    /** A site with an account (private tracker): read-only by default, never overloaded. */
    val account: Boolean = false,
    val lastRead: Long = 0,
    val nextRead: Long = 0,
    val lastMillis: Long = 0,
    val itemCount: Int = 0,
    val error: String? = null,
    /** FX-28: [error] is a check a person must pass (Cloudflare, captcha, sign-in): the page to open for it. */
    val verifyUrl: String? = null,
    /** An anti-overload pause in progress (429/503), until this time. */
    val pausedUntil: Long = 0,
    /**
     * RS-148: the source this one is a part of (an eD2k server of the live eD2k origin): offered in
     * the filters, never in the list of sources to manage; masked with its [parent].
     */
    val parent: String? = null,
)

/**
 * Gathers the connectors into one Flux: each collection hands their latest items to the
 * [FeedStore] (new ones only count once) and checks them against the alerts of the [FeedBook].
 */
class FeedHub(val store: FeedStore, val book: FeedBook, private val connectors: () -> List<FeedConnector>) {
    fun sources(): List<FeedSourceInfo> = connectors().flatMap { runCatching { it.sources() }.getOrDefault(emptyList()) }

    /** Takes in what the connectors hold; returns the alerts hit, for the notifications. */
    @Synchronized fun collect(): Map<FeedAlert, List<FeedItem>> = collectFull().alerts

    /** What a collection brought: the alerts hit and the items never seen before (for the rules, lot 3). */
    data class Collected(val alerts: Map<FeedAlert, List<FeedItem>>, val fresh: List<FeedItem>)

    @Synchronized fun collectFull(): Collected {
        val incoming = connectors().flatMap { runCatching { it.latest() }.getOrDefault(emptyList()) }
        // the items received before the Flux checked names, looked at once (per start, and once for good)
        // once per start: the file left missing tries again at the next one
        if (!swept) {
            swept = true
            runCatching { store.sweepBanned() }
        }
        val fresh = store.add(incoming)
        purge(force = false)
        return Collected(book.checkAlerts(fresh), fresh)
    }

    /** RS-181: the items received before the filter were looked at (once per start, and once for good). */
    @Volatile private var swept = false

    /** RS-177: when the part of each source was last kept (it reads every provenance: at most once an hour). */
    @Volatile private var trimmedAt = 0L

    /**
     * Keeps the history within the user's choice (FX-16; forever by default). RS-177: the part of
     * each source at once when [force] (a setting changed), else at most once an hour.
     */
    fun purge(force: Boolean = true): Int {
        val gone = store.purge(book.settings.retentionDays)
        val now = System.currentTimeMillis()
        if (!force && now - trimmedAt < TRIM_EVERY_MS) return gone
        trimmedAt = now
        return gone + store.trimSources(book.settings.perSource)
    }

    private companion object {
        const val TRIM_EVERY_MS = 3_600_000L
    }
}
