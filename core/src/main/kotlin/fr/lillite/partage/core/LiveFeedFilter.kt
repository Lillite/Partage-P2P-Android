package fr.lillite.partage.core

/**
 * RS-32: the live feed filtered as the search is, by words and by category. Every word must
 * begin a word of the name (« 1080 » finds « 1080p »), « -mot » leaves out the names that hold
 * it; the category is read as the search reads it (the extension, else what the release name
 * says), and a name that says nothing is kept, as in the search. Banned names never come this far
 * (the feed refuses them).
 */
class LiveFeedFilter(words: String = "", val category: Category = Category.ALL) {
    private val terms = words.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    private val wanted = terms.filterNot { it.startsWith("-") }.map(::normalize).filter { it.isNotBlank() }
    private val unwanted = terms.filter { it.startsWith("-") }.map { normalize(it.drop(1)) }.filter { it.isNotBlank() }

    /** No word and every category: everything is shown. */
    val empty: Boolean get() = wanted.isEmpty() && unwanted.isEmpty() && category == Category.ALL

    fun matches(hit: SearchHit): Boolean {
        if (empty) return true
        if (category != Category.ALL) {
            val c = UnifiedSearch.categoryOf(hit.title) ?: Classifier.classify(hit.title).kind.category.takeIf { it != Category.ALL }
            if (c != null && c != category) return false
        }
        if (wanted.isEmpty() && unwanted.isEmpty()) return true
        val names = normalize(hit.title).split(' ')
        val has = { t: String -> names.any { it.startsWith(t) } }
        return wanted.all(has) && unwanted.none(has)
    }
}
