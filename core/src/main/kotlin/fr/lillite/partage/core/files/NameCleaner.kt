package fr.lillite.partage.core.files

/**
 * Clean names for finished files (CF-49): dots and underscores between words become spaces,
 * site adverts (« www.site.com - », « [site.org] ») go away, and the user's own rules apply.
 * The extension, years, episode numbers and technical words stay: the name keeps everything
 * that identifies the release, it only becomes readable.
 */
object NameCleaner {
    /** A user rule: [find] (a regular expression when [regex]) is replaced by [replace]. */
    data class Rule(val find: String, val replace: String = "", val regex: Boolean = false)

    /** Site adverts at the start or the end of a name. */
    private val ADVERTS = listOf(
        // « www.site.com - », « [www.site.com] », « (site.org) », « {site.net} »
        Regex("(?i)^\\s*[\\[({]?\\s*(?:www\\.)?[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|net|org|info|biz|tv|to|cc|ws|me|io|co|xyz|fr|ru|se|nu|li|ch|be|ca|eu|lol|club|site|top|vip|pro|one|world|link)\\s*[\\])}]?\\s*[-–—:|_.]*\\s+"),
        Regex("(?i)\\s+[-–—|]*\\s*[\\[({]?\\s*(?:www\\.)?[a-z0-9-]+\\.(?:com|net|org|info|biz|tv|to|cc|ws|me|io|co|xyz|fr|ru|se|nu|li|ch|be|ca|eu|lol|club|site|top|vip|pro|one|world|link)\\s*[\\])}]?\\s*$"),
    )

    /** Dotted technical words kept as written: H.264, H.265, x.264… */
    private val DOTTED = Regex("(?i)^(?:.*[^\\p{L}])?[hx]$")

    /**
     * Dots between words become spaces; a dot between two numbers stays when the second one is
     * short (« 5.1 », « AAC2.0 »), as does « H.264 ».
     */
    private fun spaced(s: String): String {
        val parts = s.split('.')
        if (parts.size == 1) return s
        val out = StringBuilder(parts[0])
        for (i in 1 until parts.size) {
            val left = parts[i - 1]; val right = parts[i]
            val keep = (left.lastOrNull()?.isDigit() == true && right.isNotEmpty() && right.length <= 2 && right.all { it.isDigit() }) ||
                (DOTTED.matches(left) && right.startsWith("26"))
            out.append(if (keep || left.isEmpty() || right.isEmpty()) '.' else ' ').append(right)
        }
        return out.toString()
    }

    /** Extensions known well enough to be kept apart from the name (a dot in a title stays). */
    private val EXT = Regex("\\.([A-Za-z0-9]{1,5})$")

    /**
     * The clean name, extension kept as it was. [custom] rules run after the built-in ones.
     * Never returns an empty or hidden name: then the original is kept.
     */
    fun clean(name: String, custom: List<Rule> = emptyList(), removeAdverts: Boolean = true, spaces: Boolean = true): String {
        if (name.startsWith(".")) return name
        val m = EXT.find(name)
        val ext = m?.value.orEmpty()
        var base = if (m != null) name.substring(0, m.range.first) else name
        if (removeAdverts) {
            repeat(2) { ADVERTS.forEach { r -> base = base.replace(r, " ") } }
        }
        if (spaces) base = spaced(base.replace('_', ' '))
        for (r in custom) {
            base = runCatching {
                if (r.regex) base.replace(Regex(r.find), r.replace) else base.replace(r.find, r.replace, ignoreCase = true)
            }.getOrDefault(base)
        }
        base = base.replace(Regex("\\s{2,}"), " ").trim().trim('-', '–', '—', '.', ' ')
        val out = base + ext
        return if (base.isBlank() || out.startsWith(".")) name else out.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), " ").replace(Regex("\\s{2,}"), " ")
    }
}
