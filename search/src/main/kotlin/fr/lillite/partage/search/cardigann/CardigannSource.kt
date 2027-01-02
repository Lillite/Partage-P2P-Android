package fr.lillite.partage.search.cardigann

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NeedsSettings
import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.SitePolicy
import fr.lillite.partage.search.PublicSources
import fr.lillite.partage.search.SearchDownloads
import fr.lillite.partage.search.SignInPages
import fr.lillite.partage.search.SiteAccess
import fr.lillite.partage.search.cardigann.CardigannDefinition.Companion.list
import fr.lillite.partage.search.cardigann.CardigannDefinition.Companion.map
import fr.lillite.partage.search.cardigann.CardigannDefinition.Companion.str
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/**
 * Searches one site described by a Cardigann definition (the format of Prowlarr and Jackett).
 * Search only: the definition's login form is never filled in. A site that needs an account is
 * opened in the app's own page, where the user signs in; the cookies are then reused ([SiteAccess]).
 *
 * Further pages: definitions have no page concept, so the next page is reached by raising the
 * page number written in the address (".../search/x/1/" → "/2/", "page=1" → "page=2"). Sites
 * without one give their first page only.
 */
class CardigannSource(
    val definition: CardigannDefinition,
    config: Map<String, Any?> = emptyMap(),
    /** Mirror chosen by the user; the definition's first address otherwise. */
    siteLink: String? = null,
    private val client: OkHttpClient = Http.client,
) : PagedSearchSource, fr.lillite.partage.search.DownloadSource, fr.lillite.partage.core.RecentSource {
    private val def = definition
    override val name: String = def.name
    override val network = NetworkId.BITTORRENT

    /** The app allows HTTPS only on the Internet: a site listed in HTTP is reached in HTTPS. */
    val site: String = (siteLink ?: def.links.firstOrNull { it.startsWith("https://") } ?: def.links.firstOrNull() ?: error(Texts.get("search.cardigann.noAddress")))
        .let { if (it.startsWith("http://") && !LOCAL.containsMatchIn(it)) "https://" + it.removePrefix("http://") else it }
        .let { if (it.endsWith("/")) it else "$it/" }
    private val config: Map<String, Any?> = def.defaultConfig() + config + ("sitelink" to site)
    private val charset: Charset = runCatching { Charset.forName(def.encoding) }.getOrDefault(Charsets.UTF_8)

    /**
     * Sites with accounts (private, semi-private) are searched with care, so that the user is never
     * banned for overloading them: few pages, a pause of [CAREFUL_GAP_MS] at least between two
     * requests, at most [CAREFUL_BUDGET] requests per 10 minutes, a long pause after a « slow down »
     * answer (429, 503), and recent answers reused instead of asked again.
     */
    val careful: Boolean = def.type != "public"

    /** The hashes of a site with an account are never asked of the public trackers nor of the DHT. */
    override val countable = !careful
    override val liveEveryMillis = if (careful) fr.lillite.partage.core.LiveSearch.CAREFUL_MS else fr.lillite.partage.core.LiveSearch.PUBLIC_MS
    override val feedOrigin = if (careful) fr.lillite.partage.core.FeedOrigin.ACCOUNTS else fr.lillite.partage.core.FeedOrigin.SITES
    override val recentEveryMillis = if (careful) fr.lillite.partage.core.FeedRhythm.ACCOUNTS_MS else fr.lillite.partage.core.FeedRhythm.PUBLIC_MS

    /** The site's latest uploads: its search without words, as Prowlarr's RSS sync asks for them. */
    override suspend fun recent(): List<SearchHit> = fetch(SearchQuery.RECENT, 0)

    override fun pager(query: SearchQuery): SearchPager =
        NumberedPager(maxPages = if (careful) SitePolicy.CAREFUL_PAGES else MAX_PAGES) { page -> fetch(query, page) }

    // ---- requests ----

    /** Search parameters the site takes besides words (caps.modes: imdbid, tmdbid, season, ep…). */
    private val idParams: Set<String> by lazy {
        (map(def.caps["modes"]) ?: emptyMap()).values.flatMap { list(it).mapNotNull { p -> str(p)?.trim()?.lowercase() } }.toSet()
    }

    internal class Request(val url: String, val method: String, val form: List<Pair<String, String>>, val headers: Map<String, String>, val type: String, val noResults: String?)

    private fun baseScope(query: SearchQuery, page: Int): Template.Scope {
        val keywords = Filters.apply(query.plainText, filters(def.search["keywordsfilters"])) ?: query.plainText
        val vars = HashMap<String, Any?>()
        for ((k, v) in config) vars[".Config.$k"] = when (v) { is List<*> -> v.map { str(it) }; else -> str(v) }
        vars[".Keywords"] = keywords
        vars[".Query.Keywords"] = keywords
        vars[".Query.Q"] = keywords
        vars[".Query.Type"] = "search"
        vars[".Query.Page"] = (page + 1).toString()
        vars[".Query.Limit"] = PAGE_GUESS.toString()
        vars[".Query.Offset"] = (page * PAGE_GUESS).toString()
        vars[".Categories"] = siteCategories(query.category)
        // Identifiers of the work (media databases), only where the site says it takes them.
        val modes = idParams
        val ids = query.ids
        fun put(param: String, key: String, value: Any?) { if (value != null && param in modes) vars[key] = value.toString() }
        put("imdbid", ".Query.IMDBID", ids.imdb)
        put("imdbid", ".Query.IMDBIDShort", ids.imdb?.removePrefix("tt"))
        put("tmdbid", ".Query.TMDBID", ids.tmdb)
        put("tvdbid", ".Query.TVDBID", ids.tvdb)
        put("tvmazeid", ".Query.TVMazeID", ids.tvmaze)
        put("traktid", ".Query.TraktID", ids.trakt)
        put("doubanid", ".Query.DoubanID", ids.douban)
        put("year", ".Query.Year", ids.year)
        if (query.season > 0 && "season" in modes) vars[".Query.Season"] = query.season.toString()
        if (query.episode > 0 && "ep" in modes) vars[".Query.Ep"] = query.episode.toString()
        if (!ids.isEmpty || query.season > 0) vars[".Query.Type"] = if (query.season > 0 || ids.tvdb != null || ids.tvmaze != null) "tvsearch" else "movie"
        vars[".True"] = "True"
        vars[".False"] = ""
        java.time.LocalDate.now().let { vars[".Today.Year"] = it.year.toString(); vars[".Today.Month"] = it.monthValue.toString(); vars[".Today.Day"] = it.dayOfMonth.toString() }
        return Template.Scope(vars)
    }

    /** The requests of one result page, in the definition's order. */
    internal fun requests(query: SearchQuery, page: Int): List<Request> {
        val scope = baseScope(query, page)
        val search = def.search
        val cats = siteCategories(query.category)
        val paths = list(search["paths"]).mapNotNull { map(it) }.ifEmpty { listOfNotNull(str(search["path"])?.let { mapOf("path" to it) }) }
            .filter { p ->
                val only = list(p["categories"]).mapNotNull { str(it) }
                only.isEmpty() || cats.isEmpty() || only.any { it in cats }
            }
        val usesPage = (search.toString()).let { it.contains(".Query.Page") || it.contains(".Query.Offset") }
        val rule = PAGE_RULES[def.id]
        val headers = map(search["headers"]).orEmpty().mapValues { (_, v) -> Template.render(str(list(v).firstOrNull()), scope) }
        val out = ArrayList<Request>()
        for (p in paths) {
            val rendered = Template.render(str(p["path"]), scope) { URLEncoder.encode(it, "UTF-8") }
            var url = resolve(site, rendered) ?: continue
            val inputs = LinkedHashMap<String, String>()
            if (str(p["inheritinputs"])?.equals("false", true) != true) {
                map(search["inputs"]).orEmpty().forEach { (k, v) -> inputs[k] = Template.render(str(v), scope) }
            }
            map(p["inputs"]).orEmpty().forEach { (k, v) -> inputs[k] = Template.render(str(v), scope) }
            val allowEmpty = str(search["allowEmptyInputs"]) == "True"
            var raw = inputs.remove("\$raw").orEmpty()
            var form = inputs.entries.filter { allowEmpty || it.value.isNotEmpty() }.map { it.key to it.value }
            if (page > 0 && !usesPage && rule != null) {
                // Sites whose next pages are known: one request per page, from the first path.
                if (out.isNotEmpty()) break
                url = rule(url, page) ?: break
            } else if (page > 0 && !usesPage) {
                val bumped = nextPage(url, form, raw, page * paths.size, query) ?: continue
                url = bumped.first; form = bumped.second; raw = bumped.third
            }
            val method = Template.render(str(p["method"]) ?: str(search["method"]) ?: "get", scope).lowercase()
            val response = map(p["response"]) ?: map(search["response"])
            val type = str(response?.get("type"))?.lowercase() ?: "html"
            if (method != "post") {
                val q = buildString {
                    form.forEach { (k, v) -> if (isNotEmpty()) append('&'); append(enc(k)).append('=').append(enc(v)) }
                    if (raw.isNotEmpty()) { if (isNotEmpty()) append('&'); append(raw) }
                }
                if (q.isNotEmpty()) url += (if (url.contains('?')) "&" else "?") + q
                form = emptyList()
            }
            out += Request(url, method, form, headers, type, str(response?.get("noResultsMessage")))
        }
        return out.distinctBy { Triple(it.url, it.method, it.form) }
    }

    private fun enc(s: String) = URLEncoder.encode(s, charset.name())

    /**
     * Raises the page number written in the address or in the inputs by [step]. Null when there
     * is none (the site then has no further pages for us).
     */
    private fun nextPage(url: String, form: List<Pair<String, String>>, raw: String, step: Int, query: SearchQuery): Triple<String, List<Pair<String, String>>, String>? {
        val idx = form.indexOfFirst { it.first.lowercase() in PAGE_KEYS && it.second.toIntOrNull() != null }
        if (idx >= 0) {
            val f = form.toMutableList()
            f[idx] = f[idx].first to (f[idx].second.toInt() + step).toString()
            return Triple(url, f, raw)
        }
        val u = url.toHttpUrlOrNull() ?: return null
        val name = u.queryParameterNames.firstOrNull { it.lowercase() in PAGE_KEYS && u.queryParameter(it)?.toIntOrNull() != null }
        if (name != null) return Triple(u.newBuilder().setQueryParameter(name, (u.queryParameter(name)!!.toInt() + step).toString()).build().toString(), form, raw)
        // A page number as the last part of the path, after the words searched: ".../search/abc/1/" or "-1.html".
        val words = URLEncoder.encode(query.plainText.trim().split(Regex("\\s+")).first(), "UTF-8").lowercase()
        if (!url.lowercase().contains(words)) return null
        val m = LAST_NUMBER.find(url.substringBefore('?')) ?: return null
        val n = m.groupValues[2].toIntOrNull()?.takeIf { it in 0..1000 } ?: return null
        val path = url.substringBefore('?')
        val next = path.substring(0, m.range.first) + m.groupValues[1] + (n + step) + m.groupValues[3] + path.substring(m.range.last + 1)
        return Triple(next + url.substring(path.length), form, raw)
    }

    // ---- fetching ----

    private suspend fun fetch(query: SearchQuery, page: Int): List<SearchHit> {
        val missing = def.requiredFields.filter { str(config[it]).isNullOrBlank() }
        if (missing.isNotEmpty())
            throw NeedsSettings(def.id, Texts.get("search.cardigann.enter", def.name, missing.joinToString(", ")))
        if (def.needsSession && SiteAccess.pass(host(site)) == null) {
            val login = map(def.login)?.let { str(it["path"]) }?.let { resolve(site, Template.render(it, baseScope(query, 0))) } ?: site
            throw NeedsVerification(login, Texts.get("search.cardigann.needsAccount", def.name))
        }
        val out = ArrayList<SearchHit>()
        for (r in requests(query, page)) {
            val key = def.id + "\u0000" + r.method + r.url + r.form
            SitePolicy.cached(key)?.let { out += it; continue }
            val fetched = SitePolicy.exclusive(def.id, careful) {
                // Another request may have answered the same thing while this one waited its turn.
                SitePolicy.cached(key)?.let { return@exclusive null }
                pace()
                try {
                    Http.fetch(client, r.url, r.method, r.form, r.headers, charset).also { SitePolicy.succeeded(def.id) }
                } catch (e: java.io.IOException) {
                    SitePolicy.failed(def.id, careful, e)
                    throw e
                }
            }
            if (fetched == null) { out += SitePolicy.cached(key).orEmpty(); continue }
            val (body, finalUrl) = fetched
            if (def.login != null && SignInPages.sentThere(r.url, finalUrl, loginPath, body)) accessLost(finalUrl)
            val hits = try {
                parse(body, finalUrl, r.type, r.noResults, query)
            } catch (e: IllegalStateException) {
                if (def.login != null && SignInPages.isForm(body)) accessLost(finalUrl)
                throw e
            }
            if (hits.isEmpty() && careful) checkRefused(body, finalUrl, r)
            SitePolicy.remember(key, hits)
            out += hits
        }
        return out
    }

    /** The address of the sign-in, or of the check of the key; null when the definition makes it up at each request. */
    internal val loginPath: String? = map(def.login)?.let { str(it["path"]) }?.takeIf { !it.contains("{{") }

    /** The site asks to sign in: a session that is over is forgotten; a key is to be looked at in the site's settings. */
    private fun accessLost(finalUrl: String): Nothing {
        if (!def.needsSession) throw NeedsSettings(def.id, Texts.get("search.cardigann.keyRefused", def.name))
        SiteAccess.forget(host(site))
        throw NeedsVerification(finalUrl, Texts.get("search.tracker.error.expired", def.name))
    }

    /** No result from a site with an account: « nothing found », or a refusal said with a code 200. */
    private fun checkRefused(body: String, finalUrl: String, r: Request) {
        if (def.login != null && SignInPages.isForm(body)) accessLost(finalUrl)
        if (r.type == "html" || !SignInPages.samePath(r.url, loginPath)) return
        // the answers to the check of the key are those of the search: what the definition says of a refusal holds here
        val page = Jsoup.parse(body)
        list(map(def.login)?.get("error")).mapNotNull { map(it) }.forEach { refusal(it, page) }
    }

    /** The error [e] of the definition's sign-in, thrown when [page] shows it. */
    private fun refusal(e: Map<String, Any?>, page: Document) {
        val sel = str(e["selector"])?.takeIf { it.contains(":contains(") && !it.contains(":not(") } ?: return
        if (runCatching { page.selectFirst(css(sel)) }.getOrNull() == null) return
        if (!def.needsSession && KEY_WORDS.containsMatchIn(sel)) throw NeedsSettings(def.id, Texts.get("search.cardigann.keyRefused", def.name))
        val said = map(e["message"])?.let { str(it["text"]) }?.let { Template.render(it, baseScope(SearchQuery(""), 0)) } ?: page.text()
        throw IllegalStateException("${def.name} : ${withoutSecrets(said).take(200)}")
    }

    /** What a site answers, fit to be shown: a key it repeats is taken out. */
    private fun withoutSecrets(text: String): String = def.settings
        .filter { str(it["type"]) in setOf("text", "password") }
        .mapNotNull { s -> str(s["name"])?.let { str(config[it]) }?.takeIf { it.length >= 4 } }
        .fold(text) { t, secret -> t.replace(secret, "***") }

    /** The definition's pause between two requests to the same site, and the care rules ([SitePolicy]). */
    private suspend fun pace() = SitePolicy.pace(def.id, def.name, careful, (def.requestDelay * 1000).toLong())

    // ---- parsing ----

    internal fun parse(body0: String, pageUrl: String, type: String, noResults: String?, query: SearchQuery): List<SearchHit> {
        val scope0 = baseScope(query, 0)
        val body = Filters.apply(body0, filters(def.search["preprocessingfilters"], scope0)) ?: body0
        if (noResults != null && body.trim() == noResults.trim()) return emptyList()
        val rowsSpec = map(def.search["rows"]) ?: error(Texts.get("search.cardigann.noRows"))
        val fields = map(def.search["fields"]).orEmpty()
        val results = ArrayList<Map<String, String?>>()
        when (type) {
            "json" -> {
                val root = runCatching { json.parseToJsonElement(body) }.getOrElse { throw IllegalStateException(Texts.get("search.cardigann.unreadable", def.name)) }
                for (row in jsonRows(root, rowsSpec)) results += fields(fields, scope0) { spec -> jsonValue(row, spec) }
            }
            else -> {
                val doc = if (type == "xml") Jsoup.parse(body, pageUrl, Parser.xmlParser()) else Jsoup.parse(body, pageUrl)
                checkErrors(doc, scope0)
                for (row in htmlRows(doc, rowsSpec, scope0)) results += fields(fields, scope0) { spec -> htmlValue(row, spec) }
            }
        }
        val andMatch = list(rowsSpec["filters"]).mapNotNull { map(it) }.firstOrNull { str(it["name"]) == "andmatch" }
        val keywords = Template.str(scope0[".Keywords"])
        return results.mapNotNull { r ->
            val title = r["title"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (andMatch != null && !Filters.andMatch(title, keywords, str(list(andMatch["args"]).firstOrNull())?.toIntOrNull())) return@mapNotNull null
            if (query.category != Category.ALL && !fits(r["category"], query.category)) return@mapNotNull null
            toHit(r, title, pageUrl)
        }
    }

    /**
     * A half-open site that only ever gives hashes (its definition has no .torrent nor magnet): they are
     * all there is to download with, without any tracker added. Never a private site.
     */
    private val hashOnly: Boolean = def.type == "semi-private" && (
        map(def.download)?.get("infohash") != null ||
            map(def.search["fields"]).orEmpty().keys.map { it.substringBefore('|') }.let { "infohash" in it && "download" !in it && "magnet" !in it }
        )

    /** What to download a row without a magnet with: a public site's hash, else the .torrent it gives; null when there is nothing. */
    private fun linkOf(download: String?, hash: String?, details: String?, title: String, pageUrl: String): String? {
        val file = download?.let { if (it.startsWith("magnet:", true)) it else resolve(pageUrl, it) }
        if (file?.startsWith("magnet:", true) == true) return file
        return hash?.takeIf { !careful }?.let { PublicSources.magnet(it, title) }
            ?: file?.also { if (def.download != null || careful) SearchDownloads.remember(it, this) }
            ?: hash?.takeIf { hashOnly }?.let { PublicSources.bareMagnet(it, title) }
            // nothing to download with: its page, which says so when it is asked for
            ?: details?.takeIf { hash != null && it.startsWith("http") }?.also { SearchDownloads.remember(it, this) }
    }

    internal fun toHit(r: Map<String, String?>, title: String, pageUrl: String): SearchHit? {
        val details = r["details"]?.let { resolve(pageUrl, it) }
        val magnet = r["magnet"]?.trim()?.takeIf { it.startsWith("magnet:", true) }
        val hash = r["infohash"]?.trim()?.let { Links.btih(it) }
            ?: magnet?.let { (Links.parse(it) as? ParsedLink.Magnet)?.infoHash }
        val link = magnet ?: linkOf(r["download"]?.trim()?.takeIf { it.isNotEmpty() }, hash?.hex, details, title, pageUrl) ?: return null
        if (careful) PrivateTrackers.keepClosed(link)
        val seeders = number(r["seeders"])
        val leechers = number(r["leechers"])
        return SearchHit(
            title = title,
            size = PublicSources.parseSize(r["size"]?.replace(",", "")?.takeIf { it.any(Char::isDigit) } ?: r["size"]),
            link = link,
            network = NetworkId.BITTORRENT,
            origin = name,
            id = hash,
            closed = careful && !hashOnly,
            sources = seeders + leechers,
            completeSources = seeders,
            pageUrl = details?.takeIf { it.startsWith("http") },
            // The « date » field after its filters; dateparse/timeago leave the site's text, read here.
            published = fr.lillite.partage.core.search.Published.parse(r["date"]),
        )
    }

    private fun number(s: String?): Int = s?.replace(Regex("[^0-9]"), "")?.take(9)?.toIntOrNull() ?: 0

    /** Runs the definition's fields in order; each may read the earlier ones through .Result.*. */
    private fun fields(fields: Map<String, Any?>, scope0: Template.Scope, read: (Map<String, Any?>) -> String?): Map<String, String?> {
        val out = LinkedHashMap<String, String?>()
        val vars = HashMap<String, Any?>()
        val scope = scope0.with(vars)
        for ((key, raw) in fields) {
            val name = key.substringBefore('|')
            val append = key.substringAfter('|', "").contains("append") && !key.contains("noappend")
            val spec: Map<String, Any?> = map(raw) ?: mapOf("selector" to str(raw))
            val optional = str(spec["optional"]) == "True" || spec.containsKey("default")
            var value: String? = try {
                if (spec.containsKey("text")) Template.render(str(spec["text"]), scope)
                else read(renderSpec(spec, scope))
            } catch (e: Exception) { null }
            if (value == null && spec.containsKey("default")) value = Template.render(str(spec["default"]), scope)
            if (value == null && !optional && name in REQUIRED) return emptyMap()
            if (value != null) value = runCatching { Filters.apply(value, filters(spec["filters"], scope)) }.getOrDefault(value)
            if (append && out[name] != null) value = out[name] + value.orEmpty()
            out[name] = value
            vars[".Result.$name"] = value
        }
        return out
    }

    private fun renderSpec(spec: Map<String, Any?>, scope: Template.Scope): Map<String, Any?> =
        spec + ("selector" to Template.render(str(spec["selector"]).orEmpty(), scope))

    private fun filters(v: Any?, scope: Template.Scope? = null): List<Filters.Filter> = list(v).mapNotNull { f ->
        val m = map(f) ?: return@mapNotNull null
        val args = list(m["args"]).map { a -> str(a).orEmpty().let { if (scope != null) Template.render(it, scope) else it } }
        Filters.Filter(str(m["name"]) ?: return@mapNotNull null, args)
    }

    // ---- downloads ----

    /**
     * The real link of a result whose download address is a details page: the definition's
     * download selectors are tried in order on that page. Returns a magnet or a .torrent address.
     */
    override suspend fun resolveDownload(url: String): String {
        val block = def.download ?: return url
        val selectors = list(block["selectors"]).mapNotNull { map(it) }
        if (selectors.isEmpty() && block["infohash"] == null) return url
        pace()
        val (body, finalUrl) = Http.fetch(client, url, charset = charset)
        val doc = Jsoup.parse(body, finalUrl)
        val scope = baseScope(SearchQuery(def.name), 0)
        for (s in selectors) {
            val spec = renderSpec(s, scope)
            val v = htmlValue(doc, spec)?.let { Filters.apply(it, filters(s["filters"], scope)) }?.trim()
            if (!v.isNullOrEmpty()) return resolve(finalUrl, v) ?: continue
        }
        // Infohash on the page (some definitions give it instead of a link).
        map(block["infohash"])?.let { ih ->
            val hash = map(ih["hash"])?.let { htmlValue(doc, renderSpec(it, scope)) }?.let { Links.btih(it.trim()) }
            val title = map(ih["title"])?.let { htmlValue(doc, renderSpec(it, scope)) } ?: def.name
            if (hash != null && (!careful || hashOnly)) return if (careful) PublicSources.bareMagnet(hash.hex, title) else PublicSources.magnet(hash.hex, title)
        }
        throw IllegalStateException(Texts.get("search.cardigann.noLink", def.name))
    }

    // ---- HTML ----

    private fun checkErrors(doc: Document, scope: Template.Scope) {
        // Torznab says a refused key (and any other error) in place of the results, with a code 200
        doc.children().firstOrNull()?.takeIf { it.normalName() == "error" && it.hasAttr("code") }?.let { e ->
            throw IllegalStateException("${def.name} : ${withoutSecrets(e.attr("description").ifBlank { "Torznab ${e.attr("code")}" }).take(200)}")
        }
        for (e in list(def.search["error"]).mapNotNull { map(it) }) {
            val sel = str(e["selector"]) ?: continue
            val hit = runCatching { doc.selectFirst(css(sel)) }.getOrNull() ?: continue
            val msg = map(e["message"])?.let { m ->
                str(m["text"])?.let { Template.render(it, scope) } ?: str(m["selector"])?.let { doc.selectFirst(css(it))?.text() }
            } ?: hit.text()
            throw IllegalStateException("${def.name} : ${withoutSecrets(msg).take(200)}")
        }
    }

    private fun htmlRows(doc: Document, spec: Map<String, Any?>, scope: Template.Scope): List<Element> {
        val sel = Template.render(str(spec["selector"]) ?: return emptyList(), scope)
        val rows = doc.select(css(sel)).toMutableList()
        str(spec["remove"])?.let { r -> rows.forEach { it.select(css(r)).remove() } }
        val after = str(spec["after"])?.toIntOrNull() ?: 0
        if (after <= 0) return rows
        // Rows spread over several <tr>: the next ones are merged into the first.
        return rows.map { first ->
            val row = first.clone()
            var sib = first.nextElementSibling()
            repeat(after) { sib?.let { s -> s.children().forEach { row.appendChild(it.clone()) }; sib = s.nextElementSibling() } }
            row
        }
    }

    private fun htmlValue(row: Element, spec: Map<String, Any?>): String? {
        val sel = str(spec["selector"]).orEmpty().trim()
        var el: Element = if (sel.isEmpty() || sel == ":root") row else row.selectFirst(css(sel)) ?: return null
        str(spec["remove"])?.let { r -> el = el.clone().also { it.select(css(r)).remove() } }
        map(spec["case"])?.let { cases ->
            for ((s, v) in cases) {
                if (s == "*" || runCatching { el.`is`(css(s)) || el.selectFirst(css(s)) != null }.getOrDefault(false)) return str(v)
            }
            return null
        }
        val attr = str(spec["attribute"])
        return if (attr != null) el.attr(attr).takeIf { el.hasAttr(attr) } else el.text().trim()
    }

    // ---- JSON ----

    private class JsonRow(val node: JsonElement, val parent: JsonElement?)

    private fun jsonRows(root: JsonElement, spec: Map<String, Any?>): List<JsonRow> {
        val sel = str(spec["selector"]).orEmpty()
        // "x.*": every value of the object x (APIs that key their results by id).
        val each = sel == "*" || sel.endsWith(".*")
        val base = path(root, if (each) sel.removeSuffix("*").removeSuffix(".") else sel) ?: return emptyList()
        val rows = when {
            each && base is JsonObject -> base.values.toList()
            base is JsonArray -> base.toList()
            base is JsonObject -> listOf(base)
            else -> emptyList()
        }
        val attr = str(spec["attribute"]) ?: return rows.map { JsonRow(it, null) }
        return rows.flatMap { r ->
            when (val sub = path(r, attr)) {
                is JsonArray -> if (str(spec["multiple"]) == "True") sub.map { JsonRow(it, r) } else sub.take(1).map { JsonRow(it, r) }
                is JsonObject -> listOf(JsonRow(sub, r))
                else -> emptyList()
            }
        }
    }

    private fun jsonValue(row: JsonRow, spec: Map<String, Any?>): String? {
        val sel = str(spec["selector"]).orEmpty()
        val node = if (sel.startsWith("..")) row.parent?.let { path(it, sel.removePrefix("..")) } else path(row.node, sel)
        val v = when (node) {
            null, JsonNull -> return null
            is JsonPrimitive -> node.content
            is JsonArray -> node.joinToString(",") { (it as? JsonPrimitive)?.content ?: it.toString() }
            is JsonObject -> node.toString()
        }
        map(spec["case"])?.let { cases -> return (cases[v] ?: cases["*"])?.let { str(it) } }
        return v
    }

    private fun path(root: JsonElement, p: String): JsonElement? {
        var cur: JsonElement? = root
        for (part in p.removePrefix("$").replace(BRACKET, ".$1").split('.').filter { it.isNotEmpty() && it != ":root" }) {
            cur = when (val c = cur) {
                is JsonObject -> c[part]
                is JsonArray -> part.toIntOrNull()?.let { c.getOrNull(it) }
                else -> null
            } ?: return null
        }
        return cur
    }

    // ---- categories ----

    /** Site category ids whose Newznab category fits [c]; empty = every category. */
    fun siteCategories(c: Category): List<String> =
        if (c == Category.ALL) emptyList() else def.categoryMap.filter { fitsNewznab(it.second, c) }.map { it.first }.distinct()

    private fun fits(siteCat: String?, c: Category): Boolean {
        val id = siteCat?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val cats = def.categoryMap.filter { it.first.equals(id, true) }.map { it.second }
        if (cats.isEmpty()) return true // unknown category: keep it
        return cats.any { fitsNewznab(it, c) }
    }

    companion object {
        /** An error of the definition that is about the key, not about the site. */
        private val KEY_WORDS = Regex("key|token|passkey|unauth|login", RegexOption.IGNORE_CASE)
        const val MAX_PAGES = 200
        private const val PAGE_GUESS = 100
        private val PAGE_KEYS = setOf("page", "p", "pg", "pagina", "seite", "paged", "pn", "pageno", "page_num", "pagenum")
        private val LAST_NUMBER = Regex("([/_-])([0-9]{1,4})(/?|\\.html?)$")
        private val REQUIRED = setOf("title")
        /** Addresses kept in HTTP: this device, and I2P (its own encryption). */
        private val LOCAL = Regex("^http://(localhost|127\\.0\\.0\\.1|[^/]+\\.i2p)([:/]|$)")

        private fun withParam(url: String, key: String, value: Int): String? =
            url.toHttpUrlOrNull()?.newBuilder()?.setQueryParameter(key, value.toString())?.build()?.toString()

        /** Next pages of sites whose definition has none (page 0 = the definition's own request). */
        private val PAGE_RULES: Map<String, (String, Int) -> String?> = mapOf(
            "nyaasi" to { u, p -> withParam(u, "p", p + 1) },
            "sukebeinyaasi" to { u, p -> withParam(u, "p", p + 1) },
            "tokyotosho" to { u, p -> withParam(u, "page", p + 1) },
            "rutor" to { u, p -> u.replaceFirst(Regex("/search/0/"), "/search/$p/").takeIf { it != u } },
            "dmhy" to { u, p -> if (u.substringBefore('?').endsWith("/topics/list")) u.replaceFirst("/topics/list", "/topics/list/page/${p + 1}") else null },
            "rutracker-org" to { u, p -> withParam(u, "start", p * 50) },
            "audiobookbay" to { u, p -> u.substringBefore('?').trimEnd('/') + "/page/${p + 2}/" },
            "fitgirl" to { u, p -> u.substringBefore('?').trimEnd('/') + "/page/${p + 1}/" },
            "dodi" to { u, p -> u.substringBefore('?').trimEnd('/') + "/page/${p + 1}/" },
            "acgrip" to { u, p -> if (u.substringBefore('?').count { it == '/' } == 3) u.substringBefore('?').trimEnd('/') + "/page/${p + 1}" + u.substring(u.substringBefore('?').length) else null },
        )
        private val lastRequest = ConcurrentHashMap<String, Long>()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        private val BRACKET = Regex("\\[([0-9]+)]")
        private val QUOTED = Regex(":(contains|containsOwn|matches|matchesOwn)\\((['\"])(.*?)\\2\\)")

        /** AngleSharp (Jackett, Prowlarr) takes quoted text in :contains(); jsoup takes it bare. */
        fun css(sel: String): String = if (sel.contains(":contains") || sel.contains(":matches")) QUOTED.replace(sel) {
            val (kind, text) = it.groupValues[1] to it.groupValues[3]
            // jsoup reads a quote or a parenthesis in bare text as a marker: such text becomes a regex
            if (kind.startsWith("contains") && text.any { ch -> ch in "'\"()" })
                ":" + kind.replace("contains", "matches") + "(" + text.map { ch -> if (ch.isLetterOrDigit() || ch == ' ') ch.toString() else "." }.joinToString("") + ")"
            else ":" + kind + "(" + text + ")"
        } else sel

        fun host(url: String): String = url.toHttpUrlOrNull()?.host ?: url

        fun resolve(base: String, ref: String): String? {
            val r = ref.trim()
            if (r.isEmpty()) return null
            if (r.startsWith("magnet:", true)) return r
            return runCatching { java.net.URI(base).resolve(r.replace(" ", "%20")).toString() }.getOrNull()
                ?: base.toHttpUrlOrNull()?.resolve(r)?.toString()
        }

        /** Newznab names ("Movies/HD", "TV/Anime", "Audio/Lossless"…) against our categories. */
        fun fitsNewznab(n: String, c: Category): Boolean {
            val top = n.substringBefore('/').trim().lowercase()
            val sub = n.substringAfter('/', "").lowercase()
            return when (c) {
                Category.ALL -> true
                Category.VIDEO -> top in setOf("movies", "tv") || (top == "xxx" && sub != "imageset")
                Category.AUDIO -> top == "audio" && sub != "audiobook" || sub == "audiobook"
                Category.PROGRAM -> top in setOf("pc", "console")
                Category.DOCUMENT -> top == "books"
                Category.IMAGE -> sub == "imageset" || sub == "pics"
                Category.ARCHIVE -> top == "other"
            }
        }
    }
}
