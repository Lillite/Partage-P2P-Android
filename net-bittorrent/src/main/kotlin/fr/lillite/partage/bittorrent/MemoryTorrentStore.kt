package fr.lillite.partage.bittorrent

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
internal class MemoryTorrentStore(private val file: File, private val maxEntries: Int) : TorrentStore {
    override val engine = "mémoire"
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
        val entry = old.copy(seeds = seeds.coerceAtLeast(0), peers = peers.coerceAtLeast(0), scraped = at)
        entries[h] = entry to text
        file.appendText(json.encodeToString(DhtEntry.serializer(), entry) + "\n")
        // The file never grows past twice the index: rewritten once updates outnumber entries.
        if (++updates > entries.size) rewrite(entries.values.map { it.first })
        true
    }

    /** Every term as part of the text (accents and case ignored), with the filters and the ranking of RS-67/68. */
    override fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent> {
        val terms = IndexText.norm(q.text).split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        val found = entries.values.asSequence()
            .filter { (_, t) -> terms.all { t.contains(it) } }
            .map { it.first.toIndexed() }
            .filter { q.accepts(it) }
            .map { it to 0.0 }
            .toList()
        return IndexRanking.rank(found, terms).drop(offset).take(limit)
    }

    /** Keeps the [max] newest and rewrites the file. */
    override fun trimTo(max: Int) = synchronized(this) {
        val keep = entries.values.map { it.first }.sortedByDescending { it.seen }.take(max)
        entries.keys.retainAll(keep.map { it.hash }.toSet())
        rewrite(keep)
    }

    override fun clear() = synchronized(this) {
        entries.clear()
        file.delete()
        updates = 0
    }

    override fun close() = Unit

    private fun rewrite(keep: List<DhtEntry>) {
        updates = 0
        val tmp = File(file.path + ".tmp")
        tmp.bufferedWriter().use { w -> keep.forEach { w.write(json.encodeToString(DhtEntry.serializer(), it)); w.write("\n") } }
        tmp.renameTo(file)
    }
}
