package fr.lillite.partage.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

/**
 * Shows the page [current] while keeping the remembered state of the pages left behind: the
 * scroll position of a list, a field being typed, the sub-page opened… Without it, a list
 * that leaves the screen (to open a sub-page, another tab) is rebuilt from the top when it
 * comes back.
 *
 * [forget] says which pages start afresh each time they are opened again: their state is
 * dropped as soon as they are left (a settings sub-page opens at its top, its parent list
 * comes back where it was). [current] must be a value a Bundle can hold (String, Int…).
 */
@Composable
fun <T : Any> KeptPages(current: T, forget: (T) -> Boolean = { false }, content: @Composable (T) -> Unit) {
    val holder = rememberSaveableStateHolder()
    holder.SaveableStateProvider(current) { content(current) }
    var previous by rememberSaveable { mutableStateOf<Any?>(null) }
    LaunchedEffect(current) {
        val left = previous
        @Suppress("UNCHECKED_CAST")
        if (left != null && left != current && forget(left as T)) holder.removeState(left)
        previous = current
    }
}
