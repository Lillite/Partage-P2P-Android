package fr.lillite.partage.search.seedbox

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
) : SearchSource {
    override val name = "qBittorrent (${config.name})"
    override val network = NetworkId.BITTORRENT

    // the seedbox fans each search out to all its plugins: as rare as a heavy network search
    // (again every 30 min while the search is open, 3 titles of a work, no further pages of them)
    override val liveEveryMillis: Long = fr.lillite.partage.core.LiveSearch.HEAVY_MS

    override fun search(query: SearchQuery): Flow<SearchHit> = flow {
        if (query.recent || query.text.isBlank()) return@flow
        val qb = client()
        lockOf(config.id).withLock {
            val id = qb.search.searchStart(query.text, category(query.category))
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
        }
    }

    private fun hit(r: JsonObject): SearchHit? {
        val title = r.s("fileName")?.takeIf { it.isNotBlank() } ?: return null
        val link = r.s("fileUrl")?.takeIf { it.isNotBlank() } ?: return null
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
        private val locks = ConcurrentHashMap<String, Mutex>()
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
