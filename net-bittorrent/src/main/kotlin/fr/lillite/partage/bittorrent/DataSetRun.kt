package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.DataSetArchive
import fr.lillite.partage.core.index.DataSetFormats
import fr.lillite.partage.core.index.IndexImport
import fr.lillite.partage.core.index.IndexedTorrent
import java.io.File
import java.io.InputStream

/**
 * RS-94, RS-95: one import of a data set by [TorrentEngine.importDataSet]. The text lists met in the
 * archive are read in one pass by [rows]; its SQLite bases wait in numbered scratch files beside
 * [scratch] ([bases]) to be read after. What could not be read is counted in [tally] and [unknown].
 */
internal class DataSetRun(private val scratch: File) {
    val tally = DataSetFormats.Tally()
    val bases = ArrayList<File>()
    var unknown = 0
        private set
    private var plain = 0

    // DhtIndex.importAll swallows what its sequence throws: a refused layer (zstd, 7z) is kept here to be told.
    private var refused: DataSetArchive.Unsupported? = null

    fun rows(input: InputStream): Sequence<IndexedTorrent> = sequence {
        val entries = DataSetArchive.entries(input).iterator()
        var e = next(entries)
        while (e != null) {
            yieldAll(rowsOf(e))
            e = next(entries)
        }
    }

    private fun next(entries: Iterator<DataSetArchive.Entry>): DataSetArchive.Entry? = try {
        if (entries.hasNext()) entries.next() else null
    } catch (u: DataSetArchive.Unsupported) {
        refused = u
        unknown++
        null
    }

    private fun rowsOf(e: DataSetArchive.Entry): Sequence<IndexedTorrent> {
        val head = e.head()
        val old = IndexImport.detect(head)
        val kind = if (old == null) DataSetFormats.detect(head) else null
        return when {
            old == IndexImport.Format.MAGNETICO -> emptySequence<IndexedTorrent>().also { keepBase(e) }
            old == IndexImport.Format.CSV -> IndexImport.csv(e.input).also { plain++ }
            kind != null -> DataSetFormats.read(kind, e.input, tally = tally).also { plain++ }
            else -> emptySequence<IndexedTorrent>().also { unknown++ }
        }
    }

    private fun keepBase(e: DataSetArchive.Entry) {
        val f = if (bases.isEmpty()) scratch else File(scratch.path + "." + bases.size)
        f.parentFile?.mkdirs()
        f.outputStream().use { e.input.copyTo(it) }
        bases += f
    }

    /** Fails when nothing of the file could be read, with the reason of a refused layer if there was one. */
    fun requireSomethingRead() {
        if (plain > 0 || bases.isNotEmpty()) return
        refused?.let { throw it }
        error("Format inconnu : un CSV (torrents-csv, bitmagnet, The Pirate Bay), une base magnetico, des liens magnet, des .torrent, du JSON, un RSS d'Academic Torrents ou une sauvegarde PostgreSQL est attendu")
    }
}
