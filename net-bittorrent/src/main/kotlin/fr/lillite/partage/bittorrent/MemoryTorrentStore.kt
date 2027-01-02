package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.index.IndexCounts
import fr.lillite.partage.core.index.IndexQuality
import fr.lillite.partage.core.index.IndexQuery
import fr.lillite.partage.core.index.IndexRanking
import fr.lillite.partage.core.index.IndexText
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.TorrentStore
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The DHT index as it was before RS-64, kept where the bundled SQLite cannot load: in memory,
 * stored as JSON lines ([file]), every search word looked for as part of the name or a path; the
 * oldest go first once [maxEntries] is reached. Swarm updates append a line; the file is
 * rewritten once those outnumber the torrents.
 */
// Implements the whole TorrentStore contract (one function per operation of the cahier RS).
@Suppress("TooManyFunctions")
internal class MemoryTorrentStore(private val file: File, private val maxEntries: Int) : TorrentStore {
    override val engine: String get() = Texts.get("bt.memoryTorrentStore.memoire")
    private val json = Json { ignoreUnknownKeys = true }
    private val entries = ConcurrentHashMap<String, Pair<DhtEntry, String>>() // hash -> entry, normalised text

    /** Lines written since the file was last rewritten (each swarm update appends one). */
    private var updates = 0

    init {
        if (file.isFile) {
            var lines = 0
            file.forEachLine { l ->
                lines++
                runCatching { json.decodeFromString(DhtEntry.serializer(), l) }.getOrNull()?.let { e ->
                    entries[e.hash] = e to IndexText.textOf(e.toIndexed())
                }
            }
            // Lines left by swarm updates of earlier runs count too, so the file stays bounded across restarts.
            updates = lines - entries.size
            if (entries.size > maxEntries) {
                trimTo(maxEntries * 9 / 10)
            } else if (updates > entries.size) {
                synchronized(this) { rewrite(entries.values.map { it.first }) }
            }
        }
    }

    override val size: Int get() = entries.size
    override val diskBytes: Long get() = if (file.isFile) file.length() else 0L

    override fun contains(hash: String) = entries.containsKey(hash.lowercase())

    override fun get(hash: String): IndexedTorrent? = entries[hash.lowercase()]?.first?.toIndexed()

    override fun put(t: IndexedTorrent): Boolean {
        val entry = DhtEntry.of(t)
        if (entries.putIfAbsent(entry.hash, entry to IndexText.textOf(t)) != null) return false
        synchronized(this) {
            file.parentFile?.mkdirs()
            file.appendText(json.encodeToString(DhtEntry.serializer(), entry) + "\n")
            if (entries.size > maxEntries) trimTo(maxEntries * 9 / 10)
        }
        return true
    }

    override fun remove(hash: String): Boolean = synchronized(this) {
        if (entries.remove(hash.lowercase()) == null) return@synchronized false
        rewrite(entries.values.map { it.first })
        true
    }

    /** The new line wins when the file is read again (the last line of a torrent wins). */
    override fun replace(t: IndexedTorrent): Boolean = synchronized(this) {
        val entry = DhtEntry.of(t)
        val was = entries.put(entry.hash, entry to IndexText.textOf(t))
        file.parentFile?.mkdirs()
        file.appendText(json.encodeToString(DhtEntry.serializer(), entry) + "\n")
        if (was != null && ++updates > entries.size) rewrite(entries.values.map { it.first })
        true
    }

    override fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long): Boolean = synchronized(this) {
        val h = hash.lowercase()
        val (old, text) = entries[h] ?: return false
        val alive = seeds > 0 || peers > 0
        // RS-63, RS-69: as the SQLite store does.
        val entry = old.copy(
            seeds = seeds.coerceAtLeast(0), peers = peers.coerceAtLeast(0), scraped = at,
            deadScrapes = if (alive) 0 else old.deadScrapes + 1, deadSince = if (alive) null else old.deadSince ?: at,
            seen = if (alive) maxOf(old.seen, at) else old.seen,
        )
        entries[h] = entry to text
        file.appendText(json.encodeToString(DhtEntry.serializer(), entry) + "\n")
        // The file never grows past twice the index: rewritten once updates outnumber entries.
        if (++updates > entries.size) rewrite(entries.values.map { it.first })
        true
    }

    /** RS-69: in memory only (the file keeps the time of the last line written; enough where SQLite cannot load). */
    override fun touch(hashes: Collection<String>, at: Long): Int = synchronized(this) {
        hashes.count { h ->
            val key = h.lowercase()
            entries.computeIfPresent(key) { _, (e, t) -> e.copy(seen = maxOf(e.seen, at)) to t } != null
        }
    }

    override fun stalest(limit: Int, before: Long, minSources: Int): List<String> = entries.values.asSequence().map { it.first }
        .filter { it.files > 0 && (it.scraped ?: 0L) < before && (it.seeds ?: 0) + (it.peers ?: 0) >= minSources }
        .sortedBy { it.scraped ?: 0L }.take(limit).map { it.hash }.toList()

    override fun counts(now: Long): IndexCounts {
        val all = entries.values.map { it.first.toIndexed() }
        return IndexCounts(
            total = all.size, withFiles = all.count { !it.nameOnly }, nameOnly = all.count { it.nameOnly }, dead = all.count { it.dead },
            alive = all.count { it.sources > 0 }, scraped = all.count { it.scraped != null }, newToday = all.count { it.firstSeen >= now - DAY_MS },
            byKind = all.filter { !it.nameOnly }.groupingBy { it.kind ?: fr.lillite.partage.core.index.UNKNOWN_KIND }.eachCount().entries.sortedByDescending { it.value }.associate { it.key to it.value },
            suspect = all.count { IndexQuality.suspicions(it).isNotEmpty() },
        )
    }

    override fun newest(limit: Int, kinds: Set<String>): List<IndexedTorrent> = entries.values.asSequence().map { it.first.toIndexed() }
        .filter { !it.nameOnly && (kinds.isEmpty() || (it.kind ?: fr.lillite.partage.core.index.UNKNOWN_KIND) in kinds) }.sortedByDescending { it.seen }.take(limit).toList()

    /** RS-71: a CSV with a header (hash, name, size, seen, swarm): what the importer reads back when SQLite cannot load. */
    override fun exportTo(file: File, leaveOut: Set<String>): Int = synchronized(this) {
        file.parentFile?.mkdirs()
        val all = entries.values.map { it.first }.filter { it.hash !in leaveOut }
        file.bufferedWriter().use { w ->
            w.write("infohash;name;size_bytes;created_unix;seeders;leechers\n")
            all.forEach { e ->
                w.write(listOf(e.hash, "\"" + e.name.replace("\"", "\"\"") + "\"", e.size, e.seen / 1000, e.seeds ?: 0, e.peers ?: 0).joinToString(";"))
                w.write("\n")
            }
        }
        all.size
    }

    /** Every term as part of the text (accents and case ignored), with the filters and the ranking of RS-67/68. */
    override fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent> {
        val terms = IndexText.norm(q.text).split(' ').filter { it.isNotEmpty() }
        // RS-97: no origin is kept in memory, so nothing is « from this list »
        if (terms.isEmpty() || q.origin != null) return emptyList()
        val found = entries.values.asSequence()
            .filter { (_, t) -> terms.all { t.contains(it) } }
            .map { it.first.toIndexed() }
            .filter { q.accepts(it) }
            .map { it to 0.0 }
            .toList()
        return IndexRanking.page(found, terms, limit, offset)
    }

    /** Keeps the [max] most worth keeping (RS-63: the dead go first, then the never found with a source) and rewrites the file. */
    override fun trimTo(max: Int) = synchronized(this) {
        val keep = entries.values.map { it.first }
            .sortedWith(compareByDescending<DhtEntry> { keepRank(it) }.thenByDescending { it.seen }).take(max)
        entries.keys.retainAll(keep.map { it.hash }.toSet())
        rewrite(keep)
    }

    override fun clear() = synchronized(this) {
        entries.clear()
        file.delete()
        updates = 0
    }

    override fun close() = Unit

    private fun keepRank(e: DhtEntry) = when {
        e.deadScrapes >= IndexQuality.DEAD_AFTER -> 0
        e.scraped != null && (e.seeds ?: 0) + (e.peers ?: 0) == 0 -> 1
        else -> 2
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }

    private fun rewrite(keep: List<DhtEntry>) {
        updates = 0
        file.writeAtomically { out ->
            val w = out.bufferedWriter()
            keep.forEach {
                w.write(json.encodeToString(DhtEntry.serializer(), it))
                w.write("\n")
            }
            w.flush()
        }
    }
}
