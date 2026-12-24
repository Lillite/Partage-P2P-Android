package fr.lillite.partage.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration

/**
 * GE-6 (lot L): the keyboard shortcuts of the transfer lists, with a keyboard or a mouse (tablet,
 * DeX, Chromebook). A field being typed in keeps its keys: the lists read them after it.
 */
object ListKeys {
    enum class Action { SEARCH, SELECT_ALL, PAUSE_OR_RESUME, DELETE, END_SELECTION }

    /** What [key] does in a list, with Ctrl held or not, while a selection is on or not; null when it does nothing. */
    fun action(key: Key, ctrl: Boolean, selecting: Boolean): Action? = when {
        ctrl && key == Key.F -> Action.SEARCH
        ctrl && key == Key.A -> Action.SELECT_ALL
        ctrl -> null
        selecting && key == Key.Spacebar -> Action.PAUSE_OR_RESUME
        selecting && (key == Key.Delete || key == Key.Backspace) -> Action.DELETE
        selecting && key == Key.Escape -> Action.END_SELECTION
        else -> null
    }
}

/**
 * GE-6: with a physical keyboard, the list holds the keyboard focus from its first image, so its
 * shortcuts work before any touch. Without a keyboard, nothing changes.
 */
@Composable
fun Modifier.keyboardFocusHere(): Modifier {
    if (LocalConfiguration.current.keyboard == Configuration.KEYBOARD_NOKEYS) return this
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // focusTarget, not focusable: it holds the focus without becoming one big item for TalkBack
    return focusRequester(focus).focusTarget()
}
