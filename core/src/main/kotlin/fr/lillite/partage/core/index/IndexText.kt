package fr.lillite.partage.core.index

import fr.lillite.partage.core.SearchExpr
import fr.lillite.partage.core.lang.Translit
import fr.lillite.partage.core.normalize
import kotlin.math.ln

/**
 * Words and equivalences of the local index (RS-64, RS-66), with no storage: the SQLite store and
 * the memory store share them ([IndexSpelling] and [IndexRanking] too), and they are tested on their own.
 */
object IndexText {
    /** Accents, case and punctuation away, as everywhere in the app's search. */
    fun norm(s: String): String = normalize(s)

    /** The text a torrent is found by: its name and its file paths. */
    fun textOf(t: IndexedTorrent): String = norm(t.name + " " + t.paths.joinToString(" "))

    // ---- RS-66: equivalences ----

    /** Words written several ways in torrent names; each word of a group finds the others. */
    private val GROUPS: List<Set<String>> = listOf(
        setOf("saison", "season", "temporada", "staffel", "stagione"),
        setOf("episode", "ep", "episodio", "folge"),
        setOf("integrale", "complete", "completa", "komplett"),
        setOf("vf", "french", "truefrench", "vff", "vfq"),
        setOf("vostfr", "subfrench"),
        setOf("multi", "multilang", "multilanguage"),
        setOf("1080p", "fullhd", "fhd"),
        setOf("2160p", "4k", "uhd"),
        setOf("720p", "hd"),
        setOf("x264", "h264", "avc"),
        setOf("x265", "h265", "hevc"),
        setOf("ii", "2"), setOf("iii", "3"), setOf("iv", "4"), setOf("vi", "6"),
        setOf("vii", "7"), setOf("viii", "8"), setOf("ix", "9"),
        setOf("and", "et", "und", "y"),
        setOf("livre", "book", "ebook"),
        setOf("film", "movie"),
        setOf("serie", "series", "tv"),
        setOf("jeu", "game"),
        setOf("logiciel", "software"),
        setOf("musique", "music"),
        setOf("dessin", "cartoon"),
    )
    private val BY_WORD: Map<String, Set<String>> = buildMap { GROUPS.forEach { g -> g.forEach { w -> put(w, g) } } }
    private val SXXEYY = Regex("^s(\\d{1,2})e(\\d{1,3})$")
    private val NXMM = Regex("^(\\d{1,2})x(\\d{1,3})$")

    /** The other ways to write [word] (never [word] itself), episode numbers included (s01e02 = 1x02). */
    fun equivalents(word: String): List<String> {
        val out = LinkedHashSet<String>()
        BY_WORD[word]?.let { out += it }
        SXXEYY.find(word)?.let { m ->
            val s = m.groupValues[1].toInt()
            val e = m.groupValues[2].toInt()
            out += "${s}x%02d".format(e)
            out += "s%02de%02d".format(s, e)
        }
        NXMM.find(word)?.let { m ->
            val s = m.groupValues[1].toInt()
            val e = m.groupValues[2].toInt()
            out += "s%02de%02d".format(s, e)
        }
        out -= word
        return out.toList()
    }

    // ---- RS-64: FTS5 query from the search expression ----

    /**
     * The FTS5 MATCH text of [e]: every typed word of 2 characters or more as a prefix
     * (« matrix » finds « matrix » and « matrixx »), its equivalents as whole words; words that
     * are only punctuation (« & », « - ») are left out. RS-173: with [other], each word of the Latin
     * or the Cyrillic alphabet that has a spelling in the other is that spelling, as a whole word
     * (the store asks it after the rest, when few torrents were found). Null when FTS5 cannot say it (a search
     * that only excludes, or no word at all): the store then reads the newest torrents and checks
     * the expression on each.
     */
    fun ftsQuery(e: SearchExpr, withEquivalents: Boolean = true, other: Boolean = false): String? = when (e) {
        is SearchExpr.Term -> termQuery(e.text, withEquivalents, other)

        is SearchExpr.And -> group(e.items, " AND ", withEquivalents, other)

        is SearchExpr.Or -> group(e.items, " OR ", withEquivalents, other)

        is SearchExpr.Not -> {
            val base = e.base?.let { ftsQuery(it, withEquivalents, other) }
            val ex = ftsQuery(e.excluded, withEquivalents = false)
            when {
                base == null -> null

                // « linux NOT - »: nothing to exclude.
                ex == null -> base

                else -> "($base) NOT ($ex)"
            }
        }
    }

    /** The items that hold a word, joined; null if one of them cannot be said (or none holds a word). */
    private fun group(items: List<SearchExpr>, op: String, withEquivalents: Boolean, other: Boolean): String? {
        val worded = items.filterNot { it is SearchExpr.Term && norm(it.text).isEmpty() }
        val parts = worded.map { ftsQuery(it, withEquivalents, other) ?: return null }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(op) { "($it)" }
    }

    private fun termQuery(text: String, withEquivalents: Boolean, other: Boolean): String? {
        val words = norm(text).split(' ').filter { it.isNotEmpty() }
        return when {
            words.isEmpty() -> null

            // A quoted phrase: the words in that order.
            words.size > 1 -> "\"" + words.joinToString(" ") + "\"*"

            else -> {
                val w = words[0]
                // One letter as a prefix would read most of the index: whole word then.
                val typed = if (w.length >= 2) "\"$w\"*" else "\"$w\""
                // RS-173: in the other alphabet (Latin or Cyrillic), the word as it would be spelled there, whole
                val spelled = if (other) Translit.other(w) else null
                if (spelled != null) {
                    "\"$spelled\""
                } else {
                    (listOf(typed) + if (withEquivalents) equivalents(w).map { "\"$it\"" } else emptyList()).joinToString(" OR ")
                }
            }
        }
    }
}

/** RS-65: spelling mistakes (a word that finds nothing is tried with the closest known words). */
object IndexSpelling {
    /**
     * Edit distance where two swapped letters count as one mistake (« debain » for « debian »),
     * stopped early past [max] (returns max + 1 then).
     */
    fun distance(a: String, b: String, max: Int = 2): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var before = IntArray(b.length + 1)
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                val swapped = i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]
                if (swapped) cur[j] = minOf(cur[j], before[j - 2] + 1)
            }
            if (cur.min() > max) return max + 1
            before = prev
            prev = cur
        }
        return prev[b.length]
    }

    /**
     * Mistakes allowed for a word: none under 4 letters nor with a digit (a year, an episode, a
     * resolution are exact), 1 up to 7 letters, 2 beyond (as search engines do).
     */
    fun allowedMistakes(word: String): Int = when {
        word.length < 4 || word.any { it.isDigit() } -> 0
        word.length < 8 -> 1
        else -> 2
    }

    /**
     * The known words closest to [word] (at most [max]), most frequent first: the corrections
     * tried when a word finds nothing. [vocabulary] gives each known word with its document count.
     */
    fun corrections(word: String, vocabulary: Sequence<Pair<String, Long>>, max: Int = 3): List<String> {
        val allowed = allowedMistakes(word)
        if (allowed == 0) return emptyList()
        return vocabulary
            .filter { (w, _) -> w != word && distance(word, w, allowed) <= allowed }
            .sortedWith(compareBy<Pair<String, Long>> { distance(word, it.first, allowed) }.thenByDescending { it.second })
            .take(max).map { it.first }.toList()
    }
}

/** RS-67 and RS-70: the order of the results, and how many torrents the index keeps. */
object IndexRanking {
    /**
     * How a torrent matches: 0 every word whole in the name, 1 every word in the name, 2 found by
     * its files, 3 found by part of a word or a corrected word (always after the exact matches).
     */
    fun tier(t: IndexedTorrent, terms: List<String>): Int {
        if (terms.isEmpty()) return 0
        val n = IndexText.norm(t.name)
        val padded = " $n "
        return when {
            terms.all { padded.contains(" $it ") } -> 0
            terms.all { n.contains(it) } -> 1
            terms.all { IndexText.textOf(t).contains(it) } -> 2
            else -> 3
        }
    }

    /**
     * Score within a tier: text relevance (FTS5 bm25, lower is better, so negated), plus the
     * swarm (log of the sources: 100 sources beat 1, but not by a hundred times) and freshness
     * (a torrent seen today a little before one seen a month ago).
     */
    fun score(t: IndexedTorrent, bm25: Double, now: Long = System.currentTimeMillis()): Double {
        val days = ((now - t.seen).coerceAtLeast(0) / 86_400_000.0)
        val fresh = 1.0 / (1.0 + days / 30.0)
        return -bm25 + SOURCES_WEIGHT * ln(1.0 + t.sources) + FRESH_WEIGHT * fresh
    }

    /** RS-67: the name is exactly what was typed (accents and punctuation aside). */
    private fun exact(t: IndexedTorrent, terms: List<String>) = terms.isNotEmpty() && IndexText.norm(t.name) == terms.joinToString(" ")

    private const val SOURCES_WEIGHT = 1.5
    private const val FRESH_WEIGHT = 1.0
    private const val EXACT_BONUS = 5.0

    /**
     * Orders [found] (torrent with its bm25) as the search shows them: the healthy torrents, then the
     * dead and last the suspect (RS-61, RS-63, [IndexQuality.band]); within each, by tier and score.
     */
    fun rank(found: List<Pair<IndexedTorrent, Double>>, terms: List<String>, now: Long = System.currentTimeMillis()): List<IndexedTorrent> =
        found.map { (t, b) -> Ranked(t, IndexQuality.band(t), tier(t, terms), score(t, b, now) + if (exact(t, terms)) EXACT_BONUS else 0.0) }
            .sortedWith(compareBy<Ranked> { it.band }.thenBy { it.tier }.thenByDescending { it.score }.thenByDescending { it.t.seen })
            .map { it.t }

    /** RS-62: one page of a ranked list, the versions of one content gathered first. */
    fun page(found: List<Pair<IndexedTorrent, Double>>, terms: List<String>, limit: Int, offset: Int): List<IndexedTorrent> =
        IndexQuality.group(rank(found, terms)).drop(offset).take(limit)

    private class Ranked(val t: IndexedTorrent, val band: Int, val tier: Int, val score: Double)

    // ---- RS-70: capacity ----

    /**
     * How many torrents the index may keep: 10 % of the free space at about [bytesPerEntry] each
     * (several millions on a phone with room), never below [floor] (the old fixed limit) nor
     * above [ceiling].
     */
    fun capacity(freeBytes: Long, bytesPerEntry: Long = 1_500, floor: Int = 200_000, ceiling: Int = AUTO_CEILING): Int =
        (freeBytes.coerceAtLeast(0) / 10 / bytesPerEntry).coerceIn(floor.toLong(), ceiling.toLong()).toInt()

    /** RS-70: the most the automatic capacity reaches. */
    const val AUTO_CEILING = 5_000_000

    /**
     * RS-109: the capacity the user asked for ([wanted] torrents, beyond [AUTO_CEILING] too), held
     * to what the free space allows: the torrents kept now ([size]) plus what the room above the
     * import margin of RS-99 ([margin] bytes) still takes at [bytesPerEntry] each; never below [floor].
     */
    fun chosenCapacity(wanted: Int, size: Int, freeBytes: Long, margin: Long, bytesPerEntry: Long = ImportSpace.BYTES_PER_TORRENT, floor: Int = 200_000): Int {
        val room = (freeBytes - margin).coerceAtLeast(0) / bytesPerEntry
        return minOf(wanted.toLong(), size.toLong() + room).coerceAtLeast(floor.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
