package fr.lillite.partage.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.nav.Navigator
import fr.lillite.partage.nav.PageRegistry
import fr.lillite.partage.nav.PageStack

/** OA-93: the pages open in one place, and what opens and closes them. */
internal class OpenPages(private val vm: MainViewModel, state: MutableState<PageStack>) {
    var stack by state
        private set

    private fun change(next: PageStack) {
        if (next == stack) return
        vm.nav.stepped()
        stack = next
    }

    fun open(page: String) = change(stack.open(page))
    fun asked(page: String, from: String?, keep: Boolean, query: String = "") = change(stack.asked(page, from, keep, query))
    fun arrived(from: String, keep: Boolean) { stack = stack.arrived(from, keep) }

    fun back() {
        val b = stack.back(vm.nav.trail.value)
        stack = b.stack
        b.to?.let { vm.goBackTo(it) }
    }
}

/** The pages open in a place of [tab], kept across rotations and when the app is closed by Android. */
@Composable
internal fun rememberOpenPages(vm: MainViewModel, tab: String): OpenPages {
    val state = rememberSaveable(stateSaver = Saver({ it.encode() }, { PageStack.decode(it) })) { mutableStateOf(PageStack()) }
    val pages = remember(state) { OpenPages(vm, state) }
    val arrival by vm.arrival.collectAsState()
    LaunchedEffect(arrival) { arrival?.takeIf { it.tab == tab }?.let { pages.arrived(it.from, it.keep) } }
    return pages
}

/**
 * OA-93: the pages of Recherche and Flux shown as a window over them. [shown] is the one on screen
 * (null: none), also when a button of the tab opened it; [show] puts one there, or none. Returns what
 * to call when a window closes: back to the place that asked for it, the window under it kept for later.
 */
@Composable
internal fun rememberAskedWindows(vm: MainViewModel, tab: String, shown: String?, show: (String?) -> Unit): () -> Unit {
    val pages = rememberOpenPages(vm, tab)
    val asked by vm.networkPage.collectAsState()
    LaunchedEffect(asked) {
        val r = asked?.takeIf { it.tab == tab } ?: return@LaunchedEffect
        val page = r.route?.let { PageRegistry.resolve(it)?.id }.orEmpty()
        if (shown != null) pages.open(shown)
        pages.asked(page, r.from, r.keep)
        show(page)
        vm.networkPageShown(r.serial)
    }
    val arrival by vm.arrival.collectAsState()
    LaunchedEffect(arrival) {
        val a = arrival?.takeIf { it.tab == tab } ?: return@LaunchedEffect
        if (shown != null && pages.stack.shown.isEmpty()) {
            pages.open(shown)
            pages.arrived(a.from, a.keep)
        }
    }
    return {
        pages.back()
        show(pages.stack.shown.ifEmpty { null })
    }
}

/** Shows the last page of [stack]; those under it, and the first page, come back where they were left. A closed page is forgotten. */
@Composable
internal fun KeptStack(stack: PageStack, content: @Composable (String) -> Unit) {
    val holder = rememberSaveableStateHolder()
    val keys = stack.keys
    holder.SaveableStateProvider(keys.last()) { content(stack.shown) }
    var known by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(keys) {
        known.split('\n').filter { it !in keys }.forEach(holder::removeState)
        known = keys.joinToString("\n")
    }
}

/** OA-93: the history knows the sub-tab shown in [tab], and [show]s again the one gone back to. */
@Composable
internal fun SubTabHistory(vm: MainViewModel, tab: String, shown: String, show: (String) -> Unit) {
    LaunchedEffect(shown) { vm.nav.subShown(tab, shown) }
    val asked by vm.nav.subAsked.collectAsState()
    LaunchedEffect(asked) {
        asked?.takeIf { Navigator.tabOf(it) == tab }?.let {
            show(Navigator.subOf(it))
            // seen, even when it was already the one shown: not asked again the next time the tab comes back
            vm.nav.subShown(tab, Navigator.subOf(it))
        }
    }
}

/** The arrow at the top of a page does what the back gesture does, whatever the page. */
@Composable
internal fun rememberBackPress(): () -> Unit {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    return { dispatcher?.onBackPressed() }
}
