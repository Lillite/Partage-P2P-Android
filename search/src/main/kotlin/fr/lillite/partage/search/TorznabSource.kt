package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * Any Torznab endpoint: Jackett and Prowlarr expose hundreds of public and private
 * sites this way, each with its own login handled on the indexer side.
 */
class TorznabSource(
    override val name: String,
    private val apiUrl: String,
    private val apiKey: String,
    private val client: OkHttpClient = Http.client,
) : SearchSource {
    override val network = NetworkId.BITTORRENT

    override fun search(query: SearchQuery): Flow<SearchHit> = flow {
        val url = apiUrl.toHttpUrl().newBuilder()
            .addQueryParameter("t", "search")
            .addQueryParameter("q", query.text)
            .addQueryParameter("apikey", apiKey)
            .apply { categoryIds(query.category)?.let { addQueryParameter("cat", it) } }
            .addQueryParameter("limit", "200")
            .build()
        parse(Http.get(client, url.toString())).forEach { emit(it) }
    }

    fun parse(xml: String): List<SearchHit> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        doc.selectFirst("error")?.let { throw IllegalStateException(it.attr("description").ifBlank { "Erreur Torznab" }) }
        return doc.select("item").mapNotNull { item ->
            val attrs = item.select("torznab|attr, attr").associate { it.attr("name").lowercase() to it.attr("value") }
            val title = item.selectFirst("title")?.text()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val magnet = attrs["magneturl"]?.takeIf { it.startsWith("magnet:") }
            val link = magnet
                ?: item.selectFirst("enclosure")?.attr("url")?.takeIf { it.isNotBlank() }
                ?: item.selectFirst("link")?.text()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val parsed = Links.parse(link) ?: return@mapNotNull null
            val id = (parsed as? ParsedLink.Magnet)?.infoHash ?: attrs["infohash"]?.let { Links.btih(it) }
            val seeders = attrs["seeders"]?.toIntOrNull() ?: 0
            val peers = attrs["peers"]?.toIntOrNull() ?: seeders
            SearchHit(
                title = title,
                size = (item.selectFirst("size")?.text() ?: attrs["size"])?.toLongOrNull() ?: 0,
                link = link,
                network = NetworkId.BITTORRENT,
                origin = name,
                id = id,
                sources = maxOf(seeders, peers),
                completeSources = seeders,
                pageUrl = item.selectFirst("comments")?.text() ?: item.selectFirst("guid")?.text()?.takeIf { it.startsWith("http") },
            )
        }
    }

    companion object {
        /** Standard Newznab/Torznab top-level categories. */
        fun categoryIds(c: Category): String? = when (c) {
            Category.ALL -> null
            Category.VIDEO -> "2000,5000"
            Category.AUDIO -> "3000"
            Category.PROGRAM -> "4000"
            Category.DOCUMENT -> "7000"
            Category.IMAGE -> "8000"
            Category.ARCHIVE -> null
        }
    }
}
