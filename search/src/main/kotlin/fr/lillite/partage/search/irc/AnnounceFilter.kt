package fr.lillite.partage.search.irc

/**
 * LF-21: which announces are added, as autodl-irssi's filters read them: names matched with « * »
 * and « ? » over the whole name, case ignored (match-releases, except-releases), categories
 * (match-categories), and a size between [minSize] and [maxSize] bytes. An empty list lets all pass.
 */
data class AnnounceFilter(
    val match: List<String> = emptyList(),
    val except: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val minSize: Long? = null,
    val maxSize: Long? = null,
) {
    fun accepts(a: AutodlAnnounces.Announce): Boolean {
        val name = a.torrentName
        val size = a.size
        val sizeOk = (minSize == null || (size != null && size >= minSize)) && (maxSize == null || (size != null && size <= maxSize))
        return name.isNotEmpty() && sizeOk && (match.isEmpty() || match.any { wild(it, name) }) && except.none { wild(it, name) } &&
            (categories.isEmpty() || categories.any { wild(it, a.category) })
    }

    companion object {
        /** A comma list as the user writes it (« *.1080p.*, show.name.* »). */
        fun list(s: String): List<String> = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        fun wild(pattern: String, s: String): Boolean {
            val re = pattern.trim().split('*').joinToString(".*") { part -> part.split('?').joinToString(".") { Regex.escape(it) } }
            return Regex("^$re$", RegexOption.IGNORE_CASE).matches(s)
        }
    }
}
