package fr.lillite.partage.search

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchSource
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A site whose result pages carry magnet links but which offers no API: DHT search engines
 * (BTDigg, TorrentKitty…) and public trackers. Every magnet link of the page becomes a hit.
 * The name comes from the magnet's `dn`, else from the row's title link; the size and the
 * seeders come from the row around the link. Site layouts change, so nothing here depends on
 * a site's classes: a source whose page changes still finds its magnets, at worst without
 * seeders. Several pages are fetched at once when a site shows few results per page, and the
 * following ones as the list is read, until a page brings nothing new.
 *
 * `{q}` in the address is the search text, `{p}` the page number counted from [firstPage].
 */
class MagnetPageSource(
    override val name: String,
    private val urlTemplate: String,
    private val pages: Int = 1,
    private val firstPage: Int = 1,
    private val client: OkHttpClient = Http.client,
    /** RS-26: false for a page the user added (its address may hold a personal key): never counted publicly. */
    override val countable: Boolean = true,
) : PagedSearchSource {
    override val network = NetworkId.BITTORRENT

    fun url(text: String, page: Int): String {
        val q = URLEncoder.encode(text, "UTF-8")
        return urlTemplate.replace("{q}", q).replace("{p}", page.toString())
    }

    /** Without `{p}` in the address the site has a single page. */
    private val paged get() = urlTemplate.contains("{p}")

    override fun pager(query: SearchQuery): SearchPager {
        var next = firstPage
        val seen = HashSet<String>()
        return SearchPager { emit ->
            val batch = if (paged) pages else 1
            val bodies = coroutineScope {
                (0 until batch).map { i ->
                    async { runCatching { Http.get(client, url(query.text, next + i), Http.BROWSER_UA) } }
                }.map { it.await() }
            }
            // The first page of the batch decides: if it failed, say why instead of showing "0 results".
            // RS-185: the page that failed is the next one asked, none is skipped
            val first = bodies.first()
            if (next > firstPage && ended(first)) return@SearchPager false
            first.getOrThrow()
            val read = bodies.takeWhile { it.isSuccess }
            next += read.size
            var fresh = 0
            for (b in read) {
                val body = b.getOrThrow()
                for (h in parse(body)) if (seen.add((h.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.hex ?: h.link)) { fresh++; emit(h) }
            }
            paged && fresh > 0 && bodies.none { ended(it) } && next - firstPage < MAX_PAGES
        }
    }

    /** Some sites answer « not found » past their last page. */
    private fun ended(body: Result<String>) = body.exceptionOrNull()?.message?.startsWith("HTTP 404") == true

    fun parse(html: String): List<SearchHit> {
        val doc = Jsoup.parse(html)
        return doc.select("a[href^=magnet:]").mapNotNull { a ->
            val link = a.attr("href").trim()
            val magnet = Links.parseMagnet(link) ?: return@mapNotNull null
            val hash = magnet.infoHash ?: return@mapNotNull null
            val row = rowOf(a)
            val title = dn(link) ?: titleIn(row, a) ?: return@mapNotNull null
            val text = row?.text().orEmpty()
            val (seeders, leechers) = peersIn(row, text)
            SearchHit(
                title = title, size = sizeIn(text), link = link, network = NetworkId.BITTORRENT, origin = name,
                id = hash, sources = seeders + leechers, completeSources = seeders,
                pageUrl = row?.select("a[href]")?.firstOrNull { !it.attr("href").startsWith("magnet:") && it.text().isNotBlank() }
                    ?.absUrl("href")?.takeIf { it.startsWith("http") },
            )
        }
    }

    companion object {
        /** Site pages read at most per search (BTDigg: 10 results each). */
        const val MAX_PAGES = 1_000
        private val SIZE = Regex("(?<![0-9])([0-9]+(?:[.,][0-9]+)?)\\s*([KMGT]i?B|[KMGT]o|bytes)(?![A-Za-z])", RegexOption.IGNORE_CASE)
        private val SEEDS = Regex("(?:seed(?:er)?s?|sources?)(?:\\s*[:：])?\\s*([0-9][0-9,]*)", RegexOption.IGNORE_CASE)
        private val LEECH = Regex("(?:leech(?:er)?s?|peers?)(?:\\s*[:：])?\\s*([0-9][0-9,]*)", RegexOption.IGNORE_CASE)

        fun dn(link: String): String? = link.substringAfter('?', "").split('&')
            .firstOrNull { it.startsWith("dn=") }?.removePrefix("dn=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?.trim()?.takeIf { it.isNotEmpty() }

        /** The smallest ancestor that holds this magnet link and no other one: the result's row or card. */
        fun rowOf(a: Element): Element? {
            var cur: Element? = a.parent()
            var best: Element? = null
            while (cur != null && cur.tagName() != "body") {
                if (cur.select("a[href^=magnet:]").size > 1) break
                best = cur
                if (cur.tagName() == "tr" || cur.tagName() == "li" || cur.tagName() == "article") break
                cur = cur.parent()
            }
            return best
        }

        private fun titleIn(row: Element?, a: Element): String? {
            val candidates = row?.select("a[href]")?.filter { !it.attr("href").startsWith("magnet:") } ?: emptyList()
            return (candidates.map { it.attr("title").ifBlank { it.text() } } + a.attr("title") + a.text())
                .map { it.trim() }.filter { it.length > 3 }.maxByOrNull { it.length }
        }

        fun sizeIn(text: String): Long = SIZE.find(text)?.value?.let { PublicSources.parseSize(it) } ?: 0

        private fun num(s: String) = s.replace(",", "").toIntOrNull() ?: 0

        /** Labelled counts ("Seeders: 12") first, else the classes that most sites use on table cells. */
        private fun peersIn(row: Element?, text: String): Pair<Int, Int> {
            val s = SEEDS.find(text)?.groupValues?.get(1)?.let(::num)
            val l = LEECH.find(text)?.groupValues?.get(1)?.let(::num)
            if (s != null) return s to (l ?: 0)
            val cs = row?.selectFirst("[class~=(?i)^(seeds?|seeders?|s|sn)$], td.green, font[color=green], span.text-success")?.text()?.let(::num)
            val cl = row?.selectFirst("[class~=(?i)^(leech(es|ers)?|peers?|l|ln)$], td.red, font[color='#ff0000'], span.text-danger")?.text()?.let(::num)
            return (cs ?: 0) to (cl ?: 0)
        }

        // ---- Known sites. Addresses can be changed by adding the site again as a custom source. ----

        /** BTDigg: full-text search over what its crawler saw on the DHT; 10 results per page. */
        fun btdigg() = MagnetPageSource("BTDigg (DHT)", "https://btdig.com/search?q={q}&p={p}&order=0", pages = 3, firstPage = 0)

        /** Bitsearch (formerly SolidTorrents): DHT and trackers, with seeders. */
        fun bitsearch() = MagnetPageSource("Bitsearch (DHT)", "https://bitsearch.eu/search?q={q}&page={p}&sort=seeders", pages = 3)

        // TorrentGalaxy closed in 2025 (its names now serve a crypto promotion) and TorrentKitty
        // answers 403 to anything but a browser that runs its JavaScript challenge: neither is offered.
        fun all(): List<SearchSource> = listOf(btdigg(), bitsearch())
    }
}

/** RSS search feeds of public sites (official interfaces, more stable than pages). */
object RssSources {
    /** BT4G: DHT search engine; its search has an RSS form whose items link to the magnet. */
    fun bt4g() = RssSearchSource("BT4G (DHT)", "https://bt4gprx.com/search?q={q}&page=rss")
    fun limeTorrents() = RssSearchSource("LimeTorrents", "https://www.limetorrents.lol/searchrss/{q}/")
    fun torrentDownloads() = RssSearchSource("TorrentDownloads", "https://www.torrentdownloads.pro/rss.xml?type=search&search={q}")
    /** AnimeTosho left animetosho.org for animetosho.net (Prowlarr's definition, Dec. 2026): its Torznab feed, no key. */
    fun animeTosho() = TorznabSource("AnimeTosho (anime)", "https://feed.animetosho.net/api/torznab", "", feedOrigin = fr.lillite.partage.core.FeedOrigin.SITES)
    fun all(): List<SearchSource> = listOf(bt4g(), limeTorrents(), torrentDownloads(), animeTosho(), RssSearchSource.nyaa())
}
