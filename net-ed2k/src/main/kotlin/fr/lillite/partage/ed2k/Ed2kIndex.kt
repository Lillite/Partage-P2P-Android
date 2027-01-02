package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.files.writeAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.text.Normalizer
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
 * One tab-separated line per file (md4, size, sources, complete, seen, name); the newest answer of a file replaces the older one; past [maxEntries], the
 * oldest go first.
 */
class Ed2kIndex(private val file: File, private val maxEntries: Int = 100_000) {
    private val entries = ConcurrentHashMap<String, Pair<Ed2kIndexEntry, String>>()
    @Volatile private var loaded = false
    @Volatile private var appended = 0
    @Volatile var enabled = true

    val size: Int get() { ensureLoaded(); return entries.size }

    /** Records search answers; one write for the batch. */
    fun add(hits: List<SearchHit>) {
        if (!enabled || hits.isEmpty()) return
        ensureLoaded()
        val now = System.currentTimeMillis()
        val fresh = hits.mapNotNull { h ->
            val md4 = (h.id as? ContentId.Ed2kHash)?.hex?.lowercase() ?: return@mapNotNull null
            // a name of the protection filter is never kept, so none of its words is ever asked for
            if (h.title.isBlank() || h.size <= 0 || fr.lillite.partage.core.Classifier.isBanned(h.title)) return@mapNotNull null
            Ed2kIndexEntry(md4, h.title.take(300), h.size, h.sources, h.completeSources, now)
        }.distinctBy { it.md4 }
        if (fresh.isEmpty()) return
        synchronized(this) {
            fresh.forEach { e -> entries[e.md4] = e to norm(e.name) }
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
     * RS-74: the [limit] words most often found in the names of the index (accents and case left
     * out, 3 letters at least, numbers of fewer than 4 digits and words common to every language
     * left out): what the Kad harvest asks for first.
     */
    fun frequentWords(limit: Int = 200): List<String> {
        if (!enabled) return emptyList()
        ensureLoaded()
        val counts = HashMap<String, Int>()
        for ((_, t) in entries.values) {
            t.split(' ').toSet().filter(::harvestWord).forEach { w -> counts.merge(w, 1, Int::plus) }
        }
        return counts.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    private fun harvestWord(w: String): Boolean = w.length >= 3 && w !in COMMON && !(w.all(Char::isDigit) && w.length < 4)

    /** Every term must appear in the name; accents and case are ignored. */
    fun search(text: String, limit: Int = 500, offset: Int = 0): List<Ed2kIndexEntry> {
        val terms = norm(text).split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        ensureLoaded()
        return entries.values.asSequence()
            .filter { (_, t) -> terms.all { t.contains(it) } }
            .map { it.first }
            .sortedWith(compareByDescending<Ed2kIndexEntry> { it.sources }.thenByDescending { it.seen })
            .drop(offset)
            .take(limit)
            .toList()
    }

    fun clear() = synchronized(this) { entries.clear(); appended = 0; file.delete() }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            if (file.isFile) runCatching {
                file.forEachLine { l ->
                    parse(l)?.let { e ->
                        val old = entries[e.md4]?.first
                        if (old == null || old.seen <= e.seen) entries[e.md4] = e to norm(e.name)
                        appended++
                    }
                }
            }
            loaded = true
            if (entries.size > maxEntries || appended > entries.size * 2 + 1_000) compact()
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
        if (f.size < 6 || f[0].length != 32 || fr.lillite.partage.core.Classifier.isBanned(f[5])) return null
        return Ed2kIndexEntry(f[0], f[5], f[1].toLongOrNull() ?: return null, f[2].toIntOrNull() ?: 0, f[3].toIntOrNull() ?: 0, f[4].toLongOrNull() ?: 0)
    }

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(MARKS, "").replace(NON_WORD, " ").trim()

    private companion object {
        val MARKS = Regex("\\p{M}+")
        val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    }
}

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
