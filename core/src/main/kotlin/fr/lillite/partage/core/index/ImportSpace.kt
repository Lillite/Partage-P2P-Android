package fr.lillite.partage.core.index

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
    fun short(extra: Long = 0): Boolean = runCatching { free() - extra < floor }.getOrDefault(false)

    /**
     * What the whole import should take, from its start: [rows] rows read from the first
     * [rawBytes] bytes of a file of [totalBytes] (a compressed file reads the same, its ratio
     * stays), at [perTorrent] bytes each in the index. Null while too little is read to tell.
     */
    fun estimate(rows: Long, rawBytes: Long, totalBytes: Long, perTorrent: Long = BYTES_PER_TORRENT): Estimate? {
        if (rows < ESTIMATE_ROWS || rawBytes <= 0 || totalBytes <= 0) return null
        val torrents = (rows.toDouble() * totalBytes / rawBytes).toLong()
        val bytes = torrents * perTorrent
        return Estimate(torrents, bytes, !short(bytes))
    }

    /** [torrents] expected, taking [bytes] in the index; [fits] if they leave the [floor] free. */
    data class Estimate(val torrents: Long, val bytes: Long, val fits: Boolean)

    companion object {
        const val MIN_FREE = 1L shl 30
        const val PERCENT = 5

        /** RS-99: measured by the index bench (SQLite FTS5 with the vocabulary and ranking tables, RS-70). */
        const val BYTES_PER_TORRENT = 1_500L

        /** Rows read before the first estimate (the first rows of a list say little about the rest). */
        const val ESTIMATE_ROWS = 2_000L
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
 * starts again. One import at a time: [key] names the file (its name, size and date), [rows] the
 * rows already in the index. The rows before are read again but not written (writing is the cost of
 * an import), and the few read again near the cut are merged with themselves: never a duplicate.
 */
class ImportResume(private val file: File) {
    /** Rows of [key] to pass over; 0 for another file or none. */
    fun skipFor(key: String): Long = runCatching {
        val lines = file.readLines()
        if (lines.size >= 2 && lines[0] == key) lines[1].toLong().coerceAtLeast(0) else 0L
    }.getOrDefault(0L)

    /** [rows] of [key] read; the last [margin] may not be written yet (they will be read again). */
    fun save(key: String, rows: Long, margin: Long = MARGIN) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(key + "\n" + (rows - margin).coerceAtLeast(0) + "\n")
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
        /** A chunk being written (2 000) and the rows between two progress calls (10 000), read again. */
        const val MARGIN = 12_000L

        /** Names a file: the same file picked again resumes, another one starts from its first row. */
        fun keyOf(name: String, size: Long, modified: Long): String = "$name|$size|$modified".replace('\n', ' ')
    }
}
