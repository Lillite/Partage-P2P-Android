package fr.lillite.partage.core.sql

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.DamagedFiles
import java.io.File

/**
 * PN-6: a SQLite base damaged by the storage (a power cut, a worn memory) no longer stays closed
 * for ever. Only a damage counts ([SqliteErrors.isDamage]): no room, a file that cannot be read now or SQLite
 * that does not load change nothing to the base.
 *
 * 1. The damaged base goes aside ([PENDING]) and a new one is made at once, so the app works.
 * 2. Its owner takes back every row that still reads ([RowRescue]) from [pending].
 * 3. Only then ([done]) is it kept as « .illisible-<time> », or deleted. A stop, or no room, before
 *    that: the same rescue starts again at the next opening.
 *
 * A damage met later, while the base serves, is noted ([watched]) and treated at the next opening.
 */
internal object BaseRepair {
    private const val PENDING = ".abimee"
    const val NOTED = ".a-reparer"
    const val EMPTIED = ".a-vider"
    private const val TRIED = ".essais"
    private const val TRIES = 3
    private val SIDES = listOf("", "-wal", "-shm", TRIED, EMPTIED)

    /** What [make] gives from [base]; when the base is damaged, from a new one, the damaged one put aside. */
    inline fun <T> open(base: File, make: () -> T): T {
        val noted = File(base.path + NOTED)
        val emptied = File(base.path + EMPTIED)
        if (noted.exists() || emptied.exists()) {
            if (base.exists()) putAside(base)
            if (emptied.exists()) pending(base).forEach { File(it.path + EMPTIED).createNewFile() }
            emptied.delete()
            noted.delete()
        }
        // no exception class of SQLite named here: it is not the same one on Android and elsewhere
        return runCatching { make() }.getOrElse { e ->
            if (!SqliteErrors.isDamage(e) || !base.exists()) throw e
            // noted first: stopped in the middle, the next start ends it
            runCatching { noted.createNewFile() }
            putAside(base)
            noted.delete()
            make()
        }
    }

    fun putAside(base: File) {
        Journal.w("Bases", "${base.name} est abîmé : mis de côté, un nouveau est fait")
        // an earlier one not taken back yet stays beside, each with its own journal
        val to = names(base).first { !it.exists() }
        // the journal holds the last writes: it goes first, a base never waits without its own
        // (a stop between the two: it is already there, and stays)
        val wal = File(base.path + "-wal")
        if (wal.length() > 0) File(to.path + "-wal").delete()
        if (wal.length() > 0) wal.renameTo(File(to.path + "-wal")) else wal.delete()
        check(base.renameTo(to)) { "${base.name} abîmé, impossible à mettre de côté" }
        to.setLastModified(System.currentTimeMillis())
        File(base.path + "-shm").delete()
    }

    private fun names(base: File) = generateSequence(1) { it + 1 }.map { File(base.path + PENDING + if (it == 1) "" else "-$it") }

    /** The damaged bases whose rows are still to be taken back, the first put aside first. */
    fun pending(base: File): List<File> {
        val name = Regex(Regex.escape(base.name + PENDING) + """(-\d+)?""")
        return base.absoluteFile.parentFile?.listFiles { f -> name.matches(f.name) }.orEmpty().sortedBy { it.lastModified() }
    }

    /**
     * The rows of [old] are taken back: it is kept under its last name ([keep]), or only a trace of it
     * (an empty file). With [last], those of earlier repairs go: these bases are large.
     */
    fun done(base: File, old: File, keep: Boolean, last: Boolean) {
        if (!keep && old.exists()) old.outputStream().close()
        DamagedFiles.keep(old, base.name, last)
        (SIDES - "").forEach { File(old.path + it).delete() }
    }

    /**
     * The storage did not give a part of [old]: it waits for another start, [TRIES] times in all.
     * False when it was the last one.
     */
    fun again(old: File): Boolean {
        val tries = File(old.path + TRIED)
        runCatching { tries.appendText(".") }
        return tries.length() in 1 until TRIES
    }

    /**
     * The user empties the store: [work] does it, and nothing of a damaged base comes back
     * ([wasEmptied]), even if the app is stopped on the way. False when the base is too damaged to be
     * emptied now: it is done at the next opening.
     */
    fun empty(base: File, work: () -> Unit): Boolean {
        val mark = File(base.path + EMPTIED)
        runCatching { mark.createNewFile() }
        val failure = runCatching(work).exceptionOrNull()
        if (failure != null && SqliteErrors.isDamage(failure)) return false
        if (failure == null) forget(base)
        mark.delete()
        if (failure != null) throw failure
        return true
    }

    /** Of [old], put aside, the user wanted nothing any more. */
    fun wasEmptied(old: File): Boolean = File(old.path + EMPTIED).exists()

    private fun forget(base: File) {
        pending(base).forEach { old -> SIDES.forEach { File(old.path + it).delete() } }
    }

    /** [db], a damage met by any reading or writing noted beside [base]. */
    fun watched(base: File, db: SQLiteConnection): SQLiteConnection = Watched(db) { e ->
        val noted = File(base.path + NOTED)
        if (SqliteErrors.isDamage(e) && !noted.exists()) {
            runCatching { noted.createNewFile() }
            Journal.w("Bases", "${base.name} est abîmé : réparé au prochain démarrage de l'appli (${e.message})")
        }
    }

    /**
     * Opens the damaged base to read it (never makes one: the user may have just emptied the store). False when nothing of it opens, for its damage; any other
     * failure (memory, too many files open) goes up: it will read at another start.
     */
    fun reading(old: File, block: (SQLiteConnection) -> Unit): Boolean {
        val db = runCatching { BundledSQLiteDriver().open(old.path, SQLITE_OPEN_READWRITE) }.getOrElse { if (SqliteErrors.isDamage(it)) return false else throw it }
        try {
            block(db)
        } finally {
            runCatching { db.close() }
        }
        return true
    }

    private class Watched(private val db: SQLiteConnection, private val failed: (Throwable) -> Unit) : SQLiteConnection by db {
        override fun prepare(sql: String): SQLiteStatement =
            WatchedStatement(runCatching { db.prepare(sql) }.onFailure(failed).getOrThrow(), failed)
    }

    private class WatchedStatement(private val st: SQLiteStatement, private val failed: (Throwable) -> Unit) : SQLiteStatement by st {
        override fun step(): Boolean = runCatching { st.step() }.onFailure(failed).getOrThrow()
    }
}
