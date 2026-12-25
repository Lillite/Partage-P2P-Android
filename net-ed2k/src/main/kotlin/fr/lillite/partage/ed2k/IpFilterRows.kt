package fr.lillite.partage.ed2k

/**
 * Reading of an IP filter list without filling the heap (ticket #326).
 *
 * eMule's list is about 11 MB of text and 200 000 lines. It used to be turned into one String of
 * the whole file (22 MB of chars), read with a regular expression (a matcher, a match and five
 * strings per address) into one Triple and two boxed Longs per line, then sorted through boxed
 * lists. On Android 17 the robot's monkey saw the heap rise from 50 to 185 MB in a few seconds
 * while the list was read, and once run out of its 192 MB. Here the bytes are read line by line,
 * the addresses by hand, the ranges kept in primitive arrays and sorted on an IntArray.
 * What is accepted, skipped and kept is exactly what the former reading did.
 */
internal object IpFilterRows {
    private const val INITIAL = 1024
    private const val MAX_PART = 255

    /** Ranges as read, in file order: start, end and the index of their description in [names]. */
    class Rows {
        var s = LongArray(INITIAL)
        var e = LongArray(INITIAL)
        var r = IntArray(INITIAL)
        var n = 0
        val names = ArrayList<String>()
        private val index = HashMap<String, Int>() // one String per distinct description

        fun add(a: Long, z: Long, why: String) {
            if (n == s.size) {
                val m = n * 2
                s = s.copyOf(m)
                e = e.copyOf(m)
                r = r.copyOf(m)
            }
            s[n] = a
            e[n] = z
            r[n] = index.getOrPut(why) {
                names.add(why)
                names.size - 1
            }
            n++
        }
    }

    /** The ranges of [text] blocked at [level] (ipfilter.dat or PeerGuardian P2P); bad lines are skipped. */
    fun read(text: ByteArray, level: Int): Rows {
        val rows = Rows()
        var from = 0
        var i = 0
        val size = text.size
        // Lines end at \r\n, \n or \r, as String.lineSequence() cut them.
        while (i <= size) {
            if (i == size || text[i] == LF || text[i] == CR) {
                if (i > from) readLine(String(text, from, i - from, Charsets.ISO_8859_1), level, rows)
                if (crlf(text, i)) i++
                from = i + 1
            }
            i++
        }
        return rows
    }

    private fun crlf(text: ByteArray, i: Int) = i + 1 < text.size && text[i] == CR && text[i + 1] == LF

    /** One line, read as the former regular expression read it. */
    internal fun readLine(raw: String, level: Int, rows: Rows) {
        val line = raw.trim()
        if (line.isEmpty() || line[0] == '#' || line.startsWith("//")) return
        val first = findAddress(line, 0)
        val second = first?.let { findAddress(line, it.end) }
        if (first == null || second == null || !inOrder(first, second)) return
        val why = description(line, first.start, second.end, level) ?: return
        rows.add(first.value, second.value, why.take(IpFilter.MAX_REASON))
    }

    /** Two valid addresses, the end not before the start (an invalid end is -1: below any start). */
    private fun inOrder(first: Found, second: Found) = first.value >= 0 && second.value >= first.value

    /** The description of a range line, or null when its level lets the range through. */
    private fun description(line: String, firstIp: Int, afterSecond: Int, level: Int): String? {
        if (firstIp > 0 && colonBefore(line, firstIp)) {
            // P2P: "description:a.b.c.d-e.f.g.h"
            return line.substring(0, line.lastIndexOf(':', firstIp)).trim()
        }
        // ipfilter.dat: "a - z , level , description", cut at the first two commas after z
        val c1 = line.indexOf(',', afterSecond)
        val c2 = if (c1 < 0) -1 else line.indexOf(',', c1 + 1)
        val lvl = if (c1 < 0) 0 else line.substring(c1 + 1, if (c2 < 0) line.length else c2).trim().toIntOrNull() ?: 0
        if (lvl >= level) return null
        return if (c2 < 0) "" else trimmed(line, c2 + 1, line.length)
    }

    /** Whether the text before [end], spaces left out, ends with ':' (the P2P form). */
    private fun colonBefore(line: String, end: Int): Boolean {
        var k = end - 1
        while (k >= 0 && line[k].isWhitespace()) k--
        return k >= 0 && line[k] == ':'
    }

    /** line[from, to) without the spaces around it, as one String. */
    private fun trimmed(line: String, from: Int, to: Int): String {
        var a = from
        var b = to
        while (a < b && line[a].isWhitespace()) a++
        while (b > a && line[b - 1].isWhitespace()) b--
        return line.substring(a, b)
    }

    /** An address found in a line: where it starts, where it ends (exclusive), its value (-1 above 255). */
    internal class Found(val start: Int, val end: Int, val value: Long)

    /**
     * The first « d.d.d.d » at or after [from], each part one to three ASCII digits, as the
     * expression `(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})` finds it: the first three parts are
     * whole runs of digits followed by a dot, the last one its first three digits. Its value is -1
     * when a part is above 255 (the line is then skipped, as before).
     */
    internal fun findAddress(line: String, from: Int): Found? {
        var p = from
        while (p < line.length) {
            if (isDigit(line[p])) addressAt(line, p)?.let { return it }
            p++
        }
        return null
    }

    private fun addressAt(line: String, start: Int): Found? {
        var p = start
        var value = 0L
        var tooBig = false
        for (part in 0 until 4) {
            var digits = 0
            var v = 0
            while (digits < 3 && p < line.length && isDigit(line[p])) {
                v = v * 10 + (line[p] - '0')
                p++
                digits++
            }
            if (digits == 0) return null
            if (part < 3) {
                if (p >= line.length || line[p] != '.') return null
                p++
            }
            if (v > MAX_PART) tooBig = true
            value = (value shl 8) or v.toLong()
        }
        return Found(start, p, if (tooBig) -1 else value)
    }

    private fun isDigit(c: Char) = c in '0'..'9'

    /**
     * Sorted by start (equal starts in file order), overlapping or touching ranges merged, the
     * first description kept: the arrays the filter searches.
     */
    fun merge(rows: Rows): Triple<LongArray, LongArray, Array<String>> {
        val order = GeoIpRows.stableOrder(rows.n) { x, y -> rows.s[x].compareTo(rows.s[y]) }
        val ss = LongArray(rows.n)
        val ee = LongArray(rows.n)
        val rr = IntArray(rows.n)
        var n = 0
        for (i in order) {
            val a = rows.s[i]
            val z = rows.e[i]
            if (n > 0 && a <= ee[n - 1] + 1) {
                if (z > ee[n - 1]) ee[n - 1] = z
            } else {
                ss[n] = a
                ee[n] = z
                rr[n] = rows.r[i]
                n++
            }
        }
        return Triple(ss.copyOf(n), ee.copyOf(n), Array(n) { rows.names[rr[it]] })
    }

    private const val LF = '\n'.code.toByte()
    private const val CR = '\r'.code.toByte()
}
