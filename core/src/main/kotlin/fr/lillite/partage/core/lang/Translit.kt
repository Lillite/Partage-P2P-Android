package fr.lillite.partage.core.lang

/**
 * RS-173: a word between the Latin and the Cyrillic alphabets, as torrent names write Russian
 * and Ukrainian titles in Latin letters (« Brat », « Ironiya sudby ») and the other way round. One
 * spelling each way, the usual one of release names (zh, kh, ts, ch, sh, shch, yu, ya); the search
 * asks it as a whole word, after the words typed, when they found few torrents. An English word
 * with c, h, j, q, w or x written alone is not spelled in Cyrillic; many others are (« video »,
 * « data »), which is why the spelling only comes after the words typed. Only words of
 * [MIN_LETTERS] letters or more, all in one of the two alphabets, are spelled over.
 * Text given here is already normalized (lower case, no accents: « ё » is « е », « й » is « и »).
 */
object Translit {
    /** Letters a word needs before it is spelled in the other alphabet. */
    const val MIN_LETTERS = 4

    /** The other spelling of the normalized [word], or null (too short, mixed, or in another alphabet). */
    fun other(word: String): String? {
        if (word.length < MIN_LETTERS) return null
        return when {
            word.all { it in 'a'..'z' } -> toCyrillic(word)
            word.all { it in CYRILLIC } -> toLatin(word)
            else -> null
        }?.takeIf { it != word && it.isNotEmpty() }
    }

    private fun toLatin(word: String): String {
        // « -ий » and « -ый » (« и » once normalized) end as release names write them: « -iy », « -y »
        val (stem, end) = when {
            word.endsWith("ии") -> word.dropLast(2) to "iy"
            word.endsWith("ыи") -> word.dropLast(2) to "y"
            else -> word to ""
        }
        return buildString { stem.forEach { append(TO_LATIN[it] ?: it.toString()) } } + end
    }

    /** Null when the word holds a letter the usual spelling of Russian never writes alone (c, h, j, q, w, x): an English word. */
    private fun toCyrillic(word: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < word.length) {
            val hit = LATIN_GROUPS.firstOrNull { word.startsWith(it.first, i) }
            if (hit != null) {
                out.append(hit.second)
                i += hit.first.length
            } else {
                // « y » after a vowel is « й » (written « и » once normalized), else « ы »
                val y = word[i] == 'y' && out.isNotEmpty() && out.last() in VOWELS
                out.append(if (y) "и" else LATIN_LETTERS[word[i]] ?: return null)
                i++
            }
        }
        return out.toString()
    }

    private const val VOWELS = "аеиоуыэюя"

    /** The Cyrillic letters of Russian and Ukrainian, normalized (« й » and « ё » have lost their marks). */
    private const val CYRILLIC = "абвгдежзиклмнопрстуфхцчшщъыьэюяієґ"

    private val TO_LATIN: Map<Char, String> = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r",
        'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh",
        'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        'і' to "i", 'є' to "ye", 'ґ' to "g",
    )

    /** Groups of Latin letters read first, the longest first. */
    private val LATIN_GROUPS: List<Pair<String, String>> = listOf(
        "shch" to "щ", "sch" to "щ", "zh" to "ж", "kh" to "х", "ts" to "ц", "ch" to "ч", "sh" to "ш",
        "yu" to "ю", "ya" to "я", "yo" to "е", "ye" to "е",
    )

    private val LATIN_LETTERS: Map<Char, String> = mapOf(
        'a' to "а", 'b' to "б", 'v' to "в", 'g' to "г", 'd' to "д", 'e' to "е", 'z' to "з", 'i' to "и",
        'k' to "к", 'l' to "л", 'm' to "м", 'n' to "н", 'o' to "о", 'p' to "п", 'r' to "р", 's' to "с",
        't' to "т", 'u' to "у", 'f' to "ф", 'y' to "ы",
    )
}
