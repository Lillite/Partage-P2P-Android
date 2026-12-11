package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File

/**
 * RS-64: the local index on disk, in SQLite with full-text search (FTS5), through AndroidX's
 * bundled SQLite (the same build on Android and on the desktop: FTS5 is always there, whatever
 * the phone's own SQLite). One connection, used under one lock.
 *
 * Tables: `torrents` (one row per torrent), `fts` (words of the name and the paths, BM25),
 * `tri` (trigrams of the name: part of a word, RS-65) and `vocab` (the words known, for spelling).
 */
class SqliteTorrentStore private constructor(private val file: File, private val db: SQLiteConnection) : TorrentStore {
    override val engine = "SQLite FTS5"
    private val lock = Any()
    private val searcher = SqliteSearch(db)

    /** Number of torrents, kept here (count(*) reads the whole table, and the size is asked every second). */
    private var count = 0

    init {
        synchronized(lock) {
            schema(db)
            count = SqlRows.long(db, "SELECT count(*) FROM torrents").toInt()
        }
    }

    override val size: Int get() = synchronized(lock) { count }

    override val diskBytes: Long get() = listOf("", "-wal", "-shm").sumOf { File(file.path + it).let { f -> if (f.isFile) f.length() else 0L } }

    override fun contains(hash: String): Boolean = synchronized(lock) {
        db.prepare("SELECT 1 FROM torrents WHERE hash = ?").use { st ->
            st.bindText(1, hash.lowercase())
            st.step()
        }
    }

    override fun get(hash: String): IndexedTorrent? = synchronized(lock) {
        db.prepare("SELECT ${SqlRows.COLUMNS} FROM torrents WHERE hash = ?").use { st ->
            st.bindText(1, hash.lowercase())
            if (st.step()) SqlRows.row(st) else null
        }
    }

    override fun put(t: IndexedTorrent): Boolean = synchronized(lock) {
        transaction { SqlRows.insert(db, t) }.also { if (it) count++ }
    }

    override fun putAll(ts: Sequence<IndexedTorrent>): Int = synchronized(lock) {
        var added = 0
        // Imports by thousands: one transaction each, so a crash loses little and memory stays low.
        ts.chunked(IMPORT_CHUNK).forEach { chunk -> added += transaction { chunk.count { SqlRows.insert(db, it) } } }
        count += added
        added
    }

    override fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long): Boolean = synchronized(lock) {
        db.prepare("UPDATE torrents SET seeds = ?, peers = ?, scraped = ? WHERE hash = ?").use { st ->
            st.bindLong(1, seeds.coerceAtLeast(0).toLong())
            st.bindLong(2, peers.coerceAtLeast(0).toLong())
            st.bindLong(3, at)
            st.bindText(4, hash.lowercase())
            st.step()
        }
        SqlRows.long(db, "SELECT changes()") > 0
    }

    override fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent> = synchronized(lock) { searcher.search(q, limit, offset) }

    override fun trimTo(max: Int) = synchronized(lock) {
        val extra = count - max
        if (extra <= 0) return@synchronized
        transaction {
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS gone(id INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM gone")
            db.prepare("INSERT INTO gone SELECT id FROM torrents ORDER BY seen LIMIT ?").use { st ->
                st.bindLong(1, extra.toLong())
                st.step()
            }
            db.execSQL("DELETE FROM fts WHERE rowid IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM tri WHERE rowid IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM torrents WHERE id IN (SELECT id FROM gone)")
        }
        count = SqlRows.long(db, "SELECT count(*) FROM torrents").toInt()
    }

    override fun clear() = synchronized(lock) {
        transaction {
            db.execSQL("DELETE FROM fts")
            db.execSQL("DELETE FROM tri")
            db.execSQL("DELETE FROM torrents")
        }
        count = 0
    }

    override fun close() = synchronized(lock) { db.close() }

    /** All or nothing; after a failure the count is read again (some rows were rolled back). */
    private fun <T> transaction(block: () -> T): T {
        db.execSQL("BEGIN IMMEDIATE")
        val ok = runCatching(block)
        if (ok.isSuccess) {
            db.execSQL("COMMIT")
        } else {
            runCatching { db.execSQL("ROLLBACK") }
            count = SqlRows.long(db, "SELECT count(*) FROM torrents").toInt()
        }
        return ok.getOrThrow()
    }

    companion object {
        private const val IMPORT_CHUNK = 2_000

        /**
         * Opens (or creates) the index at [file]; null when the bundled SQLite cannot load here
         * (then the index stays in memory, as before).
         */
        fun open(file: File): SqliteTorrentStore? = runCatching {
            file.parentFile?.mkdirs()
            SqliteTorrentStore(file, BundledSQLiteDriver().open(file.path))
        }.getOrNull()

        private fun schema(db: SQLiteConnection) {
            // journal_mode answers a row: read through a statement.
            db.prepare("PRAGMA journal_mode=WAL").use { it.step() }
            db.execSQL("PRAGMA synchronous=NORMAL")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS torrents(id INTEGER PRIMARY KEY, hash TEXT NOT NULL UNIQUE, name TEXT NOT NULL, " +
                    "size INTEGER NOT NULL, files INTEGER NOT NULL, paths TEXT NOT NULL, seen INTEGER NOT NULL, kind TEXT, " +
                    "seeds INTEGER, peers INTEGER, scraped INTEGER)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_seen ON torrents(seen)")
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_size ON torrents(size)")
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS fts USING fts5(name, paths, content='', contentless_delete=1)")
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS tri USING fts5(name, content='', contentless_delete=1, tokenize='trigram')")
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS vocab USING fts5vocab(fts, 'row')")
        }
    }
}
