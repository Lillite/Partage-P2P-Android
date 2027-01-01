package fr.lillite.partage.core.lang

import fr.lillite.partage.core.normalize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * RS-167: one language of the table « langues-moisson.json » (beside this class): the words the
 * eMule harvest asks for it ([ask], 3 bytes at least, as Kad keywords) and the words that tell a
 * file name is in it ([marks], accent-free and lowercase, as [normalize] gives them).
 */
@Serializable
data class HarvestLanguage(val code: String, val ask: List<String> = emptyList(), val marks: List<String> = emptyList())

/** RS-167: the table as read. */
@Serializable
data class HarvestLanguageTable(val about: String = "", val languages: List<HarvestLanguage> = emptyList())

/**
 * RS-161, RS-167: the languages of the harvest and of file names. [languageOf] reads the letters first
 * (an alphabet of its own gives the language: Hangul, kana, Thai…), then the words of [HarvestLanguage.marks].
 */
object HarvestLanguages {
    const val RESOURCE = "langues-moisson.json"
    private val json = Json { ignoreUnknownKeys = true }

    /** The table the app was built with (empty if the resource is missing: nothing is asked for it). */
    val ALL: List<HarvestLanguage> by lazy {
        HarvestLanguages::class.java.getResourceAsStream(RESOURCE)?.use { parse(it.readBytes().decodeToString()) } ?: emptyList()
    }

    private val byMark: Map<String, String> by lazy { marksOf(ALL) }

    fun parse(text: String): List<HarvestLanguage> = json.decodeFromString(HarvestLanguageTable.serializer(), text).languages

    /** Each mark word to its language, the first language of the table winning a word two of them share. */
    fun marksOf(langs: List<HarvestLanguage>): Map<String, String> = buildMap {
        for (l in langs) l.marks.forEach { putIfAbsent(normalize(it), l.code) }
    }

    /** The language code of the file [name], or null when nothing in it tells. */
    fun languageOf(name: String, marks: Map<String, String> = byMark): String? =
        Scripts.languageOf(name) ?: normalize(name).split(' ').firstNotNullOfOrNull { marks[it] }
}

/** RS-161: the language an alphabet gives, the letters counted once each. */
object Scripts {
    private val UKRAINIAN = setOf('і', 'ї', 'є', 'ґ')
    private val SERBIAN = setOf('ђ', 'ћ', 'џ', 'љ', 'њ', 'ј')
    private val PERSIAN = setOf('پ', 'چ', 'ژ', 'گ', 'ی', 'ک')

    /** Alphabets of a single language: the first letter of one of them gives it at once. */
    private val DIRECT = mapOf(
        Character.UnicodeScript.HANGUL to "ko", Character.UnicodeScript.HIRAGANA to "ja", Character.UnicodeScript.KATAKANA to "ja",
        Character.UnicodeScript.THAI to "th", Character.UnicodeScript.GREEK to "el", Character.UnicodeScript.HEBREW to "he",
        Character.UnicodeScript.DEVANAGARI to "hi", Character.UnicodeScript.TAMIL to "ta", Character.UnicodeScript.TELUGU to "te",
    )

    /** Alphabets several languages share: read to the end (kana after Han letters make it Japanese). */
    private val SHARED = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.ARABIC)

    fun languageOf(text: String): String? {
        val seen = HashSet<Character.UnicodeScript>()
        for (c in text) {
            val script = Character.UnicodeScript.of(c.code)
            DIRECT[script]?.let { return it }
            if (script in SHARED) seen += script
        }
        return when {
            Character.UnicodeScript.HAN in seen -> "zh"
            Character.UnicodeScript.CYRILLIC in seen -> cyrillicLanguage(text.lowercase())
            Character.UnicodeScript.ARABIC in seen -> if (text.any { it in PERSIAN }) "fa" else "ar"
            else -> null
        }
    }

    /** Alphabets written without spaces between words: a word of the name is often a whole title. */
    private val UNSPACED = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR,
    )

    /** RS-174: [text] holds a letter of an alphabet written without spaces (Chinese, Japanese, Thai, Lao, Khmer, Burmese). */
    fun unspaced(text: String): Boolean = text.codePoints().anyMatch { Character.UnicodeScript.of(it) in UNSPACED }

    /**
     * RS-175: the alphabets of India and Sri Lanka, whose words keep few letters once their vowel
     * signs are taken off by the normalization (« हिंदी » is « हद »): searched by letter pairs too.
     */
    private val BRAHMIC = setOf(
        Character.UnicodeScript.DEVANAGARI, Character.UnicodeScript.BENGALI, Character.UnicodeScript.GURMUKHI, Character.UnicodeScript.GUJARATI,
        Character.UnicodeScript.ORIYA, Character.UnicodeScript.TAMIL, Character.UnicodeScript.TELUGU, Character.UnicodeScript.KANNADA,
        Character.UnicodeScript.MALAYALAM, Character.UnicodeScript.SINHALA,
    )

    /** RS-175: [text] holds a letter searched by letter pairs: written without spaces, or of India and Sri Lanka. */
    fun paired(text: String): Boolean = text.codePoints().anyMatch { Character.UnicodeScript.of(it).let { s -> s in UNSPACED || s in BRAHMIC } }

    /** RS-169: a letter of an alphabet written without spaces, whose words are often of 1 or 2 letters. */
    fun isIdeographic(c: Char): Boolean = Character.UnicodeScript.of(c.code).let {
        it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA || it == Character.UnicodeScript.HANGUL
    }

    private fun cyrillicLanguage(t: String) = when {
        t.any { it in UKRAINIAN } -> "uk"
        t.any { it in SERBIAN } -> "sr"
        "бг" in t -> "bg"
        else -> "ru"
    }
}
