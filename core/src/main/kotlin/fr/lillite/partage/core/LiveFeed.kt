package fr.lillite.partage.core

import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/** Where a file of the live feed was seen. */
enum class FeedOrigin(private val labelKey: String, private val detailKey: String) {
    DHT("live.origin.dht.label", "live.origin.dht.detail"),
    KAD("live.origin.kad.label", "live.origin.kad.detail"),

    /** RS-75: what the eD2k servers send back to our searches and to the gentle harvest (RS-76). */
    ED2K("live.origin.ed2k.label", "live.origin.ed2k.detail"),
    SITES("live.origin.sites.label", "live.origin.sites.detail"),
    ACCOUNTS("live.origin.accounts.label", "live.origin.accounts.detail"),
    PEERTUBE("live.origin.peertube.label", "live.origin.peertube.detail"),
    ARCHIVE("live.origin.archive.label", "live.origin.archive.detail"),
    ;

    /** In the user's language (CF-62). */
    val label: String get() = Texts.get(labelKey)

    /** In the user's language (CF-62). */
    val detail: String get() = Texts.get(detailKey)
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

/** RS-147: servers kept for one file of the live feed. */
const val LIVE_FEED_MAX_VIA = 20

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
class LiveFeed(private val max: Int = LIVE_FEED_MAX, paces: File? = null) {
    private val keys = HashSet<String>()

    /** RS-79: keys of the items shown by their name alone, the only ones a later copy may complete. */
    private val nameOnly = HashSet<String>()
    private val order = ArrayDeque<FeedItem>()

    /** RS-147: the eD2k servers that gave each file the feed holds. */
    val via = ServerVia()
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
    suspend fun pump(everyMillis: Long = 1_000) {
        while (true) {
            BackgroundErrors.guarded("Flux", "en direct") { flush() }
            delay(everyMillis)
        }
    }

    /** DG-33: files received per origin since launch (not limited by [max], unlike [items]). */
    private val received = java.util.concurrent.ConcurrentHashMap<FeedOrigin, java.util.concurrent.atomic.AtomicLong>()

    fun received(origin: FeedOrigin): Long = received[origin]?.get() ?: 0

    /** RS-81: new files per origin within the last hour (read with [receivedLastHour]). */
    private val lastHour = java.util.concurrent.ConcurrentHashMap<FeedOrigin, HourCounter>()
    internal val hourCounts: Map<FeedOrigin, HourCounter> get() = lastHour

    fun addAll(origin: FeedOrigin, hits: List<SearchHit>, at: Long = System.currentTimeMillis()): Int = synchronized(this) {
        var n = 0
        var changed = false
        for (hit in hits) {
            if (refused(hit)) continue
            val key = hit.id?.key ?: hit.link
            // RS-147: a file seen again by another server says so (the Flux adds that server to it at its next reading)
            via.note(key, hit.via, at)
            if (!keys.add(key)) {
                // RS-79: a file shown by its name alone is completed in place when its file list comes.
                if (upgrade(key, hit)) changed = true
                continue
            }
            order.addFirst(FeedItem(origin, hit, at))
            if (hit.title.endsWith(NAME_ONLY_MARK)) nameOnly += key
            n++
            trim()
        }
        if (n > 0) {
            received.getOrPut(origin) { java.util.concurrent.atomic.AtomicLong() }.addAndGet(n.toLong())
            lastHour.getOrPut(origin) { HourCounter() }.add(n.toLong(), at)
        }
        if (n > 0 || changed) _items.value = order.toList()
        n
    }

    /** Drops the oldest items past [max], with their keys. */
    private fun trim() {
        while (order.size > max) order.removeLast().let { val k = it.hit.id?.key ?: it.hit.link; keys.remove(k); nameOnly.remove(k); via.forget(k) }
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
        via.forget(key)
        order.removeAll { (it.hit.id?.key ?: it.hit.link) == key }
        _items.value = order.toList()
        true
    }

    fun clear() = synchronized(this) { keys.clear(); nameOnly.clear(); order.clear(); via.clear(); _items.value = emptyList() }

    /**
     * DG-31: one pace per source, shared by every reader of this feed (the live screen and the
     * background reading of the Flux), so that opening the screen never asks a site again sooner
     * than its rhythm, and an error or a « slow down » holds both.
     */
    val pace = FeedPace(paces)

    /**
     * Asks each source for its latest files while [active] is above 0 (the feed is on screen, or
     * the Flux reads it in the background), every [everyMillis] of the source times [active] (more
     * on mobile data), never sooner than [FeedPace] allows after an error or a « slow down ».
     * [staggerMillis] spaces the first requests of the sources (no burst at start).
     */
    suspend fun poll(
        sources: List<RecentSource>,
        active: StateFlow<Int>,
        timeoutMillis: Long = 45_000,
        everyMillis: (RecentSource) -> Long = { it.recentEveryMillis },
        staggerMillis: Long = 0,
    ) = coroutineScope {
        for ((index, source) in sources.withIndex()) launch {
            if (staggerMillis > 0) delay(index * staggerMillis)
            while (true) {
                val factor = active.first { it > 0 }
                val every = maxOf(source.recentEveryMillis, everyMillis(source)) * factor
                val wait = pace.wait(source.name, every)
                if (wait > 0) delay(minOf(wait, 15_000L))
                else if (pace.claim(source.name, every, keep = source.recentEveryMillis >= FeedRhythm.ACCOUNTS_MS || source.feedOrigin == FeedOrigin.ACCOUNTS)) ask(source, every, timeoutMillis)
            }
        }
    }

    /** One request to [source]; its outcome goes to [pace] (DG-31). */
    private suspend fun ask(source: RecentSource, every: Long, timeoutMillis: Long) {
        try {
            val hits = withTimeout(timeoutMillis) { source.recent() }
            pace.ok(source.name)
            val n = addAll(source.feedOrigin, hits)
            if (n > 0) Journal.d("Direct", "${source.name} : $n nouveaux")
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            val pause = pace.failed(source.name, every, Texts.get("live.timeout"))
            Journal.d("Direct", "${source.name} : délai dépassé, prochain essai dans ${pause / 60_000} min")
        } catch (e: Exception) {
            val pause = pace.failed(source.name, every, e.message)
            Journal.d("Direct", "${source.name} : ${e.message}, prochain essai dans ${pause / 60_000} min")
        }
    }
}

/**
 * DG-31: when each site of the live feed may be asked again. A success keeps the source's own
 * rhythm; each error in a row doubles the wait (up to [MAX_BACKOFF_MS]); a site that asks to slow
 * down (HTTP 429, 503) is left alone for [SLOW_DOWN_MS] at least. Shared by every reader, and safe
 * to call from several coroutines.
 */
class FeedPace(private val file: File? = null, private val clock: () -> Long = { Elapsed.source() }) {
    /** Times by [clock], which no change of date moves (PN-10). */
    private class State(var last: Long? = null, var failures: Int = 0, var until: Long = Long.MIN_VALUE)

    private val states: HashMap<String, State> by lazy { load() }

    /** When the sites with an account were asked, kept in [file]: a restart of the app does not ask them again sooner. */
    private val kept = HashMap<String, Moment>()

    private fun load(): HashMap<String, State> {
        val out = HashMap<String, State>()
        runCatching { file?.takeIf { it.isFile }?.let { JSON.decodeFromString(MOMENTS, it.readText()) } }.getOrNull()?.let(kept::putAll)
        val at = Moment.now()
        for ((name, m) in kept) out[name] = State(last = clock() - (m.age(at.clock, at.elapsed) ?: 0L))
        return out
    }

    /** Milliseconds left before [name] may be asked (0: now), for a rhythm of [every]. */
    @Synchronized fun wait(name: String, every: Long): Long {
        val st = states[name] ?: return 0
        val next = maxOf(st.last?.let { it + every } ?: Long.MIN_VALUE, st.until)
        return if (next == Long.MIN_VALUE) 0 else (next - clock()).coerceAtLeast(0)
    }

    /** Takes the turn of [name]: false if another reader took it in the meantime. [keep]: also after a restart. */
    @Synchronized fun claim(name: String, every: Long, keep: Boolean = false): Boolean {
        if (wait(name, every) > 0) return false
        states.getOrPut(name) { State() }.last = clock()
        if (keep) {
            kept[name] = Moment.now()
            runCatching { file?.writeTextAtomically(JSON.encodeToString(MOMENTS, kept), sync = false) }
        }
        return true
    }

    @Synchronized fun ok(name: String) { states[name]?.let { it.failures = 0; it.until = Long.MIN_VALUE } }

    /** Records an error; returns the pause before the next request. */
    @Synchronized fun failed(name: String, every: Long, message: String?): Long {
        val st = states.getOrPut(name) { State(last = clock()) }
        st.failures++
        var pause = (every shl minOf(st.failures - 1, 4)).coerceAtMost(maxOf(MAX_BACKOFF_MS, every))
        if (slowDown(message)) pause = maxOf(pause, SLOW_DOWN_MS)
        st.until = clock() + pause
        return pause
    }

    /** Errors in a row of [name] (0 after a success). */
    @Synchronized fun failures(name: String): Int = states[name]?.failures ?: 0

    companion object {
        const val SLOW_DOWN_MS = 60 * 60_000L
        const val MAX_BACKOFF_MS = 6 * 60 * 60_000L
        private val JSON = Json { ignoreUnknownKeys = true }
        private val MOMENTS = MapSerializer(String.serializer(), Moment.serializer())

        fun slowDown(message: String?): Boolean = message != null && (message.startsWith("HTTP 429") || message.startsWith("HTTP 503"))
    }
}

/** RS-81: files [origin] brought within the hour before [at]. */
fun LiveFeed.receivedLastHour(origin: FeedOrigin, at: Long = System.currentTimeMillis()): Long = hourCounts[origin]?.count(at) ?: 0

/** A file without a title, or with a banned one, never enters the live feed. */
private fun refused(hit: SearchHit): Boolean = hit.title.isBlank() || Classifier.classify(hit.title).banned

/** One result on its own, shown like a merged search result. */
fun SearchHit.asMerged(): MergedHit = MergedHit(
    key = id?.key ?: link, title = title, size = size, links = listOf(this), networks = setOf(network),
    origins = setOf(origin), sources = sources, completeSources = completeSources, score = 0.0, meta = meta,
)

/** RS-147: the eD2k servers (« host:port ») that gave each file (by its key), with when each one first did; [LIVE_FEED_MAX_VIA] a file. */
class ServerVia {
    private val by = HashMap<String, LinkedHashMap<String, Long>>()

    /** [servers] gave the file of [key] at [at]; true when one of them is new for it. */
    @Synchronized fun note(key: String, servers: List<String>, at: Long): Boolean {
        if (servers.isEmpty()) return false
        val known = by.getOrPut(key) { LinkedHashMap() }
        var added = false
        for (s in servers) if (known.size < LIVE_FEED_MAX_VIA && known.putIfAbsent(s, at) == null) added = true
        return added
    }

    @Synchronized fun forget(key: String) {
        by.remove(key)
    }

    @Synchronized fun clear() = by.clear()

    /** RS-148: files per server. */
    @Synchronized fun counts(): Map<String, Int> = HashMap<String, Int>().also { n -> by.values.forEach { m -> m.keys.forEach { s -> n.merge(s, 1, Int::plus) } } }

    /** The servers that gave [item]'s file, with when each one first did (empty when none is known). */
    @Synchronized fun of(item: FeedItem): Map<String, Long> = by[item.hit.id?.key ?: item.hit.link]?.let { LinkedHashMap(it) }.orEmpty()
}
