package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.SearchExpr
import java.io.File

/** RS-105: one file of the eMule catalogue, as a collection or a list of ed2k links gives it. */
data class Ed2kCatalogEntry(
    val md4: String,
    val name: String,
    val size: Long,
    val aich: String? = null,
    /** « address:port » sources the link names (« |sources,… »), at most [Ed2kCatalog.MAX_SOURCES]. */
    val sources: List<String> = emptyList(),
)

/**
 * RS-105: the eMule catalogue kept on the phone, searched offline from the eMule tab: the files of
 * the collections (.emulecollection) and lists of ed2k links the user imports, each list by its
 * name (shown, removed in one go). A file several lists give is one row (by its MD4): the longest
 * valid name, the first AICH known, every source named (up to [MAX_SOURCES]).
 * One SQLite file of its own; every call is serialised.
 */
class Ed2kCatalog private constructor(private val db: SQLiteConnection) : AutoCloseable {
    private val lock = Any()

    /** What one import did. */
    data class Imported(val added: Int, val merged: Int, val unreadable: Int)

    /** An imported list: its name, its files, its last import. */
    data class Origin(val name: String, val files: Int, val last: Long)

    val count: Int get() = synchronized(lock) { CatalogSql.scalar(db, "SELECT count(*) FROM files").toInt() }

    /**
     * The files of [rows] under the list [origin], [CHUNK] per transaction ([between] after each,
     * with the rows read so far); rows without a valid MD4, name or size are counted unreadable.
     */
    fun importAll(origin: String, rows: Sequence<Ed2kCatalogEntry>, now: Long = System.currentTimeMillis(), between: (Int) -> Unit = {}): Imported {
        var added = 0
        var merged = 0
        var bad = 0
        var read = 0
        rows.chunked(CHUNK).forEach { chunk ->
            synchronized(lock) {
                db.execSQL("BEGIN")
                try {
                    // the list is made at its first valid file (a file of nothing but bad lines makes no empty list)
                    var list: Long? = null
                    for (e in chunk) {
                        read++
                        val clean = valid(e)
                        if (clean == null) {
                            bad++
                            continue
                        }
                        val id = list ?: CatalogSql.originId(db, listName(origin), now).also { list = it }
                        if (put(clean, id, now)) added++ else merged++
                    }
                    db.execSQL("COMMIT")
                } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                    runCatching { db.execSQL("ROLLBACK") }
                    throw t
                }
            }
            between(read)
        }
        return Imported(added, merged, bad)
    }

    /** The files whose name matches [text] (eMule's words, « NOT word », « a OR b »), [limit] from [offset]. */
    fun search(text: String, limit: Int, offset: Int = 0): List<Ed2kCatalogEntry> = synchronized(lock) {
        val match = IndexText.ftsQuery(SearchExpr.parse(text)) ?: return@synchronized emptyList()
        db.prepare(
            "SELECT f.md4, f.name, f.size, f.aich, f.sources FROM words w JOIN files f ON f.id = w.rowid " +
                "WHERE words MATCH ? ORDER BY w.rank LIMIT ? OFFSET ?",
        ).use { st ->
            st.bindText(1, match)
            st.bindLong(2, limit.toLong())
            st.bindLong(3, offset.toLong())
            val out = ArrayList<Ed2kCatalogEntry>()
            while (st.step()) {
                out += Ed2kCatalogEntry(
                    st.getText(0), st.getText(1), st.getLong(2), if (st.isNull(3)) null else st.getText(3),
                    if (st.isNull(4)) emptyList() else st.getText(4).split(',').filter { it.isNotEmpty() },
                )
            }
            out
        }
    }

    /** The file [md4] if the catalogue has it (a search by hash or by link, offline too). */
    fun byMd4(md4: String): Ed2kCatalogEntry? = synchronized(lock) {
        db.prepare("SELECT md4, name, size, aich, sources FROM files WHERE md4 = ?").use { st ->
            st.bindText(1, md4.lowercase())
            if (!st.step()) return@synchronized null
            Ed2kCatalogEntry(
                st.getText(0), st.getText(1), st.getLong(2), if (st.isNull(3)) null else st.getText(3),
                if (st.isNull(4)) emptyList() else st.getText(4).split(',').filter { it.isNotEmpty() },
            )
        }
    }

    /** The lists imported, by name. */
    fun origins(): List<Origin> = synchronized(lock) {
        db.prepare("SELECT o.name, (SELECT count(*) FROM file_origins x WHERE x.origin = o.id), o.last FROM origins o ORDER BY o.name").use { st ->
            val out = ArrayList<Origin>()
            while (st.step()) out += Origin(st.getText(0), st.getLong(1).toInt(), st.getLong(2))
            out
        }
    }

    /** The lists that gave the file [md4]. */
    fun originsOf(md4: String): List<String> = synchronized(lock) {
        db.prepare("SELECT o.name FROM files f JOIN file_origins x ON x.file = f.id JOIN origins o ON o.id = x.origin WHERE f.md4 = ? ORDER BY o.name").use { st ->
            st.bindText(1, md4.lowercase())
            val out = ArrayList<String>()
            while (st.step()) out += st.getText(0)
            out
        }
    }

    /**
     * The list [name] removed, and every file no other list gives; how many files went. One
     * transaction under the lock: a search waits meanwhile (on its own thread, never the screen's).
     * A file another list gives keeps the name, AICH and sources merged in, whichever list gave them.
     */
    fun removeOrigin(name: String): Int = synchronized(lock) {
        val id = db.prepare("SELECT id FROM origins WHERE name = ?").use { st ->
            st.bindText(1, name)
            if (st.step()) st.getLong(0) else null
        } ?: return@synchronized 0
        db.execSQL("BEGIN")
        try {
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS gone(id INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM gone")
            db.prepare("INSERT INTO gone SELECT x.file FROM file_origins x WHERE x.origin = ? AND NOT EXISTS (SELECT 1 FROM file_origins y WHERE y.file = x.file AND y.origin != x.origin)").use { st ->
                st.bindLong(1, id)
                st.step()
            }
            val gone = CatalogSql.scalar(db, "SELECT count(*) FROM gone")
            db.prepare("DELETE FROM file_origins WHERE origin = ?").use { st ->
                st.bindLong(1, id)
                st.step()
            }
            db.execSQL("DELETE FROM words WHERE rowid IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM files WHERE id IN (SELECT id FROM gone)")
            db.prepare("DELETE FROM origins WHERE id = ?").use { st ->
                st.bindLong(1, id)
                st.step()
            }
            db.execSQL("COMMIT")
            gone.toInt()
        } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
            runCatching { db.execSQL("ROLLBACK") }
            throw t
        }
    }

    override fun close() = synchronized(lock) { db.close() }

    /** True when the file is new, false when it merged into one already there. */
    private fun put(e: Ed2kCatalogEntry, origin: Long, now: Long): Boolean {
        val old = db.prepare("SELECT id, name, aich, sources FROM files WHERE md4 = ?").use { st ->
            st.bindText(1, e.md4)
            if (st.step()) Row(st.getLong(0), st.getText(1), if (st.isNull(2)) null else st.getText(2), if (st.isNull(3)) "" else st.getText(3)) else null
        }
        val id = if (old == null) insert(e, now) else merge(old, e)
        db.prepare("INSERT INTO file_origins(file, origin) VALUES(?, ?) ON CONFLICT DO NOTHING").use { st ->
            st.bindLong(1, id)
            st.bindLong(2, origin)
            st.step()
        }
        return old == null
    }

    private class Row(val id: Long, val name: String, val aich: String?, val sources: String)

    private fun insert(e: Ed2kCatalogEntry, now: Long): Long {
        db.prepare("INSERT INTO files(md4, name, size, aich, sources, added) VALUES(?, ?, ?, ?, ?, ?)").use { st ->
            st.bindText(1, e.md4)
            st.bindText(2, e.name)
            st.bindLong(3, e.size)
            if (e.aich == null) st.bindNull(4) else st.bindText(4, e.aich)
            if (e.sources.isEmpty()) st.bindNull(5) else st.bindText(5, e.sources.joinToString(","))
            st.bindLong(6, now)
            st.step()
        }
        val id = CatalogSql.scalar(db, "SELECT last_insert_rowid()")
        CatalogSql.words(db, id, e.name)
        return id
    }

    private fun merge(old: Row, e: Ed2kCatalogEntry): Long {
        val name = if (e.name.length > old.name.length) e.name else old.name
        val sources = (old.sources.split(',').filter { it.isNotEmpty() } + e.sources).distinct().take(MAX_SOURCES)
        db.prepare("UPDATE files SET name = ?, aich = coalesce(aich, ?), sources = ? WHERE id = ?").use { st ->
            st.bindText(1, name)
            if (e.aich == null) st.bindNull(2) else st.bindText(2, e.aich)
            if (sources.isEmpty()) st.bindNull(3) else st.bindText(3, sources.joinToString(","))
            st.bindLong(4, old.id)
            st.step()
        }
        if (name != old.name) {
            db.prepare("DELETE FROM words WHERE rowid = ?").use { st ->
                st.bindLong(1, old.id)
                st.step()
            }
            CatalogSql.words(db, old.id, name)
        }
        return old.id
    }




    companion object {
        /** Sources kept per file: enough to start a download, never a list that grows without end. */
        const val MAX_SOURCES = 50
        private const val CHUNK = 2_000
        private val MD4 = Regex("[0-9a-f]{32}")
        private val AICH = Regex("[A-Z2-7]{32}")
        private val SOURCE = Regex("[^,\\s|]{1,253}:\\d{1,5}")
        private const val MAX_NAME = 500

        /**
         * A name refused by the protection filter, also when a link left it undecoded (`%20` in
         * place of the spaces, when the decoding of the link failed on a wrong `%`).
         */
        fun refused(name: String): Boolean =
            Classifier.isBanned(name) || (PERCENT.containsMatchIn(name) && Classifier.isBanned(name.replace(PERCENT, " ")))

        /** The name kept for a list: a file name refused by the protection filter is never written. */
        fun listName(origin: String): String =
            if (refused(origin)) "Liste ${"%08x".format(origin.hashCode())}" else origin

        private val PERCENT = Regex("%[0-9A-Fa-f]{2}")

        /** The catalogue in [file], made if it is not there; null when SQLite cannot open it. */
        fun open(file: File): Ed2kCatalog? = runCatching {
            file.parentFile?.mkdirs()
            val db = BundledSQLiteDriver().open(file.path)
            try {
                db.execSQL("PRAGMA journal_mode=WAL")
                // a removed list leaves no name in the free pages of the file
                db.execSQL("PRAGMA secure_delete=ON")
                db.execSQL("CREATE TABLE IF NOT EXISTS files(id INTEGER PRIMARY KEY, md4 TEXT NOT NULL UNIQUE, name TEXT NOT NULL, size INTEGER NOT NULL, aich TEXT, sources TEXT, added INTEGER NOT NULL)")
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS words USING fts5(name, content='', contentless_delete=1, prefix='2 3')")
                db.execSQL("CREATE TABLE IF NOT EXISTS origins(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, last INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS file_origins(file INTEGER NOT NULL, origin INTEGER NOT NULL, PRIMARY KEY(file, origin)) WITHOUT ROWID")
                db.execSQL("CREATE INDEX IF NOT EXISTS file_origins_origin ON file_origins(origin)")
                Ed2kCatalog(db)
            } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                db.close()
                throw t
            }
        }.getOrNull()

        /**
         * [e] made safe to keep (MD4 in lowercase, AICH and sources checked); null when it is no file,
         * or when its name is refused by the protection filter: such a name is never written to the
         * disk, as in the eMule index of the phone (the search already left it out).
         */
        fun valid(e: Ed2kCatalogEntry): Ed2kCatalogEntry? {
            val md4 = e.md4.lowercase()
            val name = e.name.trim().take(MAX_NAME)
            if (!MD4.matches(md4) || name.isEmpty() || e.size <= 0) return null
            if (refused(name)) return null
            return Ed2kCatalogEntry(
                md4, name, e.size, e.aich?.uppercase()?.takeIf { AICH.matches(it) },
                e.sources.filter { SOURCE.matches(it) }.distinct().take(MAX_SOURCES),
            )
        }
    }
}

/** RS-105: the catalogue's small SQL steps, run inside its transaction and under its lock. */
private object CatalogSql {
    fun scalar(db: SQLiteConnection, sql: String): Long = db.prepare(sql).use { st -> if (st.step()) st.getLong(0) else 0L }

    /** The words of the name [name] of the file [id], searchable. */
    fun words(db: SQLiteConnection, id: Long, name: String) {
        db.prepare("INSERT INTO words(rowid, name) VALUES(?, ?)").use { st ->
            st.bindLong(1, id)
            st.bindText(2, IndexText.norm(name))
            st.step()
        }
    }

    /** The id of the list [name], made at its first import; its last import moves to [now]. */
    fun originId(db: SQLiteConnection, name: String, now: Long): Long {
        db.prepare("INSERT INTO origins(name, last) VALUES(?, ?) ON CONFLICT(name) DO UPDATE SET last = excluded.last").use { st ->
            st.bindText(1, name)
            st.bindLong(2, now)
            st.step()
        }
        return db.prepare("SELECT id FROM origins WHERE name = ?").use { st ->
            st.bindText(1, name)
            st.step()
            st.getLong(0)
        }
    }
}
