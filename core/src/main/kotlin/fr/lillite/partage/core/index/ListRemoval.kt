package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * RS-97: forgetting an imported list, by steps that each run in one transaction of the store and
 * under its lock; the state lives in the base itself (`origins.removing`), so it survives the app.
 */
internal object ListRemoval {
    /**
     * RS-97: starts forgetting the list [name]: it is hidden at once and marked « being removed »,
     * so a removal cut short (the app killed) goes on at the next opening ([removing]). Its id, or
     * null if unknown.
     */
    fun startRemoval(db: SQLiteConnection, name: String): Long? {
        val list = db.prepare("SELECT id FROM origins WHERE name = ?").use { st ->
            st.bindText(1, name)
            if (st.step()) st.getLong(0) else null
        } ?: return null
        db.execSQL("UPDATE origins SET removing = 1 WHERE id = $list")
        return list
    }

    /** RS-97: the lists whose removal was cut short. */
    fun removing(db: SQLiteConnection): List<Long> =
        db.prepare("SELECT id FROM origins WHERE removing = 1").use { st -> buildList { while (st.step()) add(st.getLong(0)) } }

    /**
     * RS-97: one step of a removal, on up to [max] links of [list], each judged on the links as
     * they are now (a list imported meanwhile keeps what it holds). A torrent the list brought in
     * goes when no other list holds it, otherwise the oldest of the others now counts as bringing
     * it; a torrent the DHT knew before stays. The torrents gone, or -1 once the list is gone
     * (no link left, or imported again meanwhile).
     */
    fun removeSome(db: SQLiteConnection, list: Long, max: Int): Int {
        if (SqlRows.long(db, "SELECT count(*) FROM origins WHERE id = $list AND removing = 1") == 0L) return -1
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS step_links(torrent INTEGER PRIMARY KEY, brought INTEGER)")
        db.execSQL("DELETE FROM step_links")
        db.execSQL("INSERT INTO step_links SELECT torrent, brought FROM torrent_origins WHERE origin = $list LIMIT $max")
        if (SqlRows.long(db, "SELECT count(*) FROM step_links") == 0L) {
            db.execSQL("DELETE FROM origins WHERE id = $list")
            return -1
        }
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS step_gone(id INTEGER PRIMARY KEY)")
        db.execSQL("DELETE FROM step_gone")
        db.execSQL(
            "INSERT INTO step_gone SELECT torrent FROM step_links s WHERE brought = 1 " +
                "AND NOT EXISTS (SELECT 1 FROM torrent_origins p WHERE p.torrent = s.torrent AND p.origin != $list)",
        )
        db.execSQL(
            "UPDATE torrent_origins SET brought = 1 WHERE origin = (SELECT min(p.origin) FROM torrent_origins p " +
                "WHERE p.torrent = torrent_origins.torrent AND p.origin != $list) " +
                "AND torrent IN (SELECT torrent FROM step_links WHERE brought = 1)",
        )
        db.execSQL("DELETE FROM torrent_origins WHERE origin = $list AND torrent IN (SELECT torrent FROM step_links)")
        // RS-99: what the DHT knew before and no other list holds is trimmed by the index again
        db.execSQL(
            "UPDATE torrents SET listed = 0 WHERE id IN (SELECT torrent FROM step_links) " +
                "AND NOT EXISTS (SELECT 1 FROM torrent_origins p WHERE p.torrent = torrents.id)",
        )
        db.execSQL("DELETE FROM fts WHERE rowid IN (SELECT id FROM step_gone)")
        db.execSQL("DELETE FROM tri WHERE rowid IN (SELECT id FROM step_gone)")
        db.execSQL("DELETE FROM pairs WHERE rowid IN (SELECT id FROM step_gone)")
        db.execSQL("DELETE FROM torrents WHERE id IN (SELECT id FROM step_gone)")
        return SqlRows.long(db, "SELECT changes()").toInt()
    }
}
