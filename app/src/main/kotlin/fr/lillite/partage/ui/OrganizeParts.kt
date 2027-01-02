package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

/* Small building blocks of the « Organisation » page (lot 3a). */

@Composable
internal fun OrgTitle(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun OrgNote(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** LC-24: one line with its switch, the whole line toggles and TalkBack reads its state. */
@Composable
internal fun OrgSwitch(label: String, help: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        // LC-24: the whole line toggles the switch
        Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { stateDescription = appText(if (value) R.string.ac_active else R.string.ac_desactive) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (help != null) Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, null)
    }
}

/** A choice among a few values, shown as a button opening a menu. */
@Composable
internal fun <T> OrgChoice(label: String, values: List<T>, value: T, name: (T) -> String, onChange: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Box {
            TextButton({ open = true }) { Text(name(value)) }
            DropdownMenu(open, { open = false }) {
                values.forEach { v -> DropdownMenuItem(text = { Text(name(v)) }, onClick = { onChange(v); open = false }) }
            }
        }
    }
}

/** A whole number in [range]; a value out of range or not a number is not kept. */
@Composable
internal fun OrgNumber(label: String, value: Int, range: IntRange, onValid: (Boolean) -> Unit = {}, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        text,
        { t ->
            text = t.filter { it.isDigit() }.take(6)
            val typed = text.toIntOrNull()?.takeIf { it in range }
            onValid(typed != null)
            typed?.let(onChange)
        },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), singleLine = true, label = { Text(label) },
        supportingText = { Text(appText(R.string.rq_organizeparts_de_a, range.first, range.last)) },
        isError = text.toIntOrNull()?.let { it !in range } ?: true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

/** A list of short texts (patterns): chips to remove, a field to add, suggestions to tap. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrgTextList(label: String, values: List<String>, suggestions: List<String>, valid: (String) -> Boolean, onChange: (List<String>) -> Unit) {
    var entry by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            values.forEach { v ->
                InputChip(true, { onChange(values - v) }, { Text(v) }, trailingIcon = { Icon(Icons.Default.Close, appText(R.string.rq_organizeparts_retirer, v)) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(entry, { entry = it }, Modifier.weight(1f), singleLine = true, label = { Text(label) }, isError = entry.isNotBlank() && !valid(entry))
            TextButton({ if (valid(entry) && entry.trim() !in values) { onChange(values + entry.trim()); entry = "" } }, enabled = entry.isNotBlank() && valid(entry)) { Text(appText(R.string.rq_searchscreen_ajouter)) }
        }
        val left = suggestions.filter { it !in values }
        if (left.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            left.forEach { s -> AssistChip({ onChange(values + s) }, { Text(s) }) }
        }
    }
}
