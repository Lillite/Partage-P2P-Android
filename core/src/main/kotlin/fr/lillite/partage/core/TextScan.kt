package fr.lillite.partage.core

/**
 * Cheap tests run on a line before a costly pattern (JD-31): each one says yes whenever the
 * pattern could match, so skipping the pattern on a no never changes the result. A journal of
 * several days has hundreds of thousands of lines, and most of them hold none of what the
 * patterns look for.
 */
internal object TextScan {
    /** A run of [n] characters or more that all pass [ok]. */
    fun hasRun(s: String, n: Int, ok: (Char) -> Boolean): Boolean {
        if (s.length < n) return false
        var run = 0
        for (c in s) {
            run = if (ok(c)) run + 1 else 0
            if (run >= n) return true
        }
        return false
    }

    fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    fun isBase32(c: Char) = c in 'A'..'Z' || c in '2'..'7'

    /** A dot then two ASCII letters, as every host name ends: addresses in numbers have none. */
    fun hasDotThenLetters(s: String): Boolean {
        var i = s.indexOf('.')
        while (i >= 0 && i + 2 < s.length) {
            if (isAsciiLetter(s[i + 1]) && isAsciiLetter(s[i + 2])) return true
            i = s.indexOf('.', i + 1)
        }
        return false
    }

    /** Upper then lower case, as a Unicode case-insensitive pattern compares two letters. */
    fun fold(c: Char): Char = Character.toLowerCase(Character.toUpperCase(c))

    private fun isAsciiLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'

    /**
     * True when one of [words] is followed, after the rest of its letters, an optional quote and
     * spaces, by « = » or « : », as the secret patterns of [Journal.redact] need.
     */
    fun mayNameSecret(s: String, words: List<String>): Boolean {
        // folded char by char (the same length as [s], so the positions stay those of [s]), as a
        // Unicode case-insensitive pattern folds: « ſ » is « s » and the Kelvin sign « k » on Android
        val low = CharArray(s.length) { i -> fold(s[i]) }.concatToString()
        return words.any { w ->
            var at = low.indexOf(w)
            while (at >= 0 && !valueFollows(s, at + w.length)) at = low.indexOf(w, at + 1)
            at >= 0
        }
    }

    /** From [from]: letters or « _ », an optional quote, spaces, then « = » or « : ». */
    private fun valueFollows(s: String, from: Int): Boolean {
        var i = from
        while (i < s.length && (s[i].isLetter() || s[i] == '_')) i++
        if (i < s.length && (s[i] == '"' || s[i] == '\'')) i++
        while (i < s.length && (s[i].isWhitespace() || Character.isSpaceChar(s[i]))) i++
        return i < s.length && (s[i] == '=' || s[i] == ':')
    }
}

/** The cheap tests of the number patterns (JD-31): IPv4 addresses and eD2k client ids. */
internal object NumberScan {
    /** Any decimal digit: `\d` is ASCII on a computer, but every script's digits under Android's ICU. */
    private fun isDigit(c: Char) = Character.isDigit(c)

    /** A number may start at [i]: a digit, not right after a digit or a dot (the look-behind of the IPv4 pattern). */
    private fun startsNumber(s: String, i: Int): Boolean = isDigit(s[i]) && (i == 0 || !(isDigit(s[i - 1]) || s[i - 1] == '.'))

    /**
     * What the IPv4 pattern (`(?<![\d.])\d+(?:\.\d+){3,}`) replaces, found by hand: four numbers
     * and more joined by dots, never right after a digit or a dot, each dot followed by a digit.
     * The pattern tried its look-behind at every character, and most journal lines hold « 0.0.0.0 ».
     */
    fun replaceDottedNumbers(s: String, replace: (String) -> String): String {
        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        while (i < s.length) {
            if (!startsNumber(s, i)) { i++; continue }
            val j = dottedEnd(s, i)
            if (j > 0) {
                val b = out ?: StringBuilder(s.length + 16).also { out = it }
                b.append(s, copied, i).append(replace(s.substring(i, j)))
                copied = j
                i = j
            } else {
                i = -j
            }
        }
        return out?.append(s, copied, s.length)?.toString() ?: s
    }

    /** After the number at [i]: its end when four numbers or more are joined by dots, else minus where it ends. */
    private fun dottedEnd(s: String, i: Int): Int {
        var j = skipDigits(s, i)
        var groups = 0
        while (j + 1 < s.length && s[j] == '.' && isDigit(s[j + 1])) {
            j = skipDigits(s, j + 1)
            groups++
        }
        return if (groups >= DOTS) j else -j
    }

    private fun skipDigits(s: String, from: Int): Int {
        var j = from
        while (j < s.length && isDigit(s[j])) j++
        return j
    }

    /** Between « id » and its number in the client id pattern: letters (« haute »), spaces, « = » or « : ». */
    private fun isIdGap(c: Char) = c.isLetter() || c.isWhitespace() || c == '=' || c == ':'

    /** « i » or « I » then « d » or « D » at [i], as the case-insensitive (ASCII) pattern reads them. */
    private fun isId(s: String, i: Int) = TextScan.fold(s[i]) == 'i' && TextScan.fold(s[i + 1]) == 'd'

    /** An « id » followed, after its gap, by a digit, as the client id pattern needs: « Android » or « video » alone are not. */
    fun mayHoldClientId(s: String): Boolean {
        for (at in 0 until s.length - 1) {
            if (!isId(s, at)) continue
            var i = at + 2
            while (i < s.length && isIdGap(s[i])) i++
            if (i < s.length && isDigit(s[i])) return true
        }
        return false
    }

    /** Four numbers or more make an IPv4 address in the pattern: three dots. */
    private const val DOTS = 3
}
