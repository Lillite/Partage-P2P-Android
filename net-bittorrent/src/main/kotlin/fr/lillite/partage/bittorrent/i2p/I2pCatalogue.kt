package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.bittorrent.DhtEntry
import fr.lillite.partage.bittorrent.DhtIndex
import fr.lillite.partage.bittorrent.FullScrape
import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.bittorrent.toHit
import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.trackers.TrackerSources
import java.io.File
import java.io.PushbackInputStream
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/**
 * IP-1, IP-3 and IP-4: the catalogue of the torrents that live on I2P, searchable on its own.
 *
 * - IP-1: the full scrape of I2P's open trackers (once a day each, as [FullScrape] rules it), read
 *   through the router's HTTP proxy, gives every active torrent they track.
 * - IP-3: info-hashes heard on the I2P DHT (announced to us, or asked of us) join the same queue.
 * - Their metadata is read from their I2P swarms (a magnet with the I2P trackers, which makes it an
 *   I2P torrent for libtorrent), and kept in an index of its own ([index]), so a search shows what
 *   I2P alone brought (BD-12).
 * - IP-4: each such read connects to I2P peers, whose « port » message gives the I2P DHT its
 *   first nodes, as i2psnark's announce to its backup tracker does.
 *
 * Never a private torrent (its flag or a known private tracker): it is dropped and never asked again.
 */
class I2pCatalogue(
    private val dir: File,
    /** Opens an I2P address (GET) through the router's HTTP proxy. */
    open: (String) -> FullScrape.Reply,
    val index: DhtIndex = DhtIndex(File(dir.apply { mkdirs() }, "i2p-index.jsonl"), maxEntries = MAX_ENTRIES),
) {
    private val scrape = FullScrape(File(dir, "scrape").apply { mkdirs() }) { url ->
        val host = FullScrape.keyOf(url)
        runCatching { peeked(openShortOrLong(open, url)) }
            .onSuccess { (r, start) -> answers[host] = "HTTP ${r.code}" + if (start.isEmpty()) "" else ", « $start »" }
            .onFailure { answers[host] = it.javaClass.simpleName }
            .getOrThrow()
            .first
    }

    /** What each I2P tracker last answered to its full scrape (for the bench and the diagnostics). */
    private val answers = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val outcomes = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Hashes waiting for their metadata: hash -> score (complete sources, or 1 when heard). */
    private val queue = LinkedHashMap<String, Int>()

    /** Hashes already tried, so a dead or private torrent is not asked again (bounded; under the queue's lock). */
    private val tried = object : LinkedHashMap<String, Boolean>(TRIED_MAX, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > TRIED_MAX
    }

    private val scraped = AtomicInteger()
    private val heard = AtomicInteger()
    private val asked = AtomicInteger()
    private val got = AtomicInteger()
    private val added = AtomicInteger()

    data class Status(
        /** Torrents of the catalogue (with their file list). */
        val indexed: Int,
        val queued: Int,
        /** Since start: torrents given by the full scrapes, hashes heard on the I2P DHT. */
        val scraped: Int,
        val heard: Int,
        /** Metadata asked, read, and torrents added to the catalogue. */
        val asked: Int,
        val got: Int,
        val added: Int,
        /** Trackers that gave a full scrape, and the torrents of their last one. */
        val trackers: Int,
        val trackerTorrents: Int,
        /** Each tracker asked since start: its outcome and what it (or the I2P proxy) answered. */
        val answers: Map<String, String> = emptyMap(),
    )

    fun status(): Status {
        val (t, n) = scrape.summary()
        return Status(index.size, synchronized(queue) { queue.size }, scraped.get(), heard.get(), asked.get(), got.get(), added.get(), t, n, outcomes.toSortedMap())
    }

    /**
     * IP-1: the trackers whose full scrape is due are asked now (blocking: each can take minutes over
     * I2P); the round stops before the next tracker once [goOn] says no (mobile data, I2P stopped).
     */
    fun scrapeRound(trackers: List<String> = TRACKERS, goOn: () -> Boolean = { true }): Int {
        var offered = 0
        // one address per host; run() itself skips a tracker asked less than a day ago or that refused
        for (url in trackers.mapNotNull(::scrapeUrl).distinctBy(FullScrape::keyOf)) {
            if (!goOn()) break
            val outcome = scrape.run(url, keep = SCRAPE_KEEP, maxBytes = SCRAPE_MAX_BYTES) { list ->
                list.forEach { t -> if (offer(t.hash, t.seeds.coerceAtLeast(1) + 1)) offered++ }
                scraped.addAndGet(list.size)
            }
            if (outcome != FullScrape.Outcome.NOT_DUE) {
                val host = FullScrape.keyOf(url)
                outcomes[host] = "$outcome (${answers[host] ?: "pas de réponse"})"
                Journal.i(TAG, "Catalogue I2P : scrape complet ${host.take(16)}… : ${outcomes[host]}")
            }
        }
        return offered
    }

    /** IP-3: an info-hash heard on the I2P DHT. */
    fun heard(infoHash: ByteArray) {
        if (infoHash.size != HASH_BYTES) return
        if (offer(infoHash.joinToString("") { "%02x".format(it) }, 1)) heard.incrementAndGet()
    }

    /**
     * Queues [hash] unless it was tried; a higher [score] moves it forward. Memory only: it runs on
     * the I2P DHT's receiving thread, so whether the catalogue has it already is checked in [next].
     */
    fun offer(hash: String, score: Int): Boolean {
        val h = hash.lowercase().takeIf { HEX.matches(it) } ?: return false
        synchronized(queue) {
            if (tried.containsKey(h)) return false
            val old = queue[h]
            if (old != null) {
                if (score > old) queue[h] = score
                return false
            }
            if (queue.size >= QUEUE_MAX) {
                val weakest = queue.minByOrNull { it.value } ?: return false
                if (weakest.value >= score) return false
                queue.remove(weakest.key)
            }
            queue[h] = score
        }
        return true
    }

    /** The [n] best queued hashes not in the catalogue yet, taken out of the queue (each is tried once). */
    fun next(n: Int): List<String> {
        val out = ArrayList<String>(n)
        while (out.size < n) {
            val batch = synchronized(queue) {
                val best = queue.entries.sortedByDescending { it.value }.take(n - out.size).map { it.key }
                for (h in best) {
                    queue.remove(h)
                    tried[h] = true
                }
                best
            }
            if (batch.isEmpty()) break
            // off the DHT's thread: the catalogue (SQLite) is asked here
            batch.filterTo(out) { !index.known(it) }
        }
        asked.addAndGet(out.size)
        return out
    }

    /**
     * The result of the metadata read of [hash]: into the catalogue unless it is private or a
     * banned content (the same rules as the DHT index). True when added.
     */
    fun result(hash: String, p: TorrentPreview?): Boolean {
        if (p == null) return false
        got.incrementAndGet()
        val files = p.files.filter { !it.padding }
        val release = Classifier.classify(p.name, files.take(CLASSIFIED_FILES).map { Classifier.File(it.path, it.size) })
        if (release.banned || p.isPrivate) return false
        val ok = index.add(DhtEntry(hash.lowercase(), p.name, p.totalSize, files.size, files.take(PATHS).map { it.path }, kind = release.kind.name))
        if (ok) added.incrementAndGet()
        return ok
    }

    companion object {
        private const val TAG = "I2pCatalogue"
        const val NAME = "Catalogue I2P"
        const val MAX_ENTRIES = 100_000
        const val QUEUE_MAX = 5_000
        const val TRIED_MAX = 50_000
        const val SCRAPE_KEEP = 5_000
        const val SCRAPE_MAX_BYTES = 16L shl 20
        private const val HASH_BYTES = 20
        private const val CLASSIFIED_FILES = 500
        private const val PATHS = 20
        private val HEX = Regex("^[0-9a-f]{40}$")

        /** HTTP announce addresses of I2P's open trackers (i2psnark's, and Postman's). */
        val TRACKERS: List<String> = TrackerSources.i2psnark.filter { it.startsWith("http://") }

        /**
         * Trackers every catalogue magnet carries: they make it an I2P torrent for libtorrent and
         * give its peers; the UDP one is i2psnark's backup tracker (opentracker.dg2.i2p).
         */
        val MAGNET_TRACKERS: List<String> = listOf(
            "http://w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p/a",
            "udp://w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p:6969/",
            "http://2rv2kch37xsn2fqdz6huyevq76njop4inumscnspklh3ufo7mkwa.b32.i2p/a",
            "udp://2rv2kch37xsn2fqdz6huyevq76njop4inumscnspklh3ufo7mkwa.b32.i2p:6969/",
            "http://tracker2.postman.i2p/announce.php",
        )

        /** The magnet of a catalogue torrent: its hash, its name when known, the I2P trackers. */
        fun magnet(hash: String, name: String? = null): String =
            "magnet:?xt=urn:btih:${hash.lowercase()}" +
                (name?.let { "&dn=" + URLEncoder.encode(it, "UTF-8") } ?: "") +
                MAGNET_TRACKERS.joinToString("") { "&tr=" + URLEncoder.encode(it, "UTF-8") }

        /**
         * The full scrape address of an I2P tracker's announce address: « /a » gives « /s »
         * (opentracker's short paths), « /announce » « /scrape », « /announce.php » « /scrape.php ».
         * Null for anything else, or a host that is not on I2P.
         */
        fun scrapeUrl(announce: String): String? {
            val u = runCatching { URI(announce.trim()) }.getOrNull() ?: return null
            val host = u.host?.lowercase()?.takeIf { it.endsWith(".i2p") } ?: return null
            if (u.scheme != "http" || u.rawQuery != null || u.rawUserInfo != null) return null
            val tail = PATHS_I2P[u.rawPath.orEmpty()] ?: return null
            val port = if (u.port > 0 && u.port != 80) ":${u.port}" else ""
            return "http://$host$port$tail"
        }

        private val PATHS_I2P = mapOf("/a" to "/s", "/announce" to "/scrape", "/announce.php" to "/scrape.php")

        /**
         * opentracker answers « /s » or only « /scrape » depending on its build: a short path that is
         * not found is asked again by its long name, so one tracker is never refused for its path.
         */
        internal fun openShortOrLong(open: (String) -> FullScrape.Reply, url: String): FullScrape.Reply {
            val first = open(url)
            if (!url.endsWith("/s") || first.code != NOT_FOUND) return lenient(first)
            runCatching { first.body?.close() }
            return lenient(open(url.dropLast(1) + "scrape"))
        }

        /**
         * Through the router's HTTP proxy, an answer other than 200 or « not found » may come from the
         * proxy itself (unknown name, jump service, external router refusing): counted as a failure,
         * tried again the next day, never as the tracker's lasting refusal.
         */
        private fun lenient(r: FullScrape.Reply): FullScrape.Reply =
            if (r.code == OK || r.code == NOT_FOUND) r else FullScrape.Reply(PROXY_FAILURE, r.body)

        /**
         * The first bytes of a 200 answer, kept for the diagnostics. A body that is not bencoded (a
         * page of the router's proxy, such as an address helper) is a failure, tried again the next
         * day: only the tracker's own bencoded answer may refuse it for good.
         */
        internal fun peeked(r: FullScrape.Reply): Pair<FullScrape.Reply, String> {
            val body = r.body ?: return r to ""
            val p = PushbackInputStream(body, PEEK_BYTES)
            val buf = ByteArray(PEEK_BYTES)
            var n = 0
            while (n < PEEK_BYTES) {
                val k = p.read(buf, n, PEEK_BYTES - n)
                if (k < 0) break
                n += k
            }
            if (n > 0) p.unread(buf, 0, n)
            val start = String(buf, 0, n, Charsets.ISO_8859_1).map { if (it in ' '..'~') it else '.' }.joinToString("")
            val code = if (r.code == OK && (n == 0 || buf[0] != 'd'.code.toByte())) PROXY_FAILURE else r.code
            return FullScrape.Reply(code, p) to start
        }

        private const val PEEK_BYTES = 48

        private const val OK = 200
        private const val PROXY_FAILURE = 503

        private const val NOT_FOUND = 404
    }
}

/**
 * IP-1: the I2P catalogue as a search source of its own (« Catalogue I2P »), so a search shows what
 * I2P alone brings (BD-12). Each result's magnet carries the I2P trackers: it downloads over I2P.
 */
class I2pCatalogueSource(private val catalogue: I2pCatalogue) : fr.lillite.partage.core.PagedSearchSource {
    override val liveEveryMillis = fr.lillite.partage.core.LiveSearch.LOCAL_MS
    override val name = I2pCatalogue.NAME
    override val network = fr.lillite.partage.core.NetworkId.BITTORRENT

    override fun pager(query: fr.lillite.partage.core.SearchQuery): fr.lillite.partage.core.SearchPager = fr.lillite.partage.core.NumberedPager { page ->
        catalogue.index.search(fr.lillite.partage.core.index.IndexQuery.of(query), PAGE, page * PAGE).flatMap(::hitsOf)
    }

    /** As [fr.lillite.partage.bittorrent.toHits], each version with its I2P magnet. */
    private fun hitsOf(e: DhtEntry): List<fr.lillite.partage.core.SearchHit> {
        val head = e.toHit(name)?.copy(link = I2pCatalogue.magnet(e.hash, e.name)) ?: return emptyList()
        if (e.versions.isEmpty()) return listOf(head)
        val key = head.id?.key
        return listOf(head.copy(groupKey = key)) + e.versions.mapNotNull { v -> v.toHit(name, key)?.copy(link = I2pCatalogue.magnet(v.hash, v.name)) }
    }

    private companion object {
        const val PAGE = 500
    }
}
