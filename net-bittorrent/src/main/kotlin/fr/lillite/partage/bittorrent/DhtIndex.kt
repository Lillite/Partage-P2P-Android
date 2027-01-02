package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.index.IndexQuery
import fr.lillite.partage.core.index.IndexRanking
import fr.lillite.partage.core.index.IndexText
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import fr.lillite.partage.core.index.TorrentStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The entry as a search result (magnet with its name). RS-61 to RS-63, RS-69: with what the index
 * knows of it (signs of a fake, dead, first and last seen). [group]: the key of the versions it
 * is shown with (RS-62), null alone.
 */
fun DhtEntry.toHit(origin: String, group: String? = null): SearchHit? {
    // RS-114: a v2 hash alone (64 hex, from an imported list) has no v1 identity: shown with its « btmh » magnet
    val v2 = fr.lillite.partage.core.index.isV2Hash(hash) && hash.all { it in '0'..'9' || it in 'a'..'f' }
    val id = Links.btih(hash)
    if (id == null && !v2) return null
    val xt = if (v2) "urn:btmh:1220$hash" else "urn:btih:$hash"
    return SearchHit(
        // RS-58: a torrent known by its name alone (no file list yet, even with a size given) says so.
        title = if (files == 0) "$name$NAME_ONLY" else name, size = size, network = NetworkId.BITTORRENT, origin = origin, id = id,
        link = "magnet:?xt=$xt&dn=" + java.net.URLEncoder.encode(name, "UTF-8"),
        // RS-10: the swarm read from the DHT (BEP 33), 0 until the first scrape
        sources = (seeds ?: 0) + (peers ?: 0), completeSources = seeds ?: 0,
        check = fr.lillite.partage.core.index.IndexQuality.hitCheck(toIndexed()),
        groupKey = group,
    )
}

/**
 * RS-62: the entry and its other versions as results shown together: all of them carry the key of
 * the first (its hash's key), so a site's result of that hash joins them too.
 */
fun DhtEntry.toHits(origin: String, linkOf: (String) -> String? = { null }, listsOf: (String) -> List<String> = { emptyList() }): List<SearchHit> {
    val head = toHit(origin)?.withLists(listsOf(hash))?.withLink(linkOf(hash)) ?: return emptyList()
    if (versions.isEmpty()) return listOf(head)
    // RS-114: a v2 head alone has no v1 key: the first v1 among its versions gives it, else its v2 hash
    val key = head.id?.key ?: versions.firstNotNullOfOrNull { Links.btih(it.hash)?.key } ?: "btmh:$hash"
    // RS-112: each version with its own lists (another torrent, from the DHT or another list)
    return listOf(head.copy(groupKey = key)) + versions.mapNotNull { v -> v.toHit(origin, key)?.withLists(listsOf(v.hash))?.withLink(linkOf(v.hash)) }
}

/** RS-112: the lists a result came from, as a note of its detail (none: unchanged). */
fun SearchHit.withLists(lists: List<String>): SearchHit {
    if (lists.isEmpty()) return this
    val note = fr.lillite.partage.core.i18n.Texts.get(if (lists.size == 1) "index.list" else "index.lists", lists.joinToString(", "))
    return copy(check = check.copy(notes = check.notes + note))
}

/**
 * RS-101: a result whose exact .torrent a list gave downloads from it (its metadata and web seeds
 * at once, no peer needed); its id keeps the hash, so its magnet stays known.
 */
fun SearchHit.withLink(torrent: String?): SearchHit = if (torrent == null) this else copy(link = torrent)

/** RS-58: added to the title of a torrent known by its name only. */
const val NAME_ONLY = fr.lillite.partage.core.NAME_ONLY_MARK

/** One torrent discovered on the DHT, with what its metadata says. */
@Serializable
data class DhtEntry(
    val hash: String,
    val name: String,
    val size: Long,
    val files: Int,
    /** Up to 20 file paths, so a search also finds what is inside a folder torrent. */
    val paths: List<String> = emptyList(),
    val seen: Long = System.currentTimeMillis(),
    /** Kind of content read from the name and the files ([fr.lillite.partage.core.ContentKind]). */
    val kind: String? = null,
    /** RS-10: complete sources and downloaders estimated by a BEP 33 scrape, and when; null before. */
    val seeds: Int? = null,
    val peers: Int? = null,
    val scraped: Long? = null,
    /** RS-69: first seen (null for entries older than RS-69: then [seen]). */
    val first: Long? = null,
    /** RS-63: scrapes in a row without any source, and since when. */
    val deadScrapes: Int = 0,
    val deadSince: Long? = null,
    /** RS-62: the other versions of the same content, gathered by a search; never stored. */
    @kotlinx.serialization.Transient val versions: List<DhtEntry> = emptyList(),
    /** RS-97: the date the imported list gives; null if none. */
    val published: Long? = null,
) {
    fun toIndexed(): IndexedTorrent = IndexedTorrent(
        hash, name, size, files, paths, seen, kind, seeds, peers, scraped, first, deadScrapes, deadSince, versions.map { it.toIndexed() }, published,
    )

    companion object {
        fun of(t: IndexedTorrent): DhtEntry = DhtEntry(
            t.hash, t.name, t.size, t.files, t.paths, t.seen, t.kind, t.seeds, t.peers, t.scraped, t.first, t.deadScrapes, t.deadSince, t.versions.map(::of), t.published,
        )
    }
}

/**
 * Local search index of torrents found by crawling the DHT (BEP 51 samples, BEP 9
 * metadata). It grows on the phone itself: nothing depends on a website.
 *
 * RS-64: kept in SQLite with full-text search ([SqliteTorrentStore], next to [file] as « .db »),
 * as large as the free space allows (RS-70). Where the bundled SQLite cannot load, it stays as
 * before: in memory, stored as JSON lines, the oldest going first once [maxEntries] is reached.
 * The JSON lines of an earlier version are imported once, then kept aside as « .importe ».
 */
// Implements the whole TorrentStore contract (one function per operation of the cahier RS).
@Suppress("TooManyFunctions")
class DhtIndex(
    private val file: File,
    private val maxEntries: Int = 200_000,
    disk: TorrentStore? = SqliteTorrentStore.open(File(file.parentFile, file.nameWithoutExtension + ".db")),
    /** Free space where the index lives (RS-70: its capacity follows it). */
    private val freeBytes: () -> Long = { file.parentFile?.usableSpace ?: 0L },
    /** RS-109: the size of that storage (the import margin of RS-99 is a share of it). */
    private val totalBytes: () -> Long = { file.parentFile?.totalSpace ?: 0L },
    /** RS-109: the size the user chose, read at each look (null: the automatic capacity of RS-70). */
    private val sizeChoice: () -> SizeChoice? = { null },
) {
    /**
     * RS-109: the torrents of the DHT the user wants the index to keep ([wanted], beyond 5 millions
     * too), and the room an import leaves free ([room], RS-99), published together.
     */
    data class SizeChoice(val wanted: Int, val room: fr.lillite.partage.core.index.ImportSpace? = null)

    /**
     * RS-109: with a chosen size, the index stops growing once it is reached or once the free space
     * falls to the import margin (SQLite gives no space back on deleting: nothing is removed for space).
     */
    @Volatile private var full = false

    private val onDisk = disk != null
    private val store: TorrentStore = disk ?: MemoryTorrentStore(file, maxEntries)
    private val json = Json { ignoreUnknownKeys = true }

    /** Torrents added since the capacity was last checked (RS-70: checked every [CAPACITY_EVERY]). */
    private val sinceCheck = java.util.concurrent.atomic.AtomicInteger()

    init {
        if (onDisk) importOld(file, json, store)
    }

    val size: Int get() = store.size

    /** RS-64: « SQLite FTS5 », or « mémoire » where SQLite could not load. */
    val engine: String get() = store.engine

    /** Bytes on disk (the database, or the JSON lines). */
    val diskBytes: Long get() = store.diskBytes

    /** RS-70: torrents of the DHT (those lists brought are not counted) the index may keep now. */
    val capacity: Int get() = capacityFor(choice())

    private fun choice(): SizeChoice? = runCatching(sizeChoice).getOrNull()?.takeIf { it.wanted > 0 }

    /** RS-109: the capacity with [c] chosen (null: automatic). */
    fun capacityFor(c: SizeChoice?): Int {
        if (!onDisk) return maxEntries
        val free = runCatching(freeBytes).getOrDefault(0L)
        if (c == null || c.wanted <= 0) return IndexRanking.capacity(free, floor = maxEntries)
        val margin = (c.room ?: fr.lillite.partage.core.index.ImportSpace({ free }, { runCatching(totalBytes).getOrDefault(0L) })).floor
        return IndexRanking.chosenCapacity(c.wanted, dhtCount, free, margin, floor = maxEntries)
    }

    /** RS-109: the torrents of the DHT in the index (those lists brought are the user's, not counted). */
    val dhtCount: Int get() = runCatching { store.size - store.listed }.getOrDefault(0).coerceAtLeast(0)

    /** RS-109: the torrents seen longest ago that would go at once with [c] chosen (0 when none). */
    fun wouldRemove(c: SizeChoice?): Int {
        val cap = capacityFor(c).toLong()
        val dht = dhtCount.toLong()
        return if (dht > cap) (dht - cap * 9 / 10).toInt() else 0
    }

    operator fun contains(hash: String) = runCatching { hash in store }.getOrDefault(false)

    /** RS-58: known with its metadata (a torrent known by its name only is not: its metadata is still wanted). */
    fun known(hash: String): Boolean = runCatching { store.hasMetadata(hash.lowercase()) }.getOrDefault(false)

    /**
     * Adds a torrent. An entry known by its name only (RS-58, files = 0) is added only if the hash is
     * new; a full entry also takes the place of a « name only » one, keeping its swarm reading.
     */
    fun add(e: DhtEntry): Boolean {
        val h = e.hash.lowercase()
        // RS-60: a name no real torrent carries (too long, control characters, no letter or digit) is refused.
        if (fr.lillite.partage.core.index.IndexQuality.absurdName(e.name) || banned(e.name, e.paths)) {
            if (e.name.isNotBlank()) refused.incrementAndGet()
            // RS-96: a name-only entry whose files, read now, show child abuse material goes at once
            if (e.files > 0 && banned(e.name, e.paths)) remove(h)
            return false
        }
        val entry = e.copy(hash = h, name = e.name.take(300), paths = e.paths.take(20).map { it.take(300) })
        // RS-109: one held back is not in the index: the replacement below finds nothing to replace
        val added = !heldBack(h) && runCatching { store.put(entry.toIndexed()) }.getOrDefault(false)
        if (added) {
            if (onDisk && sinceCheck.incrementAndGet() >= CAPACITY_EVERY) keepWithinCapacity()
            return true
        }
        // Already there (also when a « name only » entry came in between): replaced only if it is one.
        val old = (if (e.files == 0) null else runCatching { store.get(h) }.getOrNull())?.takeIf { it.nameOnly } ?: return false
        val full = entry.toIndexed().let { t -> if (t.seeds == null) t.copy(seeds = old.seeds, peers = old.peers, scraped = old.scraped) else t }
        return runCatching { store.replace(full) }.getOrDefault(false)
    }

    /** RS-58: takes a torrent out (its metadata showed a private or banned torrent). */
    fun remove(hash: String): Boolean = runCatching { store.remove(hash.lowercase()) }.getOrDefault(false)

    /** RS-56: the user's own torrents, searchable here but never given to other users (RS-31). */
    internal val own = OwnTorrents(File(file.parentFile, file.nameWithoutExtension + "-propres.txt"))

    /**
     * RS-30: a public data set imported in one go (names of child abuse material dropped, as
     * always), by chunks, until the index is full (RS-70); [onProgress] gets the number read so
     * far. Imported torrents count as seen now, so the capacity check keeps them like the others.
     * Returns the number added.
     */
    fun importAll(
        torrents: Sequence<IndexedTorrent>,
        now: Long = System.currentTimeMillis(),
        /** RS-71: an index exported by the app keeps its dates (first and last seen); a data set is seen now. */
        keepDates: Boolean = false,
        onProgress: (Int) -> Unit = {},
        /**
         * RS-96, RS-97, RS-110: the name of the list the user chose. Its torrents are merged with
         * those already known and remember it, and an unreadable name enters cleaned, with its
         * pastille, instead of being refused (the DHT keeps the refusal, against poisoning).
         */
        origin: String? = null,
        /** RS-99: rows already in the index from an import cut short: read again (banned ones still taken out), not written. */
        skip: Long = 0,
        /** RS-99: the room a list may take; it stops cleanly short of it ([ImportStats.stoppedForSpace]). */
        space: fr.lillite.partage.core.index.ImportSpace? = null,
        /** RS-99: filled with what this import did (its own, never mixed with another import running meanwhile). */
        stats: ImportStats? = null,
        /**
         * RS-99: called every 10 000 rows while reading, between two chunks written (no lock held,
         * no transaction open): an import may wait there. Never once the import is read.
         */
        between: () -> Unit = {},
    ): Int {
        // RS-99: a list watched by its space has no torrent count limit (the floor of RS-70 does not hold)
        val room = if (space != null && origin != null) Int.MAX_VALUE else (capacity.toLong() + runCatching { store.listed }.getOrDefault(0)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val refused = HashSet<String>()
        var v2 = 0
        val count = ImportCount(skip, space, onProgress, stats, between)
        val clean = torrents.takeWhile { count.next() }.mapNotNull { t ->
            if (count.passedOver()) {
                // RS-96: a banned copy read before the cut is still taken out at the end
                if (refused.size < REFUSED_MAX && banned(t)) refused += t.hash.lowercase()
                return@mapNotNull null
            }
            prepared(t, if (keepDates) t.seen else now, lenient = origin != null, refused)
                // RS-114: the v2 hashes alone this import brings (new ones, whatever the format)
                ?.also { if (fr.lillite.partage.core.index.isV2Hash(it.hash) && it.hash !in this) v2++ }
                ?.also { count.kept() }
        }
        val wrote = writeAll(clean, origin, room)
        val added = wrote.getOrDefault(0)
        // RS-96: a hash shown banned anywhere in the import goes, even if a clean copy of it came first
        refused.forEach { remove(it) }
        lastV2Added = v2.coerceAtMost(added)
        count.finish(wrote.exceptionOrNull(), lastV2Added)
        runCatching { onProgress(count.read) }
        if (onDisk) keepWithinCapacity()
        return added
    }

    /** Writes an import; a failure (a full disk, a broken base) is returned, not thrown. */
    private fun writeAll(clean: Sequence<IndexedTorrent>, origin: String?, room: Int): Result<Int> {
        // RS-97: a list is read to its end once the index is full (its torrents already known are
        // still merged and linked, and every banned one is still taken out)
        if (origin == null) return runCatching { store.putAll(clean.filter { store.size < room }) }
        listImports.incrementAndGet()
        return try {
            runCatching { store.mergeAll(clean, origin, room) }
        } finally {
            listImports.decrementAndGet()
        }
    }

    /** RS-99: what one [importAll] did. */
    class ImportStats {
        /** Rows read, those passed over included. */
        var read = 0L

        /** Rows read that are surely written (an import cut short resumes after them). */
        @Volatile var written = 0L

        var stoppedForSpace = false
        var v2Added = 0

        /** The index could not write (a full disk, a broken base): nothing after [written] is in it. */
        var writeFailure: Throwable? = null
    }

    /**
     * RS-99: the rows of one [importAll]: progress, free space looked at, rows passed over, and the
     * rows surely written (right for a list only: an import without one never resumes) (a list's chunks of [fr.lillite.partage.core.index.SqliteTorrentStore.IMPORT_CHUNK]
     * kept rows are written once full: the chunk before a row is written when that row is asked for).
     */
    private class ImportCount(
        private val skip: Long,
        private val space: fr.lillite.partage.core.index.ImportSpace?,
        private val onProgress: (Int) -> Unit,
        private val stats: ImportStats?,
        private val between: () -> Unit,
    ) {
        var read = 0
            private set
        private var stopped = false
        private var kept = 0
        private var chunkEnd = 0
        private var written = 0
        private val chunk = fr.lillite.partage.core.index.SqliteTorrentStore.IMPORT_CHUNK

        /** One more row; false once the free space floor is reached (that row is not read). */
        fun next(): Boolean {
            if (++read % PROGRESS_EVERY == 0) {
                stats?.written = written.toLong()
                runCatching { onProgress(read) }
                between()
            }
            stopped = space != null && read % SPACE_EVERY == 0 && space.short()
            return !stopped
        }

        /** The row is one of an earlier cut, written already. */
        fun passedOver(): Boolean = (read <= skip).also { if (it) written = read }

        fun kept() {
            if (kept > 0 && kept % chunk == 0) written = chunkEnd
            if (++kept % chunk == 0) chunkEnd = read
        }

        fun finish(failure: Throwable?, v2: Int) {
            stats?.apply {
                // the row that stopped it for space was not read
                read = (if (stopped) this@ImportCount.read - 1 else this@ImportCount.read).toLong()
                // read to its end or stopped for space: every row read was written (the one that stopped it was not)
                written = if (failure == null) (if (stopped) this@ImportCount.read - 1 else this@ImportCount.read).toLong() else this@ImportCount.written.toLong()
                stoppedForSpace = stopped
                v2Added = v2
                writeFailure = failure
            }
        }
    }

    /** RS-99: lists being imported; the index does not trim itself meanwhile (its count of listed torrents is behind). */
    private val listImports = java.util.concurrent.atomic.AtomicInteger()

    /** RS-96: banned on its raw or cleaned name or paths. */
    private fun banned(t: IndexedTorrent): Boolean {
        val quality = fr.lillite.partage.core.index.IndexQuality
        return banned(t.name, t.paths) || banned(quality.cleanName(t.name).orEmpty(), t.paths.mapNotNull { quality.cleanName(it) })
    }

    /** A torrent of an import as the index keeps it; null when refused (bad hash, banned name, or unreadable outside a list). */
    private fun prepared(t: IndexedTorrent, seen: Long, lenient: Boolean, refused: MutableSet<String>): IndexedTorrent? {
        val h = t.hash.lowercase()
        // RS-114: a v1 hash, or a v2 one (64) that only an imported list gives
        if (h.length != 40 && !(h.length == 64 && lenient)) return null
        val quality = fr.lillite.partage.core.index.IndexQuality
        val cleaned = quality.cleanName(t.name)
        val allPaths = t.paths.mapNotNull { quality.cleanName(it) }
        // RS-96: child abuse material is judged on the raw name and paths and on the cleaned ones
        // (control or invisible characters must not hide a banned word); the hash is taken out after the import
        if (banned(t.name, t.paths) || banned(cleaned.orEmpty(), allPaths)) {
            if (refused.size < REFUSED_MAX) refused += h
            return null
        }
        val paths = allPaths.take(20)
        val name = when {
            !quality.absurdName(t.name) -> t.name.take(300)
            lenient -> cleaned
            else -> null
        } ?: return null
        val kind = if (name == t.name) t.kind else fr.lillite.partage.core.Classifier.classify(name).kind.name
        return t.copy(hash = h, name = name, paths = if (lenient) paths.map { it.take(300) } else t.paths.take(20).map { it.take(300) }, seen = seen, kind = kind)
    }

    /** RS-114: v2 hashes alone the last [importAll] added (at most what it added). */
    @Volatile var lastV2Added = 0
        private set

    /** RS-97: the imported lists, with their torrents. */
    fun origins(): List<fr.lillite.partage.core.index.ListOrigin> = runCatching { store.origins() }.getOrDefault(emptyList())

    /** RS-97: the lists a torrent came from. */
    fun originsOf(hash: String): List<String> = runCatching { store.originsOf(hash.lowercase()) }.getOrDefault(emptyList())

    /** RS-99: the list [name] is in the index; null when the index cannot answer. */
    fun hasOrigin(name: String): Boolean? = runCatching { store.hasOrigin(name) }.getOrNull()

    /** RS-97: forgets an imported list (its torrents no other list or the DHT gave go); the number taken out. */
    fun removeOrigin(name: String): Int = runCatching { store.removeOrigin(name) }.getOrDefault(0)

    /** RS-101: keeps the exact .torrent of each hash a list gave. */
    fun putLinks(links: Map<String, String>) = runCatching { store.putLinks(links) }.getOrDefault(Unit)

    /** RS-101: the .torrent kept for each of [hashes]. */
    fun linksOf(hashes: Collection<String>): Map<String, String> = runCatching { store.linksOfAll(hashes) }.getOrDefault(emptyMap())

    /** RS-104: the imported torrents to enrich (see [TorrentStore.fillEnrichment]); null when the fill failed (tried again at the next round, not the next day). */
    fun fillEnrichment(limit: Int, now: Long): Int? = runCatching { store.fillEnrichment(limit, now) }.getOrNull()

    fun peekEnrichment(limit: Int, names: Boolean, sources: Boolean): List<Pair<String, Boolean>> =
        runCatching { store.peekEnrichment(limit, names, sources) }.getOrDefault(emptyList())

    fun enrichmentAsked(hashes: Collection<String>, empty: Collection<String>, now: Long) = runCatching { store.enrichmentAsked(hashes, empty, now) }.getOrDefault(Unit)

    fun enrichmentCounts(): Pair<Int, Int> = runCatching { store.enrichmentCounts() }.getOrDefault(0 to 0)

    fun pruneEnrichment() = runCatching { store.pruneEnrichment() }.getOrDefault(Unit)

    /** RS-112: the lists each of [hashes] came from (empty when the index cannot tell). */
    fun listsOf(hashes: Collection<String>): Map<String, List<String>> = runCatching { store.originsOfAll(hashes) }.getOrDefault(emptyMap())

    /** RS-111: [removeOrigin] asked from the screen, whose failure is told instead of « 0 removed ». */
    fun removeOriginOrFail(name: String): Int = store.removeOrigin(name).also { pruneEnrichment() }

    /**
     * RS-109: a chosen size reached, or no room left above the import margin: nothing new enters.
     * Looked at again now and then: space freed, or a larger size chosen, lets it grow again.
     */
    private fun heldBack(hash: String): Boolean {
        if (!full || !onDisk || hash in this) return false
        if (sinceCheck.incrementAndGet() >= CAPACITY_EVERY) keepWithinCapacity()
        return true
    }

    /** RS-70: past the capacity, the torrents seen longest ago go (10 % below it), by bounded steps. */
    fun keepWithinCapacity() {
        sinceCheck.set(0)
        val c = choice()
        val cap = capacityFor(c).toLong()
        // RS-109: a chosen size stops the growth at its limit (the space taken by SQLite is not given back by deleting)
        full = c != null && dhtCount >= cap
        // RS-99: what lists brought is the user's choice, not counted nor trimmed here (a list goes as a whole);
        // while a list is imported, its count is behind: no trimming until it is done
        if (listImports.get() > 0) return
        val listed = runCatching { store.listed }.getOrDefault(0)
        // RS-109: past a chosen size made smaller (asked to the user first), or past the automatic one
        if (store.size - listed > cap) runCatching { store.trimTo((cap * 9 / 10 + listed).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
    }


    /**
     * RS-64 to RS-68. On disk: FTS5 with equivalences (s01e02 = 1x02, VF = french…), then part of a
     * word, then corrected spelling; the filters are applied by the index. In memory: as before
     * (every term as part of the text), with the same filters and ranking.
     */
    fun search(q: IndexQuery, limit: Int = 500, offset: Int = 0): List<DhtEntry> =
        if (IndexText.norm(q.text).isEmpty()) emptyList() else runCatching { store.search(q, limit, offset).map(DhtEntry::of) }.getOrDefault(emptyList())

    /** The same search, as answered to another user of the app who asks ([fr.lillite.partage.core.SharedIndex]). */
    fun shared(text: String, limit: Int, offset: Int): List<fr.lillite.partage.core.SharedIndex.Entry> =
        // RS-31/RS-58: only torrents whose metadata was read, never the user's own; filtered by the
        // store itself, so pages keep their size and offsets stay right.
        // RS-114: v2 hashes stay on the phone (other users' versions read v1 hashes only)
        search(IndexQuery(text, withFiles = true, excluded = own.snapshot(), v1Only = true), limit, offset).map {
            fr.lillite.partage.core.SharedIndex.Entry(it.hash, it.name, it.size, it.files, it.kind, it.paths.take(3), it.seeds, it.seen)
        }

    fun get(hash: String): DhtEntry? = runCatching { store.get(hash)?.let(DhtEntry::of) }.getOrNull()

    /** RS-60: names refused since the start (absurd, see [fr.lillite.partage.core.index.IndexQuality.absurdName]). */
    val refused = java.util.concurrent.atomic.AtomicLong()

    /** RS-69: torrents seen again (sampled or announced once more): their « last seen » moves to now. */
    fun touch(hashes: Collection<String>, at: Long = System.currentTimeMillis()): Int = runCatching { store.touch(hashes, at) }.getOrDefault(0)

    /** RS-69: the torrents whose swarm was read longest ago (the popular ones when [minSources] > 0). */
    fun stalest(limit: Int, before: Long, minSources: Int = 0): List<String> = runCatching { store.stalest(limit, before, minSources) }.getOrDefault(emptyList())

    /** RS-72: counts of the Index page. */
    fun counts(): fr.lillite.partage.core.index.IndexCounts = runCatching { store.counts() }.getOrDefault(fr.lillite.partage.core.index.IndexCounts())

    /** RS-72: the newest torrents, of some kinds of content (all when empty). */
    fun newest(limit: Int, kinds: Set<String> = emptySet()): List<DhtEntry> = runCatching { store.newest(limit, kinds).map(DhtEntry::of) }.getOrDefault(emptyList())

    /**
     * RS-71: a copy of the whole index in [file] (SQLite, read back by [importFile] on any phone; a
     * CSV with a header where the index lives in memory). The user's own torrents are not in it
     * (RS-31: the file may go to another phone, which would share them), except in the user's own
     * backup ([withOwn]), which restores the list of them too. The number written.
     */
    fun exportTo(file: File, withOwn: Boolean = false): Int = store.exportTo(file, if (withOwn) emptySet() else own.snapshot())

    /** RS-71: an index exported by the app, merged into this one with its dates; the number added. */
    fun importFile(file: File, onProgress: (Int) -> Unit = {}, origin: String? = null): Int =
        fr.lillite.partage.core.index.IndexImport.ours(file) { importAll(it, keepDates = true, onProgress = onProgress, origin = origin) }

    /** RS-10: records the swarm of an entry. */
    fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long = System.currentTimeMillis()): Boolean =
        runCatching { store.setSwarm(hash.lowercase(), seeds, peers, at) }.getOrDefault(false)

    fun clear() {
        runCatching { store.clear() }
        if (onDisk) file.delete()
    }

    private companion object {
        /** RS-96: banned hashes of one import remembered to take out (a list of them is never that long). */
        const val REFUSED_MAX = 100_000

        const val CAPACITY_EVERY = 256
        const val PROGRESS_EVERY = 10_000

        /** RS-99: rows between two looks at the free space (a cheap call, but not for each row). */
        const val SPACE_EVERY = 5_000
    }
}

/** RS-58: a torrent known only by its name (announced in the DHT, or given by a public site). */
fun DhtIndex.addNameOnly(hash: String, name: String, size: Long = 0): Boolean =
    hash.length == 40 && add(DhtEntry(hash, name.trim(), size.coerceAtLeast(0), 0))

/**
 * Every term must appear in the name or a file path; accents and case are ignored. Names
 * that hold every term as whole words come first, then names that hold them, then torrents
 * found through their files; within each, the most relevant, with the most sources and the
 * newest first (RS-67).
 */
fun DhtIndex.search(text: String, limit: Int = 500, offset: Int = 0): List<DhtEntry> = search(IndexQuery(text), limit, offset)

/** RS-56: marks a hash as one of the user's own torrents (kept across restarts). */
fun DhtIndex.markOwn(hash: String) = own.mark(hash)

/** RS-56: the user's own torrents (hashes kept in [file], the last [MAX_OWN] across restarts). */
internal class OwnTorrents(private val file: File) {
    private val own: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet<String>().also { set ->
        runCatching { if (file.isFile) file.readLines().map { it.trim() }.filter { it.length == 40 }.takeLast(MAX_OWN).forEach { set += it } }
    })

    fun mark(hash: String) {
        val h = hash.lowercase()
        if (h.length != 40 || !own.add(h)) return
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(h + "\n")
        }
    }

    fun snapshot(): Set<String> = synchronized(own) { own.toSet() }

    private companion object {
        /** RS-56: own torrents remembered (beyond, the oldest are forgotten, and may be shared again). */
        const val MAX_OWN = 2_000
    }
}

/** Names of child abuse material are never kept (bitmagnet's banned words). */
private fun banned(name: String, paths: List<String>) =
    fr.lillite.partage.core.Classifier.classify(name).banned || paths.any { fr.lillite.partage.core.Classifier.classify(it).banned }

/**
 * The JSON lines of an earlier version, imported once into the database (the last line of a
 * torrent wins, as when they were read), then renamed « .importe » and kept. In the background,
 * by chunks: the app starts at once, and searches go on while the index fills.
 */
private fun importOld(file: File, json: Json, store: TorrentStore) {
    if (!file.isFile) return
    Thread({
        runCatching {
            val last = LinkedHashMap<String, DhtEntry>()
            file.forEachLine { l -> runCatching { json.decodeFromString(DhtEntry.serializer(), l) }.getOrNull()?.let { last[it.hash.lowercase()] = it } }
            store.putAll(last.values.asSequence().map { it.copy(hash = it.hash.lowercase()).toIndexed() })
            file.renameTo(File(file.path + ".importe"))
        }
    }, "index-dht-import").apply { isDaemon = true }.start()
}

/** The local DHT index as a search source, merged with the others in the unified search; pages of 500. */
class DhtIndexSource(
    private val index: DhtIndex,
    /** RS-10: told which entries a search shows, so their swarm is read soon (next live refresh). */
    private val onShown: (List<String>) -> Unit = {},
) : fr.lillite.partage.core.PagedSearchSource {
    override val liveEveryMillis = fr.lillite.partage.core.LiveSearch.LOCAL_MS
    override val name = NAME
    override val network = NetworkId.BITTORRENT

    override fun pager(query: SearchQuery): fr.lillite.partage.core.SearchPager = fr.lillite.partage.core.NumberedPager { page ->
        // RS-68: the search's filters (size, kind, sources, extension) applied by the index itself.
        val found = index.search(IndexQuery.of(query), PAGE, page * PAGE)
        runCatching { onShown(found.take(SCRAPED_PER_PAGE).map { it.hash }) }
        // RS-112: the lists each result came from, told in its detail (one query for the page)
        val hashes = found.flatMap { e -> listOf(e.hash) + e.versions.map { it.hash } }
        val lists = index.listsOf(hashes)
        // RS-101: the exact .torrent some lists give (Internet Archive)
        val links = index.linksOf(hashes)
        found.flatMap { e -> e.toHits(name, { h -> links[h.lowercase()] }) { h -> lists[h.lowercase()].orEmpty() } }
    }

    companion object {
        const val NAME = "Index DHT local"
        private const val PAGE = 500

        /** The first results of each page get their swarm read (one scrape every 2 s). */
        private const val SCRAPED_PER_PAGE = 30
    }
}
