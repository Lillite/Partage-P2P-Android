package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.search.Published
import fr.lillite.partage.search.MagnetPageSource
import fr.lillite.partage.search.PublicSources
import fr.lillite.partage.search.SearchDownloads
import fr.lillite.partage.search.SitePolicy
import kotlinx.serialization.json.JsonArray
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.text.Normalizer
import java.util.Base64

/**
 * RS-151, RS-153, RS-154: public sites that no definition describes, written for this app from the
 * sites' own pages (nothing taken from Jackett, GPL-2.0 only). No account; asked politely
 * ([SitePolicy], RS-165). An anti-robot check is never got round (RS-166).
 */
abstract class PublicSite : NativeTracker() {
    override val type = "public"
    override val needsSession = false

    /**
     * Results whose site lists works first (a topic, a release, a series), each with a page of its
     * own holding the torrents: [cards] gives one page of the list, [open] the torrents of a card.
     * [OPENED] cards are opened per page of results, the following ones as the list is read.
     */
    protected fun walk(
        ctx: Ctx,
        query: SearchQuery,
        pages: Int,
        cards: suspend (Int) -> List<SearchHit>,
        open: suspend (SearchHit) -> List<SearchHit>,
    ): SearchPager {
        var page = 0
        var last = false
        val queue = ArrayDeque<SearchHit>()
        val seen = HashSet<String>()
        val key = "$id\u0000${ctx.site}\u0000${query.plainText}\u0000"
        return SearchPager { emit ->
            if (queue.isEmpty() && !last) {
                val list = kept(key + page) { cards(page) }.filter { seen.add(it.link) }
                page++
                queue += list
                if (list.isEmpty() || page >= pages) last = true
            }
            var failed: Exception? = null
            var given = 0
            repeat(OPENED) {
                val card = queue.removeFirstOrNull() ?: return@repeat
                try {
                    kept(key + card.link) { open(card) }.forEach { given++; emit(it) }
                } catch (e: java.io.IOException) {
                    failed = e
                }
            }
            // one page out of reach does not hide the others; none reached: say why
            if (given == 0) failed?.let { throw it }
            queue.isNotEmpty() || !last
        }
    }

    protected suspend fun kept(key: String, read: suspend () -> List<SearchHit>): List<SearchHit> =
        SitePolicy.cached(key) ?: read().also { SitePolicy.remember(key, it) }

    /** An entry of a site's list, before its page is read: never shown as it is. */
    protected fun card(title: String, link: String, published: Long? = null) =
        SearchHit(title = title, size = 0, link = link, network = fr.lillite.partage.core.NetworkId.BITTORRENT, origin = name, pageUrl = link, published = published)

    companion object {
        /** Pages of works read per page of results (two seconds apart: the first results in under ten seconds). */
        const val OPENED = 3

        private val MARKS = Regex("\\p{M}+")
        private val OTHER = Regex("[^\\p{L}\\p{N}]+")
        private fun plain(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").replace(OTHER, " ").trim()

        /** At least one word of the search in [title]: some sites also answer with works whose summary alone has it. */
        fun related(title: String, words: String): Boolean {
            val wanted = plain(words).split(' ').filter { it.isNotEmpty() }
            val t = plain(title)
            return wanted.isEmpty() || wanted.any { it in t }
        }
    }
}

/** RS-151: DivxTotal, films and series in Spanish. A film's page holds one torrent, a series' page one per episode and quality. */
object DivxTotal : PublicSite() {
    override val id = "divxtotal"
    override val name = "DivxTotal"
    override val description = Texts.get("search.tracker.desc.divxtotal")
    override val links = listOf("https://divxtotal.foo/")
    override val language = "es-ES"

    override fun pager(ctx: Ctx, query: SearchQuery): SearchPager {
        // films are results as they are; only a series' page is opened to list its episodes
        var page = 0
        var more = true
        val series = ArrayDeque<SearchHit>()
        val seen = HashSet<String>()
        val key = "$id\u0000${ctx.site}\u0000${query.plainText}\u0000"
        return SearchPager { emit ->
            if (series.isEmpty() && more) {
                val p = page++
                val doc = ctx.doc(ctx.site + "page/${p + 1}/?s=" + enc(query.plainText))
                more = doc.select("ul.pagination a[href*=/page/${p + 2}/]").isNotEmpty()
                rows(ctx, doc).filter { seen.add(it.link) && related(it.title, query.plainText) }.forEach {
                    if (isSeries(it.link)) series += it else emit(film(ctx, it))
                }
            }
            repeat(OPENED) {
                val s = series.removeFirstOrNull() ?: return@repeat
                kept(key + s.link) { episodes(ctx, ctx.doc(s.link)) }.forEach { emit(it) }
            }
            series.isNotEmpty() || more
        }
    }

    /** The latest films and series. */
    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val films = rows(ctx, ctx.doc(ctx.site + "peliculas/")).map { film(ctx, it) }
        val doc = ctx.doc(ctx.site + "series/")
        val series = doc.select(".serie-card").mapNotNull { c ->
            val a = c.selectFirst(".seccontnom a[href]") ?: return@mapNotNull null
            val title = a.text().trim()
            val link = ctx.abs(a.attr("href"))
            // « Frisco King 1x02 »: the episode is kept in the link, so that each new one is a news of its own
            val episode = EPISODE.find(title)?.value ?: return@mapNotNull null
            SearchDownloads.remember("$link#$episode", ctx.source)
            card(title, "$link#$episode", Published.parse(c.selectFirst(".seccontfetam")?.text())).copy(pageUrl = link)
        }
        return films + series
    }

    private fun rows(ctx: Ctx, doc: Document): List<SearchHit> = doc.select(".table-archive tbody tr").mapNotNull { r ->
        val a = r.selectFirst("td:nth-child(1) a[href]") ?: return@mapNotNull null
        val title = a.text().trim().ifEmpty { return@mapNotNull null }
        card(title, ctx.abs(a.attr("href")), Published.parse(r.selectFirst("td:nth-child(3)")?.text()))
            .copy(size = size(r.selectFirst("td:nth-child(4)")?.text()))
    }

    private fun isSeries(link: String) = "/series/" in link

    /** The section says the quality (« /peliculas-hd/ », « /peliculas-4k/ »), which the name does not. */
    private fun film(ctx: Ctx, h: SearchHit): SearchHit {
        SearchDownloads.remember(h.link, ctx.source)
        val quality = SECTION.find(h.link)?.groupValues?.get(1)?.replace("-", "")?.uppercase()
        return if (quality == null || h.title.contains(quality, true)) h else h.copy(title = "${h.title} [$quality]")
    }

    private fun episodes(ctx: Ctx, doc: Document): List<SearchHit> = doc.select("table.series-eps-table tbody tr").mapNotNull { r ->
        val name = r.selectFirst(".ep-link")?.text()?.trim()?.ifEmpty { null } ?: return@mapNotNull null
        val link = torrent(ctx, r) ?: return@mapNotNull null
        val quality = r.selectFirst(".q-badge")?.text()?.trim().orEmpty()
        SearchDownloads.remember(link, ctx.source)
        card(if (quality.isEmpty()) name else "$name [$quality]", link).copy(pageUrl = doc.location())
    }

    /**
     * The .torrent the site's own button gives (« download_tt.php?u= », its address in base64):
     * read at once when it is a file of this site, else the button's link, which redirects to it.
     */
    private fun torrent(ctx: Ctx, e: Element): String? {
        val button = e.selectFirst("a[href*=download_tt.php]")?.attr("href")?.let(ctx::abs)?.toHttpUrlOrNull() ?: return null
        if (button.host != host(ctx.site)) return null
        val file = button.queryParameter("u")?.let { runCatching { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }.getOrNull() }?.toHttpUrlOrNull()
        return (file?.takeIf { it.host == button.host && it.scheme == button.scheme && it.encodedPath.endsWith(".torrent", true) } ?: button).toString()
    }

    override suspend fun resolveDownload(ctx: Ctx, url: String): String {
        if (url.endsWith(".torrent", true) || "download_tt.php" in url) return url
        val doc = ctx.doc(url.substringBefore('#'))
        val episode = url.substringAfter('#', "")
        val from = if (episode.isEmpty()) doc else doc.select("table.series-eps-table tbody tr")
            .firstOrNull { r -> EPISODE.find(r.selectFirst(".ep-link")?.text().orEmpty())?.value.equals(episode, true) }
        return from?.let { torrent(ctx, it) } ?: throw IllegalStateException(Texts.get("search.cardigann.noLink", name))
    }

    private fun size(s: String?): Long = s?.takeIf { it.any(Char::isDigit) }?.let(PublicSources::parseSize) ?: 0
    private val EPISODE = Regex("\\d{1,2}x\\d{1,3}(?:[-–]\\d{1,3})?", RegexOption.IGNORE_CASE)
    private val SECTION = Regex("/peliculas-([a-z0-9-]+)/")
}

/** RS-151: ePubLibre, books in Spanish (epub) made by its volunteers; the magnet is on each book's page. */
object EpubLibre : PublicSite() {
    override val id = "epublibre"
    override val name = "ePubLibre"
    override val description = Texts.get("search.tracker.desc.epublibre")
    override val links = listOf("https://www.epublibre.org/")
    override val language = "es-ES"

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val words = enc(query.plainText.trim().replace('/', ' ')).replace("+", "%20")
        // without words: its own page of news (« novedades »)
        val list = if (words.isEmpty()) "nuevo/novedades/sin/todos" else "nuevo/todos/sin/todos/$words/ajax"
        val doc = ctx.doc(ctx.site + "catalogo/index/${page * PAGE}/$list")
        return doc.select("a.popover-libro[href*=/libro/detalle/]").mapNotNull { a ->
            val title = (a.selectFirst("h1")?.text() ?: a.attr("title")).trim().ifEmpty { return@mapNotNull null }
            val author = a.selectFirst("h2")?.text()?.trim().orEmpty()
            val link = ctx.abs(a.attr("href"))
            SearchDownloads.remember(link, ctx.source)
            card(if (author.isEmpty()) "$title [epub]" else "$title - $author [epub]", link)
        }
    }

    override suspend fun resolveDownload(ctx: Ctx, url: String): String {
        if (url.startsWith("magnet:", true)) return url
        return ctx.doc(url).selectFirst("a[href^=magnet:]")?.attr("href")?.trim() ?: throw IllegalStateException(Texts.get("search.cardigann.noLink", name))
    }

    /** Books per page of its catalogue. */
    private const val PAGE = 18
}

/** RS-154: AniLibria (AniLiberty), anime dubbed in Russian, through its public JSON API. */
object Anilibria : PublicSite() {
    override val id = "anilibria"
    override val name = "AniLibria"
    override val description = Texts.get("search.tracker.desc.anilibria")
    override val links = listOf("https://aniliberty.top/")
    override val language = "ru-RU"

    override fun pager(ctx: Ctx, query: SearchQuery): SearchPager = walk(
        ctx, query, pages = 1,
        cards = {
            val root = json.parseToJsonElement(ctx.get(ctx.site + API + "app/search/releases?query=" + enc(query.plainText)))
            (root as? JsonArray).orEmpty().mapNotNull { r -> r.str("id")?.let { card(it, ctx.site + API + "anime/torrents/release/" + enc(it)) } }
        },
        open = { c -> torrents(ctx, json.parseToJsonElement(ctx.get(c.link)) as? JsonArray) },
    )

    /** The torrents lately added or completed. */
    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> =
        torrents(ctx, json.parseToJsonElement(ctx.get(ctx.site + API + "anime/torrents?limit=$RECENT&page=${page + 1}")).arr("data"))

    private fun torrents(ctx: Ctx, list: JsonArray?): List<SearchHit> = list.orEmpty().mapNotNull { t ->
        val label = t.str("label")?.trim()?.ifEmpty { null } ?: return@mapNotNull null
        val release = t.obj("release")
        // the label has the Latin name only: the Russian one is added, which the search may have used
        val russian = release.obj("name").str("main")?.trim().orEmpty()
        PublicSources.hit(
            name, if (russian.isEmpty() || label.contains(russian, true)) label else "$russian / $label", t.str("hash"), t.long("size"),
            t.int("seeders"), t.int("leechers"), link = t.str("magnet"),
            page = release.str("alias")?.let { ctx.site + "anime/releases/release/" + enc(it) }, published = Published.parse(t.str("updated_at") ?: t.str("created_at")),
        )
    }

    private const val API = "api/v1/"
    private const val RECENT = 50
}

/** RS-153: TamilMV, a forum of films in Tamil, Telugu, Hindi… One topic holds one magnet per version. */
object TamilMv : PublicSite() {
    override val id = "tamilmv"
    override val name = "TamilMV"
    override val description = Texts.get("search.tracker.desc.tamilmv")
    override val links = listOf("https://www.1tamilmv.ch/")
    override val language = "ta-IN"

    override fun pager(ctx: Ctx, query: SearchQuery): SearchPager = walk(
        ctx, query, pages = 50,
        cards = { p ->
            json.parseToJsonElement(ctx.get(ctx.site + "search/api/search.php?q=" + enc(query.plainText) + "&page=${p + 1}&per_page=20&sort=newest"))
                .arr("results").orEmpty().mapNotNull { r ->
                    val tid = r.long("tid").takeIf { it > 0 } ?: return@mapNotNull null
                    // the forum completes the address itself from the topic's number
                    card(html(r.str("title")), ctx.site + "index.php?/forums/topic/$tid-0/", Published.parse(r.str("date")))
                }
        },
        open = { c -> topic(ctx.doc(c.link), c) },
    )

    /** Topics already read for the news, by number: a topic is opened once, the newest first, a few at each pass. */
    private val read = object : LinkedHashMap<Long, List<SearchHit>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<SearchHit>>) = size > KEPT
    }

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        val topics = ctx.doc(ctx.site).select("a[href*=/forums/topic/]")
            .mapNotNull { a -> TOPIC.find(a.attr("href"))?.groupValues?.get(1)?.toLongOrNull()?.let { it to ctx.abs(a.attr("href")) } }
            .filter { host(it.second) == host(ctx.site) }.toMap()
        // the site's own releases come first on the page; the posts of its members, without magnets, at its end
        val newest = topics.keys.take(KEPT / 2).sortedDescending()
        for (tid in newest.filter { synchronized(read) { it !in read } }.take(OPENED * 2)) {
            val hits = topic(ctx.doc(topics.getValue(tid)), null)
            synchronized(read) { read[tid] = hits }
        }
        return newest.flatMap { synchronized(read) { read[it] }.orEmpty() }
    }

    private fun topic(doc: Document, card: SearchHit?): List<SearchHit> {
        val published = card?.published ?: Published.parse(doc.selectFirst("time[datetime]")?.attr("datetime"))
        return doc.select("a[href^=magnet:]").mapNotNull { a ->
            val link = a.attr("href").trim()
            val title = MagnetPageSource.dn(link)?.replace(PREFIX, "")?.trim()?.ifEmpty { null } ?: card?.title ?: return@mapNotNull null
            val magnet = fr.lillite.partage.core.Links.parseMagnet(link) ?: return@mapNotNull null
            val size = SIZE.find(link)?.groupValues?.get(1)?.toLongOrNull() ?: MagnetPageSource.sizeIn(title)
            SearchHit(
                title = title, size = size, link = link, network = fr.lillite.partage.core.NetworkId.BITTORRENT, origin = name, id = magnet.infoHash,
                pageUrl = doc.location(), published = published,
            )
        }
    }

    private const val KEPT = 60
    private val TOPIC = Regex("/forums/topic/(\\d+)-")
    private val PREFIX = Regex("^www\\.\\S*tamilmv\\.\\S+\\s*-\\s*", RegexOption.IGNORE_CASE)
    private val SIZE = Regex("[?&]xl=(\\d{1,18})(?:&|$)")
}

/**
 * RS-151: DonTorrent, films, series and documentaries in Spanish. Its search and its page of news
 * are read; its downloads ask the browser for a proof of work, an anti-robot check, which the app
 * never does (RS-166): the download says to open the page, where the user does it.
 */
object DonTorrent : PublicSite() {
    override val id = "dontorrent"
    override val name = "DonTorrent"
    override val description = Texts.get("search.tracker.desc.dontorrent")
    override val links = listOf("https://dontorrent.bargains/")
    override val language = "es-ES"

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (query.plainText.isBlank()) return news(ctx)
        val form = listOf("valor" to query.plainText, "Buscar" to "Buscar") + if (page > 0) listOf("p" to "${page + 1}") else emptyList()
        return Jsoup.parse(ctx.post(ctx.site + "buscar", form), ctx.site).select("li.search-result").mapNotNull { r ->
            val a = r.selectFirst("a.search-result-link[href]") ?: return@mapNotNull null
            entry(ctx, a, r.selectFirst(".search-result-format")?.text(), null)
        }
    }

    /** « 2027-01-01 Title (format) », one after the other; an episode is kept in the link, so that each is a news of its own. */
    private suspend fun news(ctx: Ctx): List<SearchHit> = ctx.doc(ctx.site + "ultimos").select("#ultimos_torrents a[href]").mapNotNull { a ->
        val format = a.nextElementSibling()?.takeIf { it.tagName() == "span" }?.text()?.takeIf { it.startsWith("(") }
        entry(ctx, a, format, a.previousElementSibling()?.takeIf { it.tagName() == "span" }?.text())
    }

    private fun entry(ctx: Ctx, a: Element, format: String?, date: String?): SearchHit? {
        val link = ctx.abs(a.attr("href"))
        if (!WORK.containsMatchIn(link) || host(link) != host(ctx.site)) return null
        val title = a.text().trim().trimEnd('.').trim().ifEmpty { return null }
        val f = format?.trim('(', ')', ' ').orEmpty()
        val full = if (f.isEmpty() || title.contains("[$f]", true)) title else "$title [$f]"
        val key = EPISODE.find(title)?.groupValues?.get(1)?.let { "$link#$it" } ?: link
        SearchDownloads.remember(key, ctx.source)
        return card(full, key, Published.parse(date)).copy(pageUrl = link)
    }

    override suspend fun resolveDownload(ctx: Ctx, url: String): String = throw IllegalStateException(Texts.get("search.tracker.error.dontorrent_page", name))

    private val WORK = Regex("/(pelicula|serie|documental)/\\d+")
    private val EPISODE = Regex(":\\s*(\\d{1,2}x\\d{1,3}\\S*)$")
}
