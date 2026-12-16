package fr.lillite.partage.core.chat

import fr.lillite.partage.core.i18n.Texts

/**
 * Tricks spammers use to get around word lists (CF-13): letters from other alphabets that look
 * Latin, invisible characters, shortened links, raw IP addresses, the same text from several
 * nicknames, a nickname that changes with each message. Each check returns the reason in words,
 * or null.
 */
object SpamTraps {
    private val LOOKALIKES = mapOf(
        'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'у' to 'y', 'х' to 'x', 'і' to 'i', 'ј' to 'j', 'ѕ' to 's',
        'А' to 'a', 'В' to 'b', 'Е' to 'e', 'К' to 'k', 'М' to 'm', 'Н' to 'h', 'О' to 'o', 'Р' to 'p', 'С' to 'c', 'Т' to 't', 'Х' to 'x',
        'α' to 'a', 'ο' to 'o', 'ν' to 'v', 'ρ' to 'p', 'τ' to 't', 'Ο' to 'o', 'Α' to 'a', 'Β' to 'b', 'Ε' to 'e', 'Ι' to 'i', 'Κ' to 'k',
        '0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's',
    )
    private val INVISIBLE = Regex("[\\u200B-\\u200F\\u2060-\\u2064\\uFEFF\\u00AD]")
    private val SHORTENERS = listOf("bit.ly", "tinyurl", "t.co/", "goo.gl", "is.gd", "cutt.ly", "ow.ly", "rebrand.ly", "shorturl", "rb.gy", "t.ly", "tiny.cc")
    private val IP = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{2,5})?\\b")

    /** Folded text: no invisible characters, look-alike letters made Latin, no accents, lower case. */
    fun fold(s: String): String {
        val noInvisible = INVISIBLE.replace(s, "")
        // look-alikes only inside words that also hold real Latin letters (leaves Russian text alone)
        val mixed = Regex("\\S+").replace(noInvisible) { m ->
            val w = m.value
            val hasLatin = w.any { it in 'a'..'z' || it in 'A'..'Z' }
            val hasOther = w.any { it in LOOKALIKES && !it.isDigit() && it !in "@$" }
            if (hasLatin && hasOther) w.map { LOOKALIKES[it] ?: it }.joinToString("") else w
        }
        return SpamLearner.plain(mixed)
    }

    /** A word written with look-alike letters of another alphabet, or hidden characters. */
    fun disguised(s: String): String? {
        if (INVISIBLE.containsMatchIn(s)) return Texts.get("spam.invisible")
        val w = Regex("\\S+").findAll(s).map { it.value }.firstOrNull { w ->
            w.any { it in 'a'..'z' || it in 'A'..'Z' } && w.any { it in LOOKALIKES && it.code > 127 }
        }
        return w?.let { Texts.get("spam.mixedScripts", it.take(30)) }
    }

    fun shortLink(s: String): String? = SHORTENERS.firstOrNull { s.lowercase().contains(it) }?.let { Texts.get("spam.shortLink", it) }

    /**
     * The spam-folder statistic of a reason given by these traps, the same in every language
     * (the reasons are translated, the statistics file is not), or null for another reason.
     */
    fun statOf(reason: String): String? = STATS.entries.firstOrNull { (key, _) ->
        val head = Texts.raw(key).substringBefore('{').trimEnd()
        head.isNotEmpty() && reason.startsWith(head)
    }?.value

    private val STATS = linkedMapOf(
        "spam.invisible" to "Lettres déguisées",
        "spam.mixedScripts" to "Lettres déguisées",
        "spam.sameMessage" to "Vague de spam",
        "spam.nickChanges" to "Pseudo changeant",
        "spam.ipInText" to "Adresse IP dans le texte",
        "spam.shortLink" to "Lien raccourci",
    )

    fun rawAddress(s: String): String? = IP.find(s)?.let { Texts.get("spam.ipInText", it.value) }

    /**
     * Remembers who sent what, to see one text sent by several nicknames (a wave of spam) and a
     * sender whose nickname keeps changing. Bounded memory; the session only.
     */
    class Waves(private val now: () -> Long = System::currentTimeMillis) {
        private val byText = LinkedHashMap<String, MutableSet<String>>()
        private val names = LinkedHashMap<String, MutableSet<String>>()
        private val since = HashMap<String, Long>()

        @Synchronized fun check(sender: String, nick: String, text: String): String? {
            val t = now()
            since.entries.removeIf { t - it.value > WINDOW }
            byText.keys.retainAll(since.keys); names.keys.retainAll(since.keys)
            val key = "t:" + fold(text).replace(Regex("\\s+"), " ").trim().take(200)
            val senders = byText.getOrPut(key) { HashSet() }.also { it += sender }
            since.putIfAbsent(key, t)
            val nk = "n:$sender"
            val nicks = names.getOrPut(nk) { HashSet() }.also { if (nick.isNotBlank()) it += nick }
            since.putIfAbsent(nk, t)
            while (byText.size > 2_000) byText.remove(byText.keys.first())
            while (names.size > 2_000) names.remove(names.keys.first())
            if (key.length > 12 && senders.size >= 3) return Texts.get("spam.sameMessage", senders.size)
            if (nicks.size >= 3) return Texts.get("spam.nickChanges", nicks.size)
            return null
        }

        companion object { const val WINDOW = 3_600_000L }
    }
}
