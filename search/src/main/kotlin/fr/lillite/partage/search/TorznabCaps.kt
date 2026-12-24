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

    /** RS-42: the page of latest uploads, of the indexer's default size, as an RSS sync asks it. */
    fun recentPageSize(): Int = (defaultLimit ?: TorznabSource.PAGE).coerceIn(1, MAX_PAGE)

    /** Parameters of [mode] when the indexer has it on; null when it does not. */
    fun params(mode: String): Set<String>? = modes[mode]

    /**
     * Our category as the indexer's own ids: the standard Newznab ranges of [c] that it lists,
     * so a site that has only 2000 and 2040 is asked for those. Null (no filter) for « all »; the
     * standard ids when the indexer lists none of them (the request then reads as before). A film
     * search keeps the film range only (2000), a series search the series one (5000).
     */
    fun categoryIds(c: Category, t: String = "search"): String? {
        val standard = TorznabSource.categoryIds(c) ?: return null
        val tops = standard.split(',').map { it.toInt() }.filter {
            when (t) {
                "movie" -> it / 1000 == 2
                "tvsearch" -> it / 1000 == 5
                else -> true
            }
        }.ifEmpty { standard.split(',').map { it.toInt() } }
        if (categories.isEmpty()) return tops.joinToString(",")
        val listed = tops.filter { it in categories }
        return (listed.ifEmpty { tops }).joinToString(",")
    }

    /**
     * The request for [q]: `tvsearch` for a series, `movie` for a film, else `search`. A series is
     * what the media database said ([SearchQuery.series]), or, for a search without that, one with
     * a season, an episode or a series-only id (TVDB, TVmaze). Ids go only where the indexer says it
     * takes them; with one, the words are left out (the id is exact, the title may be in another
     * language), as Sonarr and Radarr do. A season or an episode the series search cannot take
     * falls back to the words with « S01E02 » added, so it is never lost.
     */
    fun plan(q: SearchQuery): Plan {
        val series = q.series ?: if (seriesSigns(q)) true else null
        // not known: no id search (a TMDB or IMDb id may be a film or a series)
        val exact = series?.let { if (it) tvPlan(q) else moviePlan(q) }
        return exact ?: Plan("search", mapOf("q" to wordsOf(q, series == true)))
    }

    private fun seriesSigns(q: SearchQuery): Boolean = q.season > 0 || q.episode > 0 || q.ids.tvdb != null || q.ids.tvmaze != null

    private fun wordsOf(q: SearchQuery, series: Boolean): String {
        if (!series || (q.season <= 0 && q.episode <= 0)) return q.text
        // « S02E05 », « S02 », or the bare number for an episode without season (anime: « Titre 05 »)
        val code = buildString {
            if (q.season > 0) append(String.format(java.util.Locale.ROOT, "S%02d", q.season))
            if (q.episode > 0) append(String.format(java.util.Locale.ROOT, if (q.season > 0) "E%02d" else "%02d", q.episode))
        }
        return if (q.text.contains(code, ignoreCase = true)) q.text else "${q.text} $code"
    }

    private fun tvPlan(q: SearchQuery): Plan? {
        val p = params("tv-search") ?: return null
        // a season or an episode it cannot take: plain words with the code (never the whole series)
        val seasonLost = q.season > 0 && "season" !in p
        val episodeLost = q.episode > 0 && "ep" !in p
        if (seasonLost || episodeLost) return null
        val ids = idParams(q, p, TV_IDS)
        if (ids.isEmpty() && q.season <= 0 && q.episode <= 0) return null
        val args = LinkedHashMap<String, String>()
        if (ids.isEmpty()) args["q"] = q.text
        args.putAll(ids)
        if (q.season > 0) args["season"] = q.season.toString()
        if (q.episode > 0) args["ep"] = q.episode.toString()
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
