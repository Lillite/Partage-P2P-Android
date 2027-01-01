package fr.lillite.partage.core.index

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.SearchExpr
import fr.lillite.partage.core.SearchQuery

/** One torrent of a local index (the DHT index of the BitTorrent engine), as the store keeps it. */
data class IndexedTorrent(
    val hash: String,
    val name: String,
    val size: Long,
    val files: Int,
    val paths: List<String> = emptyList(),
    val seen: Long = System.currentTimeMillis(),
    val kind: String? = null,
    val seeds: Int? = null,
    val peers: Int? = null,
    val scraped: Long? = null,
    /** RS-69: when the torrent was first seen ([seen] is the last time); null for entries older than RS-69 (then [seen]). */
    val first: Long? = null,
    /** RS-63: scrapes in a row that found no source at all (0 once one is found again). */
    val deadScrapes: Int = 0,
    /** RS-63: since when no scrape found a source (the first of those scrapes); null while alive. */
    val deadSince: Long? = null,
    /**
     * RS-62: the other versions of the same content (same files and sizes, or the v1 and v2 of a
     * hybrid), grouped under this one by a search; never stored.
     */
    val versions: List<IndexedTorrent> = emptyList(),
    /** RS-97: the date the list it came from gives (its own « added » or « created »), never overwritten by the import; null if none. */
    val published: Long? = null,
) {
    /** Sources known from the last swarm reading (0 before). */
    val sources: Int get() = (seeds ?: 0) + (peers ?: 0)

    /** RS-69: first seen (the time it entered the index when older than RS-69). */
    val firstSeen: Long get() = first ?: seen

    /** RS-63: no source at [IndexQuality.DEAD_AFTER] scrapes in a row; it comes back to life with the first source found. */
    val dead: Boolean get() = deadScrapes >= IndexQuality.DEAD_AFTER

    /**
     * RS-58: known by its name only (announced in the DHT or given by a site), its metadata not
     * read yet: no file list, and replaced as soon as the metadata arrives.
     */
    val nameOnly: Boolean get() = files == 0
}

/**
 * RS-68: what a search asks of the index. The filters are applied by the store itself, so a page
 * of results is never emptied afterwards by the search screen's own filters.
 */
data class IndexQuery(
    val text: String,
    val minSize: Long? = null,
    val maxSize: Long? = null,
    /** Kinds of content wanted ([ContentKind] names); empty = all. */
    val kinds: Set<String> = emptySet(),
    val minSources: Int = 0,
    val minComplete: Int = 0,
    /** A file extension one of the files must have (without the dot). */
    val extension: String? = null,
    /** Only torrents seen since this time (ms), 0 = any. */
    val seenSince: Long = 0,
    /** RS-31/RS-58: only torrents whose metadata was read (never a « name only » one). */
    val withFiles: Boolean = false,
    /** RS-31: hashes left out (the user's own torrents, never given to others). */
    val excluded: Set<String> = emptySet(),
    /** RS-97: only torrents imported from this list (applied by the SQLite store; the memory store keeps no origin). */
    val origin: String? = null,
    /** RS-114: only v1 hashes (40 hexadecimal), as other users' versions read them; applied by the store, so pages keep their size. */
    val v1Only: Boolean = false,
) {
    val expr: SearchExpr by lazy { SearchExpr.parse(text) }

    /** The filters, checked on one torrent (the memory store and the last checks of the SQLite one). */
    fun accepts(t: IndexedTorrent): Boolean = sizeOk(t) && sourcesOk(t) && kindOk(t) && extensionOk(t) && t.seen >= seenSince && shareOk(t)

    private fun shareOk(t: IndexedTorrent) = (!withFiles || t.files > 0) && t.hash !in excluded && (!v1Only || t.hash.length == V1_HEX)

    private fun sizeOk(t: IndexedTorrent) = (minSize == null || t.size >= minSize) && (maxSize == null || t.size <= maxSize)

    private fun sourcesOk(t: IndexedTorrent) = t.sources >= minSources && (t.seeds ?: 0) >= minComplete

    private fun kindOk(t: IndexedTorrent) = kinds.isEmpty() || t.kind in kinds

    private fun extensionOk(t: IndexedTorrent): Boolean {
        val ext = extension?.trim()?.trimStart('.')?.lowercase()?.takeIf { it.isNotEmpty() } ?: return true
        return (t.paths + t.name).any { it.lowercase().endsWith(".$ext") }
    }

    companion object {
        /** The unified search's query, with the filters the index can apply. */
        fun of(q: SearchQuery): IndexQuery = IndexQuery(
            text = q.text,
            minSize = q.minSize,
            maxSize = q.maxSize,
            kinds = kindsOf(q.category),
            minSources = q.minSources.coerceAtLeast(0),
            minComplete = q.minComplete.coerceAtLeast(0),
            extension = q.extension,
        )

        /** The kinds of a category (ALL = every kind, unknown ones included). */
        fun kindsOf(c: Category): Set<String> =
            if (c == Category.ALL) emptySet() else ContentKind.entries.filter { it.category == c }.map { it.name }.toSet()
    }
}

/** RS-64: where an index keeps its torrents (SQLite FTS5 on disk, or memory when SQLite cannot load). */
// One function per operation of the cahier RS on the index (search, upkeep, freshness, export):
// the contract stays in one place, the two stores and the facade implement it whole.
@Suppress("TooManyFunctions")
interface TorrentStore : AutoCloseable {
    /** Short name of the engine, shown in Outils (« SQLite FTS5 » or « mémoire »). */
    val engine: String
    val size: Int
    operator fun contains(hash: String): Boolean
    fun get(hash: String): IndexedTorrent?

    /** RS-58: known with its metadata (files read), as opposed to absent or « name only ». */
    fun hasMetadata(hash: String): Boolean = get(hash)?.nameOnly == false

    /** RS-58: takes a torrent out (a « name only » entry that turned out private or banned); false if absent. */
    fun remove(hash: String): Boolean

    /** Adds a torrent not yet known; false if it was already there. */
    fun put(t: IndexedTorrent): Boolean

    /**
     * RS-58: puts [t] in place of the torrent of the same hash (a « name only » entry whose
     * metadata just arrived), or adds it; false when it could not be written.
     */
    fun replace(t: IndexedTorrent): Boolean

    /** Many at once, in one transaction (import); the number really added. */
    fun putAll(ts: Sequence<IndexedTorrent>): Int = ts.count { put(it) }

    /**
     * RS-97, RS-110: an imported list. A torrent already known gets one entry still: it keeps the
     * longest valid name and the newest swarm reading, never loses metadata read in the swarm, and
     * remembers every list it came from ([origin] here). Once [room] torrents are kept, the new
     * ones wait, but those already known are still merged and linked. The number really added.
     */
    fun mergeAll(ts: Sequence<IndexedTorrent>, origin: String, room: Int = Int.MAX_VALUE): Int = putAll(ts.filter { size < room })

    /** RS-97: the imported lists a torrent came from. */
    fun originsOf(hash: String): List<String> = emptyList()

    /** RS-112: the lists each of [hashes] came from (none for a torrent seen only in the DHT). */
    fun originsOfAll(hashes: Collection<String>): Map<String, List<String>> = emptyMap()

    /** RS-101: the exact .torrent of each hash, when a list gave it (kept on disk only). */
    fun putLinks(links: Map<String, String>) = Unit

    /** RS-101: the .torrent kept for each of [hashes] (none for most). */
    fun linksOfAll(hashes: Collection<String>): Map<String, String> = emptyMap()

    /** RS-104: tops the queue of imported torrents to enrich up to [limit] waiting, best first (once a day). */
    fun fillEnrichment(limit: Int, now: Long): Int = 0

    /** RS-104: the next [limit] to enrich, each with whether its metadata is still to come; nothing marked. */
    fun peekEnrichment(limit: Int, names: Boolean, sources: Boolean): List<Pair<String, Boolean>> = emptyList()

    /** RS-104: [hashes] asked at [now]; the trackers know no source of [empty] (one more empty reading). */
    fun enrichmentAsked(hashes: Collection<String>, empty: Collection<String>, now: Long) = Unit

    /** RS-104: waiting, and asked within 30 days. */
    fun enrichmentCounts(): Pair<Int, Int> = 0 to 0

    /** RS-104: what waits for a torrent no list brings any more goes. */
    fun pruneEnrichment() = Unit

    /** RS-97: every imported list, with its torrents. */
    fun origins(): List<ListOrigin> = emptyList()

    /** RS-99: the list [name] is in the index (not being removed). */
    fun hasOrigin(name: String): Boolean = origins().any { it.name == name }

    /** RS-99: torrents some list brought (never trimmed by the index itself: the user chose them, a list is removed as a whole). */
    val listed: Int get() = 0

    /** RS-97: forgets a list: its torrents that came from no other list go; the number of torrents taken out. */
    fun removeOrigin(name: String): Int = 0

    /**
     * RS-10, RS-63, RS-69: records a swarm reading. No source: one more empty scrape in a row (dead
     * after [IndexQuality.DEAD_AFTER]); a source: alive again, and seen now.
     */
    fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long): Boolean

    /** RS-69: torrents seen again (sampled or announced once more): their « last seen » moves to [at]; the number moved. */
    fun touch(hashes: Collection<String>, at: Long): Int = 0

    /**
     * RS-69: hashes whose swarm was read longest ago (never read first), at most [limit], among the
     * torrents with their metadata, scraped before [before]; with [minSources] above 0, only those
     * that had that many sources (the popular ones, read again more often).
     */
    fun stalest(limit: Int, before: Long, minSources: Int = 0): List<String> = emptyList()

    /** RS-72: counts shown on the Index page. */
    fun counts(now: Long = System.currentTimeMillis()): IndexCounts = IndexCounts(total = size)

    /** RS-72: the newest torrents (with their metadata) of the given kinds (all kinds when empty). */
    fun newest(limit: Int, kinds: Set<String> = emptySet()): List<IndexedTorrent> = emptyList()

    /**
     * RS-71: writes a copy of the whole index into [file] (an index the app can read back), without
     * the torrents of [leaveOut] (the user's own, never given away, RS-31); the number written.
     */
    fun exportTo(file: java.io.File, leaveOut: Set<String> = emptySet()): Int = error("export impossible : $engine")
    fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent>

    /** Keeps the [max] torrents most worth keeping: the dead go first, then those never found with a source, the oldest first (RS-63, RS-70). */
    fun trimTo(max: Int)
    fun clear()

    /** Bytes the store takes on disk (0 for memory). */
    val diskBytes: Long
}

/** RS-97: one imported list: its name, the torrents that came from it, its first and last import. */
data class ListOrigin(
    val name: String,
    val torrents: Int,
    val first: Long,
    val last: Long,
    /** RS-111: its torrents shown with a pastille (suspect, RS-61/RS-96). */
    val suspect: Int = 0,
)

/** RS-72: the key of [IndexCounts.byKind] (and of [TorrentStore.newest]) for torrents without a kind. */
const val UNKNOWN_KIND = "UNKNOWN"

/** RS-72: what the Index page shows about the index as a whole. */
data class IndexCounts(
    val total: Int = 0,
    /** With their metadata read (the others are « name only », RS-58). */
    val withFiles: Int = 0,
    val nameOnly: Int = 0,
    /** RS-63: dead (no source at several scrapes in a row). */
    val dead: Int = 0,
    /** With at least one source at the last reading. */
    val alive: Int = 0,
    /** Swarm read at least once (RS-10). */
    val scraped: Int = 0,
    /** First seen in the last 24 hours (RS-69). */
    val newToday: Int = 0,
    /** Torrents with their files by kind of content ([fr.lillite.partage.core.ContentKind] names; no kind under [UNKNOWN_KIND]), what the Index page browses. */
    val byKind: Map<String, Int> = emptyMap(),
    /** RS-61: marked suspect when they entered the index (those of earlier versions are not counted). */
    val suspect: Int = 0,
)

private const val V1_HEX = 40
