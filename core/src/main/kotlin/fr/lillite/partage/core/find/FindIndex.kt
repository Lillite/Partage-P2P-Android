package fr.lillite.partage.core.find

import fr.lillite.partage.core.normalize

/**
 * OA-33: the groups of the universal search, in the order they are shown (pages and settings
 * first), each one a quick filter.
 */
enum class FindGroup { PAGES, SETTINGS, TRANSFERS, FILES, MESSAGES, FLUX, HELP }

/**
 * OA-30: what a line found is; its group says where it is listed and which filter keeps it.
 * [inside]: a name of the user's own (a file, a transfer, a friend) is also found by a piece in
 * the middle of a word (« e02 » finds « Show.S01E02.mkv »), as before the index.
 */
enum class FindKind(val group: FindGroup, val inside: Boolean = false) {
    PAGE(FindGroup.PAGES),
    TOOL(FindGroup.PAGES),
    NETWORK(FindGroup.PAGES),
    SETTING(FindGroup.SETTINGS),
    TRANSFER(FindGroup.TRANSFERS, inside = true),
    HISTORY(FindGroup.TRANSFERS, inside = true),
    FILE(FindGroup.FILES, inside = true),
    SHARED(FindGroup.FILES, inside = true),
    FRIEND(FindGroup.MESSAGES, inside = true),
    CONVERSATION(FindGroup.MESSAGES),
    MESSAGE(FindGroup.MESSAGES),
    FEED_ITEM(FindGroup.FLUX, inside = true),
    FEED_RULE(FindGroup.FLUX),
    SAVED_SEARCH(FindGroup.FLUX),
    WISH(FindGroup.FLUX),
    HELP(FindGroup.HELP),
    GLOSSARY(FindGroup.HELP),
    NEWS(FindGroup.HELP),
}

/**
 * One thing the universal search can find (OA-30). [id] is unique in its part of the index and
 * tells the app where a tap leads; [path] is the full place shown under the title (OA-31,
 * « eMule › Réglages › Connexion › Port TCP »); [words] are extra words it is found by (the
 * page's keywords, a setting's section) and [detail] a line shown under it (a summary, a size).
 */
data class FindEntry(
    val id: String,
    val kind: FindKind,
    val title: String,
    val path: List<String> = emptyList(),
    val detail: String = "",
    val words: List<String> = emptyList(),
)

/** A line found, with its score (higher first, within its group). */
data class FindHit(val entry: FindEntry, val score: Int)

/**
 * OA-32: words that mean the same in the search (port, ports, NAT, UPnP; VPN, tunnel; limite,
 * débit, vitesse…), in French and English. A group may hold several words (« id basse »): when
 * the query holds one member, any member is accepted in its place.
 */
class FindSynonyms private constructor(private val groups: List<List<List<String>>>) {
    /** The groups that hold [phrase] (tokens already folded), each as its list of members. */
    internal fun groupsOf(phrase: List<String>): List<List<List<String>>> = groups.filter { g -> g.any { it == phrase } }

    /** The longest member length, to look for multi-word members in a query. */
    internal val longest: Int = groups.maxOfOrNull { g -> g.maxOf { it.size } } ?: 1

    companion object {
        val NONE = FindSynonyms(emptyList())

        /**
         * One group per line, members separated by commas; « # » starts a comment. Each member is
         * folded like the text searched (accents, case, plurals), so « Débits » and « debit » meet.
         */
        fun parse(text: String): FindSynonyms = FindSynonyms(
            text.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
                .map { line -> line.split(',').map { FindText.tokens(it) }.filter { it.isNotEmpty() }.distinct() }
                .filter { it.size >= 2 }.toList(),
        )
    }
}

/** OA-32: how the search folds a text into words: accents, case, punctuation and plurals left out. */
object FindText {
    /**
     * Little words left out of a query that holds others (« journal des plantages », « signaler un
     * bug », « plan de l'appli »): a line need not hold them. Still searched inside a synonym of
     * several words (« mot de passe ») and when the query holds nothing else.
     */
    val STOP: Set<String> = setOf(
        "a", "au", "aux", "d", "de", "des", "du", "en", "et", "l", "la", "le", "les", "un", "une", "pour", "par", "sur", "dans", "avec",
        "mes", "mon", "ma", "ton", "ta", "tes", "the", "of", "my", "an", "to", "for", "in", "on", "and",
    ).map(::fold).toSet()

    fun tokens(s: String): List<String> = normalize(s).split(' ').filter { it.isNotEmpty() }.map(::fold)

    /** The words of an indexed text, plus its hyphenated words joined (« Wi-Fi » is found by « wifi » too). */
    fun indexTokens(s: String): List<String> =
        if ('-' in s) (tokens(s) + tokens(s.replace("-", ""))).distinct() else tokens(s)

    /** Plurals (FR and EN): « ports », « réseaux », « débits » → « port », « reseau », « debit ». */
    fun fold(w: String): String = when {
        w.length > 4 && w.endsWith("eaux") -> w.dropLast(1)
        w.length > 4 && w.endsWith("aux") -> w.dropLast(2) + "l"
        w.length > 3 && (w.endsWith('s') || w.endsWith('x')) && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }

    /** Whether [a] and [b] differ by at most one letter (added, left out, changed or two swapped). */
    fun oneEdit(a: String, b: String): Boolean {
        val la = a.length
        val lb = b.length
        if (a == b) return true
        if (kotlin.math.abs(la - lb) > 1) return false
        var i = 0
        while (i < la && i < lb && a[i] == b[i]) i++
        return when {
            // changed, or two letters swapped
            la == lb -> a.regionMatches(i + 1, b, i + 1, la - i - 1) ||
                (i + 1 < la && a[i] == b[i + 1] && a[i + 1] == b[i] && a.regionMatches(i + 2, b, i + 2, la - i - 2))

            la > lb -> a.regionMatches(i + 1, b, i, lb - i)

            else -> b.regionMatches(i + 1, a, i, la - i)
        }
    }
}

/**
 * The index of the universal search (OA-30 to OA-35): entries folded once, kept by parts so a
 * part (the transfers, the friends…) is replaced alone when it changes. Immutable: built and
 * searched off the main thread, swapped whole.
 */
class FindIndex private constructor(
    private val parts: Map<String, List<Prepared>>,
    private val synonyms: FindSynonyms,
) {
    private class Prepared(val entry: FindEntry, val title: Array<String>, val rest: Array<String>)

    val size: Int get() = parts.values.sumOf { it.size }

    /** The same index with [part] replaced by [entries] (OA-35: updated by parts). */
    fun withPart(part: String, entries: List<FindEntry>): FindIndex =
        FindIndex(parts + (part to entries.map(::prepare)), synonyms)

    fun withSynonyms(s: FindSynonyms): FindIndex = FindIndex(parts, s)

    /**
     * The lines that hold every word of [query] (OA-32: in any order, a word typed in part, one
     * letter wrong in a word of 4 letters or more, a synonym), grouped in the order of
     * [FindGroup] and best first in each group, at most [perGroup] per group. [groups]: the quick
     * filters (all when empty).
     */
    fun search(query: String, groups: Set<FindGroup> = emptySet(), perGroup: Int = 40): List<FindHit> {
        val slots = slots(FindText.tokens(query))
        if (slots.isEmpty()) return emptyList()
        val found = ArrayList<FindHit>()
        for (list in parts.values) {
            for (p in list) {
                if (groups.isNotEmpty() && p.entry.kind.group !in groups) continue
                val s = score(p, slots)
                if (s > 0) found += FindHit(p.entry, s)
            }
        }
        return found.groupBy { it.entry.kind.group }.toSortedMap()
            .flatMap { (_, hits) -> hits.sortedWith(compareByDescending<FindHit> { it.score }.thenBy { it.entry.title.length }).take(perGroup) }
    }

    /** Each word of the query, or a multi-word member of a synonym group, with what may stand for it. */
    private fun slots(q: List<String>): List<List<List<String>>> {
        val out = ArrayList<List<List<String>>>()
        var i = 0
        while (i < q.size) {
            var taken = 0
            for (n in minOf(synonyms.longest, q.size - i) downTo 1) {
                val phrase = q.subList(i, i + n)
                val gs = synonyms.groupsOf(phrase)
                if (gs.isNotEmpty()) {
                    out += (listOf(phrase) + gs.flatten()).distinct()
                    taken = n
                    break
                }
            }
            if (taken == 0) {
                if (q[i] !in FindText.STOP || q.all { it in FindText.STOP }) out += listOf(listOf(q[i]))
                taken = 1
            }
            i += taken
        }
        return out
    }

    private fun score(p: Prepared, slots: List<List<List<String>>>): Int {
        var total = 0
        for (alts in slots) {
            var best = 0
            for ((n, alt) in alts.withIndex()) {
                var s = altScore(p, alt)
                // the words typed (first) count a little more than their synonyms
                if (n > 0 && s > 1) s -= 1
                if (s > best) best = s
            }
            if (best == 0) return 0
            total += best
        }
        return total
    }

    /** Every word of [alt] found in [p] (0 when one is missing), the title's counting more. */
    private fun altScore(p: Prepared, alt: List<String>): Int {
        var s = 0
        val inside = p.entry.kind.inside
        for (w in alt) {
            val t = maxOf(WEIGHT_TITLE * word(w, p.title, inside), word(w, p.rest, false))
            if (t == 0) return 0
            s += t
        }
        return s
    }

    /** 3: the same word; 2: the start of a word (typed in part); 1: one letter wrong. */
    private fun word(q: String, words: Array<String>, inside: Boolean): Int {
        var best = 0
        for (t in words) {
            val s = when {
                t == q -> 3

                q.length >= 2 && t.startsWith(q) -> 2

                // a whole word only: a letter wrong in the start of a longer word finds too much (« port » would find « protection »)
                q.length >= TYPO_MIN && FindText.oneEdit(q, t) -> 1

                inside && q.length >= INSIDE_MIN && t.contains(q) -> 1

                else -> 0
            }
            if (s > best) best = s
            if (best == 3) break
        }
        return best
    }

    private fun prepare(e: FindEntry) = Prepared(
        e,
        FindText.indexTokens(e.title).toTypedArray(),
        (e.path + e.words + e.detail).flatMap { FindText.indexTokens(it) }.distinct().toTypedArray(),
    )

    companion object {
        /** A word of the title weighs more than a word of its place or summary. */
        private const val WEIGHT_TITLE = 2

        /** Below 4 letters, a letter wrong finds too much (« vpn » would find « vpm », « upn »…). */
        private const val TYPO_MIN = 4

        /** A piece in the middle of a word, for the user's own names (FindKind.inside). */
        private const val INSIDE_MIN = 3

        val EMPTY = FindIndex(emptyMap(), FindSynonyms.NONE)
    }
}

/** OA-33: the recent searches, newest first, without repeats, at most [MAX]. */
object FindRecent {
    const val MAX = 10

    fun add(recent: List<String>, query: String): List<String> {
        val q = query.trim()
        if (FindText.tokens(q).isEmpty()) return recent
        val key = normalize(q)
        return (listOf(q) + recent.filterNot { normalize(it) == key }).take(MAX)
    }
}

/**
 * OA-33/OA-34: the recent searches of « Rechercher partout », in their own private file on the
 * phone (like the search history): never in the settings, so never in a diagnostic, a report,
 * the settings history or « Ce que j'ai changé ».
 */
class FindRecentList(private val file: java.io.File?) {
    private val _items = kotlinx.coroutines.flow.MutableStateFlow(load())
    val items: kotlinx.coroutines.flow.StateFlow<List<String>> get() = _items

    fun add(query: String) = change { FindRecent.add(it, query.replace(Regex("[\\r\\n]+"), " ")) }

    fun clear() = change { emptyList() }

    private fun change(f: (List<String>) -> List<String>) = synchronized(this) {
        val next = f(_items.value)
        if (next == _items.value) return@synchronized
        _items.value = next
        val out = file ?: return@synchronized
        runCatching { fr.lillite.partage.core.security.PrivateStore.writeText(out, next.joinToString("") { it + "\n" }) }
            .onFailure { fr.lillite.partage.core.Journal.w("Recherche", "Recherches récentes non enregistrées : ${it.message}") }
    }

    private fun load(): List<String> = runCatching {
        file?.takeIf { it.exists() }?.let { fr.lillite.partage.core.security.PrivateStore.readLines(it) }.orEmpty().filter { it.isNotBlank() }
    }.getOrDefault(emptyList()).take(FindRecent.MAX)
}
