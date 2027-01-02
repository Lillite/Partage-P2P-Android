package fr.lillite.partage.search.cardigann

import java.util.Locale

/**
 * RS-157: the sites grouped by the language their definition gives (« ru-RU », « pt-BR », « en »),
 * so that the user turns on or off every site of a language or of a country at once.
 */
object SiteLanguages {
    /** One group of sites: its code (« ru », « pt-br »), its name in the user's language, and the sites. */
    data class Group(val code: String, val name: String, val ids: List<String>)

    /** The language code of [tag] (« ru » for « ru-RU »), lower case; « » when the definition says none. */
    fun languageOf(tag: String): String = tag.trim().replace('_', '-').substringBefore('-').lowercase()

    /**
     * The country code of [tag] (« BR » for « pt-BR », « TW » for « zh-Hant-TW »): the first part
     * after the language of two letters or three digits; « » when it has none.
     */
    fun countryOf(tag: String): String =
        tag.trim().replace('_', '-').split('-').drop(1)
            .firstOrNull { (it.length == 2 && it.all(Char::isLetter)) || (it.length == 3 && it.all(Char::isDigit)) }
            ?.uppercase().orEmpty()

    /**
     * The groups by language, the largest first; in each, the sites by country too when several
     * countries share it (« Portugais (Brésil) », « Portugais (Portugal) »). Sites without a
     * language form the last group, named [none].
     */
    fun groups(sites: List<CardigannCatalog.Site>, none: String, locale: Locale = Locale.getDefault()): List<Group> {
        val byLanguage = sites.groupBy { languageOf(it.language) }
        val out = ArrayList<Group>()
        byLanguage.filterKeys { it.isNotEmpty() }.forEach { (lang, list) ->
            val name = Locale.forLanguageTag(lang).getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }.ifBlank { lang }
            out += Group(lang, name, list.map { it.id })
            val byCountry = list.groupBy { countryOf(it.language) }.filterKeys { it.isNotEmpty() }
            if (byCountry.size > 1) {
                byCountry.forEach { (country, inCountry) ->
                    // the constructor, not Locale.of: Android before 16 does not have it
                    @Suppress("DEPRECATION")
                    val where = Locale("", country).getDisplayCountry(locale).ifBlank { country }
                    out += Group("$lang-${country.lowercase()}", "$name ($where)", inCountry.map { it.id })
                }
            }
        }
        val sorted = out.sortedWith(compareByDescending<Group> { it.ids.size }.thenBy { it.name })
        val without = byLanguage[""].orEmpty()
        return if (without.isEmpty()) sorted else sorted + Group("", none, without.map { it.id })
    }
}
