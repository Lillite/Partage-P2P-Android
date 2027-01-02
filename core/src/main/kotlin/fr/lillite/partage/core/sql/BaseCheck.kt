package fr.lillite.partage.core.sql

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import fr.lillite.partage.core.Journal
import java.io.File

/**
 * PN-28: a SQLite base read from its first page to its last while it serves, to find a damage of the
 * storage before the user does, while a good backup still exists. A damaged base is noted as in
 * [BaseRepair]: repaired at the next start of the app.
 */
object BaseCheck {
    enum class Result { GOOD, DAMAGED, STOPPED, UNKNOWN }

    /** What SQLite says of a row that breaks a rule of its table: not a damage of the storage. */
    private val RULES = Regex("""^(NULL value|CHECK constraint|NUMERIC value|TEXT value|non-)""")

    /** [stop] is asked between two tables. */
    fun check(base: File, stop: () -> Boolean = { false }): Result {
        if (!base.isFile) return Result.UNKNOWN
        val result = runCatching {
            // never makes a base; a second reader beside the store that uses it
            val db = BundledSQLiteDriver().open(base.path, SQLITE_OPEN_READWRITE)
            try {
                read(db, stop)
            } finally {
                db.close()
            }
        }.getOrElse { if (SqliteErrors.isDamage(it)) Result.DAMAGED else Result.UNKNOWN }
        if (result == Result.DAMAGED) {
            runCatching { File(base.path + BaseRepair.NOTED).createNewFile() }
            Journal.w("Bases", "${base.name} : abîmé, vu au contrôle régulier, réparé au prochain démarrage de l'appli")
        }
        return result
    }

    private fun read(db: SQLiteConnection, stop: () -> Boolean): Result {
        val tables = ArrayList<String>()
        db.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND sql NOT LIKE 'CREATE VIRTUAL%'").use { while (it.step()) tables += it.getText(0) }
        for (name in tables) {
            if (stop()) return Result.STOPPED
            db.prepare("PRAGMA quick_check('${name.replace("'", "''")}')").use {
                while (it.step()) {
                    val said = it.getText(0)
                    if (said != "ok" && !RULES.containsMatchIn(said)) return Result.DAMAGED
                }
            }
        }
        return Result.GOOD
    }

    /** The names of the [bases] found damaged and not repaired yet. */
    fun noted(bases: List<File>): List<String> = bases.filter { File(it.path + BaseRepair.NOTED).exists() }.map { it.name }
}
