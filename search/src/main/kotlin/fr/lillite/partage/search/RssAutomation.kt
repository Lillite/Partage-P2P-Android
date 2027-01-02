package fr.lillite.partage.search

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Elapsed
import fr.lillite.partage.core.Moment
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.security.SealedFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File

@Serializable
data class RssFeed(
    /**
     * The feed's address; for a private tracker's personal feed (passkey in the address) a
     * reference « scelle:… » whose real address is kept sealed ([RssAutomation.initSecrets]);
     * « site:<id> » for the latest uploads of a site searched by the app (connected account).
     */
    val url: String,
    val name: String,
    val enabled: Boolean = true,
    val refreshMinutes: Int = 30,
    /** A feed of a site with an account (private tracker): read with care, never downloaded from by itself. */
    val account: Boolean = false,
    /** Whether the rules may download from this feed; null: yes for public feeds, no for private ones. */
    val autoDownload: Boolean? = null,
    /** A private feed is read while the app is closed only when the user chose it. */
    val background: Boolean = false,
    /** LD-33: headers sent with the feed (Cookie, Authorization…), each value a sealed « scelle:… » reference. */
    val headers: Map<String, String> = emptyMap(),
    /** LD-34: page address to .torrent address rules, for feeds that link to a page. */
    val rewrites: List<LinkRewrite> = emptyList(),
)

/**
 * An automatic download rule, like qBittorrent's: words or a regular expression that the
 * title must match, words it must not contain, an episode filter, and where to put the result.
 */
@Serializable
data class RssRule(
    val name: String,
    val enabled: Boolean = true,
    /** Space-separated words that must all appear, or a regular expression when [regex]. "|" separates alternatives. */
    val mustContain: String = "",
    val mustNotContain: String = "",
    val regex: Boolean = false,
    /** For example "1x01-;" or "S02E01-S02E10;S03E01-". Empty: every episode. */
    val episodeFilter: String = "",
    /** Download each episode once, even when several releases of it appear. */
    val smartEpisodes: Boolean = true,
    /** Feed addresses this rule watches; empty means every feed. */
    val feeds: Set<String> = emptySet(),
    val category: String = "",
    val savePath: String = "",
    val startPaused: Boolean = false,
)

/** An item that a rule says to download. */
data class RssMatch(val feed: RssFeed, val item: RssItem, val rule: RssRule) {
    val link: String? get() = item.magnet ?: item.torrentUrl ?: item.infoHash?.let { PublicSources.magnet(it, item.title) }
}

@Serializable
private data class RssState(
    val feeds: List<RssFeed> = emptyList(),
    val rules: List<RssRule> = emptyList(),
    /** GUIDs already handled, per feed, newest last. */
    val seen: Map<String, List<String>> = emptyMap(),
    /** Episodes already taken by smart rules: rule name -> "S01E02". */
    val episodes: Map<String, List<String>> = emptyMap(),
    val lastRefresh: Map<String, Long> = emptyMap(),
    /** The interval each feed asks for (RSS <ttl>, in minutes). */
    val ttl: Map<String, Int> = emptyMap(),
    /** When each private feed was asked last (PN-10): what decides that it is not asked too soon. */
    val asked: Map<String, Moment> = emptyMap(),
)

/** Feeds, rules and memory of what was already downloaded, stored as one JSON file. */
class RssAutomation(private val file: File, private val client: OkHttpClient = Http.client) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    /** The file could be neither read nor put aside: it is not written over. */
    private var locked = false
    @Volatile private var state: RssState = load()

    val feeds: List<RssFeed> get() = state.feeds
    val rules: List<RssRule> get() = state.rules

    /** Latest items per feed, for the RSS reader screen. */
    val items = java.util.concurrent.ConcurrentHashMap<String, List<RssItem>>()

    @Synchronized fun setFeeds(f: List<RssFeed>) {
        // A removed private feed takes its sealed address with it.
        val gone = state.feeds.map { it.url }.toSet() - f.map { it.url }.toSet()
        // LD-33: a header taken off (or its feed removed) takes its sealed value with it
        val headersBefore = state.feeds.flatMap { it.headers.values }.toSet()
        val headersNow = f.flatMap { it.headers.values }.toSet()
        state = state.copy(feeds = f)
        save()
        gone.forEach(::forgetFailures)
        if (gone.any { it.startsWith(SEALED) }) dropSecrets(gone)
        val dropped = (headersBefore - headersNow).filter { it.startsWith(SEALED) }.toSet()
        if (dropped.isNotEmpty()) dropSecrets(dropped)
    }
    @Synchronized fun setRules(r: List<RssRule>) { state = state.copy(rules = r); save() }

    // ---- private feeds: sealed addresses ----

    private var seal: ((ByteArray) -> ByteArray)? = null
    private var open: ((ByteArray) -> ByteArray)? = null
    private val secretsFile = File(file.parentFile, "rss-cles.bin")
    /** Real addresses of the sealed feeds; in memory only when the phone has no Keystore. */
    private val secrets = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val sealed = SealedFile(secretsFile, "RSS")

    private fun decodeSecrets(raw: ByteArray): Map<String, String> = json.decodeFromString(SECRETS, String(checkNotNull(open)(raw), Charsets.UTF_8))

    /** The addresses a passing Keystore error hid at the start, once they can be read. */
    @Synchronized private fun readSecretsAgain(): Boolean {
        val missed = sealed.retry(::decodeSecrets)
        missed?.forEach { (ref, url) -> secrets.putIfAbsent(ref, url) }
        return missed != null
    }

    /** When a write of the addresses failed (they are in memory only until the next one), 0: none is owed. */
    @Volatile private var unsavedSince = 0L

    /** Writes the addresses a passing Keystore error kept in memory only; at most once a minute. */
    private fun settleSecrets() {
        val since = unsavedSince
        if (since != 0L && System.currentTimeMillis() - since > UNSAVED_RETRY_MS) saveSecrets()
    }

    /** Reads the sealed addresses of the private feeds (Android Keystore on the phone). */
    @Synchronized
    fun initSecrets(seal: (ByteArray) -> ByteArray, open: (ByteArray) -> ByteArray) {
        this.seal = seal; this.open = open
        val pending = HashMap(secrets) // added before the Keystore was ready: kept in memory only so far
        sealed.read(::decodeSecrets)?.let { secrets.putAll(it) }
        secrets.putAll(pending)
        if (!sealClearFeeds() && pending.isNotEmpty()) saveSecrets()
    }

    /**
     * Feeds saved before addresses were sealed: an address with a key in clear in rss.json gets a
     * sealed reference, and everything keyed by it (seen items, times, rules) follows.
     */
    private fun sealClearFeeds(): Boolean {
        val clear = state.feeds.filter { !it.url.startsWith(SEALED) && !it.url.startsWith(SITE) && looksPrivate(it.url) }
        if (clear.isEmpty()) return false
        val refs = clear.associate { it.url to (SEALED + java.util.UUID.randomUUID().toString()) }
        refs.forEach { (url, ref) -> secrets[ref] = url }
        // the clear address goes only once the sealed one is on the disk; otherwise at the next start
        if (!saveSecrets()) {
            refs.values.forEach { secrets.remove(it) }
            unsavedSince = 0
            return false
        }
        fun <V> rekey(m: Map<String, V>) = m.mapKeys { (k, _) -> refs[k] ?: k }
        state = state.copy(
            feeds = state.feeds.map { f -> refs[f.url]?.let { f.copy(url = it, account = true) } ?: f },
            rules = state.rules.map { r -> r.copy(feeds = r.feeds.map { refs[it] ?: it }.toSet()) },
            seen = rekey(state.seen).mapValues { (k, v) -> if (k in refs.values) v.map { g -> if (HASHED.matches(g)) g else hashGuid(g) } else v },
            lastRefresh = rekey(state.lastRefresh),
            ttl = rekey(state.ttl),
            asked = rekey(state.asked),
        )
        save()
        return true
    }

    /** Whether the addresses are on the disk. [dropped]: those just removed, for what is read again at the last moment. */
    @Synchronized private fun saveSecrets(dropped: Set<String> = emptySet()): Boolean {
        val s = seal ?: return false
        readSecretsAgain()
        return runCatching {
            sealed.replace({ readSecretsAgain().also { dropped.forEach(secrets::remove) } }) { s(json.encodeToString(SECRETS, HashMap(secrets)).toByteArray(Charsets.UTF_8)) }
            unsavedSince = 0
        }.onFailure {
            unsavedSince = System.currentTimeMillis()
            fr.lillite.partage.core.Journal.w("RSS", "Adresses des flux privés non enregistrées : ${it.javaClass.simpleName}")
        }.isSuccess
    }

    private fun dropSecrets(urls: Set<String>) { readSecretsAgain(); urls.forEach { secrets.remove(it) }; saveSecrets(urls) }

    /** The address to fetch: the sealed one for a private feed; null when it is lost (to paste again). */
    fun realUrl(f: RssFeed): String? {
        if (!f.url.startsWith(SEALED)) return f.url
        return secret(f.url)
    }

    private fun secret(ref: String): String? {
        settleSecrets()
        if (!secrets.containsKey(ref)) readSecretsAgain()
        return secrets[ref]
    }

    /** LD-33: keeps [value] sealed and gives the reference to store in [RssFeed.headers]. */
    @Synchronized
    fun sealValue(value: String): String {
        val ref = SEALED + java.util.UUID.randomUUID().toString()
        secrets[ref] = value
        saveSecrets()
        return ref
    }

    /** LD-33: the headers of [f] in clear, for the request only (a lost value is left out). */
    fun headersOf(f: RssFeed): Map<String, String> = f.headers.mapNotNull { (k, ref) ->
        (if (ref.startsWith(SEALED)) secret(ref) else ref)?.let { k to it }
    }.toMap()

    /** Whether the address is kept (always, except a sealed one lost with its key). */
    fun hasAddress(f: RssFeed): Boolean = realUrl(f) != null

    /**
     * Adds (or replaces) a feed. An address that holds a key (passkey, rsskey, authkey…) or a feed
     * marked [account] is kept sealed, never written in clear in rss.json nor in the log.
     */
    @Synchronized
    fun addFeed(url: String, name: String, refreshMinutes: Int = 30, account: Boolean = looksPrivate(url)): RssFeed {
        val clean = url.trim()
        val private = account || looksPrivate(clean)
        val existing = state.feeds.firstOrNull { realUrl(it) == clean || it.url == clean }
        val ref = when {
            clean.startsWith(SITE) -> clean
            !private -> clean
            existing != null && existing.url.startsWith(SEALED) -> existing.url
            else -> SEALED + java.util.UUID.randomUUID().toString()
        }
        if (ref.startsWith(SEALED)) { secrets[ref] = clean; saveSecrets() }
        val feed = RssFeed(
            ref, name.ifBlank { displayHost(clean) },
            refreshMinutes = if (private) refreshMinutes.coerceAtLeast(PRIVATE_MIN_MINUTES) else refreshMinutes.coerceAtLeast(5),
            account = private,
        )
        state = state.copy(feeds = state.feeds.filter { it.url != ref && it.url != existing?.url } + feed)
        save()
        forgetFailures(ref)
        return feed
    }

    /** Pastes a new address for a private feed whose address was lost (Keystore reset). */
    @Synchronized
    fun setAddress(f: RssFeed, url: String) {
        if (!f.url.startsWith(SEALED)) return
        secrets[f.url] = url.trim(); saveSecrets()
        forgetFailures(f.url)
    }

    /** Private feed: marked so, or an address with a key in it. */
    fun isPrivate(f: RssFeed): Boolean = f.account || f.url.startsWith(SEALED) || (realUrl(f)?.let(::looksPrivate) ?: false)

    /** Whether the rules may download from [f]: by the user's choice, otherwise only from public feeds. */
    fun autoDownloads(f: RssFeed): Boolean = f.autoDownload ?: !isPrivate(f)

    /**
     * Minutes between two readings of [f]: the user's choice, never below the feed's <ttl> nor the
     * care floor. DG-30: a public feed that moved past its whole page between two readings is read
     * twice as often (never below 5 min nor its <ttl>) until a reading overlaps the previous one.
     */
    fun intervalMinutes(f: RssFeed): Int {
        val ttl = state.ttl[f.url] ?: 0
        val base = maxOf(f.refreshMinutes, ttl, if (isPrivate(f)) PRIVATE_MIN_MINUTES else 5)
        return if (f.url in gaps && !isPrivate(f)) maxOf(base / 2, ttl, 5) else base
    }

    /** DG-30: public feeds whose last two readings had nothing in common (in memory). */
    private val gaps: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** DG-30: whether [f] is read faster because items may have been missed. */
    fun hasGap(f: RssFeed): Boolean = f.url in gaps

    internal fun noteGap(feed: RssFeed, before: List<RssItem>?, now: List<RssItem>) {
        if (gapBetween(before, now)) {
            if (gaps.add(feed.url)) fr.lillite.partage.core.Journal.i("Flux", "Flux ${fr.lillite.partage.core.Journal.hidden(feed.name)} : aucun élément commun avec la lecture précédente, lu plus souvent")
        } else gaps.remove(feed.url)
    }

    /**
     * Ms before the private feed [url] may be asked again: never sooner than its interval [every],
     * whatever the date does meanwhile, the app restarted or not ([Moment]). A last time in the
     * future (the clock went back) says nothing any more: a whole interval.
     */
    private fun privateLeft(url: String, every: Long, now: Long, elapsed: Long): Long {
        val asked = state.asked[url] ?: state.lastRefresh[url]?.takeIf { it > 0 }?.let { Moment(it) } ?: return 0
        val left = asked.age(now, elapsed)?.let { every - it } ?: every
        return if (left <= CLOCK_SLACK_MS) 0L else left
    }

    /** Whether it may be asked now. A last time in the future is replaced by this one, on disk: waited once, not at each start. */
    private fun privateDue(url: String, every: Long, now: Long, elapsed: Long): Boolean {
        val asked = state.asked[url] ?: state.lastRefresh[url]?.takeIf { it > 0 }?.let { Moment(it) }
        if (asked != null && asked.age(now, elapsed) == null) synchronized(this) {
            state = state.copy(asked = state.asked + (url to Moment(now, elapsed, Elapsed.boot)))
            save()
        }
        return privateLeft(url, every, now, elapsed) == 0L
    }

    private fun noteAsked(url: String, now: Long, elapsed: Long) = synchronized(this) {
        state = state.copy(lastRefresh = state.lastRefresh + (url to now), asked = state.asked + (url to Moment(now, elapsed, Elapsed.boot)))
        save()
    }

    /** The end of the pause of a feed that failed (0: none); never longer than the longest pause, whatever the clock did. */
    private fun retryAt(url: String, now: Long): Long = retries[url]?.at?.takeIf { it - now <= RETRY_MAX_MS } ?: 0L

    /** Minutes before [f] may be read again (0: now). */
    fun waitMinutes(f: RssFeed, now: Long = System.currentTimeMillis(), elapsed: Long = Elapsed.at(now)): Long {
        val every = intervalMinutes(f) * 60_000L
        val due = if (isPrivate(f)) now + privateLeft(f.url, every, now, elapsed) else state.lastRefresh[f.url]?.takeIf { !Due.fromTheFuture(it, now) }?.let { it + every } ?: 0L
        val left = maxOf(due, retryAt(f.url, now)) - now // DG-52: or the pause after a failure
        val paused = siteKey(f)?.let { SitePolicy.pausedMinutes(it, now, elapsed) } ?: 0
        return maxOf(if (left > 0) (left + 59_999) / 60_000 else 0, paused)
    }

    /**
     * The key of the feed's site for the care rules: the id of the tracker in the catalog when the
     * address belongs to one ([siteIdForHost]), so that RSS, search and live feed share one turn and
     * one pause; otherwise « rss:host ».
     */
    private fun siteKey(f: RssFeed): String? =
        if (f.url.startsWith(SITE)) null else realUrl(f)?.let { runCatching { java.net.URI(it).host }.getOrNull() }?.let { h -> siteIdForHost?.invoke(h) ?: "rss:$h" }

    /** Set by the app: the catalog id of the tracker at this host, if any. */
    @Volatile var siteIdForHost: ((String) -> String?)? = null

    /** What is remembered of an item: for a private feed a hash, as private GUIDs often hold the passkey. */
    private fun seenKey(f: RssFeed, guid: String): String = if (isPrivate(f)) hashGuid(guid) else guid

    /**
     * Fetches the feeds that are due (or all with [force]) and returns what the rules
     * want downloaded. Items present at a feed's first fetch are marked seen, not downloaded,
     * so adding a feed never starts a flood of old releases.
     */
    suspend fun refresh(
        now: Long = System.currentTimeMillis(),
        force: Boolean = false,
        /** The app is on screen; private feeds are read while it is closed only when the user chose it. */
        foreground: Boolean = true,
        /** Latest uploads of a site searched by the app (« site:<id> » feeds); null when it is not available. */
        siteRecent: (suspend (String) -> List<RssItem>?)? = null,
        elapsed: Long = Elapsed.at(now),
        /**
         * FX-29: only these feeds, those whose site just had its check passed by the user: read at once,
         * without their interval. The site's own pace and pauses ([SitePolicy]) still hold.
         */
        verified: Set<String>? = null,
    ): List<RssMatch> {
        val out = mutableListOf<RssMatch>()
        val begun = Elapsed.source()
        // DG-22: one line per pass in the log, counts only (never an address nor a private feed's name)
        var readCount = 0; var itemCount = 0; var failedCount = 0
        try { for (feed in state.feeds.filter { it.enabled }) {
            val private = isPrivate(feed)
            // a reading under way may have gone well in the meantime: nothing left to ask then
            if (verified != null && (feed.url !in verified || healthOf[feed.url]?.error == null)) continue
            if (private && !foreground && !feed.background) continue
            val last = state.lastRefresh[feed.url] ?: 0
            // « Actualiser » skips the user's interval on public feeds only: a private feed keeps its care floor.
            val wait = if (force && !private) 0L else intervalMinutes(feed) * 60_000L
            // the feeds are read one after the other: each one counts from its own turn, not from the start of the pass
            val turn = Elapsed.source() - begun
            if (verified == null && if (private) !privateDue(feed.url, wait, now + turn, elapsed + turn) else last > 0 && !Due.passed(last, wait, now)) continue
            // DG-52: a public feed that failed is left alone a while, longer each time; « Actualiser » asks it anyway
            if (!force && verified == null && now < retryAt(feed.url, now)) continue
            // A private feed counts as read once asked, even if it fails: never asked again before its interval.
            if (private) noteAsked(feed.url, now + turn, elapsed + turn)
            val started = System.currentTimeMillis()
            // a name of the protection filter is never kept, counted, shown, matched by a rule nor handed on
            val answer = runCatching { read(feed, private, siteRecent)?.filterNot { fr.lillite.partage.core.Classifier.isBanned(it.title) } }
            // asked once its turn came (its site busy, the phone asleep): the interval counts from there
            val end = Elapsed.source() - begun
            if (private && end - turn > LATE_MS) noteAsked(feed.url, now + end, elapsed + end)
            val list = answer
                .onSuccess { l ->
                    if (l != null) {
                        retries.remove(feed.url)
                        recordHealth(feed, started, null, l.size)
                    }
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    recordHealth(feed, started, it, null)
                    if (!private) retryLater(feed.url, now, it.message)
                    failedCount++
                    // Only the feed's name: its address may hold a key.
                    fr.lillite.partage.core.Journal.w("RSS", "Flux ${fr.lillite.partage.core.Journal.hidden(feed.name)} illisible : ${fr.lillite.partage.core.Journal.redact(it.message.orEmpty())}")
                }
                .getOrNull() ?: continue
            readCount++; itemCount += list.size
            // DG-30: nothing in common with the last reading: items may have been missed in between
            if (!private) noteGap(feed, items[feed.url], list)
            items[feed.url] = list
            out += process(feed, list, if (private) state.lastRefresh[feed.url] ?: now else now)
        } } finally {
            passSummary(readCount, itemCount, failedCount, out.size)?.let { fr.lillite.partage.core.Journal.i("Flux", it) }
        }
        return out
    }

    private suspend fun read(feed: RssFeed, private: Boolean, siteRecent: (suspend (String) -> List<RssItem>?)?): List<RssItem>? {
        if (feed.url.startsWith(SITE)) return siteRecent?.invoke(feed.url.removePrefix(SITE))
        val url = realUrl(feed) ?: throw java.io.IOException(Texts.get("search.rssAutomation.adressePerdueRecoller"))
        val key = siteKey(feed) ?: return null
        // A private tracker: one reading at a time, paced, paused after « slow down » (429, 503).
        val xml = SitePolicy.exclusive(key, private) {
            SitePolicy.pace(key, feed.name, private)
            try { Http.get(client, url, headers = headersOf(feed)).also { SitePolicy.succeeded(key) } } catch (e: java.io.IOException) { SitePolicy.failed(key, private, e); throw e }
        }
        RssParser.ttlMinutes(xml)?.let { t -> synchronized(this) { state = state.copy(ttl = state.ttl + (feed.url to t.coerceAtMost(24 * 60))) } }
        return feedItems(xml, private || looksPrivate(url)).map { LinkRewrite.applyTo(it, feed.rewrites) }
    }

    /** DG-27: the items of [xml]; a page that is not a feed is an error, never a silent « 0 élément ». */
    private fun feedItems(xml: String, private: Boolean): List<RssItem> {
        val list = RssParser.parse(xml, private)
        if (RssParser.notAFeed(xml, list)) throw java.io.IOException(NOT_A_FEED)
        return list
    }

    /** How the last readings of a feed went (FX-15), in memory: since the app started. */
    data class Health(
        val lastTry: Long = 0,
        val lastOk: Long = 0,
        val lastMillis: Long = 0,
        val items: Int = 0,
        /** The last error, without the address (it may hold a key). */
        val error: String? = null,
        /** Failures in a row. */
        val failures: Int = 0,
        /** FX-28: the page where the user passes the check the site asked for, when that is the error. */
        val verifyUrl: String? = null,
    )

    /** DG-52: [failures] in a row of a public feed, and when it may be read again by itself; [slow]: its site asked for the pause. */
    private class Retry(val failures: Int, val at: Long, val slow: Boolean)

    /** In memory: a restart tries at once. */
    private val retries = java.util.concurrent.ConcurrentHashMap<String, Retry>()

    /** The phone has a network, said by the app: a failure without one is not the feed's. */
    @Volatile var online: () -> Boolean = { true }

    /** A network came back (or opened its portal): what failed before may be read at once, except a site that asked for a pause. */
    fun networkBack() { retries.values.removeIf { !it.slow } }

    private val healthOf = java.util.concurrent.ConcurrentHashMap<String, Health>()

    private fun recordHealth(feed: RssFeed, started: Long, error: Throwable?, count: Int?) {
        val now = System.currentTimeMillis()
        healthOf.compute(feed.url) { _, h ->
            val old = h ?: Health()
            if (error == null) old.copy(lastTry = now, lastOk = now, lastMillis = now - started, items = count ?: old.items, error = null, failures = 0, verifyUrl = null)
            else old.copy(lastTry = now, lastMillis = now - started, error = safeError(error), failures = old.failures + 1, verifyUrl = verifyPage(feed, error))
        }
    }

    /**
     * FX-28: the page of a check. An address that may hold a key never reaches the web page: the front
     * page of the site instead (a private feed's own address, a request of a site with an account).
     */
    private fun verifyPage(feed: RssFeed, error: Throwable): String? {
        val url = (error as? fr.lillite.partage.core.NeedsVerification)?.url ?: return null
        val page = runCatching { java.net.URI(url) }.getOrNull()?.takeIf { it.host != null } ?: return null
        val mayHoldAKey = looksPrivate(url) || page.rawUserInfo != null || (isPrivate(feed) && (!feed.url.startsWith(SITE) || page.rawQuery != null))
        return if (mayHoldAKey) frontPage(url) else url
    }

    /** 5 min after a first failure, doubled each time up to [RETRY_MAX_MS]; that at once when the site asks to slow down. */
    private fun retryLater(url: String, now: Long, message: String?) {
        if (!online()) return
        val slow = fr.lillite.partage.core.FeedPace.slowDown(message)
        val failures = (retries[url]?.failures ?: 0) + 1
        val pause = if (slow) RETRY_MAX_MS else (RETRY_FIRST_MS shl (failures - 1).coerceIn(0, 4)).coerceAtMost(RETRY_MAX_MS)
        retries[url] = Retry(failures, now + pause, slow)
    }

    /** The feed at [url] was removed or added again: what failed before says nothing of the new one. */
    private fun forgetFailures(url: String) {
        retries.computeIfPresent(url) { _, r -> r.takeIf { it.slow } }
        healthOf.computeIfPresent(url) { _, h -> h.takeIf { it.error == null } }
    }

    /** An error message fit to show: the feed's address and any key in it taken out. */
    private fun safeError(e: Throwable): String {
        var m = e.message.orEmpty().ifBlank { e.javaClass.simpleName }
        state.feeds.mapNotNull { realUrl(it) }.forEach { u -> m = m.replace(u, "(adresse du flux)") }
        return fr.lillite.partage.core.Journal.redact(m).take(200)
    }

    /** FX-15: the health of [f]; the last reading comes from disk when the app has just started. */
    fun health(f: RssFeed): Health = healthOf[f.url]
        // after a restart: a private feed's time is written before it is asked, so it says « tried », not « read »
        ?: Health(lastTry = state.lastRefresh[f.url] ?: 0, lastOk = if (isPrivate(f)) 0 else state.lastRefresh[f.url] ?: 0, items = items[f.url]?.size ?: 0)

    /** When [f] was last read (0: never). */
    fun lastRead(f: RssFeed): Long = state.lastRefresh[f.url] ?: 0

    /** Minutes of anti-overload pause left on the site of [f] (429, 503); 0 when none. */
    fun pausedMinutes(f: RssFeed, now: Long = System.currentTimeMillis()): Long = siteKey(f)?.let { SitePolicy.pausedMinutes(it, now) } ?: 0

    /** What an address gives before it is added (FX-13). */
    data class Preview(
        val kind: FeedProbe.Kind,
        val title: String?,
        val items: List<RssItem>,
        /** The address holds a key: it will be sealed, read with care and never download by itself. */
        val private: Boolean,
        val ttlMinutes: Int?,
    )

    /**
     * FX-13: reads [url] once to show what it holds, without adding it. A private tracker's address
     * is read under the same care rules as its feed (one request at a time, paced, pauses kept).
     */
    suspend fun preview(url: String, account: Boolean = false): Preview {
        val clean = url.trim()
        require(clean.startsWith("https://") || clean.startsWith("http://")) { "adresse http(s) attendue" }
        val private = account || looksPrivate(clean)
        val host = runCatching { java.net.URI(clean).host }.getOrNull() ?: throw java.io.IOException("adresse illisible")
        val key = siteIdForHost?.invoke(host) ?: "rss:$host"
        val xml = try {
            SitePolicy.exclusive(key, private) {
                SitePolicy.pace(key, displayHost(clean), private)
                try { Http.get(client, clean).also { SitePolicy.succeeded(key) } } catch (e: java.io.IOException) { SitePolicy.failed(key, private, e); throw e }
            }
        } catch (e: java.io.IOException) {
            throw java.io.IOException(fr.lillite.partage.core.Journal.redact(e.message.orEmpty().replace(clean, "(adresse)")), e)
        }
        return Preview(FeedProbe.kind(xml), FeedProbe.title(xml), RssParser.parse(xml).filterNot { fr.lillite.partage.core.Classifier.isBanned(it.title) }.take(10), private, RssParser.ttlMinutes(xml))
    }

    /**
     * Matching items are not remembered here: the caller calls [markDone] once the torrent is
     * really added, so a failed add (tracker down, timeout) is retried at the next refresh.
     */
    @Synchronized
    fun process(feed: RssFeed, list: List<RssItem>, now: Long = System.currentTimeMillis()): List<RssMatch> {
        val firstTime = feed.url !in state.seen
        val seen = state.seen[feed.url].orEmpty().toMutableList()
        val out = mutableListOf<RssMatch>()
        val batch = HashMap<String, MutableSet<String>>() // episodes already picked in this batch, per rule
        for (item in list.reversed()) { // oldest first, so the first release of an episode wins
            val key = seenKey(feed, item.guid)
            if (key in seen) continue
            val rule = if (firstTime || !autoDownloads(feed)) null
                else state.rules.firstOrNull { it.enabled && (it.feeds.isEmpty() || feed.url in it.feeds) && matches(it, item.title) }
            if (rule == null) { seen += key; continue }
            if (rule.smartEpisodes) {
                val ep = episodeOf(item.title)
                if (ep != null) {
                    if (ep in state.episodes[rule.name].orEmpty()) { seen += key; continue }
                    if (!batch.getOrPut(rule.name) { mutableSetOf() }.add(ep)) continue // another release, kept for a retry
                }
            }
            out += RssMatch(feed, item, rule)
        }
        state = state.copy(
            seen = state.seen + (feed.url to seen.takeLast(2000)),
            lastRefresh = state.lastRefresh + (feed.url to now),
        )
        save()
        return out
    }

    /** Remembers an added item (and its episode for smart rules) so it is never downloaded again. */
    @Synchronized
    fun markDone(m: RssMatch) {
        val key = seenKey(m.feed, m.item.guid)
        val seen = state.seen[m.feed.url].orEmpty().let { if (key in it) it else it + key }
        var episodes = state.episodes
        if (m.rule.smartEpisodes) episodeOf(m.item.title)?.let { ep ->
            val taken = episodes[m.rule.name].orEmpty()
            if (ep !in taken) episodes = episodes + (m.rule.name to (taken + ep).takeLast(2000))
        }
        state = state.copy(seen = state.seen + (m.feed.url to seen.takeLast(2000)), episodes = episodes)
        save()
    }

    /** A file that cannot be read is put aside, never written over: it holds every feed and rule. */
    private fun load(): RssState {
        if (!file.isFile) return RssState()
        return runCatching { json.decodeFromString(RssState.serializer(), file.readText()) }.getOrElse {
            locked = !fr.lillite.partage.core.security.PrivateStore.keepUnreadable(file)
            fr.lillite.partage.core.Journal.w("RSS", "Flux et règles illisibles, fichier gardé à part : ${it.javaClass.simpleName}")
            RssState()
        }
    }

    /** A write that fails (phone full) is only logged: what changed stays in memory, for the next one. */
    private fun save() {
        if (locked) return
        runCatching { file.writeTextAtomically(json.encodeToString(RssState.serializer(), state)) }
            .onFailure { fr.lillite.partage.core.Journal.w("RSS", "Flux et règles non enregistrés : ${it.javaClass.simpleName}") }
    }

    companion object {
        /** Between two tries to write the addresses a Keystore error kept in memory only. */
        private const val UNSAVED_RETRY_MS = 60_000L

        /** DG-52: the pause after a first failure of a public feed, and the longest. */
        private const val RETRY_FIRST_MS = 5 * 60_000L
        private const val RETRY_MAX_MS = 60 * 60_000L

        /**
         * DG-22: the log line of one pass over the feeds, or null when no feed was due. Counts only:
         * an address may hold a key, a name may tell a private tracker.
         */
        val NOT_A_FEED: String get() = Texts.get("search.rssAutomation.reponseFluxPage")

        /** DG-30: two full readings with no item in common (by GUID): the feed moved on faster than it was read. */
        fun gapBetween(before: List<RssItem>?, now: List<RssItem>): Boolean {
            if (before.isNullOrEmpty() || now.size < 2) return false
            val old = before.mapTo(HashSet()) { it.guid }
            return now.none { it.guid in old }
        }

        fun passSummary(read: Int, items: Int, failed: Int, matched: Int): String? {
            if (read == 0 && failed == 0) return null
            return "Flux : $read flux lu(s), $items élément(s)" +
                (if (matched > 0) ", $matched retenu(s) par les règles" else "") +
                (if (failed > 0) ", $failed illisible(s)" else "")
        }

        /** Prefix of a feed whose real address is sealed. */
        const val SEALED = "scelle:"
        /** Prefix of a feed made of a site's latest uploads. */
        const val SITE = "site:"
        /** Private trackers: never read more often than every 30 minutes (Sonarr, Prowlarr: 15 at least). */
        const val PRIVATE_MIN_MINUTES = 30

        /** Two readings of the clocks a few ms apart: never a minute more to wait. */
        private const val CLOCK_SLACK_MS = 500L

        /** A reading longer than this is counted from its end. */
        private const val LATE_MS = 5_000L
        private val SECRETS = kotlinx.serialization.builtins.MapSerializer(String.serializer(), String.serializer())

        private val KEY_PARAM = Regex("(?i)[?&](?:passkey|torrent_pass|rsskey|rss_key|authkey|auth|apikey|api_key|api_token|key|pk|uid|user|secret|token|hash)=[^&]{6,}")
        /** UNIT3D's « /rss/12.<key> », Gazelle's and others' keys in the path. */
        private val KEY_PATH = Regex("/[^/?#]*[A-Za-z0-9]{24,}[^/?#]*")

        /** An address that holds a personal key (passkey, rsskey…): a private tracker's feed. */
        fun looksPrivate(url: String): Boolean = KEY_PARAM.containsMatchIn(url) || KEY_PATH.containsMatchIn(url.substringAfter("://").substringBefore('?').let { "/" + it.substringAfter('/', "") })

        /** The host, shown in place of an address that may hold a key. */
        fun displayHost(url: String): String = if (url.startsWith(SITE)) url.removePrefix(SITE) else url.substringAfter("://").substringBefore('/').substringBefore('?')

        private val HASHED = Regex("[0-9a-f]{32}")

        /** SHA-256 of a GUID, 32 hex characters. */
        fun hashGuid(guid: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(guid.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

        fun matches(rule: RssRule, title: String): Boolean {
            val t = title.lowercase()
            fun words(expr: String, all: Boolean): Boolean = expr.split('|').map { it.trim() }.filter { it.isNotEmpty() }.let { alts ->
                if (alts.isEmpty()) all
                else alts.any { alt -> alt.split(Regex("\\s+")).filter { it.isNotEmpty() }.all { w -> wildcard(w).containsMatchIn(t) } }
            }
            val ok = if (rule.regex) {
                (rule.mustContain.isBlank() || runCatching { Regex(rule.mustContain, RegexOption.IGNORE_CASE).containsMatchIn(title) }.getOrDefault(false)) &&
                    (rule.mustNotContain.isBlank() || !runCatching { Regex(rule.mustNotContain, RegexOption.IGNORE_CASE).containsMatchIn(title) }.getOrDefault(false))
            } else {
                words(rule.mustContain, true) && (rule.mustNotContain.isBlank() || !words(rule.mustNotContain, false))
            }
            return ok && episodeAllowed(rule.episodeFilter, title)
        }

        /** "*" and "?" as in qBittorrent's wildcard mode. */
        private fun wildcard(w: String) = Regex(w.lowercase().map { c ->
            when (c) { '*' -> ".*"; '?' -> "."; else -> Regex.escape(c.toString()) }
        }.joinToString(""))

        private val EP = Regex("(?i)\\bS(\\d{1,2})[ ._-]?E(\\d{1,4})\\b|\\b(\\d{1,2})x(\\d{1,4})\\b")

        /** "S01E02" for "Show.S01E02.1080p" or "Show 1x02", null otherwise. */
        fun episodeOf(title: String): String? = EP.find(title)?.let { m ->
            val s = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toInt()
            val e = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toInt()
            "S%02dE%02d".format(s, e)
        }

        /**
         * qBittorrent's episode filter: "1x05-" episode 5 of season 1 and everything after,
         * "2x03;2x05-2x08;3x01-" lists and ranges. The season part is optional ("S02E01-" works too).
         */
        fun episodeAllowed(filter: String, title: String): Boolean {
            if (filter.isBlank()) return true
            val ep = episodeOf(title) ?: return false
            val (s, e) = ep.substring(1).split('E').map { it.toInt() }
            val key = s * 10_000 + e
            fun parse(x: String): Int? = EP.find(x.trim().let { if (it.contains('x', true) || it.startsWith("S", true)) it else "" })?.let { m ->
                (m.groupValues[1].ifEmpty { m.groupValues[3] }).toInt() * 10_000 + (m.groupValues[2].ifEmpty { m.groupValues[4] }).toInt()
            }
            return filter.split(';').map { it.trim() }.filter { it.isNotEmpty() }.any { part ->
                val dash = part.indexOf('-')
                if (dash < 0) parse(part) == key
                else {
                    val from = parse(part.substring(0, dash)) ?: return@any false
                    val toText = part.substring(dash + 1)
                    val to = if (toText.isBlank()) Int.MAX_VALUE else parse(toText) ?: return@any false
                    key in from..to
                }
            }
        }
    }
}
