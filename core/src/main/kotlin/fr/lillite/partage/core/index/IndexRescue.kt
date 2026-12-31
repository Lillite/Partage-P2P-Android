package fr.lillite.partage.core.index

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.sql.BaseRepair
import fr.lillite.partage.core.sql.RowRescue
import fr.lillite.partage.core.sql.SqliteErrors
import java.io.File
import kotlin.concurrent.thread

/**
 * PN-6: the torrents that still read in a damaged index go into the new one, on a thread of their
 * own (an index may hold a million of them: the app does not wait). Stopped, or without room, it
 * starts again at the next opening; a torrent already there is left as it is. The damaged base is
 * then deleted: it is large, and what is missing is found again on the networks (it is kept when the
 * storage refused to give a part of it).
 */
internal object IndexRescue {
    private const val CHUNK = 500

    /** The columns added since the first index, and what stands for one that is absent. */
    private val ABSENT = mapOf("first" to "NULL", "dead" to "0", "dead_since" to "NULL", "published" to "NULL")

    /** [put] writes a part into the new index, unless its base [IndexRescue] reads is gone (the user emptied the index). */
    fun start(file: File, put: (File, List<IndexedTorrent>) -> Int) {
        val all = BaseRepair.pending(file)
        if (all.isEmpty()) return
        thread(isDaemon = true, name = "index-reprise") {
            runCatching {
                all.forEach { old ->
                    check(RowRescue.fits(old)) { "il manque de la place" }
                    takeBack(file, old, first = old == all.first(), put)
                }
            }.onFailure { Journal.w("Index", "Index abîmé pas encore repris : ${it.message}") }
        }
    }

    private fun takeBack(file: File, old: File, first: Boolean, put: (File, List<IndexedTorrent>) -> Int) {
        // emptied by the user: nothing of it comes back
        if (BaseRepair.wasEmptied(old)) return BaseRepair.done(file, old, keep = false, last = first)
        var kept = 0
        var whole = true
        val chunk = ArrayList<IndexedTorrent>(CHUNK)
        fun flush() {
            kept += put(old, chunk)
            chunk.clear()
        }
        BaseRepair.reading(old) { db ->
            val have = runCatching { SqlRows.columns(db, "torrents") }.getOrElse { if (SqliteErrors.isDamage(it)) emptySet() else throw it }
            val columns = SqlRows.COLUMNS.split(", ").joinToString(", ") { if (it !in have && it in ABSENT) ABSENT.getValue(it) else it }
            whole = RowRescue.each(db, "torrents", columns, { SqlRows.row(it, 1) }) {
                chunk += it
                if (chunk.size == CHUNK) flush()
            }
        }
        flush()
        if (!whole && BaseRepair.again(old)) return Journal.w("Index", "Index abîmé : $kept torrents repris, une partie ne se lit pas encore")
        BaseRepair.done(file, old, keep = !whole, last = first)
        Journal.w("Index", "Index abîmé réparé : $kept torrents repris")
    }
}
