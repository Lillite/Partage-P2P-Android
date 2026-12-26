package fr.lillite.partage.core

import java.util.concurrent.ConcurrentHashMap

/**
 * A set of phrases found in a text in one pass, whatever their number, case ignored as Kotlin's
 * `RegexOption.IGNORE_CASE` ignores it (Unicode). It replaces a regular expression made of
 * thousands of alternatives (one per torrent, shared file or private tracker): such a pattern
 * tries every phrase at every character, so a journal of several days took minutes to clean.
 * Here, a tree of the phrases is walked from each character, which costs the length of the
 * phrase being matched, not the number of phrases. Phrases can be added at any time.
 *
 * Matches that overlap or nest become one span: a phrase is never left half visible because
 * another one started inside it.
 *
 * Safe across threads: one thread may add while others search (the journal of several days is
 * cleaned by several threads, JD-32); a search sees every phrase added before it started.
 */
class PhraseSet(phrases: Collection<String> = emptyList(), private val wholeWords: Boolean = false) {
    private class Node {
        @Volatile var next: ConcurrentHashMap<Char, Node>? = null

        @Volatile var end = false
    }

    private val root = Node()

    /** Number of distinct phrases, after folding. */
    @Volatile var size = 0
        private set

    init {
        phrases.forEach(::add)
    }

    /** Adds [phrase] as it is (callers trim and drop the short ones); an empty phrase is ignored. */
    @Synchronized fun add(phrase: String) {
        if (phrase.isEmpty()) return
        var n = root
        for (c in phrase) {
            val k = fold(c)
            val map = n.next ?: ConcurrentHashMap<Char, Node>(4).also { n.next = it }
            n = map.getOrPut(k) { Node() }
        }
        if (!n.end) { n.end = true; size++ }
    }

    /** The spans of [text] covered by phrases, in order, overlapping ones merged; [IntRange.last] included. */
    fun spans(text: String): List<IntRange> {
        if (size == 0 || text.isEmpty()) return emptyList()
        val out = ArrayList<IntRange>(2)
        var start = -1
        var stop = -1
        for (i in text.indices) {
            val end = longestAt(text, i)
            if (end < 0) continue
            if (start >= 0 && i <= stop) {
                stop = maxOf(stop, end)
            } else {
                if (start >= 0) out += start..stop
                start = i
                stop = end
            }
        }
        if (start >= 0) out += start..stop
        return out
    }

    /** Where the longest phrase starting at [i] ends (included), or -1. */
    private fun longestAt(text: String, i: Int): Int {
        var n = root.next?.get(fold(text[i])) ?: return -1
        if (wholeWords && i > 0 && isWordChar(Character.codePointBefore(text, i))) return -1
        var j = i
        var best = -1
        while (true) {
            if (n.end && endsWord(text, j)) best = j
            n = (if (j + 1 < text.length) n.next?.get(fold(text[j + 1])) else null) ?: return best
            j++
        }
    }

    /** A phrase ending at [j] ends a word too, when whole words are asked. */
    private fun endsWord(text: String, j: Int): Boolean = !wholeWords || j + 1 >= text.length || !isWordChar(Character.codePointAt(text, j + 1))

    /** [text] with each span given to [replace] (it gets the text of the span). */
    fun replace(text: String, replace: (String) -> String): String {
        val spans = spans(text)
        if (spans.isEmpty()) return text
        val b = StringBuilder(text.length)
        var at = 0
        for (r in spans) {
            b.append(text, at, r.first).append(replace(text.substring(r.first, r.last + 1)))
            at = r.last + 1
        }
        return b.append(text, at, text.length).toString()
    }

    private companion object {
        /** The same folding as a case-insensitive Unicode regular expression: upper then lower case. */
        fun fold(c: Char): Char = Character.toLowerCase(Character.toUpperCase(c))

        /** A letter or a number (`\p{L}` or `\p{N}`): a whole phrase may not touch one. */
        fun isWordChar(cp: Int): Boolean = Character.isLetter(cp) || when (Character.getType(cp).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> false
        }
    }
}
