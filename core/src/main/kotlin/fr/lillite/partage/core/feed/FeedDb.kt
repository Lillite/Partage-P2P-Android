package fr.lillite.partage.core.feed

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.sql.BaseRepair
import fr.lillite.partage.core.sql.RowRescue
import kotlinx.serialization.json.Json
import java.io.File

/**
 * PF-E7: the Flux in a SQLite base on the phone's storage, one row per item. Nothing of an item
 * stays in memory between two readings: the memory the Flux takes does not grow with it (the log
 * of [FeedLog] held every item, 701 bytes each, and the Flux is kept forever).
 *
 * - `items`: the item in JSON (the same format as the log: no field lost), its read, favourite,
 *   later and hidden states in their own columns, and a column for each value filtered or sorted
 *   on, the normalized text searched included. The row number keeps the order the items came in,
 *   which breaks the ties of every sort as the stable sort of the log did.
 * - `seen`: one row per item and source, for the filters, the counts and the masked sources.
 * - `known`: every release ever received, even purged or cleared (alerts fire once).
 * - `meta`: when the log of an earlier version was converted.
 *
 * One connection, used under the lock of this object; each batch written in one transaction (WAL):
 * a cut leaves the base as before the batch or after it, never between.
 */
// One function per operation of FeedBackend, plus the SQL that serves them.
@Suppress("TooManyFunctions")
internal class FeedDb private constructor(
    private val file: File,
    private val db: SQLiteConnection,
    private val clock: () -> Long,
) : FeedBackend {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Volatile override var version = 0L
        private set

    /** Items kept, counted here (count(*) reads the whole table, and the size is asked often). */
    private var count = 0

    init {
        schema(db)
        if (long("PRAGMA user_version") < DERIVED_VERSION) {
            refreshDerived()
            db.execSQL("PRAGMA user_version = $DERIVED_VERSION")
        }
        count = long("SELECT count(*) FROM items").toInt()
    }

    override val size: Int @Synchronized get() = count

    override val diskBytes: Long get() = sidecars(file).sumOf { it.length() }

    @Synchronized override fun get(key: String): FeedItem? =
        db.prepare("SELECT $ITEM_COLUMNS FROM items WHERE key = ?").use { s ->
            s.bindText(1, key)
            if (s.step()) item(s) else null
        }

    @Synchronized override fun all(): List<FeedItem> = items("SELECT $ITEM_COLUMNS FROM items ORDER BY id", emptyList())

    @Synchronized override fun add(incoming: List<FeedItem>): List<FeedItem> {
        if (incoming.isEmpty()) return emptyList()
        val fresh = ArrayList<FeedItem>()
        var changed = false
        transaction {
            for (it in incoming) {
                val known = rowOf(it.key)
                if (known == null) {
                    val item = it.copy(received = clock())
                    insert(item)
                    changed = true
                    if (remember(item.key)) fresh += item
                } else {
                    val merged = mergeFeedItems(known.second, it)
                    if (merged != known.second) {
                        update(known.first, merged)
                        changed = true
                    }
                }
            }
        }
        if (changed) version++
        return fresh
    }

    @Synchronized override fun change(keys: Collection<String>, f: (FeedItem) -> FeedItem) {
        var changed = false
        transaction {
            for (k in keys) {
                val (id, old) = rowOf(k) ?: continue
                val new = f(old)
                if (new != old) {
                    // the key is the item's identity: a change keeps it (as the log did, by its key)
                    update(id, new.copy(key = old.key))
                    changed = true
                }
            }
        }
        if (changed) version++
    }

    override fun markRead(keys: Collection<String>, read: Boolean) = setFlag("read", keys, read)

    override fun setHidden(keys: Collection<String>, on: Boolean) = setFlag("hidden", keys, on)

    @Synchronized private fun setFlag(column: String, keys: Collection<String>, on: Boolean) {
        if (keys.isEmpty()) return
        var changed = 0
        transaction {
            db.prepare("UPDATE items SET $column = ? WHERE key = ? AND $column != ?").use { s ->
                for (k in keys) {
                    s.reset()
                    s.bindLong(1, flag(on))
                    s.bindText(2, k)
                    s.bindLong(3, flag(on))
                    s.step()
                    changed += changes()
                }
            }
        }
        if (changed > 0) version++
    }

    @Synchronized override fun markAllRead(filter: FeedFilter, olderThan: Long, muted: Set<String>) {
        val where = Where(filter).apply {
            and("read = 0")
            if (olderThan != 0L) and("received < ?", olderThan)
            shownOnly(filter, muted)
        }
        val ids = idsOf(where, filter, ORDER_BY_ID)
        if (ids.isEmpty()) return
        transaction {
            db.prepare("UPDATE items SET read = 1 WHERE id = ?").use { s ->
                ids.forEach { id ->
                    s.reset()
                    s.bindLong(1, id)
                    s.step()
                }
            }
        }
        version++
    }

    @Synchronized override fun query(filter: FeedFilter, sort: FeedSort, limit: Int): List<FeedItem> {
        if (limit <= 0) return emptyList()
        val where = Where(filter)
        val order = orderOf(sort)
        if (FeedSearch.parse(filter.text) == null) {
            val cap = if (limit == Int.MAX_VALUE) "" else " LIMIT $limit"
            return items("SELECT $ITEM_COLUMNS FROM items${where.sql} ORDER BY $order$cap", where.args)
        }
        // the words searched: matched by the same expression as the log, in the order of the sort,
        // until [limit] are found; only those items are read
        return byIds(idsOf(where, filter, order, limit))
    }

    @Synchronized override fun unreadBySource(): Map<String, Int> {
        val out = HashMap<String, Int>()
        db.prepare(
            "SELECT s.source, count(*) FROM seen s JOIN items i ON i.id = s.item WHERE i.read = 0 AND i.hidden = 0 GROUP BY s.source",
        ).use { s -> while (s.step()) out[s.getText(0)] = s.getLong(1).toInt() }
        return out
    }

    @Synchronized override fun countUnder(prefix: String): Map<String, Int> {
        val out = HashMap<String, Int>()
        if (prefix.isEmpty()) {
            db.prepare("SELECT source, count(*) FROM seen GROUP BY source").use { s -> while (s.step()) out[s.getText(0)] = s.getLong(1).toInt() }
            return out
        }
        // a range of the index seen_source, not a LIKE: the prefix ends before its last character + 1
        db.prepare("SELECT source, count(*) FROM seen WHERE source >= ? AND source < ? GROUP BY source").use { s ->
            s.bindText(1, prefix)
            s.bindText(2, prefix.dropLast(1) + (prefix.last() + 1))
            while (s.step()) out[s.getText(0)] = s.getLong(1).toInt()
        }
        return out
    }

    @Synchronized override fun unread(muted: Set<String>): Int {
        val where = Where(FeedFilter()).apply {
            and("read = 0")
            shownOnly(FeedFilter(), muted)
        }
        return db.prepare("SELECT count(*) FROM items${where.sql}").use { s ->
            bind(s, where.args)
            s.step()
            s.getLong(0).toInt()
        }
    }

    @Synchronized override fun categories(): List<String> {
        val out = ArrayList<String>()
        db.prepare("SELECT DISTINCT category FROM items").use { s -> while (s.step()) out += s.getText(0) }
        return out.filter { it.isNotBlank() }.sorted()
    }

    @Synchronized override fun purge(retentionDays: Int): Int {
        if (retentionDays <= 0) return 0
        val limit = clock() - retentionDays * FeedStore.DAY_MS
        return delete("received < ? AND favorite = 0 AND later = 0", listOf(limit))
    }

    /** RS-177: one cut at a time (the settings and a collection may ask together), the base's lock taken batch by batch. */
    private val trimming = Any()

    // the lock of the base is taken batch by batch: cutting a large Flux down never holds its screen for long
    override fun trimSources(cap: Int): Int {
        if (cap <= 0) return 0
        synchronized(trimming) {
            // favourites and « plus tard » are not counted: the part is of the items that may leave
            val over = ArrayList<Pair<String, Long>>()
            synchronized(this) {
                db.prepare(
                    "SELECT s.source, count(*) FROM seen s JOIN items i ON i.id = s.item WHERE i.favorite = 0 AND i.later = 0 " +
                        "GROUP BY s.source HAVING count(*) > ?",
                ).use { s ->
                    s.bindLong(1, cap.toLong())
                    while (s.step()) over += s.getText(0) to s.getLong(1) - cap
                }
            }
            var gone = 0
            for ((source, extra) in over) gone += trimSource(source, extra)
            return gone
        }
    }

    /** RS-177: the [extra] oldest items of [source] that may leave, by batches read in the order of the index items_received. */
    private fun trimSource(source: String, extra: Long): Int {
        var left = extra
        var gone = 0
        while (left > 0) {
            synchronized(this) {
                val ids = ArrayList<Long>()
                db.prepare(
                    "SELECT i.id FROM items i WHERE i.favorite = 0 AND i.later = 0 " +
                        "AND EXISTS (SELECT 1 FROM seen s WHERE s.item = i.id AND s.source = ?) ORDER BY i.received, i.id LIMIT ?",
                ).use { s ->
                    s.bindText(1, source)
                    s.bindLong(2, minOf(left, TRIM_BATCH.toLong()))
                    while (s.step()) ids += s.getLong(0)
                }
                if (ids.isEmpty()) {
                    left = 0
                } else {
                    gone += dropSource(source, ids)
                    left -= ids.size
                    version++
                }
            }
        }
        return gone
    }

    /**
     * RS-177: the provenance of [source] off [ids], the items no source holds any more gone; in one
     * transaction. The item keeps its other sources, in its row as in `seen`.
     */
    private fun dropSource(source: String, ids: List<Long>): Int {
        val list = ids.joinToString(",")
        // most items have one source: those go in two statements; the others keep their row, less this source
        val shared = HashSet<Long>()
        db.prepare("SELECT DISTINCT item FROM seen WHERE item IN ($list) AND source != ?").use { s ->
            s.bindText(1, source)
            while (s.step()) shared += s.getLong(0)
        }
        val alone = ids.filterNot { it in shared }.joinToString(",")
        val rows = byIdMap(shared.toList())
        var gone = 0
        transaction {
            if (alone.isNotEmpty()) {
                db.execSQL("DELETE FROM seen WHERE item IN ($alone)")
                db.execSQL("DELETE FROM items WHERE id IN ($alone)")
                gone = changes()
            }
            for ((id, i) in rows) update(id, i.copy(seen = i.seen.filter { it.sourceId != source }))
        }
        count -= gone
        return gone
    }

    @Synchronized override fun keysPresent(keys: Collection<String>): Set<String> {
        val out = HashSet<String>()
        keys.distinct().chunked(BATCH).forEach { part ->
            db.prepare("SELECT key FROM items WHERE key IN (${part.joinToString(",") { "?" }})").use { s ->
                part.forEachIndexed { n, k -> s.bindText(n + 1, k) }
                while (s.step()) out += s.getText(0)
            }
        }
        return out
    }

    @Synchronized override fun clear(): Boolean {
        val done = BaseRepair.empty(file) {
            transaction {
                db.execSQL("DELETE FROM seen")
                db.execSQL("DELETE FROM items")
            }
        }
        if (done) count = 0
        version++
        return done
    }

    @Synchronized override fun remove(key: String): Boolean = delete("key = ?", listOf(key)) > 0

    @Synchronized override fun forgetSource(sourceId: String) {
        // every source of the item is this one (an item with no source too, as the log did)
        delete("favorite = 0 AND later = 0 AND NOT EXISTS (SELECT 1 FROM seen WHERE seen.item = items.id AND seen.source != ?)", listOf(sourceId))
    }

    @Synchronized override fun completeness(): Completeness =
        db.prepare(
            "SELECT count(*), coalesce(sum(seeders >= 0), 0), coalesce(sum(size > 0), 0), coalesce(sum(files > 0), 0), " +
                "coalesce(sum(seeders >= 0 AND size > 0 AND files > 0), 0) FROM items WHERE network = ? AND hidden = 0",
        ).use { s ->
            s.bindLong(1, FeedNetwork.TORRENT.ordinal.toLong())
            s.step()
            Completeness(s.getLong(0).toInt(), s.getLong(1).toInt(), s.getLong(2).toInt(), s.getLong(3).toInt(), s.getLong(4).toInt())
        }

    @Synchronized override fun rows(filter: FeedFilter, sort: FeedSort, muted: Set<String>, bySource: Boolean): FeedRows {
        val where = Where(filter).apply { shownOnly(filter, muted) }
        // by feed (FX-11): each feed's items together, in the chosen order within it
        val order = if (bySource) "source_key, " + orderOf(sort) else orderOf(sort)
        return Rows(placesOf(where, filter, order))
    }

    /** [idsOf] for the whole list, as numbers side by side (8 bytes each, no object per row). */
    private fun placesOf(where: Where, filter: FeedFilter, order: String): LongArray {
        val expr = FeedSearch.parse(filter.text)
        var out = LongArray(PLACES)
        var n = 0
        val columns = if (expr == null) "id" else "id, search"
        db.prepare("SELECT $columns FROM items${where.sql} ORDER BY $order").use { s ->
            bind(s, where.args)
            while (s.step()) {
                if (expr != null && !expr.matches(s.getText(1))) continue
                if (n == out.size) out = out.copyOf(out.size + out.size / 2)
                out[n++] = s.getLong(0)
            }
        }
        return out.copyOf(n)
    }

    /** The rows of a list: the row numbers of its items, in its order. */
    private inner class Rows(private val ids: LongArray) : FeedRows {
        override val size: Int get() = ids.size
        override fun key(index: Int): String = "r" + ids[index]
        override fun load(from: Int, count: Int): List<FeedItem?> {
            val part = ids.copyOfRange(from.coerceIn(0, ids.size), (from + count).coerceIn(0, ids.size)).toList()
            return synchronized(this@FeedDb) {
                val found = byIdMap(part)
                part.map { found[it] }
            }
        }
    }

    /**
     * PF-E7: [n] items after [after] (null: from the first), in the order they came ([since] null)
     * or the newest received first (received at [since] or later, ties in the order they came).
     */
    @Synchronized internal fun walk(since: Long?, after: Walked?, n: Int): List<Walked> {
        val out = ArrayList<Walked>(n)
        val sql = StringBuilder("SELECT id, received, $ITEM_COLUMNS FROM items")
        val args = ArrayList<Any>()
        if (since == null) {
            if (after != null) {
                sql.append(" WHERE id > ?")
                args += after.id
            }
            sql.append(" ORDER BY id")
        } else {
            sql.append(" WHERE received >= ?")
            args += since
            if (after != null) {
                sql.append(" AND (received < ? OR (received = ? AND id > ?))")
                args.addAll(listOf(after.received, after.received, after.id))
            }
            sql.append(" ORDER BY received DESC, id")
        }
        sql.append(" LIMIT $n")
        db.prepare(sql.toString()).use { s ->
            bind(s, args)
            while (s.step()) out += Walked(s.getLong(0), s.getLong(1), item(s, 2))
        }
        return out
    }

    /** An item read by [walk], with its place. */
    internal class Walked(val id: Long, val received: Long, val item: FeedItem)


    /**
     * [log] (and [knownLog]) merged into the base when written since it was last merged: from where
     * it was then when only lines were added, else all of it, each item of the log taking the place
     * of the same item here (the base keeps every item the log lacks). The [FALLBACK_LOG] is
     * merged whole and then deleted; the log of an earlier version is deleted [LOG_KEPT_MS] after it
     * was last merged, when nothing wrote it again.
     */
    @Synchronized private fun mergeLog(log: File, knownLog: File, name: String) {
        if (!log.exists() && !knownLog.exists()) return
        val meta = metaOf(name)
        val logChanged = changed(log, meta["size"], meta["stamp"])
        if (logChanged || changed(knownLog, meta["knownSize"], meta["knownStamp"])) {
            Converter(db, LOG_JSON, merging = true).use { it.copy(log.takeIf { logChanged }, addedFrom(log, meta), knownLog) }
            count = long("SELECT count(*) FROM items").toInt()
            version++
            // marked as merged: a log that could not be deleted is not merged again
            markLogs(db, name, log, knownLog, clock())
        }
        if (name == FALLBACK_LOG || clock() - (metaOf(name)["on"] ?: clock()) > LOG_KEPT_MS) {
            log.delete()
            knownLog.delete()
        }
    }

    /** PN-6: what still reads of a damaged base, merged into this one; not finished (no room), it is done again at the next start. */
    @Synchronized private fun takeBack() {
        BaseRepair.pending(file).forEachIndexed { n, old ->
            check(RowRescue.fits(old)) { "il manque de la place" }
            takeBack(old, first = n == 0)
        }
    }

    private fun takeBack(old: File, first: Boolean) {
        val before = count
        var whole = true
        BaseRepair.reading(old) { from ->
            Converter(db, LOG_JSON, merging = true).use { into ->
                into.batch {
                    // emptied by the user: only what was already announced is kept
                    if (!BaseRepair.wasEmptied(old)) whole = RowRescue.each(from, "items", ITEM_COLUMNS, { item(it, 1) }) { into.item(it) }
                    RowRescue.texts(from, "known", "key") { into.known(it) }
                }
            }
        }
        count = long("SELECT count(*) FROM items").toInt()
        version++
        if (!whole && BaseRepair.again(old)) return Journal.w("Flux", "Flux abîmé : ${count - before} publications reprises, une partie ne se lit pas encore")
        BaseRepair.done(file, old, keep = !BaseRepair.wasEmptied(old), last = first)
        Journal.w("Flux", "Flux abîmé réparé : ${count - before} publications reprises, $count en tout")
    }

    private fun metaOf(name: String): Map<String, Long> {
        val meta = HashMap<String, Long>()
        db.prepare("SELECT name, value FROM meta WHERE name LIKE ?").use { s ->
            s.bindText(1, "$name.%")
            while (s.step()) meta[s.getText(0).removePrefix("$name.")] = s.getLong(1)
        }
        return meta
    }

    private fun changed(f: File, size: Long?, stamp: Long?) = f.exists() && (f.length() != size || f.lastModified() != stamp)

    /** Where the lines added since the last merge start: 0 (all of it) unless the log as it was is still its start. */
    private fun addedFrom(log: File, meta: Map<String, Long>): Long {
        val was = meta["size"] ?: return 0L
        // the same size and start (a log only touched): nothing to merge
        return if (log.length() >= was && prefixHash(log, was) == meta["hash"]) was else 0L
    }

    /** The sort keys and the text searched of every item worked out again (they changed in this version). */
    private fun refreshDerived() {
        var after = 0L
        while (true) {
            val page = ArrayList<Pair<Long, FeedItem>>(BATCH)
            db.prepare("SELECT id, $ITEM_COLUMNS FROM items WHERE id > ? ORDER BY id LIMIT $BATCH").use { s ->
                s.bindLong(1, after)
                while (s.step()) page += s.getLong(0) to item(s, 1)
            }
            if (page.isEmpty()) return
            transaction { page.forEach { (id, i) -> update(id, i) } }
            after = page.last().first
        }
    }

    /**
     * PF-E7: every item, in the order they came, written as lines of the log into [log], and every
     * release ever received into [knownLog]; one snapshot of the base (read by a connection of its
     * own: the Flux keeps receiving meanwhile). False when it passes [maxBytes] (a file).
     */
    internal fun exportTo(log: File, knownLog: File, maxBytes: Long): Boolean {
        val reader = BundledSQLiteDriver().open(file.path)
        try {
            reader.execSQL("PRAGMA busy_timeout = 5000")
            reader.execSQL("BEGIN")
            val items = reader.prepare("SELECT $ITEM_COLUMNS FROM items ORDER BY id").use { s ->
                writeAtMost(log, maxBytes) { if (s.step()) LOG_OUT.encodeToString(FeedItem.serializer(), item(s)) else null }
            }
            val known = items && reader.prepare("SELECT key FROM known").use { s ->
                writeAtMost(knownLog, maxBytes) { if (s.step()) s.getText(0) else null }
            }
            reader.execSQL("COMMIT")
            return known
        } finally {
            reader.close()
        }
    }

    // -----------------------------------------------------------------------------------------
    // rows

    /** The item's row number and the item, or null. */
    private fun rowOf(key: String): Pair<Long, FeedItem>? =
        db.prepare("SELECT id, $ITEM_COLUMNS FROM items WHERE key = ?").use { s ->
            s.bindText(1, key)
            if (s.step()) s.getLong(0) to item(s, 1) else null
        }

    private fun insert(i: FeedItem) {
        db.prepare("INSERT INTO items(key, $VALUE_COLUMNS) VALUES (?, $VALUE_MARKS)").use { s ->
            s.bindText(1, i.key)
            bindValues(s, i, 2)
            s.step()
        }
        val id = long("SELECT last_insert_rowid()")
        writeSeen(id, i, replace = false)
        count++
    }

    private fun update(id: Long, i: FeedItem) {
        db.prepare("UPDATE items SET ${VALUE_NAMES.joinToString(", ") { "$it = ?" }} WHERE id = ?").use { s ->
            bindValues(s, i, 1)
            s.bindLong(VALUE_NAMES.size + 1, id)
            s.step()
        }
        writeSeen(id, i, replace = true)
    }

    private fun writeSeen(id: Long, i: FeedItem, replace: Boolean) {
        if (replace) {
            db.prepare("DELETE FROM seen WHERE item = ?").use { s ->
                s.bindLong(1, id)
                s.step()
            }
        }
        if (i.seen.isEmpty()) return
        db.prepare("INSERT OR IGNORE INTO seen(item, source) VALUES (?, ?)").use { s ->
            for (seen in i.seen) {
                s.reset()
                s.bindLong(1, id)
                s.bindText(2, seen.sourceId)
                s.step()
            }
        }
    }

    /** True when [key] was never received before (it is remembered now). */
    private fun remember(key: String): Boolean =
        db.prepare("INSERT OR IGNORE INTO known(key) VALUES (?)").use { s ->
            s.bindText(1, key)
            s.step()
            changes() > 0
        }

    private fun delete(where: String, args: List<Any>): Int {
        var gone = 0
        transaction {
            db.prepare("DELETE FROM seen WHERE item IN (SELECT id FROM items WHERE $where)").use { s ->
                bind(s, args)
                s.step()
            }
            db.prepare("DELETE FROM items WHERE $where").use { s ->
                bind(s, args)
                s.step()
            }
            gone = changes()
        }
        if (gone > 0) {
            count -= gone
            version++
        }
        return gone
    }

    private fun items(sql: String, args: List<Any>): List<FeedItem> {
        val out = ArrayList<FeedItem>()
        db.prepare(sql).use { s ->
            bind(s, args)
            while (s.step()) out += item(s)
        }
        return out
    }

    /** The items of [ids], in that order. */
    private fun byIds(ids: List<Long>): List<FeedItem> {
        val found = byIdMap(ids)
        return ids.mapNotNull { found[it] }
    }

    private fun byIdMap(ids: List<Long>): Map<Long, FeedItem> {
        if (ids.isEmpty()) return emptyMap()
        val found = HashMap<Long, FeedItem>(ids.size * 2)
        ids.chunked(BATCH).forEach { part ->
            db.prepare("SELECT id, $ITEM_COLUMNS FROM items WHERE id IN (${part.joinToString(",") { "?" }})").use { s ->
                part.forEachIndexed { n, id -> s.bindLong(n + 1, id) }
                while (s.step()) found[s.getLong(0)] = item(s, 1)
            }
        }
        return found
    }

    /** Row numbers [where] keeps, in [order], with the words of [filter] matched; the first [limit]. */
    private fun idsOf(where: Where, filter: FeedFilter, order: String, limit: Int = Int.MAX_VALUE): List<Long> {
        val expr = FeedSearch.parse(filter.text)
        val out = ArrayList<Long>()
        val cap = if (expr == null && limit != Int.MAX_VALUE) " LIMIT $limit" else ""
        // the text searched read only when words are asked
        val columns = if (expr == null) "id" else "id, search"
        db.prepare("SELECT $columns FROM items${where.sql} ORDER BY $order$cap").use { s ->
            bind(s, where.args)
            while (out.size < limit && s.step()) {
                if (expr == null || expr.matches(s.getText(1))) out += s.getLong(0)
            }
        }
        return out
    }

    /** The item read from the columns of [ITEM_COLUMNS], starting at [at]. */
    private fun item(s: SQLiteStatement, at: Int = 0): FeedItem =
        json.decodeFromString(FeedItem.serializer(), s.getText(at)).copy(
            read = s.getLong(at + 1) != 0L,
            favorite = s.getLong(at + 2) != 0L,
            later = s.getLong(at + 3) != 0L,
            hidden = s.getLong(at + 4) != 0L,
        )

    private fun bindValues(s: SQLiteStatement, i: FeedItem, from: Int) =
        bindValues(s, i, from, json.encodeToString(FeedItem.serializer(), i.copy(read = false, favorite = false, later = false, hidden = false)))

    private fun changes(): Int = long("SELECT changes()").toInt()

    private fun long(sql: String): Long = db.prepare(sql).use { s ->
        s.step()
        s.getLong(0)
    }

    // any failure, an Error too, undoes the batch before going on up
    @Suppress("TooGenericExceptionCaught")
    private inline fun transaction(block: () -> Unit) {
        db.execSQL("BEGIN IMMEDIATE")
        try {
            block()
            db.execSQL("COMMIT")
        } catch (t: Throwable) {
            runCatching { db.execSQL("ROLLBACK") }
            // what is counted here follows the base again
            count = long("SELECT count(*) FROM items").toInt()
            throw t
        }
    }

    /** The conditions of a filter that SQL answers (all but the words searched), with their values. */
    private class Where(f: FeedFilter) {
        private val parts = ArrayList<String>()
        val args = ArrayList<Any>()

        val sql: String get() = if (parts.isEmpty()) "" else " WHERE " + parts.joinToString(" AND ")

        fun and(condition: String, vararg values: Any) {
            parts += condition
            args.addAll(values)
        }

        init {
            if (!f.withHidden) and("hidden = 0")
            if (f.networks.isNotEmpty()) and("network IN (${marks(f.networks.size)})", *f.networks.map { it.ordinal.toLong() }.toTypedArray())
            if (f.sources.isNotEmpty()) {
                and("EXISTS (SELECT 1 FROM seen WHERE seen.item = items.id AND seen.source IN (${marks(f.sources.size)}))", *f.sources.toTypedArray())
            }
            if (f.categories.isNotEmpty()) and("category IN (${marks(f.categories.size)})", *f.categories.toTypedArray())
            if (f.minSize > 0) and("size >= ?", f.minSize)
            if (f.maxSize > 0) and("size BETWEEN 0 AND ?", f.maxSize)
            if (f.since > 0) and("received >= ?", f.since)
            if (f.unreadOnly) and("read = 0")
            if (f.favoritesOnly) and("favorite = 1")
            if (f.laterOnly) and("later = 1")
        }

        /** [feedShown]: an item only from [muted] sources is left out, unless sources are asked for. */
        fun shownOnly(f: FeedFilter, muted: Set<String>) {
            if (muted.isEmpty() || f.sources.isNotEmpty()) return
            // RS-148: the servers of a masked origin are masked with it
            val parts = muted.filter { it == LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.ED2K) }.map { "$it${LiveFeedConnector.SERVER_MARK}%" }
            and(
                "(NOT EXISTS (SELECT 1 FROM seen WHERE seen.item = items.id) OR " +
                    "EXISTS (SELECT 1 FROM seen WHERE seen.item = items.id AND seen.source NOT IN (${marks(muted.size)})" +
                    parts.joinToString("") { " AND seen.source NOT LIKE ?" } + "))",
                *muted.toTypedArray(),
                *parts.toTypedArray(),
            )
        }
    }

    companion object {
        /** The columns [item] reads, in this order. */
        private const val ITEM_COLUMNS = "item, read, favorite, later, hidden"

        /** The columns written from an item (all but the key and the row number), in this order. */
        private val VALUE_NAMES = listOf(
            "item", "read", "favorite", "later", "hidden", "network", "category", "size", "published", "received",
            "seeders", "peers", "files", "title_key", "source_key", "search",
        )
        private val VALUE_COLUMNS = VALUE_NAMES.joinToString(", ")
        private val VALUE_MARKS = marks(VALUE_NAMES.size)

        /** Rows read or written by one statement. */
        private const val BATCH = 500
        private const val TRIM_BATCH = 5_000

        private const val ORDER_BY_ID = "id"

        /** Room made at first for the places of a list (grown by half when full). */
        private const val PLACES = 1_024

        /** Items per transaction when the log of an earlier version is converted. */
        private const val CONVERTED_PER_TRANSACTION = 5_000

        /** The values worked out of an item (sort keys, text searched) as this version writes them; rebuilt when older. */
        private const val DERIVED_VERSION = 1

        /** Room asked for the first conversion: the base and its journal take about twice the log. */
        private const val ROOM_NEEDED = 3

        /** Next to the base: the log whose first conversion failed lately, and when. */
        private const val FAILED_SUFFIX = ".echec"

        private const val MAIN_LOG = "log"
        private const val FALLBACK_LOG = "repli"

        private val LOG_JSON = Json { ignoreUnknownKeys = true }
        private val LOG_OUT = Json { encodeDefaults = false }

        /** The log of an earlier version is kept this long after its conversion (an older version installed over it finds it). */
        private const val LOG_KEPT_MS = 7 * FeedStore.DAY_MS

        private fun marks(n: Int) = List(n) { "?" }.joinToString(",")

        private fun flag(on: Boolean) = if (on) 1L else 0L

        /** The same order as the comparators of the log, ties in the order the items came (the row number). */
        fun orderOf(sort: FeedSort): String = when (sort) {
            FeedSort.DATE -> "published DESC, received DESC, id"
            FeedSort.SIZE -> "size DESC, id"
            FeedSort.SEEDERS -> "seeders DESC, id"
            FeedSort.NAME -> "title_key, id"
            FeedSort.SOURCE -> "source_key, published DESC, id"
            FeedSort.POPULARITY -> "(CASE WHEN seeders < 0 AND peers < 0 THEN -1 ELSE max(seeders, 0) + max(peers, 0) END) DESC, seeders DESC, published DESC, id"
            FeedSort.SIZE_ASC -> "(CASE WHEN size > 0 THEN size ELSE ${Long.MAX_VALUE} END), published DESC, id"
            FeedSort.FILES -> "files DESC, published DESC, id"
        }

        /**
         * A text as a key whose order in SQLite (bytes compared one by one) is Kotlin's order of
         * strings (UTF-16 units compared one by one): its UTF-16 units, big end first.
         */
        fun textKey(s: String): ByteArray = s.toByteArray(Charsets.UTF_16BE)

        private fun bindValues(s: SQLiteStatement, i: FeedItem, from: Int, itemJson: String) {
            var n = from
            s.bindText(n++, itemJson)
            s.bindLong(n++, flag(i.read))
            s.bindLong(n++, flag(i.favorite))
            s.bindLong(n++, flag(i.later))
            s.bindLong(n++, flag(i.hidden))
            s.bindLong(n++, i.network.ordinal.toLong())
            s.bindText(n++, i.category)
            s.bindLong(n++, i.size)
            s.bindLong(n++, i.published)
            s.bindLong(n++, i.received)
            s.bindLong(n++, i.seeders.toLong())
            s.bindLong(n++, i.peers.toLong())
            s.bindLong(n++, i.files.toLong())
            s.bindBlob(n++, textKey(i.title.lowercase()))
            s.bindBlob(n++, textKey(i.firstSource.lowercase()))
            s.bindText(n, i.searchable)
        }

        private fun bind(s: SQLiteStatement, args: List<Any>) = args.forEachIndexed { n, v ->
            when (v) {
                is Long -> s.bindLong(n + 1, v)
                is Int -> s.bindLong(n + 1, v.toLong())
                else -> s.bindText(n + 1, v.toString())
            }
        }

        /** The base of [log] (`flux.db` for `flux.jsonl`). */
        fun baseOf(log: File): File = File(log.parentFile, log.nameWithoutExtension + ".db")

        private fun sidecars(base: File) = listOf(base, File(base.path + "-wal"), File(base.path + "-shm"))

        /** Where this version writes its Flux when the base cannot open (merged into it at the next start). */
        fun fallbackOf(log: File): File = File(log.parentFile, log.nameWithoutExtension + ".repli.jsonl")

        /**
         * Opens the Flux kept next to [log]. The first time, the log of an earlier version (and its
         * list of releases ever received) is converted into a new base, checked key by key, then put
         * in place. Afterwards, nothing ever replaces the base: a log written again since (an earlier
         * version installed over this one, a backup put back) and the fallback log of this version
         * are merged into it, an item of the log taking the place of the same item in the base.
         * Null when SQLite cannot open here, or when the storage has no room for the first
         * conversion: the Flux then stays in memory with a log, without loss.
         */
        fun open(log: File, clock: () -> Long): FeedDb? = runCatching {
            val base = baseOf(log)
            base.parentFile?.mkdirs()
            val knownLog = File(log.path + FeedStore.KNOWN_SUFFIX)
            val store = BaseRepair.open(base) {
                val toConvert = !base.exists() && (log.exists() || knownLog.exists())
                if (toConvert && !firstConversion(log, knownLog, base, clock())) return@runCatching null
                val db = BaseRepair.watched(base, BundledSQLiteDriver().open(base.path))
                runCatching { FeedDb(base, db, clock) }.onFailure { runCatching { db.close() } }.getOrThrow()
            }
            // a merge that fails (no room) is done again at the next start: the base serves meanwhile
            val fallback = fallbackOf(log)
            runCatching { store.mergeLog(log, knownLog, MAIN_LOG) }
            runCatching { store.mergeLog(fallback, File(fallback.path + FeedStore.KNOWN_SUFFIX), FALLBACK_LOG) }
            runCatching { store.takeBack() }.onFailure { Journal.w("Flux", "Flux abîmé pas encore repris : ${it.message}") }
            store
        }.onFailure { Journal.w("Flux", "Base du Flux non ouverte : ${it.message}") }.getOrNull()

        /**
         * The first conversion, unless it failed lately on this same log (no room): tried again
         * once the log changes, or the next day.
         */
        private fun firstConversion(log: File, knownLog: File, base: File, now: Long): Boolean {
            val failed = File(base.path + FAILED_SUFFIX)
            val mark = "${log.length()}:${log.lastModified()}"
            val last = runCatching { failed.readText().split(' ') }.getOrNull()?.takeIf { it.size == 2 && it[0] == mark }
            if (last != null && !Due.passed(last[1].toLongOrNull() ?: 0L, FeedStore.DAY_MS, now)) return false
            val done = runCatching { convert(log, knownLog, base, now) }.getOrDefault(false)
            if (done) failed.delete() else runCatching { failed.writeTextAtomically("$mark $now", sync = false) }
            return done
        }

        /**
         * The log converted into a new base, line by line (the last line of a key wins, the item keeps
         * the place of its first line, as the log read it), then checked and put in place. False when
         * the storage has no room for it, or the conversion fails: nothing changed then, and nothing
         * of the new base is left behind.
         */
        private fun convert(log: File, knownLog: File, base: File, now: Long): Boolean {
            val dir = base.parentFile ?: return false
            if (dir.usableSpace < ROOM_NEEDED * (log.length() + knownLog.length())) return false
            val tmp = File(base.path + ".tmp")
            sidecars(tmp).forEach { it.delete() }
            var moved = false
            try {
                val db = BundledSQLiteDriver().open(tmp.path)
                val complete = try {
                    schema(db)
                    db.execSQL("PRAGMA user_version = $DERIVED_VERSION")
                    Converter(db, LOG_JSON, merging = false).use { it.copy(log, 0L, knownLog) }
                    markLogs(db, MAIN_LOG, log, knownLog, now)
                    // checked: every key of the log is in the base
                    val all = !log.exists() || everyKeyIn(log, db)
                    if (all) db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { it.step() }
                    all
                } finally {
                    db.close()
                }
                if (!complete || File(tmp.path + "-wal").length() > 0) return false
                // a journal left by an earlier base must never be read with this one
                sidecars(base).drop(1).forEach { it.delete() }
                moved = tmp.renameTo(base)
                return moved
            } finally {
                // a base not put in place never stays: the storage it takes is given back
                if (moved) sidecars(tmp).drop(1).forEach { it.delete() } else sidecars(tmp).forEach { it.delete() }
            }
        }

        /** The size and time of [log] and [knownLog] as merged, and a check of the log as it was. */
        private fun markLogs(db: SQLiteConnection, name: String, log: File, knownLog: File, now: Long) {
            val values = listOf(
                "$name.size" to log.length(), "$name.stamp" to log.lastModified(), "$name.hash" to prefixHash(log, log.length()),
                "$name.knownSize" to knownLog.length(), "$name.knownStamp" to knownLog.lastModified(), "$name.on" to now,
            )
            db.prepare("INSERT OR REPLACE INTO meta(name, value) VALUES ${values.joinToString(", ") { "(?, ?)" }}").use { s ->
                values.forEachIndexed { n, (k, v) ->
                    s.bindText(2 * n + 1, k)
                    s.bindLong(2 * n + 2, v)
                }
                s.step()
            }
        }

        /** The lines [next] gives (null: no more) written into [file]; false as soon as they pass [maxBytes]. */
        private inline fun writeAtMost(file: File, maxBytes: Long, next: () -> String?): Boolean {
            var bytes = 0L
            var fits = true
            file.parentFile?.mkdirs()
            file.bufferedWriter().use { w ->
                var line = next()
                while (line != null && fits) {
                    bytes += line.toByteArray().size + 1
                    fits = bytes <= maxBytes
                    if (fits) {
                        w.write(line)
                        w.write("\n")
                        line = next()
                    }
                }
            }
            return fits
        }

        /** A check of the first [bytes] of [file] (the first 8 bytes of their SHA-256); 0 when none. */
        private fun prefixHash(file: File, bytes: Long): Long {
            if (!file.exists() || bytes <= 0) return 0L
            val md = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val chunk = ByteArray(1 shl 16)
                var left = bytes
                while (left > 0) {
                    val n = input.read(chunk, 0, minOf(chunk.size.toLong(), left).toInt())
                    if (n < 0) return 0L
                    md.update(chunk, 0, n)
                    left -= n
                }
            }
            return java.nio.ByteBuffer.wrap(md.digest()).long
        }

        /**
         * The statements of a conversion, kept for the whole log. Writes the lines of a log into a base. Into a new base ([merging] false) the last line of a
         * key wins, as when the log is read. Into a base that holds items already ([merging] true),
         * a line is merged with the item there, nothing of either lost: the sources and details of
         * both ([mergeFeedItems]), read, favourite, later or masked when either says so, and the
         * first time it was received.
         */
        private class Converter(private val db: SQLiteConnection, private val json: Json, private val merging: Boolean) : AutoCloseable {
            private val upsert = db.prepare(
                "INSERT INTO items(key, $VALUE_COLUMNS) VALUES (?, $VALUE_MARKS) ON CONFLICT(key) DO UPDATE SET " +
                    VALUE_NAMES.joinToString(", ") { "$it = excluded.$it" },
            )
            private val idOf = db.prepare("SELECT id FROM items WHERE key = ?")
            private val current = db.prepare("SELECT $ITEM_COLUMNS FROM items WHERE key = ?")
            private val dropSeen = db.prepare("DELETE FROM seen WHERE item = ?")
            private val addSeen = db.prepare("INSERT OR IGNORE INTO seen(item, source) VALUES (?, ?)")
            private val addKnown = db.prepare("INSERT OR IGNORE INTO known(key) VALUES (?)")
            private var inBatch = 0

            /**
             * Each line of the log from byte [from] (the start of a line), then each known key,
             * [CONVERTED_PER_TRANSACTION] by transaction.
             */
            fun copy(log: File?, from: Long, knownLog: File) = batch {
                lines(log, from)
                if (knownLog.exists()) knownLog.forEachLine { if (it.isNotBlank()) known(it) }
            }

            // any failure, an Error too, undoes the batch before going on up
            @Suppress("TooGenericExceptionCaught")
            fun batch(block: () -> Unit) {
                db.execSQL("BEGIN IMMEDIATE")
                try {
                    block()
                    db.execSQL("COMMIT")
                } catch (t: Throwable) {
                    // the batch under way undone; the batches before stay (merging them again changes nothing)
                    runCatching { db.execSQL("ROLLBACK") }
                    throw t
                }
            }

            private fun lines(log: File?, from: Long) {
                if (log != null && log.exists()) {
                    val input = log.inputStream()
                    var skipped = 0L
                    while (skipped < from) {
                        val n = input.skip(from - skipped)
                        if (n <= 0) break
                        skipped += n
                    }
                    input.bufferedReader().useLines { lines ->
                        lines.filter { it.isNotBlank() }.forEach { line ->
                            runCatching { json.decodeFromString(FeedItem.serializer(), line) }.getOrNull()?.let { item(it) }
                        }
                    }
                }
            }

            fun item(line: FeedItem) {
                // a log of an earlier version, a backup put back: the protection filter holds here too
                if (fr.lillite.partage.core.Classifier.isBanned(line.title)) return
                val i = if (merging) withCurrent(line) else line
                upsert.reset()
                upsert.bindText(1, i.key)
                val stored = i.copy(read = false, favorite = false, later = false, hidden = false)
                bindValues(upsert, i, 2, json.encodeToString(FeedItem.serializer(), stored))
                upsert.step()
                idOf.reset()
                idOf.bindText(1, i.key)
                idOf.step()
                val id = idOf.getLong(0)
                dropSeen.reset()
                dropSeen.bindLong(1, id)
                dropSeen.step()
                i.seen.forEach { s ->
                    addSeen.reset()
                    addSeen.bindLong(1, id)
                    addSeen.bindText(2, s.sourceId)
                    addSeen.step()
                }
                known(i.key)
                if (++inBatch == CONVERTED_PER_TRANSACTION) {
                    db.execSQL("COMMIT")
                    db.execSQL("BEGIN IMMEDIATE")
                    inBatch = 0
                }
            }

            private fun withCurrent(line: FeedItem): FeedItem {
                current.reset()
                current.bindText(1, line.key)
                if (!current.step()) return line
                val here = json.decodeFromString(FeedItem.serializer(), current.getText(0))
                val read = current.getLong(1) != 0L
                val favorite = current.getLong(2) != 0L
                val later = current.getLong(3) != 0L
                val hidden = current.getLong(4) != 0L
                return mergeFeedItems(here, line).copy(
                    read = read || line.read,
                    favorite = favorite || line.favorite,
                    later = later || line.later,
                    hidden = hidden || line.hidden,
                    received = minOf(here.received, line.received),
                )
            }

            fun known(key: String) {
                addKnown.reset()
                addKnown.bindText(1, key)
                addKnown.step()
            }

            override fun close() = listOf(upsert, idOf, current, dropSeen, addSeen, addKnown).forEach { it.close() }
        }

        private fun everyKeyIn(log: File, db: SQLiteConnection): Boolean =
            db.prepare("SELECT 1 FROM items WHERE key = ?").use { s ->
                log.bufferedReader().useLines { lines ->
                    lines.all { line ->
                        if (line.isBlank()) return@all true
                        val i = runCatching { LOG_JSON.decodeFromString(FeedItem.serializer(), line) }.getOrNull() ?: return@all true
                        // left out by the protection filter on purpose (Converter.item)
                        if (fr.lillite.partage.core.Classifier.isBanned(i.title)) return@all true
                        s.reset()
                        s.bindText(1, i.key)
                        s.step()
                    }
                }
            }

        private fun schema(db: SQLiteConnection) {
            db.prepare("PRAGMA journal_mode=WAL").use { it.step() }
            db.execSQL("PRAGMA synchronous=NORMAL")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS items(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT NOT NULL UNIQUE, item TEXT NOT NULL, " +
                    "read INTEGER NOT NULL, favorite INTEGER NOT NULL, later INTEGER NOT NULL, hidden INTEGER NOT NULL, " +
                    "network INTEGER NOT NULL, category TEXT NOT NULL, size INTEGER NOT NULL, published INTEGER NOT NULL, " +
                    "received INTEGER NOT NULL, seeders INTEGER NOT NULL, peers INTEGER NOT NULL, files INTEGER NOT NULL, " +
                    "title_key BLOB NOT NULL, source_key BLOB NOT NULL, search TEXT NOT NULL)",
            )
            db.execSQL("CREATE TABLE IF NOT EXISTS seen(item INTEGER NOT NULL, source TEXT NOT NULL, PRIMARY KEY(item, source)) WITHOUT ROWID")
            db.execSQL("CREATE INDEX IF NOT EXISTS seen_source ON seen(source, item)")
            db.execSQL("CREATE TABLE IF NOT EXISTS known(key TEXT PRIMARY KEY) WITHOUT ROWID")
            db.execSQL("CREATE TABLE IF NOT EXISTS meta(name TEXT PRIMARY KEY, value INTEGER) WITHOUT ROWID")
            // the list opens on the newest: its order read from an index, the first page at once
            db.execSQL("CREATE INDEX IF NOT EXISTS items_date ON items(published DESC, received DESC, id)")
            // the newest received first (the enrichment, the rules), and the unread counted from an index
            db.execSQL("CREATE INDEX IF NOT EXISTS items_received ON items(received DESC, id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS items_unread ON items(network) WHERE read = 0 AND hidden = 0")
            db.execSQL("PRAGMA busy_timeout = 5000")
        }
    }
}
