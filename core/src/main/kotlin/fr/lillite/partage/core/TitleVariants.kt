package fr.lillite.partage.core

/**
 * One title of a work, with its language when the database says it (« fr », « ja », « x-jat » for
 * romaji, a country code for TVmaze's titles by country…). [region] says that [lang] is a country
 * (TVmaze, TMDB's alternative titles, Trakt, IMDb's regions), not a language (OE-63).
 */
data class LangTitle(val text: String, val lang: String? = null, val source: String? = null, val region: Boolean = false)

/**
 * A database that can give every title of a work it knows by one of its numbers (OE-16): TVmaze's
 * titles by country, TMDB's translations, Wikidata's labels in every language… Empty when it does
 * not know the work.
 */
interface TitleSource {
    val name: String
    suspend fun titles(work: Work): List<LangTitle>
}

/**
 * The titles a work is searched with (OE-11 to OE-15), worked out on the phone without any request:
 * the titles the databases give, in order of use, then the forms the files are often named with
 * (without accents, punctuation, subtitle or leading article, « & » written out, Roman numerals and
 * digits, Cyrillic and Greek in Latin letters).
 */
object TitleVariants {
    /** Leading articles of the languages the files are most often named in (OE-12). */
    private val ARTICLES = listOf(
        "the ", "a ", "an ", "le ", "la ", "les ", "l'", "l’", "un ", "une ", "der ", "die ", "das ", "el ", "los ", "las ",
        "il ", "lo ", "gli ",
    )

    /** Words too common to be a search on their own (OE-15). */
    private val VAGUE = setOf(
        "the", "a", "an", "le", "la", "les", "un", "une", "des", "de", "du", "and", "et", "of", "in", "on", "to",
        "love", "home", "life", "man", "girl", "boy", "game", "war", "time", "night", "day", "world", "king", "queen",
        "amour", "vie", "jeu", "guerre", "nuit", "jour", "monde", "roi", "reine", "film", "movie", "show", "series", "serie",
    )

    private val ROMAN = listOf(
        "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII", "XIII", "XIV", "XV", "XVI", "XVII", "XVIII", "XIX", "XX",
    )

    /** Same words, same accents: one search (accents count: eMule tells « é » from « e »). */
    fun key(t: String): String = t.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * True for a title that would bring back mostly unrelated files: one word shorter than 4 letters,
     * or one very common word (OE-15). Asked only when it is the main title.
     */
    fun vague(t: String): Boolean {
        val words = normalize(t).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        if (words.size > 1) return false
        val w = words[0]
        // a single Japanese, Chinese or Korean word carries far more than four Latin letters
        if (w.any { Character.UnicodeScript.of(it.code) in DENSE_SCRIPTS }) return false
        return w.length < 4 || w in VAGUE
    }

    /** Without accents, other letters kept (« Amélie » → « Amelie », « 進撃 » stays). */
    fun withoutAccents(t: String): String =
        java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).replace(Regex("""\p{M}+"""), "")
            .replace('ø', 'o').replace('Ø', 'O').replace('ł', 'l').replace('Ł', 'L').replace("ß", "ss").replace('đ', 'd').replace('Đ', 'D')
            .replace("æ", "ae").replace("Æ", "AE").replace("œ", "oe").replace("Œ", "OE")

    /** Punctuation as spaces (apostrophes joined: « L'Âge » → « LÂge » and « L Âge » are both tried). */
    fun withoutPunctuation(t: String): String = t.replace(Regex("[\\p{P}\\p{S}&&[^&]]+"), " ").replace(Regex("\\s+"), " ").trim()

    /** The title before its subtitle (« Mission: Impossible - Fallout » → « Mission »… only when long enough). */
    fun withoutSubtitle(t: String): String? {
        val cut = Regex("""\s*(:|\s[-–—]\s|：)\s*""").find(t) ?: return null
        val head = t.substring(0, cut.range.first).trim()
        return head.takeIf { useful(it) >= 2 && it.length < t.length }
    }

    fun withoutArticle(t: String): String? {
        val lower = t.lowercase()
        val a = ARTICLES.firstOrNull { lower.startsWith(it) && t.length > it.length + 1 } ?: return null
        return t.substring(a.length).trim().takeIf { useful(it) >= 2 }
    }

    /** « & » written out in English and in French. */
    fun ampersand(t: String): List<String> = if ('&' !in t) emptyList() else listOf(
        t.replace(Regex("\\s*&\\s*"), " and "), t.replace(Regex("\\s*&\\s*"), " et "),
    ).map { it.replace(Regex("\\s+"), " ").trim() }

    /** Roman numerals as digits and digits as Roman numerals, for whole words up to 20 (« Rocky II » ↔ « Rocky 2 »). */
    fun numerals(t: String): List<String> {
        val out = ArrayList<String>(2)
        val words = t.split(' ')
        val toDigits = words.map { w -> ROMAN.indexOf(w).takeIf { it >= 1 }?.let { (it + 1).toString() } ?: w }
        if (toDigits != words) out += toDigits.joinToString(" ")
        // a lone « I » or a leading number is too often a word or a year: only after the first word
        val toRoman = words.mapIndexed { i, w -> if (i > 0) w.toIntOrNull()?.takeIf { it in 2..20 }?.let { ROMAN[it - 1] } ?: w else w }
        if (toRoman != words) out += toRoman.joinToString(" ")
        return out
    }

    private val CYRILLIC = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo", 'ж' to "zh", 'з' to "z", 'и' to "i",
        'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
        'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "",
        'э' to "e", 'ю' to "yu", 'я' to "ya", 'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g", 'ў' to "u", 'ј' to "j", 'љ' to "lj",
        'њ' to "nj", 'ћ' to "c", 'ђ' to "dj", 'џ' to "dz",
    )
    private val GREEK = mapOf(
        'α' to "a", 'β' to "v", 'γ' to "g", 'δ' to "d", 'ε' to "e", 'ζ' to "z", 'η' to "i", 'θ' to "th", 'ι' to "i", 'κ' to "k",
        'λ' to "l", 'μ' to "m", 'ν' to "n", 'ξ' to "x", 'ο' to "o", 'π' to "p", 'ρ' to "r", 'σ' to "s", 'ς' to "s", 'τ' to "t",
        'υ' to "y", 'φ' to "f", 'χ' to "ch", 'ψ' to "ps", 'ω' to "o",
    )

    /** Cyrillic and Greek in Latin letters (OE-13); null when there is nothing to change. */
    fun transliterate(t: String): String? {
        val plain = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        if (plain.none { CYRILLIC.containsKey(it.lowercaseChar()) || GREEK.containsKey(it.lowercaseChar()) }) return null
        val sb = StringBuilder(plain.length + 8)
        for (c in plain) {
            val l = c.lowercaseChar()
            val m = CYRILLIC[l] ?: GREEK[l]
            if (m == null) { sb.append(c); continue }
            sb.append(if (c.isUpperCase() && m.isNotEmpty()) m.replaceFirstChar { it.uppercaseChar() } else m)
        }
        return sb.toString()
    }

    /** Every derived form of one title, most useful first (OE-12, OE-13). */
    fun derived(t: String): List<String> {
        val out = ArrayList<String>()
        transliterate(t)?.let { out += it }
        withoutAccents(t).takeIf { it != t }?.let { out += it }
        withoutPunctuation(t).takeIf { it != t }?.let { p ->
            out += p
            // « L'Âge de glace » is also written « LAge de glace » and « Lage de glace »
            if (t.contains('\'') || t.contains('’')) out += t.replace(Regex("['’]"), "")
        }
        withoutArticle(t)?.let { out += it }
        withoutSubtitle(t)?.let { out += it }
        out += ampersand(t)
        out += numerals(t)
        // the combined plain form: the way most files are named
        withoutPunctuation(withoutAccents(t)).takeIf { it != t }?.let { out += it }
        return out.filter { useful(it) >= 2 }
    }

    /**
     * Order of use (OE-14): the chosen title, the original title, titles in the app's [language],
     * English, romaji, the other languages, then the derived forms of all of them. Repeats (same
     * words, same accents) and titles with fewer than two letters or digits are left out; a vague
     * title only when it is the chosen one (OE-15). [max] counts every title, the chosen one included.
     */
    fun of(chosen: String, original: String?, titles: List<LangTitle>, language: String = "fr", max: Int = 12): List<String> =
        withLanguages(chosen, original, titles, language, max).map { it.text }
}

/**
 * The same titles as [of], each with the key of its language (OE-46, [TitleLanguages]); a derived
 * form takes the language of the title it comes from, which it names in [TitleChoice.from]. The
 * chosen and original titles take the language of the same title in [titles] (or [originalLanguage]).
 * With [prefer] (keys, in order: OE-49), the titles of those languages come first, the chosen one
 * still at the top; empty [prefer] keeps the order of [TitleVariants.of].
 */
fun TitleVariants.withLanguages(
    chosen: String,
    original: String?,
    titles: List<LangTitle>,
    language: String = "fr",
    max: Int = 12,
    originalLanguage: String? = null,
    prefer: List<String> = emptyList(),
): List<TitleChoice> {
    if (max <= 0) return emptyList()
    val lang = language.substringBefore('-').lowercase()
    val known = HashMap<String, String>()
    for (t in titles) TitleLanguages.of(t).takeIf { it.isNotEmpty() }?.let { known.putIfAbsent(key(t.text.trim()), it) }
    fun langOf(t: String) = known[key(t.trim())] ?: TitleLanguages.UNKNOWN
    val origLang = originalLanguage?.let { TitleLanguages.key(it) }?.takeIf { it.isNotEmpty() }
    val head = listOfNotNull(
        TitleChoice(chosen.trim(), langOf(chosen)),
        original?.let { TitleChoice(it.trim(), origLang ?: langOf(it)) },
    )
    val rest = titles.withIndex().sortedWith(compareBy({ langRank(it.value, lang) }, { it.index }))
        .map { TitleChoice(it.value.text.trim(), TitleLanguages.of(it.value)) }
    val base = (
        if (prefer.isEmpty()) head + rest
        else listOf(head.first()) + (head.drop(1) + rest).withIndex()
            .sortedWith(compareBy({ preferRank(it.value.lang, prefer) }, { it.index })).map { it.value }
        ).filter { it.text.isNotEmpty() }
    val picked = Picked(max)
    base.forEachIndexed { i, t -> picked.put(t, i == 0) }
    for (t in base) for (d in derived(t.text)) picked.put(TitleChoice(d, t.lang, t.text), false)
    return picked.out
}

/** The titles kept so far: no repeats, no title too short or too vague but the chosen one, [max] at most. */
private class Picked(private val max: Int) {
    private val seen = HashSet<String>()
    val out = ArrayList<TitleChoice>()

    fun put(t: TitleChoice, first: Boolean) {
        if (out.size >= max) return
        if (!first && (useful(t.text) < 2 || TitleVariants.vague(t.text))) return
        if (seen.add(TitleVariants.key(t.text))) out += t
    }
}

/**
 * A title a work is searched with (OE-46): its text, the key of its language ([TitleLanguages]), and
 * for a derived form (without accents, without article…) the title it comes from.
 */
data class TitleChoice(val text: String, val lang: String, val from: String? = null)

/** Where a title of [lang] goes when [prefer] is set: in its place there, the others after. */
private fun preferRank(lang: String, prefer: List<String>): Int =
    prefer.indexOfFirst { TitleLanguages.matches(lang, listOf(it)) }.let { if (it < 0) prefer.size else it }

/** Letters or digits that count, for the « at least 2 » rule (OE-14). */
private fun useful(t: String) = t.count { it.isLetterOrDigit() }

/** Scripts where a single word carries far more than four Latin letters (OE-15). */
private val DENSE_SCRIPTS = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
)

/** Order of the languages (OE-14): the app's, English, romaji, unknown, the others. */
private fun langRank(t: LangTitle, lang: String): Int {
    val l = t.lang?.lowercase()?.substringBefore('-')
    // OE-63: a country (TVmaze, TMDB's alternative titles…) counts as its main language
    val k = TitleLanguages.of(t).substringBefore('-')
    return when {
        l == lang || k == lang -> 0
        l in ENGLISH || k == "en" -> 1
        t.lang?.lowercase() in ROMAJI -> 2
        l.isNullOrEmpty() -> 3
        else -> 4
    }
}

private val ENGLISH = setOf("en", "us", "gb")
private val ROMAJI = setOf("x-jat", "ja-latn", "romaji")
