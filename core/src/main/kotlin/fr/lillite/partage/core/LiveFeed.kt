package fr.lillite.partage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Where a file of the live feed was seen. */
enum class FeedOrigin(val label: String, val detail: String) {
    DHT("DHT", "torrents que notre nœud DHT découvre (index DHT)"),
    KAD("Kad", "fichiers que des clients eMule publient chez notre nœud Kad"),
    SITES("Sites publics", "dernières mises en ligne des sites publics activés"),
    ACCOUNTS("Sites à compte", "dernières mises en ligne des sites où tu es connecté"),
    PEERTUBE("PeerTube", "nouvelles vidéos des serveurs PeerTube ajoutés"),
    ARCHIVE("Internet Archive", "derniers ajouts d'Internet Archive"),
}

/** Rhythms of the feed's site requests: those of RSS readers (Prowlarr, Sonarr: 15 min at least). */
object FeedRhythm {
    const val PUBLIC_MS = 15 * 60_000L
    const val ACCOUNTS_MS = 30 * 60_000L
}

/** RS-79: ends the title of a torrent known by its name alone (its file list not read yet). */
const val NAME_ONLY_MARK = " (nom seulement)"

/** RS-82: files the live feed keeps (it was 3 000: the DHT alone brings thousands an hour). */
const val LIVE_FEED_MAX = 20_000

data class FeedItem(val origin: FeedOrigin, val hit: SearchHit, val at: Long)

/** A source that can say what it got lately, without words to search for (Prowlarr's « RSS »). */
interface RecentSource {
    val name: String
    val feedOrigin: FeedOrigin
    /** How often it is asked while the feed is on screen. */
    val recentEveryMillis: Long
    suspend fun recent(): List<SearchHit>
}

/**
 * Files seen lately on every network the phone is on, newest first: what our own DHT and Kad
 * nodes come across, and what the sites list as just published. No network shows everything
 * that is added in the world: only what reaches this phone.
 */
class LiveFeed(private val max: Int = LIVE_FEED_MAX) {
    private val keys = HashSet<String>()
    /** RS-79: keys of the items shown by their name alone, the only ones a later copy may complete. */
    private val nameOnly = HashSet<String>()
    private val order = ArrayDeque<FeedItem>()
    private val _items = MutableStateFlow<List<FeedItem>>(emptyList())
    val items: StateFlow<List<FeedItem>> = _items.asStateFlow()

    private val pending = java.util.concurrent.ConcurrentLinkedQueue<Pair<FeedOrigin, SearchHit>>()

    /**
     * From a network thread (DHT, Kad): only queued, so that a burst of publishes costs nothing;
     * [flush] puts them in the feed (once a second while the app runs, see [pump]).
     */
    fun offer(origin: FeedOrigin, hit: SearchHit) {
        if (pending.size < 10_000) pending.add(origin to hit)
    }

    /** Moves the queued files into the feed; returns how many were new. */
    fun flush(at: Long = System.currentTimeMillis()): Int {
        if (pending.isEmpty()) return 0
        val batch = ArrayList<Pair<FeedOrigin, SearchHit>>()
        while (true) batch += pending.poll() ?: break
        return batch.groupBy({ it.first }, { it.second }).entries.sumOf { (o, hits) -> addAll(o, hits, at) }
    }

    /** Flushes the queue every [everyMillis] for as long as the caller runs it. */
    suspend fun pump(everyMillis: Long = 1_000) { while (true) { flush(); delay(everyMillis) } }

    fun addAll(origin: FeedOrigin, hits: List<SearchHit>, at: Long = System.currentTimeMillis()): Int = synchronized(this) {
        var n = 0
        var changed = false
        for (hit in hits) {
            if (hit.title.isBlank() || Classifier.classify(hit.title).banned) continue
            val key = hit.id?.key ?: hit.link
            if (!keys.add(key)) {
                // RS-79: a file shown by its name alone is completed in place when its file list comes.
                if (upgrade(key, hit)) changed = true
                continue
            }
            order.addFirst(FeedItem(origin, hit, at))
            if (hit.title.endsWith(NAME_ONLY_MARK)) nameOnly += key
            n++
            while (order.size > max) order.removeLast().let { val k = it.hit.id?.key ?: it.hit.link; keys.remove(k); nameOnly.remove(k) }
        }
        if (n > 0 || changed) _items.value = order.toList()
        n
    }

    /** RS-79: replaces a « name only » item of [key] by [hit] when [hit] is complete; keeps its place and origin. */
    private fun upgrade(key: String, hit: SearchHit): Boolean {
        // Most repeats are complete copies of complete items: no scan for them.
        if (key !in nameOnly || hit.title.endsWith(NAME_ONLY_MARK)) return false
        val i = order.indexOfFirst { (it.hit.id?.key ?: it.hit.link) == key }
        nameOnly -= key
        if (i < 0) return false
        order[i] = order[i].copy(hit = hit)
        return true
    }

    /** RS-79: takes a file out (its metadata showed a private or banned torrent); true when it was there. */
    fun remove(key: String): Boolean = synchronized(this) {
        if (!keys.remove(key)) return false
        nameOnly -= key
        order.removeAll { (it.hit.id?.key ?: it.hit.link) == key }
        _items.value = order.toList()
        true
    }

    fun clear() = synchronized(this) { keys.clear(); nameOnly.clear(); order.clear(); _items.value = emptyList() }

    /**
     * Asks each source for its latest files while [active] is above 0 (the feed is on screen),
     * every [RecentSource.recentEveryMillis] times [active] (more on mobile data).
     */
    suspend fun poll(sources: List<RecentSource>, active: StateFlow<Int>, timeoutMillis: Long = 45_000) = coroutineScope {
        for (source in sources) launch {
            var last = 0L
            while (true) {
                val factor = active.first { it > 0 }
                val wait = last + source.recentEveryMillis * factor - System.currentTimeMillis()
                if (last > 0 && wait > 0) { delay(minOf(wait, 15_000L)); continue }
                last = System.currentTimeMillis()
                try {
                    val hits = withTimeout(timeoutMillis) { source.recent() }
                    val n = addAll(source.feedOrigin, hits)
                    if (n > 0) Journal.d("Direct", "${source.name} : $n nouveaux")
                } catch (e: CancellationException) {
                    if (e is kotlinx.coroutines.TimeoutCancellationException) Journal.d("Direct", "${source.name} : délai dépassé") else throw e
                } catch (e: Exception) {
                    Journal.d("Direct", "${source.name} : ${e.message}")
                }
            }
        }
    }
}

/** One result on its own, shown like a merged search result. */
fun SearchHit.asMerged(): MergedHit = MergedHit(
    key = id?.key ?: link, title = title, size = size, links = listOf(this), networks = setOf(network),
    origins = setOf(origin), sources = sources, completeSources = completeSources, score = 0.0, meta = meta,
)
