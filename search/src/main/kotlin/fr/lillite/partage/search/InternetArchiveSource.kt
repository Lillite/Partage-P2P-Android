package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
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

/** archive.org publishes a .torrent for every item, with its own servers as web seeds. */
class InternetArchiveSource(
    private val client: OkHttpClient = Http.client,
    private val baseUrl: String = "https://archive.org",
) : SearchSource {
    override val name = "Internet Archive"
    override val network = NetworkId.BITTORRENT

    override fun search(query: SearchQuery): Flow<SearchHit> = flow {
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
            .addQueryParameter("output", "json")
            .build()
        parse(Http.get(client, url.toString())).forEach { emit(it) }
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
