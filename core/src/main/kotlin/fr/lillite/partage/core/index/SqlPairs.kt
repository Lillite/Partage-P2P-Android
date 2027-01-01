package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import fr.lillite.partage.core.lang.Scripts

/**
 * RS-175: the character pairs of names written without spaces (Chinese, Japanese, Thai…) or in
 * an alphabet of India (whose words keep two or three letters once normalized), in
 * their own full-text table `pairs`, so that a word of one or two letters is found anywhere in a
 * name over the whole index, where the trigram table needs three letters and the old look inside
 * the text only reads the newest torrents. Only the names holding such letters have a row: an index
 * of Latin names does not grow. Each run of those letters gives its overlapping pairs and each of
 * its letters alone (« 流浪地 » gives « 流浪 浪地 流 浪 地 »), so one letter is found by itself (a
 * whole token: no prefix scan), two by their pair, more by their pairs in a row.
 *
 * An index made before this table has its names added little by little ([fillSome], the newest
 * first), from the row `pairs_fill.next` down to the first one; until then the old look inside
 * the text still runs, as before.
 */
internal object SqlPairs {
    /** The tokens of the normalized name [norm], or null when it has no letter written without spaces. */
    fun tokens(norm: String): String? {
        if (!Scripts.paired(norm)) return null
        val out = ArrayList<String>()
        runsOf(norm).forEach { run ->
            for (i in 0 until run.size - 1) out += run[i] + run[i + 1]
            out += run
        }
        return out.joinToString(" ").ifEmpty { null }
    }

    /**
     * The FTS5 query that finds [words] (each of letters written without spaces) in the pairs, or
     * null if one of them holds another letter (such a word is not in this table).
     */
    fun match(words: List<String>): String? {
        if (words.isEmpty()) return null
        val parts = words.map { w ->
            val letters = letters(w)
            if (letters.isEmpty() || letters.any { !Scripts.paired(it) }) return null
            when (letters.size) {
                1 -> "\"${letters[0]}\""
                else -> "\"" + (0 until letters.size - 1).joinToString(" ") { letters[it] + letters[it + 1] } + "\""
            }
        }
        return parts.joinToString(" AND ")
    }

    /** The table, and its filling cursor when it is new in an index that already holds torrents. */
    fun schema(db: SQLiteConnection) {
        if (SqlRows.long(db, "SELECT count(*) FROM sqlite_master WHERE name = 'pairs_fill'") > 0) return
        // the table and its cursor together: an opening cut between the two does them both again
        db.execSQL("BEGIN IMMEDIATE")
        try {
            db.execSQL("DROP TABLE IF EXISTS pairs")
            db.execSQL("CREATE VIRTUAL TABLE pairs USING fts5(name, content='', contentless_delete=1)")
            db.execSQL("CREATE TABLE pairs_fill(one INTEGER PRIMARY KEY CHECK (one = 1), next INTEGER NOT NULL)")
            db.execSQL("INSERT INTO pairs_fill(one, next) VALUES(1, (SELECT coalesce(max(id), 0) FROM torrents))")
            db.execSQL("COMMIT")
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            runCatching { db.execSQL("ROLLBACK") }
            throw e
        }
    }

    /** RS-175: a word of one letter, read by the newest rows rather than by relevance (a common letter is in millions of names). */
    fun oneLetter(words: List<String>): Boolean = words.any { it.codePointCount(0, it.length) == 1 }

    /** The pairs of the normalized name [norm] under the row [id] (nothing if it has none). */
    fun put(db: SQLiteConnection, id: Long, norm: String) {
        val tokens = tokens(norm) ?: return
        db.prepare("INSERT INTO pairs(rowid, name) VALUES(?, ?)").use { st ->
            st.bindLong(1, id)
            st.bindText(2, tokens)
            st.step()
        }
    }

    /** The row [id] out of the pairs (nothing happens if it had none). */
    fun drop(db: SQLiteConnection, id: Long) = db.prepare("DELETE FROM pairs WHERE rowid = ?").use { st ->
        st.bindLong(1, id)
        st.step()
    }

    /** Every name of the index is in the pairs (no filling left). */
    fun filled(db: SQLiteConnection): Boolean = SqlRows.long(db, "SELECT coalesce((SELECT next FROM pairs_fill WHERE one = 1), 0)") <= 0

    /**
     * RS-175: up to [batch] rows of an index made before the table, from the newest not yet read
     * down (in the caller's transaction); the rows read. A row taken out meanwhile is simply not
     * found; a row added meanwhile already has its pairs.
     */
    fun fillSome(db: SQLiteConnection, batch: Int): Int {
        val next = SqlRows.long(db, "SELECT coalesce((SELECT next FROM pairs_fill WHERE one = 1), 0)")
        if (next <= 0) return 0
        var read = 0
        var last = next + 1
        db.prepare("SELECT id, name FROM torrents WHERE id <= ? ORDER BY id DESC LIMIT ?").use { st ->
            st.bindLong(1, next)
            st.bindLong(2, batch.toLong())
            val rows = ArrayList<Pair<Long, String>>()
            while (st.step()) rows += st.getLong(0) to st.getText(1)
            rows.forEach { (id, name) ->
                last = id
                read++
                // most names have no pairs: nothing to write (a row added since already has its own)
                val norm = IndexText.norm(name)
                if (tokens(norm) != null) {
                    drop(db, id)
                    put(db, id, norm)
                }
            }
        }
        val left = if (read < batch) 0 else last - 1
        db.prepare("UPDATE pairs_fill SET next = ? WHERE one = 1").use { st ->
            st.bindLong(1, left)
            st.step()
        }
        return read
    }

    /** The letters of [word], each as a string (a letter outside the basic plane is one letter). */
    private fun letters(word: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < word.length) {
            val n = Character.charCount(word.codePointAt(i))
            out += word.substring(i, i + n)
            i += n
        }
        return out
    }

    /** The runs of letters written without spaces in [norm]. */
    private fun runsOf(norm: String): List<List<String>> {
        val runs = ArrayList<List<String>>()
        var run = ArrayList<String>()
        letters(norm).forEach { l ->
            if (Scripts.paired(l)) {
                run += l
            } else if (run.isNotEmpty()) {
                runs += run
                run = ArrayList()
            }
        }
        if (run.isNotEmpty()) runs += run
        return runs
    }
}
