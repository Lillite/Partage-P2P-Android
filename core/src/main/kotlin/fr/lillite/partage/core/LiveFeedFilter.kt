package fr.lillite.partage.core

/**
 * RS-32: the live feed filtered as the search is, by words and by category. Every word must
 * begin a word of the name (« 1080 » finds « 1080p »), « -mot » leaves out the names that hold
 * it; the category is read as the search reads it (the extension, else what the release name
 * says), and a name that says nothing is kept, as in the search. Banned names never come this far
 * (the feed refuses them). RS-174: a word in an alphabet written without spaces (Chinese,
 * Japanese, Thai…) is looked for anywhere in a word of the name, since such a name is often one
 * word: « 地球 » finds « 流浪地球2 ».
 */
class LiveFeedFilter(words: String = "", val category: Category = Category.ALL) {
    private val terms = words.trim().split(Regex("\\s+")).filter { it.isNotBlank() }

    // « spider-man » is two words, as in the name once normalized
    private val wanted = terms.filterNot { it.startsWith("-") }.flatMap { normalize(it).split(' ') }.filter { it.isNotBlank() }

    // « -x-men » leaves out the names that hold « x men », words in that order
    private val unwanted = terms.filter { it.startsWith("-") }.map { normalize(it.drop(1)) }.filter { it.isNotBlank() }

    // RS-174: the words read anywhere in a word of the name
    private val inside = (wanted + unwanted).filter(fr.lillite.partage.core.lang.Scripts::unspaced).toSet()

    /** No word and every category: everything is shown. */
    val empty: Boolean get() = wanted.isEmpty() && unwanted.isEmpty() && category == Category.ALL

    /** [names]: the words of the normalized name, when the caller keeps them (20 000 names, filtered at each key). */
    fun matches(hit: SearchHit, names: List<String>? = null): Boolean {
        if (empty) return true
        if (category != Category.ALL) {
            val c = UnifiedSearch.categoryOf(hit.title) ?: Classifier.classify(hit.title).kind.category.takeIf { it != Category.ALL }
            if (c != null && c != category) return false
        }
        if (wanted.isEmpty() && unwanted.isEmpty()) return true
        val words = names ?: wordsOf(hit.title)
        val has = { t: String -> if (t in inside) words.any { it.contains(t) } else words.any { it.startsWith(t) } }
        val joined = " " + words.joinToString(" ")
        // an exclusion of several words is that phrase, each word begun as for the wanted words
        val holds = { t: String -> if (' ' in t) joined.contains(" $t") else has(t) }
        return wanted.all(has) && unwanted.none(holds)
    }

    companion object {
        /** The words of a name, as the filter reads them. */
        fun wordsOf(title: String): List<String> = normalize(title).split(' ')
    }
}
