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
        db.execSQL("CREATE TABLE IF NOT EXISTS origins(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, first INTEGER NOT NULL, last INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS torrent_origins(torrent INTEGER NOT NULL, origin INTEGER NOT NULL, brought INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(torrent, origin)) WITHOUT ROWID",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS torrent_origins_origin ON torrent_origins(origin)")
    }

    /** The id of the list [name], made at its first import; its last import moves to [now]. */
    fun idOf(db: SQLiteConnection, name: String, now: Long): Long {
        db.prepare("INSERT INTO origins(name, first, last) VALUES(?, ?, ?) ON CONFLICT(name) DO UPDATE SET last = excluded.last").use { st ->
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
     * the lists give, and the latest time seen.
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
    }

    /** The lists of the row [torrent], with whether each brought it in (kept when the row is rewritten). */
    fun linksOf(db: SQLiteConnection, torrent: Long): List<Pair<Long, Boolean>> =
        db.prepare("SELECT origin, brought FROM torrent_origins WHERE torrent = ?").use { st ->
            st.bindLong(1, torrent)
            buildList { while (st.step()) add(st.getLong(0) to (st.getLong(1) != 0L)) }
        }

    fun of(db: SQLiteConnection, hash: String): List<String> = db.prepare(
        "SELECT n.name FROM torrents t JOIN torrent_origins o ON o.torrent = t.id JOIN origins n ON n.id = o.origin WHERE t.hash = ? ORDER BY n.first, n.id",
    ).use { st ->
        st.bindText(1, hash.lowercase())
        buildList { while (st.step()) add(st.getText(0)) }
    }

    fun all(db: SQLiteConnection): List<ListOrigin> = db.prepare(
        "SELECT n.name, count(o.torrent), n.first, n.last FROM origins n LEFT JOIN torrent_origins o ON o.origin = n.id GROUP BY n.id ORDER BY n.last DESC, n.id DESC",
    ).use { st ->
        buildList { while (st.step()) add(ListOrigin(st.getText(0), st.getLong(1).toInt(), st.getLong(2), st.getLong(3))) }
    }

    /**
     * RS-97: the first step of forgetting the list [name]: the torrents it brought in and that no
     * other list holds are set aside in `gone_list` (a torrent the DHT knew before, or another list
     * holds, stays), its links go, and a torrent it brought that another list also holds now counts
     * as brought by that list (so removing that one takes it out). Its id, or null if unknown.
     */
    fun startRemoval(db: SQLiteConnection, name: String): Long? {
        val list = db.prepare("SELECT id FROM origins WHERE name = ?").use { st ->
            st.bindText(1, name)
            if (st.step()) st.getLong(0) else null
        } ?: return null
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS gone_list(id INTEGER PRIMARY KEY)")
        db.execSQL("DELETE FROM gone_list")
        listOf(
            "INSERT INTO gone_list SELECT torrent FROM torrent_origins o WHERE origin = ?1 AND brought = 1 " +
                "AND NOT EXISTS (SELECT 1 FROM torrent_origins p WHERE p.torrent = o.torrent AND p.origin != ?1)",
            "UPDATE torrent_origins SET brought = 1 WHERE origin = (SELECT min(p.origin) FROM torrent_origins p " +
                "WHERE p.torrent = torrent_origins.torrent AND p.origin != ?1) AND torrent IN " +
                "(SELECT torrent FROM torrent_origins WHERE origin = ?1 AND brought = 1)",
            "DELETE FROM torrent_origins WHERE origin = ?1",
            "DELETE FROM origins WHERE id = ?1",
        ).forEach { sql ->
            db.prepare(sql).use { st ->
                st.bindLong(1, list)
                st.step()
            }
        }
        return list
    }

    /** RS-97: up to [max] torrents set aside by [startRemoval] taken out; the number gone. */
    fun removeSome(db: SQLiteConnection, max: Int): Int {
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS gone_now(id INTEGER PRIMARY KEY)")
        db.execSQL("DELETE FROM gone_now")
        db.execSQL("INSERT INTO gone_now SELECT id FROM gone_list LIMIT $max")
        listOf("fts WHERE rowid", "tri WHERE rowid", "torrent_origins WHERE torrent").forEach { db.execSQL("DELETE FROM $it IN (SELECT id FROM gone_now)") }
        db.execSQL("DELETE FROM torrents WHERE id IN (SELECT id FROM gone_now)")
        val gone = SqlRows.long(db, "SELECT changes()").toInt()
        db.execSQL("DELETE FROM gone_list WHERE id IN (SELECT id FROM gone_now)")
        return gone
    }

    /** RS-97: a list that kept nothing (an import that failed or that every torrent of was refused) is not shown. */
    fun dropIfEmpty(db: SQLiteConnection, list: Long) {
        db.prepare("DELETE FROM origins WHERE id = ?1 AND NOT EXISTS (SELECT 1 FROM torrent_origins WHERE origin = ?1)").use { st ->
            st.bindLong(1, list)
            st.step()
        }
    }
}
