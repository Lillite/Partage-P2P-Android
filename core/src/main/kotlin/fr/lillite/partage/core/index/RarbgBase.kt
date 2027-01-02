package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import fr.lillite.partage.core.Classifier
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * RS-108: the backup of the RARBG catalogue (« rarbg_db.sqlite », the site closed in 2023): one
 * table `items` with `hash` (40 hexadecimal), `title`, `size` (bytes), `cat` (« movies_x264 »,
 * « tv_uhd »…) and `dt` (« 2017-06-04 12:04:14 », UTC), the columns bitmagnet's import guide reads.
 * Read only, in the order of its rows, like the other bases of an import. Every category is
 * kept (the user judges by the pastilles, RS-96); the app's own pastilles and filters still apply.
 */
object RarbgBase {
    /** Whether [file] is such a base (a table `items` with a hash and a title). */
    fun isRarbg(file: File): Boolean = runCatching {
        opened(file) { db -> SqlRows.columns(db, "items").containsAll(listOf("hash", "title")) }
    }.getOrDefault(false)

    /** RS-99: its torrents, counted before the start. */
    fun count(file: File): Long? = if (!isRarbg(file)) null else runCatching { opened(file) { db -> SqlRows.long(db, "SELECT count(*) FROM items") } }.getOrNull()

    fun <R> torrents(file: File, now: Long = System.currentTimeMillis(), block: (Sequence<IndexedTorrent>) -> R): R = opened(file) { db ->
        val have = SqlRows.columns(db, "items")
        val size = if ("size" in have) "size" else "NULL"
        val dt = if ("dt" in have) "dt" else "NULL"
        db.prepare("SELECT hash, title, $size, $dt FROM items ORDER BY rowid").use { st ->
            block(generateSequence { if (st.step()) st else null }.mapNotNull { row(it, now) })
        }
    }

    private fun row(t: SQLiteStatement, now: Long): IndexedTorrent? {
        val hash = if (t.isNull(0)) null else IndexImport.hashOf(t.getText(0))
        val name = if (t.isNull(1)) "" else t.getText(1).trim()
        if (hash == null || name.isEmpty()) return null
        val published = if (t.isNull(3)) null else date(t.getText(3))?.coerceAtMost(now)
        return IndexedTorrent(
            hash = hash, name = name, size = if (t.isNull(2)) 0 else t.getLong(2).coerceAtLeast(0), files = 0,
            seen = published ?: now, kind = Classifier.classify(name).kind.name, published = published,
        )
    }

    /** « 2017-06-04 12:04:14 » or « 2017-06-04T12:04:14 », read as UTC; null otherwise. */
    internal fun date(s: String): Long? = runCatching {
        LocalDateTime.parse(s.trim().replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli()
    }.getOrNull()

    private fun <R> opened(file: File, block: (SQLiteConnection) -> R): R {
        val db = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY)
        return try {
            block(db)
        } finally {
            db.close()
        }
    }
}
