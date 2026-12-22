package fr.lillite.partage.ed2k

/**
 * Reading of the country base (ticket #192): about 700 000 ranges held in growing primitive
 * arrays, sorted and merged without one boxed object per line. Used by [GeoIp.import] only.
 */
internal object GeoIpRows {
    private const val INITIAL = 1024

    /** Compares two row numbers, without boxing them. */
    fun interface RowOrder { fun compare(x: Int, y: Int): Int }

    /** IPv4 ranges being read, in growing primitive arrays. */
    class Rows4(size: Int = INITIAL) {
        var s = LongArray(size)
        var e = LongArray(size)
        var c = ShortArray(size)
        var n = 0

        fun add(a: Long, b: Long, code: Short) {
            if (n == s.size) {
                val m = maxOf(n * 2, INITIAL)
                s = s.copyOf(m)
                e = e.copyOf(m)
                c = c.copyOf(m)
            }
            set(n++, a, b, code)
        }

        fun set(i: Int, a: Long, b: Long, code: Short) {
            s[i] = a
            e[i] = b
            c[i] = code
        }

        /** Arrays cut to [n], one after the other: the larger one is free before the next copy. */
        fun trim() {
            if (s.size != n) s = s.copyOf(n)
            if (e.size != n) e = e.copyOf(n)
            if (c.size != n) c = c.copyOf(n)
        }

        fun free() {
            s = LongArray(0)
            e = LongArray(0)
            c = ShortArray(0)
            n = 0
        }
    }

    /** IPv6 ranges (two 64-bit halves for each end), in growing primitive arrays. */
    class Rows6(size: Int = INITIAL) {
        var sh = LongArray(size)
        var sl = LongArray(size)
        var eh = LongArray(size)
        var el = LongArray(size)
        var c = ShortArray(size)
        var n = 0

        fun add(sHi: Long, sLo: Long, eHi: Long, eLo: Long, code: Short) {
            if (n == sh.size) {
                val m = maxOf(n * 2, INITIAL)
                sh = sh.copyOf(m)
                sl = sl.copyOf(m)
                eh = eh.copyOf(m)
                el = el.copyOf(m)
                c = c.copyOf(m)
            }
            set(n++, sHi, sLo, eHi, eLo, code)
        }

        fun set(i: Int, sHi: Long, sLo: Long, eHi: Long, eLo: Long, code: Short) {
            sh[i] = sHi
            sl[i] = sLo
            eh[i] = eHi
            el[i] = eLo
            c[i] = code
        }

        /** Arrays cut to [n], one after the other: the larger one is free before the next copy. */
        fun trim() {
            if (sh.size != n) sh = sh.copyOf(n)
            if (sl.size != n) sl = sl.copyOf(n)
            if (eh.size != n) eh = eh.copyOf(n)
            if (el.size != n) el = el.copyOf(n)
            if (c.size != n) c = c.copyOf(n)
        }

        fun free() {
            sh = LongArray(0)
            sl = LongArray(0)
            eh = LongArray(0)
            el = LongArray(0)
            c = ShortArray(0)
            n = 0
        }
    }

    /** One line « start,end,country »: added to [r4] or [r6], or skipped when it is not a range. */
    fun readLine(line: String, r4: Rows4, r6: Rows6) {
        val c1 = line.indexOf(',')
        val c2 = if (c1 < 0) -1 else line.indexOf(',', c1 + 1)
        val code = if (c2 < 0) null else countryCode(field(line, c2 + 1, line.indexOf(',', c2 + 1).let { if (it < 0) line.length else it }))
        if (code == null) return
        val f0 = field(line, 0, c1)
        val f1 = field(line, c1 + 1, c2)
        if (f0.contains(':')) {
            val a = GeoIp.ipv6(f0)
            val b = GeoIp.ipv6(f1)
            if (a != null && b != null && GeoIp.cmp128(b.first, b.second, a.first, a.second) >= 0) r6.add(a.first, a.second, b.first, b.second, code)
        } else {
            val a = GeoIp.ipv4(f0)
            val b = GeoIp.ipv4(f1)
            if (a != null && b != null && b >= a) r4.add(a, b, code)
        }
    }

    /** Two letters as one Short, as stored in the base; null when it is not a country code. */
    private fun countryCode(field: String): Short? {
        val cc = field.uppercase()
        return if (cc.length == 2 && cc.all { it in 'A'..'Z' }) ((cc[0].code shl 8) or cc[1].code).toShort() else null
    }

    /**
     * IPv4 ranges sorted by start, equal starts in file order, adjacent ones of the same country
     * merged, overlaps dropped (the first range wins). Written back into [r] when the file was
     * already sorted (DB-IP's is): the write position never passes the read position.
     */
    fun mergeV4(r: Rows4): Rows4 {
        val order = stableOrder(r.n) { x, y -> r.s[x].compareTo(r.s[y]) }
        val k = if (isIdentity(order)) r else Rows4(r.n)
        var n = 0
        for (i in order) {
            val a = r.s[i]
            val b = r.e[i]
            val code = r.c[i]
            val last = n - 1
            when {
                last >= 0 && k.c[last] == code && a <= k.e[last] + 1 -> k.e[last] = maxOf(k.e[last], b)
                last >= 0 && a <= k.e[last] -> Unit // overlap: the first range wins
                else -> k.set(n++, a, b, code)
            }
        }
        k.n = n
        if (k !== r) r.free()
        k.trim()
        return k
    }

    /** The same for IPv6, on 128-bit starts and ends. */
    fun mergeV6(r: Rows6): Rows6 {
        val order = stableOrder(r.n) { x, y -> GeoIp.cmp128(r.sh[x], r.sl[x], r.sh[y], r.sl[y]) }
        val k = if (isIdentity(order)) r else Rows6(r.n)
        var n = 0
        for (i in order) {
            val sHi = r.sh[i]
            val sLo = r.sl[i]
            val eHi = r.eh[i]
            val eLo = r.el[i]
            val code = r.c[i]
            val last = n - 1
            when {
                last >= 0 && GeoIp.cmp128(sHi, sLo, k.eh[last], k.el[last]) <= 0 -> Unit // overlap: the first range wins

                last >= 0 && k.c[last] == code && follows(k.eh[last], k.el[last], sHi, sLo) -> {
                    k.eh[last] = eHi
                    k.el[last] = eLo
                }

                else -> k.set(n++, sHi, sLo, eHi, eLo, code)
            }
        }
        k.n = n
        if (k !== r) r.free()
        k.trim()
        return k
    }

    /** Whether (hi, lo) is the address right after (eHi, eLo). */
    private fun follows(eHi: Long, eLo: Long, hi: Long, lo: Long): Boolean =
        (if (eLo == -1L) eHi + 1 else eHi) == hi && eLo + 1 == lo

    private fun isIdentity(order: IntArray): Boolean {
        for (i in order.indices) if (order[i] != i) return false
        return true
    }

    /** A field of a CSV line, without spaces nor quotes. */
    private fun field(line: String, from: Int, to: Int): String = line.substring(from, to).trim().trim('"')

    /**
     * Row numbers 0 until [n] in the order of [order], equal rows kept in file order
     * (merge sort on an IntArray: no boxed list of 700 000 rows). DB-IP's file is already
     * sorted: one pass then checks it and nothing is moved.
     */
    fun stableOrder(n: Int, order: RowOrder): IntArray {
        var a = IntArray(n) { it }
        var sorted = true
        for (i in 1 until n) {
            if (order.compare(a[i - 1], a[i]) > 0) {
                sorted = false
                break
            }
        }
        if (sorted) return a
        var b = IntArray(n)
        var width = 1
        while (width < n) {
            var lo = 0
            while (lo < n) {
                val mid = minOf(lo + width, n)
                val hi = minOf(lo + 2 * width, n)
                var i = lo
                var j = mid
                var k = lo
                while (i < mid && j < hi) b[k++] = if (order.compare(a[j], a[i]) < 0) a[j++] else a[i++]
                while (i < mid) b[k++] = a[i++]
                while (j < hi) b[k++] = a[j++]
                lo = hi
            }
            val t = a
            a = b
            b = t
            width *= 2
        }
        return a
    }
}
