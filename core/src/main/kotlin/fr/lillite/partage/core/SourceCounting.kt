package fr.lillite.partage.core

import kotlinx.coroutines.sync.withLock

/**
 * RS-26, RS-27: sources counted for the BitTorrent results that came without any (most sites
 * give a magnet only): the public trackers' UDP scrape and the DHT's BEP 33 scrape, asked for a
 * whole page of hashes at once. The search adds what they find to the result, as one more report.
 */
fun interface SourceCounter {
    /** Seeds and peers (seeds included) of the torrents of [hashes] (40 hex characters) that are known. */
    suspend fun count(hashes: List<String>): Map<String, Counted>
}

/** Sources found for one torrent: [peers] counts every peer, seeds included. */
data class Counted(val seeds: Int, val peers: Int)

object SourceCounting {
    /** Hashes asked in one round (one UDP scrape packet: BEP 15 allows 74). */
    const val BATCH = 74

    /** Wait between two rounds: the hashes of a page arrive together. */
    const val ROUND_MS = 1_500L

    /** Hashes counted per search at most: the first pages, the ones read (about 14 rounds). */
    const val MAX_PER_SEARCH = 1_000

    /** Once every source has answered, the counting goes on this long at most (the search shows « finished » then). */
    const val AFTER_END_MS = 60_000L

    /**
     * The hash to count for [hit] from [source], or null. Only a public magnet of a source without
     * account: a hash given by a private tracker or a site with an account never goes to the
     * public trackers nor to the DHT (it would announce a private torrent to everyone).
     */
    fun countable(hit: SearchHit, source: SearchSource, sourceCountable: Boolean = source.countable): String? {
        if (hit.network != NetworkId.BITTORRENT || hit.sources > 0 || !sourceCountable) return null
        val m = Links.parse(hit.link) as? ParsedLink.Magnet
        val hash = m?.infoHash?.takeUnless { PrivateTrackers.isPrivate(false, m.trackers) }
        return hash?.hex
    }

    /** The report that carries the sources found, merged with the result of the same hash ([hex] is its hash). */
    fun report(of: SearchHit, hex: String, c: Counted): SearchHit = SearchHit(
        title = of.title,
        size = of.size,
        // the site's own magnet (name, trackers): this report becomes the best link once it has the most sources
        link = of.link,
        network = NetworkId.BITTORRENT,
        origin = fr.lillite.partage.core.i18n.Texts.get("unified.countedSources"),
        id = ContentId.BtInfoHash(hex),
        sources = c.peers.coerceAtLeast(c.seeds),
        completeSources = c.seeds,
        counted = true,
    )

    /**
     * The hash of [hit] when it came from where it must stay private (a site with an account, an
     * indexer, a private tracker's magnet): that hash is never counted, even if a public site gives it too.
     */
    fun keptPrivate(hit: SearchHit, source: SearchSource, sourceCountable: Boolean = source.countable): String? {
        val hex = (hit.id as? ContentId.BtInfoHash)?.hex ?: (Links.parse(hit.link) as? ParsedLink.Magnet)?.infoHash?.hex
        if (hex == null || hit.network != NetworkId.BITTORRENT) return null
        val m = Links.parse(hit.link) as? ParsedLink.Magnet
        return hex.takeIf { !sourceCountable || (m != null && PrivateTrackers.isPrivate(false, m.trackers)) }
    }

    /**
     * RS-43: one pace for every counting of the app, the searches' and the Flux's: one round at a
     * time, the searches first, and a round of the Flux never sooner than [ROUND_MS] after the last
     * one ended.
     */
    val pace = CountPace()

    /** A search asks for counting only when one of its sources may give countable results. */
    fun worthCounting(sources: List<SearchSource>, notCountable: Set<String> = emptySet()): Boolean =
        sources.any { it.network == NetworkId.BITTORRENT && it.countable && it.name !in notCountable }
}

/**
 * RS-43: the counting rounds of the whole app go through here one at a time (the trackers and the
 * DHT see one client, never two countings side by side). The search keeps its priority: its round
 * runs as soon as the one before ends. A background round (the Flux) waits outside the lock until
 * [SourceCounting.ROUND_MS] after the last round ended, and steps aside ([background] gives null)
 * while a search's round is running or waiting, or one ended less than twice [SourceCounting.ROUND_MS]
 * ago: the Flux only fills the gaps between searches. [clock] and [sleep] are the tests' own time.
 */
class CountPace(
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    private val lock = kotlinx.coroutines.sync.Mutex()

    /** Searches' rounds running or waiting for the lock. */
    private val foreground = java.util.concurrent.atomic.AtomicInteger()

    @Volatile private var lastEnd = 0L

    /** When a search's round last ended (null: none yet). */
    @Volatile private var lastForegroundEnd: Long? = null

    /** Rounds run so far, for the diagnostic and the tests. */
    @Volatile var rounds = 0L
        private set

    /** True while a search counts, waits to, or counted a moment ago: a background round steps aside. */
    fun searchBusy(): Boolean =
        foreground.get() > 0 || lastForegroundEnd?.let { clock() - it < 2 * SourceCounting.ROUND_MS } == true

    /**
     * One round. A search's ([background] false) runs as soon as the lock is free. A background one
     * waits until it may run (see [background]), however long the searches take.
     */
    suspend fun <T> round(background: Boolean, block: suspend () -> T): T {
        if (!background) return foregroundRound(block)
        while (true) {
            background { Ran(block()) }?.let { return it.value }
            sleep(SourceCounting.ROUND_MS)
        }
    }

    /**
     * A background round, or null when it stepped aside for a search (the caller stops its other
     * rounds and comes back at its next pass). The wait for its turn is outside the lock, so a
     * search asking meanwhile goes first.
     */
    suspend fun <T : Any> background(block: suspend () -> T): T? {
        while (true) {
            if (searchBusy()) return null
            val wait = lastEnd + SourceCounting.ROUND_MS - clock()
            if (wait > 0) {
                sleep(wait)
                continue
            }
            lock.lock()
            try {
                // checked again under the lock: a search or another round may have come meanwhile
                if (searchBusy()) return null
                if (lastEnd + SourceCounting.ROUND_MS - clock() <= 0) return run(foreground = false, block)
            } finally {
                lock.unlock()
            }
        }
    }

    private suspend fun <T> foregroundRound(block: suspend () -> T): T {
        foreground.incrementAndGet()
        try {
            return lock.withLock { run(foreground = true, block) }
        } finally {
            foreground.decrementAndGet()
        }
    }

    private suspend fun <T> run(foreground: Boolean, block: suspend () -> T): T {
        try {
            return block()
        } finally {
            rounds++
            lastEnd = clock()
            if (foreground) lastForegroundEnd = lastEnd
        }
    }

    private class Ran<T>(val value: T)
}
