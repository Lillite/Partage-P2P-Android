package fr.lillite.partage.search.cardigann

import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.search.Published
import fr.lillite.partage.search.trackers.NativeTracker
import fr.lillite.partage.search.trackers.NativeTracker.Companion.obj
import fr.lillite.partage.search.trackers.NativeTracker.Companion.str
import kotlinx.serialization.json.JsonArray
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * RS-214 to RS-216: sites whose pages ask for a check by hand, but which leave open an access of
 * their own for programs (an RSS, WordPress' public data): what it gives needs no check.
 */
internal object OfficialFeeds {
    /** Read only when the site's pages are refused: they say more (size, sources). [parse] throws an IOException when the answer is not what the access gives. */
    class Feed(val path: (SearchQuery) -> String?, val parse: (String, CardigannSource) -> List<SearchHit>)

    private val ALL = mapOf(
        // concerts shared with the artists' agreement; the .torrent files are not behind the check
        "btetree" to Feed({ if (it.recent) "rss/bt_etree_org.rdf" else null }, ::etree),
        // the links are the posts' pages, as with the definition: the check is asked for at the download
        "mactorrentsdownload" to Feed({ q ->
            "wp-json/wp/v2/posts?per_page=30&_fields=title,link,date_gmt" + if (q.recent) "" else "&search=" + NativeTracker.enc(q.plainText)
        }, ::posts),
    )

    fun of(id: String): Feed? = ALL[id]

    private fun etree(body: String, source: CardigannSource): List<SearchHit> = Jsoup.parse(body, "", Parser.xmlParser()).also { if (it.selectFirst("channel") == null) unreadable(source) }.select("item").mapNotNull { i ->
        val file = i.selectFirst("enclosure")?.attr("url")?.let { secure(it, source) } ?: return@mapNotNull null
        hit(i.selectFirst("title")?.text(), file, i.selectFirst("guid")?.text()?.let { secure(it, source) }, i.selectFirst("pubDate")?.text(), source)
    }

    private fun posts(body: String, source: CardigannSource): List<SearchHit> = list(body, source).mapNotNull { p ->
        val page = p.str("link")?.let { secure(it, source) } ?: return@mapNotNull null
        hit(NativeTracker.html(p.obj("title").str("rendered")), page, page, p.str("date_gmt")?.let { it + "Z" }, source)
    }

    private fun list(body: String, source: CardigannSource): JsonArray =
        try { NativeTracker.json.parseToJsonElement(body) as? JsonArray } catch (_: IllegalArgumentException) { null } ?: unreadable(source)

    /** A page (a check, an error) instead of the data. */
    private fun unreadable(source: CardigannSource): Nothing = throw java.io.IOException(Texts.get("search.cardigann.unreadable", source.name))

    private fun hit(title: String?, link: String, page: String?, date: String?, source: CardigannSource): SearchHit? {
        val t = title?.trim()?.ifEmpty { null } ?: return null
        return SearchHit(title = t, size = 0, link = link, network = NetworkId.BITTORRENT, origin = source.name, pageUrl = page, published = Published.parse(date))
    }

    /** [url] in HTTPS when it is on the source's own site, else null. */
    private fun secure(url: String, source: CardigannSource): String? {
        val rest = url.trim().replace(" ", "%20").substringAfter("://", "").ifEmpty { return null }
        val scheme = source.site.substringBefore("://")
        val whole = "$scheme://$rest"
        return whole.takeIf { NativeTracker.host(it).removePrefix("www.") == NativeTracker.host(source.site).removePrefix("www.") }
    }
}
