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

    /** The language of a harvest [word] (its letters, or the table's words), or null. */
    fun languageOfWord(word: String, langs: List<HarvestLanguage> = ALL): String? =
        Scripts.languageOf(word) ?: langs.firstOrNull { l -> l.ask.any { it.equals(word, ignoreCase = true) } || normalize(word) in l.marks }?.code
}

/** RS-161: the language an alphabet gives, the letters counted once each. */
internal object Scripts {
    private val UKRAINIAN = setOf('і', 'ї', 'є', 'ґ')
    private val SERBIAN = setOf('ђ', 'ћ', 'џ', 'љ', 'њ', 'ј')
    private val PERSIAN = setOf('پ', 'چ', 'ژ', 'گ', 'ی', 'ک')

    @Suppress("CyclomaticComplexMethod")
    fun languageOf(text: String): String? {
        var han = false
        var cyrillic = false
        var arabic = false
        for (c in text) {
            when (Character.UnicodeScript.of(c.code)) {
                Character.UnicodeScript.HANGUL -> return "ko"
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> return "ja"
                Character.UnicodeScript.THAI -> return "th"
                Character.UnicodeScript.GREEK -> return "el"
                Character.UnicodeScript.HEBREW -> return "he"
                Character.UnicodeScript.DEVANAGARI -> return "hi"
                Character.UnicodeScript.TAMIL -> return "ta"
                Character.UnicodeScript.TELUGU -> return "te"
                Character.UnicodeScript.HAN -> han = true
                Character.UnicodeScript.CYRILLIC -> cyrillic = true
                Character.UnicodeScript.ARABIC -> arabic = true
                else -> Unit
            }
        }
        return when {
            han -> "zh"
            cyrillic -> cyrillicLanguage(text.lowercase())
            arabic -> if (text.any { it in PERSIAN }) "fa" else "ar"
            else -> null
        }
    }

    private fun cyrillicLanguage(t: String) = when {
        t.any { it in UKRAINIAN } -> "uk"
        t.any { it in SERBIAN } -> "sr"
        "бг" in t -> "bg"
        else -> "ru"
    }
}
