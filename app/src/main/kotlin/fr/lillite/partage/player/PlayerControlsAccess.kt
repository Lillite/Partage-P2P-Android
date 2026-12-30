package fr.lillite.partage.player

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import fr.lillite.partage.R

/**
 * AL-6: « Afficher les commandes » over the whole picture, for TalkBack, Switch Access and the
 * keyboard, which a tap handler alone does not reach. It takes no touch: the gestures stay below.
 */
@Composable
internal fun ControlsSwitch(o: Overlay) {
    val label = stringResource(if (o.controls) R.string.al_masquer_commandes else R.string.al_afficher_commandes)
    val focus = remember { FocusRequester() }
    // the button that had the focus is gone with the controls: the keys come here
    LaunchedEffect(o.controls) { if (!o.controls) runCatching { focus.requestFocus() } }
    Box(
        Modifier.fillMaxSize().testTag("lecteur-commandes")
            .semantics {
                contentDescription = label
                role = Role.Button
                onClick {
                    o.controls = !o.controls
                    true
                }
            }
            .focusRequester(focus)
            .onKeyEvent {
                // controls already there: the arrows and Enter go to « Lecture », Tab moves on by itself
                val leaves = o.controls && it.key == Key.Tab
                if (it.type != KeyEventType.KeyDown || it.key !in REVEAL_KEYS || leaves) return@onKeyEvent false
                o.byKey = true
                o.controls = true
                true
            }
            .focusable(),
    )
}

/** AL-6: TalkBack (or another reader that explores by touch) is on; follows it while the player is open. */
@Composable
internal fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

private val REVEAL_KEYS = setOf(
    Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.Tab,
)
