package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.search.Published
import fr.lillite.partage.search.PublicSources
import fr.lillite.partage.search.TorznabSource
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/** On the access made for programs, the app says what it is. */
private val AS_AN_APP = mapOf("User-Agent" to "PartageP2P")

/**
 * RS-211, RS-212: TorLock, through the Torznab interface it offers to « any app or client », without
 * a key (torlock.com/apis.html). It asks not to repeat a request within a minute: an answer is
 * kept fifteen ([fr.lillite.partage.search.SitePolicy]).
 */
object Torlock : PublicSite() {
    override val id = "torlock"
    override val name = "TorLock"
    override val description = Texts.get("search.tracker.desc.torlock")
    override val links = listOf("https://www.torlock.com/")

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val words = query.plainText.trim()
        val series = query.season > 0 && words.isNotEmpty()
        val url = buildString {
            append(ctx.site).append("torznab/api?t=").append(if (series) "tvsearch" else "search")
            if (words.isNotEmpty()) append("&q=").append(enc(words))
            if (series) append("&season=").append(query.season)
            if (series && query.episode > 0) append("&ep=").append(query.episode)
            append("&cat=").append(TorznabSource.categoryIds(query.category) ?: CATEGORIES)
            append("&limit=").append(TorznabSource.PAGE).append("&offset=").append(page * TorznabSource.PAGE)
        }
        return reader.parse(ctx.get(url, AS_AN_APP)).filter { it.link.startsWith("magnet:") || own(ctx, it.link) }
            .map { h -> if (h.pageUrl?.let { own(ctx, it) } != false) h else h.copy(pageUrl = null) }
    }

    /** Everything but adult works, as with the other general sources. */
    private const val CATEGORIES = "2000,3000,4000,5000,7000,8000"
    private val reader by lazy { TorznabSource(name, links.first(), "") }
}

/**
 * RS-213: BT4G, a search engine of the DHT, through its own RSS of a search: its first fifteen
 * results, without their sources. It has no list of news.
 */
object Bt4g : PublicSite() {
    override val id = "bt4g"
    override val name = "BT4G"
    override val description = Texts.get("search.tracker.desc.bt4g")
    override val links = listOf("https://bt4gprx.com/")
    override val pageable = false
    override val news = false

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (page > 0 || query.plainText.isBlank()) return emptyList()
        val doc = Jsoup.parse(ctx.get(ctx.site + "search?q=" + enc(query.plainText) + "&page=rss", AS_AN_APP), "", Parser.xmlParser())
        return doc.select("item").mapNotNull { i ->
            val title = i.selectFirst("title")?.text()?.trim()?.ifEmpty { null } ?: return@mapNotNull null
            val link = i.selectFirst("link")?.text()?.trim().orEmpty()
            val hash = Links.parseMagnet(link)?.infoHash ?: return@mapNotNull null
            SearchHit(
                title = title, link = link, network = NetworkId.BITTORRENT, origin = name, id = hash,
                // « name<br>5.82GB<br>kind<br>hash »: the name may hold a size too
                size = PublicSources.parseSize(i.selectFirst("description")?.text()?.split("<br>")?.getOrNull(1)),
                pageUrl = i.selectFirst("guid")?.text()?.takeIf { own(ctx, it) }, published = Published.parse(i.selectFirst("pubDate")?.text()?.replace(DAY, "$1, ")),
            )
        }
    }

    /** « Sun,20 Dec 2026 »: the space the format wants. */
    private val DAY = Regex("^(\\w{3}),(?=\\d)")
}
