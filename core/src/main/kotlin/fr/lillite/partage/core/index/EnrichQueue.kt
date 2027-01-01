package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * RS-104: the imported torrents waiting for their enrichment (their metadata by BEP 9 when known by
 * their name only, their sources by the UDP scrape of public trackers), in table `enrich`. Filled
 * at most once a day, up to the day's cap, by an index that follows the order asked (most sources
 * the list gave first, then the most recent): the walk stops after the torrents it adds, and a
 * round reads a few rows of the queue only. A torrent never asked comes before one asked again;
 * one asked comes again after [AGAIN_MS], a name whose metadata never came at most [NAME_TRIES]
 * times. Every function runs under the store's lock.
 */
internal object EnrichQueue {
    /** A torrent asked is asked again after 30 days (its swarm changed since). */
    const val AGAIN_MS = 30L * 24 * 3_600_000

    /** A name whose metadata did not come twice is not asked again (a dead torrent of an old list). */
    const val NAME_TRIES = 2

    /** The order of the cahier: most sources the list gave, then the most recent (same terms in the index and the query). */
    private const val BY_SOURCES = "coalesce(seeds, 0) + coalesce(peers, 0)"
    private const val BY_DATE = "coalesce(published, first, seen)"
    private const val WANTED = "listed = 1 AND (files = 0 OR scraped IS NULL)"

    fun schema(db: SQLiteConnection) {
        db.execSQL("CREATE TABLE IF NOT EXISTS enrich(hash TEXT PRIMARY KEY, rank INTEGER NOT NULL, asked INTEGER, tries INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID")
        db.execSQL("CREATE INDEX IF NOT EXISTS enrich_rank ON enrich(rank)")
        db.execSQL("CREATE INDEX IF NOT EXISTS enrich_waiting ON enrich(rank) WHERE asked IS NULL")
        db.execSQL("CREATE INDEX IF NOT EXISTS enrich_asked ON enrich(asked) WHERE asked IS NOT NULL")
        // the daily fill reads the best candidates in order and stops: never a sort of the whole index
        db.execSQL("CREATE INDEX IF NOT EXISTS torrents_enrich ON torrents($BY_SOURCES DESC, $BY_DATE DESC) WHERE $WANTED")
    }

    private fun maxRank(db: SQLiteConnection) = SqlRows.long(db, "SELECT coalesce(max(rank), 0) FROM enrich")

    /**
     * Tops the queue up to [limit] waiting: first listed torrents never asked, best first, then
     * those asked more than 30 days ago, the longest ago first. Returns how many were added.
     */
    fun fill(db: SQLiteConnection, limit: Int, now: Long): Int {
        prune(db)
        var room = limit - counts(db).first
        if (room <= 0) return 0
        val before = SqlRows.long(db, "SELECT total_changes()")
        // RS-114: a v2 hash alone is never asked (the DHT and the trackers know v1 hashes)
        db.prepare(
            "INSERT OR IGNORE INTO enrich(hash, rank, asked, tries) " +
                "SELECT hash, ? + row_number() OVER (ORDER BY $BY_SOURCES DESC, $BY_DATE DESC), NULL, 0 FROM " +
                "(SELECT hash, seeds, peers, published, first, seen FROM torrents t INDEXED BY torrents_enrich WHERE $WANTED AND length(hash) = 40 " +
                "AND NOT EXISTS (SELECT 1 FROM enrich e WHERE e.hash = t.hash) ORDER BY $BY_SOURCES DESC, $BY_DATE DESC LIMIT ?)",
        ).use { st ->
            st.bindLong(1, maxRank(db))
            st.bindLong(2, room.toLong())
            st.step()
        }
        val added = (SqlRows.long(db, "SELECT total_changes()") - before).toInt()
        room -= added
        if (room <= 0) return added
        val again = SqlRows.long(db, "SELECT total_changes()")
        db.prepare(
            "UPDATE enrich SET asked = NULL, rank = ? WHERE hash IN (SELECT e.hash FROM enrich e INDEXED BY enrich_asked JOIN torrents t ON t.hash = e.hash " +
                "WHERE e.asked IS NOT NULL AND e.asked < ? AND (t.files > 0 OR e.tries < $NAME_TRIES) ORDER BY e.asked LIMIT ?)",
        ).use { st ->
            st.bindLong(1, maxRank(db) + 1)
            st.bindLong(2, now - AGAIN_MS)
            st.bindLong(3, room.toLong())
            st.step()
        }
        return added + (SqlRows.long(db, "SELECT total_changes()") - again).toInt()
    }

    /**
     * The next [limit] waiting, best first, each with whether its metadata is still to come
     * (files = 0): only names when [names] alone may go, only full ones when [sources] alone may.
     * Nothing is marked: [asked] marks what really went.
     */
    fun peek(db: SQLiteConnection, limit: Int, names: Boolean, sources: Boolean): List<Pair<String, Boolean>> {
        if (!names && !sources) return emptyList()
        val only = when {
            names && sources -> ""
            names -> " AND t.files = 0"
            else -> " AND t.files > 0"
        }
        val out = ArrayList<Pair<String, Boolean>>()
        db.prepare(
            "SELECT e.hash, t.files = 0 FROM enrich e INDEXED BY enrich_waiting JOIN torrents t ON t.hash = e.hash WHERE e.asked IS NULL$only ORDER BY e.rank LIMIT ?",
        ).use { st ->
            st.bindLong(1, limit.toLong())
            while (st.step()) out += st.getText(0) to (st.getLong(1) != 0L)
        }
        return out
    }

    /** What went (or will never go: a private torrent of ours), marked asked at [now]. */
    fun asked(db: SQLiteConnection, hashes: Collection<String>, now: Long) {
        db.prepare("UPDATE enrich SET asked = ?, tries = tries + 1 WHERE hash = ?").use { st ->
            hashes.forEach { h ->
                st.bindLong(1, now)
                st.bindText(2, h)
                st.step()
                st.reset()
            }
        }
    }

    /**
     * The trackers asked know no source of [hashes]: one more empty reading in a row, and the
     * « sans sources depuis » mark from the first (RS-63). The swarm the list gave is kept.
     */
    fun empty(db: SQLiteConnection, hashes: Collection<String>, now: Long) {
        db.prepare("UPDATE torrents SET dead = dead + 1, dead_since = coalesce(dead_since, ?) WHERE hash = ?").use { st ->
            hashes.forEach { h ->
                st.bindLong(1, now)
                st.bindText(2, h)
                st.step()
                st.reset()
            }
        }
    }

    /** Waiting, and asked within the last pass (both read by their partial index). */
    fun counts(db: SQLiteConnection): Pair<Int, Int> =
        SqlRows.long(db, "SELECT count(*) FROM enrich INDEXED BY enrich_waiting WHERE asked IS NULL").toInt() to
            SqlRows.long(db, "SELECT count(*) FROM enrich INDEXED BY enrich_asked WHERE asked IS NOT NULL").toInt()

    /** The lists removed, the torrents gone: nothing waits for them any more. */
    fun prune(db: SQLiteConnection) {
        db.execSQL("DELETE FROM enrich WHERE NOT EXISTS (SELECT 1 FROM torrents t WHERE t.hash = enrich.hash AND t.listed = 1)")
    }
}
