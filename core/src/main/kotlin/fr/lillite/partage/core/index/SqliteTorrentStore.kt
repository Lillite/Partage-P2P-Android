package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.sql.BaseRepair
import java.io.File
import kotlin.concurrent.thread

/** RS-64: the reading side of [SqliteTorrentStore] (lookups and search), under the same lock as its writes. */
sealed class SqliteTorrentReads(protected val db: SQLiteConnection) : TorrentStore {
    override val engine = "SQLite FTS5"
    protected val lock = Any()
    private val searcher = SqliteSearch(db)

    override fun contains(hash: String): Boolean = synchronized(lock) {
        db.prepare("SELECT 1 FROM torrents WHERE hash = ?").use { st ->
            st.bindText(1, hash.lowercase())
            st.step()
        }
    }

    override fun get(hash: String): IndexedTorrent? = synchronized(lock) {
        db.prepare("SELECT ${SqlRows.COLUMNS} FROM torrents WHERE hash = ?").use { st ->
            st.bindText(1, hash.lowercase())
            if (st.step()) SqlRows.row(st) else null
        }
    }

    override fun hasMetadata(hash: String): Boolean = synchronized(lock) {
        db.prepare("SELECT files FROM torrents WHERE hash = ?").use { st ->
            st.bindText(1, hash.lowercase())
            st.step() && st.getLong(0) > 0
        }
    }

    override fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent> = synchronized(lock) { searcher.search(q, limit, offset) }

    override fun close() = synchronized(lock) { db.close() }
}

/**
 * RS-64: the local index on disk, in SQLite with full-text search (FTS5), through AndroidX's
 * bundled SQLite (the same build on Android and on the desktop: FTS5 is always there, whatever
 * the phone's own SQLite). One connection, used under one lock.
 *
 * Tables: `torrents` (one row per torrent), `fts` (words of the name and the paths, BM25),
 * `tri` (trigrams of the name: part of a word, RS-65), `pairs` (letter pairs of the names written
 * without spaces, RS-175) and `vocab` (the words known, for spelling).
 */
// Implements the whole TorrentStore contract (one function per operation of the cahier RS).
@Suppress("TooManyFunctions")
class SqliteTorrentStore private constructor(private val file: File, db: SQLiteConnection) : SqliteTorrentReads(db) {
    /** Number of torrents, kept here (count(*) reads the whole table, and the size is asked every second). */
    private var count = 0

    /** RS-175: the names of an index made before the pairs table, a few at a time while the index is used. */
    private var sincePairs = 0
    private var pairsLeft = true

    init {
        synchronized(lock) {
            schema(db)
            count = SqlRows.long(db, "SELECT count(*) FROM torrents").toInt()
            pairsLeft = !SqlPairs.filled(db)
        }
    }

    override val size: Int get() = synchronized(lock) { count }

    override val diskBytes: Long get() = listOf("", "-wal", "-shm").sumOf { File(file.path + it).let { f -> if (f.isFile) f.length() else 0L } }

    override fun put(t: IndexedTorrent): Boolean = synchronized(lock) {
        transaction { SqlRows.insert(db, t) }.also {
            if (it) count++
            if (++sincePairs >= PAIRS_EVERY) fillPairs()
        }
    }

    private fun fillPairs() {
        sincePairs = 0
        if (!pairsLeft) return
        // never in the way of an add: after a failure (disk full…), no more filling until the next opening
        runCatching { transaction { SqlPairs.fillSome(db, PAIRS_BATCH) } }
            .onSuccess { if (it < PAIRS_BATCH) pairsLeft = false }
            .onFailure { pairsLeft = false }
    }

    override fun replace(t: IndexedTorrent): Boolean = synchronized(lock) {
        val (gone, added) = transaction {
            val id = SqlRows.idOf(db, t.hash)
            // RS-97: the lists it came from and the date they gave stay with it
            val links = id?.let { ListOrigins.linksOf(db, it) }.orEmpty()
            val published = t.published ?: id?.let { SqlRows.long(db, "SELECT coalesce(published, -1) FROM torrents WHERE id = $it") }?.takeIf { it >= 0 }
            id?.let { removeRow(it) }
            val newId = SqlRows.insertId(db, t.copy(published = published))
            newId?.let { n -> links.forEach { (list, brought) -> ListOrigins.link(db, n, list, brought) } }
            (id != null) to (newId != null)
        }
        if (!gone && added) count++
        if (gone && !added) count--
        added
    }

    override fun remove(hash: String): Boolean = synchronized(lock) {
        var wasListed = false
        val gone = transaction {
            val id = db.prepare("SELECT id, listed FROM torrents WHERE hash = ?").use { st ->
                st.bindText(1, hash.lowercase())
                if (st.step()) st.getLong(0).also { wasListed = st.getLong(1) != 0L } else null
            }
            id?.let { removeRow(it) } != null
        }
        if (gone) {
            count--
            // RS-99: the count of listed torrents follows, without counting them all again
            if (wasListed && listedNow > 0) listedNow--
        }
        gone
    }

    /** One torrent's rows (in the caller's transaction): its words and lists first, while its id is known. */
    private fun removeRow(id: Long) {
        listOf(
            "DELETE FROM fts WHERE rowid = ?", "DELETE FROM tri WHERE rowid = ?", "DELETE FROM pairs WHERE rowid = ?", "DELETE FROM torrent_origins WHERE torrent = ?",
            "DELETE FROM torrents WHERE id = ?",
        ).forEach { sql ->
            db.prepare(sql).use { st ->
                st.bindLong(1, id)
                st.step()
            }
        }
    }

    override fun putAll(ts: Sequence<IndexedTorrent>): Int {
        var added = 0
        // Imports by thousands: one transaction and one hold of the lock each, so searches and
        // the crawler go on between them, a crash loses little and memory stays low.
        ts.chunked(IMPORT_CHUNK).forEach { chunk ->
            synchronized(lock) {
                val n = transaction { chunk.count { SqlRows.insert(db, it) } }
                count += n
                added += n
                fillPairs()
            }
        }
        return added
    }

    override fun mergeAll(ts: Sequence<IndexedTorrent>, origin: String, room: Int): Int {
        var added = 0
        var list = -1L
        // RS-97: the list is named at its first chunk (named again in each one, so a removal or a
        // clear meanwhile never leaves links to a list gone); its first import is kept, its last one moves
        val now = System.currentTimeMillis()
        try {
            ts.chunked(IMPORT_CHUNK).forEach { chunk ->
                synchronized(lock) {
                    val n = transaction {
                        list = ListOrigins.idOf(db, origin, now)
                        chunk.count { ListOrigins.merge(db, it, list, insert = count < room) && ++count > 0 }
                    }
                    added += n
                }
            }
        } finally {
            if (list >= 0) runCatching { synchronized(lock) { transaction { ListOrigins.dropIfEmpty(db, list) } } }
            listedNow = -1
        }
        return added
    }

    override fun originsOf(hash: String): List<String> = synchronized(lock) { ListOrigins.of(db, hash) }

    override fun originsOfAll(hashes: Collection<String>): Map<String, List<String>> = synchronized(lock) { ListOrigins.ofAll(db, hashes) }

    override fun putLinks(links: Map<String, String>) = synchronized(lock) { transaction { TorrentLinks.put(db, links) } }

    override fun linksOfAll(hashes: Collection<String>): Map<String, String> = synchronized(lock) { TorrentLinks.ofAll(db, hashes) }

    override fun fillEnrichment(limit: Int, now: Long): Int = synchronized(lock) { transaction { EnrichQueue.fill(db, limit, now) } }

    override fun peekEnrichment(limit: Int, names: Boolean, sources: Boolean): List<Pair<String, Boolean>> =
        synchronized(lock) { EnrichQueue.peek(db, limit, names, sources) }

    override fun enrichmentAsked(hashes: Collection<String>, empty: Collection<String>, now: Long) = synchronized(lock) {
        transaction {
            EnrichQueue.asked(db, hashes, now)
            EnrichQueue.empty(db, empty, now)
        }
    }

    override fun enrichmentCounts(): Pair<Int, Int> = synchronized(lock) { EnrichQueue.counts(db) }

    override fun pruneEnrichment() = synchronized(lock) { EnrichQueue.prune(db) }

    override fun origins(): List<ListOrigin> = synchronized(lock) { ListOrigins.all(db) }

    override fun hasOrigin(name: String): Boolean = synchronized(lock) {
        db.prepare("SELECT EXISTS(SELECT 1 FROM origins WHERE name = ? AND removing = 0)").use { st ->
            st.bindText(1, name)
            st.step() && st.getLong(0) != 0L
        }
    }

    /** RS-99: counted again only after a list changed (an import, a removal, a clear): never on each DHT addition. */
    @Volatile private var listedNow = -1

    override val listed: Int
        get() = synchronized(lock) {
            if (listedNow < 0) listedNow = SqlRows.long(db, "SELECT count(*) FROM torrents WHERE listed = 1").toInt()
            listedNow
        }

    /**
     * RS-97: the list is hidden at once, then forgotten by steps of [removeBatch] links, the lock
     * let go between them (a list of millions never freezes the index); a removal cut short goes
     * on at the next opening.
     */
    override fun removeOrigin(name: String): Int {
        val list = synchronized(lock) { transaction { ListRemoval.startRemoval(db, name) } } ?: return 0
        return finishRemoval(list)
    }

    private fun finishRemoval(list: Long): Int = synchronized(removal) {
        var gone = 0
        while (true) {
            val n = synchronized(lock) { transaction { ListRemoval.removeSome(db, list, removeBatch) }.also { if (it > 0) count -= it } }
            listedNow = -1
            if (n < 0) break
            gone += n
        }
        gone
    }

    /** RS-97: the removals cut short, finished in the background once the index is open. */
    internal fun resumeRemovals() {
        val lists = synchronized(lock) { ListRemoval.removing(db) }
        if (lists.isNotEmpty()) thread(isDaemon = true, name = "index-listes") { lists.forEach { runCatching { finishRemoval(it) } } }
    }

    /** RS-97: links handled per step of a removal (smaller in tests). */
    internal var removeBatch = REMOVE_BATCH

    /** RS-97: one list removal at a time. */
    private val removal = Any()

    /** PN-6: a part of the damaged index [from], unless the user emptied the index meanwhile ([clear], same lock). */
    private fun putBack(from: File, part: List<IndexedTorrent>): Int = synchronized(lock) {
        check(from.exists()) { "index vidé" }
        putAll(part.asSequence())
    }

    override fun setSwarm(hash: String, seeds: Int, peers: Int, at: Long): Boolean = synchronized(lock) {
        val s = seeds.coerceAtLeast(0).toLong()
        val p = peers.coerceAtLeast(0).toLong()
        val alive = if (s + p > 0) 1L else 0L
        // RS-63: one more empty scrape in a row (dead since the first of them), or alive again;
        // RS-69: a torrent found with sources is seen now.
        db.prepare(
            "UPDATE torrents SET seeds = ?, peers = ?, scraped = ?, " +
                // ?4 (alive) is read three times; the plain « ? » after it are 5, 6 and 7.
                "dead = CASE WHEN ?4 THEN 0 ELSE dead + 1 END, dead_since = CASE WHEN ?4 THEN NULL ELSE coalesce(dead_since, ?) END, " +
                "seen = CASE WHEN ?4 THEN max(seen, ?) ELSE seen END WHERE hash = ?",
        ).use { st ->
            st.bindLong(1, s)
            st.bindLong(2, p)
            st.bindLong(3, at)
            st.bindLong(4, alive)
            st.bindLong(5, at)
            st.bindLong(6, at)
            st.bindText(7, hash.lowercase())
            st.step()
        }
        SqlRows.long(db, "SELECT changes()") > 0
    }

    override fun touch(hashes: Collection<String>, at: Long): Int =
        // in short transactions: the lock is never held long (the alert thread asks [contains] meanwhile)
        hashes.map { it.lowercase() }.chunked(TOUCH_BATCH).sumOf { part -> touchPart(part, at) }

    private fun touchPart(part: List<String>, at: Long): Int = synchronized(lock) {
        transaction {
            val before = SqlRows.long(db, "SELECT total_changes()")
            db.prepare("UPDATE torrents SET seen = max(seen, ?) WHERE hash = ?").use { st ->
                part.forEach { h ->
                    st.reset()
                    st.bindLong(1, at)
                    st.bindText(2, h)
                    st.step()
                }
            }
            (SqlRows.long(db, "SELECT total_changes()") - before).toInt()
        }
    }

    override fun stalest(limit: Int, before: Long, minSources: Int): List<String> = synchronized(lock) {
        // popular ones were read at least once: a range on torrents_scraped, never a walk through the unread
        val read = if (minSources > 0) "scraped IS NOT NULL AND scraped < ? AND coalesce(seeds, 0) + coalesce(peers, 0) >= ?" else "coalesce(scraped, 0) < ?"
        // RS-114: a v2 hash alone is never asked in the DHT (it would stay unread at the head forever)
        db.prepare("SELECT hash FROM torrents WHERE files > 0 AND length(hash) = 40 AND $read ORDER BY scraped LIMIT ?").use { st ->
            var i = 1
            st.bindLong(i++, before)
            if (minSources > 0) st.bindLong(i++, minSources.toLong())
            st.bindLong(i, limit.toLong())
            val out = ArrayList<String>()
            while (st.step()) out += st.getText(0)
            out
        }
    }

    // on a connection of its own (WAL): a count of a large index never holds the store's lock
    override fun counts(now: Long): IndexCounts = reading { db ->
        val row = db.prepare(
            "SELECT count(*), sum(files > 0), sum(files = 0), sum(dead >= ${IndexQuality.DEAD_AFTER}), " +
                "sum(coalesce(seeds, 0) + coalesce(peers, 0) > 0), sum(scraped IS NOT NULL), sum(coalesce(first, seen) >= ?), sum(suspect != 0) FROM torrents",
        ).use { st ->
            st.bindLong(1, now - DAY_MS)
            st.step()
            (0 until 8).map { if (st.isNull(it)) 0 else st.getLong(it).toInt() }
        }
        val byKind = LinkedHashMap<String, Int>()
        db.prepare("SELECT coalesce(kind, '$UNKNOWN_KIND'), count(*) FROM torrents WHERE files > 0 GROUP BY 1 ORDER BY 2 DESC").use { st ->
            while (st.step()) byKind[st.getText(0)] = st.getLong(1).toInt()
        }
        IndexCounts(row[0], row[1], row[2], row[3], row[4], row[5], row[6], byKind, suspect = row[7])
    }

    override fun newest(limit: Int, kinds: Set<String>): List<IndexedTorrent> = synchronized(lock) {
        // « UNKNOWN » (the kind of torrents the classifier could not place) also takes those without one
        val named = kinds.sorted()
        val parts = listOfNotNull(
            named.takeIf { it.isNotEmpty() }?.let { "kind IN (${it.joinToString(", ") { "?" }})" },
            "kind IS NULL".takeIf { UNKNOWN_KIND in kinds },
        )
        val kind = if (kinds.isEmpty()) "" else " AND (${parts.joinToString(" OR ")})"
        db.prepare("SELECT ${SqlRows.COLUMNS} FROM torrents WHERE files > 0$kind ORDER BY seen DESC LIMIT ?").use { st ->
            var i = 1
            named.forEach { st.bindText(i++, it) }
            st.bindLong(i, limit.toLong())
            SqlRows.rows(st)
        }
    }

    /**
     * RS-71: a consistent copy (VACUUM INTO, on a connection of its own: the index keeps working
     * meanwhile), readable by [IndexImport.ours] on any phone. The torrents of [leaveOut] (the
     * user's own, RS-31) are taken out of the copy, and its search tables with them (the importer
     * makes its own): no name of theirs stays in the file.
     */
    override fun exportTo(file: File, leaveOut: Set<String>): Int {
        file.parentFile?.mkdirs()
        file.delete()
        reading { src ->
            src.prepare("VACUUM INTO ?").use { st ->
                st.bindText(1, file.path)
                st.step()
            }
        }
        val out = BundledSQLiteDriver().open(file.path)
        try {
            out.execSQL("BEGIN")
            out.prepare("DELETE FROM torrents WHERE hash = ?").use { st ->
                leaveOut.forEach { h ->
                    st.reset()
                    st.bindText(1, h.lowercase())
                    st.step()
                }
            }
            // RS-97: the names of the user's lists stay on the phone too
            listOf("vocab", "tri", "pairs", "pairs_fill", "fts", "torrent_origins", "origins").forEach { out.execSQL("DROP TABLE IF EXISTS $it") }
            // RS-97, RS-99: nothing of the lists leaves the phone, not even which torrents they brought
            runCatching { out.execSQL("UPDATE torrents SET listed = 0 WHERE listed != 0") }
            out.execSQL("COMMIT")
            out.execSQL("VACUUM")
            return SqlRows.long(out, "SELECT count(*) FROM torrents").toInt()
        } finally { out.close() }
    }

    /** [block] on a second connection to the same file (WAL lets it read while the store writes), closed after. */
    private fun <T> reading(block: (SQLiteConnection) -> T): T {
        // never makes an empty file where the index was removed (cleared, restored)
        check(file.isFile) { "index absent : ${file.path}" }
        val c = BundledSQLiteDriver().open(file.path)
        try {
            c.execSQL("PRAGMA busy_timeout=$BUSY_MS")
            return block(c)
        } finally { c.close() }
    }

    /** The oldest go, at most [TRIM_BATCH] per call (a sudden lack of space never freezes the index). */
    override fun trimTo(max: Int) = synchronized(lock) {
        val extra = (count - max).coerceAtMost(TRIM_BATCH)
        if (extra <= 0) return@synchronized
        val gone = transaction {
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS gone(id INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM gone")
            // RS-63/RS-70: the dead first, then those read without a source, then the oldest; each pass
            // walks an index (no sort of the whole table), and a torrent not read yet is only judged by its age.
            var left = extra.toLong()
            for (where in listOf("$DEAD_ROWS AND $UNLISTED", "$EMPTY_ROWS AND $UNLISTED", "id NOT IN (SELECT id FROM gone) AND $UNLISTED")) {
                if (left <= 0) break
                val before = SqlRows.long(db, "SELECT total_changes()")
                db.prepare("INSERT OR IGNORE INTO gone SELECT id FROM torrents WHERE $where ORDER BY seen LIMIT ?").use { st ->
                    st.bindLong(1, left)
                    st.step()
                }
                left -= SqlRows.long(db, "SELECT total_changes()") - before
            }
            db.execSQL("DELETE FROM fts WHERE rowid IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM tri WHERE rowid IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM pairs WHERE rowid IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM torrent_origins WHERE torrent IN (SELECT id FROM gone)")
            db.execSQL("DELETE FROM torrents WHERE id IN (SELECT id FROM gone)")
            SqlRows.long(db, "SELECT changes()").toInt()
        }
        count -= gone
    }

    override fun clear() = synchronized(lock) {
        val done = BaseRepair.empty(file) {
            transaction {
                db.execSQL("DELETE FROM fts")
                db.execSQL("DELETE FROM tri")
                db.execSQL("DELETE FROM pairs")
                db.execSQL("UPDATE pairs_fill SET next = 0")
                db.execSQL("DELETE FROM torrent_origins")
                db.execSQL("DELETE FROM origins")
                db.execSQL("DELETE FROM torrents")
            }
        }
        listedNow = -1
        if (done) count = 0 else Journal.w("Index", "Index abîmé : vidé au prochain démarrage")
    }

    /**
     * All or nothing. A failure, of the block or of the COMMIT itself (disk full), rolls back, so
     * the connection is never left inside a transaction; the count is then read again.
     */
    private fun <T> transaction(block: () -> T): T {
        db.execSQL("BEGIN IMMEDIATE")
        val ok = runCatching { block().also { db.execSQL("COMMIT") } }
        if (ok.isFailure) {
            runCatching { db.execSQL("ROLLBACK") }
            count = SqlRows.long(db, "SELECT count(*) FROM torrents").toInt()
        }
        return ok.getOrThrow()
    }

    companion object {
        /** Rows written per transaction by an import (RS-99: an import cut short resumes after the last one written). */
        const val IMPORT_CHUNK = 2_000

        /** RS-175: one filling of the pairs every so many adds, of so many older rows. */
        private const val PAIRS_EVERY = 32
        private const val PAIRS_BATCH = 5_000
        private const val DAY_MS = 86_400_000L
        private const val TRIM_BATCH = 50_000
        private const val REMOVE_BATCH = 50_000

        /** RS-69: hashes touched per transaction. */
        private const val TOUCH_BATCH = 1_000

        /** How long a second connection waits for the store's writes (ms). */
        private const val BUSY_MS = 10_000

        /** RS-99: a torrent no list brought (the only ones the index trims by itself). */
        private const val UNLISTED = "listed = 0"

        /** RS-63: the dead, then those read without any source (not dead yet): the first two passes of [trimTo]. */
        private const val DEAD_ROWS = "dead >= ${IndexQuality.DEAD_AFTER}"
        private const val EMPTY_ROWS = "dead < ${IndexQuality.DEAD_AFTER} AND scraped IS NOT NULL AND coalesce(seeds, 0) + coalesce(peers, 0) = 0"

        /**
         * Opens (or creates) the index at [file]; null when the bundled SQLite cannot load here
         * (then the index stays in memory, as before).
         */
        fun open(file: File): SqliteTorrentStore? = runCatching {
            file.parentFile?.mkdirs()
            BaseRepair.open(file) {
                val db = BaseRepair.watched(file, BundledSQLiteDriver().open(file.path))
                // A schema that cannot be made (damaged file): the connection is closed, not leaked.
                runCatching { SqliteTorrentStore(file, db) }.onFailure { runCatching { db.close() } }.getOrThrow()
            }.also { store ->
                IndexRescue.start(file, store::putBack)
                store.resumeRemovals()
            }
        }.onFailure { Journal.w("Index", "Index local non ouvert : ${it.message}") }.getOrNull()

        /** RS-61, RS-63, RS-69, RS-97: columns of the `torrents` table added after RS-64, with their type. */
        private val ADDED_COLUMNS = listOf(
            "first" to "INTEGER",
            "dead" to "INTEGER NOT NULL DEFAULT 0",
            "dead_since" to "INTEGER",
            "suspect" to "INTEGER NOT NULL DEFAULT 0",
            "published" to "INTEGER",
        )

        private fun schema(db: SQLiteConnection) {
            // journal_mode answers a row: read through a statement.
            db.prepare("PRAGMA journal_mode=WAL").use { it.step() }
            db.execSQL("PRAGMA synchronous=NORMAL")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS torrents(id INTEGER PRIMARY KEY, hash TEXT NOT NULL UNIQUE, name TEXT NOT NULL, " +
                    "size INTEGER NOT NULL, files INTEGER NOT NULL, paths TEXT NOT NULL, seen INTEGER NOT NULL, kind TEXT, " +
                    "seeds INTEGER, peers INTEGER, scraped INTEGER, ntext TEXT NOT NULL DEFAULT '')",
            )
            // Columns added later (RS-61, RS-63, RS-69): added to an index made by an earlier version.
            val have = SqlRows.columns(db, "torrents")
            ADDED_COLUMNS.forEach { (name, type) -> if (name !in have) db.execSQL("ALTER TABLE torrents ADD COLUMN $name $type") }
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_seen ON torrents(seen)")
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_scraped ON torrents(scraped)")
            // RS-63: the two first passes of [trimTo], each by age
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_dead ON torrents(seen) WHERE $DEAD_ROWS")
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_empty ON torrents(seen) WHERE $EMPTY_ROWS")
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_size ON torrents(size)")
            ListOrigins.schema(db)
            TorrentLinks.schema(db)
            // RS-99: brought by a list (a link in torrent_origins), never trimmed by the index itself; an
            // index made before knows its listed torrents by their links: the column and its filling
            // in one transaction (cut half-way, both are done again at the next opening)
            if ("listed" !in have) {
                db.execSQL("BEGIN IMMEDIATE")
                try {
                    db.execSQL("ALTER TABLE torrents ADD COLUMN listed INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE torrents SET listed = 1 WHERE id IN (SELECT torrent FROM torrent_origins)")
                    db.execSQL("COMMIT")
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    runCatching { db.execSQL("ROLLBACK") }
                    throw e
                }
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_unlisted ON torrents(seen) WHERE listed = 0")
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_listed ON torrents(listed) WHERE listed = 1")
            // RS-104: after the column listed (its index names it)
            EnrichQueue.schema(db)
            // RS-99: the two first passes of [trimTo] keep their own index, now on the torrents no list holds
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_dead_free ON torrents(seen) WHERE $DEAD_ROWS AND listed = 0")
            db.execSQL("CREATE INDEX IF NOT EXISTS torrents_empty_free ON torrents(seen) WHERE $EMPTY_ROWS AND listed = 0")
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS fts USING fts5(name, paths, content='', contentless_delete=1, prefix='2 3')")
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS tri USING fts5(name, content='', contentless_delete=1, tokenize='trigram')")
            // RS-175: after the torrents (an index made before fills it little by little)
            SqlPairs.schema(db)
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS vocab USING fts5vocab(fts, 'row')")
        }
    }
}
