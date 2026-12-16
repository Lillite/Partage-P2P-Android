package fr.lillite.partage.core.search

import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.i18n.Texts
import java.text.Collator
import java.util.Locale

/**
 * Orders of the result list (CF-37). [RELEVANCE] keeps the order the search gives (relevance,
 * then sources): the list as it always was. The others are stable: equal rows keep that order.
 */
enum class ResultSort(private val labelKey: String) {
    RELEVANCE("unified.sort.relevance"),
    SOURCES("unified.sort.sources"),
    SIZE_DESC("unified.sort.size_desc"),
    SIZE_ASC("unified.sort.size_asc"),
    DATE("unified.sort.date"),
    NAME("unified.sort.name"),
    ;

    /** In the user's language (CF-62). */
    val label: String get() = Texts.get(labelKey)

    fun apply(hits: List<MergedHit>): List<MergedHit> = when (this) {
        RELEVANCE -> hits
        SOURCES -> hits.sortedWith(compareByDescending<MergedHit> { it.completeSources }.thenByDescending { it.sources })
        SIZE_DESC -> hits.sortedByDescending { it.size }
        SIZE_ASC -> hits.sortedBy { it.size }
        // Many sources give no date: those rows come after the dated ones, in their usual order.
        DATE -> hits.sortedWith(compareBy<MergedHit> { it.published == null }.thenByDescending { it.published ?: 0L })
        NAME -> collator().let { c -> hits.sortedWith { a, b -> natural(c, a.title, b.title) } }
    }

    companion object {
        /** Accents and case ignored: « é » next to « e ». */
        private fun collator() = Collator.getInstance(Texts.numbers()).apply { strength = Collator.PRIMARY }

        private val CHUNK = Regex("\\d+|\\D+")

        /** Numbers by their value (« Ep 2 » before « Ep 10 »), the rest by the collator. */
        internal fun natural(c: Collator, a: String, b: String): Int {
            val x = CHUNK.findAll(a).map { it.value }.toList()
            val y = CHUNK.findAll(b).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val p = x[i]; val q = y[i]
                val r = if (p[0].isDigit() && q[0].isDigit()) {
                    val u = p.trimStart('0'); val v = q.trimStart('0')
                    if (u.length != v.length) u.length - v.length else u.compareTo(v)
                } else c.compare(p, q)
                if (r != 0) return r
            }
            return x.size - y.size
        }

        fun of(name: String?): ResultSort = entries.firstOrNull { it.name == name } ?: RELEVANCE
    }
}
