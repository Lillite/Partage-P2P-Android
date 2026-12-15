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
) {
    /** Sources known from the last swarm reading (0 before). */
    val sources: Int get() = (seeds ?: 0) + (peers ?: 0)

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
) {
    val expr: SearchExpr by lazy { SearchExpr.parse(text) }

    /** The filters, checked on one torrent (the memory store and the last checks of the SQLite one). */
    fun accepts(t: IndexedTorrent): Boolean = sizeOk(t) && sourcesOk(t) && kindOk(t) && extensionOk(t) && t.seen >= seenSince && shareOk(t)

    private fun shareOk(t: IndexedTorrent) = (!withFiles || t.files > 0) && t.hash !in excluded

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
    fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long): Boolean
    fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent>

    /** Keeps the [max] most recently seen torrents. */
    fun trimTo(max: Int)
    fun clear()

    /** Bytes the store takes on disk (0 for memory). */
    val diskBytes: Long
}
