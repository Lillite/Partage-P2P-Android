package fr.lillite.partage.core.feed

import fr.lillite.partage.core.SearchExpr
import fr.lillite.partage.core.normalize

/**
 * The search of the Flux (FX-2): it looks only in the items already received, never on a
 * site. Words side by side must all be there, "quotes" keep a phrase, a leading minus excludes
 * a word (-cam), a star or a question mark is a joker (spider*, spid?r: the word up to it), and
 * eMule's AND / OR / NOT work as in the Recherche.
 */
object FeedSearch {
    /** The parsed text, or null when it is empty (everything matches). */
    fun parse(text: String): SearchExpr? {
        val t = translate(text).trim()
        return if (t.isEmpty()) null else SearchExpr.parse(t)
    }

    fun matches(expr: SearchExpr?, item: FeedItem): Boolean = expr == null || expr.matches(item.searchable)

    /** « -word » becomes « NOT word », jokers go (a word already matches its longer forms). */
    internal fun translate(text: String): String {
        val out = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> { quoted = !quoted; out.append(c) }
                !quoted && c == '-' && (i == 0 || text[i - 1].isWhitespace()) && i + 1 < text.length && !text[i + 1].isWhitespace() ->
                    out.append(if (out.isBlank()) "NOT " else " NOT ")
                // a joker: the word up to it (a word already matches its longer forms), the rest dropped
                !quoted && (c == '*' || c == '?') -> while (i + 1 < text.length && !text[i + 1].isWhitespace() && text[i + 1] != '"') i++
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    /**
     * Where to colour [title] (FX-8): the ranges of each word or phrase of [words] found in it,
     * accents and case ignored, merged when they overlap.
     */
    fun highlights(title: String, words: List<String>): List<IntRange> {
        if (words.isEmpty() || title.isEmpty()) return emptyList()
        // the normalized form of each character, to find a word whatever its accents and case
        val chars = title.map { normalize(it.toString()).ifEmpty { " " } }
        val flat = StringBuilder()
        val origin = ArrayList<Int>()
        chars.forEachIndexed { i, s -> s.forEach { ch -> flat.append(ch); origin += i } }
        val found = ArrayList<IntRange>()
        words.map { normalize(it) }.filter { it.isNotEmpty() }.forEach { w ->
            var from = 0
            while (true) {
                val at = flat.indexOf(w, from)
                if (at < 0) break
                found += origin[at]..origin[at + w.length - 1]
                from = at + w.length
            }
        }
        return found.sortedBy { it.first }.fold(ArrayList()) { acc, r ->
            val last = acc.lastOrNull()
            if (last != null && r.first <= last.last + 1) acc[acc.size - 1] = last.first..maxOf(last.last, r.last) else acc += r
            acc
        }
    }
}
