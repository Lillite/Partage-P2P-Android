package fr.lillite.partage.core.index

import androidx.sqlite.SQLiteConnection
import fr.lillite.partage.core.lang.Scripts

/**
 * RS-64 to RS-68: one search in the SQLite index (called under the store's lock). FTS5 with the
 * equivalences first; then part of a word (trigrams of the name, then the paths of the newest
 * torrents); corrected spelling only when nothing at all was found. Filters in SQL, ranking by
 * [IndexRanking].
 */
internal class SqliteSearch(private val db: SQLiteConnection) {
    fun search(q: IndexQuery, limit: Int, offset: Int): List<IndexedTorrent> {
        if (IndexText.norm(q.text).isEmpty()) return emptyList()
        val terms = SearchTerms.of(q)
        val wanted = (offset + limit).coerceAtLeast(1)
        val cap = (wanted * CANDIDATES_PER_RESULT).coerceIn(MIN_CANDIDATES, MAX_CANDIDATES)
        val match = IndexText.ftsQuery(q.expr)
        val found = LinkedHashMap<String, Pair<IndexedTorrent, Double>>()
        if (match == null) {
            // Nothing FTS5 can say (only excluded words): the newest, each checked against the expression.
            newest(q, cap).filter { terms.exprOk(it, always = true) }.forEach { found[it.hash] = it to 0.0 }
        } else {
            fts(match, q, cap).forEach { found.putIfAbsent(it.first.hash, it) }
            if (found.size < FEW) partial(q, terms, cap - found.size).forEach { found.putIfAbsent(it.first.hash, it) }
            // RS-173: the words in the other alphabet (Latin or Cyrillic), after everything else
            if (found.size < FEW) {
                IndexText.ftsQuery(q.expr, other = true)?.takeIf { it != match }?.let { alt ->
                    fts(alt, q, cap - found.size).forEach { found.putIfAbsent(it.first.hash, it.first to it.second + OTHER_ALPHABET_PENALTY) }
                }
            }
            // RS-65: corrected spelling only when nothing at all was found (« did you mean »).
            if (found.isEmpty()) corrected(terms.positive)?.let { fixed -> fts(fixed, q, cap).forEach { found[it.first.hash] = it.first to it.second + CORRECTED_PENALTY } }
        }
        return IndexRanking.page(found.values.filter { (t, _) -> q.accepts(t) && terms.exprOk(t) }, terms.positive, limit, offset)
    }

    /** RS-65, when the words found few torrents: part of a word in the name (trigrams), then in the name and the files. */
    private fun partial(q: IndexQuery, terms: SearchTerms, room: Int): List<Pair<IndexedTorrent, Double>> {
        if (room <= 0 || terms.positive.isEmpty()) return emptyList()
        val out = ArrayList<Pair<IndexedTorrent, Double>>()
        // The trigram tokenizer needs 3 characters at least.
        if (terms.positive.all { it.codePointCount(0, it.length) >= 3 }) {
            val tri = terms.positive.joinToString(" AND ") { "\"$it\"" }
            out += fts(tri, q, room, table = "tri", weights = "1.0").map { it.first to it.second + PARTIAL_PENALTY }
        } else {
            out += pairs(terms.positive, q, room)
        }
        if (out.size < room) out += inText(terms.positive, q, room - out.size).map { it to PATH_PENALTY }
        return out
    }

    /**
     * RS-175: a word of one or two letters written without spaces (Chinese, Japanese, Thai…) over
     * the whole index, by the letter pairs of the names; the other words of the query are then
     * looked for in the text of each candidate.
     */
    private fun pairs(words: List<String>, q: IndexQuery, room: Int): List<Pair<IndexedTorrent, Double>> {
        val unspaced = words.filter(Scripts::paired)
        val match = SqlPairs.match(unspaced) ?: return emptyList()
        // every short word must be one of those: a short Latin word is not in the pairs
        if (words.any { it.codePointCount(0, it.length) < 3 && it !in unspaced }) return emptyList()
        val rest = words - unspaced.toSet()
        return fts(match, q, room * FILTERED_FACTOR, table = "pairs", weights = "1.0", newest = SqlPairs.oneLetter(unspaced))
            .filter { (t, _) -> rest.isEmpty() || IndexText.textOf(t).let { text -> rest.all { it in text } } }
            .take(room)
            .map { it.first to it.second + PARTIAL_PENALTY }
    }

    /** Each word that FTS5 does not know with its closest known words (null if none needed or found). */
    private fun corrected(words: List<String>): String? {
        var changed = false
        val parts = words.map { w ->
            val fixes = if (docCount(w) > 0) emptyList() else IndexSpelling.corrections(w, vocabularyNear(w))
            if (fixes.isNotEmpty()) changed = true
            (listOf(w) + fixes).joinToString(" OR ") { "\"$it\"" }
        }
        return if (changed) parts.joinToString(" AND ") { "($it)" } else null
    }

    private fun docCount(word: String): Long = db.prepare("SELECT doc FROM vocab WHERE term = ?").use { st ->
        st.bindText(1, word)
        if (st.step()) st.getLong(0) else 0L
    }

    /**
     * Known words of about the same length that start with the same two letters, or with those two
     * swapped (« dbeian »): narrow ranges FTS5 reads fast. A mistake in the first two letters other
     * than a swap is not corrected.
     */
    private fun vocabularyNear(word: String): Sequence<Pair<String, Long>> {
        val starts = listOf(word.take(2), word.take(2).reversed()).distinct()
        val out = ArrayList<Pair<String, Long>>()
        starts.forEach { start ->
            db.prepare("SELECT term, doc FROM vocab WHERE term >= ? AND term < ? AND length(term) BETWEEN ? AND ? LIMIT $VOCABULARY_SCAN").use { st ->
                st.bindText(1, start)
                st.bindText(2, start + "\uFFFF")
                st.bindLong(3, (word.length - 2).toLong())
                st.bindLong(4, (word.length + 2).toLong())
                while (st.step()) out += st.getText(0) to st.getLong(1)
            }
        }
        return out.asSequence()
    }

    /**
     * Old behaviour kept: part of a word anywhere in the normalised name and paths (« matrix » in
     * « TheMatrix.mkv », two characters of a language written without spaces), on the newest
     * torrents (as many as the old index held).
     */
    private fun inText(words: List<String>, q: IndexQuery, room: Int): List<IndexedTorrent> {
        val where = words.joinToString(" AND ") { "ntext LIKE ?" }
        return db.prepare(
            "SELECT ${SqlRows.COLUMNS} FROM (SELECT * FROM torrents ORDER BY seen DESC LIMIT $PATH_SCAN) WHERE $where ${SqlRows.filters(q)} LIMIT ?",
        ).use { st ->
            var i = 1
            words.forEach { w -> st.bindText(i++, "%$w%") }
            i = SqlRows.bindFilters(st, q, i)
            st.bindLong(i, room.toLong())
            SqlRows.rows(st)
        }
    }

    /**
     * The best [cap] matches by bm25, ranked inside FTS5 before the join (only those rows are read);
     * with filters, more are ranked so that the filtered page still fills.
     */
    private fun fts(match: String, q: IndexQuery, cap: Int, table: String = "fts", weights: String = "$NAME_WEIGHT, 1.0", newest: Boolean = false): List<Pair<IndexedTorrent, Double>> =
        runCatching {
            val filters = SqlRows.filters(q, "t.")
            val inner = if (filters.isEmpty()) cap else cap * FILTERED_FACTOR
            db.prepare(
                "SELECT ${SqlRows.COLUMNS.split(", ").joinToString(", ") { "t.$it" }}, m.r FROM " +
                    "(SELECT rowid AS id, bm25($table, $weights) AS r FROM $table WHERE $table MATCH ? ORDER BY ${if (newest) "rowid DESC" else "r"} LIMIT ?) m " +
                    "JOIN torrents t ON t.id = m.id WHERE 1 = 1 $filters ORDER BY m.r LIMIT ?",
            ).use { st ->
                st.bindText(1, match)
                st.bindLong(2, inner.toLong())
                val i = SqlRows.bindFilters(st, q, 3)
                st.bindLong(i, cap.toLong())
                val out = ArrayList<Pair<IndexedTorrent, Double>>()
                while (st.step()) out += SqlRows.row(st) to st.getDouble(SqlRows.COLUMN_COUNT)
                out
            }
        }.getOrDefault(emptyList()) // a MATCH FTS5 refuses (odd words): no results rather than a failure

    private fun newest(q: IndexQuery, cap: Int): List<IndexedTorrent> =
        db.prepare("SELECT ${SqlRows.COLUMNS} FROM torrents WHERE 1 = 1 ${SqlRows.filters(q)} ORDER BY seen DESC LIMIT ?").use { st ->
            val i = SqlRows.bindFilters(st, q, 1)
            st.bindLong(i, cap.toLong())
            SqlRows.rows(st)
        }

    private companion object {
        const val NAME_WEIGHT = "10.0"
        const val CANDIDATES_PER_RESULT = 4
        const val MIN_CANDIDATES = 2_000
        const val MAX_CANDIDATES = 20_000
        const val VOCABULARY_SCAN = 5_000
        const val PATH_SCAN = 200_000
        const val FILTERED_FACTOR = 4

        /** Under this many results, parts of words are looked for too. */
        const val FEW = 50

        /** Found by part of a word, by a corrected word, or inside a path: after the exact matches of equal relevance. */
        const val PARTIAL_PENALTY = 2.0
        const val CORRECTED_PENALTY = 4.0

        /** RS-173: found by the spelling of a word in the other alphabet. */
        const val OTHER_ALPHABET_PENALTY = 3.0
        const val PATH_PENALTY = 6.0
    }
}

/** The words of a query and its full expression, checked on each candidate. */
internal class SearchTerms(val positive: List<String>, private val expr: fr.lillite.partage.core.SearchExpr, private val advanced: Boolean) {
    /**
     * With operators (NOT, OR, quotes) the expression is checked on the text, so an excluded word
     * never slips in through an equivalent, a correction or part of a word.
     */
    fun exprOk(t: IndexedTorrent, always: Boolean = false): Boolean = !(advanced || always) || expr.matches(IndexText.textOf(t))

    companion object {
        fun of(q: IndexQuery) = SearchTerms(
            fr.lillite.partage.core.SearchExpr.positiveTerms(q.expr).distinct(),
            q.expr,
            fr.lillite.partage.core.SearchExpr.isAdvanced(q.text),
        )
    }
}
