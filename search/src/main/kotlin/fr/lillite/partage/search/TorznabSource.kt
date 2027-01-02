package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * Any Torznab endpoint: Jackett and Prowlarr expose hundreds of public and private
 * sites this way, each with its own login handled on the indexer side. Pages through `offset`,
 * as far as the indexer goes (many sites behind Jackett have a single page): of the size the
 * indexer announces in its capabilities (RS-17), 100 when it announces none.
 */
class TorznabSource(
    override val name: String,
    private val apiUrl: String,
    private val apiKey: String,
    private val client: OkHttpClient = Http.client,
    private val capsCache: TorznabCapsCache = TorznabCapsCache.shared,
    /**
     * RS-42: where its latest uploads go in the live feed. A Jackett or Prowlarr of the user often
     * fronts private trackers: « sites with an account » (asked every 30 min, never downloaded by
     * themselves) unless the caller knows it is public.
     */
    override val feedOrigin: fr.lillite.partage.core.FeedOrigin = fr.lillite.partage.core.FeedOrigin.ACCOUNTS,
) : PagedSearchSource, fr.lillite.partage.core.RecentSource {
    override val network = NetworkId.BITTORRENT

    override val recentEveryMillis = if (feedOrigin == fr.lillite.partage.core.FeedOrigin.ACCOUNTS) {
        fr.lillite.partage.core.FeedRhythm.ACCOUNTS_MS
    } else {
        fr.lillite.partage.core.FeedRhythm.PUBLIC_MS
    }

    /**
     * RS-42: the indexer's latest uploads, a search without words, as Prowlarr's RSS sync and
     * Sonarr ask for them (one page, of the indexer's default size).
     */
    override suspend fun recent(): List<SearchHit> {
        val caps = caps()
        val size = caps?.recentPageSize() ?: PAGE
        return parse(Http.get(client, pageUrl(TorznabCaps.Plan("search", emptyMap()), caps, Category.ALL, 0, size)))
    }

    // Jackett and Prowlarr often front private trackers: as careful as a site with an account (OE-8).
    override val maxTitles = fr.lillite.partage.core.SearchSource.CAREFUL_TITLES
    override val variantPages = false

    // RS-26: an indexer may front private sites: its hashes are never counted on public trackers or the DHT
    override val countable = false

    /** One `t=caps` request at a time from this source (its pagers can start together). */
    private val capsLock = kotlinx.coroutines.sync.Mutex()

    override fun pager(query: SearchQuery): SearchPager = NumberedPager { page ->
        val caps = caps()
        val plan = caps?.plan(query) ?: TorznabCaps.Plan("search", mapOf("q" to query.text))
        parse(Http.get(client, pageUrl(plan, caps, query.category, page)))
    }

    private fun pageUrl(plan: TorznabCaps.Plan, caps: TorznabCaps?, category: Category, page: Int, size: Int = caps?.pageSize() ?: PAGE): String =
        apiUrl.toHttpUrl().newBuilder()
            .addQueryParameter("t", plan.t)
            .apply { plan.args.forEach { (k, v) -> addQueryParameter(k, v) } }
            .apply { if (apiKey.isNotBlank()) addQueryParameter("apikey", apiKey) }
            .apply { (caps?.categoryIds(category, plan.t) ?: categoryIds(category))?.let { addQueryParameter("cat", it) } }
            .addQueryParameter("limit", size.toString())
            .apply { if (page > 0) addQueryParameter("offset", (page * size).toString()) }
            .build().toString()

    /**
     * RS-17: the indexer's capabilities, read once a day ([capsCache]); null when it does not
     * give them (an old Jackett, a bare RSS), and the search then reads as before.
     */
    suspend fun caps(): TorznabCaps? = capsLock.withLock { readCaps() }

    private suspend fun readCaps(): TorznabCaps? {
        val key = apiUrl + "\u0000" + apiKey
        capsCache.cached(key).let { (known, caps) -> if (known) return caps }
        val url = apiUrl.toHttpUrl().newBuilder().addQueryParameter("t", "caps")
            .apply { if (apiKey.isNotBlank()) addQueryParameter("apikey", apiKey) }.build()
        val caps = try {
            TorznabCaps.parse(Http.get(client, url.toString()))
        } catch (e: java.io.IOException) {
            System.err.println("Torznab $name : capacités illisibles (${e.message})")
            null
        }
        capsCache.put(key, caps)
        return caps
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
            val closed = siteType(item)?.endsWith("private") == true
            if (closed) fr.lillite.partage.core.PrivateTrackers.keepClosed(link)
            val id = (parsed as? ParsedLink.Magnet)?.infoHash ?: attrs["infohash"]?.let { Links.btih(it) }
            val seeders = attrs["seeders"]?.toIntOrNull() ?: 0
            val peers = attrs["peers"]?.toIntOrNull() ?: seeders
            SearchHit(
                title = title,
                size = (item.selectFirst("size")?.text() ?: attrs["size"])?.toLongOrNull() ?: 0,
                link = link,
                network = NetworkId.BITTORRENT,
                origin = name,
                closed = closed,
                id = id,
                sources = maxOf(seeders, peers),
                completeSources = seeders,
                pageUrl = item.selectFirst("comments")?.text() ?: item.selectFirst("guid")?.text()?.takeIf { it.startsWith("http") },
                published = fr.lillite.partage.core.search.Published.parse(item.selectFirst("pubDate")?.text() ?: attrs["publishdate"]),
            )
        }
    }

    companion object {
        /** Jackett (<type>) and Prowlarr (type="") say what kind of site an item comes from: public, private, semi-private; null otherwise. */
        internal fun siteType(item: org.jsoup.nodes.Element): String? =
            (item.selectFirst("prowlarrindexer")?.attr("type")?.ifBlank { null } ?: item.selectFirst("type")?.text())?.trim()?.lowercase()

        const val PAGE = 100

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
