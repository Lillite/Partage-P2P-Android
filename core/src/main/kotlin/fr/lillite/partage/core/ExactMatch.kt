package fr.lillite.partage.core

import fr.lillite.partage.core.search.Wishlist
import java.text.Normalizer

/** How exact a search is (OE-54, OE-65). */
enum class ExactMode {
    /** The words typed, in that order, one after the other (the default). */
    PHRASE,

    /** Every word typed, in any order. */
    ALL_WORDS,

    /** For a work: the title read in the release name is one of the work's titles (as Radarr and Sonarr do). */
    SAME_TITLE,
}

/**
 * A search that keeps only the results holding what was typed (OE-53 to OE-59): whole words (« star »
 * does not find « stars »), case, accents and the separators of release names left aside unless
 * [caseSensitive] or [accents] says otherwise (OE-55).
 */
data class ExactSearch(
    val mode: ExactMode = ExactMode.PHRASE,
    val caseSensitive: Boolean = false,
    val accents: Boolean = false,
) {
    /** One word to keep it (history, saved searches, wishes): « PHRASE », « ALL_WORDS+case+accents »… */
    val code: String get() = buildString {
        append(mode.name)
        if (caseSensitive) append("+case")
        if (accents) append("+accents")
    }

    companion object {
        /** The search a [code] names; null for "" or a word that names none (not exact). */
        fun of(code: String?): ExactSearch? {
            val parts = code?.split('+')?.filter { it.isNotBlank() }.orEmpty()
            val mode = parts.firstOrNull()?.let { m -> ExactMode.entries.firstOrNull { it.name == m } } ?: return null
            return ExactSearch(mode, "case" in parts, "accents" in parts)
        }
    }
}

/**
 * The check of an exact search, made on the phone for every result whatever its network (OE-57):
 * many sites ignore quotes, so nothing is left to them.
 */
object ExactMatch {
    private val APOSTROPHES = Regex("['’`ʼ]")
    private val SEPARATORS = Regex("""[^\p{L}\p{N}]+""")
    private val MARKS = Regex("""\p{M}+""")
    private val EPISODE_SUFFIX = Regex("""\s+S\d{1,3}(?:E\d{1,4})?\s*$""", RegexOption.IGNORE_CASE)

    /**
     * The words of [s] as they are compared: split on anything that is not a letter or a digit (points,
     * dashes, brackets of release names), lower case and without accents unless [o] keeps them. With
     * [joinApostrophes], « Grey's » is one word « greys », else two (« grey », « s »).
     */
    fun words(s: String, o: ExactSearch = ExactSearch(), joinApostrophes: Boolean = false): List<String> {
        var t = if (joinApostrophes) APOSTROPHES.replace(s, "") else s
        if (!o.accents) t = foldLigatures(MARKS.replace(Normalizer.normalize(t, Normalizer.Form.NFD), ""))
        if (!o.caseSensitive) t = t.lowercase()
        return t.split(SEPARATORS).filter { it.isNotEmpty() }
    }

    /** « Cœur » is written « Coeur » in release names: the ligatures count as their letters when accents are left aside. */
    private fun foldLigatures(t: String): String =
        if (t.none { it in LIGATURES }) t else buildString { for (c in t) append(LIGATURES[c] ?: c.toString()) }

    private val LIGATURES = mapOf('œ' to "oe", 'Œ' to "OE", 'æ' to "ae", 'Æ' to "AE", 'ß' to "ss")

    /**
     * True when [title] holds [phrase] as [o] asks: in a row, or every word in any order. A phrase with
     * no letter or digit (« & », « - ») asks for nothing: it keeps every title.
     */
    fun holds(title: String, phrase: String, o: ExactSearch = ExactSearch()): Boolean {
        if (words(phrase, o).isEmpty() && words(phrase, o, true).isEmpty()) return true
        // apostrophes are kept, dropped or turned into points by the release makers: either way counts
        for (join in listOf(false, true)) {
            val want = words(phrase, o, join)
            if (want.isEmpty()) continue
            for (tJoin in listOf(false, true)) {
                val have = words(title, o, tJoin)
                if (if (o.mode == ExactMode.ALL_WORDS) have.containsAll(want) else inARow(have, want)) return true
            }
        }
        return false
    }

    private fun inARow(have: List<String>, want: List<String>): Boolean {
        if (want.size > have.size) return false
        for (i in 0..have.size - want.size) if ((want.indices).all { have[i + it] == want[it] }) return true
        return false
    }

    /**
     * OE-65: the title read in the release name ([Classifier]) is [title], once articles, punctuation,
     * accents and case are left aside; the years, when both are known, one year apart at most. A name
     * that cannot be read is checked as [ExactMode.PHRASE].
     */
    fun sameTitle(release: String, title: String, year: Int?, o: ExactSearch = ExactSearch()): Boolean {
        val c = Classifier.classify(release)
        val base = c.baseTitle?.takeIf { it.isNotBlank() } ?: return holds(release, title, o.copy(mode = ExactMode.PHRASE))
        if (year != null && c.year != null && kotlin.math.abs(year - c.year) > 1) return false
        fun clean(t: String) = listOf(false, true).map { j -> words(TitleVariants.withoutArticle(t) ?: t, o, j) }
        return clean(base).any { b -> clean(title).any { it == b } }
    }

    /** The titles an exact search checks: the text and the other titles of the work, without « S01E02 ». */
    fun titles(q: SearchQuery): List<String> =
        (listOf(q.text) + q.variants).map { if (q.season > 0) EPISODE_SUFFIX.replace(it, "") else it }
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /**
     * Whether an exact search [q] keeps the result named [title] (true when [q] is not exact). With
     * operators (OE-58), AND, OR and NOT keep their meaning and each word or quoted phrase is checked as
     * whole words; otherwise one of [titles] is enough (OE-59). A season and an episode are checked
     * apart, from the release name.
     */
    fun keeps(title: String, q: SearchQuery): Boolean {
        val o = q.exact ?: return true
        if (q.season > 0 && !Wishlist.episodeMatches(title, Wishlist.Criteria(season = q.season, episode = q.episode.takeIf { it > 0 }))) return false
        if (q.advanced) return expr(q.expr, title, o)
        return titles(q).any { t ->
            if (o.mode == ExactMode.SAME_TITLE) sameTitle(title, t, q.ids.year, o) else holds(title, t, o)
        }
    }

    private fun expr(e: SearchExpr, title: String, o: ExactSearch): Boolean = when (e) {
        // a quoted phrase stays a phrase, even with « every word »
        is SearchExpr.Term -> e.text.isBlank() || holds(title, e.text, o.copy(mode = ExactMode.PHRASE))

        is SearchExpr.And -> e.items.all { expr(it, title, o) }

        is SearchExpr.Or -> e.items.any { expr(it, title, o) }

        is SearchExpr.Not -> (e.base?.let { expr(it, title, o) } ?: true) && !expr(e.excluded, title, o)
    }

    /** How many of [titles] an exact search [q] leaves out (OE-60). */
    fun hidden(titles: List<String>, q: SearchQuery): Int = if (q.exact == null) 0 else titles.count { !keeps(it, q) }
}
