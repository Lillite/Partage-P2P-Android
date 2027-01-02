package fr.lillite.partage.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import fr.lillite.partage.core.normalize
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * OA-31: the setting a line of « Rechercher partout » leads to. The page opens at its single
 * place, scrolls to the line of that title and shows it highlighted for [SHOW_MS]; then the mark
 * goes away. [page] is the route of the page (« emule », « display »…), for the long lists that
 * must scroll until the line is built ([FindSeek]).
 */
object FindMark {
    data class Target(val title: String, val page: String, val serial: Long, val at: Long = System.currentTimeMillis())

    private val _target = MutableStateFlow<Target?>(null)
    val target: StateFlow<Target?> = _target.asStateFlow()

    /** The serial of the target whose line is on screen (a long list stops scrolling then). */
    private val _found = MutableStateFlow(0L)
    val found: StateFlow<Long> = _found.asStateFlow()

    private var serial = 0L

    /** The highlight, then the mark fades in [FADE_MS]. */
    const val SHOW_MS = 2_000L
    const val FADE_MS = 400

    /** A long list gives up after this many screens without the line (a title the page does not show). */
    const val MAX_SCREENS = 60

    /** A target no line took in this time is forgotten (a line hidden, in expert mode only…). */
    const val EXPIRE_MS = 8_000L

    fun ask(title: String, page: String) {
        _target.value = Target(title, page, ++serial)
    }

    fun seen(t: Target) {
        _found.value = t.serial
    }

    fun done(t: Target) {
        if (_target.value?.serial == t.serial) _target.value = null
    }

    /** Still waiting for its line. */
    fun fresh(t: Target, now: Long = System.currentTimeMillis()): Boolean = now - t.at < EXPIRE_MS

    /**
     * The same title, whatever its accents, case and spaces. A title of the index that holds a
     * value (« Thème : … ») is matched by what comes before it (« Thème : Clair »).
     */
    fun matches(title: String, t: Target): Boolean {
        val shown = normalize(title.trim())
        val asked = t.title.substringBefore('…').trim()
        val start = normalize(asked)
        // a whole word: « Thème : … » finds « Thème : Clair », never « Thèmes »
        return if ('…' in t.title) start.isNotEmpty() && (shown == start || shown.startsWith("$start ")) else shown == start
    }
}

/**
 * The route of the page shown (« emule », « display »…), given by the page hosts: a line marks
 * itself only for a target of its own page (a title can be on two pages). Null: any page.
 */
val LocalFindPage = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/** Set on the line highlighted by [findMark], for the tests and TalkBack. */
val FindMarked = SemanticsPropertyKey<Boolean>("FindMarked")
var SemanticsPropertyReceiver.findMarked by FindMarked

/**
 * OA-31: the line of a setting called [title]: when « Rechercher partout » leads to it, it is
 * brought into view and highlighted for two seconds.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.findMark(title: String): Modifier = composed {
    val t by FindMark.target.collectAsState()
    val page = LocalFindPage.current
    val mine = t?.takeIf { (page == null || page == it.page) && FindMark.fresh(it) && FindMark.matches(title, it) }
    if (mine == null) {
        Modifier
    } else {
        val request = remember { BringIntoViewRequester() }
        val alpha = remember(mine.serial) { Animatable(1f) }
        val color = MaterialTheme.colorScheme.primaryContainer
        LaunchedEffect(mine.serial) {
            FindMark.seen(mine)
            // once laid out: the lists around it scroll so that it shows whole
            withFrameNanos { }
            request.bringIntoView()
            delay(FindMark.SHOW_MS)
            alpha.animateTo(0f, tween(FindMark.FADE_MS))
            FindMark.done(mine)
        }
        Modifier.bringIntoViewRequester(request).background(color.copy(alpha = alpha.value)).semantics { findMarked = true }
    }
}

/**
 * OA-31: a long list (LazyColumn) of the page [page] builds only the lines on screen: it scrolls,
 * a screen at a time from the top, until the line asked is built (its [findMark] then brings it
 * into view), or gives up at the end of the list.
 */
@Composable
fun FindSeek(state: LazyListState, page: String) {
    val t by FindMark.target.collectAsState()
    val mine = t?.takeIf { it.page == page && FindMark.fresh(it) } ?: return
    LaunchedEffect(mine.serial) {
        withFrameNanos { }
        if (FindMark.found.value == mine.serial) return@LaunchedEffect
        state.scrollToItem(0)
        var screens = 0
        while (FindMark.found.value != mine.serial && state.canScrollForward && screens < FindMark.MAX_SCREENS) {
            withFrameNanos { }
            if (FindMark.found.value == mine.serial) break
            state.scrollBy(state.layoutInfo.viewportSize.height.coerceAtLeast(1) * SEEK_STEP)
            screens++
        }
        withFrameNanos { }
        // no line of that title here: forgotten, so it never takes the list again nor marks another page
        if (FindMark.found.value != mine.serial) FindMark.done(mine)
    }
}

/** Less than a screen per step, so that no line is skipped between two frames. */
private const val SEEK_STEP = 0.8f

/**
 * OA-31, OA-36: « Rechercher partout » for the whole app, opened from the top of the Réglages, a
 * network's Réglages (limited to it), the icon, or again by « Retour » (the Accueil keeps its own).
 * Shown once the app has [started] (never over the first windows).
 */
@Composable
fun FindHost(vm: fr.lillite.partage.MainViewModel, started: Boolean, openTab: (String) -> Unit) {
    val ask by vm.findAsk.collectAsState()
    fr.lillite.partage.security.heldWhileLocked(ask?.takeIf { started }) { it.serial }?.let { a ->
        androidx.compose.runtime.key(a.serial) {
            UniversalSearch(vm, openTab, a.query, a.scope, a.filters) { vm.findClosed() }
        }
    }
    val back by vm.findReturn.collectAsState()
    back?.let { r ->
        // the tab the result opened, once it is shown: leaving it forgets the return (FindBack)
        LaunchedEffect(r.serial) {
            delay(RETURN_AT_MS)
            vm.findReturnAt(vm.tabNow)
        }
    }
}

/**
 * OA-31: « Retour » on the page a result opened comes back to the search, with the same input.
 * Composed after the page ([page]): its callback comes after the page's own ones, so it is the one
 * called; a page changed by the user (another page, another tab, a sub-page) forgets it.
 */
@Composable
fun FindBack(vm: fr.lillite.partage.MainViewModel, page: String) {
    val back by vm.findReturn.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val press = rememberBackPress()
    back?.let { r ->
        androidx.compose.runtime.key(r.serial, page) {
            androidx.activity.compose.BackHandler {
                vm.findReturnUsed()
                vm.openFind(r.query, r.scope, r.filters)
                // OA-93: the page the result opened is closed behind the search, which closes on the page it was opened from
                if (r.steps != vm.nav.steps) scope.launch {
                    repeat(2) { androidx.compose.runtime.withFrameNanos { } }
                    press()
                }
            }
        }
    }
}

/** By then the result's tab is the one shown (its page is built over two frames, PF-C11). */
private const val RETURN_AT_MS = 300L
