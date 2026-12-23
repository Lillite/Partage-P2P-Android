package fr.lillite.partage.core.chat

/**
 * The built-in list of unwanted words (messages of strangers, reviews of torrents), and the check
 * shared by the networks: the text is folded first (SpamTraps), so that look-alike letters, accents
 * and hidden characters do not get a word through. The user's own words come on top of the list.
 */
object SpamWords {
    val BUILT_IN = listOf("casino", "viagra", "crypto", "bitcoin", "porn", "xxx", "free download", "gagnez", "visit ")

    /** A link or an address of a site (what an unwanted message most often carries), as eMule's filter sees it. */
    val LINK = Regex("""(https?://|www\.|\.(com|net|org|ru|cn|info|biz|xyz)\b|ed2k://)""")

    /**
     * Whether [text] holds a word of the list or of [extra] (words of fewer than 3 letters are
     * ignored), or, with [links], a link (reviews: never names of files, which often carry a site).
     */
    fun unwanted(text: String, extra: List<String> = emptyList(), links: Boolean = false): Boolean {
        val t = SpamTraps.fold(text)
        if (links && LINK.containsMatchIn(t)) return true
        return (BUILT_IN + extra.map { SpamTraps.fold(it.trim()) }).any { it.length >= 3 && t.contains(it) }
    }
}
