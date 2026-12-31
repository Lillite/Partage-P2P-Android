package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.ImportResume
import fr.lillite.partage.core.index.ImportSpace
import fr.lillite.partage.core.index.IndexImport
import fr.lillite.partage.core.index.IndexedTorrent
import java.io.File

/**
 * RS-99: one import of a file into [index], its text lists then its SQLite bases, counted as one
 * file: its rows are numbered across all of them, so an import cut short (a stop, a restart, a lost
 * Wi-Fi) resumes at its row, and a full storage stops it ([ImportSpace]) where a later one resumes.
 */
internal class ImportPass(
    private val index: DhtIndex,
    resumeFile: File,
    private val key: String?,
    private val space: ImportSpace?,
    private val origin: String?,
    private val onProgress: (Int) -> Unit,
) {
    private val resume = ImportResume(resumeFile)

    /** Rows of an earlier cut of the same file, passed over. */
    val skip: Long = key?.let(resume::skipFor) ?: 0L

    /** Rows read before the current part (the text lists, then each base). */
    private var before = 0L
    private var v2 = 0

    /** Stopped short of the free space floor: the next parts are not read. */
    var full = false
        private set

    private val progress: (Int) -> Unit = { read ->
        key?.let { resume.save(it, before + read) }
        runCatching { onProgress((before + read).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
    }

    /** Reads [rows]; [keepDates] for an index exported by the app (RS-71). */
    fun part(rows: Sequence<IndexedTorrent>, keepDates: Boolean = false): Int {
        if (full) return 0
        // DhtIndex.importAll swallows what its sequence throws: a base that fails half-way is told, and stays to resume
        var failure: Exception? = null
        val watched = sequence {
            try {
                for (t in rows) yield(t)
            } catch (@Suppress("TooGenericExceptionCaught") x: Exception) {
                failure = x
            }
        }
        val n = index.importAll(
            watched, keepDates = keepDates, onProgress = progress, origin = origin,
            skip = (skip - before).coerceAtLeast(0), space = space,
        )
        before += index.lastRead
        v2 += index.lastV2Added
        full = index.lastStoppedForSpace
        failure?.let { throw IllegalStateException("Import interrompu après $before lignes : ${it.message ?: it.javaClass.simpleName}", it) }
        return n
    }

    /**
     * Reads the SQLite base [f]: an index exported by the app keeps everything it knew (RS-71), any
     * other base is magnetico's. Null once the storage is full (the next bases wait).
     */
    fun base(f: File): Int? {
        if (full) return null
        return if (IndexImport.isOurs(f)) IndexImport.ours(f) { part(it, keepDates = true) } else IndexImport.magnetico(f) { part(it) }
    }

    /** What the import met, told to the user; read to its end, nothing is left to resume. */
    fun report(added: Int, privates: Int, unreadable: Int, unknownFiles: Int): DataSetReport {
        if (!full) resume.clear()
        return DataSetReport(added, privates, v2, unreadable, unknownFiles, stoppedForSpace = full, resumedAt = skip)
    }
}

/**
 * RS-94: what the last [TorrentEngine.importDataSet] met besides the torrents it added (shown to the user); RS-114: [v2Only] = v2 hashes alone it added.
 * RS-99: [stoppedForSpace] = it stopped short of the free space floor; [resumedAt] = rows of an earlier cut passed over.
 */
data class DataSetReport(
    val added: Int,
    val privates: Int,
    val v2Only: Int,
    val unreadable: Int,
    val unknownFiles: Int,
    val stoppedForSpace: Boolean = false,
    val resumedAt: Long = 0,
)
