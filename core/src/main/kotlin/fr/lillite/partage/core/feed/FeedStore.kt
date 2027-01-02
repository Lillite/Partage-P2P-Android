package fr.lillite.partage.core.feed

import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File

/**
 * Every item the Flux received (FX-1, FX-16). Kept forever by default ([purge] with 0).
 *
 * PF-E7: kept in a SQLite base next to [file] (`flux.db` for `flux.jsonl`), so that the memory the
 * Flux takes does not grow with it: a log of an earlier version is converted once, without loss
 * ([FeedDb]). Where SQLite cannot open, the Flux stays in memory with its log, as before ([FeedLog]).
 *
 * Thread-safe; nothing here touches the network: the search (FX-2) runs on what was received.
 */
class FeedStore(private val file: File, clock: () -> Long = System::currentTimeMillis) {
    private val backend: FeedBackend = FeedDb.open(file, clock)
        // the base is there but does not open now: what comes meanwhile goes to a log of its own,
        // merged into the base at the next start (the log of an earlier version is never written again)
        ?: if (FeedDb.baseOf(file).exists()) FeedLog(FeedDb.fallbackOf(file), clock) else FeedLog(file, clock)

    /** PF-E7: the Flux is in SQLite (false: in memory, SQLite could not open here). */
    val onDisk: Boolean get() = backend is FeedDb

    /** Changes at each write, so that a reader knows when to read again. */
    val version: Long get() = backend.version

    val size: Int get() = backend.size

    /** Bytes the Flux takes on the phone (FX-16). */
    val diskBytes: Long get() = backend.diskBytes

    fun get(key: String): FeedItem? = backend.get(key)

    /** Every item, in the order they came. PF-E7: a list of the whole Flux; [query] with a limit reads less. */
    fun all(): List<FeedItem> = backend.all()

    /**
     * Adds what a source brought. An item already known only gains this new provenance (FX-1);
     * its read and favourite states stay. Returns the releases never received before, for the
     * alerts (one that was purged or cleared and comes back is listed again, not returned).
     */
    fun add(incoming: List<FeedItem>): List<FeedItem> {
        // RS-181: a name of child abuse material never enters the Flux, whatever the source (no setting)
        val allowed = incoming.filterNot { fr.lillite.partage.core.Classifier.isBanned(it.title) }
        if (!roomLeft()) {
            // RS-178: under the room an import leaves, the Flux stops growing; what it holds still gains its new sources
            full = true
            val held = backend.keysPresent(allowed.map { it.key })
            return backend.add(allowed.filter { it.key in held })
        }
        full = false
        return backend.add(allowed)
    }

    /**
     * RS-178: whether the phone still has the room an import leaves (ImportSpace: 1 Gio or 5 %);
     * false stops the Flux growing. Always true until the app gives it.
     */
    @Volatile var roomLeft: () -> Boolean = { true }

    /** RS-178: the last items were refused for the room (shown by the screen). */
    @Volatile var full = false
        private set

    /** RS-178: the items of each source (an item of several sources counts for each), counted again only when the Flux changed. */
    fun countBySource(): Map<String, Int> {
        val v = backend.version
        counted?.let { (at, map) -> if (at == v) return map }
        return backend.countUnder("").also { counted = v to it }
    }

    @Volatile private var counted: Pair<Long, Map<String, Int>>? = null

    /**
     * Takes out, once, the items with a name of the protection filter received before the Flux
     * checked them (it is kept forever); a file beside the Flux says it was done. Only the base on
     * disk needs it: the log is filtered as it is read, and so is what a base takes in from a log.
     * The file is written once every such item is really gone. Returns the items gone.
     */
    fun sweepBanned(): Int {
        val done = File(file.path + ".filtre-v1")
        if (!onDisk || done.exists()) return 0
        val banned = walk(null).filter { fr.lillite.partage.core.Classifier.isBanned(it.title) }.map { it.key }.toList()
        banned.forEach { backend.remove(it) }
        if (banned.all { backend.get(it) == null }) runCatching { done.writeTextAtomically("1\n") }
        return banned.size
    }

    /** Changes the state of some items (read, favourite, later, hidden). */
    fun change(keys: Collection<String>, f: (FeedItem) -> FeedItem) = backend.change(keys, f)

    fun markRead(keys: Collection<String>, read: Boolean = true) = backend.markRead(keys, read)
    fun setFavorite(key: String, on: Boolean) = change(listOf(key)) { it.copy(favorite = on) }
    fun setLater(key: String, on: Boolean) = change(listOf(key)) { it.copy(later = on) }
    fun setHidden(keys: Collection<String>, on: Boolean) = backend.setHidden(keys, on)

    /**
     * « Tout marquer lu » (FX-6): every item the filter shows, or older than [olderThan] when
     * given; items only from [muted] sources (masked from the list) are left as they are.
     */
    fun markAllRead(filter: FeedFilter = FeedFilter(), olderThan: Long = 0, muted: Set<String> = emptySet()) =
        backend.markAllRead(filter, olderThan, muted)

    /** False for an item that only comes from sources masked from the list (FX-12), unless one is asked for. */
    fun shown(i: FeedItem, filter: FeedFilter, muted: Set<String>) = feedShown(i, filter, muted)

    /** The items the filter keeps, sorted (FX-4, FX-5), the first [limit] of them. */
    fun query(filter: FeedFilter = FeedFilter(), sort: FeedSort = FeedSort.DATE, limit: Int = Int.MAX_VALUE): List<FeedItem> =
        backend.query(filter, sort, limit)

    /** Unread items per source, for the counts of the feeds (FX-12); a source named twice in an item counts it once. */
    fun unreadBySource(): Map<String, Int> = backend.unreadBySource()

    @Volatile private var servers: Pair<Long, Map<String, Int>>? = null

    /**
     * RS-148: the items of each eD2k server of the Flux (by its source id), read again at most once a
     * [SERVERS_MS]: the Flux keeps them after the live feed has forgotten them, and after a restart.
     */
    fun serverCounts(now: Long = System.currentTimeMillis()): Map<String, Int> {
        servers?.takeIf { now - it.first in 0 until SERVERS_MS }?.let { return it.second }
        return backend.countUnder(LiveFeedConnector.serverSourceId("")).also { servers = now to it }
    }

    /** Unread items in the list (FX-25 badge), those of masked sources left out. */
    fun unread(muted: Set<String> = emptySet()): Int = backend.unread(muted)

    /** The categories seen, for the filter (FX-4). */
    fun categories(): List<String> = backend.categories()

    /**
     * Drops what is older than [retentionDays] (FX-16; 0 keeps everything, the default).
     * Favourites and « à voir plus tard » always stay (FX-7).
     */
    fun purge(retentionDays: Int): Int = backend.purge(retentionDays)

    /** RS-177: at most [cap] items of each source (0: no limit, the default), favourites and « plus tard » kept. */
    fun trimSources(cap: Int): Int = backend.trimSources(cap)

    /** Forgets every item (from the settings, after a confirmation). False when a damaged base is only emptied at the next start. */
    fun clear(): Boolean = backend.clear().also {
        // the log of an earlier version still beside the base would bring them back if the base had to be made again
        if (onDisk) file.delete()
    }

    /** RS-79: forgets one item for good (a torrent whose metadata showed it private or banned), favourite or not. */
    fun remove(key: String): Boolean = backend.remove(key)

    /** Forgets the items of a source the user removed, except favourites. */
    fun forgetSource(sourceId: String) = backend.forgetSource(sourceId)

    /** RS-43: how many torrents of the Flux have their sources, size and files known. */
    fun completeness(): Completeness = backend.completeness()

    /**
     * PF-E7: the list of the Flux screen, by pages (FX-4, FX-5, FX-11): what [query] keeps, those
     * only from [muted] sources left out, each feed's items together when [bySource].
     */
    fun rows(filter: FeedFilter = FeedFilter(), sort: FeedSort = FeedSort.DATE, muted: Set<String> = emptySet(), bySource: Boolean = false): FeedRows =
        backend.rows(filter, sort, muted, bySource)

    /** PF-E7: every item in the order they came, read by pages (the Flux is never held whole). */
    fun everything(): Sequence<FeedItem> = walk(null)

    /**
     * PF-E7: the items received at [since] or later, the newest first, ties in the order they
     * came; read by pages.
     */
    fun newest(since: Long): Sequence<FeedItem> = walk(since)

    /**
     * PF-E7: the Flux written as the log of the earlier versions ([log] and its known keys next to
     * it), for a backup: a copy that holds together even while the Flux keeps receiving, read again
     * as any log of an earlier version. False, nothing left behind, when it passes [maxBytes] (a file).
     */
    fun exportLog(log: File, maxBytes: Long): Boolean {
        val known = File(log.path + KNOWN_SUFFIX)
        val db = backend as? FeedDb
        val written = db != null && runCatching { db.exportTo(log, known, maxBytes) }.getOrDefault(false)
        if (!written) {
            log.delete()
            known.delete()
        }
        return written
    }

    private fun walk(since: Long?): Sequence<FeedItem> {
        val db = backend as? FeedDb
        if (db == null) {
            val all = backend.all()
            val kept = if (since == null) all else all.filter { it.received >= since }.sortedByDescending { it.received }
            return kept.asSequence()
        }
        return sequence {
            var after: FeedDb.Walked? = null
            while (true) {
                val page = db.walk(since, after, PAGE)
                page.forEach { yield(it.item) }
                if (page.size < PAGE) break
                after = page.last()
            }
        }
    }

    companion object {
        const val DAY_MS = 24 * 3_600_000L

        /** Next to the log: the keys of every release ever received, one a line (FX-16). */
        const val KNOWN_SUFFIX = ".cles"

        /** RS-148: how long [serverCounts] is kept. */
        const val SERVERS_MS = 60_000L

        /** PF-E7: items read at once by [everything] and [newest]. */
        private const val PAGE = 500
    }
}
