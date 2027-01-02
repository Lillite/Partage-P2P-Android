package fr.lillite.partage.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Where a past search was made: the file search (with its networks) or the works search (media databases). */
enum class SearchKind { FILES, WORKS }

data class PastSearch(
    val text: String,
    val kind: SearchKind = SearchKind.FILES,
    val emule: Boolean = true,
    val bittorrent: Boolean = true,
    /** eMule's search mode: all, server, global, kad. */
    val mode: String = "all",
    val at: Long = System.currentTimeMillis(),
    /** OE-61: the exact search it was run as (an [ExactMode] name, « case », « accents » after a « + »), "" when not exact. */
    val exact: String = "",
) {
    /** The same search, whatever its networks: one line in the history. */
    val key: String get() = kind.name + "\u0000" + normalize(text)
}

/**
 * The searches typed, newest first, kept on the phone only (never in a diagnostic or a report).
 * Each one can be removed, or all of them; [enabled] false records nothing more.
 */
class SearchHistory(private val file: File?, private val max: Int = 300) {
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<PastSearch>> = _items.asStateFlow()

    @Volatile var enabled: Boolean = true

    /**
     * RS-143: told the searches about to leave the history (taken out, cleared, or pushed out by
     * newer ones), before they are gone from memory and from the file: what depends on them is
     * settled first, and a stop in between leaves them in the history.
     */
    @Volatile var onForget: ((List<PastSearch>) -> Unit)? = null

    fun add(s: PastSearch) {
        if (!enabled || s.text.isBlank()) return
        val clean = s.copy(text = s.text.trim().replace(Regex("[\\t\\r\\n]+"), " ").take(500))
        change { list -> (listOf(clean) + list.filter { it.key != clean.key }).take(max) }
    }

    fun remove(s: PastSearch) = change { list -> list.filter { it.key != s.key } }

    fun clear() = change { emptyList() }

    /** Past searches that start with or contain [text] (all of them when blank), those of [kind] first. */
    fun suggest(text: String, kind: SearchKind, limit: Int = 8): List<PastSearch> {
        val n = normalize(text.trim())
        val list = _items.value.filter { n.isEmpty() || normalize(it.text).contains(n) }
        return list.sortedWith(compareBy({ it.kind != kind }, { !normalize(it.text).startsWith(n) })).take(limit)
    }

    private fun change(f: (List<PastSearch>) -> List<PastSearch>) = synchronized(this) {
        val next = f(_items.value)
        val kept = next.mapTo(HashSet()) { it.key }
        _items.value.filter { it.key !in kept }.takeIf { it.isNotEmpty() }?.let { gone -> runCatching { onForget?.invoke(gone) } }
        _items.value = next
        save()
    }

    private fun load(): List<PastSearch> = runCatching {
        file?.takeIf { it.exists() }?.let { fr.lillite.partage.core.security.PrivateStore.readLines(it) }?.mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 6) return@mapNotNull null
            PastSearch(p[5], runCatching { SearchKind.valueOf(p[1]) }.getOrDefault(SearchKind.FILES), p[2] == "1", p[3] == "1", p[4], p[0].toLongOrNull() ?: 0, p.getOrNull(6).orEmpty())
        }
    }.getOrNull().orEmpty().take(max)

    private fun save() {
        val f = file ?: return
        runCatching {
            fr.lillite.partage.core.security.PrivateStore.writeText(f, _items.value.joinToString("") { s ->
                listOf(s.at.toString(), s.kind.name, if (s.emule) "1" else "0", if (s.bittorrent) "1" else "0", s.mode, s.text, s.exact).joinToString("\t") + "\n"
            })
        }.onFailure { Journal.w("Recherche", "Historique non enregistré : ${it.message}") }
    }
}
