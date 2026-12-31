package fr.lillite.partage.core

import java.util.Locale

/**
 * The language of a work's title, in one form whatever the database wrote (OE-63): TVmaze gives
 * countries (« us », « jp »), AniDB « x-jat », others « ja-Latn », « zh-Hans » or « zh-TW ». A key is
 * a lower-case language code (« fr », « ja »), [ROMAJI], « zh-hans » or « zh-hant » kept apart, an
 * AniDB transcription (« x-zht », « x-kot », « x-tht »), « region:xx » for a country whose language
 * is not known here, or [UNKNOWN] ("").
 */
object TitleLanguages {
    const val UNKNOWN = ""
    const val ROMAJI = "romaji"
    private const val REGION = "region:"

    private val ROMAJI_TAGS = setOf("x-jat", "ja-latn", "romaji", "ja-romaji", "ja-latn-hepburn")
    private val TRADITIONAL = setOf("zh-hant", "zh-tw", "zh-hk", "zh-mo", "zh-hant-tw", "zh-hant-hk")
    private val SIMPLIFIED = setOf("zh-hans", "zh-cn", "zh-sg", "zh-hans-cn")
    private val TRANSCRIPTIONS = setOf("x-zht", "x-kot", "x-tht", "x-other", "x-unk")

    /** The main language of a country, for the databases that give countries (ISO 3166-1 alpha-2). */
    private val COUNTRY = mapOf(
        "us" to "en", "gb" to "en", "uk" to "en", "au" to "en", "nz" to "en", "ie" to "en", "ca" to "en",
        "fr" to "fr", "be" to "fr", "lu" to "fr", "mc" to "fr", "ch" to "de", "de" to "de", "at" to "de", "li" to "de",
        "es" to "es", "mx" to "es", "ar" to "es", "cl" to "es", "co" to "es", "pe" to "es", "ve" to "es", "uy" to "es",
        "it" to "it", "sm" to "it", "pt" to "pt", "br" to "pt", "nl" to "nl", "se" to "sv", "no" to "no", "dk" to "da",
        "fi" to "fi", "is" to "is", "pl" to "pl", "cz" to "cs", "sk" to "sk", "hu" to "hu", "ro" to "ro", "bg" to "bg",
        "gr" to "el", "cy" to "el", "tr" to "tr", "ru" to "ru", "by" to "be", "ua" to "uk", "rs" to "sr", "hr" to "hr",
        "si" to "sl", "ba" to "bs", "mk" to "mk", "al" to "sq", "ee" to "et", "lv" to "lv", "lt" to "lt",
        "jp" to "ja", "kr" to "ko", "kp" to "ko", "cn" to "zh-hans", "tw" to "zh-hant", "hk" to "zh-hant", "mo" to "zh-hant",
        "sg" to "zh-hans", "th" to "th", "vn" to "vi", "id" to "id", "my" to "ms", "ph" to "tl", "in" to "hi",
        "pk" to "ur", "bd" to "bn", "ir" to "fa", "il" to "he", "sa" to "ar", "eg" to "ar", "ae" to "ar", "ma" to "ar",
        "dz" to "ar", "tn" to "ar", "lb" to "ar", "jo" to "ar", "iq" to "ar", "sy" to "ar", "ge" to "ka", "am" to "hy",
        "az" to "az", "kz" to "kk", "uz" to "uz", "mn" to "mn",
    )

    /** The key of [t]'s language (OE-63). */
    fun of(t: LangTitle): String = key(t.lang, t.region)

    /** IMDb's « XWW » (world), « XEU », « XAS »… are no country: no language. */
    private fun regionKey(c: String): String = COUNTRY[c] ?: if (c.length == 3 && c.startsWith("x")) UNKNOWN else REGION + c

    /** The key of a code as a database wrote it; [region] when the code is a country. */
    fun key(code: String?, region: Boolean = false): String {
        val c = code?.trim()?.lowercase()?.replace('_', '-').orEmpty()
        if (c.isEmpty()) return UNKNOWN
        if (region) return regionKey(c)
        return when {
            c in ROMAJI_TAGS -> ROMAJI

            c in TRADITIONAL || c.startsWith("zh-hant") -> "zh-hant"

            c in SIMPLIFIED || c.startsWith("zh-hans") -> "zh-hans"

            c in TRANSCRIPTIONS -> c

            // three letters (TheTVDB « jpn », « fra »): the two-letter code
            c.length == 3 && c in ISO3 -> ISO3.getValue(c)

            else -> c.substringBefore('-')
        }
    }

    /** ISO 639-2 codes (both forms: « fra » and « fre ») to ISO 639-1, from Java's own list. */
    private val ISO3: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        for (l in Locale.getISOLanguages()) runCatching { Locale.forLanguageTag(l).isO3Language }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { m[it] = l }
        m += mapOf(
            "fre" to "fr", "ger" to "de", "chi" to "zh", "dut" to "nl", "gre" to "el", "per" to "fa", "cze" to "cs", "rum" to "ro",
            "slo" to "sk", "alb" to "sq", "arm" to "hy", "geo" to "ka", "ice" to "is", "mac" to "mk", "may" to "ms", "bur" to "my",
            "wel" to "cy", "baq" to "eu", "tib" to "bo",
        )
        m
    }

    /** True for a key the app names itself (romaji, transcriptions, unknown): the others are named by [label]. */
    fun special(key: String): Boolean = key == UNKNOWN || key == ROMAJI || key in TRANSCRIPTIONS

    /**
     * The name of [key] in the language [appLanguage] (« japonais », « Japanese »), or of
     * the country for « region:xx »; null for a [special] key or a code Java does not know.
     */
    fun label(key: String, appLanguage: String): String? {
        if (special(key)) return null
        val shown = Locale.forLanguageTag(appLanguage.ifEmpty { "fr" })
        val name = when {
            key.startsWith(REGION) -> runCatching { Locale.Builder().setRegion(key.removePrefix(REGION).uppercase()).build().getDisplayCountry(shown) }.getOrDefault("")
            key == "zh-hant" || key == "zh-hans" -> Locale.forLanguageTag(key).getDisplayName(shown)
            else -> Locale.forLanguageTag(key).getDisplayLanguage(shown)
        }
        return name.takeIf { it.isNotBlank() && !it.equals(key, ignoreCase = true) }
    }

    /** True when [key] is one of [wanted] (a language picks both of its scripts: « zh » takes « zh-hant »). */
    fun matches(key: String, wanted: Collection<String>): Boolean =
        key in wanted || (key.startsWith("zh-") && "zh" in wanted) || (key == "zh" && wanted.any { it.startsWith("zh-") })

    /**
     * The titles ticked when the user has not touched them: the chosen one (first) alone for an exact
     * search (OE-56); otherwise the chosen one and up to [max] in all of the languages [wanted] (OE-49),
     * the chosen one alone when none is in them (OE-48), or the first [max] when [wanted] is empty (as before).
     */
    fun defaultTitles(choices: List<TitleChoice>, exact: Boolean, max: Int, wanted: List<String>): List<String> {
        if (choices.isEmpty()) return emptyList()
        if (exact) return listOf(choices.first().text)
        if (wanted.isEmpty()) return choices.take(max).map { it.text }
        // the chosen title stays: its language is often unknown (no other database gave the same text)
        return (listOf(choices.first()) + choices.drop(1).filter { matches(it.lang, wanted) }).take(max).map { it.text }
    }
}

