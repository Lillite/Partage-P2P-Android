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

    /** Kept in memory: a count(*) reads the whole table, far too often at 5 million rows. */
    private var rows = StoreSql.scalar(db, "SELECT count(*) FROM files")

    /** RS-138: how a file came; a file keeps every way it came. */
    object Origin {
        const val USER = 1
        const val KAD = 2
        const val SERVER = 4
        const val PUBLISHED = 8

        /** RS-143: received from another user of the app who shares the public part of their index. */
        const val EXCHANGE = 16

        /**
         * RS-143: never leaves the phone (export, exchange): its name holds a word of a work the user
         * searched, and the user then cleared or turned off the history. Only the mark is kept, never the word.
         */
        const val PRIVATE = 32
    }

    val count: Int get() = synchronized(lock) { rows.toInt() }

    /** RS-145: the files per origin bit last read, and when. */
    private var originsRead: Pair<Long, Map<Int, Int>>? = null

    /**
     * RS-145: files per origin bit, and what came in each of the last hours (hour 0 = the last hour):
     * per origin bit ([perHour]; a file counts for each way it came) and in all ([hourTotals]).
     */
    data class Stats(val byOrigin: Map<Int, Int>, val perHour: List<Map<Int, Int>>, val hourTotals: List<Int>)

    /** RS-138, RS-145: [Stats] at [now], over [hours] hours; two queries, each one pass over the files. */
    fun stats(now: Long, hours: Int = HOURS): Stats = synchronized(lock) {
        val bits = listOf(Origin.USER, Origin.KAD, Origin.SERVER, Origin.PUBLISHED, Origin.EXCHANGE)
        // a pass over every file: read again at most once every few minutes (the page asks every 10 s)
        val byOrigin = originsRead?.takeIf { (at, _) -> now in at until at + ORIGINS_MS }?.second ?: HashMap<Int, Int>().also { by ->
            db.prepare("SELECT origins, count(*) FROM files GROUP BY origins").use { st ->
                while (st.step()) bits.filter { st.getLong(0).toInt() and it != 0 }.forEach { by.merge(it, st.getLong(1).toInt(), Int::plus) }
            }
            originsRead = now to by
        }
        val perHour = List(hours) { HashMap<Int, Int>() }
        val totals = IntArray(hours)
        // a file dated after now (the clock set back) is in no hour
        db.prepare("SELECT (? - first) / ?, origins, count(*) FROM files WHERE first > ? AND first <= ? GROUP BY 1, 2").use { st ->
            st.bindLong(1, now)
            st.bindLong(2, HOUR_MS)
            st.bindLong(3, now - hours * HOUR_MS)
            st.bindLong(4, now)
            while (st.step()) {
                val h = st.getLong(0).toInt()
                if (h !in 0 until hours) continue
                totals[h] += st.getLong(2).toInt()
                bits.filter { st.getLong(1).toInt() and it != 0 }.forEach { perHour[h].merge(it, st.getLong(2).toInt(), Int::plus) }
            }
        }
        Stats(bits.associateWith { byOrigin[it] ?: 0 }, perHour, totals.toList())
    }

    /**
     * Records [files] in one transaction: a known file takes the newest answer (name, sources,
     * complete sources, last seen) and keeps its first sighting, every origin it came by and the
     * user's mark. Then the index is held to its capacity. The count of new files is returned.
     * RS-143: with [onlyNew] (what another user sent), a known file is left as it is: a member never
     * renames nor changes a file this phone saw itself.
     */
    fun put(files: List<Ed2kStoredFile>, onlyNew: Boolean = false): Int = synchronized(lock) {
        if (files.isEmpty()) return@synchronized 0
        var added = 0
        StoreSql.transaction(db) {
            for (f in files) if (upsert(f, onlyNew)) added++
        }
        rows += added
        prune()
        added
    }

    /**
     * The files whose (lowered, accent-free) name contains every term of [norms], most sources
     * first then the most recent; [limit] from [offset]. Terms of three letters or more go through
     * the trigram index (at most [CANDIDATES] of its rows are looked at), shorter ones are checked
     * on the name; terms all shorter than three letters go down the files by rank, up to [limit].
     */
    fun search(norms: List<String>, limit: Int, offset: Int = 0): List<Ed2kStoredFile> = synchronized(lock) {
        val terms = norms.filter { it.isNotEmpty() }.distinct()
        if (terms.isEmpty()) return@synchronized emptyList()
        val long = terms.filter { it.codePointCount(0, it.length) >= TRIGRAM }
        val where = buildString {
            // bounded: a very common trigram (« avi », « 720 ») would otherwise sort millions of rows
            if (long.isNotEmpty()) append("id IN (SELECT rowid FROM words WHERE words MATCH ? LIMIT $CANDIDATES) AND ")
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
     * RS-74, RS-137: the files the user's own searches brought, newest first, at most [limit]: the
     * harvest takes its words from their names only (so that it never feeds on itself), and the
     * text journal of the index is written again from them.
     */
    fun userFiles(limit: Int): List<Ed2kStoredFile> = synchronized(lock) {
        db.prepare("SELECT $COLUMNS FROM files WHERE user = 1 ORDER BY seen DESC LIMIT ?").use { st ->
            st.bindLong(1, limit.toLong())
            StoreSql.rows(st)
        }
    }

    /** Every file out (the caller deletes the files of the base for their room: see [Ed2kStore.delete]). */
    fun clear() = synchronized(lock) {
        StoreSql.transaction(db) {
            db.execSQL("DELETE FROM files")
            db.execSQL("DELETE FROM words")
        }
        rows = 0
    }

    /** RS-137: what was last taken in of the text journal of the user's answers ([mark]), null when never. */
    val merged: String? get() = synchronized(lock) { StoreSql.meta(db, MERGED) }

    /**
     * RS-143: the public part of the index by pages, from the row after [afterId]: the files the
     * harvest brought, never one that a search of the user brought too (that would tell what they
     * looked for), nor one only received from another member (it would go on from member to member,
     * and tell a third what this one received). The row ids come with them, for the next page.
     */
    fun publicPage(afterId: Long, limit: Int): List<Pair<Long, Ed2kStoredFile>> = synchronized(lock) {
        db.prepare("SELECT id, $COLUMNS FROM files WHERE id > ? AND $PUBLIC ORDER BY id LIMIT ?").use { st ->
            st.bindLong(1, afterId)
            st.bindLong(2, limit.toLong())
            buildList {
                while (st.step()) {
                    add(
                        st.getLong(0) to Ed2kStoredFile(
                            md4 = st.getText(1), name = st.getText(2), size = st.getLong(3), sources = st.getLong(4).toInt(),
                            complete = st.getLong(5).toInt(), seen = st.getLong(6), first = st.getLong(7), origins = st.getLong(8).toInt(),
                            user = false,
                        ),
                    )
                }
            }
        }
    }

    /**
     * RS-143: marks [Origin.PRIVATE] every file whose (lowered, accent-free) name contains one of
     * [words]: through the trigram index from three letters, over every name below; the count marked.
     * A transaction per [StoreSql.MARK_BATCH] files, so that searches and writes go on in between;
     * a stop leaves what is marked marked, and the next call goes on (marked files are passed over).
     */
    fun markPrivate(words: Collection<String>): Int {
        var marked = 0
        for (t in words.filter { it.isNotBlank() }.distinct()) {
            val like = "%" + t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            val trigram = t.codePointCount(0, t.length) >= TRIGRAM
            do {
                val n = synchronized(lock) { StoreSql.markBatch(db, t.takeIf { trigram }, like) }
                marked += n
            } while (n >= StoreSql.MARK_BATCH)
        }
        return marked
    }

    /** RS-143: how many files [publicPage] gives in all (one pass over the files: the caller keeps it). */
    val publicCount: Int get() = synchronized(lock) {
        StoreSql.scalar(db, "SELECT count(*) FROM files WHERE $PUBLIC").toInt()
    }

    /** RS-137: [files] of the text journal taken in, then [mark] kept (so the same bytes are never read twice). */
    fun merge(files: Sequence<Ed2kStoredFile>, mark: String) = synchronized(lock) {
        files.chunked(CHUNK).forEach { chunk ->
            var added = 0
            StoreSql.transaction(db) { chunk.forEach { if (upsert(it)) added++ } }
            rows += added
        }
        db.prepare("INSERT OR REPLACE INTO meta(k, v) VALUES (?, ?)").use { st ->
            st.bindText(1, MERGED)
            st.bindText(2, mark)
            st.step()
        }
        prune()
    }

    override fun close() = synchronized(lock) { db.close() }

    private fun upsert(f: Ed2kStoredFile, onlyNew: Boolean = false): Boolean {
        val old = db.prepare("SELECT id, norm, first, origins, user FROM files WHERE md4 = ?").use { st ->
            st.bindText(1, f.md4)
            if (st.step()) Old(st.getLong(0), st.getText(1), st.getLong(2), st.getLong(3).toInt(), st.getLong(4) == 1L) else null
        }
        val norm = normOf(f.name)
        if (old == null) {
            db.prepare("INSERT INTO files(md4, name, norm, size, sources, complete, seen, first, origins, user, weight) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)").use { st ->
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
                st.bindLong(11, weightOf(f))
                st.step()
            }
            StoreSql.words(db, StoreSql.scalar(db, "SELECT last_insert_rowid()"), norm)
            return true
        }
        if (onlyNew) return false
        db.prepare("UPDATE files SET name = ?, norm = ?, size = ?, sources = ?, complete = ?, seen = max(seen, ?), first = ?, origins = ?, user = ?, weight = ? WHERE id = ?").use { st ->
            st.bindText(1, f.name)
            st.bindText(2, norm)
            st.bindLong(3, f.size)
            st.bindLong(4, f.sources.toLong())
            st.bindLong(5, f.complete.toLong())
            st.bindLong(6, f.seen)
            st.bindLong(7, minOf(old.first, f.first, f.seen))
            st.bindLong(8, (old.origins or f.origins).toLong())
            st.bindLong(9, if (old.user || f.user) 1 else 0)
            st.bindLong(10, weightOf(f))
            st.bindLong(11, old.id)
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


    /**
     * Past the capacity, down to 95 % of it, in the order of the class comment (index files_keep:
     * no sort of the table), [CHUNK_DROP] files per transaction so that the journal stays small.
     */
    private fun prune() {
        val cap = capacity().coerceAtLeast(1).toLong()
        if (rows <= cap) return
        var drop = rows - cap * KEEP_PERCENT / 100
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS gone(id INTEGER PRIMARY KEY)")
        while (drop > 0) {
            val n = minOf(drop, CHUNK_DROP)
            var gone = 0L
            StoreSql.transaction(db) {
                db.execSQL("DELETE FROM gone")
                // RS-143: files that must never leave the phone go first: seen again later without the
                // word that named them, they would come back without their mark
                val first = "INSERT INTO gone SELECT id FROM files WHERE user = 0 AND (origins & ${Origin.PRIVATE}) != 0 LIMIT ?"
                val rest = "INSERT OR IGNORE INTO gone SELECT id FROM files ORDER BY user ASC, weight ASC, seen ASC LIMIT ?"
                for (sql in listOf(first, rest)) {
                    val left = n - StoreSql.scalar(db, "SELECT count(*) FROM gone")
                    if (left > 0) {
                        db.prepare(sql).use { st ->
                            st.bindLong(1, left)
                            st.step()
                        }
                    }
                }
                gone = StoreSql.scalar(db, "SELECT count(*) FROM gone")
                db.execSQL("DELETE FROM words WHERE rowid IN (SELECT id FROM gone)")
                db.execSQL("DELETE FROM files WHERE id IN (SELECT id FROM gone)")
                db.execSQL("DELETE FROM gone")
            }
            if (gone == 0L) break
            rows -= gone
            drop -= gone
        }
    }

    private class Old(val id: Long, val norm: String, val first: Long, val origins: Int, val user: Boolean)

    companion object {
        /** Many sources, and complete ones twice: kept before the poorly sourced when the index is full. */
        private fun weightOf(f: Ed2kStoredFile): Long = f.sources.coerceAtLeast(0).toLong() + 2L * f.complete.coerceAtLeast(0)

        /** RS-143: what may leave the phone: no file of the user's searches, none only received from a member. */
        private const val PUBLIC = "user = 0 AND (origins & ${Origin.USER}) = 0 AND (origins & ${Origin.PRIVATE}) = 0 AND origins != ${Origin.EXCHANGE}"

        private const val COLUMNS = "md4, name, size, sources, complete, seen, first, origins, user"

        /** RS-145: the hours of [stats]. */
        const val HOURS = 24

        /** RS-145: how long the files per origin are kept before a new pass. */
        const val ORIGINS_MS = 3 * 60_000L
        private const val HOUR_MS = 3_600_000L
        private const val TRIGRAM = 3
        private const val CHUNK = 2_000
        private const val KEEP_PERCENT = 95
        private const val MERGED = "journal-repris"
        private const val CHUNK_DROP = 10_000L

        /** Rows of the trigram index looked at, at most, for one search. */
        const val CANDIDATES = 20_000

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
        fun open(file: File, capacity: () -> Int): Ed2kStore? = openOnce(file, capacity) ?: run {
            // a damaged base is put aside (never deleted) and a new one made, rather than the in-memory index for ever
            if (!file.exists()) return@run null
            val aside = File(file.path + ".abimee")
            if (!file.renameTo(aside)) return@run null
            listOf("-wal", "-shm", "-journal").forEach { File(file.path + it).delete() }
            openOnce(file, capacity)
        }

        /** Deletes the base and its journal files (after [close]): « empty the index » gives its room back. */
        fun delete(file: File) {
            listOf("", "-wal", "-shm", "-journal").forEach { File(file.path + it).delete() }
        }

        private fun openOnce(file: File, capacity: () -> Int): Ed2kStore? = runCatching {
            file.parentFile?.mkdirs()
            val db = BundledSQLiteDriver().open(file.path)
            try {
                db.execSQL("PRAGMA journal_mode=WAL")
                db.execSQL("PRAGMA synchronous=NORMAL")
                db.execSQL("PRAGMA journal_size_limit=$JOURNAL_LIMIT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS files(id INTEGER PRIMARY KEY, md4 TEXT NOT NULL UNIQUE, name TEXT NOT NULL, norm TEXT NOT NULL, " +
                        "size INTEGER NOT NULL, sources INTEGER NOT NULL, complete INTEGER NOT NULL, seen INTEGER NOT NULL, first INTEGER NOT NULL, " +
                        "origins INTEGER NOT NULL, user INTEGER NOT NULL, weight INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS files_rank ON files(sources DESC, seen DESC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS files_user ON files(user, seen)")
                db.execSQL("CREATE INDEX IF NOT EXISTS files_keep ON files(user, weight, seen)")
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS words USING fts5(norm, content='', contentless_delete=1, tokenize='trigram')")
                db.execSQL("CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
                // the base answers, or it is damaged
                StoreSql.scalar(db, "SELECT count(*) FROM meta")
                // RS-145: helps the page only; never a reason to put the base aside (a full disk, say)
                runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS files_first ON files(first, origins)") }
                // RS-143: the files marked never to leave, found at once by the pruning (few in all)
                runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS files_private ON files(user) WHERE (origins & ${Origin.PRIVATE}) != 0") }
                Ed2kStore(db, capacity)
            } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                db.close()
                throw t
            }
        }.getOrNull()

        private const val JOURNAL_LIMIT = 64L * 1024 * 1024
    }
}

/** RS-137: the plain SQL steps of [Ed2kStore]. */
private object StoreSql {
    inline fun transaction(db: SQLiteConnection, body: () -> Unit) {
        db.execSQL("BEGIN")
        try {
            body()
            db.execSQL("COMMIT")
        } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
            runCatching { db.execSQL("ROLLBACK") }
            throw t
        }
    }

    fun words(db: SQLiteConnection, id: Long, norm: String) = db.prepare("INSERT INTO words(rowid, norm) VALUES (?, ?)").use { st ->
        st.bindLong(1, id)
        st.bindText(2, norm)
        st.step()
    }

    fun meta(db: SQLiteConnection, k: String): String? = db.prepare("SELECT v FROM meta WHERE k = ?").use { st ->
        st.bindText(1, k)
        if (st.step()) st.getText(0) else null
    }

    /**
     * RS-143: marks private up to [MARK_BATCH] unmarked files whose name holds [like], found through
     * the trigram index by [term] (null: over every name, for words shorter than a trigram); the count.
     */
    fun markBatch(db: SQLiteConnection, term: String?, like: String): Int {
        val p = Ed2kStore.Origin.PRIVATE
        val found = if (term == null) "" else "AND id IN (SELECT rowid FROM words WHERE words MATCH ?) "
        val sql = "UPDATE files SET origins = origins | $p WHERE id IN (SELECT id FROM files WHERE (origins & $p) = 0 " +
            found + "AND norm LIKE ? ESCAPE '\\' LIMIT $MARK_BATCH)"
        var n = 0
        transaction(db) {
            db.prepare(sql).use { st ->
                var i = 1
                if (term != null) st.bindText(i++, "\"" + term.replace("\"", "\"\"") + "\"")
                st.bindText(i, like)
                st.step()
            }
            n = scalar(db, "SELECT changes()").toInt()
        }
        return n
    }

    const val MARK_BATCH = 10_000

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
