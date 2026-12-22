package fr.lillite.partage.bittorrent

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * RS-51/RS-52: pace of the DHT index at full power (app on screen, or Wi-Fi on the charger).
 * Every window (30 s) the engine reports what happened; the pace climbs while it pays and the
 * phone stays cool, halves as soon as the phone warms up or memory runs short.
 *
 * - Metadata workers: +8 while the torrents read per worker hold (at least 75 % of the previous
 *   window), -8 when they drop: more workers than peers worth asking only waste sockets.
 * - BEP 51 requests per second: +10 while the waiting queue has room, -10 once it is full (the
 *   metadata stage is then the limit and more samples would only be thrown away).
 */
class IndexPace(
    val minWorkers: Int = META_WORKERS_BOOSTED,
    val maxWorkers: Int = META_WORKERS_MAX,
    val minRate: Int = CRAWL_RATE_BOOSTED,
    val maxRate: Int = CRAWL_RATE_MAX,
) {
    @Volatile var workers = minWorkers
        private set

    @Volatile var rate = minRate
        private set
    private var lastPerWorker = -1.0

    /**
     * [fetched]: torrents read in the window; [queueFull]: the metadata queue had no room;
     * [hot]: Android's thermal state is moderate or above; [lowMemory]: less than 1/8 of the heap free.
     */
    @Synchronized
    fun adjust(fetched: Long, queueFull: Boolean, hot: Boolean, lowMemory: Boolean) {
        if (hot || lowMemory) {
            workers = (workers / 2).coerceAtLeast(minWorkers)
            rate = (rate / 2).coerceAtLeast(minRate)
            lastPerWorker = -1.0
            return
        }
        val perWorker = fetched.toDouble() / workers
        workers = when {
            lastPerWorker < 0 || perWorker >= lastPerWorker * 0.75 -> workers + STEP_WORKERS
            else -> workers - STEP_WORKERS
        }.coerceIn(minWorkers, maxWorkers)
        lastPerWorker = perWorker
        rate = (if (queueFull) rate - STEP_RATE else rate + STEP_RATE).coerceIn(minRate, maxRate)
    }

    /** Back to the start (full power left, or the index stopped). */
    @Synchronized
    fun reset() {
        workers = minWorkers
        rate = minRate
        lastPerWorker = -1.0
    }

    companion object {
        const val STEP_WORKERS = 8
        const val STEP_RATE = 10
        const val WINDOW_MS = 30_000L
    }
}

/**
 * RS-49: the index's funnel, step by step, so the bench and the Tools screen show where the
 * limit is: hashes queued, metadata tried, peer searches, with or without peers, torrents read
 * by our own BEP 9 reader or by libtorrent, and each failure by its cause.
 */
class IndexFunnel {
    val queued = AtomicLong()
    val tried = AtomicLong()
    val peerSearches = AtomicLong()
    val withPeers = AtomicLong()
    val noPeers = AtomicLong()
    val fastOk = AtomicLong()
    val slowTried = AtomicLong()
    val slowOk = AtomicLong()
    val parked = AtomicLong()
    val retried = AtomicLong()

    /** RS-50: peers found by one question to the node that sampled the torrent (BEP 51 source). */
    val fromSource = AtomicLong()

    /** RS-50: torrents read from the peer that announced them to us (no DHT question at all). */
    val fromAnnouncer = AtomicLong()

    /** RS-50: full get_peers searches (only when neither shortcut gave peers). */
    val fullSearches = AtomicLong()

    /**
     * Bench and diagnostics, from libtorrent's session counters: DHT messages sent and received, and
     * incoming ones it ignored (over dht_upload_rate_limit, blocked or unreadable).
     */
    val dhtOut = AtomicLong()
    val dhtIn = AtomicLong()
    val dhtInDropped = AtomicLong()

    /** Times libtorrent reported lost alerts (each report may stand for many). */
    val alertsDropped = AtomicLong()

    /** RS-56: torrents seen elsewhere in the app (public sites, Flux, other users' indexes) and queued. */
    val seenElsewhere = AtomicLong()

    /** RS-57: torrents given by the full scrape of public trackers and queued. */
    val fromFullScrape = AtomicLong()

    /** RS-58: torrents kept by their name only (metadata unread), and those completed later. */
    val nameOnly = AtomicLong()
    val nameCompleted = AtomicLong()

    /** RS-56: the user's own public torrents, added with their metadata (no request at all). */
    val ownTorrents = AtomicLong()

    /** RS-87: peers heard announcing a torrent we have, given to that torrent. */
    val heardPeersGiven = AtomicLong()

    /** RS-60: new hashes refused because their node (or its network block) went over its quota. */
    val poisonRefused = AtomicLong()

    /** RS-69: indexed torrents seen again (sampled once more), their « last seen » moved. */
    val seenAgain = AtomicLong()

    /** RS-69: swarms read again by the slow round (popular ones first, then the oldest readings). */
    val rescraped = AtomicLong()
    private val failures = ConcurrentHashMap<Bep9Fetcher.Failure, AtomicLong>()

    fun fail(why: Bep9Fetcher.Failure) {
        failures.getOrPut(why) { AtomicLong() }.incrementAndGet()
    }

    data class Snapshot(
        val queued: Long = 0,
        val tried: Long = 0,
        val peerSearches: Long = 0,
        val withPeers: Long = 0,
        val noPeers: Long = 0,
        val fastOk: Long = 0,
        val slowTried: Long = 0,
        val slowOk: Long = 0,
        val parked: Long = 0,
        val retried: Long = 0,
        val failures: Map<String, Long> = emptyMap(),
        val fromSource: Long = 0,
        val fromAnnouncer: Long = 0,
        val fullSearches: Long = 0,
        val dhtOut: Long = 0,
        val dhtIn: Long = 0,
        val dhtInDropped: Long = 0,
        val alertsDropped: Long = 0,
        val seenElsewhere: Long = 0,
        val fromFullScrape: Long = 0,
        val nameOnly: Long = 0,
        val nameCompleted: Long = 0,
        val ownTorrents: Long = 0,
        val heardPeersGiven: Long = 0,
        val poisonRefused: Long = 0,
        val seenAgain: Long = 0,
        val rescraped: Long = 0,
    )

    fun snapshot() = Snapshot(
        queued.get(), tried.get(), peerSearches.get(), withPeers.get(), noPeers.get(), fastOk.get(),
        slowTried.get(), slowOk.get(), parked.get(), retried.get(),
        failures.entries.associate { it.key.name to it.value.get() },
        fromSource.get(), fromAnnouncer.get(), fullSearches.get(), dhtOut.get(), dhtIn.get(), dhtInDropped.get(), alertsDropped.get(),
        seenElsewhere.get(), fromFullScrape.get(), nameOnly.get(), nameCompleted.get(), ownTorrents.get(),
        heardPeersGiven.get(), poisonRefused.get(), seenAgain.get(), rescraped.get(),
    )
}

/**
 * RS-50: where to look first for the peers of a queued torrent, by info-hash: the DHT node that
 * sampled it (BEP 51 samples are torrents that node keeps peers for, so one get_peers to it is
 * enough) or the peer that announced it to us. Bounded; the oldest are forgotten first; each hint
 * is used once.
 */
class PeerHints(private val max: Int = 20_000) {
    private val map = object : java.util.LinkedHashMap<String, Pair<String, Int>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, Int>>?) = size > max
    }

    @Synchronized fun put(hash: String, host: String, port: Int) {
        if (port in 1..65535 && host.isNotBlank()) map[hash.lowercase()] = host to port
    }

    @Synchronized fun take(hash: String): Pair<String, Int>? = map.remove(hash.lowercase())

    @get:Synchronized val size get() = map.size
}

/**
 * RS-58: the name (and size, 0 when unknown) of a torrent as given before its metadata: by a
 * public site, a feed, or a DHT node (« n »). Used when the metadata cannot be read, so the
 * torrent is still found by its name. Bounded; the oldest are forgotten; each used once.
 */
class NameHints(private val max: Int = 20_000) {
    private val map = object : java.util.LinkedHashMap<String, Pair<String, Long>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, Long>>?) = size > max
    }

    /** Keeps the first name given (a later one, from a DHT node, does not replace a site's). */
    @Synchronized fun put(hash: String, name: String, size: Long = 0) {
        val n = name.trim().take(MAX_NAME)
        if (n.isNotEmpty()) map.putIfAbsent(hash.lowercase(), n to size.coerceAtLeast(0))
    }

    @Synchronized fun take(hash: String): Pair<String, Long>? = map.remove(hash.lowercase())

    @get:Synchronized val size get() = map.size

    private companion object {
        const val MAX_NAME = 300
    }
}

/**
 * RS-53: torrents whose peer search found nobody wait here instead of holding a worker, and are
 * tried once more after [delayMs]; a second miss drops them (the crawler may hear them again).
 */
class ParkedHashes(private val delayMs: Long = 3_600_000L, private val max: Int = 20_000) {
    private val waiting = LinkedHashMap<String, Long>()
    private val retried = LinkedHashSet<String>()

    /** True when parked; false when it already had its second chance (or the list is full). */
    @Synchronized
    fun park(hash: String, now: Long = System.currentTimeMillis()): Boolean {
        if (hash in retried) {
            retried -= hash
            return false
        }
        // Removed first, so a hash parked again goes to the end (insertion order = due order).
        waiting.remove(hash)
        if (waiting.size >= max) return false
        waiting[hash] = now + delayMs
        return true
    }

    /** Up to [limit] hashes whose wait is over, oldest first; each comes back once. */
    @Synchronized
    fun due(limit: Int, now: Long = System.currentTimeMillis()): List<String> {
        val out = ArrayList<String>()
        val it = waiting.entries.iterator()
        while (it.hasNext() && out.size < limit) {
            val e = it.next()
            if (e.value > now) break // insertion order = due order (same delay for all)
            it.remove()
            retried += e.key
            if (retried.size > max) retried.remove(retried.first())
            out += e.key
        }
        return out
    }

    @get:Synchronized val size: Int get() = waiting.size
}
