package fr.lillite.partage.search

import fr.lillite.partage.core.SearchHit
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
    const val CACHE_MS = 15 * 60_000L

    private val lastRequest = ConcurrentHashMap<String, Long>()
    private val cooldown = ConcurrentHashMap<String, Long>()
    private val budget = ConcurrentHashMap<String, java.util.ArrayDeque<Long>>()
    private val answers = object : LinkedHashMap<String, Pair<Long, List<SearchHit>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<SearchHit>>>?) = size > 300
    }

    fun cached(key: String): List<SearchHit>? = synchronized(answers) {
        val (at, hits) = answers[key] ?: return null
        if (System.currentTimeMillis() - at > CACHE_MS) { answers.remove(key); null } else hits
    }

    fun remember(key: String, hits: List<SearchHit>) = synchronized(answers) { answers[key] = System.currentTimeMillis() to hits }

    /** A failed request: a site that asks to slow down is left alone for a while. */
    fun failed(site: String, careful: Boolean, e: Throwable) {
        val m = e.message.orEmpty()
        if (careful && (m.startsWith("HTTP 429") || m.startsWith("HTTP 503"))) cooldown[site] = System.currentTimeMillis() + COOLDOWN_MS
    }

    /** Waits for the site's turn; throws when the care rules say to stop for now. */
    suspend fun pace(site: String, name: String, careful: Boolean, delayMs: Long = 0) {
        if (careful) {
            val now = System.currentTimeMillis()
            cooldown[site]?.let { until -> if (until > now)
                throw IOException("$name a demandé de ralentir : pause encore ${(until - now + 59_999) / 60_000} min, par prudence") }
            val recent = budget.getOrPut(site) { java.util.ArrayDeque() }
            synchronized(recent) {
                while (recent.isNotEmpty() && now - recent.peekFirst() > BUDGET_WINDOW_MS) recent.pollFirst()
                if (recent.size >= CAREFUL_BUDGET)
                    throw IOException("$name : $CAREFUL_BUDGET requêtes en 10 min, on s'arrête là par prudence (réessayez dans quelques minutes)")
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
}
