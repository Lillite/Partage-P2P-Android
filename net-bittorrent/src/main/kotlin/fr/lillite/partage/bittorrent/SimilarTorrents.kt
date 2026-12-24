package fr.lillite.partage.bittorrent

import java.text.Normalizer

/**
 * LF-8: torrents like a given one, from the list, the history, the DHT index and recent search
 * results. Three levels, the surest first; each answer says why it is there.
 */
object SimilarTorrents {
    /**
     * The surest first. [ANNOUNCED_CONTENT] (LF-17): another user said in the DHT Vuze that the
     * torrent holds a file with one of our file roots; a claim, checked only once it is added.
     */
    enum class Why { SAME_CONTENT, ANNOUNCED_CONTENT, SAME_FILES, SAME_NAME }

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
        /** LF-17: [fileRoots] were said by someone else, not read from the torrent itself. */
        val claimed: Boolean = false,
    )

    /**
     * [stars] and [reviews] (LF-17): the LF-13 reviews of that torrent, filled in after the search
     * by [withReviews]; null stars = no review read (yet).
     */
    data class Match(val facts: Facts, val why: Why, val sharedFiles: Int, val stars: Double? = null, val reviews: Int = 0)

    /** LF-17: [matches] with the average stars and the number of reviews of each, by its v1 hash. */
    fun withReviews(matches: List<Match>, reviews: Map<String, List<Int>>): List<Match> = matches.map { m ->
        val s = m.facts.v1Hash?.lowercase()?.let { reviews[it] }.orEmpty()
        if (s.isEmpty()) m else m.copy(stars = s.average(), reviews = s.size)
    }

    /** Files smaller than this (texts, covers) never make two torrents « the same files ». */
    const val MIN_FILE = 1L shl 20

    fun find(target: Facts, candidates: List<Facts>, max: Int = 100): List<Match> {
        val mine = big(target)
        val myName = normalName(target.name)
        // one line per torrent: the surest reason wins, the first place it was found on a tie
        val best = LinkedHashMap<String, Match>()
        candidates.asSequence()
            .filter { it.id != target.id && !same(it, target) }
            .mapNotNull { c -> match(target, mine, myName, c) }
            .forEach { m ->
                val key = (m.facts.v1Hash ?: m.facts.v2Hash ?: m.facts.id).lowercase()
                val had = best[key]
                best[key] = merged(had, m)
            }
        return best.values.asSequence()
            .sortedWith(compareBy<Match>({ it.why.ordinal }, { -it.sharedFiles }, { it.facts.name }))
            .take(max).toList()
    }

    private fun same(a: Facts, b: Facts) =
        (a.v1Hash != null && a.v1Hash.equals(b.v1Hash, true)) || (a.v2Hash != null && a.v2Hash.equals(b.v2Hash, true))

    private fun match(target: Facts, mine: Map<Long, List<String>>, myName: String, c: Facts): Match? {
        byRoots(target, c)?.let { return it }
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

    /**
     * The line kept for one torrent found twice. A torrent of the list or the history keeps its line
     * (its .torrent, its trackers), whatever came first, with the surer reason; a line said by others
     * never replaces it, and a claim about a torrent whose own roots are known is not believed.
     */
    private fun merged(had: Match?, m: Match): Match {
        if (had == null) return m
        val mine = { x: Match -> x.facts.where == SIMILAR_LIST || x.facts.where == SIMILAR_HISTORY }
        val (keep, other) = when {
            mine(had) -> had to m
            mine(m) -> m to had
            else -> return if (m.why.ordinal < had.why.ordinal) m else had
        }
        val believed = !(other.facts.claimed && keep.facts.fileRoots.isNotEmpty())
        return if (believed && other.why.ordinal < keep.why.ordinal) keep.copy(why = other.why, sharedFiles = other.sharedFiles) else keep
    }

    /** BEP 52: one equal file root proves one equal file, whatever the names; said by others (LF-17), it is announced only. */
    private fun byRoots(target: Facts, c: Facts): Match? {
        val roots = target.fileRoots.intersect(c.fileRoots).size
        return if (roots == 0) null else Match(c, if (c.claimed) Why.ANNOUNCED_CONTENT else Why.SAME_CONTENT, roots)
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

/** LF-17: said in the DHT Vuze by another Partage P2P user (file roots). */
const val SIMILAR_VUZE = "vuze"
