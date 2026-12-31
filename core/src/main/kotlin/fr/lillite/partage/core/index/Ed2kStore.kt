package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File

/**
 * RS-137: one file of the local eMule index on disk: what the last answer said of it, when it was
 * first and last seen, how it came ([origins], bits of [Origin]) and whether the user's own search
 * brought it ([user]).
 */
data class Ed2kStoredFile(
    val md4: String,
    val name: String,
    val size: Long,
    val sources: Int = 0,
    val complete: Int = 0,
    val seen: Long = 0,
    val first: Long = seen,
    val origins: Int = 0,
    val user: Boolean = false,
)

/**
 * RS-137, RS-138: the local eMule index in SQLite, like the DHT index (RS-64): one row per MD4, its
 * name lowered and without accents in a trigram full-text table, so that a search keeps finding a
 * word inside a name as the old in-memory index did (every term contained in the name).
 *
 * Past [capacity] files, those kept first are the ones the user's searches brought, then those with
 * many (complete) sources, then the most recent (as RS-11 for the DHT): without that order, the
 * harvest (about 30 000 files an hour) would fill 200 000 places in 7 hours with its own words.
 * Every call is serialised.
 */
class Ed2kStore private constructor(private val db: SQLiteConnection, private val capacity: () -> Int) : AutoCloseable {
    private val lock = Any()

    /** RS-138: how a file came; a file keeps every way it came. */
    object Origin {
        const val USER = 1
        const val KAD = 2
        const val SERVER = 4
        const val PUBLISHED = 8
    }

    val count: Int get() = synchronized(lock) { StoreSql.scalar(db, "SELECT count(*) FROM files").toInt() }

    /** Files per origin bit (for the diagnostic and the index page). */
    fun countsByOrigin(): Map<Int, Int> = synchronized(lock) {
        listOf(Origin.USER, Origin.KAD, Origin.SERVER, Origin.PUBLISHED).associateWith { bit ->
            db.prepare("SELECT count(*) FROM files WHERE origins & ? != 0").use { st ->
                st.bindLong(1, bit.toLong())
                if (st.step()) st.getLong(0).toInt() else 0
            }
        }
    }

    /**
     * Records [files] in one transaction: a known file takes the newest answer (name, sources,
     * complete sources, last seen) and keeps its first sighting, every origin it came by and the
     * user's mark. Then the index is held to its capacity. The count of new files is returned.
     */
    fun put(files: List<Ed2kStoredFile>): Int = synchronized(lock) {
        if (files.isEmpty()) return@synchronized 0
        var added = 0
        transaction {
            for (f in files) if (upsert(f)) added++
        }
        prune()
        added
    }

    /**
     * The files whose (lowered, accent-free) name contains every term of [norms], most sources
     * first then the most recent; [limit] from [offset]. Terms of three letters or more go through
     * the trigram index, shorter ones are checked on the name.
     */
    fun search(norms: List<String>, limit: Int, offset: Int = 0): List<Ed2kStoredFile> = synchronized(lock) {
        val terms = norms.filter { it.isNotEmpty() }.distinct()
        if (terms.isEmpty()) return@synchronized emptyList()
        val long = terms.filter { it.length >= TRIGRAM }
        val where = buildString {
            if (long.isNotEmpty()) append("id IN (SELECT rowid FROM words WHERE words MATCH ?) AND ")
            append(terms.joinToString(" AND ") { "norm LIKE ? ESCAPE '\\'" })
        }
        db.prepare("SELECT $COLUMNS FROM files WHERE $where ORDER BY sources DESC, seen DESC LIMIT ? OFFSET ?").use { st ->
            var i = 1
            if (long.isNotEmpty()) st.bindText(i++, long.joinToString(" AND ") { "\"" + it.replace("\"", "\"\"") + "\"" })
            for (t in terms) st.bindText(i++, "%" + t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
            st.bindLong(i++, limit.toLong())
            st.bindLong(i, offset.toLong())
            StoreSql.rows(st)
        }
    }

    /**
     * RS-74: the lowered names of the files the user's own searches brought, newest first,
     * at most [limit]: what the harvest takes its words from, so that it never feeds on itself.
     */
    fun userNames(limit: Int): List<String> = synchronized(lock) {
        db.prepare("SELECT norm FROM files WHERE user = 1 ORDER BY seen DESC LIMIT ?").use { st ->
            st.bindLong(1, limit.toLong())
            buildList { while (st.step()) add(st.getText(0)) }
        }
    }

    fun clear() = synchronized(lock) {
        transaction {
            db.execSQL("DELETE FROM files")
            db.execSQL("DELETE FROM words")
        }
    }

    /** RS-137: whether the old text file was already taken in (once, on the first start). */
    fun migrated(): Boolean = synchronized(lock) { StoreSql.meta(db, MIGRATED) != null }

    /** RS-137: [files] of the old text file taken in, then marked so it is never read twice. */
    fun migrate(files: Sequence<Ed2kStoredFile>) = synchronized(lock) {
        files.chunked(CHUNK).forEach { chunk -> transaction { chunk.forEach { upsert(it) } } }
        db.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES ('$MIGRATED', '1')")
        prune()
    }

    override fun close() = synchronized(lock) { db.close() }

    private fun upsert(f: Ed2kStoredFile): Boolean {
        val old = db.prepare("SELECT id, norm, first, origins, user FROM files WHERE md4 = ?").use { st ->
            st.bindText(1, f.md4)
            if (st.step()) Old(st.getLong(0), st.getText(1), st.getLong(2), st.getLong(3).toInt(), st.getLong(4) == 1L) else null
        }
        val norm = normOf(f.name)
        if (old == null) {
            db.prepare("INSERT INTO files(md4, name, norm, size, sources, complete, seen, first, origins, user) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)").use { st ->
                st.bindText(1, f.md4)
                st.bindText(2, f.name)
                st.bindText(3, norm)
                st.bindLong(4, f.size)
                st.bindLong(5, f.sources.toLong())
                st.bindLong(6, f.complete.toLong())
                st.bindLong(7, f.seen)
                st.bindLong(8, minOf(f.first, f.seen))
                st.bindLong(9, f.origins.toLong())
                st.bindLong(10, if (f.user) 1 else 0)
                st.step()
            }
            StoreSql.words(db, StoreSql.scalar(db, "SELECT last_insert_rowid()"), norm)
            return true
        }
        db.prepare("UPDATE files SET name = ?, norm = ?, size = ?, sources = ?, complete = ?, seen = max(seen, ?), first = ?, origins = ?, user = ? WHERE id = ?").use { st ->
            st.bindText(1, f.name)
            st.bindText(2, norm)
            st.bindLong(3, f.size)
            st.bindLong(4, f.sources.toLong())
            st.bindLong(5, f.complete.toLong())
            st.bindLong(6, f.seen)
            st.bindLong(7, minOf(old.first, f.first, f.seen))
            st.bindLong(8, (old.origins or f.origins).toLong())
            st.bindLong(9, if (old.user || f.user) 1 else 0)
            st.bindLong(10, old.id)
            st.step()
        }
        if (norm != old.norm) {
            db.prepare("DELETE FROM words WHERE rowid = ?").use { st ->
                st.bindLong(1, old.id)
                st.step()
            }
            StoreSql.words(db, old.id, norm)
        }
        return false
    }


    /** Past the capacity, down to 95 % of it, in the order of the class comment. */
    private fun prune() {
        val cap = capacity().coerceAtLeast(1)
        val n = StoreSql.scalar(db, "SELECT count(*) FROM files")
        if (n <= cap) return
        val drop = n - cap * KEEP_PERCENT / 100
        transaction {
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS gone(id INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM gone")
            db.prepare("INSERT INTO gone SELECT id FROM files ORDER BY user ASC, sources + 2 * complete ASC, seen ASC LIMIT ?").use { st ->
                st.bindLong(1, drop)
                st.step()
            }
            db.execSQL("DELETE FROM words WHERE rowid IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM files WHERE id IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM gone")
        }
    }

    private inline fun transaction(body: () -> Unit) {
        db.execSQL("BEGIN")
        try {
            body()
            db.execSQL("COMMIT")
        } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
            runCatching { db.execSQL("ROLLBACK") }
            throw t
        }
    }

    private class Old(val id: Long, val norm: String, val first: Long, val origins: Int, val user: Boolean)

    companion object {
        private const val COLUMNS = "md4, name, size, sources, complete, seen, first, origins, user"
        private const val TRIGRAM = 3
        private const val CHUNK = 2_000
        private const val KEEP_PERCENT = 95
        private const val MIGRATED = "tsv-repris"

        /** About what one file takes on disk (row, trigrams of its name, index): for [IndexRanking.capacity]. */
        const val BYTES_PER_FILE = 1_200L

        /** A name lowered, without accents, every run of other characters one space (as the old index compared them). */
        fun normOf(s: String): String = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(MARKS, "").replace(NON_WORD, " ").trim()

        private val MARKS = Regex("\\p{M}+")
        private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

        /**
         * The index in [file], made if it is not there; null when SQLite cannot open it (the old
         * in-memory index is then kept). [capacity] is asked at each write (it follows the free space).
         */
        fun open(file: File, capacity: () -> Int): Ed2kStore? = runCatching {
            file.parentFile?.mkdirs()
            val db = BundledSQLiteDriver().open(file.path)
            try {
                db.execSQL("PRAGMA journal_mode=WAL")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS files(id INTEGER PRIMARY KEY, md4 TEXT NOT NULL UNIQUE, name TEXT NOT NULL, norm TEXT NOT NULL, " +
                        "size INTEGER NOT NULL, sources INTEGER NOT NULL, complete INTEGER NOT NULL, seen INTEGER NOT NULL, first INTEGER NOT NULL, " +
                        "origins INTEGER NOT NULL, user INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS files_rank ON files(sources DESC, seen DESC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS files_user ON files(user, seen)")
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS words USING fts5(norm, content='', contentless_delete=1, tokenize='trigram')")
                db.execSQL("CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
                Ed2kStore(db, capacity)
            } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                db.close()
                throw t
            }
        }.getOrNull()
    }
}

/** RS-137: the plain SQL steps of [Ed2kStore]. */
private object StoreSql {
    fun words(db: SQLiteConnection, id: Long, norm: String) = db.prepare("INSERT INTO words(rowid, norm) VALUES (?, ?)").use { st ->
        st.bindLong(1, id)
        st.bindText(2, norm)
        st.step()
    }

    fun meta(db: SQLiteConnection, k: String): String? = db.prepare("SELECT v FROM meta WHERE k = ?").use { st ->
        st.bindText(1, k)
        if (st.step()) st.getText(0) else null
    }

    fun scalar(db: SQLiteConnection, sql: String): Long = db.prepare(sql).use { st -> if (st.step()) st.getLong(0) else 0 }

    fun rows(st: SQLiteStatement): List<Ed2kStoredFile> = buildList {
        while (st.step()) {
            add(
                Ed2kStoredFile(
                    md4 = st.getText(0), name = st.getText(1), size = st.getLong(2), sources = st.getLong(3).toInt(),
                    complete = st.getLong(4).toInt(), seen = st.getLong(5), first = st.getLong(6), origins = st.getLong(7).toInt(),
                    user = st.getLong(8) == 1L,
                ),
            )
        }
    }
}
