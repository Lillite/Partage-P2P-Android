package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * RS-104: the imported torrents waiting for their enrichment (their metadata by BEP 9 when known by
 * their name only, their sources by the UDP scrape of public trackers), in table `enrich`. Filled
 * at most once a day by one walk through the listed torrents (most sources the list gave first,
 * then the most recent), then read in small batches: a round never walks the whole index. A torrent
 * asked is asked again only after [AGAIN_MS]. Every function runs under the store's lock.
 */
internal object EnrichQueue {
    /** A torrent asked is asked again after 30 days (its swarm changed since). */
    const val AGAIN_MS = 30L * 24 * 3_600_000

    fun schema(db: SQLiteConnection) {
        db.execSQL("CREATE TABLE IF NOT EXISTS enrich(hash TEXT PRIMARY KEY, rank INTEGER NOT NULL, asked INTEGER) WITHOUT ROWID")
        db.execSQL("CREATE INDEX IF NOT EXISTS enrich_waiting ON enrich(rank) WHERE asked IS NULL")
    }

    /**
     * Adds up to [limit] listed torrents not waiting yet nor asked within 30 days, best first, behind
     * those already waiting; the ones asked more than 30 days ago may come again. Returns how many.
     */
    fun fill(db: SQLiteConnection, limit: Int, now: Long): Int {
        db.prepare("DELETE FROM enrich WHERE asked IS NOT NULL AND asked < ?").use { st ->
            st.bindLong(1, now - AGAIN_MS)
            st.step()
        }
        val before = SqlRows.long(db, "SELECT total_changes()")
        // RS-114: a v2 hash alone is never asked (the DHT and the trackers know v1 hashes)
        db.prepare(
            "INSERT OR IGNORE INTO enrich(hash, rank, asked) " +
                "SELECT hash, (SELECT coalesce(max(rank), 0) FROM enrich) + row_number() OVER " +
                "(ORDER BY coalesce(seeds, 0) + coalesce(peers, 0) DESC, coalesce(published, first, seen) DESC), NULL " +
                "FROM (SELECT hash, seeds, peers, published, first, seen FROM torrents t WHERE listed = 1 AND length(hash) = 40 " +
                "AND (files = 0 OR scraped IS NULL) AND NOT EXISTS (SELECT 1 FROM enrich e WHERE e.hash = t.hash) " +
                "ORDER BY coalesce(seeds, 0) + coalesce(peers, 0) DESC, coalesce(published, first, seen) DESC LIMIT ?)",
        ).use { st ->
            st.bindLong(1, limit.toLong())
            st.step()
        }
        return (SqlRows.long(db, "SELECT total_changes()") - before).toInt()
    }

    /** The next [limit] waiting, best first, each with whether its metadata is still to come (files = 0); marked asked at [now]. */
    fun take(db: SQLiteConnection, limit: Int, now: Long): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        db.prepare(
            "SELECT e.hash, coalesce(t.files, 1) = 0 FROM enrich e LEFT JOIN torrents t ON t.hash = e.hash WHERE e.asked IS NULL ORDER BY e.rank LIMIT ?",
        ).use { st ->
            st.bindLong(1, limit.toLong())
            while (st.step()) out += st.getText(0) to (st.getLong(1) != 0L)
        }
        db.prepare("UPDATE enrich SET asked = ? WHERE hash = ?").use { st ->
            out.forEach { (h, _) ->
                st.bindLong(1, now)
                st.bindText(2, h)
                st.step()
                st.reset()
            }
        }
        return out
    }

    /** Waiting, and asked within 30 days. */
    fun counts(db: SQLiteConnection): Pair<Int, Int> =
        SqlRows.long(db, "SELECT count(*) FROM enrich WHERE asked IS NULL").toInt() to SqlRows.long(db, "SELECT count(*) FROM enrich WHERE asked IS NOT NULL").toInt()

    /** The lists removed, the torrents gone: nothing waits for them any more. */
    fun prune(db: SQLiteConnection) {
        db.execSQL("DELETE FROM enrich WHERE NOT EXISTS (SELECT 1 FROM torrents t WHERE t.hash = enrich.hash AND t.listed = 1)")
    }
}
