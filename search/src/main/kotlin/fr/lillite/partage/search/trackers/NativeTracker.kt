package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.NeedsSettings
import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchPager
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.DownloadSource
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.SearchDownloads
import fr.lillite.partage.search.SiteAccess
import fr.lillite.partage.search.SiteInfo
import fr.lillite.partage.search.SitePolicy
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.URLEncoder

/**
 * A private tracker that Prowlarr reads with its own code rather than a definition file (an API
 * of its own, JSON-RPC, or pages Cardigann cannot describe). Ported from Prowlarr (GPL-3.0, like
 * this app) to the app's rules: the user signs in on the site in the app's page (cookies kept,
 * password never asked) or types the key the site gives in its profile; searches follow
 * [SitePolicy] so the user is never banned and the site never overloaded.
 */
abstract class NativeTracker : SiteInfo {
    abstract override val id: String
    abstract override val name: String
    abstract override val description: String
    abstract override val links: List<String>
    override val type: String = "private"
    override val language: String = "en-US"

    /** Settings the user may fill (key fields first). Same shape as a definition's settings. */
    open val settings: List<Map<String, Any?>> = emptyList()
    override val userSettings: List<Map<String, Any?>> get() = settings
    override val requiredFields: List<String> get() = settings.filter { it["required"] == true }.mapNotNull { it["name"] as? String }
    /** True when the site is searched with the user's session (cookies from the app's page). */
    override val needsSession: Boolean = true
    /** Where the user signs in, relative to the site. */
    open val loginPath: String = "login.php"
    /** The site's own minimum pause between two requests (Prowlarr's RateLimit). */
    open val delayMs: Long = 0
    /** False for sites that only give one page of results. */
    open val pageable: Boolean = true
    /** False for a site without a list of its latest uploads: never offered as a feed. */
    open val news: Boolean = true
    /** True when only the user can download, on the site's page: never offered to the automatic rules. */
    open val byHand: Boolean = false
    override fun defaultConfig(): Map<String, Any?> = settings.associate { (it["name"] as String) to it["default"] }

    /** One page of results; an empty list ends the search. */
    abstract suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit>

    /** The walk through the results of a site whose pages of results are not its own pages; null = [search], page by page. */
    open fun pager(ctx: Ctx, query: SearchQuery): SearchPager? = null

    /** Headers the site wants on the .torrent download (an API key…). */
    open fun downloadHeaders(ctx: Ctx, url: String): Map<String, String> = emptyMap()

    /** For sites whose results give a details page: the .torrent (or magnet) address found there. */
    open suspend fun resolveDownload(ctx: Ctx, url: String): String = url

    /** What a search needs, given to [search]: the site, the user's settings, HTTP with the rules. */
    class Ctx(val tracker: NativeTracker, val site: String, val config: Map<String, String>, val client: OkHttpClient, val source: DownloadSource) {
        fun cfg(name: String): String = config[name].orEmpty()
        fun flag(name: String): Boolean = config[name].equals("true", true)

        /** A request to the site: cached, paced and counted by [SitePolicy]; returns the body. */
        suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String = request(url, "GET", emptyList(), headers)
        suspend fun post(url: String, form: List<Pair<String, String>>, headers: Map<String, String> = emptyMap()): String = request(url, "POST", form, headers)
        suspend fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): String =
            request(url, "JSON", listOf("" to json), headers)

        private suspend fun request(url: String, method: String, form: List<Pair<String, String>>, headers: Map<String, String>): String {
            val careful = tracker.type != "public"
            // One request at a time per site with an account (search, live feed and RSS included).
            val (body, finalUrl) = SitePolicy.exclusive(tracker.id, careful) {
                SitePolicy.pace(tracker.id, tracker.name, careful, tracker.delayMs)
                try {
                    (if (method == "JSON") Http.postJsonWith(client, url, form.single().second, headers) to url
                    else Http.fetch(client, url, method, form, headers)).also { SitePolicy.succeeded(tracker.id) }
                } catch (e: java.io.IOException) {
                    SitePolicy.failed(tracker.id, careful, e)
                    if (tracker.needsSession && (e.message.orEmpty().startsWith("HTTP 401") || e.message.orEmpty().startsWith("HTTP 403"))) sessionLost()
                    throw e
                }
            }
            if (tracker.needsSession && finalUrl != url && finalUrl.substringBefore('?').endsWith(tracker.loginPath.substringBefore('?'))) sessionLost()
            return body
        }

        private fun sessionLost(): Nothing {
            SiteAccess.forget(host(site))
            throw NeedsVerification(site + tracker.loginPath, Texts.get("search.tracker.error.expired", tracker.name))
        }

        /** A result whose .torrent needs the site again (cookies, key): remembered for the download. */
        fun hit(title: String, size: Long, download: String, details: String?, seeders: Int, leechers: Int): SearchHit {
            SearchDownloads.remember(download, source)
            return SearchHit(
                title = title.trim(), size = size, link = download, network = NetworkId.BITTORRENT, origin = tracker.name,
                sources = (seeders + leechers).coerceAtLeast(0), completeSources = seeders.coerceAtLeast(0), pageUrl = details,
            )
        }

        /** An HTML page of the site. */
        suspend fun doc(url: String, headers: Map<String, String> = emptyMap()): org.jsoup.nodes.Document =
            org.jsoup.Jsoup.parse(get(url, headers), url)

        fun abs(ref: String): String = site.toHttpUrlOrNull()?.resolve(ref.trim())?.toString() ?: ref
    }

    fun source(config: Map<String, String>, mirror: String? = null, client: OkHttpClient = Http.client): NativeSource =
        NativeSource(this, config, mirror, client)

    companion object {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        fun host(url: String) = url.toHttpUrlOrNull()?.host ?: url

        fun key(name: String, label: String, help: String = "") =
            mapOf("name" to name, "type" to "password", "label" to label, "required" to true, "help" to help)
        /** A required field that is not secret (user name). */
        fun need(name: String, label: String) = mapOf("name" to name, "type" to "text", "label" to label, "required" to true)
        fun text(name: String, label: String, default: String = "") = mapOf("name" to name, "type" to "text", "label" to label, "default" to default)
        fun check(name: String, label: String, default: Boolean = false) =
            mapOf("name" to name, "type" to "checkbox", "label" to label, "default" to if (default) "True" else "False")
        fun select(name: String, label: String, options: Map<String, String>, default: String) =
            mapOf("name" to name, "type" to "select", "label" to label, "options" to options, "default" to default)
        fun info(text: String) = mapOf("name" to "info", "type" to "info", "label" to "", "default" to text)

        /** Gazelle's freeleech tokens: spent only when the user says so. */
        val TOKENS = select(
            "usetoken", Texts.get("search.tracker.label.jetons_freeleech"),
            linkedMapOf(
                "0" to Texts.get("search.tracker.label.jamais"), "1" to Texts.get("search.tracker.label.si_possible"),
                "2" to Texts.get("search.tracker.label.obligatoire"),
            ),
            "0",
        )

        // ---- JSON helpers: APIs mix strings and numbers ----
        /** A field by name; APIs differ in case (PTP « Movies », Gazelle « groupName »). */
        fun JsonElement?.field(k: String): JsonElement? {
            val o = this as? JsonObject ?: return null
            return o[k] ?: o.entries.firstOrNull { it.key.equals(k, true) }?.value
        }
        fun JsonElement?.obj(k: String): JsonObject? = field(k) as? JsonObject
        fun JsonElement?.arr(k: String): JsonArray? = field(k) as? JsonArray
        fun JsonElement?.str(k: String): String? = when (val v = field(k)) {
            null, JsonNull -> null
            is JsonPrimitive -> v.contentOrNull
            else -> v.toString()
        }
        fun JsonElement?.long(k: String): Long = str(k)?.trim()?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() } ?: 0L
        fun JsonElement?.int(k: String): Int = long(k).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        fun JsonElement?.bool(k: String): Boolean = when (val v = field(k)) {
            is JsonPrimitive -> v.booleanOrNull ?: (v.contentOrNull == "1")
            else -> false
        }
        /** "1,234" → 1234; anything else → 0. */
        fun num(s: String?): Int = s?.replace(Regex("[^0-9]"), "")?.take(9)?.toIntOrNull() ?: 0
        fun bytes(s: String?): Long = fr.lillite.partage.search.PublicSources.parseSize(s?.replace(",", "")?.trim())
        fun org.jsoup.nodes.Element.cell(i: Int): String = children().getOrNull(i)?.text().orEmpty()

        fun html(s: String?): String = org.jsoup.parser.Parser.unescapeEntities(s.orEmpty(), false).trim()
    }
}

/** A [NativeTracker] as a search source, with the user's settings. */
class NativeSource(val tracker: NativeTracker, config: Map<String, String>, mirror: String?, private val client: OkHttpClient) :
    PagedSearchSource, DownloadSource, fr.lillite.partage.core.RecentSource {
    override val name = tracker.name
    override val network = NetworkId.BITTORRENT
    /** RS-151: a public site follows the rules of public sites, as with a definition. */
    private val careful = tracker.type != "public"
    override val liveEveryMillis = if (careful) fr.lillite.partage.core.LiveSearch.CAREFUL_MS else fr.lillite.partage.core.LiveSearch.PUBLIC_MS
    override val feedOrigin = if (careful) fr.lillite.partage.core.FeedOrigin.ACCOUNTS else fr.lillite.partage.core.FeedOrigin.SITES
    /** RS-165: a page of news is read every 30 minutes at most, public site or not. */
    override val recentEveryMillis = fr.lillite.partage.core.FeedRhythm.ACCOUNTS_MS
    /** The site's latest uploads: its search without words (Prowlarr's RSS sync). */
    override suspend fun recent(): List<SearchHit> = fetch(SearchQuery.RECENT, 0, recent = true)
    private val config = tracker.defaultConfig().mapValues { it.value?.toString().orEmpty() } + config
    val site: String = (mirror?.takeIf { m -> tracker.links.any { it.trimEnd('/') == m.trimEnd('/') } } ?: tracker.links.first())
        .let { if (it.endsWith("/")) it else "$it/" }
    private val ctx = NativeTracker.Ctx(tracker, site, this.config, client, this)

    override fun pager(query: SearchQuery): SearchPager {
        val own = if (query.plainText.isBlank()) null else tracker.pager(ctx, query)
        val most = if (careful) SitePolicy.CAREFUL_PAGES else fr.lillite.partage.search.cardigann.CardigannSource.MAX_PAGES
        return own ?: NumberedPager(maxPages = if (tracker.pageable) most else 1) { page -> fetch(query, page, recent = query.recent) }
    }

    private suspend fun fetch(query: SearchQuery, page: Int, recent: Boolean = false): List<SearchHit> {
        val missing = tracker.requiredFields.filter { config[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            val labels = tracker.settings.filter { it["name"] in missing }.map { it["label"].toString() }
            throw NeedsSettings(tracker.id, Texts.get("search.tracker.error.enter", tracker.name, labels.joinToString(", ")))
        }
        if (tracker.needsSession && SiteAccess.pass(NativeTracker.host(site)) == null)
            throw NeedsVerification(site + tracker.loginPath, Texts.get("search.tracker.error.demande_un_compte_ouvrez_le_site_et_con_84bf", tracker.name))
        if (query.plainText.isBlank() && !recent) return emptyList()
        val key = "${tracker.id}\u0000${query.plainText}\u0000${query.category}\u0000${query.season}x${query.episode}\u0000$page\u0000${config.hashCode()}"
        SitePolicy.cached(key)?.let { return it }
        // the live feed and an RSS check may ask the same thing together: the second one takes the first one's answer
        return answering.getOrPut(tracker.id) { kotlinx.coroutines.sync.Mutex() }.withLock {
            SitePolicy.cached(key) ?: tracker.search(ctx, query, page).also { SitePolicy.remember(key, it) }
        }
    }

    private companion object {
        val answering = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    }

    override fun downloadHeaders(url: String): Map<String, String> = tracker.downloadHeaders(ctx, url)
    override suspend fun resolveDownload(url: String): String = tracker.resolveDownload(ctx, url)
}
