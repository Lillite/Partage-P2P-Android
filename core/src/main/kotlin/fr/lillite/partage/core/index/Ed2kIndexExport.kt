package fr.lillite.partage.core.index

import fr.lillite.partage.core.Links
import java.io.Writer

/**
 * RS-143: the public part of the eMule index written as ed2k links, one a line, after a few lines of
 * comment: a file that eMule, aMule and the eMule catalogue of this app (RS-105) all read. Name, size
 * and hash only: never a source address (the harvest keeps none), never a file the user's own
 * searches brought ([Ed2kStore.publicPage] leaves them out).
 */
object Ed2kIndexExport {
    /** Files read from the base at a time. */
    const val PAGE = 2_000

    /** Every file of [page] (the files after a row id) written to [out]; [between] after each page (progress, a stop); the count. */
    fun write(
        out: Writer,
        date: String,
        page: (Long) -> List<Pair<Long, Ed2kStoredFile>>,
        between: (Int) -> Unit = {},
    ): Int {
        out.write("# Partage P2P : index eMule public du $date (fichiers vus par la moisson des serveurs et de Kad)\n")
        out.write("# Liens ed2k, un par ligne : nom, taille et empreinte seulement, aucune adresse de source.\n")
        var after = 0L
        var count = 0
        while (true) {
            val rows = page(after)
            if (rows.isEmpty()) break
            for ((id, f) in rows) {
                out.write(Links.ed2kLink(Links.safeName(f.name), f.size, f.md4))
                out.write("\n")
                after = id
                count++
            }
            between(count)
        }
        out.flush()
        return count
    }
}
