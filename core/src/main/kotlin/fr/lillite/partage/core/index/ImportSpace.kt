package fr.lillite.partage.core.index

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

/**
 * RS-99: the room an import of a list may take. While a list is imported, the index's own floor
 * (200 000 torrents, RS-70) does not hold: the import stops cleanly once less than [minFree] or less
 * than [percent] % of the storage is left, whichever is bigger. A free space that cannot be read
 * never stops it (the full disk itself still fails the write, all or nothing).
 */
class ImportSpace(
    private val free: () -> Long,
    private val total: () -> Long,
    val minFree: Long = MIN_FREE,
    val percent: Int = PERCENT,
) {
    /** The free space the import leaves at least. */
    val floor: Long get() = maxOf(minFree, runCatching(total).getOrDefault(0L) / 100 * percent.coerceIn(0, 100))

    /** Less than [floor] would be left once [extra] more bytes are written. */
    fun short(extra: Long = 0): Boolean = runCatching {
        // a storage whose size cannot be read (File answers 0) is unknown, never full
        total() > 0 && free() - extra < floor
    }.getOrDefault(false)

    /**
     * What the whole import should take, from its first progress: [rows] rows read from the first
     * [rawBytes] bytes of a file of [totalBytes] (a compressed file reads the same, its ratio
     * stays), at [perTorrent] bytes each in the index. Null while too little is read to tell.
     */
    fun estimate(rows: Long, rawBytes: Long, totalBytes: Long, perTorrent: Long = BYTES_PER_TORRENT): Estimate? {
        if (rows < ESTIMATE_ROWS || rawBytes <= 0 || totalBytes <= 0) return null
        val torrents = (rows.toDouble() * totalBytes / rawBytes).toLong()
        val bytes = torrents * perTorrent
        // what is read is written already: only the rest must still fit
        val rest = (bytes.toDouble() * (totalBytes - rawBytes).coerceAtLeast(0) / totalBytes).toLong()
        return Estimate(torrents, bytes, !short(rest))
    }

    /** [torrents] expected, taking [bytes] in the index; [fits] if they leave the [floor] free. */
    data class Estimate(val torrents: Long, val bytes: Long, val fits: Boolean)

    companion object {
        const val MIN_FREE = 1L shl 30
        const val PERCENT = 5

        /** RS-99: measured by the index bench (SQLite FTS5 with the vocabulary and ranking tables, RS-70). */
        const val BYTES_PER_TORRENT = 1_500L

        /** Rows read before the first estimate (the first rows of a list say little about the rest). */
        const val ESTIMATE_ROWS = 10_000L
    }
}

/** RS-99: counts the bytes read through it (the progress of an import in bytes, its estimate). */
class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    @Volatile var count = 0L
        private set

    override fun read(): Int = super.read().also { if (it >= 0) count++ }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }

    override fun skip(n: Long): Long = super.skip(n).also { if (it > 0) count += it }

    // no mark/reset: a reset would count the same bytes twice
    override fun markSupported(): Boolean = false
}

/**
 * RS-99: where an import cut short (a stop, a restart of the phone, a Wi-Fi lost, a full disk)
 * starts again. One import at a time: [key] names the file (its name, size, date and first bytes),
 * the rows saved are those surely written in the index. They are read again but not written
 * (writing is the cost of an import): never a duplicate.
 */
class ImportResume(private val file: File) {
    /** Rows of [key] to pass over; 0 for another file or none. */
    fun skipFor(key: String): Long = runCatching {
        val lines = file.readLines()
        if (lines.size >= 2 && lines[0] == key) lines[1].toLong().coerceAtLeast(0) else 0L
    }.getOrDefault(0L)

    /** [rows] of [key] are written in the index. */
    fun save(key: String, rows: Long) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(key + "\n" + rows.coerceAtLeast(0) + "\n")
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** The import ended (read to its end): nothing to resume. */
    fun clear() {
        file.delete()
    }

    companion object {
        /**
         * Names a file: the same file picked again resumes, another one starts from its first row.
         * Null when neither its size, its date nor its first bytes [head] are known (a key made of
         * unknowns would take another file for it); [head] tells apart two files alike otherwise.
         */
        fun keyOf(name: String, size: Long, modified: Long, head: ByteArray = ByteArray(0)): String? {
            if (size <= 0 && modified <= 0 && head.isEmpty()) return null
            val print = if (head.isEmpty()) "" else java.security.MessageDigest.getInstance("SHA-256").digest(head).joinToString("") { "%02x".format(it) }.take(16)
            return "$name|$size|$modified|$print".replace('\n', ' ')
        }
    }
}

/** RS-99: a SQLite base of an import, looked at before it is read. */
object ImportBase {
    /**
     * RS-99: the torrents [file] holds, if SQLite can read it where it is (a base lent by the
     * system, a base in WAL mode beside which nothing can be written are not); null otherwise.
     */
    fun torrentsIn(file: File): Long? = runCatching {
        val db = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY)
        try {
            SqlRows.long(db, "SELECT count(*) FROM torrents")
        } finally {
            db.close()
        }
    }.getOrNull() ?: RarbgBase.count(file)
}
