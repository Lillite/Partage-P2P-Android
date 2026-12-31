package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * RS-97, RS-110: the imported lists of the SQLite index, in two tables of their own: `origins` (one
 * row per list: its name, first and last import) and `torrent_origins` (which torrent came from
 * which list, and whether that list brought it in first). Every function runs inside the store's
 * transaction and under its lock.
 */
internal object ListOrigins {
    fun schema(db: SQLiteConnection) {
        db.execSQL("CREATE TABLE IF NOT EXISTS origins(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, first INTEGER NOT NULL, last INTEGER NOT NULL, removing INTEGER NOT NULL DEFAULT 0)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS torrent_origins(torrent INTEGER NOT NULL, origin INTEGER NOT NULL, brought INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(torrent, origin)) WITHOUT ROWID",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS torrent_origins_origin ON torrent_origins(origin)")
    }

    /** The id of the list [name], made at its first import; its last import moves to [now] (and stops its removal). */
    fun idOf(db: SQLiteConnection, name: String, now: Long): Long {
        db.prepare("INSERT INTO origins(name, first, last) VALUES(?, ?, ?) ON CONFLICT(name) DO UPDATE SET last = excluded.last, removing = 0").use { st ->
            st.bindText(1, name)
            st.bindLong(2, now)
            st.bindLong(3, now)
            st.step()
        }
        return db.prepare("SELECT id FROM origins WHERE name = ?").use { st ->
            st.bindText(1, name)
            st.step()
            st.getLong(0)
        }
    }

    /**
     * RS-110: one torrent of the list [list]: added when new (true), or merged into the entry
     * already there (false). A merged entry keeps the metadata read in the swarm, takes the
     * longest readable name while it has none of it, the newest swarm reading, the earliest date
     * the lists give, and the latest time seen (a torrent still in a list imported now is seen
     * now: it is not the first to go when the index is full).
     */
    fun merge(db: SQLiteConnection, t: IndexedTorrent, list: Long, insert: Boolean = true): Boolean {
        val newId = if (insert) SqlRows.insertId(db, t) else null
        if (newId != null) {
            link(db, newId, list, brought = true)
            return true
        }
        val (id, old) = db.prepare("SELECT id, ${SqlRows.COLUMNS} FROM torrents WHERE hash = ?").use { st ->
            st.bindText(1, t.hash.lowercase())
            if (!st.step()) return false
            st.getLong(0) to SqlRows.row(st, 1)
        }
        val merged = ListMerge.merged(old, t)
        if (merged.name != old.name || merged.paths != old.paths) {
            SqlWords.dropWords(db, id)
            SqlWords.words(db, id, merged)
        }
        // a list imported again rewrites only what it changes
        if (merged != old) update(db, id, merged)
        link(db, id, list, brought = false)
        return false
    }

    private fun update(db: SQLiteConnection, id: Long, merged: IndexedTorrent) {
        db.prepare(
            "UPDATE torrents SET name = ?, ntext = ?, kind = ?, suspect = ?, size = ?, published = ?, seeds = ?, peers = ?, scraped = ?, seen = ?, " +
                "files = ?, paths = ?, dead = ?, dead_since = ? WHERE id = ?",
        ).use { st ->
            st.bindText(1, merged.name)
            st.bindText(2, IndexText.textOf(merged))
            merged.kind?.let { st.bindText(3, it) } ?: st.bindNull(3)
            st.bindLong(4, IndexQuality.Suspicion.mask(IndexQuality.suspicions(merged)).toLong())
            st.bindLong(5, merged.size)
            merged.published?.let { st.bindLong(6, it) } ?: st.bindNull(6)
            merged.seeds?.let { st.bindLong(7, it.toLong()) } ?: st.bindNull(7)
            merged.peers?.let { st.bindLong(8, it.toLong()) } ?: st.bindNull(8)
            merged.scraped?.let { st.bindLong(9, it) } ?: st.bindNull(9)
            st.bindLong(10, merged.seen)
            st.bindLong(11, merged.files.toLong())
            st.bindText(12, merged.paths.joinToString(SqlRows.PATH_SEPARATOR))
            st.bindLong(13, merged.deadScrapes.toLong())
            merged.deadSince?.let { st.bindLong(14, it) } ?: st.bindNull(14)
            st.bindLong(15, id)
            st.step()
        }
    }

    fun link(db: SQLiteConnection, torrent: Long, list: Long, brought: Boolean) {
        db.prepare("INSERT INTO torrent_origins(torrent, origin, brought) VALUES(?, ?, ?) ON CONFLICT DO NOTHING").use { st ->
            st.bindLong(1, torrent)
            st.bindLong(2, list)
            st.bindLong(3, if (brought) 1 else 0)
            st.step()
        }
        // RS-99: from now on a list holds it
        db.execSQL("UPDATE torrents SET listed = 1 WHERE id = $torrent AND listed = 0")
    }

    /** The lists of the row [torrent], with whether each brought it in (kept when the row is rewritten). */
    fun linksOf(db: SQLiteConnection, torrent: Long): List<Pair<Long, Boolean>> =
        db.prepare("SELECT origin, brought FROM torrent_origins WHERE torrent = ?").use { st ->
            st.bindLong(1, torrent)
            buildList { while (st.step()) add(st.getLong(0) to (st.getLong(1) != 0L)) }
        }

    fun of(db: SQLiteConnection, hash: String): List<String> = db.prepare(
        // RS-112: a list being removed is no longer named, here as in the search
        "SELECT n.name FROM torrents t JOIN torrent_origins o ON o.torrent = t.id JOIN origins n ON n.id = o.origin WHERE t.hash = ? AND n.removing = 0 ORDER BY n.first, n.id",
    ).use { st ->
        st.bindText(1, hash.lowercase())
        buildList { while (st.step()) add(st.getText(0)) }
    }

    /** RS-112: the lists of each of [hashes] (lists being removed left out), in one query per 500; keyed by the hash as stored (always lowercase). */
    fun ofAll(db: SQLiteConnection, hashes: Collection<String>): Map<String, List<String>> {
        val out = HashMap<String, MutableList<String>>()
        hashes.map { it.lowercase() }.distinct().chunked(OF_ALL_CHUNK).forEach { part ->
            db.prepare(
                "SELECT t.hash, n.name FROM torrents t JOIN torrent_origins o ON o.torrent = t.id JOIN origins n ON n.id = o.origin " +
                    "WHERE n.removing = 0 AND t.hash IN (${part.joinToString(",") { "?" }}) ORDER BY n.first, n.id",
            ).use { st ->
                part.forEachIndexed { i, h -> st.bindText(i + 1, h) }
                while (st.step()) out.getOrPut(st.getText(0)) { ArrayList() } += st.getText(1)
            }
        }
        return out
    }

    /** RS-112: hashes per query (well under SQLite's limit of bound values). */
    private const val OF_ALL_CHUNK = 500

    fun all(db: SQLiteConnection): List<ListOrigin> = db.prepare(
        "SELECT n.name, count(o.torrent), n.first, n.last, coalesce(sum(t.suspect != 0), 0) FROM origins n " +
            "LEFT JOIN torrent_origins o ON o.origin = n.id LEFT JOIN torrents t ON t.id = o.torrent " +
            "WHERE n.removing = 0 GROUP BY n.id ORDER BY n.last DESC, n.id DESC",
    ).use { st ->
        buildList { while (st.step()) add(ListOrigin(st.getText(0), st.getLong(1).toInt(), st.getLong(2), st.getLong(3), st.getLong(4).toInt())) }
    }

    /** RS-97: a list that kept nothing (an import that failed or that every torrent of was refused) is not shown. */
    fun dropIfEmpty(db: SQLiteConnection, list: Long) {
        db.prepare("DELETE FROM origins WHERE id = ?1 AND NOT EXISTS (SELECT 1 FROM torrent_origins WHERE origin = ?1)").use { st ->
            st.bindLong(1, list)
            st.step()
        }
    }
}
