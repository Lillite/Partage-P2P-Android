package fr.lillite.partage.core.feed

import kotlinx.serialization.json.Json
import java.io.File

/**
 * Every item the Flux received (FX-1, FX-16), kept on disk as a log of JSON lines: each change
 * appends the item's new state, the last line of a key wins, and the log is rewritten compact
 * when it holds much more than the live items. Kept forever by default ([retentionDays] 0).
 *
 * Thread-safe; nothing here touches the network: the search (FX-2) runs on what was received.
 */
class FeedStore(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val items = LinkedHashMap<String, FeedItem>()
    private var logLines = 0
    /**
     * Every release ever received, even after a purge or « Effacer l'historique »: a release the
     * feeds still list comes back in the list, but never fires an alert twice.
     */
    private val known = HashSet<String>()
    private val knownFile = File(file.path + ".cles")
    @Volatile var version = 0L
        private set

    /**
     * PF-E6: one copy of the texts that hundreds of thousands of items repeat (a source's id and
     * name, a category, an attribute's name), instead of one per item read from the disk.
     */
    private val shared = HashMap<String, String>()

    private fun shared(s: String): String = shared.getOrPut(s) { s }

    /**
     * PF-E6: while texts are searched, the searched text of the items with letters outside ASCII
     * (accents, other alphabets), whose normalization is slow; an ASCII text is normalized again
     * each time, fast. Dropped [SEARCH_KEPT_NANOS] after the last search by text, so that the
     * memory is only taken while the user searches. An item changed is a new object: its old text
     * is never used for it.
     */
    private var slowTexts: java.util.IdentityHashMap<FeedItem, String>? = null
    private var lastTextSearch = 0L

    private fun searchableOf(i: FeedItem): String {
        val raw = i.searchedText
        if (raw.all { it.code < ASCII_END }) return fr.lillite.partage.core.normalize(raw)
        val texts = slowTexts ?: java.util.IdentityHashMap<FeedItem, String>().also { slowTexts = it }
        return texts.getOrPut(i) { fr.lillite.partage.core.normalize(raw) }
    }

    /** PF-E6: [expr] is searched now; the texts kept for it are let go once nobody searched for a while. */
    private fun searching(expr: fr.lillite.partage.core.SearchExpr?) {
        val now = System.nanoTime()
        if (expr != null) lastTextSearch = now
        else if (slowTexts != null && now - lastTextSearch > SEARCH_KEPT_NANOS) slowTexts = null
    }

    init { load() }

    val size: Int @Synchronized get() = items.size

    /** Bytes the Flux takes on the phone (FX-16). */
    val diskBytes: Long get() = file.length()

    @Synchronized fun get(key: String): FeedItem? = items[key]

    @Synchronized fun all(): List<FeedItem> = items.values.toList()

    /**
     * Adds what a source brought. An item already known only gains this new provenance (FX-1);
     * its read and favourite states stay. Returns the releases never received before, for the
     * alerts (one that was purged or cleared and comes back is listed again, not returned).
     */
    @Synchronized fun add(incoming: List<FeedItem>): List<FeedItem> {
        searching(null)
        val fresh = ArrayList<FeedItem>()
        val changed = ArrayList<FeedItem>()
        val newKeys = ArrayList<String>()
        for (it in incoming) {
            val known = items[it.key]
            if (known == null) {
                val item = lean(it.copy(received = clock()))
                items[item.key] = item
                changed += item
                if (this.known.add(item.key)) {
                    fresh += item
                    newKeys += item.key
                }
            } else {
                val merged = merge(known, it)
                if (merged != known) {
                    items[it.key] = lean(merged)
                    changed += merged
                }
            }
        }
        write(changed)
        if (newKeys.isNotEmpty()) runCatching { knownFile.appendText(newKeys.joinToString("\n", postfix = "\n")) }
        return fresh
    }

    /**
     * PF-E6: [i] as kept in memory, the same item: its repeated texts shared, its list of sources
     * no longer than it is. A list read from the disk keeps room for ten sources, most items have one.
     */
    private fun lean(i: FeedItem): FeedItem {
        val seen = when (i.seen.size) {
            0 -> emptyList()
            1 -> listOf(leanSeen(i.seen[0], i.title))
            else -> i.seen.mapTo(ArrayList(i.seen.size)) { leanSeen(it, i.title) }
        }
        val attrs = if (i.attrs.isEmpty()) emptyMap() else i.attrs.entries.associateTo(LinkedHashMap(i.attrs.size * 2)) { (k, v) -> shared(k) to v }
        return i.copy(category = shared(i.category), seen = seen, attrs = attrs)
    }

    private fun leanSeen(s: FeedSeen, title: String): FeedSeen {
        val id = shared(s.sourceId)
        // a name that is the item's own title (a page followed for its changes) is not one many items repeat
        val name = if (s.sourceName == title) title else shared(s.sourceName)
        return if (id === s.sourceId && name === s.sourceName) s else s.copy(sourceId = id, sourceName = name)
    }

    /** [known] with what [new], a later sighting of the same release, adds to it. */
    private fun merge(known: FeedItem, new: FeedItem): FeedItem {
        val newSeen = new.seen.filter { s -> known.seen.none { k -> k.sourceId == s.sourceId } }
        // a later source may know more: fill what the first one left empty
        // RS-79: a torrent first known by its name alone takes the full title and size when they come.
        val completes = known.title.endsWith(fr.lillite.partage.core.NAME_ONLY_MARK) && !new.title.endsWith(fr.lillite.partage.core.NAME_ONLY_MARK)
        return known.copy(
            title = if (completes) new.title else known.title,
            seen = known.seen + newSeen,
            size = if (known.size < 0 || (completes && new.size > 0)) new.size else known.size,
            magnet = known.magnet ?: new.magnet,
            torrentUrl = known.torrentUrl ?: new.torrentUrl,
            infoHash = known.infoHash ?: new.infoHash,
            page = known.page ?: new.page,
            seeders = maxOf(known.seeders, new.seeders),
            peers = maxOf(known.peers, new.peers),
            attrs = new.attrs + known.attrs,
            category = known.category.ifEmpty { new.category },
            description = known.description.ifEmpty { new.description },
            // RS-43: what the metadata gave stays; a hash once given by a private place (or a private
            // tracker's magnet, even one the known copy did not keep) stays private
            files = if (known.files >= 0) known.files else new.files,
            noCount = known.noCount || new.noCount || FeedEnrich.privateMagnet(new.magnet),
        )
    }

    /** Changes the state of some items (read, favourite, later, hidden). */
    @Synchronized fun change(keys: Collection<String>, f: (FeedItem) -> FeedItem) {
        val changed = keys.mapNotNull { k -> items[k]?.let { old -> f(old).takeIf { it != old } } }
        changed.forEach { items[it.key] = lean(it) }
        write(changed)
    }

    fun markRead(keys: Collection<String>, read: Boolean = true) = change(keys) { it.copy(read = read) }
    fun setFavorite(key: String, on: Boolean) = change(listOf(key)) { it.copy(favorite = on) }
    fun setLater(key: String, on: Boolean) = change(listOf(key)) { it.copy(later = on) }
    fun setHidden(keys: Collection<String>, on: Boolean) = change(keys) { it.copy(hidden = on) }

    /**
     * « Tout marquer lu » (FX-6): every item the filter shows, or older than [olderThan] when
     * given; items only from [muted] sources (masked from the list) are left as they are.
     */
    @Synchronized fun markAllRead(filter: FeedFilter = FeedFilter(), olderThan: Long = 0, muted: Set<String> = emptySet()) {
        val expr = FeedSearch.parse(filter.text)
        searching(expr)
        markRead(
            items.values.filter {
                !it.read && accepts(filter, expr, it) && (olderThan == 0L || it.received < olderThan) && shown(it, filter, muted)
            }.map { it.key },
        )
    }

    /** False for an item that only comes from sources masked from the list (FX-12), unless one is asked for. */
    fun shown(i: FeedItem, filter: FeedFilter, muted: Set<String>) =
        // PF-E6: read in place, without a set made for each of the items at each count
        muted.isEmpty() || filter.sources.isNotEmpty() || i.noSource || i.hasSourceOutside(muted)

    /** The items the filter keeps, sorted (FX-4, FX-5). */
    @Synchronized fun query(filter: FeedFilter = FeedFilter(), sort: FeedSort = FeedSort.DATE, limit: Int = Int.MAX_VALUE): List<FeedItem> {
        val expr = FeedSearch.parse(filter.text)
        searching(expr)
        val kept = items.values.filter { accepts(filter, expr, it) }
        val comparator: Comparator<FeedItem> = when (sort) {
            FeedSort.DATE -> compareByDescending<FeedItem> { it.published }.thenByDescending { it.received }
            FeedSort.SIZE -> compareByDescending { it.size }
            FeedSort.SEEDERS -> compareByDescending { it.seeders }
            FeedSort.NAME -> compareBy { it.title.lowercase() }
            FeedSort.SOURCE -> compareBy<FeedItem> { it.firstSource.lowercase() }.thenByDescending { it.published }
            FeedSort.POPULARITY, FeedSort.SIZE_ASC, FeedSort.FILES -> FeedFacts.comparator(sort)
        }
        // PF-E6: a few items asked (the widget, a preview): the first ones picked, the whole Flux not sorted
        if (limit < kept.size / FEW) return firstOf(kept, comparator, limit)
        return kept.sortedWith(comparator).take(limit)
    }

    /**
     * PF-E6: the [limit] first items of [list] in the order of [comparator], ties in the order of
     * [list]: the same as sorting all of them (a stable sort) and keeping the first [limit].
     */
    private fun firstOf(list: List<FeedItem>, comparator: Comparator<FeedItem>, limit: Int): List<FeedItem> {
        if (limit <= 0) return emptyList()
        // the worst of those kept on top: an item is kept when it comes before it
        val order = compareBy<IndexedValue<FeedItem>, FeedItem>(comparator) { it.value }.thenBy { it.index }
        val kept = java.util.PriorityQueue(limit + 1, order.reversed())
        list.forEachIndexed { index, item ->
            val candidate = IndexedValue(index, item)
            if (kept.size < limit) kept += candidate
            else if (order.compare(candidate, kept.peek()) < 0) {
                kept.poll()
                kept += candidate
            }
        }
        return kept.sortedWith(order).map { it.value }
    }

    /** Unread items per source (FX-6, FX-12 counters). */
    @Synchronized fun unreadBySource(): Map<String, Int> {
        val out = HashMap<String, Int>()
        // PF-E6: counted in place; a source named twice in one item counts it once, as the set did
        for (i in items.values) {
            if (i.read || i.hidden) continue
            i.seen.forEachIndexed { n, s -> if ((0 until n).none { i.seen[it].sourceId == s.sourceId }) out.merge(s.sourceId, 1, Int::plus) }
        }
        return out
    }

    /** Unread items in the list (FX-25 badge), those of masked sources left out. */
    @Synchronized fun unread(muted: Set<String> = emptySet()): Int = items.values.count { !it.read && !it.hidden && shown(it, FeedFilter(), muted) }

    /** The categories seen, for the filter (FX-4). */
    @Synchronized fun categories(): List<String> = items.values.map { it.category }.filter { it.isNotBlank() }.distinct().sorted()

    /**
     * Drops what is older than [retentionDays] (FX-16; 0 keeps everything, the default).
     * Favourites and « à voir plus tard » always stay (FX-7).
     */
    @Synchronized fun purge(retentionDays: Int): Int {
        if (retentionDays <= 0) return 0
        val limit = clock() - retentionDays * DAY_MS
        val gone = items.values.filter { it.received < limit && !it.favorite && !it.later }.map { it.key }
        gone.forEach { items.remove(it) }
        if (gone.isNotEmpty()) compact()
        return gone.size
    }

    /** Forgets every item (from the settings, after a confirmation). */
    @Synchronized fun clear() { items.clear(); compact() }

    /** RS-79: forgets one item for good (a torrent whose metadata showed it private or banned), favourite or not. */
    @Synchronized fun remove(key: String): Boolean {
        if (items.remove(key) == null) return false
        compact()
        return true
    }

    /** Forgets the items of a source the user removed, except favourites. */
    @Synchronized fun forgetSource(sourceId: String) {
        val gone = items.values.filter { it.seen.all { s -> s.sourceId == sourceId } && !it.favorite && !it.later }.map { it.key }
        gone.forEach { items.remove(it) }
        if (gone.isNotEmpty()) compact()
    }

    private fun accepts(f: FeedFilter, expr: fr.lillite.partage.core.SearchExpr?, i: FeedItem): Boolean =
        (f.withHidden || !i.hidden) &&
            (f.networks.isEmpty() || i.network in f.networks) &&
            (f.sources.isEmpty() || i.seen.any { it.sourceId in f.sources }) &&
            (f.categories.isEmpty() || i.category in f.categories) &&
            (f.minSize <= 0 || i.size >= f.minSize) &&
            (f.maxSize <= 0 || (i.size in 0..f.maxSize)) &&
            (f.since <= 0 || i.received >= f.since) &&
            (!f.unreadOnly || !i.read) &&
            (!f.favoritesOnly || i.favorite) &&
            (!f.laterOnly || i.later) &&
            (expr == null || expr.matches(searchableOf(i)))

    private fun load() {
        if (file.exists()) runCatching {
            file.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.isBlank()) return@forEach
                    logLines++
                    runCatching { json.decodeFromString(FeedItem.serializer(), line) }.getOrNull()?.let { items[it.key] = lean(it) }
                }
            }
        }
        // PF-E6: the keys of the items kept are the items' own (one copy each), read before the others
        items.keys.forEach { known += it }
        runCatching { if (knownFile.exists()) knownFile.forEachLine { if (it.isNotBlank()) known += it } }
        if (!file.exists()) return
        if (logLines > items.size * 2 + COMPACT_SLACK) compact()
    }

    private fun write(changed: List<FeedItem>) {
        if (changed.isEmpty()) return
        version++
        if (logLines + changed.size > items.size * 2 + COMPACT_SLACK) { compact(); return }
        file.parentFile?.mkdirs()
        runCatching {
            file.appendText(changed.joinToString("") { json.encodeToString(FeedItem.serializer(), it) + "\n" })
            logLines += changed.size
        }
    }

    private fun compact() {
        version++
        // PF-E6: the shared texts again from the items kept, those of items gone let go
        shared.clear()
        items.values.forEach { i ->
            shared(i.category)
            i.seen.forEach {
                shared(it.sourceId)
                if (it.sourceName != i.title) shared(it.sourceName)
            }
            i.attrs.keys.forEach { shared(it) }
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        runCatching {
            tmp.bufferedWriter().use { w -> items.values.forEach { w.write(json.encodeToString(FeedItem.serializer(), it)); w.write("\n") } }
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            logLines = items.size
        }
    }

    companion object {
        const val DAY_MS = 24 * 3_600_000L
        private const val COMPACT_SLACK = 1_000

        /** PF-E6: fewer items asked than the Flux holds divided by this: the first ones are picked, not all sorted. */
        private const val FEW = 8
        private const val ASCII_END = 0x80

        /** PF-E6: how long the slow texts of a search are kept after the last search by text (30 s). */
        private const val SEARCH_KEPT_NANOS = 30_000_000_000L
    }
}
