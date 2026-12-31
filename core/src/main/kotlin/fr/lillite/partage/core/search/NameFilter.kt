package fr.lillite.partage.core.search

import fr.lillite.partage.core.ExactMatch

/**
 * OE-66: « the names must hold » of the filters panel, applied to the results on the screen only
 * (never sent to a site), as qBittorrent's results filter: every word, in any order, or with [regex] a
 * regular expression (case left aside). An expression that does not compile keeps every result and says
 * why in [error]; one that takes too long on a name ([BUDGET_MS]) keeps that name, so that a trapped
 * expression never freezes the list.
 */
class NameFilter(val text: String, val regex: Boolean = false) {
    private val pattern: Regex? = if (!regex || text.isBlank()) null else runCatching { Regex(text, RegexOption.IGNORE_CASE) }.getOrNull()

    /** Why the expression cannot be used (null when it can, or when it is not an expression). */
    val error: String? = if (!regex || text.isBlank()) null else runCatching { Regex(text) }.exceptionOrNull()?.let { it.message ?: "?" }

    /** True once the expression has taken too long on a name: from then on it keeps every name. */
    @Volatile
    var tooSlow: Boolean = false
        private set

    /** Off for a blank text, a broken expression, or words with no letter or digit (« - » asks for nothing). */
    val active: Boolean get() = text.isNotBlank() && error == null && (regex || ExactMatch.words(text).isNotEmpty())

    fun keeps(name: String): Boolean {
        if (!active || tooSlow) return true
        val p = pattern ?: return ExactMatch.holds(name, text, fr.lillite.partage.core.ExactSearch(fr.lillite.partage.core.ExactMode.ALL_WORDS))
        // one name over the budget stops the expression for the whole list: never 20 ms times thousands of names
        return runCatching { p.containsMatchIn(Deadline(name, System.nanoTime() + BUDGET_MS * 1_000_000)) }
            .getOrElse {
                tooSlow = true
                true
            }
    }

    /** The name, read by the expression, until the time is up (then the reading stops it). */
    private class Deadline(private val s: CharSequence, private val until: Long) : CharSequence {
        override val length: Int get() = s.length
        override fun get(index: Int): Char {
            if (System.nanoTime() > until) throw TooLong()
            return s[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = Deadline(s.subSequence(startIndex, endIndex), until)
        override fun toString(): String = s.toString()
    }

    private class TooLong : RuntimeException()

    companion object {
        const val BUDGET_MS = 20L
    }
}
