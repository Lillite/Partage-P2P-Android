package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.FileMeta
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * PeerTube videos: every PeerTube server publishes a .torrent (with itself as web seed, and a
 * WebTorrent tracker) for each file of its videos. [baseUrl] is either Sepia Search, the shared
 * index of Framasoft (`searchTarget` left to it), or one PeerTube server, searched on its own
 * videos and the ones it follows (`local`).
 *
 * The search answer has no files: the download asks the video's own server for its details
 * (GET /api/v1/videos/{uuid}) and takes the torrent of the best file.
 */
class PeerTubeSource(
    override val name: String = "PeerTube (Sepia Search)",
    private val baseUrl: String = SEPIA,
    private val client: OkHttpClient = Http.client,
) : PagedSearchSource, DownloadSource, fr.lillite.partage.core.RecentSource {
    override val network = NetworkId.BITTORRENT
    override val feedOrigin = fr.lillite.partage.core.FeedOrigin.PEERTUBE
    override val recentEveryMillis = fr.lillite.partage.core.FeedRhythm.PUBLIC_MS
    private val site = baseUrl.toHttpUrl().host
    private val sepia = baseUrl.trimEnd('/') == SEPIA

    override fun pager(query: SearchQuery): SearchPager = NumberedPager(MAX_PAGES, extendable = true) { page -> fetch(query, page) }

    private suspend fun fetch(query: SearchQuery, page: Int): List<SearchHit> {
        // Videos only: PeerTube also carries audio (podcasts, music) published as videos.
        if (query.category != Category.ALL && query.category != Category.VIDEO && query.category != Category.AUDIO) return emptyList()
        if (query.text.isBlank()) return emptyList()
        val url = "${baseUrl.trimEnd('/')}/api/v1/search/videos".toHttpUrl().newBuilder()
            .addQueryParameter("search", query.text)
            .addQueryParameter("start", (page * PAGE).toString())
            .addQueryParameter("count", PAGE.toString())
            .addQueryParameter("sort", "-match")
            .addQueryParameter("nsfw", "both")
            .apply { if (!sepia) addQueryParameter("searchTarget", "local") }
            .build().toString()
        SitePolicy.cached(url)?.let { return it }
        // A public service run by volunteers: one request a second at most from us.
        SitePolicy.pace(site, name, careful = false, delayMs = GAP_MS)
        val hits = parse(Http.get(client, url))
        SitePolicy.remember(url, hits)
        return hits
    }

    /**
     * The server's latest videos (its own and those it follows). Sepia Search has no such list (its
     * search needs words): only servers added as sources feed it.
     */
    override suspend fun recent(): List<SearchHit> {
        if (sepia) return emptyList()
        val url = "${baseUrl.trimEnd('/')}/api/v1/videos".toHttpUrl().newBuilder()
            .addQueryParameter("sort", "-publishedAt")
            .addQueryParameter("count", PAGE.toString())
            .addQueryParameter("nsfw", "both")
            .build().toString()
        SitePolicy.pace(site, name, careful = false, delayMs = GAP_MS)
        return parse(Http.get(client, url))
    }

    fun parse(json: String): List<SearchHit> {
        val data = (Json.parseToJsonElement(json) as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
        return data.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            if (o.bool("isLive") == true) return@mapNotNull null
            val uuid = o.str("uuid")?.takeIf { UUID.matches(it) } ?: return@mapNotNull null
            val title = o.str("name") ?: return@mapNotNull null
            // The video's own server: its page address, else the account's host.
            val page = o.str("url")?.toHttpUrlOrNull()?.takeIf { it.isHttps }
            val host = page?.host ?: (o["account"] as? JsonObject)?.str("host") ?: (o["channel"] as? JsonObject)?.str("host")
                ?: baseUrl.toHttpUrl().host.takeIf { !sepia } ?: return@mapNotNull null
            if (!HOST.matches(host)) return@mapNotNull null
            val pageUrl = page?.toString() ?: "https://$host/w/$uuid"
            val link = "https://$host/api/v1/videos/$uuid"
            SearchDownloads.remember(link, this)
            SearchHit(
                title = title,
                size = 0,
                link = link,
                network = NetworkId.BITTORRENT,
                origin = name,
                // Web-seeded by its server: always at least one source.
                sources = 1,
                completeSources = 1,
                pageUrl = pageUrl,
                meta = FileMeta(duration = o.int("duration") ?: 0),
            )
        }
    }

    /** The torrent of the best file: highest resolution, web files first, then HLS files. */
    override suspend fun resolveDownload(url: String): String {
        val u = url.toHttpUrlOrNull()?.takeIf { it.isHttps && DETAILS.matches(it.encodedPath) } ?: return url
        SitePolicy.pace(u.host, u.host, careful = false, delayMs = GAP_MS)
        return pickTorrent(Http.get(client, u.toString())) ?: throw IOException(Texts.get("search.peertube.noTorrent"))
    }

    fun pickTorrent(json: String): String? {
        val o = Json.parseToJsonElement(json) as? JsonObject ?: return null
        val files = (o["files"] as? JsonArray).orEmpty() +
            (o["streamingPlaylists"] as? JsonArray).orEmpty().flatMap { ((it as? JsonObject)?.get("files") as? JsonArray).orEmpty() }
        val best = files.mapNotNull { it as? JsonObject }
            .filter { f -> f.str("torrentUrl") != null || f.str("magnetUri") != null }
            .maxByOrNull { f -> ((f["resolution"] as? JsonObject)?.int("id") ?: 0) * 1_000_000_000L + (f.long("size") ?: 0) / 1_000_000 }
            ?: return null
        val torrent = best.str("torrentUrl")?.toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()
        return torrent ?: best.str("magnetUri")?.takeIf { it.startsWith("magnet:?", true) }
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

    companion object {
        const val SEPIA = "https://sepiasearch.org"
        private const val PAGE = 50
        /** 2 000 videos per search at most: Sepia is a free service, kept light. */
        private const val MAX_PAGES = 40
        private const val GAP_MS = 1_000L
        private val UUID = Regex("[0-9a-fA-F-]{36}")
        private val HOST = Regex("[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?")
        private val DETAILS = Regex("/api/v1/videos/[0-9a-fA-F-]{36}")
    }
}
