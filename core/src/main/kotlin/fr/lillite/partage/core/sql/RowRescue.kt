package fr.lillite.partage.core.sql

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import java.io.File

/**
 * PN-6: reads every row a damaged base still gives. A reading stops at the first damaged page: the
 * next number that reads is then looked for (further and further, then back to the nearest), and
 * the reading goes on from there. An undamaged part costs one reading, as usual.
 */
internal object RowRescue {
    /** Further than any row number a phone will ever reach. */
    private const val TOP = 1L shl 40

    private const val MARGIN = 64L * 1024 * 1024
    private const val NEAR = 256L

    /** Is there room to write again what [old] holds? */
    fun fits(old: File): Boolean = (old.absoluteFile.parentFile?.usableSpace ?: 0L) >= old.length() + MARGIN

    /**
     * Each row of [table], read by [row] from [columns] (from place 1; place 0 is its number) and
     * given to [take]. A row that does not read is left out; a failure of [take], or one that is not
     * the base's ([SqliteErrors.isDamage]), goes up. False when the storage itself did not give a part
     * of the file: it may give it another time.
     */
    fun <R : Any> each(db: SQLiteConnection, table: String, columns: String, row: (SQLiteStatement) -> R?, take: (R) -> Unit): Boolean {
        val sql = "SELECT id, $columns FROM $table WHERE id > ? ORDER BY id"
        val reader = Reader(db, sql)
        var from: Long? = 0L
        var leap = 1L
        while (from != null) {
            val stopped = reader.readFrom(from, row, take)
            // nothing new there (an old page answers in the place of the lost one): further and further, so it always ends
            leap = if (stopped != from) 1L else leap * 2
            from = stopped?.takeIf { it < TOP - leap }?.let { reader.nextReadable(it + leap - 1) }
        }
        return !reader.unread
    }

    private class Reader(private val db: SQLiteConnection, private val sql: String) {
        /** The storage did not give a part of the file. */
        var unread = false
            private set

        /** [block]'s value, null for a damage of the base; any other failure goes up. */
        private fun <T : Any> reading(block: () -> T): T? = runCatching(block).getOrElse { e ->
            if (SqliteErrors.isUnread(e)) unread = true else if (!SqliteErrors.isDamage(e) && !SqliteErrors.isWithoutTable(e)) throw e
            null
        }

        /** Null when the end is reached, else the last number read before the damage. */
        fun <R : Any> readFrom(from: Long, row: (SQLiteStatement) -> R?, take: (R) -> Unit): Long? {
            var last = from
            val st = reading { db.prepare(sql) } ?: return null
            st.use { s ->
                s.bindLong(1, from)
                while (true) {
                    if (!(reading { s.step() } ?: return last)) return null
                    val id = runCatching { s.getLong(0) }.getOrNull() ?: return last
                    // an old page in the place of a newer one gives numbers already passed: never go back
                    if (id <= last) continue
                    last = id
                    runCatching { row(s) }.getOrNull()?.let(take)
                }
            }
        }

        fun nextReadable(at: Long): Long? {
            // one by one first: what reads between two damages close to each other is not passed over
            var step = 1L
            while (step < NEAR && !readable(at + step)) step++
            while (step < TOP && !readable(at + step)) step *= 2
            if (step >= TOP) return null
            var bad = at + step / 2
            var good = at + step
            while (good - bad > 1) {
                val mid = bad + (good - bad) / 2
                if (readable(mid)) good = mid else bad = mid
            }
            return good
        }

        private fun readable(from: Long): Boolean = reading {
            db.prepare("$sql LIMIT 1").use { s ->
                s.bindLong(1, from)
                s.step()
            }
        } != null
    }

    /** The texts of [column], from both ends when the middle is damaged (a table without row numbers). */
    fun texts(db: SQLiteConnection, table: String, column: String, take: (String) -> Unit) {
        if (!textsIn(db, "SELECT $column FROM $table ORDER BY $column", take)) textsIn(db, "SELECT $column FROM $table ORDER BY $column DESC", take)
    }

    private fun textsIn(db: SQLiteConnection, sql: String, take: (String) -> Unit): Boolean {
        val st = runCatching { db.prepare(sql) }.getOrNull() ?: return false
        st.use { s ->
            while (true) {
                if (!(runCatching { s.step() }.getOrNull() ?: return false)) return true
                runCatching { s.getText(0) }.getOrNull()?.let(take)
            }
        }
    }
}
