package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlin.concurrent.withLock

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
    /**
     * Sorted, merged ranges (inclusive, unsigned 32-bit) and their descriptions, swapped as a whole:
     * a lookup never sees the starts of one list with the descriptions of another (#326).
     */
    @Volatile private var table = IpFilterRows.Table.EMPTY

    @Volatile var level: Int = DEFAULT_LEVEL
    @Volatile var enabled: Boolean = true
    val blockedCount = AtomicLong()
    private val recent = ArrayDeque<BlockedHit>()
    @Volatile var updated: Long = 0; private set
    @Volatile var source: String? = null; private set

    private val file get() = File(dir, "ipfilter.dat")

    private val cacheFile get() = File(dir, "ipfilter.cache")

    private val cache = RangesCache { cacheFile }

    /** Opens the text list, read as a stream (#326: never whole in memory); a test replaces it. */
    internal var openList: (File) -> InputStream = { it.inputStream() }

    /** How the last load went: from the binary cache (CX-29) or by reading the text list. */
    @Volatile var loadedFromCache = false; private set

    /**
     * Loads the saved list (raw bytes kept as downloaded so the level can change later). The
     * merged ranges are also kept in a binary cache (CX-29): the next start reads it instead of
     * parsing the whole text list again, as long as the list and the level are the same. The
     * filter is in place when this returns, either way.
     */
    fun load() {
        // A list being unpacked when the app was killed (#326, about 50 MB) is not kept until the next update
        synchronized(BigLists.lock) { File(dir, TMP).delete() }
        // A download left by a killed app, never the one being written now
        if (!downloading.isHeldByCurrentThread && downloading.tryLock()) {
            try {
                File(dir, DOWNLOAD).delete()
            } finally {
                downloading.unlock()
            }
        }
        val f = file
        if (!f.isFile) return
        val cached = runCatching { cache.read(f, level) }
            .onFailure { Journal.w(TAG, "Cache du filtre IP illisible, liste relue", it) }.getOrNull()
        loadedFromCache = cached != null
        if (cached != null) {
            table = cached
            Journal.i(TAG, "Filtre IP : ${cached.size} plages (niveau < $level), depuis le cache")
        }
        if (!loadedFromCache) {
            // the cache is written only from a list read in full: a failed read never becomes an empty cache
            // Read under the lock of the big lists (ticket #192); the cache is written there too, so
            // that a level change applied meanwhile never labels these ranges with another level.
            runCatching {
                synchronized(BigLists.lock) {
                    val lvl = level
                    apply(openList(f).use { IpFilterRows.read(it, lvl) })
                    cache.write(f, lvl, table)
                }
            }.onFailure { Journal.w(TAG, "Filtre IP illisible", it) }
        }
        updated = f.lastModified()
        source = runCatching { File(dir, "ipfilter.source").readText().trim().ifEmpty { null } }.getOrNull()
    }

    /** Replaces the list with [bytes] (any supported format, compressed or not) and saves it. */
    fun replace(bytes: ByteArray, from: String?): Int =
        synchronized(BigLists.lock) { replaceLocked(Packed(bytes.copyOf(minOf(bytes.size, HEAD))) { ByteArrayInputStream(bytes) }, from) }

    /** As [replace], from a downloaded file (#326: the list is never held in memory, packed or not). */
    fun replace(packed: File, from: String?): Int =
        synchronized(BigLists.lock) { replaceLocked(Packed(head(packed)) { packed.inputStream() }, from) }

    private fun replaceLocked(packed: Packed, from: String?): Int {
        // Unpacked straight to a file next to the list (#326: about 50 MB of text, never in memory),
        // then read from it. Checked before anything is installed: a page of HTML instead of the
        // list must not empty the filter in use.
        dir.mkdirs()
        val tmp = File(dir, TMP)
        val usedLevel = level
        val parsed = runCatching {
            tmp.outputStream().use { out ->
                unpackTo(packed, out)
                runCatching { out.fd.sync() }
            }
            tmp.inputStream().use { IpFilterRows.read(it, usedLevel) }
        }.getOrElse {
            tmp.delete()
            throw it
        }
        if (parsed.n == 0) {
            tmp.delete()
            throw IllegalArgumentException(Texts.get("ed2k.ipFilter.aucunePlageReconnue"))
        }
        val n = apply(parsed)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        cache.write(file, usedLevel, table)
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
        // One download at a time per address (#326: the monkey tapped « update » again and again,
        // and six copies of the 13 MB list waited for the lock): a second ask waits for the first
        // and gets its answer instead of downloading the list once more.
        // Downloads of different addresses take turns too: they share one file next to the list.
        return updates.run(url) {
            downloading.withLock {
                val tries = if (url == DEFAULT_URL || url == DEFAULT_URL.replace("http://", "https://")) listOf(url) + FALLBACK_URLS else listOf(url)
                var last: Throwable? = null
                for (u in tries) {
                    val got = File(dir, DOWNLOAD)
                    try {
                        runCatching {
                            dir.mkdirs()
                            fetchList(u, got)
                            return@run replace(got, u)
                        }.onFailure {
                            last = it
                            if (u != tries.last()) Journal.w(TAG, "Filtre IP non lu depuis $u : ${it.message}")
                        }
                    } finally {
                        got.delete()
                    }
                }
                throw last ?: IllegalStateException(Texts.get("ed2k.ipFilter.aucuneAdresse"))
            }
        }
    }

    /** Held while a list is downloaded to [DOWNLOAD] and installed from it. */
    private val downloading = java.util.concurrent.locks.ReentrantLock()

    private val updates = OneAtATime<String, Int>()

    /** Downloads the list to a file next to it, then installs it from there. */
    internal var fetchList: (String, File) -> Unit = { u, f -> ServerList.downloadTo(u, MAX_DOWNLOAD, f) }


    /** Applies the current level again (the raw list is kept on disk). */
    fun reapply() {
        runCatching {
            if (file.isFile) {
                synchronized(BigLists.lock) {
                    val lvl = level
                    apply(openList(file).use { IpFilterRows.read(it, lvl) })
                    cache.write(file, lvl, table)
                }
            }
        }
    }

    fun clear() {
        table = IpFilterRows.Table.EMPTY
        file.delete(); cacheFile.delete(); File(dir, "ipfilter.source").delete()
        updated = 0; source = null
    }

    val size: Int get() = table.size

    fun info() = IpFilterInfo(table.size, blockedCount.get(), updated, source)

    fun recentHits(): List<BlockedHit> = synchronized(recent) { recent.toList().asReversed() }

    /** The reason [a] is filtered, or null. Counts the hit when [count]. */
    fun match(a: InetAddress?, count: Boolean = true): String? {
        if (!enabled || a !is Inet4Address) return null
        val b = a.address
        val ip = ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)
        val t = table
        var lo = 0
        var hi = t.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (t.start(mid) <= ip) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (found < 0 || ip > t.end(found)) return null
        val why = t.why(found).ifEmpty { "filtre IP" }
        if (count) {
            blockedCount.incrementAndGet()
            synchronized(recent) {
                recent.addLast(BlockedHit(a.hostAddress ?: "?", why, System.currentTimeMillis()))
                while (recent.size > 100) recent.removeFirst()
            }
        }
        return why
    }

    /** Sorts, then merges overlapping ranges (the first description wins), in primitive arrays (#326). */
    private fun apply(rows: IpFilterRows.Rows): Int {
        val t = IpFilterRows.merge(rows)
        table = t
        Journal.i(TAG, "Filtre IP : ${t.size} plages (niveau < $level)")
        return t.size
    }

    companion object {
        private const val TMP = "ipfilter.dat.tmp"
        private const val DOWNLOAD = "ipfilter.download.tmp"
        private const val HEAD = 4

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

        /**
         * Gzip or zip (first .dat/.p2p/.txt entry, else the first file) to plain text, written to
         * [out] as it is unpacked (#326: the text is never held whole), at most [MAX_TEXT] bytes.
         */
        fun unpackTo(bytes: ByteArray, out: OutputStream) =
            unpackTo(Packed(bytes.copyOf(minOf(bytes.size, HEAD))) { ByteArrayInputStream(bytes) }, out)

        private fun unpackTo(packed: Packed, out: OutputStream) {
            val b = packed.head
            when {
                isGzip(b) -> GZIPInputStream(packed.open()).use { copyUpTo(it, out) }
                isZip(b) -> unzipTo(packed, out)
                else -> packed.open().use { it.copyTo(out, 1 shl 16) }
            }
        }

        private fun isGzip(b: ByteArray) = b.size >= 2 && b[0] == 0x1F.toByte() && b[1] == 0x8B.toByte()

        private fun isZip(b: ByteArray) = b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()

        private fun head(f: File): ByteArray = f.inputStream().use { s ->
            val b = ByteArray(HEAD)
            var n = 0
            while (n < HEAD) {
                val r = s.read(b, n, HEAD - n)
                if (r < 0) break
                n += r
            }
            b.copyOf(n)
        }

        private fun unzipTo(packed: Packed, out: OutputStream) {
            val wanted = zipEntryToRead(packed) ?: error(Texts.get("ed2k.ipFilter.archiveVide"))
            ZipInputStream(packed.open()).use { z ->
                var k = 0
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    if (k++ == wanted) {
                        copyUpTo(z, out)
                        break
                    }
                }
            }
        }

        /** Which file of the zip is the list (counted among files): the first .dat/.p2p/.txt, else the first. */
        private fun zipEntryToRead(packed: Packed): Int? {
            var count = 0
            ZipInputStream(packed.open()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val n = e.name.lowercase()
                    if (n.endsWith(".dat") || n.endsWith(".p2p") || n.endsWith(".txt")) return count
                    count++
                }
            }
            return if (count > 0) 0 else null
        }

        private fun copyUpTo(input: InputStream, out: OutputStream) {
            val buf = ByteArray(1 shl 16)
            var left = MAX_TEXT.toLong()
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                left -= n
            }
        }

        /**
         * Ranges (start, end, description) blocked at [level]; bad lines are skipped. Read by
         * [IpFilterRows], which the filter itself uses without building this list.
         */
        fun parse(text: ByteArray, level: Int): List<Triple<Long, Long, String>> {
            val rows = IpFilterRows.read(text, level)
            val names = HashMap<String, String>() // one String per distinct description, as before
            return List(rows.n) { i -> rows.why(i).let { w -> Triple(rows.start(i), rows.end(i), names.getOrPut(w) { w }) } }
        }
    }
}

/**
 * Binary cache of the merged ranges (CX-29), tied to the text list it was read from (size, date)
 * and to the level used: the next start reads it instead of parsing the whole list again.
 */
private class RangesCache(private val fileOf: () -> File) {
    /**
     * Writes the ranges in force, tied to [src] (size, date) and the level [lvl] they were read at.
     * Format 2 (#326): the descriptions as one block of bytes and their offsets, as the filter keeps them.
     */
    fun write(src: File, lvl: Int, t: IpFilterRows.Table) {
        val cacheFile = fileOf()
        runCatching {
            cacheFile.writeAtomically { raw ->
                java.io.DataOutputStream(java.io.BufferedOutputStream(raw, 1 shl 16)).let { out ->
                    out.writeInt(MAGIC)
                    out.writeInt(FORMAT)
                    out.writeInt(lvl)
                    out.writeLong(src.length())
                    out.writeLong(src.lastModified())
                    out.writeInt(t.size)
                    for (v in t.starts) out.writeInt(v)
                    for (v in t.ends) out.writeInt(v)
                    for (v in t.reason) out.writeInt(v)
                    out.writeInt(t.reasons.size)
                    for (v in t.reasons.offsets) out.writeInt(v)
                    out.write(t.reasons.bytes)
                    out.flush()
                }
            }
        }.onFailure {
            cacheFile.delete()
            Journal.w(TAG, "Cache du filtre IP non écrit", it)
        }
    }

    /** The cached ranges when they match [src] and [level]; null otherwise. Throws on a damaged cache. */
    fun read(src: File, level: Int): IpFilterRows.Table? {
        val c = fileOf()
        if (!c.isFile) return null
        java.io.DataInputStream(java.io.BufferedInputStream(c.inputStream(), 1 shl 16)).use { inp ->
            val header = inp.readInt() == MAGIC && inp.readInt() == FORMAT && inp.readInt() == level
            if (!header || inp.readLong() != src.length() || inp.readLong() != src.lastModified()) return null
            val n = inp.readInt()
            // bounded by what the file can hold (12 bytes per range at least): a damaged count allocates nothing big
            require(n >= 0 && n.toLong() * 12 <= c.length()) { "taille $n" }
            val ss = IntArray(n) { inp.readInt() }
            val ee = IntArray(n) { inp.readInt() }
            val rr = IntArray(n) { inp.readInt() }
            val m = inp.readInt()
            require(m in 0..n) { "noms $m" }
            val offsets = IntArray(m + 1) { inp.readInt() }
            require(offsets[0] == 0 && (1..m).all { offsets[it] >= offsets[it - 1] } && offsets[m] <= c.length()) { "décalages" }
            val bytes = ByteArray(offsets[m]).also { inp.readFully(it) }
            return IpFilterRows.Table(ss, ee, rr, IpFilterRows.Reasons(bytes, offsets)).also { checked(it) }
        }
    }

    /** A damaged cache throws: descriptions that exist, ranges sorted and not inverted. */
    private fun checked(t: IpFilterRows.Table) {
        val m = t.reasons.size
        for (i in 0 until t.size) {
            require(t.reason[i] in 0 until m) { "nom $i" }
            require(t.end(i) >= t.start(i)) { "plage inversée" }
            if (i > 0) require(t.start(i) > t.end(i - 1)) { "plages non triées" }
        }
    }

    private companion object {
        const val TAG = "eMule sécurité"

        /** « PFC1 »: version 1 of the binary cache. */
        const val MAGIC = 0x50464331

        /**
         * Raised whenever the parse or the layout changes: an older cache is then read again from the
         * list. 2: descriptions as one block of bytes (#326).
         */
        const val FORMAT = 2
    }
}

/** A list as received: its first bytes (to tell gzip, zip and text apart) and a way to read it again. */
private class Packed(val head: ByteArray, val open: () -> InputStream)

/** At most one [run] per key at a time: a call made while one runs waits for it and shares its result. */
internal class OneAtATime<K : Any, T> {
    private val running = HashMap<K, java.util.concurrent.CompletableFuture<T>>()

    fun run(key: K, block: () -> T): T {
        val (job, mine) = synchronized(running) {
            running[key]?.let { it to false } ?: java.util.concurrent.CompletableFuture<T>().also { running[key] = it }.let { it to true }
        }
        if (mine) {
            val r = runCatching(block)
            synchronized(running) { running.remove(key) }
            r.fold({ job.complete(it) }, { job.completeExceptionally(it) })
        }
        return runCatching { job.get() }.getOrElse { e ->
            throw if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e
        }
    }
}
