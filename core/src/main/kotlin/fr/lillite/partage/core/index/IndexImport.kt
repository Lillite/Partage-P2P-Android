package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.TextScan
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * RS-30: public data sets of torrents read into the local index, chosen by the user: a
 * torrents-csv file (« infohash;name;size_bytes;created_unix;seeders;leechers;completed;scraped_date »),
 * a CSV with a header from any other tool (a bitmagnet export through psql, for instance), or the
 * SQLite database of a magnetico instance. Everything is read lazily, row after row: a file of
 * millions of torrents never sits in memory.
 */
object IndexImport {
    enum class Format { CSV, MAGNETICO }

    /** What the first bytes of a file say it is; null when it is neither. */
    fun detect(head: ByteArray): Format? {
        if (head.size >= SQLITE_MAGIC.size && head.copyOf(SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)) return Format.MAGNETICO
        val firstLine = String(head, Charsets.UTF_8).removePrefix("﻿").lineSequence().firstOrNull().orEmpty()
        return if (Columns.of(Csv.split(firstLine, Csv.delimiterOf(firstLine))) != null) Format.CSV else null
    }

    /**
     * The torrents of a CSV with a header. The separator (« ; », « , » or a tab) is read from the
     * header; quoted fields may hold it. Rows without a valid info-hash or name are skipped.
     */
    fun csv(input: InputStream, now: Long = System.currentTimeMillis(), tally: DataSetFormats.Tally? = null): Sequence<IndexedTorrent> = sequence {
        input.bufferedReader(Charsets.UTF_8).use { r ->
            val header = r.readLine()?.removePrefix("﻿") ?: return@use
            val sep = Csv.delimiterOf(header)
            val cols = Columns.of(Csv.split(header, sep)) ?: return@use
            for (fields in generateSequence { Csv.record(r, sep) }) {
                if (fields.any { it.isNotBlank() }) cols.read(fields, now, tally)?.let { yield(it) }
            }
        }
    }

    /**
     * The torrents of a magnetico database (tables `torrents` and `files`), with up to 20 file
     * paths each. Both tables are read in the order of the torrent ids, side by side. Opened read
     * only, like every base of an import: the user's own file (RS-99, read in place) is never written.
     */
    fun <R> magnetico(file: File, now: Long = System.currentTimeMillis(), block: (Sequence<IndexedTorrent>) -> R): R {
        val db = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY)
        // Closed whatever happens, also when the reader stops early or fails.
        return try {
            val withSwarm = columnsOf(db, "torrents").containsAll(listOf("n_seeders", "n_leechers"))
            val swarm = if (withSwarm) ", n_seeders, n_leechers" else ""
            val hasFiles = runCatching { columnsOf(db, "files").containsAll(listOf("torrent_id", "path")) }.getOrDefault(false)
            db.prepare("SELECT id, info_hash, name, total_size, discovered_on$swarm FROM torrents ORDER BY id").use { t ->
                val files = if (hasFiles) db.prepare("SELECT torrent_id, path FROM files ORDER BY torrent_id, rowid") else null
                try {
                    val cursor = FileCursor(files)
                    block(generateSequence { if (t.step()) t else null }.mapNotNull { row ->
                        val (count, paths) = cursor.filesOf(row.getLong(0))
                        magneticoRow(row, withSwarm, count, paths, now)
                    })
                } finally {
                    files?.close()
                }
            }
        } finally {
            db.close()
        }
    }

    /**
     * RS-71: whether [file] is an index exported by the app ([TorrentStore.exportTo]): a SQLite base
     * whose `torrents` table has the app's own column `ntext` (a magnetico base has none).
     */
    fun isOurs(file: File): Boolean = runCatching {
        val db = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY)
        try {
            "ntext" in SqlRows.columns(db, "torrents")
        } finally {
            db.close()
        }
    }.getOrDefault(false)

    /**
     * RS-71: the torrents of an index exported by the app, with everything it knew (files, swarm,
     * dates, dead scrapes), in the order they were added. Columns a later version added and an
     * older export lacks are read as their default.
     */
    fun <R> ours(file: File, block: (Sequence<IndexedTorrent>) -> R): R {
        val db = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY)
        return try {
            val have = SqlRows.columns(db, "torrents")
            val select = SqlRows.COLUMNS.split(", ").joinToString(", ") { c -> if (c in have) c else DEFAULTS[c] ?: "NULL" }
            db.prepare("SELECT $select FROM torrents ORDER BY id").use { st ->
                block(generateSequence { if (st.step()) st else null }.map { SqlRows.row(it) })
            }
        } finally {
            db.close()
        }
    }

    /** RS-71: what a column missing from an older export reads as. */
    private val DEFAULTS = mapOf("dead" to "0", "first" to "NULL", "dead_since" to "NULL")

    private fun magneticoRow(t: SQLiteStatement, withSwarm: Boolean, files: Int, paths: List<String>, now: Long): IndexedTorrent? {
        val hash = if (t.isNull(1)) null else hashOf(t.getBlob(1))
        val name = if (t.isNull(2)) "" else t.getText(2).trim()
        if (hash == null || name.isEmpty()) return null
        val discovered = if (t.isNull(4)) null else t.getLong(4).takeIf { it > 0 }?.let { it * 1000 }
        val seeds = if (withSwarm && !t.isNull(5)) t.getLong(5).toInt().coerceAtLeast(0) else null
        val peers = if (withSwarm && !t.isNull(6)) t.getLong(6).toInt().coerceAtLeast(0) else null
        return IndexedTorrent(
            hash = hash, name = name, size = if (t.isNull(3)) 0 else t.getLong(3).coerceAtLeast(0),
            files = files, paths = paths, seen = discovered?.coerceAtMost(now) ?: now,
            kind = Classifier.classify(name).kind.name, seeds = seeds, peers = peers,
            published = discovered?.coerceAtMost(now),
        )
    }

    /** Walks the `files` table along the torrents (both in id order): the files of each torrent, counted. */
    private class FileCursor(private val st: SQLiteStatement?) {
        private var pending: Pair<Long, String>? = null
        private var done = st == null

        fun filesOf(id: Long): Pair<Int, List<String>> {
            var count = 0
            val paths = ArrayList<String>()
            while (true) {
                // Files of later torrents stay pending; those of earlier ones (without a torrent) are skipped.
                val (tid, path) = peek()?.takeIf { it.first <= id } ?: break
                pending = null
                if (tid == id) {
                    count++
                    if (paths.size < MAX_PATHS) paths += path
                }
            }
            return count to paths
        }

        private fun peek(): Pair<Long, String>? {
            if (pending == null && !done) {
                val s = st ?: return null
                pending = if (s.step()) s.getLong(0) to (if (s.isNull(1)) "" else s.getText(1)) else null
                if (pending == null) done = true
            }
            return pending
        }
    }

    private fun columnsOf(db: SQLiteConnection, table: String): Set<String> = SqlRows.columns(db, table)

    /**
     * A hash in hexadecimal (40), PostgreSQL's « \x » form, base 32 (32), base 64 (RS-94: 27 or 28
     * with its « = »), or 20 raw bytes; RS-114: a v2 hash (64 hexadecimal, or « urn:btmh:1220… »);
     * null otherwise.
     */
    fun hashOf(raw: String): String? {
        val t = raw.trim().removePrefix("\\x")
        // RS-114: behind « urn:btmh:1220 », exactly a SHA-256 in hexadecimal; behind « urn:btih: », never one
        if (t.startsWith("urn:btmh:1220", true)) return t.substring(13).takeIf { isHex(it, 64) }?.lowercase()?.takeIf { h -> h.any { it != '0' } }
        val btih = t.startsWith("urn:btih:", true)
        val s = if (btih) t.substring(9) else t
        return when {
            isHex(s, 40) || (!btih && isHex(s, 64)) -> s.lowercase()
            s.length == 32 -> base32(s.uppercase())
            (s.length == 28 && s.endsWith("=")) || s.length == 27 -> base64Hash(s)
            else -> null
        }?.takeIf { h -> h.any { it != '0' } }
    }

    fun hashOf(raw: ByteArray): String? = if (raw.size == 20) raw.joinToString("") { "%02x".format(it) }.takeIf { it != "0".repeat(40) } else null

    private fun base32(s: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var bits = 0L
        var count = 0
        val out = StringBuilder(40)
        for (c in s) {
            val v = alphabet.indexOf(c)
            if (v < 0) return null
            bits = (bits shl 5) or v.toLong()
            count += 5
            while (count >= 4) {
                count -= 4
                out.append("0123456789abcdef"[((bits shr count) and 0xF).toInt()])
            }
        }
        return out.toString()
    }

    /** A date as seconds or milliseconds since 1970, or as ISO text (with or without its zone); null if unreadable. */
    fun timeOf(raw: String): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        s.toLongOrNull()?.let { return (if (it < SECONDS_LIMIT) it * 1000 else it).takeIf { ms -> ms > 0 } }
        return englishDate(s) ?: isoTime(s)
    }

    /** Where each wanted column is in a CSV header (names of torrents-csv, bitmagnet, magnetico and others). */
    internal class Columns(private val at: Map<String, Int>) {
        fun torrent(f: List<String>, now: Long): IndexedTorrent? {
            val hash = get(f, "hash")?.let(::hashOf) ?: return null
            val name = get(f, "name")?.trim().orEmpty()
            if (name.isEmpty()) return null
            val published = get(f, "created")?.let(::timeOf)?.coerceAtMost(now)
            val seen = published ?: now
            val seeds = get(f, "seeds")?.trim()?.toIntOrNull()?.coerceAtLeast(0)
            return IndexedTorrent(
                hash = hash, name = name, size = get(f, "size")?.trim()?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                // No file list in a CSV: « name only » until the metadata is read from the swarm (never trusted as such).
                files = 0, seen = seen,
                kind = Classifier.classify(name).kind.name, seeds = seeds,
                peers = get(f, "peers")?.trim()?.toIntOrNull()?.coerceAtLeast(0),
                scraped = if (seeds == null) null else get(f, "scraped")?.let(::timeOf),
                published = published,
            )
        }

        /**
         * RS-94: [torrent], except that a row marked private (a `private` column of bitmagnet's
         * exports) never comes out; private and unreadable rows are counted in [tally].
         */
        fun read(f: List<String>, now: Long, tally: DataSetFormats.Tally?): IndexedTorrent? {
            if (get(f, "private")?.trim()?.lowercase() in PRIVATE) {
                tally?.let { it.privates++ }
                return null
            }
            return torrent(f, now) ?: null.also { tally?.let { it.unreadable++ } }
        }

        private fun get(f: List<String>, what: String) = at[what]?.let { f.getOrNull(it) }

        companion object {
            private val ALIASES = mapOf(
                // RS-94: « hash(b64) », « #added » and « size(bytes) » head The Pirate Bay's dumps
                "hash" to listOf("infohash", "info_hash", "hash", "btih", "infohash_v1", "hash(b64)"),
                "name" to listOf("name", "title"),
                "size" to listOf("size_bytes", "size", "total_size", "length", "size(bytes)"),
                "seeds" to listOf("seeders", "seeds", "complete", "n_seeders"),
                "peers" to listOf("leechers", "peers", "incomplete", "n_leechers"),
                "created" to listOf("created_unix", "discovered_on", "created_at", "created", "published", "#added", "added", "dt"),
                "scraped" to listOf("scraped_date", "scraped_at", "updated_on", "updated_at"),
                "private" to listOf("private", "is_private"),
            )
            private val PRIVATE = setOf("t", "true", "1")

            /** Null when the header has no info-hash or no name column. */
            fun of(header: List<String>): Columns? {
                val names = header.map { it.trim().trim('"').lowercase() }
                val at = ALIASES.mapNotNull { (what, aliases) ->
                    aliases.firstNotNullOfOrNull { a -> names.indexOf(a).takeIf { it >= 0 } }?.let { what to it }
                }.toMap()
                return if ("hash" in at && "name" in at) Columns(at) else null
            }
        }
    }

    /** CSV records: quoted fields may hold the separator, quotes (doubled) and line breaks. */
    internal object Csv {
        fun delimiterOf(header: String): Char = listOf(';', ',', '\t').maxBy { c -> header.count { it == c } }

        fun split(line: String, sep: Char): List<String> = parse(line, sep).first

        /** One record, which may span several lines when a quoted field holds a line break; null at the end. */
        fun record(r: BufferedReader, sep: Char): List<String>? {
            var text = r.readLine() ?: return null
            var (fields, open) = parse(text, sep)
            var extra = 0
            while (open && extra < MAX_RECORD_LINES) {
                text += "\n" + (r.readLine() ?: break)
                parse(text, sep).let { fields = it.first; open = it.second }
                extra++
            }
            return fields
        }

        /** The fields of [text], and whether a quoted field is still open at its end. */
        private fun parse(text: String, sep: Char): Pair<List<String>, Boolean> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var quoted = false
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cur.append('"'); i++ }
                    c == '"' -> quoted = !quoted
                    !quoted && c == sep -> { out += cur.toString(); cur.clear() }
                    else -> cur.append(c)
                }
                i++
            }
            out += cur.toString()
            return out to quoted
        }

        private const val MAX_RECORD_LINES = 50
    }

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    private const val MAX_PATHS = 20

    /** Below this, a number is seconds since 1970 (year 2286); above, milliseconds. */
    private const val SECONDS_LIMIT = 10_000_000_000L
}

/** RS-94: a hash in base 64 (The Pirate Bay's dumps), with or without its padding. */
private fun base64Hash(s: String): String? = runCatching { java.util.Base64.getDecoder().decode(s.trimEnd('=') + "=") }.getOrNull()
    ?.let(IndexImport::hashOf)

private val ENGLISH_DATE = Regex("""\d{4}-[A-Za-z]{3}-\d{2}( \d{2}:\d{2}(:\d{2})?)?""")

/** RS-94: « 2008-Dec-17 08:12:18 », the dates of The Pirate Bay's dumps (always in English, UTC). */
private fun englishDate(s: String): Long? {
    if (!ENGLISH_DATE.matches(s)) return null
    val pattern = when {
        s.length > 17 -> "yyyy-MMM-dd HH:mm:ss"
        s.length > 11 -> "yyyy-MMM-dd HH:mm"
        else -> "yyyy-MMM-dd"
    }
    // « Dec », « DEC » and « dec » alike
    val f = java.time.format.DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(java.util.Locale.ENGLISH)
    return runCatching {
        if (s.length > 11) LocalDateTime.parse(s, f).toInstant(ZoneOffset.UTC).toEpochMilli()
        else java.time.LocalDate.parse(s, f).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }.getOrNull()
}

/** An ISO day, or an ISO time with or without its zone. */
private fun isoTime(s: String): Long? {
    if (Regex("""\d{4}-\d{2}-\d{2}""").matches(s)) return runCatching { java.time.LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
    val iso = s.replace(' ', 'T').let { if (Regex("[+-]\\d\\d$").containsMatchIn(it)) "$it:00" else it }
    return runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
}

/** RS-114: a v2 hash (64 hexadecimal: BitTorrent v2, BEP 52) and not a v1 one. */
fun isV2Hash(hash: String): Boolean = hash.length == V2_HEX_LENGTH

private const val V2_HEX_LENGTH = 64

private fun isHex(s: String, length: Int) = s.length == length && s.all(TextScan::isHex)
