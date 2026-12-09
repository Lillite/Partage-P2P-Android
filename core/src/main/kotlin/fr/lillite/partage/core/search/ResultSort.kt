package fr.lillite.partage.core.search

import fr.lillite.partage.core.MergedHit
import java.text.Collator
import java.util.Locale

/**
 * Orders of the result list (CF-37). [RELEVANCE] keeps the order the search gives (relevance,
 * then sources): the list as it always was. The others are stable: equal rows keep that order.
 */
enum class ResultSort(val label: String) {
    RELEVANCE("Pertinence"),
    SOURCES("Sources"),
    SIZE_DESC("Taille (grands d'abord)"),
    SIZE_ASC("Taille (petits d'abord)"),
    DATE("Date de publication"),
    NAME("Nom"),
    ;

    fun apply(hits: List<MergedHit>): List<MergedHit> = when (this) {
        RELEVANCE -> hits
        SOURCES -> hits.sortedWith(compareByDescending<MergedHit> { it.completeSources }.thenByDescending { it.sources })
        SIZE_DESC -> hits.sortedByDescending { it.size }
        SIZE_ASC -> hits.sortedBy { it.size }
        // Many sources give no date: those rows come after the dated ones, in their usual order.
        DATE -> hits.sortedWith(compareBy<MergedHit> { it.published == null }.thenByDescending { it.published ?: 0L })
        NAME -> collator().let { c -> hits.sortedWith { a, b -> c.compare(a.title, b.title) } }
    }

    companion object {
        /** Accents and case ignored, numbers in their written order: « é » next to « e ». */
        private fun collator() = Collator.getInstance(Locale.FRENCH).apply { strength = Collator.PRIMARY }

        fun of(name: String?): ResultSort = entries.firstOrNull { it.name == name } ?: RELEVANCE
    }
}
