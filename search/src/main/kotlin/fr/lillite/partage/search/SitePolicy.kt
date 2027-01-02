package fr.lillite.partage.search

import fr.lillite.partage.core.Elapsed
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.delay
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * How the app treats a search site so that the user is never banned and the site never overloaded.
 * Sites with accounts (private, semi-private) are searched with care: few pages, a pause of
 * [CAREFUL_GAP_MS] at least between two requests, at most [CAREFUL_BUDGET] requests per 10 minutes,
 * a long pause after a « slow down » answer (429, 503), and recent answers reused instead of asked again.
 * RS-165: a public site is asked politely too: one request at a time, [PUBLIC_GAP_MS] between two,
 * and after a « slow down » a pause of [PUBLIC_COOLDOWN_MS], twice as long at each new one, up to
 * [PUBLIC_MAX_COOLDOWN_MS]. Its number of pages does not change.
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

    /** RS-165: between two requests to one public site. */
    const val PUBLIC_GAP_MS = 2_000L

    /** RS-165: the first pause of a public site that asked to slow down, and the longest. */
    const val PUBLIC_COOLDOWN_MS = 60_000L
    const val PUBLIC_MAX_COOLDOWN_MS = 60 * 60_000L

    private val lastRequest = ConcurrentHashMap<String, Long>()

    /** The end of a pause: [at] by [Elapsed], which decides; [clock] by the phone's clock, kept on disk for the next run. */
    private class Pause(val at: Long, val clock: Long)

    private val cooldown = ConcurrentHashMap<String, Pause>()
    private val strikes = ConcurrentHashMap<String, Int>()
    private val locks = ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private val budget = ConcurrentHashMap<String, java.util.ArrayDeque<Long>>()
    private val answers = object : LinkedHashMap<String, Pair<Long, List<SearchHit>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<SearchHit>>>?) = size > 300
    }

    fun cached(key: String): List<SearchHit>? = synchronized(answers) {
        val (at, hits) = answers[key] ?: return null
        if (Elapsed.source() - at > CACHE_MS) { answers.remove(key); null } else hits
    }

    fun remember(key: String, hits: List<SearchHit>) = synchronized(answers) { answers[key] = Elapsed.source() to hits }

    /**
     * A failed request: a site that asks to slow down (429, 503) is left alone for [COOLDOWN_MS],
     * twice as long at each new « slow down » in a row, up to [MAX_COOLDOWN_MS]. RS-165: a public
     * site from [PUBLIC_COOLDOWN_MS] up to [PUBLIC_MAX_COOLDOWN_MS].
     */
    fun failed(site: String, careful: Boolean, e: Throwable, now: Long = System.currentTimeMillis(), elapsed: Long = Elapsed.at(now)) {
        val m = e.message.orEmpty()
        if (m.startsWith("HTTP 429") || m.startsWith("HTTP 503")) {
            val n = strikes.merge(site, 1, Int::plus) ?: 1
            val (first, most) = if (careful) COOLDOWN_MS to MAX_COOLDOWN_MS else PUBLIC_COOLDOWN_MS to PUBLIC_MAX_COOLDOWN_MS
            val pause = minOf(most, first shl (n - 1).coerceAtMost(10))
            cooldown[site] = Pause(elapsed + pause, now + pause)
            persist()
        }
    }

    /** A request that went through: the next « slow down » starts again from the shortest pause. */
    fun succeeded(site: String) { if (strikes.remove(site) != null) persist() }

    @Volatile private var store: java.io.File? = null

    /**
     * Keeps the pauses on disk, so that a restart of the app (frequent on Android) neither forgets a
     * pause under way nor restarts the doubling from the shortest one. One line per site: id, end, count, end by [Elapsed], start of the phone.
     */
    fun persistTo(file: java.io.File) {
        store = file
        runCatching {
            if (!file.exists()) return
            val now = System.currentTimeMillis()
            file.readLines().forEach { line ->
                val p = line.split('\t')
                if (p.size < 3) return@forEach
                val until = p[1].toLongOrNull() ?: return@forEach
                val n = p[2].toIntOrNull() ?: return@forEach
                // the same start of the phone: its own time decides, whatever the date became
                val end = p.getOrNull(3)?.toLongOrNull()?.takeIf { p.getOrNull(4) == Elapsed.boot }
                // never longer than the longest pause: a later end was written by a clock that was wrong
                val left = minOf(if (end != null) end - Elapsed.source() else until - now, MAX_COOLDOWN_MS)
                if (left > 0) cooldown.merge(p[0], Pause(Elapsed.source() + left, now + left)) { a, b -> if (a.at >= b.at) a else b }
                if (n > 0) strikes.merge(p[0], n, ::maxOf)
            }
            // a wrong end, corrected, is not read again at each start
            persist()
        }
    }

    /** The pauses still running, and the counts. */
    @Synchronized private fun persist() {
        val f = store ?: return
        runCatching {
            val now = Elapsed.source()
            val lines = (cooldown.keys + strikes.keys).toSet().joinToString("") { k ->
                val p = cooldown[k]?.takeIf { it.at > now }
                listOf(k, p?.clock ?: 0, strikes[k] ?: 0, p?.at ?: 0, Elapsed.boot).joinToString("\t", postfix = "\n")
            }
            f.writeTextAtomically(lines)
        }
    }

    /** Minutes left before the site may be asked again; 0 when it may. */
    fun pausedMinutes(site: String, now: Long = System.currentTimeMillis(), elapsed: Long = Elapsed.at(now)): Long =
        cooldown[site]?.let { minutesUp(it.at - elapsed) } ?: 0

    /** Whole minutes in [ms], the one begun included (a few ms over do not make one more). */
    private fun minutesUp(ms: Long): Long = if (ms <= 0) 0 else maxOf(1, (ms + 59_900) / 60_000)

    /**
     * Runs [block] alone for this site: two requests to one site are never in flight at once (a
     * search, the live feed and an RSS check wait for each other); RS-165: public sites too.
     */
    @Suppress("UNUSED_PARAMETER", "UnusedParameter") // [careful] kept for the callers: every site is asked one request at a time
    suspend fun <T> exclusive(site: String, careful: Boolean, block: suspend () -> T): T =
        locks.getOrPut(site) { kotlinx.coroutines.sync.Mutex() }.let { l -> l.lock(); try { block() } finally { l.unlock() } }

    /** Waits for the site's turn; throws when the care rules say to stop for now. */
    suspend fun pace(site: String, name: String, careful: Boolean, delayMs: Long = 0) {
        // PN-10: all by the time since the phone started: a change of date neither frees nor blocks a site.
        // RS-165: a public site that asked to slow down waits too.
        cooldown[site]?.let { until ->
            val now = Elapsed.source()
            if (until.at > now) throw IOException(Texts.get("search.policy.slowDown", name, minutesUp(until.at - now)))
        }
        if (careful) {
            val now = Elapsed.source()
            val recent = budget.getOrPut(site) { java.util.ArrayDeque() }
            synchronized(recent) {
                while (recent.isNotEmpty() && now - recent.peekFirst() > BUDGET_WINDOW_MS) recent.pollFirst()
                if (recent.size >= CAREFUL_BUDGET)
                    throw IOException(Texts.get("search.policy.budget", name, CAREFUL_BUDGET))
                recent.addLast(now)
            }
        }
        val gap = maxOf(delayMs, if (careful) CAREFUL_GAP_MS else PUBLIC_GAP_MS)
        if (gap <= 0) return
        while (true) {
            val now = Elapsed.source()
            val last = lastRequest[site] ?: (now - gap)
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
