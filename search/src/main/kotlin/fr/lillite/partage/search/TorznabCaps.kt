package fr.lillite.partage.search

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchQuery
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * RS-17: what a Torznab indexer says it can do (`t=caps`): its largest page, its categories and
 * which searches it takes with which parameters. Torznab clients (Sonarr, Radarr, Prowlarr) read
 * it before searching; without it we asked 100 results a page in the plain search mode only.
 */
data class TorznabCaps(
    /** Largest page the indexer gives (`limits max`), and its own default. */
    val maxLimit: Int? = null,
    val defaultLimit: Int? = null,
    /** Search mode (`search`, `tv-search`, `movie-search`…) → the parameters it takes. */
    val modes: Map<String, Set<String>> = emptyMap(),
    /** Every category id the indexer lists (top-level and sub-categories). */
    val categories: Set<Int> = emptySet(),
) {
    /** The page size to ask: the indexer's largest, bounded so one answer stays small. */
    fun pageSize(): Int = (maxLimit ?: defaultLimit ?: TorznabSource.PAGE).coerceIn(1, MAX_PAGE)

    /** Parameters of [mode] when the indexer has it on; null when it does not. */
    fun params(mode: String): Set<String>? = modes[mode]

    /**
     * Our category as the indexer's own ids: the standard Newznab ranges of [c] that it lists,
     * so a site that has only 2000 and 2040 is asked for those. Null (no filter) for « all »; the
     * standard ids when the indexer lists none of them (the request then reads as before).
     */
    fun categoryIds(c: Category): String? {
        val standard = TorznabSource.categoryIds(c) ?: return null
        if (categories.isEmpty()) return standard
        val tops = standard.split(',').map { it.toInt() }
        val listed = tops.filter { it in categories }
        return (listed.ifEmpty { tops }).joinToString(",")
    }

    /**
     * The request for [q]: `tvsearch` for a series (a season, an episode, or a TVDB or TVmaze id)
     * when the indexer has it, `movie` for an id its film search takes, else `search`. Ids go only where the indexer says it
     * takes them; when one does, the words are left out (the id is exact, the title may be in
     * another language), as Sonarr and Radarr do.
     */
    fun plan(q: SearchQuery): Plan {
        // a series: a season, an episode or a series-only id (an IMDb id alone may be a film);
        // never sent to the film search, whose id would find the wrong work
        val series = q.season > 0 || q.episode > 0 || q.ids.tvdb != null || q.ids.tvmaze != null
        val exact = if (series) tvPlan(q) else moviePlan(q)
        return exact ?: Plan("search", mapOf("q" to q.text))
    }

    private fun tvPlan(q: SearchQuery): Plan? {
        val p = params("tv-search") ?: return null
        val ids = idParams(q, p, TV_IDS)
        val args = LinkedHashMap<String, String>()
        if (ids.isEmpty()) args["q"] = q.text
        args.putAll(ids)
        if (q.season > 0 && "season" in p) args["season"] = q.season.toString()
        if (q.episode > 0 && "ep" in p) args["ep"] = q.episode.toString()
        // a season or an episode the indexer cannot take: plain words, which keep them (S01E02)
        if (ids.isEmpty() && args.size == 1) return null
        return Plan("tvsearch", args)
    }

    private fun moviePlan(q: SearchQuery): Plan? {
        val p = params("movie-search") ?: return null
        val ids = idParams(q, p, MOVIE_IDS)
        if (ids.isEmpty()) return null
        return Plan("movie", ids)
    }

    private fun idParams(q: SearchQuery, taken: Set<String>, wanted: List<String>): Map<String, String> {
        val all = mapOf(
            "imdbid" to q.ids.imdb?.removePrefix("tt")?.takeIf { it.isNotBlank() },
            "tmdbid" to q.ids.tmdb?.toString(),
            "tvdbid" to q.ids.tvdb?.toString(),
            "tvmazeid" to q.ids.tvmaze?.toString(),
            "traktid" to q.ids.trakt?.toString(),
            "doubanid" to q.ids.douban,
        )
        return wanted.mapNotNull { k -> all[k]?.takeIf { k in taken }?.let { k to it } }.toMap()
    }

    /** One Torznab request: its `t` and its own parameters (besides apikey, cat, limit, offset). */
    data class Plan(val t: String, val args: Map<String, String>)

    companion object {
        /** Bound on the page asked, whatever an indexer announces (Jackett and Prowlarr: 1 000 at most). */
        const val MAX_PAGE = 1000
        private val TV_IDS = listOf("tvdbid", "imdbid", "tmdbid", "tvmazeid", "traktid", "doubanid")
        private val MOVIE_IDS = listOf("imdbid", "tmdbid", "traktid", "doubanid")

        /** Reads a `t=caps` answer; an `<error>` or a page that is not caps gives null. */
        fun parse(xml: String): TorznabCaps? {
            val doc = Jsoup.parse(xml, "", Parser.xmlParser())
            val root = doc.selectFirst("caps") ?: return null
            val limits = root.selectFirst("limits")
            val modes = root.selectFirst("searching")?.children().orEmpty()
                .filter { it.attr("available").equals("yes", ignoreCase = true) }
                .associate { m ->
                    m.tagName().lowercase() to m.attr("supportedParams").split(',')
                        .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
                }
            val cats = root.select("categories category, categories subcat").mapNotNull { it.attr("id").toIntOrNull() }.toSet()
            return TorznabCaps(
                maxLimit = limits?.attr("max")?.toIntOrNull()?.takeIf { it > 0 },
                defaultLimit = limits?.attr("default")?.toIntOrNull()?.takeIf { it > 0 },
                modes = modes,
                categories = cats,
            )
        }
    }
}

/**
 * Capabilities kept per indexer address: 24 h when read, 1 h when the indexer did not answer
 * them (the search then goes on as before), so `t=caps` is asked at most once a day per indexer.
 */
class TorznabCapsCache(private val clock: () -> Long = System::currentTimeMillis) {
    private class Entry(val caps: TorznabCaps?, val until: Long)
    private val entries = HashMap<String, Entry>()

    @Synchronized fun cached(key: String): Pair<Boolean, TorznabCaps?> {
        val e = entries[key] ?: return false to null
        if (clock() >= e.until) {
            entries.remove(key)
            return false to null
        }
        return true to e.caps
    }

    @Synchronized fun put(key: String, caps: TorznabCaps?) {
        entries[key] = Entry(caps, clock() + if (caps != null) KEEP_MS else RETRY_MS)
    }

    companion object {
        const val KEEP_MS = 24 * 60 * 60 * 1000L
        const val RETRY_MS = 60 * 60 * 1000L
        val shared = TorznabCapsCache()
    }
}
