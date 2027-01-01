package fr.lillite.partage.core.index

import fr.lillite.partage.core.Links
import java.io.Writer

/**
 * RS-143: the public part of the eMule index written as ed2k links, one a line, after a few lines of
 * comment: a file that eMule and aMule (once uncompressed) and the eMule catalogue of this app
 * (RS-105) read. Name, size and hash only: never a source address (the harvest keeps none), never a
 * file the user's own searches brought ([Ed2kStore.publicPage] leaves them out), nor one whose name
 * holds a word of [personal] (the words the harvest took from the user's searches: such files would
 * tell what the user looks for).
 */
object Ed2kIndexExport {
    /** Files read from the base at a time. */
    const val PAGE = 2_000

    private val CONTROL = Regex("\\p{Cntrl}")
    private val WORD = Regex("[^\\p{L}\\p{N}]+")

    /** Whether [name] holds one of the [personal] words (lowered, accent-free): such a file never goes out. */
    fun isPersonal(name: String, personal: Set<String>): Boolean =
        personal.isNotEmpty() && Ed2kStore.normOf(name).split(WORD).any { it in personal }

    /**
     * Every file of [page] (the files after a row id) written to [out]; [between] after each page
     * (progress, a stop); the count written.
     */
    fun write(
        out: Writer,
        date: String,
        page: (Long) -> List<Pair<Long, Ed2kStoredFile>>,
        personal: Set<String> = emptySet(),
        between: (Int) -> Unit = {},
    ): Int {
        out.write("# Partage P2P: public eMule index of $date (files seen by the harvest of the servers and of Kad)\n")
        out.write("# ed2k links, one a line: name, size and hash only, no source address.\n")
        var after = 0L
        var count = 0
        while (true) {
            val rows = page(after)
            if (rows.isEmpty()) break
            for ((id, f) in rows) {
                after = id
                if (isPersonal(f.name, personal)) continue
                // encoded as eMule writes it: no name can break the line, nor lose a « % » on the way back
                out.write(Links.ed2kLink(f.name.replace(CONTROL, " "), f.size, f.md4, null, emptyList(), emptyList()))
                out.write("\n")
                count++
            }
            between(count)
        }
        out.flush()
        return count
    }
}
