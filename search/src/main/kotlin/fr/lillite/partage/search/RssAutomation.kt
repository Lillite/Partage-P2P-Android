package fr.lillite.partage.search

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File

@Serializable
data class RssFeed(
    val url: String,
    val name: String,
    val enabled: Boolean = true,
    val refreshMinutes: Int = 30,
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
)

/** Feeds, rules and memory of what was already downloaded, stored as one JSON file. */
class RssAutomation(private val file: File, private val client: OkHttpClient = Http.client) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    @Volatile private var state: RssState = load()

    val feeds: List<RssFeed> get() = state.feeds
    val rules: List<RssRule> get() = state.rules

    /** Latest items per feed, for the RSS reader screen. */
    val items = java.util.concurrent.ConcurrentHashMap<String, List<RssItem>>()

    @Synchronized fun setFeeds(f: List<RssFeed>) { state = state.copy(feeds = f); save() }
    @Synchronized fun setRules(r: List<RssRule>) { state = state.copy(rules = r); save() }

    /**
     * Fetches the feeds that are due (or all with [force]) and returns what the rules
     * want downloaded. Items present at a feed's first fetch are marked seen, not downloaded,
     * so adding a feed never starts a flood of old releases.
     */
    suspend fun refresh(now: Long = System.currentTimeMillis(), force: Boolean = false): List<RssMatch> {
        val out = mutableListOf<RssMatch>()
        for (feed in state.feeds.filter { it.enabled }) {
            val last = state.lastRefresh[feed.url] ?: 0
            if (!force && now - last < feed.refreshMinutes * 60_000L) continue
            val list = runCatching { RssParser.parse(Http.get(client, feed.url)) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; fr.lillite.partage.core.Journal.w("RSS", "Flux « ${feed.name} » illisible : ${it.message}") }
                .getOrNull() ?: continue
            items[feed.url] = list
            out += process(feed, list, now)
        }
        return out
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
            if (item.guid in seen) continue
            val rule = if (firstTime) null
                else state.rules.firstOrNull { it.enabled && (it.feeds.isEmpty() || feed.url in it.feeds) && matches(it, item.title) }
            if (rule == null) { seen += item.guid; continue }
            if (rule.smartEpisodes) {
                val ep = episodeOf(item.title)
                if (ep != null) {
                    if (ep in state.episodes[rule.name].orEmpty()) { seen += item.guid; continue }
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
        val seen = state.seen[m.feed.url].orEmpty().let { if (m.item.guid in it) it else it + m.item.guid }
        var episodes = state.episodes
        if (m.rule.smartEpisodes) episodeOf(m.item.title)?.let { ep ->
            val taken = episodes[m.rule.name].orEmpty()
            if (ep !in taken) episodes = episodes + (m.rule.name to (taken + ep).takeLast(2000))
        }
        state = state.copy(seen = state.seen + (m.feed.url to seen.takeLast(2000)), episodes = episodes)
        save()
    }

    private fun load(): RssState = runCatching { json.decodeFromString(RssState.serializer(), file.readText()) }.getOrDefault(RssState())

    private fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(RssState.serializer(), state))
        tmp.renameTo(file)
    }

    companion object {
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
