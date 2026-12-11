package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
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
)

/**
 * Local search index of torrents found by crawling the DHT (BEP 51 samples, BEP 9
 * metadata). It grows on the phone itself: nothing depends on a website. Stored as
 * JSON lines; the oldest entries go first once [maxEntries] is reached.
 */
class DhtIndex(private val file: File, private val maxEntries: Int = 200_000) {
    private val json = Json { ignoreUnknownKeys = true }
    private val entries = ConcurrentHashMap<String, Pair<DhtEntry, String>>() // hash -> entry, normalised text

    init { load() }

    val size: Int get() = entries.size

    operator fun contains(hash: String) = entries.containsKey(hash.lowercase())

    fun add(e: DhtEntry): Boolean {
        val h = e.hash.lowercase()
        if (entries.containsKey(h) || e.name.isBlank()) return false
        // Names of child abuse material are never kept (bitmagnet's banned words).
        if (fr.lillite.partage.core.Classifier.classify(e.name).banned || e.paths.any { fr.lillite.partage.core.Classifier.classify(it).banned }) return false
        val entry = e.copy(hash = h, name = e.name.take(300), paths = e.paths.take(20).map { it.take(300) })
        entries[h] = entry to norm(entry.name + " " + entry.paths.joinToString(" "))
        synchronized(this) {
            file.parentFile?.mkdirs()
            file.appendText(json.encodeToString(DhtEntry.serializer(), entry) + "\n")
            if (entries.size > maxEntries) compact()
        }
        return true
    }

    /**
     * Every term must appear in the name or a file path; accents and case are ignored. Names
     * that hold every term as whole words come first, then names that hold them, then torrents
     * found through their files; newest first within each.
     */
    fun search(text: String, limit: Int = 500, offset: Int = 0): List<DhtEntry> {
        val terms = norm(text).split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        val words = terms.map { Regex("(^| )" + Regex.escape(it) + "( |$)") }
        return entries.values.asSequence()
            .filter { (_, t) -> terms.all { t.contains(it) } }
            .map { (e, _) ->
                val n = norm(e.name)
                val rank = when {
                    words.all { it.containsMatchIn(n) } -> 0
                    terms.all { n.contains(it) } -> 1
                    else -> 2
                }
                e to rank
            }
            .sortedWith(compareBy<Pair<DhtEntry, Int>> { it.second }.thenByDescending { it.first.seen })
            .drop(offset)
            .take(limit)
            .map { it.first }
            .toList()
    }

    /** The same search, as answered to another user of the app who asks ([fr.lillite.partage.core.SharedIndex]). */
    fun shared(text: String, limit: Int, offset: Int): List<fr.lillite.partage.core.SharedIndex.Entry> =
        search(text, limit, offset).map { fr.lillite.partage.core.SharedIndex.Entry(it.hash, it.name, it.size, it.files, it.kind, it.paths.take(3)) }

    fun get(hash: String): DhtEntry? = entries[hash.lowercase()]?.first

    /** Lines written since the file was last rewritten (each swarm update appends one). */
    private var updates = 0

    /** RS-10: records the swarm of an entry (the newest line wins when the file is read again). */
    fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long = System.currentTimeMillis()): Boolean {
        val h = hash.lowercase()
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

    fun clear() = synchronized(this) { entries.clear(); file.delete() }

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
        val found = index.search(query.text, PAGE, page * PAGE)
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
