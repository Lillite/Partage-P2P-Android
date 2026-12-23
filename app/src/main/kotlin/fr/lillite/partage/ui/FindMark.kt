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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * OA-31: the setting a line of « Rechercher partout » leads to. The page opens at its single
 * place, scrolls to the line of that title and shows it highlighted for [SHOW_MS]; then the mark
 * goes away. [page] is the route of the page (« emule », « display »…), for the long lists that
 * must scroll until the line is built ([FindSeek]).
 */
object FindMark {
    data class Target(val title: String, val page: String, val serial: Long)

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

    fun ask(title: String, page: String) {
        _target.value = Target(title, page, ++serial)
    }

    fun seen(t: Target) {
        _found.value = t.serial
    }

    fun done(t: Target) {
        if (_target.value?.serial == t.serial) _target.value = null
    }

    /** The same title, whatever its accents, case and spaces. */
    fun matches(title: String, t: Target): Boolean = normalize(title.trim()) == normalize(t.title.trim())
}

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
    val mine = t?.takeIf { FindMark.matches(title, it) }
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
            runCatching { request.bringIntoView() }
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
    val mine = t?.takeIf { it.page == page } ?: return
    LaunchedEffect(mine.serial) {
        withFrameNanos { }
        if (FindMark.found.value == mine.serial) return@LaunchedEffect
        state.scrollToItem(0)
        repeat(FindMark.MAX_SCREENS) {
            withFrameNanos { }
            if (FindMark.found.value == mine.serial || !state.canScrollForward) return@LaunchedEffect
            val screen = state.layoutInfo.viewportSize.height.coerceAtLeast(1)
            state.scrollBy(screen * SEEK_STEP)
        }
    }
}

/** Less than a screen per step, so that no line is skipped between two frames. */
private const val SEEK_STEP = 0.8f

/**
 * OA-31, OA-36: « Rechercher partout » for the whole app, opened from the Accueil, the top of the
 * Réglages, a network's Réglages (limited to it) or the icon; and « Retour » on the page a result
 * opened, which comes back to the search with the same input.
 *
 * The return is the first « Retour » after the page is built: its callback is added once that
 * page's own ones are (they would be called first otherwise). A sub-page opened from there adds
 * its own after it, and goes back to the page first. Changing page by the bar forgets it.
 */
@Composable
fun FindHost(vm: fr.lillite.partage.MainViewModel, openTab: (String) -> Unit) {
    val ask by vm.findAsk.collectAsState()
    ask?.let { a ->
        androidx.compose.runtime.key(a.serial) {
            UniversalSearch(vm, openTab, a.query, a.scope) { vm.findClosed() }
        }
    }
    val back by vm.findReturn.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val r = back ?: return
    androidx.compose.runtime.DisposableEffect(r.serial) {
        val callback = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                vm.findReturnUsed()
                vm.openFind(r.query, r.scope)
            }
        }
        val added = scope.launch {
            // the page opened is built over two frames (PF-C11), then its own « Retour » are in place
            delay(RETURN_AFTER_MS)
            dispatcher.addCallback(owner, callback)
            callback.isEnabled = true
        }
        onDispose {
            added.cancel()
            callback.remove()
        }
    }
}

/** After this, the page a result opened has added its own « Retour » (two frames are about 35 ms). */
private const val RETURN_AFTER_MS = 300L
