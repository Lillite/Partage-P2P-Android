package fr.lillite.partage.core.search

import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.ContentKind

/**
 * What a release name must say: kinds of content, lowest resolution, language. Read by the
 * classifier from the names; shared by the search filters, the saved filters (CF-40) and the
 * wishlist (CF-43). [lang]: "" any, "fr", "multi", "vostfr", or an ISO 639-1 code.
 */
data class ReleaseCriteria(
    val kinds: Set<ContentKind> = emptySet(),
    val minRes: Int = 0,
    val lang: String = "",
) {
    val active get() = kinds.isNotEmpty() || minRes > 0 || lang.isNotEmpty()

    fun keeps(title: String): Boolean {
        val r = Classifier.classify(title)
        if (kinds.isNotEmpty() && r.kind !in kinds) return false
        if (minRes > 0 && (r.resolution ?: 0) < minRes) return false
        return when (lang) {
            "" -> true
            "multi" -> r.multi
            "vostfr" -> r.frenchTag?.startsWith("VOST") == true || r.frenchTag == "SUBFRENCH"
            "fr" -> "fr" in r.languages && r.frenchTag?.startsWith("VOST") != true && r.frenchTag != "SUBFRENCH" || r.multi && r.frenchTag != null
            else -> lang in r.languages
        }
    }
}
