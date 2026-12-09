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
 * Country of an IPv4 address (ED-76), from a local copy of DB-IP's free "IP to Country
 * Lite" base (CC BY 4.0: the screens credit DB-IP). The CSV (start,end,country) is turned
 * into sorted ranges, adjacent ones of the same country merged, saved in geoip.bin.
 * Nothing leaves the phone: lookups are local, only the monthly file is downloaded.
 */
class GeoIp(private val file: File) {
    @Volatile private var starts = LongArray(0)
    @Volatile private var ends = LongArray(0)
    @Volatile private var codes = ShortArray(0)
    @Volatile var updated: Long = 0
        private set

    val size: Int get() = starts.size

    fun load() {
        if (!file.isFile) return
        runCatching {
            DataInputStream(file.inputStream().buffered()).use { d ->
                require(d.readInt() == MAGIC) { "geoip.bin inconnu" }
                updated = d.readLong()
                val n = d.readInt()
                val s = LongArray(n); val e = LongArray(n); val c = ShortArray(n)
                for (i in 0 until n) { s[i] = d.readInt().toLong() and 0xFFFFFFFFL; e[i] = d.readInt().toLong() and 0xFFFFFFFFL; c[i] = d.readShort() }
                starts = s; ends = e; codes = c
            }
        }.onFailure { Journal.w(TAG, "Base des pays illisible", it) }
    }

    /** Two-letter country code (upper case), or null when unknown or private. */
    fun country(ip: String?): String? {
        val v = ipv4(ip ?: return null) ?: return null
        val s = starts
        var lo = 0; var hi = s.size - 1; var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (s[mid] <= v) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (found < 0 || v > ends[found]) return null
        val c = codes[found].toInt()
        val code = "${((c shr 8) and 0xFF).toChar()}${(c and 0xFF).toChar()}"
        return code.takeIf { it != "ZZ" }
    }

    /** Reads a DB-IP CSV (gzip or plain); returns the number of ranges kept. */
    fun import(input: InputStream): Int {
        val raw = input.buffered()
        raw.mark(2)
        val gz = raw.read() == 0x1f && raw.read() == 0x8b
        raw.reset()
        val text = (if (gz) GZIPInputStream(raw) else raw).bufferedReader()
        val rows = ArrayList<Triple<Long, Long, Short>>(400_000)
        text.forEachLine { line ->
            val f = line.split(',').map { it.trim().trim('"') }
            if (f.size < 3) return@forEachLine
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
        val now = System.currentTimeMillis()
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { d ->
            d.writeInt(MAGIC); d.writeLong(now); d.writeInt(s.size)
            for (i in s.indices) { d.writeInt(s[i].toInt()); d.writeInt(e[i].toInt()); d.writeShort(c[i].toInt()) }
        }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        starts = s.toLongArray(); ends = e.toLongArray(); codes = c.toShortArray(); updated = now
        Journal.i(TAG, "Base des pays : ${s.size} plages")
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

    fun clear() { starts = LongArray(0); ends = LongArray(0); codes = ShortArray(0); updated = 0; file.delete() }

    companion object {
        private const val TAG = "eMule client"
        private const val MAGIC = 0x47454F31 // "GEO1"
        private const val MAX_DOWNLOAD = 40 * 1024 * 1024
        const val CREDIT = "IP Geolocation by DB-IP (db-ip.com), licence CC BY 4.0"

        fun ipv4(s: String): Long? {
            val p = s.trim().removePrefix("/").substringBefore(':').split('.')
            if (p.size != 4) return null
            var v = 0L
            for (x in p) { val n = x.toIntOrNull() ?: return null; if (n !in 0..255) return null; v = (v shl 8) or n.toLong() }
            return v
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
