package fr.lillite.partage.search.seedbox

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/** One page of `search/results`: the results and whether the seedbox still searches. */
data class QbtSearchPage(val results: List<JsonObject>, val running: Boolean, val total: Int) {
    companion object {
        fun parse(json: String): QbtSearchPage {
            val o = Json.parseToJsonElement(json) as? JsonObject ?: return QbtSearchPage(emptyList(), false, 0)
            val list = (o["results"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val running = o["status"]?.jsonPrimitive?.contentOrNull.equals("Running", ignoreCase = true)
            return QbtSearchPage(list, running, o["total"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: list.size)
        }
    }
}

/**
 * RS-19: a search through the user's own qBittorrent seedbox, with the search plugins already
 * installed there (its Python runs them, its address reaches the sites). The results come in
 * the unified search as the seedbox finds them.
 *
 * One search at a time on a seedbox (qBittorrent limits them too); each one is stopped and
 * removed at its end, also when the search is cancelled, so nothing is left running there.
 */
class SeedboxSearchSource internal constructor(
    private val config: SeedboxConfig,
    private val client: () -> QbittorrentClient,
    private val pollMs: Long = POLL_MS,
    private val maxResults: Int = MAX_RESULTS,
    private val clock: () -> Long = System::currentTimeMillis,
) : SearchSource {
    override val name = "qBittorrent (${config.name})"
    override val network = NetworkId.BITTORRENT

    // the seedbox fans each search out to all its plugins: as rare as a heavy network search
    // (again every 30 min while the search is open, 3 titles of a work, no further pages of them)
    override val liveEveryMillis: Long = fr.lillite.partage.core.LiveSearch.HEAVY_MS

    // RS-26: the seedbox's plugins may search private sites (a Jackett plugin, a tracker with an
    // account): its hashes are never counted on the public trackers or the DHT
    override val countable = false

    override fun search(query: SearchQuery): Flow<SearchHit> = flow {
        if (query.recent || query.text.isBlank()) return@flow
        val qb = client()
        // a seedbox without search plugins has nothing to search: no error each time
        if (!hasPlugins(qb)) return@flow
        val lock = lockOf(config.id)
        // another search still runs there: wait a little, then leave this one to it, quietly
        // got is set inside the block: a timeout that comes once the lock is taken (withTimeoutOrNull
        // may then give null) still leaves got true, and the lock is released below
        var got = false
        withTimeoutOrNull(LOCK_WAIT_MS) {
            lock.lock()
            got = true
        }
        if (!got) return@flow
        try {
            // started out of reach of a cancellation, so its id is always known and the search removed
            val id = withContext(NonCancellable) {
                withTimeoutOrNull(START_MS) { qb.search.searchStart(query.text, category(query.category)) }
            } ?: throw SeedboxException(Texts.get("search.seedbox.qb.searchStart", Texts.get("search.seedbox.qb.noAnswer")))
            try {
                var offset = 0
                while (offset < maxResults) {
                    val page = qb.search.searchResults(id, offset, PAGE)
                    page.results.forEach { r -> hit(r)?.let { emit(it) } }
                    offset += page.results.size
                    // stopped, and every result read: the search is over
                    if (!page.running && (offset >= page.total || page.results.isEmpty())) break
                    if (page.results.isEmpty()) delay(pollMs)
                }
            } finally {
                withContext(NonCancellable) { qb.search.searchEnd(id) }
            }
        } finally {
            lock.unlock()
        }
    }

    /**
     * Whether the seedbox lists search plugins switched on: asked once an hour, again 5 min after
     * « none » (plugins just installed), for this address and account (an edited seedbox asks again).
     */
    private suspend fun hasPlugins(qb: QbittorrentClient): Boolean {
        val now = clock()
        val key = "${config.id}\u0000${config.url}\u0000${config.username}"
        plugins[key]?.let { (until, has) -> if (now < until) return has }
        val has = qb.search.searchPlugins().isNotEmpty()
        plugins[key] = (now + if (has) PLUGINS_KEEP_MS else NO_PLUGINS_KEEP_MS) to has
        return has
    }

    private fun hit(r: JsonObject): SearchHit? {
        val title = r.s("fileName")?.takeIf { it.isNotBlank() } ?: return null
        // a magnet, or a .torrent the phone can fetch itself (HTTPS); a plain-HTTP link of a site is refused anyway
        val link = r.s("fileUrl")?.takeIf { it.startsWith("magnet:", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) } ?: return null
        val parsed = Links.parse(link) ?: return null
        val seeds = r.n("nbSeeders")?.toInt()?.coerceAtLeast(0) ?: 0
        val leech = r.n("nbLeechers")?.toInt()?.coerceAtLeast(0) ?: 0
        return SearchHit(
            title = title,
            size = r.n("fileSize")?.coerceAtLeast(0) ?: 0,
            link = link,
            network = NetworkId.BITTORRENT,
            // the site the plugin read, as qBittorrent names it (engineName since 5.0), else its address
            origin = "$name · " + (r.s("engineName") ?: r.s("siteUrl")?.substringAfter("://")?.substringBefore('/') ?: "?"),
            id = (parsed as? ParsedLink.Magnet)?.infoHash,
            sources = seeds + leech,
            completeSources = seeds,
            pageUrl = r.s("descrLink")?.takeIf { it.startsWith("http") },
            published = r.n("pubDate")?.takeIf { it > 0 }?.let { it * 1000 },
        )
    }

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.n(k: String) = this[k]?.jsonPrimitive?.longOrNull

    companion object {
        const val POLL_MS = 1_000L
        const val PAGE = 100

        /** Results read from one search, at most (a plugin that loops cannot keep it going forever). */
        const val MAX_RESULTS = 2_000
        const val LOCK_WAIT_MS = 10_000L
        const val START_MS = 15_000L
        const val PLUGINS_KEEP_MS = 60 * 60_000L
        const val NO_PLUGINS_KEEP_MS = 5 * 60_000L
        private val locks = ConcurrentHashMap<String, Mutex>()
        private val plugins = ConcurrentHashMap<String, Pair<Long, Boolean>>()
        private fun lockOf(id: String) = locks.getOrPut(id) { Mutex() }

        /** A source for [config] when it is a qBittorrent seedbox (the only client with a search API). */
        fun of(config: SeedboxConfig, http: OkHttpClient = Seedboxes.defaultHttp): SeedboxSearchSource? =
            if (config.kind != SeedboxKind.QBITTORRENT) null
            else SeedboxSearchSource(config, { QbittorrentClient(config, Seedboxes.baseUrl(config.url), http) })

        /** qBittorrent's own category names (films, series and anime are three there: video asks all). */
        fun category(c: Category): String = when (c) {
            Category.ALL -> "all"
            Category.VIDEO -> "all"
            Category.AUDIO -> "music"
            Category.PROGRAM -> "software"
            Category.DOCUMENT -> "books"
            Category.IMAGE -> "pictures"
            Category.ARCHIVE -> "all"
        }
    }
}
