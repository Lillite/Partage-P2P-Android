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
 * space (200 000 to 5 million files, [IndexRanking.capacity]). The text file stays the journal of
 * the answers the user's searches brought (one tab-separated line per file: md4, size, sources,
 * complete, seen, name; written again from the base past [maxEntries] lines): it is what the
 * app's backup copies (never the live base), and what the base takes in at its start, from where
 * it last stopped (all of it after a restore or a session without SQLite). RS-138: what the harvest
 * (Kad, servers) and the files published at our Kad node bring are kept too ([harvested]), with the
 * way each came. Every write goes through [flush] (the app calls it every few seconds), never on the
 * caller's thread. When SQLite cannot open, the old in-memory index is used as before: the newest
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

    /** RS-143: how many times the user's answers came in: what is kept of their words is read again after one. */
    @Volatile var userAnswers = 0L
        private set

    /** RS-170: the languages last read, and when (a pass over 40 000 names: at most once every few minutes). */
    @Volatile internal var languagesRead: Pair<Long, Ed2kLanguages>? = null

    /** RS-137: the SQLite file of the index. */
    val dbFile = File(file.parentFile, file.name.substringBeforeLast('.') + ".db")
    private val capacityOf: () -> Int = capacity ?: CachedCapacity(dbFile)
    @Volatile private var store: Ed2kStore? = null

    /** RS-138: files waiting for [flush] (bounded: the oldest go when it is full). */
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<IndexDisk.Pending>()
    private val pendingCount = java.util.concurrent.atomic.AtomicInteger()

    /**
     * RS-143: the base even while the index is off, where files must be marked never to leave the
     * phone: they would leave once it is turned on again. Null in memory (nothing then stays on disk
     * once the app stops: see [dropBase]).
     */
    internal val markStore: Ed2kStore? get() {
        ensureLoaded()
        flush()
        return store
    }

    /**
     * RS-143: the base on disk with every queued file written, for what leaves the phone (the export,
     * the exchange with members); null when the index is off or in memory.
     */
    internal val publicStore: Ed2kStore? get() {
        if (!enabled) return null
        ensureLoaded()
        flush()
        return store
    }

    /** Whether the index is on disk (SQLite opened), false when it is the old in-memory one. */
    val onDisk: Boolean get() {
        ensureLoaded()
        return store != null
    }

    val size: Int get() {
        ensureLoaded()
        flush()
        return store?.count ?: entries.size
    }

    /** RS-138, RS-145: what the index on disk holds now (files per way they came…), with the bytes it takes; null for the in-memory index. */
    fun stats(now: Long = System.currentTimeMillis(), load: Boolean = true): Ed2kIndexStats? {
        // the diagnostic never opens the base for its figures ([load] false)
        if (!enabled || (!load && !loaded)) return null
        ensureLoaded()
        if (pendingCount.get() > 0) flush()
        val st = store ?: return null
        val (count, s) = runCatching { st.count to st.stats(now) }.getOrNull() ?: return null
        val bytes = listOf("", "-wal", "-shm").sumOf { File(dbFile.path + it).length() }
        return Ed2kIndexStats(count, s.byOrigin, s.perHour, s.hourTotals, bytes, runCatching { capacityOf() }.getOrDefault(0))
    }

    /** Records search answers; one write for the batch (on disk: the journal line now, the base at [flush]). */
    fun add(hits: List<SearchHit>) {
        if (!enabled || hits.isEmpty()) return
        ensureLoaded()
        val now = System.currentTimeMillis()
        val fresh = hits.mapNotNull { IndexDisk.entryOf(it, now) }.distinctBy { it.md4 }
        if (fresh.isEmpty()) return
        userAnswers++
        synchronized(this) {
            if (store != null) fresh.forEach { queue(IndexDisk.Pending(it, Ed2kStore.Origin.USER, user = true)) }
            else fresh.forEach { e -> entries[e.md4] = e to Ed2kStore.normOf(e.name) }
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText(fresh.joinToString("") { IndexDisk.line(it) })
            }
            appended += fresh.size
            // Replaced entries leave old lines behind: rewrite when the file holds too many.
            if (store == null && (entries.size > maxEntries || appended > maxEntries / 2)) compact()
        }
    }

    /**
     * RS-138: one file the harvest or another client brought ([origin], an [Ed2kStore.Origin] bit):
     * only queued, never written on the caller's thread (Kad's own); [flush] writes it. Kept only
     * when the index is on disk: the in-memory index stays what the user's searches brought.
     */
    fun harvested(hit: SearchHit, origin: Int) {
        if (!enabled) return
        IndexDisk.entryOf(hit, System.currentTimeMillis())?.let { queue(IndexDisk.Pending(it, origin, user = false)) }
    }

    /** Writes the queued files in one transaction (their ways of coming joined); the count of new files. */
    fun flush(): Int = synchronized(this) {
        val batch = ArrayList<IndexDisk.Pending>()
        while (true) {
            val e = pending.poll() ?: break
            pendingCount.decrementAndGet()
            batch += e
        }
        if (!enabled || batch.isEmpty()) return@synchronized 0
        ensureLoaded()
        val st = store ?: return@synchronized 0
        val added = runCatching { st.put(IndexDisk.joined(batch)) }.getOrDefault(0)
        // RS-137: the journal is written again from the base when it holds too many lines
        if (appended > maxEntries / 2) runCatching { IndexDisk.rewriteJournal(st, file, maxEntries * 9 / 10) }.onSuccess { appended = 0 }
        added
    }

    /**
     * RS-74: the [limit] words most often found in the names of the index (accents and case left
     * out, 3 letters at least, numbers of fewer than 4 digits and words common to every language
     * left out): what the Kad harvest asks for first. RS-137: on disk, only the names the user's
     * searches brought (the harvest never feeds on itself).
     */
    fun frequentWords(limit: Int = 200, share: Double = 1.0): List<String> {
        if (!enabled) return emptyList()
        ensureLoaded()
        val names = store?.let { st -> runCatching { st.userFiles(WORD_NAMES).map { Ed2kStore.normOf(it.name) } }.getOrDefault(emptyList()) }
            ?: entries.values.map { it.second }
        return weightedWords(names, share, limit)
    }

    /**
     * RS-143: the public part of the index (what the harvest saw, never what the user's searches
     * brought, nor a file named with a word the harvest took from them or from [alsoPersonal])
     * written to [out] as ed2k links; the count. Nothing without the base on disk.
     */
    fun exportPublic(out: java.io.Writer, date: String, alsoPersonal: Set<String> = emptySet(), between: (Int) -> Unit = {}): Int {
        val st = publicStore ?: return 0
        val personal = personalWords(this, alsoPersonal)
        val page = { after: Long -> st.publicPage(after, fr.lillite.partage.core.index.Ed2kIndexExport.PAGE) }
        return fr.lillite.partage.core.index.Ed2kIndexExport.write(out, date, page, personal, between)
    }

    /** Every term must appear in the name; accents and case are ignored. */
    fun search(text: String, limit: Int = 500, offset: Int = 0): List<Ed2kIndexEntry> {
        val terms = Ed2kStore.normOf(text).split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        ensureLoaded()
        store?.let { st ->
            flush()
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

    /** Empties the index; on disk the base is deleted (its room given back) and made again empty. */
    fun clear() = synchronized(this) {
        languagesRead = null
        ensureLoaded()
        entries.clear()
        appended = 0
        pending.clear()
        pendingCount.set(0)
        store?.let { st ->
            runCatching { st.close() }
            Ed2kStore.delete(dbFile)
            store = Ed2kStore.open(dbFile, capacityOf)
        }
        file.delete()
        // the journal of an earlier version of this index, put aside when it was taken in
        File(file.path + ".repris").delete()
    }

    private fun queue(p: IndexDisk.Pending) {
        pending.add(p)
        // past the limit the oldest harvest file goes, never an answer of the user (its mark keeps it private, RS-143)
        if (pendingCount.incrementAndGet() > MAX_PENDING && pending.firstOrNull { !it.user }?.let(pending::remove) == true) {
            pendingCount.decrementAndGet()
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            // RS-137: SQLite first; then the journal, from where the base last stopped
            store = if (inMemory) null else Ed2kStore.open(dbFile, capacityOf)?.also { st -> runCatching { IndexDisk.merge(st, file, IndexDisk::parse) } }
            if (store != null) {
                loaded = true
                return
            }
            if (file.isFile) runCatching {
                file.forEachLine { l ->
                    IndexDisk.parse(l)?.let { e ->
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
        runCatching { IndexDisk.writeJournal(file, keep) }
        appended = keep.size
    }

    private companion object {
        const val MAX_PENDING = 20_000
        const val WORD_NAMES = 20_000
        const val MINUTE = 60_000L
    }
}

/**
 * RS-145: the eMule index on disk: [files] in all, per origin bit ([byOrigin], [Ed2kStore.Origin]),
 * what came in each of the last hours ([perHour], hour 0 = the last one), the [bytes] it takes on the
 * disk and the [capacity] it may reach.
 */
data class Ed2kIndexStats(
    val files: Int,
    val byOrigin: Map<Int, Int>,
    val perHour: List<Map<Int, Int>>,
    /** Files that came in each of the last hours, every origin. */
    val hourTotals: List<Int>,
    val bytes: Long,
    val capacity: Int,
) {
    /** Files that came in the last hour. */
    val lastHour: Int get() = hourTotals.firstOrNull() ?: 0

    /** Files that came in the last day. */
    val lastDay: Int get() = hourTotals.sum()
}

/** RS-137, RS-138: the steps of [Ed2kIndex] on disk. */
private object IndexDisk {
    /** One line of the text journal, null when it is not one. */
    fun parse(l: String): Ed2kIndexEntry? {
        val f = l.split('\t', limit = 6)
        if (f.size < 6 || f[0].length != 32 || fr.lillite.partage.core.Classifier.isBanned(f[5])) return null
        return Ed2kIndexEntry(f[0], f[5], f[1].toLongOrNull() ?: return null, f[2].toIntOrNull() ?: 0, f[3].toIntOrNull() ?: 0, f[4].toLongOrNull() ?: 0)
    }

    const val MD4_HEX = 32
    const val MAX_NAME = 300
    const val HEAD = 4096
    const val TAB = '\t'
    const val NL = '\n'

    /** One file waiting to be written: [e] as it came, by [origin], at [Ed2kIndexEntry.seen]. */
    class Pending(val e: Ed2kIndexEntry, val origin: Int, val user: Boolean)

    /** One row per file: the last answer, every way it came, the user's mark if any brought it. */
    fun joined(batch: List<Pending>): List<Ed2kStoredFile> = batch.groupBy { it.e.md4 }.map { (_, same) ->
        val last = same.last().e
        Ed2kStoredFile(
            last.md4, last.name, last.size, last.sources, last.complete, last.seen, same.minOf { it.e.seen },
            same.fold(0) { o, p -> o or p.origin }, same.any { it.user },
        )
    }

    /**
     * RS-137: the journal into the base from where it last stopped ([Ed2kStore.merged]: its first
     * bytes and its length then); all of it when it is new, restored, written again or shorter.
     */
    fun merge(st: Ed2kStore, file: File, parse: (String) -> Ed2kIndexEntry?) {
        if (!file.isFile) return
        val len = file.length()
        val head = headOf(file)
        val from = resumeAt(st.merged, head, len)
        if (from == len) return
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(from)
            val rows = java.io.FileInputStream(raf.fd).bufferedReader(Charsets.UTF_8).lineSequence()
            st.merge(rows.mapNotNull(parse).map { stored(it, Ed2kStore.Origin.USER, user = true) }, "$head:$len")
        }
    }

    /** Where the last taking-in stopped, when the journal is still the same file grown since; 0 otherwise. */
    private fun resumeAt(mark: String?, head: String, len: Long): Long {
        val parts = mark?.split(':')?.takeIf { it.size == 2 && it[0] == head } ?: return 0L
        return parts[1].toLongOrNull()?.takeIf { it <= len } ?: 0L
    }

    /** RS-137: the journal written again from the user's files of the base, newest [keep]. */
    fun rewriteJournal(st: Ed2kStore, file: File, keep: Int) {
        writeJournal(file, st.userFiles(keep).map { Ed2kIndexEntry(it.md4, it.name, it.size, it.sources, it.complete, it.seen) })
        // written again: taken in whole at the next start (idempotent)
    }

    fun writeJournal(file: File, rows: List<Ed2kIndexEntry>) = file.writeAtomically { out ->
        val w = out.bufferedWriter()
        rows.forEach { w.write(line(it)) }
        w.flush()
    }

    fun line(e: Ed2kIndexEntry) =
        listOf(e.md4, e.size, e.sources, e.complete, e.seen, e.name.replace(TAB, ' ').replace(NL, ' ').replace('\r', ' ')).joinToString(TAB.toString()) + NL

    private fun headOf(file: File): String {
        val b = ByteArray(HEAD)
        val n = file.inputStream().use { it.read(b) }.coerceAtLeast(0)
        val md = java.security.MessageDigest.getInstance("SHA-256").digest(b.copyOf(n))
        return md.take(8).joinToString("") { "%02x".format(it) }
    }

    fun entryOf(h: SearchHit, now: Long): Ed2kIndexEntry? {
        val md4 = (h.id as? ContentId.Ed2kHash)?.hex?.lowercase()?.takeIf { it.length == MD4_HEX } ?: return null
        // a name of the protection filter is never kept, so none of its words is ever asked for
        if (h.title.isBlank() || h.size <= 0 || fr.lillite.partage.core.Classifier.isBanned(h.title)) return null
        return Ed2kIndexEntry(md4, h.title.take(MAX_NAME), h.size, h.sources.coerceAtLeast(0), h.completeSources.coerceAtLeast(0), now)
    }

    fun stored(e: Ed2kIndexEntry, origin: Int, user: Boolean) = Ed2kStoredFile(e.md4, e.name, e.size, e.sources, e.complete, e.seen, e.seen, origin, user)
}

/**
 * RS-143: with no base open (the index in memory), a base left on disk from before holds files that
 * could not be marked: it goes (its files are seen again by the harvest), so that it never comes back
 * unmarked. Only its own files, one by one.
 */
internal fun Ed2kIndex.dropBase() {
    if (markStore != null) return
    for (suffix in listOf("", "-wal", "-shm", "-journal")) File(dbFile.path + suffix).takeIf { it.isFile }?.delete()
}

/**
 * RS-143: the words that tell what the user looks for: those the harvest takes from the user's
 * answers (the fixed ones every list uses say nothing of them) and those of [alsoPersonal] (the
 * works searched). A file named with one of them never leaves the phone.
 */
internal fun personalWords(index: Ed2kIndex, alsoPersonal: Collection<String>): Set<String> =
    // every word of the user's answers, not only the most frequent the harvest asks for now: a word it asked before
    // and dropped since still named the files it brought
    ((index.frequentWords(Int.MAX_VALUE) - HarvestWords.FIXED.toSet()) + wordsOf(alsoPersonal)).toSet()

/** RS-143: the words of [names] that could have been asked by the harvest (lowered, accent-free). */
internal fun wordsOf(names: Collection<String>): Set<String> {
    // the harvest's own rule (3 bytes, accents kept, then made accent-free), and the index's (3 letters once accent-free)
    val asked = HarvestText.wordsOf(names.toList(), Int.MAX_VALUE).flatMap { Ed2kStore.normOf(it).split(' ') }
    val named = names.flatMap { Ed2kStore.normOf(it).split(' ') }.filter(::harvestWord)
    return (asked + named).filter { it.isNotBlank() }.toSet()
}

private fun harvestWord(w: String): Boolean = (w.length >= 3 || cjkWord(w)) && w !in COMMON && !(w.all(Char::isDigit) && w.length < 4)

/** RS-169: a Chinese, Japanese or Korean word of 2 letters (6 bytes: a Kad keyword); 1 letter says too little. */
private fun cjkWord(w: String): Boolean = w.length == 2 && w.all(fr.lillite.partage.core.lang.Scripts::isIdeographic)

/**
 * RS-74, RS-169: the [limit] words found in most of [names], a name of a language holding more than
 * [share] of them counting [share] / its part only: the user's own language no longer fills the list
 * by itself. [share] 1.0 = every name counts once, as before.
 */
internal fun weightedWords(names: List<String>, share: Double, limit: Int): List<String> {
    val langs = if (share < 1.0) names.map { fr.lillite.partage.core.lang.HarvestLanguages.languageOf(it) } else emptyList()
    val parts = langs.filterNotNull().groupingBy { it }.eachCount()
    val weight = parts.mapValues { (_, n) -> (n.toDouble() / names.size).let { if (it > share) share / it else 1.0 } }
    val counts = HashMap<String, Double>()
    names.forEachIndexed { i, t ->
        val w = langs.getOrNull(i)?.let { weight[it] } ?: 1.0
        t.split(' ').toSet().filter(::harvestWord).forEach { counts.merge(it, w, Double::plus) }
    }
    return counts.entries.sortedByDescending { it.value }.take(limit).map { it.key }
}

/**
 * RS-170: the languages of the index: of the [LANGUAGE_SAMPLE] files first seen last, and of the
 * files first seen in the last day (as many at most). Each list: language code (« » = none told)
 * and files, the most first.
 */
data class Ed2kLanguages(val index: List<Pair<String, Int>>, val day: List<Pair<String, Int>>, val indexRead: Int, val dayRead: Int)

/** Files read for [Ed2kLanguages], in each of its two lists. */
const val LANGUAGE_SAMPLE = 20_000

private const val LANGUAGES_MS = 3 * 60_000L
private const val DAY_MS = 24 * 3_600_000L

/** RS-170: [Ed2kLanguages] at [now], read again at most once every 3 min; null when the index is off or not on disk. */
fun Ed2kIndex.languages(now: Long = System.currentTimeMillis()): Ed2kLanguages? {
    languagesRead?.takeIf { (at, _) -> now in at until at + LANGUAGES_MS }?.let { return it.second }
    val st = publicStore ?: return null
    return runCatching {
        val all = st.userFiles(LANGUAGE_SAMPLE, since = 0).map { it.name }
        val day = st.userFiles(LANGUAGE_SAMPLE, since = now - DAY_MS).map { it.name }
        Ed2kLanguages(languageCounts(all), languageCounts(day), all.size, day.size)
    }.getOrNull()?.also { languagesRead = now to it }
}

/**
 * RS-170: the files of each language among [names] (« » = no language told), the most first.
 */
fun languageCounts(names: List<String>): List<Pair<String, Int>> =
    names.groupingBy { fr.lillite.partage.core.lang.HarvestLanguages.languageOf(it) ?: "" }.eachCount().entries
        .sortedByDescending { it.value }.map { it.key to it.value }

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
