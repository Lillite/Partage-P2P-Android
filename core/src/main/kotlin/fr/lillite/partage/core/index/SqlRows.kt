package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement

/** Rows of the `torrents` table and the SQL of the filters (RS-64, RS-68), shared by the store and its search. */
internal object SqlRows {
    const val COLUMNS = "hash, name, size, files, paths, seen, kind, seeds, peers, scraped, first, dead, dead_since, published"
    const val COLUMN_COUNT = 14
    const val PATH_SEPARATOR = "\n"

    /** Adds a torrent with its words (in the caller's transaction); false if it was already there. */
    fun insert(db: SQLiteConnection, t: IndexedTorrent): Boolean = insertId(db, t) != null

    /** [insert], giving the id of the new row; null if the torrent was already there. */
    fun insertId(db: SQLiteConnection, t: IndexedTorrent): Long? {
        val id = db.prepare(
            "INSERT OR IGNORE INTO torrents(hash, name, size, files, paths, seen, kind, seeds, peers, scraped, ntext, first, dead, dead_since, suspect, published) " +
                "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
        ).use { st ->
            st.bindText(1, t.hash.lowercase())
            st.bindText(2, t.name)
            st.bindLong(3, t.size)
            st.bindLong(4, t.files.toLong())
            st.bindText(5, t.paths.joinToString(PATH_SEPARATOR))
            st.bindLong(6, t.seen)
            bindOrNull(st, 7, t.kind)
            bindOrNull(st, 8, t.seeds?.toLong())
            bindOrNull(st, 9, t.peers?.toLong())
            bindOrNull(st, 10, t.scraped)
            // What the old index searched with « contains »: normalised name and paths (last resort of the search).
            st.bindText(11, IndexText.textOf(t))
            // RS-69, RS-63, RS-61: first seen, empty scrapes in a row, and the signs of a fake (counted on the Index page).
            st.bindLong(12, t.firstSeen)
            st.bindLong(13, t.deadScrapes.toLong())
            bindOrNull(st, 14, t.deadSince)
            st.bindLong(15, IndexQuality.Suspicion.mask(IndexQuality.suspicions(t)).toLong())
            // RS-97: the date the list gives
            bindOrNull(st, 16, t.published)
            if (st.step()) st.getLong(0) else null
        } ?: return null
        SqlWords.words(db, id, t)
        return id
    }

    /** RS-110: the id of a torrent's row, or null. */
    fun idOf(db: SQLiteConnection, hash: String): Long? = db.prepare("SELECT id FROM torrents WHERE hash = ?").use { st ->
        st.bindText(1, hash.lowercase())
        if (st.step()) st.getLong(0) else null
    }

    /** The columns of [table] (lower case). */
    fun columns(db: SQLiteConnection, table: String): Set<String> =
        db.prepare("PRAGMA table_info($table)").use { st -> buildSet { while (st.step()) add(st.getText(1).lowercase()) } }

    fun long(db: SQLiteConnection, sql: String): Long = db.prepare(sql).use { st -> if (st.step()) st.getLong(0) else 0L }

    fun rows(st: SQLiteStatement): List<IndexedTorrent> {
        val out = ArrayList<IndexedTorrent>()
        while (st.step()) out += row(st)
        return out
    }

    /** The torrent read from the columns of [COLUMNS], starting at [at]. */
    fun row(st: SQLiteStatement, at: Int = 0) = IndexedTorrent(
        hash = st.getText(at), name = st.getText(at + 1), size = st.getLong(at + 2), files = st.getLong(at + 3).toInt(),
        paths = st.getText(at + 4).split(PATH_SEPARATOR).filter { it.isNotEmpty() }, seen = st.getLong(at + 5),
        kind = if (st.isNull(at + 6)) null else st.getText(at + 6),
        seeds = if (st.isNull(at + 7)) null else st.getLong(at + 7).toInt(),
        peers = if (st.isNull(at + 8)) null else st.getLong(at + 8).toInt(),
        scraped = if (st.isNull(at + 9)) null else st.getLong(at + 9),
        first = if (st.isNull(at + 10)) null else st.getLong(at + 10),
        deadScrapes = st.getLong(at + 11).toInt(),
        deadSince = if (st.isNull(at + 12)) null else st.getLong(at + 12),
        published = if (st.isNull(at + 13)) null else st.getLong(at + 13),
    )

    private fun bindOrNull(st: SQLiteStatement, i: Int, v: Any?) {
        when (v) {
            null -> st.bindNull(i)
            is Long -> st.bindLong(i, v)
            else -> st.bindText(i, v.toString())
        }
    }

    /** RS-68: the filters SQL can apply (the extension is checked by [IndexQuery.accepts]). */
    fun filters(q: IndexQuery, p: String = ""): String = buildString {
        if (q.minSize != null) append(" AND ${p}size >= ?")
        if (q.maxSize != null) append(" AND ${p}size <= ?")
        if (q.minSources > 0) append(" AND coalesce(${p}seeds, 0) + coalesce(${p}peers, 0) >= ?")
        if (q.minComplete > 0) append(" AND coalesce(${p}seeds, 0) >= ?")
        if (q.seenSince > 0) append(" AND ${p}seen >= ?")
        if (q.kinds.isNotEmpty()) append(" AND ${p}kind IN (${q.kinds.joinToString(", ") { "?" }})")
        if (q.withFiles) append(" AND ${p}files > 0")
        if (q.v1Only) append(" AND length(${p}hash) = 40")
        if (q.origin != null) append(" AND ${p}id IN (SELECT o.torrent FROM torrent_origins o JOIN origins n ON n.id = o.origin WHERE n.name = ?)")
        // Only checked hexadecimal hashes are written into the SQL: nothing else can get in.
        val out = q.excluded.map { it.lowercase() }.filter { HEX.matches(it) }
        if (out.isNotEmpty()) append(" AND ${p}hash NOT IN (${out.joinToString(", ") { "'$it'" }})")
    }

    private val HEX = Regex("[0-9a-f]{40}")

    /** Binds the values of [filters] from index [from]; the next free index. */
    fun bindFilters(st: SQLiteStatement, q: IndexQuery, from: Int): Int {
        var i = from
        q.minSize?.let { st.bindLong(i++, it) }
        q.maxSize?.let { st.bindLong(i++, it) }
        if (q.minSources > 0) st.bindLong(i++, q.minSources.toLong())
        if (q.minComplete > 0) st.bindLong(i++, q.minComplete.toLong())
        if (q.seenSince > 0) st.bindLong(i++, q.seenSince)
        q.kinds.sorted().forEach { st.bindText(i++, it) }
        q.origin?.let { st.bindText(i++, it) }
        return i
    }
}
