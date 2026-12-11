package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.index.IndexQuery
import fr.lillite.partage.core.index.IndexRanking
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import fr.lillite.partage.core.index.TorrentStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/** The entry as a search result (magnet with its name). */
fun DhtEntry.toHit(origin: String): SearchHit? {
    val id = Links.btih(hash) ?: return null
    return SearchHit(
        title = name, size = size, network = NetworkId.BITTORRENT, origin = origin, id = id,
        link = "magnet:?xt=urn:btih:$hash&dn=" + java.net.URLEncoder.encode(name, "UTF-8"),
        // RS-10: the swarm read from the DHT (BEP 33), 0 until the first scrape
        sources = (seeds ?: 0) + (peers ?: 0), completeSources = seeds ?: 0,
    )
}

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
) {
    fun toIndexed() = IndexedTorrent(hash, name, size, files, paths, seen, kind, seeds, peers, scraped)

    companion object {
        fun of(t: IndexedTorrent) = DhtEntry(t.hash, t.name, t.size, t.files, t.paths, t.seen, t.kind, t.seeds, t.peers, t.scraped)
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
class DhtIndex(
    private val file: File,
    private val maxEntries: Int = 200_000,
    private val disk: TorrentStore? = SqliteTorrentStore.open(File(file.parentFile, file.nameWithoutExtension + ".db")),
    /** Free space where the index lives (RS-70: its capacity follows it). */
    private val freeBytes: () -> Long = { file.parentFile?.usableSpace ?: 0L },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val entries = ConcurrentHashMap<String, Pair<DhtEntry, String>>() // hash -> entry, normalised text

    init {
        if (disk == null) load() else importOld(disk)
    }

    val size: Int get() = disk?.size ?: entries.size

    /** RS-64: « SQLite FTS5 », or « mémoire » where SQLite could not load. */
    val engine: String get() = disk?.engine ?: "mémoire"

    /** Bytes on disk (the database, or the JSON lines). */
    val diskBytes: Long get() = disk?.diskBytes ?: (if (file.isFile) file.length() else 0L)

    /** RS-70: torrents the index may keep now. */
    val capacity: Int get() = if (disk == null) maxEntries else IndexRanking.capacity(runCatching(freeBytes).getOrDefault(0L), floor = maxEntries)

    operator fun contains(hash: String) = disk?.let { d -> runCatching { hash in d }.getOrDefault(false) } ?: entries.containsKey(hash.lowercase())

    fun add(e: DhtEntry): Boolean {
        val h = e.hash.lowercase()
        if (h in this || e.name.isBlank()) return false
        // Names of child abuse material are never kept (bitmagnet's banned words).
        if (fr.lillite.partage.core.Classifier.classify(e.name).banned || e.paths.any { fr.lillite.partage.core.Classifier.classify(it).banned }) return false
        val entry = e.copy(hash = h, name = e.name.take(300), paths = e.paths.take(20).map { it.take(300) })
        if (disk != null) return addToDisk(disk, entry)
        entries[h] = entry to norm(entry.name + " " + entry.paths.joinToString(" "))
        synchronized(this) {
            file.parentFile?.mkdirs()
            file.appendText(json.encodeToString(DhtEntry.serializer(), entry) + "\n")
            if (entries.size > maxEntries) compact()
        }
        return true
    }

    private fun addToDisk(d: TorrentStore, entry: DhtEntry): Boolean {
        val added = runCatching { d.put(entry.toIndexed()) }.getOrDefault(false)
        // RS-70: past the capacity, the 10 % seen longest ago go.
        val cap = capacity
        if (added && d.size > cap) runCatching { d.trimTo(cap * 9 / 10) }
        return added
    }

    /**
     * Every term must appear in the name or a file path; accents and case are ignored. Names
     * that hold every term as whole words come first, then names that hold them, then torrents
     * found through their files; within each, the most relevant, with the most sources and the
     * newest first (RS-67).
     */
    fun search(text: String, limit: Int = 500, offset: Int = 0): List<DhtEntry> = search(IndexQuery(text), limit, offset)

    /**
     * RS-64 to RS-68. On disk: FTS5 with equivalences (s01e02 = 1x02, VF = french…), then part of a
     * word, then corrected spelling; the filters are applied by the index. In memory: as before
     * (every term as part of the text), with the same filters and ranking.
     */
    fun search(q: IndexQuery, limit: Int = 500, offset: Int = 0): List<DhtEntry> {
        if (norm(q.text).isEmpty()) return emptyList()
        disk?.let { d -> return runCatching { d.search(q, limit, offset).map(DhtEntry::of) }.getOrDefault(emptyList()) }
        val terms = norm(q.text).split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        val found = entries.values.asSequence()
            .filter { (_, t) -> terms.all { t.contains(it) } }
            .map { it.first.toIndexed() }
            .filter { q.accepts(it) }
            .map { it to 0.0 }
            .toList()
        return IndexRanking.rank(found, terms).drop(offset).take(limit).map(DhtEntry::of)
    }

    /** The same search, as answered to another user of the app who asks ([fr.lillite.partage.core.SharedIndex]). */
    fun shared(text: String, limit: Int, offset: Int): List<fr.lillite.partage.core.SharedIndex.Entry> =
        search(text, limit, offset).map { fr.lillite.partage.core.SharedIndex.Entry(it.hash, it.name, it.size, it.files, it.kind, it.paths.take(3)) }

    fun get(hash: String): DhtEntry? =
        disk?.let { d -> runCatching { d.get(hash)?.let(DhtEntry::of) }.getOrNull() } ?: entries[hash.lowercase()]?.first

    /** Lines written since the file was last rewritten (each swarm update appends one). */
    private var updates = 0

    /** RS-10: records the swarm of an entry (the newest line wins when the file is read again). */
    fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long = System.currentTimeMillis()): Boolean {
        val h = hash.lowercase()
        disk?.let { d -> return runCatching { d.setSwarm(h, seeds, peers, at) }.getOrDefault(false) }
        synchronized(this) {
            val (old, text) = entries[h] ?: return false
            val entry = old.copy(seeds = seeds.coerceAtLeast(0), peers = peers.coerceAtLeast(0), scraped = at)
            entries[h] = entry to text
            file.appendText(json.encodeToString(DhtEntry.serializer(), entry) + "\n")
            // The file never grows past twice the index: rewritten once updates outnumber entries.
            if (++updates > entries.size) rewrite(entries.values.map { it.first })
        }
        return true
    }

    fun clear() = synchronized(this) {
        disk?.let { runCatching { it.clear() } }
        entries.clear()
        file.delete()
    }

    /**
     * The JSON lines of an earlier version, imported once into the database (the last line of a
     * torrent wins, as when they were read), then renamed « .importe » and kept. In the background:
     * the app starts at once, and the index fills while it runs.
     */
    private fun importOld(d: TorrentStore) {
        if (!file.isFile) return
        Thread({
            runCatching {
                val last = LinkedHashMap<String, DhtEntry>()
                file.forEachLine { l -> runCatching { json.decodeFromString(DhtEntry.serializer(), l) }.getOrNull()?.let { last[it.hash.lowercase()] = it } }
                d.putAll(last.values.asSequence().map { it.copy(hash = it.hash.lowercase()).toIndexed() })
                file.renameTo(File(file.path + ".importe"))
            }
        }, "index-dht-import").apply { isDaemon = true }.start()
    }

    private fun load() {
        if (!file.isFile) return
        var lines = 0
        file.forEachLine { l ->
            lines++
            runCatching { json.decodeFromString(DhtEntry.serializer(), l) }.getOrNull()?.let { e ->
                entries[e.hash] = e to norm(e.name + " " + e.paths.joinToString(" "))
            }
        }
        // Lines left by swarm updates of earlier runs count too, so the file stays bounded across restarts.
        updates = lines - entries.size
        if (entries.size > maxEntries) {
            synchronized(this) { compact() }
        } else if (updates > entries.size) {
            synchronized(this) { rewrite(entries.values.map { it.first }) }
        }
    }

    /** Keeps the newest 90 % and rewrites the file. */
    private fun compact() {
        val keep = entries.values.map { it.first }.sortedByDescending { it.seen }.take(maxEntries * 9 / 10)
        val keys = keep.map { it.hash }.toSet()
        entries.keys.retainAll(keys)
        rewrite(keep)
    }

    private fun rewrite(keep: List<DhtEntry>) {
        updates = 0
        val tmp = File(file.path + ".tmp")
        tmp.bufferedWriter().use { w -> keep.forEach { w.write(json.encodeToString(DhtEntry.serializer(), it)); w.write("\n") } }
        tmp.renameTo(file)
    }

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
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
        found.mapNotNull { e -> e.toHit(name) }
    }

    companion object {
        const val NAME = "Index DHT local"
        private const val PAGE = 500

        /** The first results of each page get their swarm read (one scrape every 2 s). */
        private const val SCRAPED_PER_PAGE = 30
    }
}
