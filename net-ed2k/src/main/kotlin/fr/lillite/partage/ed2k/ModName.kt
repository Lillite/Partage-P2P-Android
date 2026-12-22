package fr.lillite.partage.ed2k

/**
 * The mod string other clients see (Hello CT_MOD_VERSION).
 *
 * Anti-leech mods (eMuleAI's Shield, and the many mods that took WiZaRd's "bad mod name scheme")
 * ban uploads to a client whose mod string looks forged: punctuation other than '.', ' ' and '-',
 * a string ending in a separator, a number followed by a letter that is not a hex digit
 * ("P2P": 'P' after '2'), or a leading '['. "Partage P2P" fails that test, so every eMuleAI
 * refused to upload to us (seen in the eMuleAI interop test, 9 Dec. 2026). The name shown keeps
 * the product's name, in a form these checks accept.
 */
object ModName {
    val DEFAULT: String get() = "Partage"

    /**
     * The mod string sent: the user's choice when anti-leech mods accept it, else [DEFAULT].
     * It always starts with [DEFAULT]: that is how two Partage P2P recognise each other at the
     * first Hello (our tags go only to them, eMuleAI penalises unknown ones), so a custom name
     * is shown after it (« Partage MonMod »).
     */
    fun shown(wanted: String?): String {
        val m = wanted.orEmpty().trim()
        if (m.isEmpty() || !accepted(m)) return DEFAULT
        return (if (isPartage(m)) m else "$DEFAULT $m").take(50).trimEnd(' ', '.', '-').ifEmpty { DEFAULT }
    }

    /** A mod string announced by Partage P2P (the default or the former "Partage P2P"). */
    fun isPartage(mod: String?): Boolean = mod != null && mod.startsWith(DEFAULT)

    /** Whether eMuleAI and the mods using WiZaRd's scheme accept [mod] (never "eMule": we are not eMule). */
    fun accepted(mod: String): Boolean {
        if (mod.contains("emule", ignoreCase = true)) return false
        if (mod.startsWith("[")) return false
        return passesScheme(mod)
    }

    /** WiZaRd's "bad mod name scheme", as eMuleAI 1.6 applies it (Shield.cpp, CheckLeecher). */
    internal fun passesScheme(m: String): Boolean {
        if (m.isEmpty()) return true
        var numberAt = -1
        var notEnd = false
        for (i in m.indices) {
            val ch = m[i]
            if (ch == '.' || ch == ' ') {
                notEnd = true
                numberAt = -1
                continue
            }
            if (ch == '-') {
                notEnd = true
                if (i + 1 < m.length && m[i + 1].isLetter()) numberAt = -1 else if (numberAt != -1) numberAt++
                continue
            }
            if (isPunct(ch) || ch.isWhitespace() || ch.isISOControl()) return false
            notEnd = false
            when {
                ch in '0'..'9' -> numberAt = i
                numberAt == i - 1 && isHex(ch) -> Unit
                numberAt != -1 -> return false
            }
        }
        return !notEnd
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun isPunct(c: Char): Boolean = when (Character.getType(c).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
        Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
        Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true
        else -> false
    }
}
