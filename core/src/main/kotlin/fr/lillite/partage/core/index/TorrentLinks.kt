package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * RS-101: the exact .torrent of a torrent when a list gives it (Internet Archive: the item's
 * `<item>_archive.torrent`, with its metadata and its web seeds). Kept by hash in `torrent_links`,
 * so a result downloads from it instead of waiting for peers to give the metadata. Every function
 * runs under the store's lock.
 */
internal object TorrentLinks {
    fun schema(db: SQLiteConnection) {
        db.execSQL("CREATE TABLE IF NOT EXISTS torrent_links(hash TEXT PRIMARY KEY, link TEXT NOT NULL) WITHOUT ROWID")
    }

    fun put(db: SQLiteConnection, links: Map<String, String>) {
        if (links.isEmpty()) return
        db.prepare("INSERT INTO torrent_links(hash, link) VALUES(?, ?) ON CONFLICT(hash) DO UPDATE SET link = excluded.link").use { st ->
            links.forEach { (h, l) ->
                st.bindText(1, h.lowercase())
                st.bindText(2, l)
                st.step()
                st.reset()
            }
        }
    }

    fun ofAll(db: SQLiteConnection, hashes: Collection<String>): Map<String, String> {
        val out = HashMap<String, String>()
        hashes.map { it.lowercase() }.distinct().chunked(CHUNK).forEach { part ->
            db.prepare("SELECT hash, link FROM torrent_links WHERE hash IN (${part.joinToString(",") { "?" }})").use { st ->
                part.forEachIndexed { i, h -> st.bindText(i + 1, h) }
                while (st.step()) out[st.getText(0)] = st.getText(1)
            }
        }
        return out
    }

    private const val CHUNK = 500
}
