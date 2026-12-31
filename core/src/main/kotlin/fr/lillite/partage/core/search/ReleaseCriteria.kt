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

    companion object {
        /**
         * OE-51: the file announces one of the title languages [langs] (language keys of
         * [fr.lillite.partage.core.TitleLanguages]: « zh-hant » counts as « zh », romaji as Japanese),
         * or several (MULTI), or none at all: a name that says no language is kept, since most never say
         * theirs. True for empty [langs].
         */
        fun anyLanguage(title: String, langs: Set<String>): Boolean {
            if (langs.isEmpty()) return true
            val r = Classifier.classify(title)
            if (r.multi || (r.languages.isEmpty() && r.frenchTag == null)) return true
            val wanted = langs.map { if (it == fr.lillite.partage.core.TitleLanguages.ROMAJI) "ja" else it.substringBefore('-') }.toSet()
            return r.languages.any { it in wanted } || (r.frenchTag != null && "fr" in wanted)
        }
    }
}
