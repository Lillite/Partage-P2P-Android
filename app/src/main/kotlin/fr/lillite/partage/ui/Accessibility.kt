package fr.lillite.partage.ui

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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

/**
 * AL-5: a row that is one control: TalkBack reads its texts and its state together, and a tap
 * anywhere on it works. The control inside takes no callback of its own and [RowControl].
 */
fun Modifier.switchRow(on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit): Modifier =
    toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)

/** AL-5: the same, for a check box. */
fun Modifier.checkRow(on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit): Modifier =
    toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)

/** AL-5: the same, for one choice among several. */
fun Modifier.radioRow(selected: Boolean, enabled: Boolean = true, onChange: () -> Unit): Modifier =
    selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onChange)

/** The control drawn in such a row: without a callback Material gives it less room, this keeps the row as high as before. */
val RowControl: Modifier = Modifier.minimumInteractiveComponentSize()

/** AL-5: the name TalkBack reads, for a control that shares its row with other buttons. */
fun Modifier.named(label: String): Modifier = semantics { contentDescription = label }
