package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.readUpTo
import java.io.ByteArrayInputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** One blocked address, kept for the Security screen. */
data class BlockedHit(val address: String, val reason: String, val at: Long)

/** What the filter holds, for the settings screen. */
data class IpFilterInfo(val ranges: Int, val blocked: Long, val updated: Long, val source: String?)

/**
 * eMule's IP filter: ranges from ipfilter.dat ("a.b.c.d - e.f.g.h , level , description",
 * blocked when level < [level]) or PeerGuardian P2P ("description:a.b.c.d-e.f.g.h"),
 * plain, gzip or zip. Lookups are a binary search over merged ranges.
 * IPv6 is never filtered (the lists are IPv4 only).
 */
class IpFilter(private val dir: File) {
    /** Range starts and ends (inclusive), sorted, as unsigned 32-bit values in longs. */
    @Volatile private var starts = LongArray(0)
    @Volatile private var ends = LongArray(0)
    @Volatile private var reasons = arrayOf<String>()
    @Volatile var level: Int = DEFAULT_LEVEL
    @Volatile var enabled: Boolean = true
    val blockedCount = AtomicLong()
    private val recent = ArrayDeque<BlockedHit>()
    @Volatile var updated: Long = 0; private set
    @Volatile var source: String? = null; private set

    private val file get() = File(dir, "ipfilter.dat")

    private val cacheFile get() = File(dir, "ipfilter.cache")

    private val cache = RangesCache { cacheFile }

    /** Reads the text list; a test replaces it to make the read fail. */
    internal var readList: (File) -> ByteArray = { it.readBytes() }

    /** How the last load went: from the binary cache (CX-29) or by reading the text list. */
    @Volatile var loadedFromCache = false; private set

    /**
     * Loads the saved list (raw bytes kept as downloaded so the level can change later). The
     * merged ranges are also kept in a binary cache (CX-29): the next start reads it instead of
     * parsing the whole text list again, as long as the list and the level are the same. The
     * filter is in place when this returns, either way.
     */
    fun load() {
        val f = file
        if (!f.isFile) return
        val cached = runCatching { cache.read(f, level) }
            .onFailure { Journal.w(TAG, "Cache du filtre IP illisible, liste relue", it) }.getOrNull()
        loadedFromCache = cached != null
        if (cached != null) {
            starts = cached.first; ends = cached.second; reasons = cached.third
            Journal.i(TAG, "Filtre IP : ${starts.size} plages (niveau < $level), depuis le cache")
        }
        if (!loadedFromCache) {
            // the cache is written only from a list read in full: a failed read never becomes an empty cache
            // Read under the lock of the big lists (ticket #192); the cache is written there too, so
            // that a level change applied meanwhile never labels these ranges with another level.
            runCatching {
                synchronized(BigLists.lock) {
                    val lvl = level
                    apply(parse(readList(f), lvl))
                    cache.write(f, lvl, starts, ends, reasons)
                }
            }.onFailure { Journal.w(TAG, "Filtre IP illisible", it) }
        }
        updated = f.lastModified()
        source = runCatching { File(dir, "ipfilter.source").readText().trim().ifEmpty { null } }.getOrNull()
    }

    /** Replaces the list with [bytes] (any supported format, compressed or not) and saves it. */
    fun replace(bytes: ByteArray, from: String?): Int = synchronized(BigLists.lock) { replaceLocked(bytes, from) }

    private fun replaceLocked(bytes: ByteArray, from: String?): Int {
        val text = unpack(bytes)
        // Checked before anything is installed: a page of HTML instead of the list must not
        // empty the filter in use.
        val usedLevel = level
        val parsed = parse(text, usedLevel)
        require(parsed.isNotEmpty()) { Texts.get("ed2k.ipFilter.aucunePlageReconnue") }
        val n = apply(parsed)
        dir.mkdirs()
        val tmp = File(dir, "ipfilter.dat.tmp")
        tmp.writeBytes(text)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        cache.write(file, usedLevel, starts, ends, reasons)
        File(dir, "ipfilter.source").writeTextAtomically(from ?: "")
        updated = System.currentTimeMillis(); source = from
        return n
    }

    /**
     * Downloads from [url]: eMule-Security's list by default. When the default list does not
     * answer or is unreadable, the mirrors in [FALLBACK_URLS] are tried; when all fail, the
     * list already installed stays as it is (nothing is cleared).
     */
    fun update(url: String): Int {
        val tries = if (url == DEFAULT_URL || url == DEFAULT_URL.replace("http://", "https://")) listOf(url) + FALLBACK_URLS else listOf(url)
        var last: Throwable? = null
        for (u in tries) {
            runCatching { return replace(ServerList.download(u, MAX_DOWNLOAD), u) }
                .onFailure { last = it; if (u != tries.last()) Journal.w(TAG, "Filtre IP non lu depuis $u : ${it.message}") }
        }
        throw last ?: IllegalStateException(Texts.get("ed2k.ipFilter.aucuneAdresse"))
    }

    /** Applies the current level again (the raw list is kept on disk). */
    fun reapply() {
        runCatching {
            if (file.isFile) synchronized(BigLists.lock) { val lvl = level; apply(parse(readList(file), lvl)); cache.write(file, lvl, starts, ends, reasons) }
        }
    }

    fun clear() {
        starts = LongArray(0); ends = LongArray(0); reasons = arrayOf()
        file.delete(); cacheFile.delete(); File(dir, "ipfilter.source").delete()
        updated = 0; source = null
    }

    val size: Int get() = starts.size

    fun info() = IpFilterInfo(starts.size, blockedCount.get(), updated, source)

    fun recentHits(): List<BlockedHit> = synchronized(recent) { recent.toList().asReversed() }

    /** The reason [a] is filtered, or null. Counts the hit when [count]. */
    fun match(a: InetAddress?, count: Boolean = true): String? {
        if (!enabled || a !is Inet4Address) return null
        val b = a.address
        val ip = ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)
        val s = starts; val e = ends
        var lo = 0; var hi = s.size - 1; var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (s[mid] <= ip) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (found < 0 || ip > e[found]) return null
        val why = reasons.getOrElse(found) { "" }.ifEmpty { "filtre IP" }
        if (count) {
            blockedCount.incrementAndGet()
            synchronized(recent) {
                recent.addLast(BlockedHit(a.hostAddress ?: "?", why, System.currentTimeMillis()))
                while (recent.size > 100) recent.removeFirst()
            }
        }
        return why
    }

    /** Parses and installs; returns the number of ranges kept. */
    private fun apply(text: ByteArray): Int = apply(parse(text, level))

    private fun apply(parsed: List<Triple<Long, Long, String>>): Int {
        // Sort, then merge overlapping ranges (the first description wins).
        val order = parsed.indices.sortedBy { parsed[it].first }
        val ss = ArrayList<Long>(order.size); val ee = ArrayList<Long>(order.size); val rr = ArrayList<String>(order.size)
        for (i in order) {
            val (a, z, why) = parsed[i]
            if (ss.isNotEmpty() && a <= ee.last() + 1) {
                if (z > ee.last()) ee[ee.size - 1] = z
            } else {
                ss += a; ee += z; rr += why
            }
        }
        starts = ss.toLongArray(); ends = ee.toLongArray(); reasons = rr.toTypedArray()
        Journal.i(TAG, "Filtre IP : ${ss.size} plages (niveau < $level)")
        return ss.size
    }

    companion object {
        private const val TAG = "eMule sécurité"
        /** Longest description kept (writeUTF's limit is 65 535 bytes; real lists stay far below). */
        internal const val MAX_REASON = 1000
        /** eMule's default: ranges with a level below 127 are blocked. */
        const val DEFAULT_LEVEL = 127
        const val DEFAULT_URL = "http://upd.emule-security.org/ipfilter.zip"
        /**
         * Used only when the default list fails, in this order: emuling.gitlab.io's copy, then
         * DavidMoore's daily build on GitHub (both listed in eMuleBB's IP filter guide).
         */
        val FALLBACK_URLS = listOf(
            "https://emuling.gitlab.io/ipfilter.zip",
            "https://github.com/DavidMoore/ipfilter/releases/download/lists/ipfilter.zip",
        )
        private const val MAX_DOWNLOAD = 64 * 1024 * 1024
        private const val MAX_TEXT = 256 * 1024 * 1024

        /** Gzip or zip (first .dat/.p2p/.txt entry, else the first file) to plain text. */
        fun unpack(bytes: ByteArray): ByteArray = when {
            bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte() ->
                GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readUpTo(MAX_TEXT) }
            bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() -> {
                var first: ByteArray? = null
                var best: ByteArray? = null
                ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                    while (best == null) {
                        val e = z.nextEntry ?: break
                        if (e.isDirectory) continue
                        val n = e.name.lowercase()
                        val data = z.readUpTo(MAX_TEXT)
                        if (first == null) first = data
                        if (n.endsWith(".dat") || n.endsWith(".p2p") || n.endsWith(".txt")) best = data
                    }
                }
                best ?: first ?: error(Texts.get("ed2k.ipFilter.archiveVide"))
            }
            else -> bytes
        }

        private val DOTTED = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

        private fun ipOf(m: MatchResult): Long? {
            var v = 0L
            for (i in 1..4) {
                val p = m.groupValues[i].toInt()
                if (p > 255) return null
                v = (v shl 8) or p.toLong()
            }
            return v
        }

        /** Ranges (start, end, description) blocked at [level]; bad lines are skipped. */
        fun parse(text: ByteArray, level: Int): List<Triple<Long, Long, String>> {
            val out = ArrayList<Triple<Long, Long, String>>()
            val names = HashMap<String, String>() // shares identical descriptions
            text.toString(Charsets.ISO_8859_1).lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line[0] == '#' || line.startsWith("//")) return@forEach
                val ips = DOTTED.findAll(line).take(2).toList()
                if (ips.size < 2) return@forEach
                val a = ipOf(ips[0]) ?: return@forEach
                val z = ipOf(ips[1]) ?: return@forEach
                if (z < a) return@forEach
                val firstIp = ips[0].range.first
                val why: String
                if (firstIp > 0 && line.lastIndexOf(':', firstIp) >= 0 && line.substring(0, firstIp).trimEnd().endsWith(":")) {
                    // P2P: "description:a.b.c.d-e.f.g.h"
                    why = line.substring(0, line.lastIndexOf(':', firstIp)).trim()
                } else {
                    // ipfilter.dat: "a - z , level , description"
                    val rest = line.substring(ips[1].range.last + 1).split(',', limit = 3)
                    val lvl = rest.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                    if (lvl >= level) return@forEach
                    why = rest.getOrNull(2)?.trim().orEmpty()
                }
                val kept = why.take(MAX_REASON)
                out += Triple(a, z, names.getOrPut(kept) { kept })
            }
            return out
        }
    }
}

/**
 * Binary cache of the merged ranges (CX-29), tied to the text list it was read from (size, date)
 * and to the level used: the next start reads it instead of parsing the whole list again.
 */
private class RangesCache(private val fileOf: () -> File) {
    /** Writes the ranges in force, tied to [src] (size, date) and the level [lvl] they were read at. */
    fun write(src: File, lvl: Int, s: LongArray, e: LongArray, r: Array<String>) {
        val cacheFile = fileOf()
        runCatching {
            val names = LinkedHashMap<String, Int>()
            val idx = IntArray(r.size) { i -> names.getOrPut(r[i]) { names.size } }
            cacheFile.writeAtomically { raw ->
                java.io.DataOutputStream(java.io.BufferedOutputStream(raw, 1 shl 16)).let { out ->
                    out.writeInt(MAGIC); out.writeInt(FORMAT); out.writeInt(lvl)
                    out.writeLong(src.length()); out.writeLong(src.lastModified())
                    out.writeInt(s.size)
                    for (v in s) out.writeInt(v.toInt())
                    for (v in e) out.writeInt(v.toInt())
                    out.writeInt(names.size)
                    for (n in names.keys) out.writeUTF(n.take(IpFilter.MAX_REASON))
                    for (v in idx) out.writeInt(v)
                    out.flush()
                }
            }
        }.onFailure { cacheFile.delete(); Journal.w(TAG, "Cache du filtre IP non écrit", it) }
    }

    /** The cached ranges when they match [src] and [level]; null otherwise. Throws on a damaged cache. */
    fun read(src: File, level: Int): Triple<LongArray, LongArray, Array<String>>? {
        val c = fileOf()
        if (!c.isFile) return null
        java.io.DataInputStream(java.io.BufferedInputStream(c.inputStream(), 1 shl 16)).use { inp ->
            val header = inp.readInt() == MAGIC && inp.readInt() == FORMAT && inp.readInt() == level
            if (!header || inp.readLong() != src.length() || inp.readLong() != src.lastModified()) return null
            val n = inp.readInt()
            // bounded by what the file can hold (8 bytes per range at least): a damaged count allocates nothing big
            require(n >= 0 && n.toLong() * 8 <= c.length()) { "taille $n" }
            val ss = LongArray(n) { inp.readInt().toLong() and 0xFFFFFFFFL }
            val ee = LongArray(n) { inp.readInt().toLong() and 0xFFFFFFFFL }
            val m = inp.readInt()
            require(m in 0..n.coerceAtLeast(1)) { "noms $m" }
            val names = Array(m) { inp.readUTF() }
            val rr = Array(n) { names[inp.readInt()] }
            for (i in 1 until n) require(ss[i] > ee[i - 1]) { "plages non triées" }
            for (i in 0 until n) require(ee[i] >= ss[i]) { "plage inversée" }
            return Triple(ss, ee, rr)
        }
    }

    private companion object {
        const val TAG = "eMule sécurité"

        /** « PFC1 »: version 1 of the binary cache. */
        const val MAGIC = 0x50464331

        /** Raised whenever the parse or the layout changes: an older cache is then read again from the list. */
        const val FORMAT = 1
    }
}
