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
    key: String?,
    private val space: ImportSpace?,
    private val origin: String?,
    private val onProgress: (Int) -> Unit,
    /** RS-99: why the import must wait now (a low battery, by the user's rule), null to go on. */
    private val pause: ImportPause = ImportPause.NEVER,
) {
    private val resume = ImportResume(resumeFile)

    /** Only a list resumes (its rows are written chunk by chunk, each one known). */
    private val key = key?.takeIf { origin != null }

    /** What the resume says of this file, whether or not its list is still there. */
    private val saved: Long = this.key?.let(resume::skipFor) ?: 0L

    /** Its list is in the index; null when the index cannot answer. */
    private val listThere: Boolean? = if (this.key == null || saved == 0L) false else origin?.let(index::hasOrigin)

    /**
     * Rows of an earlier cut of the same file, passed over; none if its list is no longer in the
     * index (the index emptied or restored, the list removed): it is all read again.
     */
    val skip: Long = if (listThere == true) saved else 0L

    /** Never saved below: what is written, or what was saved when the index could not tell. */
    private val floor: Long = if (listThere == null) saved else skip

    /** Rows read before the current part (the text lists, then each base). */
    private var before = 0L
    private var v2 = 0

    /** Stopped short of the free space floor: the next parts are not read. */
    var full = false
        private set

    private var stats = DhtIndex.ImportStats()

    private val progress: (Int) -> Unit = { read ->
        // never behind the cut it resumes (rows passed over are written already)
        save(before + stats.written)
        runCatching { onProgress((before + read).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
    }

    private fun save(rows: Long) {
        key?.let { resume.save(it, maxOf(rows, floor)) }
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
        stats = DhtIndex.ImportStats()
        val n = index.importAll(
            watched, keepDates = keepDates, onProgress = progress, origin = origin,
            skip = (skip - before).coerceAtLeast(0), space = space, stats = stats,
            // RS-99: waits between two chunks (nothing being written), until the rule lets it go on
            between = pause::waitWhileBlocked,
        )
        save(before + stats.written)
        before += stats.read
        v2 += stats.v2Added
        full = stats.stoppedForSpace
        val cause = stats.writeFailure ?: failure
        // RS-103: a stop asked is a cancel, not a failure (its resume line is saved above)
        if (cause is java.util.concurrent.CancellationException) throw cause
        cause?.let { throw IllegalStateException("Import interrompu après $before lignes : ${it.message ?: it.javaClass.simpleName}", it) }
        return n
    }

    /**
     * Reads the SQLite base [f]: an index exported by the app keeps everything it knew (RS-71), any
     * other base is magnetico's. Null once the storage is full (the next bases wait).
     */
    fun base(f: File): Int? {
        if (full) return null
        return when {
            IndexImport.isOurs(f) -> IndexImport.ours(f) { part(it, keepDates = true) }

            // RS-108: the backup of a closed site's catalogue
            fr.lillite.partage.core.index.RarbgBase.isRarbg(f) -> fr.lillite.partage.core.index.RarbgBase.torrents(f) { part(it) }

            else -> IndexImport.magnetico(f) { part(it) }
        }
    }

    /** What the import met, told to the user; read to its end, nothing is left to resume. */
    fun report(added: Int, privates: Int, unreadable: Int, unknownFiles: Int): DataSetReport {
        if (!full && key != null) resume.clear()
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
    /** RS-103: the list had not changed since it was last imported whole: nothing was read. */
    val unchanged: Boolean = false,
)

/**
 * RS-99: the pause of an import, checked at each progress (every 10 000 rows, between two chunks
 * written): while [blocked] gives a reason (the battery below the user's threshold, not charging),
 * the import waits, [onPaused] told of it, and looks again every [pollMs]. [onResumed] once it goes on.
 */
class ImportPause(
    private val blocked: () -> String?,
    private val onPaused: (String) -> Unit = {},
    private val onResumed: () -> Unit = {},
    private val pollMs: Long = POLL_MS,
    private val sleep: (Long) -> Unit = Thread::sleep,
    /** RS-103: the import is to end now (Android stops the update job): thrown as a cancel, its resume line kept. */
    private val stopped: () -> Boolean = { false },
) {
    fun waitWhileBlocked() {
        if (stopped()) throw java.util.concurrent.CancellationException("import arrêté")
        var waited = false
        while (true) {
            val why = runCatching(blocked).getOrNull() ?: break
            if (!waited) runCatching { onPaused(why) }
            waited = true
            sleep(pollMs)
            // the « Arrêter » button and Android's stop are heard during a battery pause too
            if (stopped()) throw java.util.concurrent.CancellationException("import arrêté")
        }
        if (waited) runCatching(onResumed)
    }

    companion object {
        const val POLL_MS = 30_000L

        /** No rule: never waits. */
        val NEVER = ImportPause({ null })
    }
}
