package fr.lillite.partage.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    val drafts = LocalDrafts.current
    Row(
        // LC-24: the whole line toggles the switch
        Modifier.fillMaxWidth().toggleable(value, role = Role.Switch) { v -> drafts.saveAll(); onChange(v) }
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
    val drafts = LocalDrafts.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Box {
            TextButton({ open = true }) { Text(name(value)) }
            DropdownMenu(open, { open = false }) {
                values.forEach { v -> DropdownMenuItem(text = { Text(name(v)) }, onClick = { drafts.saveAll(); onChange(v); open = false }) }
            }
        }
    }
}

/**
 * A whole number in [range]; a value out of range or not a number is not kept. It is saved once typed, never
 * digit by digit: « 30 » passes by « 3 », which a rule would apply. That is: another field taken, « OK » on the
 * keyboard, a switch or a button of the page touched, the page left ([Drafts]).
 * [deletes]: the rule it sets may delete torrents or files.
 */
@Composable
internal fun OrgNumber(label: String, value: Int, range: IntRange, deletes: Boolean = false, onChange: (Int) -> Unit) {
    val drafts = LocalDrafts.current
    val key = remember { Any() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // the screen made again or closed by Android is not the user leaving the page: only then the text comes back with it
    val onScreen = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
    // what is typed over [value]; forgotten once the saved value is another one
    var typing by rememberSaveable(saver = Saver({ if (onScreen()) null else it.value }, { mutableStateOf(it) })) { mutableStateOf("") }
    val text = typedOver(typing, value)
    val typed = typedNumber(text, range)
    val save by rememberUpdatedState(onChange)
    val focus = LocalFocusManager.current
    val activity = LocalActivity.current
    fun draft(t: String) {
        val n = typedNumber(t, range)
        if (n != null && n != value) drafts.put(key) { save(n) } else drafts.drop(key)
    }
    SideEffect { draft(text) }
    LaunchedEffect(value) { if (typing.isNotEmpty() && typing.substringBefore(':') != value.toString()) typing = "" }
    DisposableEffect(lifecycle) {
        // the app left with a number typed: kept, except for a rule that deletes, where a half-typed one would be applied for good
        val leaving = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && !deletes && activity?.isChangingConfigurations != true) drafts.save(key) }
        lifecycle.addObserver(leaving)
        onDispose {
            lifecycle.removeObserver(leaving)
            if (onScreen()) drafts.save(key)
            drafts.drop(key)
        }
    }
    var focused by remember { mutableStateOf(false) }
    NumberField(
        label, text, range, typed != null, {
            typing = "$value:$it"
            draft(it)
        },
        Modifier.onFocusChanged {
            if (focused && !it.isFocused) drafts.save(key)
            focused = it.isFocused
        },
        hint = if (typed != null && typed != value) appText(R.string.rq_organizeparts_fin_saisie) else null,
    ) { focus.clearFocus() }
}

/** The same number given at each digit, for a page that only applies it with its own button. */
@Composable
internal fun OrgNumberLive(label: String, value: Int, range: IntRange, onValid: (Boolean) -> Unit, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    NumberField(label, text, range, typedNumber(text, range) != null, { t ->
        text = t
        val typed = typedNumber(t, range)
        onValid(typed != null)
        typed?.let(onChange)
    })
}

@Composable
private fun NumberField(
    label: String, text: String, range: IntRange, valid: Boolean, onText: (String) -> Unit,
    modifier: Modifier = Modifier, hint: String? = null, onDone: (() -> Unit)? = null,
) {
    OutlinedTextField(
        text, { t -> onText(t.filter { it.isDigit() }.take(NUMBER_DIGITS)) },
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), singleLine = true, label = { Text(label) },
        supportingText = { Text(listOfNotNull(appText(R.string.rq_organizeparts_de_a, range.first, range.last), hint).joinToString(" ")) },
        isError = !valid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = onDone?.let { done -> { done() } }),
    )
}

/** A list of short texts (patterns): chips to remove, a field to add, suggestions to tap. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrgTextList(label: String, values: List<String>, suggestions: List<String>, valid: (String) -> Boolean, onChange: (List<String>) -> Unit) {
    var entry by rememberTypedAddress() // a tracker or a list may hold a key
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
