package fr.lillite.partage.core.search

import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.SearchHit
import java.text.Normalizer

/**
 * The wishlist (CF-43): a title not found yet is searched again and again, and the first result
 * that meets the user's criteria is downloaded by itself. This part decides which result, if
 * any; the app runs the searches and starts the download.
 *
 * Never taken: a known or suspected fake, a file already here (shared, downloading, downloaded,
 * or downloaded then deleted), a file only offered by a site where the user has an account
 * (private trackers: nothing downloads without the user, rule of 9 December), and a result whose
 * name does not hold every word of the wish (search engines answer loosely).
 */
object Wishlist {
    data class Criteria(
        val release: ReleaseCriteria = ReleaseCriteria(),
        val minSize: Long? = null,
        val maxSize: Long? = null,
        /** At least this many sources; 1 at least, so that a dead file is never started. */
        val minSources: Int = 1,
        /** For a series episode (CF-44): the season and episode the name must announce. */
        val season: Int? = null,
        val episode: Int? = null,
        /** OE-61: a wish written as an exact search keeps only the names that hold it exactly. */
        val exact: fr.lillite.partage.core.ExactSearch? = null,
    )

    /** A result that can be taken, and the link to take: one from a source allowed to download by itself. */
    data class Pick(val hit: MergedHit, val link: SearchHit)

    private val HAVE = setOf(HitMark.FAKE, HitMark.SUSPECT, HitMark.SHARED, HitMark.DOWNLOADING, HitMark.DOWNLOADED, HitMark.DELETED)

    /** [match]: the words every name must hold (the wish, or the series name for an episode). */
    fun pick(match: String, criteria: Criteria, hits: List<MergedHit>, autoAllowed: (origin: String) -> Boolean): Pick? {
        val (words, excluded) = required(match)
        return hits.asSequence()
            .filter { h -> h.check.marks.none { it in HAVE } }
            .filter { h -> words(h.title).let { t -> words.all { it in t } && excluded.none { it in t } } }
            .filter { h -> criteria.minSize?.let { h.size >= it } ?: true }
            .filter { h -> criteria.maxSize?.let { h.size <= it } ?: true }
            .filter { h -> criteria.release.keeps(h.title) }
            .filter { h -> episodeMatches(h.title, criteria) }
            .filter { h -> criteria.exact == null || fr.lillite.partage.core.ExactMatch.keeps(h.title, exactQuery(match, criteria)) }
            .mapNotNull { h ->
                val link = h.links.filter { autoAllowed(it.origin) }.maxByOrNull { it.sources } ?: return@mapNotNull null
                // the link taken must have the sources asked for, not only the whole result
                Pick(h, link).takeIf { link.sources >= criteria.minSources.coerceAtLeast(1) }
            }
            .maxWithOrNull(compareBy<Pick> { it.hit.completeSources }.thenBy { it.hit.sources })
    }

    private fun exactQuery(match: String, c: Criteria) =
        fr.lillite.partage.core.SearchQuery(match, season = c.season ?: 0, episode = c.episode ?: 0, exact = c.exact)

    /** For an episode: the name announces that very episode (not the whole season, not another one). */
    fun episodeMatches(title: String, c: Criteria): Boolean {
        val season = c.season ?: return true
        val eps = fr.lillite.partage.core.Classifier.classify(title).episodes
        val inSeason = eps[season] ?: return false
        return c.episode == null || c.episode in inSeason
    }

    /** Lower case, accents and apostrophes removed (« Grey's » = « Greys »), split on anything that is not a letter or a digit. */
    fun words(s: String): Set<String> =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("['’`]"), "")
            .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

    /**
     * The words every name must hold, and those it must not, from a wish written like a search:
     * « NOT cam » excludes « cam »; a group with OR (« (voyage OR trip) ») asks none of its words
     * (either may be missing); AND, OR and a show's year in brackets (« Doctor Who (2005) ») are
     * not words of the name.
     */
    fun required(match: String): Pair<Set<String>, Set<String>> {
        var s = match.replace(Regex("\\s*\\((?:19|20)\\d\\d\\)\\s*$"), " ")
        val excluded = HashSet<String>()
        // NOT followed by a group or a word
        s = Regex("\\bNOT\\s+(\\([^)]*\\)|\"[^\"]*\"|\\S+)").replace(s) { m -> excluded += words(m.groupValues[1]); " " }
        // groups with alternatives, and words on either side of a bare OR
        s = Regex("\\([^)]*\\bOR\\b[^)]*\\)").replace(s, " ")
        s = Regex("\\S+\\s+OR\\s+\\S+(?:\\s+OR\\s+\\S+)*").replace(s, " ")
        s = Regex("\\bAND\\b").replace(s, " ")
        return words(s) to (excluded - words(s))
    }
}
