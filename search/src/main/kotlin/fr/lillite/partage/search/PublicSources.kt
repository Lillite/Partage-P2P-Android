package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.search.Published
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URLEncoder

/**
 * Public torrent catalogues reached without an account. Each one has a JSON or RSS
 * interface (no page scraping), and a configurable address so a mirror can replace it.
 */
object PublicSources {
    /** Trackers added to magnets built from a bare info-hash, so peers are found without DHT too. */
    val magnetTrackers = fr.lillite.partage.core.PrivateTrackers.MADE_WITH

    /** A magnet without any tracker: for a hash whose site has not said it is public. */
    fun bareMagnet(hash: String, name: String): String = "magnet:?xt=urn:btih:${hash.lowercase()}&dn=" + URLEncoder.encode(name, "UTF-8")

    fun magnet(hash: String, name: String): String =
        bareMagnet(hash, name) +
            magnetTrackers.joinToString("") { "&tr=" + URLEncoder.encode(it, "UTF-8") }

    internal val json = Json { ignoreUnknownKeys = true; isLenient = true }

    internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    internal fun JsonObject.long(k: String): Long = str(k)?.toLongOrNull() ?: str(k)?.toDoubleOrNull()?.toLong() ?: 0
    internal fun JsonObject.int(k: String): Int = long(k).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    internal fun hit(origin: String, title: String, hash: String?, size: Long, seeders: Int, leechers: Int, link: String? = null, page: String? = null, published: Long? = null, closed: Boolean = false): SearchHit? {
        val id = hash?.let { Links.btih(it) }
        val l = link?.takeIf { Links.parse(it) != null } ?: id?.takeIf { !closed }?.let { magnet(it.hex, title) } ?: return null
        if (closed) fr.lillite.partage.core.PrivateTrackers.keepClosed(l)
        return SearchHit(
            title = title, size = size, link = l, network = NetworkId.BITTORRENT, origin = origin, id = id, closed = closed,
            sources = seeders + leechers, completeSources = seeders, pageUrl = page, published = published,
        )
    }

    /** Parses sizes such as "1.5 GB", "700 MiB", "12,3 Go". */
    fun parseSize(s: String?): Long {
        if (s.isNullOrBlank()) return 0
        val m = Regex("([0-9]+(?:[.,][0-9]+)?)\\s*([KMGT]?)(i?)([BO])?", RegexOption.IGNORE_CASE).find(s.trim()) ?: return 0
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0
        val base = if (m.groupValues[3].isNotEmpty()) 1024.0 else 1000.0
        val exp = when (m.groupValues[2].uppercase()) { "K" -> 1; "M" -> 2; "G" -> 3; "T" -> 4; else -> 0 }
        // Torrent sites write "GB" for GiB almost everywhere.
        val b = if (exp > 0) 1024.0 else base
        return (n * Math.pow(b, exp.toDouble())).toLong()
    }
}

/** The Pirate Bay through its JSON interface (apibay). It gives its 100 best results and has no further pages. */
class ApiBaySource(
    private val baseUrl: String = "https://apibay.org",
    private val client: OkHttpClient = Http.client,
) : SearchSource {
    override val name = "The Pirate Bay"
    override val network = NetworkId.BITTORRENT

    override fun search(query: SearchQuery): Flow<SearchHit> = flow {
        val url = "$baseUrl/q.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", query.text)
            .apply { cat(query.category)?.let { addQueryParameter("cat", it) } }
            .build()
        parse(Http.get(client, url.toString())).forEach { emit(it) }
    }

    fun parse(body: String): List<SearchHit> = with(PublicSources) {
        json.parseToJsonElement(body).jsonArray.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            if (o.str("id") == "0") return@mapNotNull null // "No results returned"
            val id = o.str("id")
            hit(name, o.str("name") ?: return@mapNotNull null, o.str("info_hash"), o.long("size"), o.int("seeders"), o.int("leechers"),
                page = id?.let { "https://thepiratebay.org/description.php?id=$it" }, published = Published.parse(o.str("added")))
        }
    }

    private fun cat(c: Category) = when (c) {
        Category.AUDIO -> "100"; Category.VIDEO -> "200"; Category.PROGRAM -> "300"
        Category.DOCUMENT -> "601"; Category.IMAGE -> "603"; else -> null
    }
}

/**
 * Knaben: a cached index of many public trackers (1337x, TPB, Nyaa, RuTracker…) behind one JSON API.
 * Pages of 300 (its maximum) through `from`; its index stops at 10 000 results per query.
 */
class KnabenSource(
    private val apiUrl: String = "https://api.knaben.org/v1",
    private val client: OkHttpClient = Http.client,
) : PagedSearchSource {
    override val name = "Knaben (multi-sites)"
    override val network = NetworkId.BITTORRENT

    fun requestBody(query: SearchQuery, from: Int = 0): String = buildJsonObject {
        put("search_type", "100%")
        put("search_field", "title")
        put("query", query.text)
        put("order_by", "seeders")
        put("order_direction", "desc")
        put("size", PAGE)
        if (from > 0) put("from", from)
        put("hide_unsafe", true)
        put("hide_xxx", true)
    }.toString()

    override fun pager(query: SearchQuery): SearchPager = NumberedPager(maxPages = MAX_WINDOW / PAGE) { page ->
        parse(Http.postJson(client, apiUrl, requestBody(query, page * PAGE)))
    }

    companion object {
        const val PAGE = 300
        /** Elasticsearch's default window: results past it cannot be reached by offset. */
        const val MAX_WINDOW = 10_000
    }

    fun parse(body: String): List<SearchHit> = with(PublicSources) {
        val hits = json.parseToJsonElement(body).jsonObject["hits"] as? JsonArray ?: return emptyList()
        hits.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val title = o.str("title") ?: return@mapNotNull null
            val tracker = o.str("tracker")
            hit(if (tracker.isNullOrBlank()) name else "Knaben · $tracker", title, o.str("hash"), o.long("bytes"), o.int("seeders"), o.int("peers"),
                link = o.str("magnetUrl") ?: o.str("link"), page = o.str("details"), published = Published.parse(o.str("date")))
        }
    }
}

/**
 * YTS: films in small, good-quality encodes, several qualities per film. Its address keeps
 * changing (.mx, .lt, .bz, .gg, .pw…): every known mirror is tried, the last one that answered first.
 */
class YtsSource(
    private val baseUrls: List<String> = MIRRORS,
    private val client: OkHttpClient = Http.client,
) : PagedSearchSource {
    constructor(baseUrl: String, client: OkHttpClient = Http.client) : this(listOf(baseUrl), client)

    override val name = "YTS (films)"
    override val network = NetworkId.BITTORRENT
    @Volatile private var working: String? = null

    /** Pages of 50 films (several torrents each), as many as YTS has. */
    override fun pager(query: SearchQuery): SearchPager {
        if (query.category != Category.ALL && query.category != Category.VIDEO) return SearchPager { false }
        return NumberedPager { page -> fetch(query, page + 1) }
    }

    private suspend fun fetch(query: SearchQuery, page: Int): List<SearchHit> {
        var last: Exception? = null
        val order = listOfNotNull(working) + baseUrls.filter { it != working }
        for (base in order) {
            val url = "$base/api/v2/list_movies.json".toHttpUrl().newBuilder()
                .addQueryParameter("query_term", query.text).addQueryParameter("limit", "50")
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }.build()
            val hits = try {
                val body = Http.get(client, url.toString())
                // A parked or seized domain answers HTML: not YTS.
                if (!body.trimStart().startsWith("{")) throw java.io.IOException(Texts.get("search.yts.notYts", base))
                parse(body)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { last = e; continue }
            working = base
            return hits
        }
        throw last ?: java.io.IOException(Texts.get("search.yts.noMirror"))
    }

    companion object {
        val MIRRORS = listOf("https://yts.pw", "https://yts.bz", "https://yts.gg", "https://yts.lt", "https://yts.am", "https://yts.mx")
    }

    fun parse(body: String): List<SearchHit> = with(PublicSources) {
        val data = json.parseToJsonElement(body).jsonObject["data"] as? JsonObject ?: return emptyList()
        val movies = data["movies"] as? JsonArray ?: return emptyList()
        movies.flatMap { m ->
            val mo = m as? JsonObject ?: return@flatMap emptyList()
            val title = mo.str("title_long") ?: mo.str("title") ?: return@flatMap emptyList()
            (mo["torrents"] as? JsonArray ?: JsonArray(emptyList())).mapNotNull { t ->
                val to = t as? JsonObject ?: return@mapNotNull null
                val label = listOfNotNull(title, to.str("quality"), to.str("type"), to.str("video_codec")).joinToString(" ")
                val size = to.long("size_bytes").takeIf { it > 0 } ?: parseSize(to.str("size"))
                hit(name, label, to.str("hash"), size, to.int("seeds"), to.int("peers"), page = mo.str("url"),
                    published = Published.parse(to.str("date_uploaded_unix") ?: to.str("date_uploaded")))
            }
        }
    }
}

/**
 * torrents-csv: an open index built by crawling the DHT, so it lists what nobody publishes on a site.
 * Further pages: the `next` cursor of the current server (`after=`), or `page=` on older ones.
 */
class TorrentsCsvSource(
    private val baseUrl: String = "https://torrents-csv.com",
    private val client: OkHttpClient = Http.client,
) : PagedSearchSource {
    override val name = "Torrents-CSV (DHT)"
    override val network = NetworkId.BITTORRENT

    override fun pager(query: SearchQuery): SearchPager {
        // The server refuses queries under 3 characters (HTTP 400).
        if (query.text.trim().length < 3) return SearchPager { false }
        var size = 100
        var after: String? = null
        var page = 1
        val seen = HashSet<String>()
        return SearchPager { emit ->
            fun url() = "$baseUrl/service/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query.text.trim()).addQueryParameter("size", size.toString())
                .apply { if (after != null) addQueryParameter("after", after) else if (page > 1) addQueryParameter("page", page.toString()) }
                .build().toString()
            val body = try { Http.get(client, url()) } catch (e: java.io.IOException) {
                // Older or busier servers cap the page size: ask again with their default.
                if (size > 25 && e.message?.startsWith("HTTP 400") == true) { size = 25; Http.get(client, url()) } else throw e
            }
            val (hits, next) = parsePage(body)
            var fresh = 0
            for (h in hits) if (seen.add(h.link)) { fresh++; emit(h) }
            page++
            after = next
            fresh > 0 && page <= 500
        }
    }

    fun parse(body: String): List<SearchHit> = parsePage(body).first

    /** Accepts both the current `{"torrents":[…], "next": …}` shape and the older bare array. */
    fun parsePage(body: String): Pair<List<SearchHit>, String?> = with(PublicSources) {
        val root: JsonElement = json.parseToJsonElement(body)
        val next = ((root as? JsonObject)?.get("next") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
        val list = (root as? JsonArray) ?: ((root as? JsonObject)?.get("torrents") as? JsonArray) ?: return emptyList<SearchHit>() to null
        list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            hit(name, o.str("name") ?: return@mapNotNull null, o.str("infohash"), o.long("size_bytes"), o.int("seeders"), o.int("leechers"),
                published = Published.parse(o.str("created_unix")))
        } to next
    }
}

/**
 * Any RSS search feed with `{q}` in its address (Nyaa, LimeTorrents, a private tracker's
 * search RSS…). Reads Nyaa's and Torrent RSS namespaces as well as plain enclosures.
 * With `{p}` in the address (page number from 1), further pages are fetched as the list is read;
 * the public feeds below have a single page (their sites ignore a page number in RSS).
 */
class RssSearchSource(
    override val name: String,
    private val urlTemplate: String,
    private val client: OkHttpClient = Http.client,
    /**
     * RS-26: false for a feed the user added (it may be a private tracker's search RSS): its hashes
     * are then never counted on the public trackers or the DHT.
     */
    override val countable: Boolean = true,
) : PagedSearchSource {
    override val network = NetworkId.BITTORRENT

    fun url(text: String, page: Int = 1): String =
        urlTemplate.replace("{q}", URLEncoder.encode(text, "UTF-8")).replace("{p}", page.toString())

    /** Its address holds a key, or is a known private site's: what it gives is used as it is. */
    private val closed = !countable && (
        RssAutomation.looksPrivate(urlTemplate) ||
            fr.lillite.partage.core.PrivateTrackers.hostOf(urlTemplate)?.let(fr.lillite.partage.core.PrivateTrackers::isKnownPrivateHost) == true
        )

    override fun pager(query: SearchQuery): SearchPager {
        val paged = urlTemplate.contains("{p}")
        return NumberedPager(maxPages = if (paged) 500 else 1) { page -> parse(Http.get(client, url(query.text, page + 1))) }
    }

    fun parse(xml: String): List<SearchHit> = RssParser.parse(xml, private = closed).mapNotNull { i ->
        val own = closed && !i.public
        PublicSources.hit(name, i.title, i.infoHash, i.size, i.seeders, i.leechers, link = if (own) i.torrentUrl ?: i.magnet else i.magnet ?: i.torrentUrl, page = i.page,
            published = Published.parse(i.published), closed = own)
    }

    companion object {
        fun nyaa() = RssSearchSource("Nyaa (anime)", "https://nyaa.si/?page=rss&q={q}&c=0_0&f=0")
    }
}

/** One item of a torrent RSS feed. */
data class RssItem(
    val title: String,
    val guid: String,
    val magnet: String?,
    val torrentUrl: String?,
    val infoHash: String?,
    val size: Long,
    val seeders: Int,
    val leechers: Int,
    val page: String?,
    val published: String?,
    /** An indexer (Jackett, Prowlarr) says that the site it comes from is public, whatever the key in its own address. */
    val public: Boolean = false,
)

object RssParser {
    /**
     * DG-26: the name of an item whose <title> is missing or empty: the magnet's « dn », else the
     * file name of its link, else its GUID ([private] feed: a short hash of it, never the link nor
     * the GUID); null only when the item has nothing at all.
     */
    fun fallbackTitle(magnet: String?, links: List<String>, guid: String?, private: Boolean = false): String? {
        magnet?.let { m -> Regex("[?&]dn=([^&]+)").find(m)?.groupValues?.get(1)?.let { dn -> runCatching { java.net.URLDecoder.decode(dn, "UTF-8") }.getOrDefault(dn).trim() }?.takeIf { it.isNotEmpty() }?.let { return it } }
        // A private feed's links and GUIDs often hold the passkey: never shown, a short hash instead.
        if (private) return (guid ?: links.firstOrNull())?.let { "Sans titre " + RssAutomation.hashGuid(it).take(8) }
        links.firstOrNull { it.startsWith("http") }?.substringBefore('?')?.substringAfterLast('/')?.removeSuffix(".torrent")
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it).trim() }?.takeIf { it.length > 2 }?.let { return it }
        return guid?.trim()?.takeIf { it.isNotEmpty() }?.let { "Sans titre ($it)".take(200) }
            ?: links.firstOrNull()?.let { "Sans titre" }
    }

    /**
     * DG-27: a response that is not a feed (a web page, an anti-robot check) and gives no item is
     * an error to show, never a silent « 0 élément ».
     */
    fun notAFeed(xml: String, items: List<RssItem>): Boolean =
        items.isEmpty() && FeedProbe.kind(xml) == FeedProbe.Kind.NOT_A_FEED && !Regex("(?i)<feed[\\s>]").containsMatchIn(xml.take(64_000))

    /** The feed's own interval in minutes (RSS 2.0 <ttl>), when it gives one. */
    fun ttlMinutes(xml: String): Int? = Regex("<ttl>\\s*(\\d{1,5})\\s*</ttl>", RegexOption.IGNORE_CASE).find(xml.take(20_000))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    fun parse(xml: String, private: Boolean = false): List<RssItem> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val nodes = doc.select("item").ifEmpty { doc.select("entry") } // RSS 2.0 or Atom
        return nodes.mapNotNull { item ->
            fun tag(vararg names: String) = names.firstNotNullOfOrNull { n -> item.getElementsByTag(n).firstOrNull()?.text()?.takeIf { it.isNotBlank() } }
            val links = buildList {
                item.getElementsByTag("enclosure").forEach { add(it.attr("url")) }
                item.getElementsByTag("link").forEach { add(it.attr("href").ifBlank { it.text() }) }
                tag("torrent:magnetURI", "magnetURI", "magnet")?.let { add(it) }
            }.map { it.trim() }.filter { it.isNotEmpty() }
            val magnet = links.firstOrNull { it.startsWith("magnet:") }
            // DG-26: an item without a title is kept, under the name its magnet or file gives
            val title = tag("title") ?: fallbackTitle(magnet, links, tag("guid", "id"), private) ?: return@mapNotNull null
            val torrent = links.firstOrNull { (it.startsWith("https://") || it.startsWith("http://")) && (it.endsWith(".torrent") || it.contains("/download")) }
                ?: links.firstOrNull { it.startsWith("https://") || it.startsWith("http://") }.takeIf { magnet == null && (private || tag("nyaa:infoHash", "torrent:infoHash", "infoHash") == null) }
            val hash = tag("nyaa:infoHash", "torrent:infoHash", "infoHash")
                ?: magnet?.let { (Links.parseMagnet(it)?.infoHash)?.hex }
            RssItem(
                title = title,
                guid = tag("guid", "id") ?: magnet ?: torrent ?: title,
                magnet = magnet,
                torrentUrl = torrent,
                infoHash = hash,
                size = tag("nyaa:size", "torrent:contentLength", "contentLength", "size")?.let { s -> s.toLongOrNull() ?: PublicSources.parseSize(s) }
                    ?: item.getElementsByTag("enclosure").firstOrNull()?.attr("length")?.toLongOrNull()?.takeIf { it > 0 }
                    ?: tag("description")?.let { MagnetPageSource.sizeIn(Jsoup.parse(it).text()) } ?: 0,
                seeders = tag("nyaa:seeders", "torrent:seeds", "seeders", "seeds")?.toIntOrNull() ?: 0,
                leechers = tag("nyaa:leechers", "torrent:peers", "leechers", "peers")?.toIntOrNull() ?: 0,
                page = tag("comments") ?: links.firstOrNull { it.startsWith("http") && it != torrent },
                published = tag("pubDate", "published", "updated"),
                public = TorznabSource.siteType(item) == "public",
            )
        }
    }
}
