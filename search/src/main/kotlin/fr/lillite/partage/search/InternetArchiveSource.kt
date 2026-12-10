package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** archive.org publishes a .torrent for every item, with its own servers as web seeds. Pages of 100. */
class InternetArchiveSource(
    private val client: OkHttpClient = Http.client,
    private val baseUrl: String = "https://archive.org",
) : PagedSearchSource, fr.lillite.partage.core.RecentSource {
    override val name = "Internet Archive"
    override val feedOrigin = fr.lillite.partage.core.FeedOrigin.ARCHIVE
    override val recentEveryMillis = fr.lillite.partage.core.FeedRhythm.PUBLIC_MS
    override val network = NetworkId.BITTORRENT

    override fun pager(query: SearchQuery): SearchPager = NumberedPager { page -> fetch(query, page + 1) }

    private suspend fun fetch(query: SearchQuery, page: Int): List<SearchHit> {
        val type = when (query.category) {
            Category.VIDEO -> " AND mediatype:(movies)"
            Category.AUDIO -> " AND mediatype:(audio etree)"
            Category.DOCUMENT -> " AND mediatype:(texts)"
            Category.PROGRAM -> " AND mediatype:(software)"
            Category.IMAGE -> " AND mediatype:(image)"
            else -> ""
        }
        val url = "$baseUrl/advancedsearch.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", "(${query.text})$type")
            .addQueryParameter("fl[]", "identifier")
            .addQueryParameter("fl[]", "title")
            .addQueryParameter("fl[]", "item_size")
            .addQueryParameter("fl[]", "downloads")
            .addQueryParameter("rows", "100")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("output", "json")
            .build()
        return parse(Http.get(client, url.toString()))
    }

    /** The latest items added, all kinds of media. */
    override suspend fun recent(): List<SearchHit> {
        val url = "$baseUrl/advancedsearch.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", "mediatype:(movies OR audio OR etree OR texts OR software OR image)")
            .addQueryParameter("fl[]", "identifier")
            .addQueryParameter("fl[]", "title")
            .addQueryParameter("fl[]", "item_size")
            .addQueryParameter("sort[]", "addeddate desc")
            .addQueryParameter("rows", "50")
            .addQueryParameter("page", "1")
            .addQueryParameter("output", "json")
            .build()
        return parse(Http.get(client, url.toString()))
    }

    fun parse(json: String): List<SearchHit> {
        val docs = Json.parseToJsonElement(json).jsonObject["response"]?.jsonObject?.get("docs")?.jsonArray ?: return emptyList()
        return docs.mapNotNull { d ->
            val o = d.jsonObject
            val id = o["identifier"]?.jsonPrimitive?.content?.takeIf { ID.matches(it) } ?: return@mapNotNull null
            val title = when (val t = o["title"]) {
                is JsonArray -> t.firstOrNull()?.jsonPrimitive?.content
                is JsonPrimitive -> t.content
                else -> null
            } ?: id
            SearchHit(
                title = title,
                size = o["item_size"]?.jsonPrimitive?.longOrNull ?: 0,
                link = "$baseUrl/download/$id/${id}_archive.torrent",
                network = NetworkId.BITTORRENT,
                origin = name,
                // Archive torrents are web-seeded: always at least one source.
                sources = 1,
                completeSources = 1,
                pageUrl = "$baseUrl/details/$id",
            )
        }
    }

    private companion object {
        val ID = Regex("[A-Za-z0-9._-]{1,200}")
    }
}
