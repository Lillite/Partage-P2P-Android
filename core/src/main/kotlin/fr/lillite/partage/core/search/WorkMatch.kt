package fr.lillite.partage.core.search

import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkKind

/**
 * The work a result is (CF-42): from its name, the title and year the classifier reads, the card
 * of the media databases with the same title (any of its titles), the same year when both say
 * one, and a kind that fits. None rather than a wrong one.
 */
object WorkMatch {
    data class Wanted(val title: String, val year: Int?, val kinds: Set<WorkKind>)

    /** What to ask the databases for this result; null when its name gives no usable title. */
    fun wanted(resultName: String): Wanted? {
        val r = Classifier.classify(resultName)
        val title = r.baseTitle?.trim()?.takeIf { Wishlist.words(it).isNotEmpty() } ?: return null
        val kinds = when (r.kind) {
            ContentKind.MOVIE -> setOf(WorkKind.MOVIE, WorkKind.ANIME)
            ContentKind.TV_SHOW -> setOf(WorkKind.SERIES, WorkKind.ANIME)
            ContentKind.MUSIC -> setOf(WorkKind.MUSIC)
            ContentKind.EBOOK, ContentKind.AUDIOBOOK, ContentKind.COMIC -> setOf(WorkKind.BOOK)
            ContentKind.GAME -> setOf(WorkKind.GAME)
            ContentKind.XXX -> return null
            else -> WorkKind.entries.toSet()
        }
        return Wanted(title, r.year, kinds)
    }

    fun best(w: Wanted, works: List<Work>): Work? {
        val name = Wishlist.words(w.title)
        return works.filter { it.kind in w.kinds }
            .filter { work -> (listOf(work.title) + listOfNotNull(work.originalTitle) + work.altTitles).any { Wishlist.words(it) == name } }
            .filter { work -> w.year == null || work.year == null || kotlin.math.abs(work.year - w.year) <= 1 }
            // the same year first, then the richest card
            .maxWithOrNull(compareBy<Work> { w.year != null && it.year == w.year }.thenBy { it.sources.size }.thenBy { it.overview != null })
    }
}
