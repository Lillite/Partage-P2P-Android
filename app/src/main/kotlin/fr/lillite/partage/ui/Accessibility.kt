package fr.lillite.partage.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics

/**
 * AC-3 (lot L4): the actions of a list row (pause, resume, select…) offered in TalkBack's actions
 * menu, so that nobody needs a long press or a swipe. A null pair is left out (an action that does
 * not apply to this row).
 */
fun Modifier.rowActions(vararg actions: Pair<String, () -> Unit>?): Modifier = semantics {
    customActions = actions.filterNotNull().map { (label, run) ->
        CustomAccessibilityAction(label) {
            run()
            true
        }
    }
}
