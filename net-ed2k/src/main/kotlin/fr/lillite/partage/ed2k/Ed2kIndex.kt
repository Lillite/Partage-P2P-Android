package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.index.Ed2kStore
import fr.lillite.partage.core.index.Ed2kStoredFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** One file seen in an eMule search answer (Kad or servers). */
data class Ed2kIndexEntry(
    val md4: String,
    val name: String,
    val size: Long,
    val sources: Int = 0,
    val complete: Int = 0,
    val seen: Long = System.currentTimeMillis(),
)

/**
 * ED-17, local Kad index: every keyword answer received (Kad, server, global) is kept on the
 * phone, so a later search finds them even offline, like the local DHT index of BitTorrent.
 *
 * RS-137: kept in SQLite ([Ed2kStore], `index-emule.db` beside [file]), up to 10 % of the free
 * space (200 000 to 5 million files, [IndexRanking.capacity]); the old text file is taken in whole
 * at the first start, then kept renamed (`.repris`), never deleted. RS-138: what the harvest (Kad,
 * servers) and the files published at our Kad node bring are kept too ([harvested], written by
 * [flush]), with the way each came. When SQLite cannot open, the old in-memory index is used as
 * before: one tab-separated line per file (md4, size, sources, complete, seen, name); the newest
 * answer of a file replaces the older one; past [maxEntries], the oldest go first.
 */
class Ed2kIndex(
    private val file: File,
    private val maxEntries: Int = 100_000,
    /** RS-137: how many files the SQLite index keeps; by default from the free space of [file]'s folder. */
    capacity: (() -> Int)? = null,
    /** The old in-memory index only (also what is used when SQLite cannot open). */
    private val inMemory: Boolean = false,
) {
    private val entries = ConcurrentHashMap<String, Pair<Ed2kIndexEntry, String>>()
    @Volatile private var loaded = false
    @Volatile private var appended = 0
    @Volatile var enabled = true

    /** RS-137: the SQLite file of the index. */
    val dbFile = File(file.parentFile, file.name.substringBeforeLast('.') + ".db")
    private val capacityOf: () -> Int = capacity ?: CachedCapacity(dbFile)
    @Volatile private var store: Ed2kStore? = null

    /** RS-138: files of the harvest waiting for [flush] (bounded: the oldest go when it is full). */
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<Pair<SearchHit, Int>>()
    private val pendingCount = java.util.concurrent.atomic.AtomicInteger()

    /** Whether the index is on disk (SQLite opened), false when it is the old in-memory one. */
    val onDisk: Boolean get() { ensureLoaded(); return store != null }

    val size: Int get() {
        ensureLoaded()
        return store?.count ?: entries.size
    }

    /** RS-138: files per way they came ([Ed2kStore.Origin] bits); empty for the in-memory index. */
    fun countsByOrigin(): Map<Int, Int> {
        ensureLoaded()
        return store?.countsByOrigin().orEmpty()
    }

    /** Records search answers; one write for the batch. */
    fun add(hits: List<SearchHit>) {
        if (!enabled || hits.isEmpty()) return
        ensureLoaded()
        val now = System.currentTimeMillis()
        val fresh = hits.mapNotNull { h ->
            val md4 = (h.id as? ContentId.Ed2kHash)?.hex?.lowercase() ?: return@mapNotNull null
            if (h.title.isBlank() || h.size <= 0) return@mapNotNull null
            Ed2kIndexEntry(md4, h.title.take(300), h.size, h.sources, h.completeSources, now)
        }.distinctBy { it.md4 }
        if (fresh.isEmpty()) return
        store?.let { st ->
            runCatching { st.put(fresh.map { IndexDisk.stored(it, Ed2kStore.Origin.USER, user = true) }) }
            return
        }
        synchronized(this) {
            fresh.forEach { e -> entries[e.md4] = e to Ed2kStore.normOf(e.name) }
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText(fresh.joinToString("") { line(it) })
            }
            appended += fresh.size
            // Replaced entries leave old lines behind: rewrite when the file holds too many.
            if (entries.size > maxEntries || appended > maxEntries / 2) compact()
        }
    }

    /**
     * RS-138: one file the harvest or another client brought ([origin], an [Ed2kStore.Origin] bit):
     * only queued, never written on the caller's thread (Kad's own); [flush] writes them. Kept only
     * when the index is on disk: the in-memory index stays what the user's searches brought.
     */
    fun harvested(hit: SearchHit, origin: Int) {
        if (!enabled) return
        pending.add(hit to origin)
        if (pendingCount.incrementAndGet() > MAX_PENDING && pending.poll() != null) pendingCount.decrementAndGet()
    }

    /** RS-138: writes the queued files of the harvest in one transaction; the count of new files. */
    fun flush(): Int {
        val batch = ArrayList<Pair<SearchHit, Int>>()
        while (true) {
            val e = pending.poll() ?: break
            pendingCount.decrementAndGet()
            batch += e
        }
        if (!enabled || batch.isEmpty()) return 0
        ensureLoaded()
        val st = store ?: return 0
        val now = System.currentTimeMillis()
        val files = batch.mapNotNull { (h, origin) -> IndexDisk.entryOf(h, now)?.let { IndexDisk.stored(it, origin, user = false) } }
            // one row per file: its ways of coming joined
            .groupBy { it.md4 }.map { (_, same) -> same.last().copy(origins = same.fold(0) { o, f -> o or f.origins }) }
        return runCatching { st.put(files) }.getOrDefault(0)
    }

    /**
     * RS-74: the [limit] words most often found in the names of the index (accents and case left
     * out, 3 letters at least, numbers of fewer than 4 digits and words common to every language
     * left out): what the Kad harvest asks for first.
     */
    fun frequentWords(limit: Int = 200): List<String> {
        if (!enabled) return emptyList()
        ensureLoaded()
        val counts = HashMap<String, Int>()
        // RS-137: on disk, only the names the user's searches brought (the harvest never feeds on itself)
        val names = store?.let { st -> runCatching { st.userNames(WORD_NAMES) }.getOrDefault(emptyList()) } ?: entries.values.map { it.second }
        for (t in names) {
            t.split(' ').toSet().filter(::harvestWord).forEach { w -> counts.merge(w, 1, Int::plus) }
        }
        return counts.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    /** Every term must appear in the name; accents and case are ignored. */
    fun search(text: String, limit: Int = 500, offset: Int = 0): List<Ed2kIndexEntry> {
        val terms = Ed2kStore.normOf(text).split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        ensureLoaded()
        store?.let { st ->
            return runCatching { st.search(terms, limit, offset).map { Ed2kIndexEntry(it.md4, it.name, it.size, it.sources, it.complete, it.seen) } }
                .getOrDefault(emptyList())
        }
        return entries.values.asSequence()
            .filter { (_, t) -> terms.all { t.contains(it) } }
            .map { it.first }
            .sortedWith(compareByDescending<Ed2kIndexEntry> { it.sources }.thenByDescending { it.seen })
            .drop(offset)
            .take(limit)
            .toList()
    }

    fun clear() = synchronized(this) {
        entries.clear()
        appended = 0
        pending.clear()
        pendingCount.set(0)
        store?.let { st -> runCatching { st.clear() } }
        file.delete()
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            // RS-137: SQLite first; the old text file is taken in once, then kept aside
            store = if (inMemory) null else Ed2kStore.open(dbFile, capacityOf)?.also { st -> IndexDisk.migrate(st, file, ::parse) }
            if (store != null) {
                loaded = true
                return
            }
            if (file.isFile) runCatching {
                file.forEachLine { l ->
                    parse(l)?.let { e ->
                        val old = entries[e.md4]?.first
                        if (old == null || old.seen <= e.seen) entries[e.md4] = e to Ed2kStore.normOf(e.name)
                        appended++
                    }
                }
            }
            loaded = true
            if (entries.size > maxEntries || appended > entries.size * 2 + 1_000) compact()
        }
    }

    /** RS-137: the capacity from the free space, read again at most once a minute. */
    private class CachedCapacity(private val db: File) : () -> Int {
        @Volatile private var at = 0L

        @Volatile private var value = 0

        override fun invoke(): Int {
            val now = System.currentTimeMillis()
            if (value == 0 || now - at > MINUTE) {
                val free = runCatching { (db.parentFile ?: db).usableSpace }.getOrDefault(0L)
                value = fr.lillite.partage.core.index.IndexRanking.capacity(free, Ed2kStore.BYTES_PER_FILE)
                at = now
            }
            return value
        }
    }

    /** Keeps the newest 90 % and rewrites the file atomically. */
    private fun compact() {
        val keep = entries.values.map { it.first }.sortedByDescending { it.seen }.take(maxEntries * 9 / 10)
        val keys = keep.mapTo(HashSet()) { it.md4 }
        entries.keys.retainAll(keys)
        runCatching {
            file.writeAtomically { out ->
                val w = out.bufferedWriter()
                keep.forEach { w.write(line(it)) }
                w.flush()
            }
        }
        appended = keep.size
    }

    private fun line(e: Ed2kIndexEntry) =
        "${e.md4}\t${e.size}\t${e.sources}\t${e.complete}\t${e.seen}\t${e.name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')}\n"

    private fun parse(l: String): Ed2kIndexEntry? {
        val f = l.split('\t', limit = 6)
        if (f.size < 6 || f[0].length != 32) return null
        return Ed2kIndexEntry(f[0], f[5], f[1].toLongOrNull() ?: return null, f[2].toIntOrNull() ?: 0, f[3].toIntOrNull() ?: 0, f[4].toLongOrNull() ?: 0)
    }


    private companion object {
        const val MAX_PENDING = 20_000
        const val WORD_NAMES = 20_000
        const val MINUTE = 60_000L
    }
}

/** RS-137, RS-138: the steps of [Ed2kIndex] on disk. */
private object IndexDisk {
    const val MD4_HEX = 32
    const val MAX_NAME = 300

    /** The old text file into SQLite, whole (its latest line of a file wins), then renamed `.repris`; never deleted. */
    fun migrate(st: Ed2kStore, file: File, parse: (String) -> Ed2kIndexEntry?) {
        if (st.migrated()) return
        val ok = runCatching {
            val rows = if (file.isFile) file.useLines { lines -> lines.mapNotNull(parse).toList() } else emptyList()
            // the old index came from the user's searches only
            st.migrate(rows.asSequence().map { stored(it, Ed2kStore.Origin.USER, user = true) })
        }.isSuccess
        if (ok && file.isFile) file.renameTo(File(file.path + ".repris"))
    }

    fun entryOf(h: SearchHit, now: Long): Ed2kIndexEntry? {
        val md4 = (h.id as? ContentId.Ed2kHash)?.hex?.lowercase()?.takeIf { it.length == MD4_HEX } ?: return null
        if (h.title.isBlank() || h.size <= 0) return null
        return Ed2kIndexEntry(md4, h.title.take(MAX_NAME), h.size, h.sources.coerceAtLeast(0), h.completeSources.coerceAtLeast(0), now)
    }

    fun stored(e: Ed2kIndexEntry, origin: Int, user: Boolean) = Ed2kStoredFile(e.md4, e.name, e.size, e.sources, e.complete, e.seen, e.seen, origin, user)
}

private fun harvestWord(w: String): Boolean = w.length >= 3 && w !in COMMON && !(w.all(Char::isDigit) && w.length < 4)

/** RS-74: words of every name, useless as Kad keywords (they match everything or nothing). */
private val COMMON = setOf("the", "and", "les", "des", "une", "pour", "with", "for", "from", "dans", "sur", "par", "aux", "est", "qui", "que", "www", "com", "net", "org")

/** The local index as a search source: answers at once, even without network; pages of 500. */
class Ed2kIndexSource(private val index: Ed2kIndex) : fr.lillite.partage.core.PagedSearchSource {
    override val liveEveryMillis = fr.lillite.partage.core.LiveSearch.LOCAL_MS
    override val name = "Index eMule local"
    override val network = NetworkId.KAD

    override fun pager(query: SearchQuery): fr.lillite.partage.core.SearchPager {
        if (Ed2kEngine.hashTarget(query.text) != null) return fr.lillite.partage.core.SearchPager { false }
        return fr.lillite.partage.core.NumberedPager { page ->
            kotlinx.coroutines.withContext(Dispatchers.IO) { index.search(query.plainText, PAGE, page * PAGE) }.map { e ->
                val name = Links.safeName(e.name)
                SearchHit(
                    title = name, size = e.size, link = Links.ed2kLink(name, e.size, e.md4), network = NetworkId.KAD,
                    origin = this@Ed2kIndexSource.name, id = ContentId.Ed2kHash(e.md4),
                    sources = e.sources, completeSources = e.complete,
                )
            }
        }
    }

    private companion object { const val PAGE = 500 }
}
