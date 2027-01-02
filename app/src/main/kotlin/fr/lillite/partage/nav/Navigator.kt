package fr.lillite.partage.nav

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * OA-93: the one history of the places left by a link, so that « Retour » always leads to the page
 * shown just before. Every link of the app goes through [leave]; a page chosen in the bar starts a
 * new history ([pick]). A place is a tab, or a tab and its sub-tab (« torrents/Outils »); the pages
 * open inside a place are its own [PageStack].
 *
 * Pure Kotlin, used from the main thread.
 */
class Navigator(start: String) {
    /** Where a link was touched: [from] null when it opens in the same place; [keep]: the target is itself in the history, its pages stay. */
    data class Jump(val from: String?, val keep: Boolean)

    /** The tab shown now. */
    var tab: String = start
        private set

    /** Counts the pages opened by links, to know whether a tap opened one. */
    var steps = 0
        private set
    private val subs = HashMap<String, String>()
    private val _trail = MutableStateFlow<List<String>>(emptyList())

    /** The places to go back to, the last one first to be used. */
    val trail: StateFlow<List<String>> = _trail.asStateFlow()
    private val _subAsked = MutableStateFlow<String?>(null)

    /** A place gone back to whose sub-tab must be shown again. */
    val subAsked: StateFlow<String?> = _subAsked.asStateFlow()

    private fun here() = place(tab, subs[tab])

    /** A link leads to [to] (and its sub-tab [sub]): the place left is remembered. */
    fun leave(to: String, sub: String? = null): Jump {
        if (to == tab && (sub == null || sub == subs[to])) return Jump(null, true)
        val keep = _trail.value.any { if (sub == null) tabOf(it) == to else it == place(to, sub) }
        val from = here()
        _trail.value = (_trail.value + from).takeLast(MAX)
        tab = to
        if (sub != null) subs[to] = sub
        stepped()
        return Jump(from, keep)
    }

    /** A page opened over another in the same place. */
    fun stepped() { steps++ }

    /** Back to [place]: what was opened since is forgotten. False when it is no longer in the history. */
    fun backTo(place: String): Boolean {
        val at = _trail.value.lastIndexOf(place)
        if (at < 0) return false
        _trail.value = _trail.value.take(at)
        tab = tabOf(place)
        if (place != tab) _subAsked.value = place
        return true
    }

    /** A page chosen in the bar, the rail or « Plus »: a new history starts there. */
    fun pick(next: String) {
        _trail.value = emptyList()
        _subAsked.value = null
        tab = next
    }

    /** The tab on screen, said by the main screen. */
    fun shown(now: String) { tab = now }

    /** The sub-tab on screen in [of], said by the tab. */
    fun subShown(of: String, sub: String) {
        subs[of] = sub
        // chosen by hand, the sub-tab a link had left is no longer one to go back to: it is the one shown
        // (not while another one is asked: the tab coming back says first the one it was left on)
        val waited = _subAsked.value
        if (of == tab && (waited == null || waited == place(of, sub))) _trail.value = _trail.value.dropLastWhile { it == place(of, sub) }
        if (_subAsked.value == place(of, sub)) _subAsked.value = null
    }

    /** What Android keeps while the app is closed: the place shown, then the history. */
    fun save(): List<String> = listOf(here()) + _trail.value

    /** Takes back what [save] gave, before any link opens; nothing when the app was not closed. */
    fun restore(kept: List<String>) {
        val shown = kept.firstOrNull()
        if (shown == null || steps > 0 || _trail.value.isNotEmpty()) return
        tab = tabOf(shown)
        if (shown != tab) subs[tab] = subOf(shown)
        _trail.value = kept.drop(1)
    }

    companion object {
        private const val MAX = 50
        fun place(tab: String, sub: String?) = if (sub == null) tab else "$tab/$sub"
        fun tabOf(place: String) = place.substringBefore('/')
        fun subOf(place: String) = place.substringAfter('/', "")
    }
}

/** A page a link asks a place to open ([page] empty: its first page; [query] null: what is typed there stays), see [Navigator.Jump]. */
data class PageAsk(val page: String, val query: String?, val from: String?, val keep: Boolean)

/** A link that shows [tab] as it was left, with no page asked: back leads to [from]. */
data class Arrival(val tab: String, val from: String, val keep: Boolean)
