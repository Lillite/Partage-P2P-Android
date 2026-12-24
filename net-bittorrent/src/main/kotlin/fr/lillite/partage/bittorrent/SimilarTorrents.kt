package fr.lillite.partage.bittorrent

import java.text.Normalizer

/**
 * LF-8: torrents like a given one, from the list, the history, the DHT index and recent search
 * results. Three levels, the surest first; each answer says why it is there.
 */
object SimilarTorrents {
    enum class Why { SAME_CONTENT, SAME_FILES, SAME_NAME }

    /** What is known of a torrent; files may be unknown (a search result, a magnet). */
    data class Facts(
        val id: String,
        val name: String,
        val v1Hash: String? = null,
        val v2Hash: String? = null,
        /** (path, size) of each real file, pad files left out. */
        val files: List<Pair<String, Long>> = emptyList(),
        /** BEP 52 « pieces root » of each file (hex), when known. */
        val fileRoots: Set<String> = emptySet(),
        val size: Long = 0,
        /** Where it was found: list, history, DHT, search. */
        val where: String = "",
    )

    data class Match(val facts: Facts, val why: Why, val sharedFiles: Int)

    /** Files smaller than this (texts, covers) never make two torrents « the same files ». */
    const val MIN_FILE = 1L shl 20

    fun find(target: Facts, candidates: List<Facts>, max: Int = 100): List<Match> {
        val mine = big(target)
        val myName = normalName(target.name)
        val seen = HashSet<String>()
        return candidates.asSequence()
            .filter { it.id != target.id && !same(it, target) }
            .filter { seen.add(it.v1Hash ?: it.v2Hash ?: it.id) }
            .mapNotNull { c -> match(target, mine, myName, c) }
            .sortedWith(compareBy<Match>({ it.why.ordinal }, { -it.sharedFiles }, { it.facts.name }))
            .take(max).toList()
    }

    private fun same(a: Facts, b: Facts) =
        (a.v1Hash != null && a.v1Hash.equals(b.v1Hash, true)) || (a.v2Hash != null && a.v2Hash.equals(b.v2Hash, true))

    private fun match(target: Facts, mine: Map<Long, List<String>>, myName: String, c: Facts): Match? {
        // BEP 52: one equal file root proves one equal file, whatever the names
        val roots = target.fileRoots.intersect(c.fileRoots).size
        if (roots > 0) return Match(c, Why.SAME_CONTENT, roots)
        val theirs = big(c)
        if (mine.isNotEmpty() && theirs.isNotEmpty()) {
            var shared = 0
            for ((size, names) in theirs) {
                val m = mine[size] ?: continue
                // same size and a close name; a lone big file of the same size counts too
                if (names.any { n -> m.any { closeName(it, n) } } || (theirs.size == 1 && mine.size == 1)) shared += minOf(names.size, m.size)
            }
            val smaller = minOf(mine.values.sumOf { it.size }, theirs.values.sumOf { it.size })
            if (shared > 0 && shared * 2 >= smaller) return Match(c, Why.SAME_FILES, shared)
        }
        if (myName.length >= 4 && normalName(c.name) == myName) return Match(c, Why.SAME_NAME, 0)
        return null
    }

    private fun big(f: Facts): Map<Long, List<String>> =
        f.files.filter { it.second >= MIN_FILE }.groupBy({ it.second }, { normalName(it.first.substringAfterLast('/').substringBeforeLast('.')) })

    private fun closeName(a: String, b: String) = a == b || (a.length >= 6 && b.length >= 6 && (a.contains(b) || b.contains(a)))

    /** « The.Movie.2019.1080p-GRP » and « the movie 2019 1080p grp » give the same words. */
    fun normalName(s: String): String {
        val plain = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return plain.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }
}

/** LF-8: where a similar torrent was found ([SimilarTorrents.Facts.where]). */
const val SIMILAR_LIST = "list"
const val SIMILAR_HISTORY = "history"
const val SIMILAR_DHT = "dht"
