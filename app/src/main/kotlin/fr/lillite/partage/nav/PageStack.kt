package fr.lillite.partage.nav

/**
 * OA-93: the pages open in one place (Réglages, a network's Réglages or Outils, the Accueil), one
 * over the other. Empty: the first page of the place. A page opened from another place remembers it
 * ([Entry.from]): closing it goes back there. Pure Kotlin, kept as one text ([encode]).
 */
data class PageStack(val entries: List<Entry> = emptyList(), private val next: Int = 1) {
    /** One page open ([page] empty: the first page of the place, asked from elsewhere). */
    data class Entry(val serial: Int, val page: String, val from: String? = null, val query: String = "")

    /** What « Retour » leaves: the pages still open, and the place to go [to] (null: stay here). */
    data class Back(val stack: PageStack, val to: String?)

    /** The page on screen, empty for the first page of the place. */
    val shown: String get() = entries.lastOrNull()?.page.orEmpty()
    val query: String get() = entries.lastOrNull()?.query.orEmpty()

    /** One key per page open, the first page of the place first: the scroll position of each is kept under it. */
    val keys: List<String>
        get() = listOf("") + entries.mapIndexed { i, e -> if (i == 0 && e.page.isEmpty() && e.query.isEmpty()) "" else "${e.serial}:${e.page}" }

    /** [page] opened from the page on screen. */
    fun open(page: String) = asked(page, null, keep = true)

    /** [page] asked by a link: over the pages open when it comes from here or when they will be gone back to ([keep]), else in their place. */
    fun asked(page: String, from: String?, keep: Boolean, query: String = ""): PageStack {
        val sameShown = page == shown && (query.isEmpty() || query == this.query)
        if (from == null && sameShown) return this
        val under = if (from == null || keep) entries else emptyList()
        return PageStack((under + Entry(next, page, from, query)).takeLast(MAX), next + 1)
    }

    /** The place shown as it was left, from [from]: back from the page on screen leads there. */
    fun arrived(from: String, keep: Boolean): PageStack {
        val top = entries.lastOrNull() ?: return this
        return if (keep) PageStack(entries + top.copy(serial = next, from = from), next + 1) else copy(entries = entries.dropLast(1) + top.copy(from = from))
    }

    /** « Retour », [trail] being the history ([Navigator.trail]): only the place left last is gone back to. */
    fun back(trail: List<String>): Back {
        var left = entries
        while (left.isNotEmpty()) {
            val top = left.last()
            left = left.dropLast(1)
            if (top.from != null && top.from == trail.lastOrNull()) return Back(copy(entries = left), top.from)
            // its place is forgotten and the same page is under it: one more, a « Retour » always changes something
            if (top.from == null || left.lastOrNull()?.page.orEmpty() != top.page) return Back(copy(entries = left), null)
        }
        return Back(this, null)
    }

    fun canBack(trail: List<String>): Boolean = back(trail).let { it.to != null || it.stack != this }

    fun encode(): String = (listOf(next.toString()) + entries.map { e -> listOf(e.serial, e.page, e.from.orEmpty(), e.query.replace('\n', ' ')).joinToString("\t") }).joinToString("\n")

    companion object {
        private const val MAX = 50
        private const val FIELDS = 4

        fun decode(text: String): PageStack {
            val lines = text.split('\n')
            val entries = lines.drop(1).mapNotNull { l ->
                val f = l.split("\t", limit = FIELDS)
                if (f.size < FIELDS) null else Entry(f[0].toIntOrNull() ?: 0, f[1], f[2].ifEmpty { null }, f[3])
            }
            return PageStack(entries, lines.first().toIntOrNull() ?: 1)
        }
    }
}
