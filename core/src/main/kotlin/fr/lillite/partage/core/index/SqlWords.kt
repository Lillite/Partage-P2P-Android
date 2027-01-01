package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection

/** RS-110: a torrent's words in the search tables, rewritten when a list gives it a better name or its files. */
internal object SqlWords {
    /** RS-110: a torrent's words taken out of the search tables (before its name changes or it goes). */
    fun dropWords(db: SQLiteConnection, id: Long) {
        listOf("DELETE FROM fts WHERE rowid = ?", "DELETE FROM tri WHERE rowid = ?").forEach { sql ->
            db.prepare(sql).use { st ->
                st.bindLong(1, id)
                st.step()
            }
        }
        SqlPairs.drop(db, id)
    }

    /** The words of [t] in the search tables, under the row [id]. */
    fun words(db: SQLiteConnection, id: Long, t: IndexedTorrent) {
        db.prepare("INSERT INTO fts(rowid, name, paths) VALUES(?, ?, ?)").use { st ->
            st.bindLong(1, id)
            st.bindText(2, IndexText.norm(t.name))
            st.bindText(3, IndexText.norm(t.paths.joinToString(" ")))
            st.step()
        }
        db.prepare("INSERT INTO tri(rowid, name) VALUES(?, ?)").use { st ->
            st.bindLong(1, id)
            st.bindText(2, IndexText.norm(t.name))
            st.step()
        }
        // RS-175: the letter pairs of a name written without spaces
        SqlPairs.put(db, id, IndexText.norm(t.name))
    }
}
