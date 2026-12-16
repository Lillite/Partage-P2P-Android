package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.time.LocalDate
import java.util.zip.GZIPInputStream

/**
 * Country of an IPv4 or IPv6 address (ED-76), from a local copy of DB-IP's free "IP to Country
 * Lite" base (CC BY 4.0: the screens credit DB-IP). The CSV (start,end,country) is turned
 * into sorted ranges, adjacent ones of the same country merged, saved in geoip.bin.
 * Nothing leaves the phone: lookups are local, only the monthly file is downloaded.
 */
class GeoIp(private val file: File) {
    /** One table, published whole: a lookup during an import never mixes the old and new arrays. */
    private class V4(val starts: LongArray, val ends: LongArray, val codes: ShortArray)
    /** IPv6 ranges: start and end as two unsigned 64-bit halves each. */
    private class V6(val sHi: LongArray, val sLo: LongArray, val eHi: LongArray, val eLo: LongArray, val codes: ShortArray)
    @Volatile private var v4 = V4(LongArray(0), LongArray(0), ShortArray(0))
    @Volatile private var v6 = V6(LongArray(0), LongArray(0), LongArray(0), LongArray(0), ShortArray(0))
    @Volatile var updated: Long = 0
        private set

    val size: Int get() = v4.starts.size
    /** False for a base saved before IPv6 was read (« GEO1 »): it is downloaded again. */
    val hasV6: Boolean get() = v6.codes.isNotEmpty()

    fun load() {
        if (!file.isFile) return
        runCatching {
            DataInputStream(file.inputStream().buffered()).use { d ->
                val magic = d.readInt()
                require(magic == MAGIC || magic == MAGIC_V4_ONLY) { "geoip.bin inconnu" }
                updated = d.readLong()
                val n = d.readInt()
                val s = LongArray(n); val e = LongArray(n); val c = ShortArray(n)
                for (i in 0 until n) { s[i] = d.readInt().toLong() and 0xFFFFFFFFL; e[i] = d.readInt().toLong() and 0xFFFFFFFFL; c[i] = d.readShort() }
                v4 = V4(s, e, c)
                if (magic == MAGIC) {
                    val m = d.readInt()
                    val sh = LongArray(m); val sl = LongArray(m); val eh = LongArray(m); val el = LongArray(m); val c6 = ShortArray(m)
                    for (i in 0 until m) { sh[i] = d.readLong(); sl[i] = d.readLong(); eh[i] = d.readLong(); el[i] = d.readLong(); c6[i] = d.readShort() }
                    v6 = V6(sh, sl, eh, el, c6)
                }
            }
        }.onFailure { Journal.w(TAG, "Base des pays illisible", it) }
    }

    /** Two-letter country code (upper case), or null when unknown or private. */
    fun country(ip: String?): String? {
        if (ip == null) return null
        val v = ipv4(ip) ?: return ipv6(ip)?.let { (hi, lo) -> country6(hi, lo) }
        val t = v4
        val s = t.starts
        var lo = 0; var hi = s.size - 1; var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (s[mid] <= v) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (found < 0 || v > t.ends[found]) return null
        val c = t.codes[found].toInt()
        val code = "${((c shr 8) and 0xFF).toChar()}${(c and 0xFF).toChar()}"
        return code.takeIf { it != "ZZ" }
    }

    private fun country6(hi: Long, lo: Long): String? {
        // ::ffff:a.b.c.d is an IPv4 address
        if (hi == 0L && (lo ushr 32) == 0xFFFFL) return country((lo and 0xFFFFFFFFL).let { "${it shr 24}.${(it shr 16) and 255}.${(it shr 8) and 255}.${it and 255}" })
        val t = v6
        val sh = t.sHi; val sl = t.sLo
        var lo2 = 0; var hi2 = sh.size - 1; var found = -1
        while (lo2 <= hi2) {
            val mid = (lo2 + hi2) ushr 1
            if (cmp128(sh[mid], sl[mid], hi, lo) <= 0) { found = mid; lo2 = mid + 1 } else hi2 = mid - 1
        }
        if (found < 0 || cmp128(hi, lo, t.eHi[found], t.eLo[found]) > 0) return null
        val c = t.codes[found].toInt()
        return "${((c shr 8) and 0xFF).toChar()}${(c and 0xFF).toChar()}".takeIf { it != "ZZ" }
    }

    /** LD-28 (BitTorrent): every country code of the base. */
    fun codes(): Set<String> {
        val out = HashSet<String>()
        fun add(c: Short) { val v = c.toInt(); out += "${((v shr 8) and 0xFF).toChar()}${(v and 0xFF).toChar()}" }
        v4.codes.forEach(::add)
        v6.codes.forEach(::add)
        out -= "ZZ"
        return out
    }

    /**
     * LD-28 (BitTorrent): the address ranges of [countries] (upper-case codes), as « first - last »
     * lines that the IP filter reads, IPv4 then IPv6.
     */
    fun ranges(countries: Set<String>): List<String> {
        if (countries.isEmpty()) return emptyList()
        val want = countries.map { it.uppercase() }.filter { it.length == 2 }
            .map { ((it[0].code shl 8) or it[1].code).toShort() }.toSet()
        val out = ArrayList<String>()
        val t = v4
        fun v4s(x: Long) = "${x shr 24}.${(x shr 16) and 255}.${(x shr 8) and 255}.${x and 255}"
        for (i in t.codes.indices) if (t.codes[i] in want) out += "${v4s(t.starts[i])} - ${v4s(t.ends[i])}"
        val u = v6
        fun v6s(hi: Long, lo: Long): String {
            val b = java.nio.ByteBuffer.allocate(16).putLong(hi).putLong(lo).array()
            return java.net.InetAddress.getByAddress(b).hostAddress
        }
        for (i in u.codes.indices) if (u.codes[i] in want) out += "${v6s(u.sHi[i], u.sLo[i])} - ${v6s(u.eHi[i], u.eLo[i])}"
        return out
    }

    /** Reads a DB-IP CSV (gzip or plain); returns the number of ranges kept. */
    fun import(input: InputStream): Int {
        val raw = input.buffered()
        raw.mark(2)
        val gz = raw.read() == 0x1f && raw.read() == 0x8b
        raw.reset()
        val text = (if (gz) GZIPInputStream(raw) else raw).bufferedReader()
        val rows = ArrayList<Triple<Long, Long, Short>>(400_000)
        val rows6 = ArrayList<Range6>(400_000)
        text.forEachLine { line ->
            val f = line.split(',').map { it.trim().trim('"') }
            if (f.size < 3) return@forEachLine
            if (f[0].contains(':')) {
                val a6 = ipv6(f[0]) ?: return@forEachLine
                val b6 = ipv6(f[1]) ?: return@forEachLine
                val cc6 = f[2].uppercase()
                if (cc6.length != 2 || !cc6.all { it in 'A'..'Z' } || cmp128(b6.first, b6.second, a6.first, a6.second) < 0) return@forEachLine
                rows6 += Range6(a6.first, a6.second, b6.first, b6.second, ((cc6[0].code shl 8) or cc6[1].code).toShort())
                return@forEachLine
            }
            val a = ipv4(f[0]) ?: return@forEachLine
            val b = ipv4(f[1]) ?: return@forEachLine
            val cc = f[2].uppercase()
            if (cc.length != 2 || !cc.all { it in 'A'..'Z' } || b < a) return@forEachLine
            rows += Triple(a, b, ((cc[0].code shl 8) or cc[1].code).toShort())
        }
        rows.sortBy { it.first }
        val s = ArrayList<Long>(rows.size); val e = ArrayList<Long>(rows.size); val c = ArrayList<Short>(rows.size)
        for ((a, b, cc) in rows) {
            val last = s.size - 1
            if (last >= 0 && c[last] == cc && a <= e[last] + 1) { if (b > e[last]) e[last] = b; continue }
            if (last >= 0 && a <= e[last]) continue // overlap: the first range wins
            s += a; e += b; c += cc
        }
        require(s.size > 100) { "Ce fichier ne ressemble pas à une base de pays (${s.size} plages)" }
        rows6.sortWith { x, y -> cmp128(x.sHi, x.sLo, y.sHi, y.sLo) }
        val k6 = ArrayList<Range6>(rows6.size)
        for (r6 in rows6) {
            val last = k6.lastOrNull()
            if (last != null && cmp128(r6.sHi, r6.sLo, last.eHi, last.eLo) <= 0) continue // overlap: the first range wins
            val nextHi = if (last != null && last.eLo == -1L) last.eHi + 1 else last?.eHi
            val nextLo = if (last != null) last.eLo + 1 else 0L
            if (last != null && last.code == r6.code && nextHi == r6.sHi && nextLo == r6.sLo) {
                k6[k6.size - 1] = last.copy(eHi = r6.eHi, eLo = r6.eLo); continue
            }
            k6 += r6
        }
        val now = System.currentTimeMillis()
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { d ->
            d.writeInt(MAGIC); d.writeLong(now); d.writeInt(s.size)
            for (i in s.indices) { d.writeInt(s[i].toInt()); d.writeInt(e[i].toInt()); d.writeShort(c[i].toInt()) }
            d.writeInt(k6.size)
            for (x in k6) { d.writeLong(x.sHi); d.writeLong(x.sLo); d.writeLong(x.eHi); d.writeLong(x.eLo); d.writeShort(x.code.toInt()) }
        }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        v4 = V4(s.toLongArray(), e.toLongArray(), c.toShortArray())
        v6 = V6(LongArray(k6.size) { k6[it].sHi }, LongArray(k6.size) { k6[it].sLo },
            LongArray(k6.size) { k6[it].eHi }, LongArray(k6.size) { k6[it].eLo }, ShortArray(k6.size) { k6[it].code })
        updated = now
        Journal.i(TAG, "Base des pays : ${s.size} plages IPv4, ${k6.size} plages IPv6")
        return s.size
    }

    /** Downloads this month's base (last month's when not out yet). */
    fun update(today: LocalDate = LocalDate.now()): Int {
        var last: Throwable? = null
        for (m in 0..1) {
            val d = today.minusMonths(m.toLong())
            val url = "https://download.db-ip.com/free/dbip-country-lite-%04d-%02d.csv.gz".format(d.year, d.monthValue)
            try {
                return import(ByteArrayInputStream(ServerList.download(url, MAX_DOWNLOAD)))
            } catch (t: Throwable) { last = t }
        }
        throw last ?: IllegalStateException("Téléchargement impossible")
    }

    fun clear() {
        v4 = V4(LongArray(0), LongArray(0), ShortArray(0))
        v6 = V6(LongArray(0), LongArray(0), LongArray(0), LongArray(0), ShortArray(0))
        updated = 0; file.delete()
    }

    private data class Range6(val sHi: Long, val sLo: Long, val eHi: Long, val eLo: Long, val code: Short)

    companion object {
        private const val TAG = "eMule client"
        private const val MAGIC_V4_ONLY = 0x47454F31 // "GEO1": IPv4 only (before 9 Dec. 2026)
        private const val MAGIC = 0x47454F32 // "GEO2": IPv4 then IPv6
        private const val MAX_DOWNLOAD = 40 * 1024 * 1024
        const val CREDIT = "IP Geolocation by DB-IP (db-ip.com), licence CC BY 4.0"

        fun ipv4(s: String): Long? {
            val p = s.trim().removePrefix("/").substringBefore(':').split('.')
            if (p.size != 4) return null
            var v = 0L
            for (x in p) { val n = x.toIntOrNull() ?: return null; if (n !in 0..255) return null; v = (v shl 8) or n.toLong() }
            return v
        }

        /** Unsigned comparison of two 128-bit values given as (high, low) halves. */
        fun cmp128(aHi: Long, aLo: Long, bHi: Long, bLo: Long): Int =
            if (aHi != bHi) java.lang.Long.compareUnsigned(aHi, bHi) else java.lang.Long.compareUnsigned(aLo, bLo)

        /**
         * An IPv6 literal ("2001:db8::1", "[2001:db8::1]:6881", with or without a zone) as its two
         * 64-bit halves; null for anything else. Never a DNS lookup: only literals are parsed.
         */
        fun ipv6(s: String): Pair<Long, Long>? {
            var t = s.trim().removePrefix("/")
            if (t.startsWith("[")) t = t.substringAfter('[').substringBefore(']')
            t = t.substringBefore('%')
            if (t.count { it == ':' } < 2 || !t.all { it.isLetterOrDigit() || it == ':' || it == '.' }) return null
            var head = t; var tailV4: Long? = null
            if (t.contains('.')) { // embedded IPv4 at the end (::ffff:1.2.3.4)
                tailV4 = ipv4(t.substringAfterLast(':')) ?: return null
                head = t.substringBeforeLast(':') + ":0:0"
            }
            val parts = head.split("::")
            if (parts.size > 2) return null
            fun groups(x: String) = if (x.isEmpty()) emptyList() else x.split(':')
            val left = groups(parts[0]); val right = if (parts.size == 2) groups(parts[1]) else emptyList()
            val missing = 8 - left.size - right.size
            if (missing < 0 || (parts.size == 1 && missing != 0)) return null
            val all = left + List(missing) { "0" } + right
            val words = all.map { g -> if (g.length !in 1..4) return null; g.toIntOrNull(16) ?: return null }
            var hi = 0L; var lo = 0L
            for (i in 0 until 4) hi = (hi shl 16) or words[i].toLong()
            for (i in 4 until 8) lo = (lo shl 16) or words[i].toLong()
            if (tailV4 != null) lo = (lo and -0x100000000L) or tailV4
            return hi to lo
        }

        /** Flag emoji of a country code ("FR" → 🇫🇷); empty for null. */
        fun flag(cc: String?): String {
            if (cc == null || cc.length != 2) return ""
            val a = Character.toChars(0x1F1E6 + (cc[0].uppercaseChar() - 'A'))
            val b = Character.toChars(0x1F1E6 + (cc[1].uppercaseChar() - 'A'))
            return String(a) + String(b)
        }
    }
}
