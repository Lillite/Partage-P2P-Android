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
internal class DataSetRun(
    private val scratch: File,
    /** RS-99: a base is copied only if it leaves this room free, and its copy stops short of it. */
    private val space: fr.lillite.partage.core.index.ImportSpace? = null,
) {
    val tally = DataSetFormats.Tally()
    val bases = ArrayList<File>()
    var unknown = 0
        private set
    private var plain = 0

    // DhtIndex.importAll swallows what its sequence throws: a refused file and a failure are kept here to be told.
    private var refused: DataSetArchive.Unsupported? = null
    private var failure: Exception? = null
    private var refusedFile: DataSetFormats.Refused? = null

    fun rows(input: InputStream): Sequence<IndexedTorrent> = sequence {
        try {
            for (e in DataSetArchive.entries(input)) {
                val r = e.refused
                // yield one by one, not yieldAll: yieldAll lets the reader's errors out past this try
                if (r == null) {
                    var given = 0
                    try {
                        for (t in rowsOf(e)) {
                            given++
                            yield(t)
                        }
                    } catch (x: DataSetFormats.Refused) {
                        // RS-107: this file is refused, the next ones of the archive are read; read for nothing, it is no read file
                        refusedFile = refusedFile ?: x
                        if (given == 0) plain--
                        unknown++
                    }
                } else {
                    refused = refused ?: r
                    unknown++
                }
            }
        } catch (u: DataSetArchive.Unsupported) {
            refused = u
            unknown++
        } catch (@Suppress("TooGenericExceptionCaught") x: Exception) {
            // a broken archive, a truncated download, a full disk: the user must see it, not « 0 torrents »
            failure = x
        }
    }

    private fun rowsOf(e: DataSetArchive.Entry): Sequence<IndexedTorrent> {
        val head = e.head()
        val old = IndexImport.detect(head)
        val kind = if (old == null) DataSetFormats.detect(head) else null
        return when {
            old == IndexImport.Format.MAGNETICO -> emptySequence<IndexedTorrent>().also { keepBase(e) }
            old == IndexImport.Format.CSV -> IndexImport.csv(e.input, tally = tally).also { plain++ }
            kind != null -> DataSetFormats.read(kind, e.input, tally = tally).also { plain++ }
            else -> emptySequence<IndexedTorrent>().also { unknown++ }
        }
    }

    private fun keepBase(e: DataSetArchive.Entry) {
        val f = if (bases.isEmpty()) scratch else File(scratch.path + "." + bases.size)
        // listed before the copy: a copy that fails half-way is deleted too
        bases += f
        f.parentFile?.mkdirs()
        f.outputStream().use { out ->
            val buffer = ByteArray(COPY_BUFFER)
            // looked at before the first bytes, then every SPACE_EVERY
            var unchecked = SPACE_EVERY
            while (true) {
                val n = e.input.read(buffer)
                if (n < 0) break
                // RS-99: a base read from a stream must be copied (SQLite reads a file); never past the floor
                if (unchecked >= SPACE_EVERY) {
                    unchecked = 0
                    if (space?.short() == true) {
                        throw IllegalStateException("Place insuffisante pour copier la base ${e.path} : libérez de la place puis relancez, l'import reprendra.")
                    }
                }
                out.write(buffer, 0, n)
                unchecked += n
            }
        }
    }

    /**
     * Fails when reading stopped on an error ([added] torrents are in the index already), or when
     * nothing of the file could be read, with the reason of a refused file if there was one.
     */
    fun requireSomethingRead(added: Int) {
        failure?.let { throw IllegalStateException("Import interrompu après $added torrents ajoutés : ${it.message ?: it.javaClass.simpleName}", it) }
        if (plain > 0 || bases.isNotEmpty()) return
        (refusedFile ?: refused)?.let { throw it }
        error("Format inconnu : un CSV (torrents-csv, bitmagnet, The Pirate Bay), une base magnetico, des liens magnet, des .torrent, du JSON, un RSS d'Academic Torrents, une sauvegarde PostgreSQL ou une sauvegarde rats-search (.ratsdb) est attendu")
    }

    private companion object {
        const val COPY_BUFFER = 1 shl 16

        /** RS-99: bytes copied between two looks at the free space. */
        const val SPACE_EVERY = 64L shl 20
    }
}
