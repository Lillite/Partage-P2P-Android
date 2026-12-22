package fr.lillite.partage.search

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.delay
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * How the app treats a search site so that the user is never banned and the site never overloaded.
 * Sites with accounts (private, semi-private) are searched with care: few pages, a pause of
 * [CAREFUL_GAP_MS] at least between two requests, at most [CAREFUL_BUDGET] requests per 10 minutes,
 * a long pause after a « slow down » answer (429, 503), and recent answers reused instead of asked again.
 */
object SitePolicy {
    const val CAREFUL_PAGES = 5
    const val CAREFUL_GAP_MS = 2_000L
    const val CAREFUL_BUDGET = 30
    const val BUDGET_WINDOW_MS = 10 * 60_000L
    const val COOLDOWN_MS = 30 * 60_000L
    /** The longest pause after repeated « slow down » answers (the pause doubles each time). */
    const val MAX_COOLDOWN_MS = 24 * 60 * 60_000L
    const val CACHE_MS = 15 * 60_000L

    private val lastRequest = ConcurrentHashMap<String, Long>()
    private val cooldown = ConcurrentHashMap<String, Long>()
    private val strikes = ConcurrentHashMap<String, Int>()
    private val locks = ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private val budget = ConcurrentHashMap<String, java.util.ArrayDeque<Long>>()
    private val answers = object : LinkedHashMap<String, Pair<Long, List<SearchHit>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<SearchHit>>>?) = size > 300
    }

    fun cached(key: String): List<SearchHit>? = synchronized(answers) {
        val (at, hits) = answers[key] ?: return null
        if (System.currentTimeMillis() - at > CACHE_MS) { answers.remove(key); null } else hits
    }

    fun remember(key: String, hits: List<SearchHit>) = synchronized(answers) { answers[key] = System.currentTimeMillis() to hits }

    /**
     * A failed request: a site that asks to slow down (429, 503) is left alone for [COOLDOWN_MS],
     * twice as long at each new « slow down » in a row, up to [MAX_COOLDOWN_MS].
     */
    fun failed(site: String, careful: Boolean, e: Throwable, now: Long = System.currentTimeMillis()) {
        val m = e.message.orEmpty()
        if (careful && (m.startsWith("HTTP 429") || m.startsWith("HTTP 503"))) {
            val n = strikes.merge(site, 1, Int::plus) ?: 1
            cooldown[site] = now + minOf(MAX_COOLDOWN_MS, COOLDOWN_MS shl (n - 1).coerceAtMost(10))
            persist()
        }
    }

    /** A request that went through: the next « slow down » starts again from the shortest pause. */
    fun succeeded(site: String) { if (strikes.remove(site) != null) persist() }

    @Volatile private var store: java.io.File? = null

    /**
     * Keeps the pauses on disk, so that a restart of the app (frequent on Android) neither forgets a
     * pause under way nor restarts the doubling from the shortest one. One line per site: id, end, count.
     */
    fun persistTo(file: java.io.File) {
        store = file
        runCatching {
            if (!file.exists()) return
            val now = System.currentTimeMillis()
            file.readLines().forEach { line ->
                val p = line.split('\t')
                if (p.size != 3) return@forEach
                val until = p[1].toLongOrNull() ?: return@forEach
                val n = p[2].toIntOrNull() ?: return@forEach
                if (until > now) cooldown.merge(p[0], until, ::maxOf)
                if (n > 0) strikes.merge(p[0], n, ::maxOf)
            }
        }
    }

    private fun persist() {
        val f = store ?: return
        runCatching {
            val lines = (cooldown.keys + strikes.keys).toSet().joinToString("") { k -> "$k\t${cooldown[k] ?: 0}\t${strikes[k] ?: 0}\n" }
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeText(lines)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /** Minutes left before the site may be asked again; 0 when it may. */
    fun pausedMinutes(site: String, now: Long = System.currentTimeMillis()): Long =
        cooldown[site]?.let { until -> if (until > now) (until - now + 59_999) / 60_000 else 0 } ?: 0

    /**
     * Runs [block] alone for this site when [careful]: two requests to a site with an account are
     * never in flight at once (a search, the live feed and an RSS check wait for each other).
     */
    suspend fun <T> exclusive(site: String, careful: Boolean, block: suspend () -> T): T =
        if (!careful) block() else locks.getOrPut(site) { kotlinx.coroutines.sync.Mutex() }.let { l -> l.lock(); try { block() } finally { l.unlock() } }

    /** Waits for the site's turn; throws when the care rules say to stop for now. */
    suspend fun pace(site: String, name: String, careful: Boolean, delayMs: Long = 0) {
        if (careful) {
            val now = System.currentTimeMillis()
            cooldown[site]?.let { until -> if (until > now)
                throw IOException(Texts.get("search.policy.slowDown", name, (until - now + 59_999) / 60_000)) }
            val recent = budget.getOrPut(site) { java.util.ArrayDeque() }
            synchronized(recent) {
                while (recent.isNotEmpty() && now - recent.peekFirst() > BUDGET_WINDOW_MS) recent.pollFirst()
                if (recent.size >= CAREFUL_BUDGET)
                    throw IOException(Texts.get("search.policy.budget", name, CAREFUL_BUDGET))
                recent.addLast(now)
            }
        }
        val gap = maxOf(delayMs, if (careful) CAREFUL_GAP_MS else 0L)
        if (gap <= 0) return
        while (true) {
            val now = System.currentTimeMillis()
            val last = lastRequest[site] ?: 0L
            val wait = last + gap - now
            if (wait <= 0) { if (lastRequest.replace(site, last, now) || lastRequest.putIfAbsent(site, now) == null) return else continue }
            delay(wait)
        }
    }
}

/** A source whose results need it again to be downloaded (details page, login, API key). */
interface DownloadSource {
    suspend fun resolveDownload(url: String): String = url
    /** Headers the site wants on the .torrent download (an API key…). */
    fun downloadHeaders(url: String): Map<String, String> = emptyMap()

    /**
     * The download done by the source itself (LD-39: a qBittorrent plugin's own download_torrent),
     * or null to fetch [resolveDownload]'s address as usual.
     */
    suspend fun download(url: String): SearchDownloads.Result? = null
}
