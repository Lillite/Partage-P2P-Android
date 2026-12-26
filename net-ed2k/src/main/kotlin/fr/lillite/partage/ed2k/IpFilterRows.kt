package fr.lillite.partage.ed2k

import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Reading of an IP filter list without filling the heap (ticket #326).
 *
 * The list the filter downloads is about 50 MB of text once unzipped, and several hundred
 * thousand lines, most with their own description. It used to be held whole in memory, then turned
 * into one String of the whole file, read with a regular expression (a matcher, a match and five
 * strings per address) into one Triple, two boxed Longs and one String per line, sorted through boxed
 * lists, and kept as one String per range. On Android 17 the robot's monkey saw the heap pass
 * 190 MB while the list was read, beyond the emulator's 192 MB limit.
 *
 * Here the list is streamed line by line from the file, read on its bytes (ISO-8859-1: one byte is one
 * character), the ranges kept in primitive arrays, the descriptions in one block of bytes with a
 * table of offsets, and sorted on an IntArray. What is accepted, skipped and kept is exactly what the
 * former reading did (the test keeps the former reading as its reference).
 */
internal object IpFilterRows {
    private const val INITIAL = 1024
    private const val MASK = 0xFFFFFFFFL
    private const val MAX_PART = 255
    private const val CHUNK = 1 shl 16
    private const val LF = '\n'.code.toByte()
    private const val CR = '\r'.code.toByte()
    private const val COLON = ':'.code.toByte()
    private const val COMMA = ','.code.toByte()
    private const val DOT = '.'.code.toByte()
    private const val HASH = '#'.code.toByte()
    private const val SLASH = '/'.code.toByte()

    /** Distinct descriptions, ISO-8859-1 bytes one after the other: no String object for each. */
    class Reasons(val bytes: ByteArray, val offsets: IntArray) {
        val size: Int get() = offsets.size - 1

        fun get(i: Int): String = String(bytes, offsets[i], offsets[i + 1] - offsets[i], Charsets.ISO_8859_1)

        companion object {
            val EMPTY = Reasons(ByteArray(0), IntArray(1))
        }
    }

    /** The filter as it is searched: sorted, merged ranges (unsigned 32-bit values) and their descriptions. */
    class Table(val starts: IntArray, val ends: IntArray, val reason: IntArray, val reasons: Reasons) {
        val size: Int get() = starts.size

        fun start(i: Int): Long = starts[i].toLong() and MASK

        fun end(i: Int): Long = ends[i].toLong() and MASK

        fun why(i: Int): String = reasons.get(reason[i])
        companion object {
            private const val MASK = 0xFFFFFFFFL
            val EMPTY = Table(IntArray(0), IntArray(0), IntArray(0), Reasons.EMPTY)
        }
    }

    /** Descriptions being read: each distinct one once, found again through an open hash table. */
    private class ReasonsBuilder {
        var bytes = ByteArray(CHUNK)
        var length = 0
        var offsets = IntArray(INITIAL).also { it[0] = 0 }
        var count = 0
        private var slots = IntArray(INITIAL * 2) // index + 1 of a description, 0 when free

        fun indexOf(src: ByteArray, from: Int, len: Int): Int {
            if (count * 2 >= slots.size) grow()
            val mask = slots.size - 1
            var at = hash(src, from, len) and mask
            while (true) {
                val k = slots[at]
                if (k == 0) {
                    slots[at] = add(src, from, len) + 1
                    return count - 1
                }
                if (same(k - 1, src, from, len)) return k - 1
                at = (at + 1) and mask
            }
        }

        private fun add(src: ByteArray, from: Int, len: Int): Int {
            if (length + len > bytes.size) bytes = bytes.copyOf(maxOf(grown(bytes.size), length + len))
            System.arraycopy(src, from, bytes, length, len)
            length += len
            if (count + 2 > offsets.size) offsets = offsets.copyOf(grown(offsets.size))
            offsets[++count] = length
            return count - 1
        }

        private fun same(i: Int, src: ByteArray, from: Int, len: Int): Boolean {
            val a = offsets[i]
            if (offsets[i + 1] - a != len) return false
            for (k in 0 until len) if (bytes[a + k] != src[from + k]) return false
            return true
        }

        /** The hash table is only needed while reading: dropped before the merge copies the descriptions. */
        fun dropIndex() {
            slots = IntArray(0)
        }

        private fun grow() {
            val next = IntArray(slots.size * 2)
            val mask = next.size - 1
            for (i in 0 until count) {
                var at = hash(bytes, offsets[i], offsets[i + 1] - offsets[i]) and mask
                while (next[at] != 0) at = (at + 1) and mask
                next[at] = i + 1
            }
            slots = next
        }

        private fun hash(src: ByteArray, from: Int, len: Int): Int {
            var h = len
            for (k in from until from + len) h = h * 31 + src[k]
            return h xor (h ushr 16)
        }
    }

    /**
     * Ranges as read, in file order: start, end (unsigned 32 bits) and the index of their description.
     * [merge] consumes them: they are released as soon as the table is built.
     */
    class Rows internal constructor() {
        internal var s = IntArray(INITIAL)
        internal var e = IntArray(INITIAL)
        internal var r = IntArray(INITIAL)
        var n = 0
        private val names = ReasonsBuilder()

        internal fun add(a: Long, z: Long, src: ByteArray, from: Int, len: Int) {
            if (n == s.size) {
                val m = grown(n)
                s = s.copyOf(m)
                e = e.copyOf(m)
                r = r.copyOf(m)
            }
            s[n] = a.toInt()
            e[n] = z.toInt()
            r[n] = names.indexOf(src, from, len)
            n++
        }

        fun start(i: Int): Long = s[i].toLong() and MASK

        fun end(i: Int): Long = e[i].toLong() and MASK

        /** Everything but the descriptions, once the merge has read it (#326: a list of 600 000 lines). */
        internal fun releaseRanges() {
            s = IntArray(0)
            e = IntArray(0)
            r = IntArray(0)
            n = 0
            names.dropIndex()
        }

        /** The description of row [i], for [IpFilter.parse] and the tests. */
        fun why(i: Int): String {
            val k = r[i]
            return String(names.bytes, names.offsets[k], names.offsets[k + 1] - names.offsets[k], Charsets.ISO_8859_1)
        }

        internal fun reasonBytes() = names.bytes

        internal fun reasonOffsets() = names.offsets

        internal fun reasonCount() = names.count
    }

    fun read(text: ByteArray, level: Int): Rows = read(ByteArrayInputStream(text), level)

    /**
     * The ranges of [input] blocked at [level] (ipfilter.dat or PeerGuardian P2P), bad lines skipped.
     * Lines end at \r\n, \n or \r, as String.lineSequence() cut them; only the current line is held.
     */
    fun read(input: InputStream, level: Int): Rows {
        val rows = Rows()
        val line = LineReader(rows, level)
        val chunk = ByteArray(CHUNK)
        var lastCr = false
        while (true) {
            val got = input.read(chunk)
            if (got < 0) break
            for (k in 0 until got) {
                val b = chunk[k]
                when {
                    b == LF && lastCr -> lastCr = false // the \n of a \r\n: the line already ended

                    b == LF || b == CR -> {
                        line.end()
                        lastCr = b == CR
                    }

                    else -> {
                        line.add(b)
                        lastCr = false
                    }
                }
            }
        }
        line.end()
        return rows
    }

    /** The current line's bytes, read when it ends. */
    private class LineReader(private val rows: Rows, private val level: Int) {
        var buf = ByteArray(256)
        var len = 0

        fun add(b: Byte) {
            if (len == buf.size) buf = buf.copyOf(buf.size * 2)
            buf[len++] = b
        }

        fun end() {
            if (len > 0) readLine(buf, len, level, rows)
            len = 0
        }
    }

    /** One line, read as the former regular expression read it (bytes [0, length) of [raw]). */
    internal fun readLine(raw: ByteArray, length: Int, level: Int, rows: Rows) {
        var from = 0
        var to = length
        while (from < to && IsoLine.isWs(raw[from])) from++
        while (to > from && IsoLine.isWs(raw[to - 1])) to--
        if (skipped(raw, from, to)) return
        val scan = Scan(raw, from, to)
        if (!scan.twoAddresses()) return
        val why = description(raw, from, to, scan, level) ?: return
        rows.add(scan.first, scan.second, raw, why.first, minOf(why.second, IpFilter.MAX_REASON))
    }

    private fun skipped(raw: ByteArray, from: Int, to: Int): Boolean =
        from == to || raw[from] == HASH || (to - from >= 2 && raw[from] == SLASH && raw[from + 1] == SLASH)

    /**
     * Where the description is (start, length) in the trimmed line [from, to), or null when its
     * level lets the range through.
     */
    private fun description(raw: ByteArray, from: Int, to: Int, scan: Scan, level: Int): Pair<Int, Int>? {
        if (scan.firstAt > from && colonBefore(raw, from, scan.firstAt)) {
            // P2P: "description:a.b.c.d-e.f.g.h"
            var colon = scan.firstAt
            while (raw[colon] != COLON) colon--
            return IsoLine.trimmed(raw, from, colon)
        }
        // ipfilter.dat: "a - z , level , description", cut at the first two commas after z
        val c1 = IsoLine.indexOf(raw, COMMA, scan.secondEnd, to)
        val c2 = if (c1 < 0) -1 else IsoLine.indexOf(raw, COMMA, c1 + 1, to)
        val lvl = if (c1 < 0) 0 else IsoLine.levelOf(raw, c1 + 1, if (c2 < 0) to else c2)
        if (lvl >= level) return null
        return if (c2 < 0) 0 to 0 else IsoLine.trimmed(raw, c2 + 1, to)
    }

    /** Whether the text before [end], spaces left out, ends with ':' (the P2P form). */
    private fun colonBefore(raw: ByteArray, from: Int, end: Int): Boolean {
        var k = end - 1
        while (k >= from && IsoLine.isWs(raw[k])) k--
        return k >= from && raw[k] == COLON
    }

    /**
     * The first two « d.d.d.d » of a line, as `(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})` finds
     * them: the first three parts are whole runs of one to three digits followed by a dot, the last
     * one its first three digits; the second search starts where the first match ends. A part above
     * 255 makes the line skipped, as before.
     */
    private class Scan(val raw: ByteArray, val from: Int, val to: Int) {
        var first = 0L
        var second = 0L
        var firstAt = 0
        var secondEnd = 0
        private var at = 0
        private var end = 0
        private var value = 0L

        fun twoAddresses(): Boolean {
            if (!find(from)) return false
            first = value
            firstAt = at
            val afterFirst = end
            if (!find(afterFirst)) return false
            second = value
            secondEnd = end
            return first >= 0 && second >= first // an invalid part gives -1: below any start
        }

        private fun find(start: Int): Boolean {
            for (p in start until to) if (isDigit(raw[p]) && addressAt(p)) return true
            return false
        }

        private fun addressAt(start: Int): Boolean {
            var p = start
            var v = 0L
            var tooBig = false
            for (part in 0 until 4) {
                var digits = 0
                var x = 0
                while (digits < 3 && p < to && isDigit(raw[p])) {
                    x = x * 10 + (raw[p] - '0'.code.toByte())
                    p++
                    digits++
                }
                if (digits == 0) return false
                if (part < 3) {
                    if (p >= to || raw[p] != DOT) return false
                    p++
                }
                if (x > MAX_PART) tooBig = true
                v = (v shl 8) or x.toLong()
            }
            at = start
            end = p
            value = if (tooBig) -1 else v
            return true
        }

        private fun isDigit(b: Byte) = b >= '0'.code.toByte() && b <= '9'.code.toByte()
    }

    /**
     * Sorted by start (equal starts in file order), overlapping or touching ranges merged, the first
     * description kept, and only the descriptions still used: the table the filter searches.
     */
    fun merge(rows: Rows): Table {
        val (ss, ee, rr) = merged(rows)
        rows.releaseRanges()
        return compact(ss, ee, rr, rows.reasonBytes(), rows.reasonOffsets(), rows.reasonCount())
    }

    /** The merged ranges, in arrays of their exact size (counted first, so never held twice). */
    private fun merged(rows: Rows): Triple<IntArray, IntArray, IntArray> {
        val order = GeoIpRows.stableOrder(rows.n) { x, y -> Integer.compareUnsigned(rows.s[x], rows.s[y]) }
        var n = 0
        var lastEnd = -1L
        for (i in order) {
            val z = rows.end(i)
            if (n > 0 && rows.start(i) <= lastEnd + 1) {
                if (z > lastEnd) lastEnd = z
            } else {
                lastEnd = z
                n++
            }
        }
        val ss = IntArray(n)
        val ee = IntArray(n)
        val rr = IntArray(n)
        n = 0
        lastEnd = -1L
        for (i in order) {
            val a = rows.start(i)
            val z = rows.end(i)
            if (n > 0 && a <= lastEnd + 1) {
                if (z > lastEnd) {
                    lastEnd = z
                    ee[n - 1] = z.toInt()
                }
            } else {
                ss[n] = a.toInt()
                ee[n] = z.toInt()
                rr[n] = rows.r[i]
                lastEnd = z
                n++
            }
        }
        return Triple(ss, ee, rr)
    }

    /** The descriptions the kept ranges use, renumbered in a block of their own. */
    private fun compact(ss: IntArray, ee: IntArray, rr: IntArray, bytes: ByteArray, offsets: IntArray, count: Int): Table {
        val newIndex = IntArray(count) // new index + 1, 0 while unused; in order of first use
        var used = 0
        var total = 0
        for (k in rr) {
            if (newIndex[k] == 0) {
                newIndex[k] = ++used
                total += offsets[k + 1] - offsets[k]
            }
        }
        val byNew = IntArray(used)
        for (old in 0 until count) if (newIndex[old] != 0) byNew[newIndex[old] - 1] = old
        val outOffsets = IntArray(used + 1)
        val outBytes = ByteArray(total)
        var at = 0
        for (new in 0 until used) {
            val old = byNew[new]
            val len = offsets[old + 1] - offsets[old]
            System.arraycopy(bytes, offsets[old], outBytes, at, len)
            at += len
            outOffsets[new + 1] = at
        }
        for (i in rr.indices) rr[i] = newIndex[rr[i]] - 1
        return Table(ss, ee, rr, Reasons(outBytes, outOffsets))
    }
}

/** Small helpers on the ISO-8859-1 bytes of a line (one byte is one character). */
private object IsoLine {
    /** [from, to) without the spaces around it, as (start, length). */
    fun trimmed(raw: ByteArray, from: Int, to: Int): Pair<Int, Int> {
        var a = from
        var b = to
        while (a < b && isWs(raw[a])) a++
        while (b > a && isWs(raw[b - 1])) b--
        return a to (b - a)
    }

    fun indexOf(raw: ByteArray, b: Byte, from: Int, to: Int): Int {
        for (k in from until to) if (raw[k] == b) return k
        return -1
    }

    /** The level field of an ipfilter.dat line: its trimmed number, 0 when it is not one (as before). */
    fun levelOf(raw: ByteArray, from: Int, to: Int): Int = trimmed(raw, from, to).let { (a, n) -> intOrNull(raw, a, n) ?: 0 }

    /** As String.toIntOrNull: an optional sign, then decimal digits, null on overflow or anything else. */
    fun intOrNull(raw: ByteArray, from: Int, len: Int): Int? {
        val sign = if (len > 0) raw[from] else 0
        val signed = sign == '-'.code.toByte() || sign == '+'.code.toByte()
        val first = if (signed) from + 1 else from
        val end = from + len
        var v = 0L
        var ok = end > first
        var k = first
        while (ok && k < end) {
            val d = raw[k] - '0'.code.toByte()
            ok = d in 0..9 && v <= Int.MAX_VALUE.toLong() + 1
            v = v * 10 + d
            k++
        }
        val value = if (sign == '-'.code.toByte()) -v else v
        return if (ok && value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
    }

    /** The whitespace of String.trim(), on an ISO-8859-1 byte. */
    fun isWs(b: Byte): Boolean = (b.toInt() and 0xFF).toChar().isWhitespace()
}

/** Arrays grow by half (not double): less unused room at the peak of a big list (#326). */
private fun grown(size: Int): Int = size + (size shr 1) + 16
