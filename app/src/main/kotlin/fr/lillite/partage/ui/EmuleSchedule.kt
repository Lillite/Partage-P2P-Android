package fr.lillite.partage.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.ed2k.Schedule
import fr.lillite.partage.ed2k.ScheduleRule
import fr.lillite.partage.i18n.appText

/**
 * eMule's scheduler (ED-75): a list of rules; the last one in force wins. Each rule
 * replaces, for its days and hours, the rates, slots or connections it names.
 */
@Composable
fun ScheduleDialog(lines: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var rules by remember { mutableStateOf(lines.mapNotNull { Schedule.decode(it) }) }
    // -1: the list; n >= 0: editing rule n; rules.size: a new rule.
    var editing by remember { mutableIntStateOf(-1) }
    if (editing >= 0) {
        RuleEditor(rules.getOrNull(editing) ?: ScheduleRule(name = appText(R.string.ux_emuleschedule_nuit), days = 0x7F, startMinute = 23 * 60, endMinute = 7 * 60), onCancel = { editing = -1 },
            onDelete = if (editing < rules.size) ({ rules = rules.filterIndexed { i, _ -> i != editing }; editing = -1 }) else null,
        ) { r ->
            rules = if (editing < rules.size) rules.mapIndexed { i, o -> if (i == editing) r else o } else rules + r
            editing = -1
        }
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.ux_emuleschedule_planificateur)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    appText(R.string.ux_emuleschedule_hors_plages_tes),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (rules.isEmpty()) Text(appText(R.string.ux_emuleschedule_aucune_regle), Modifier.padding(top = 12.dp))
                rules.forEachIndexed { i, r ->
                    TextAndButtons(
                        Modifier.padding(top = 8.dp),
                        beside = {
                            Switch(r.enabled, { v -> rules = rules.mapIndexed { j, o -> if (j == i) o.copy(enabled = v) else o } }, Modifier.named(r.name.ifBlank { appText(R.string.ux_emuleschedule_regle, i + 1) }))
                        },
                        buttons = { TextButton(onClick = { editing = i }) { Text(appText(R.string.ux_emuleschedule_modifier)) } },
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(r.name.ifBlank { appText(R.string.ux_emuleschedule_regle, i + 1) }, style = MaterialTheme.typography.bodyLarge)
                            Text(r.describe(), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                TextButton(onClick = { editing = rules.size }) { Text(appText(R.string.ux_emuleschedule_ajouter_regle)) }
            }
        },
        confirmButton = { TextButton(onClick = { save(rules.map { Schedule.encode(it) }); close() }) { Text(appText(R.string.ux_emuleschedule_enregistrer)) } },
        dismissButton = { TextButton(onClick = close) { Text(appText(R.string.ux_emuleschedule_annuler)) } },
    )
}

/** Lot L3: the day letters, read in the app's language when shown. */
private val DAY_NAMES: List<String>
    get() = listOf(
        R.string.ux_emuleschedule_lundi, R.string.ux_emuleschedule_mardi, R.string.ux_emuleschedule_mercredi, R.string.ux_emuleschedule_jeudi,
        R.string.ux_emuleschedule_vendredi, R.string.ux_emuleschedule_samedi, R.string.ux_emuleschedule_dimanche,
    ).map { appText(it) }

private fun hm(v: Int) = "%02d:%02d".format(v / 60 % 24, v % 60)

private fun parseHm(t: String): Int? {
    val m = Regex("""^\s*(\d{1,2})(?:[:h](\d{2}))?\s*$""").find(t) ?: return null
    val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].ifEmpty { "0" }.toInt()
    return if (h in 0..24 && mi in 0..59) (h * 60 + mi) % (24 * 60) else null
}

private val DATE_FMT = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")

@Composable
private fun RuleEditor(rule: ScheduleRule, onCancel: () -> Unit, onDelete: (() -> Unit)?, onSave: (ScheduleRule) -> Unit) {
    var name by remember { mutableStateOf(rule.name) }
    var days by remember { mutableIntStateOf(rule.days) }
    var start by remember { mutableStateOf(hm(rule.startMinute)) }
    var end by remember { mutableStateOf(hm(rule.endMinute)) }
    var up by remember { mutableStateOf(rule.upKiB?.toString() ?: "") }
    var down by remember { mutableStateOf(rule.downKiB?.toString() ?: "") }
    var slots by remember { mutableStateOf(rule.slots?.toString() ?: "") }
    var conns by remember { mutableStateOf(rule.connections?.toString() ?: "") }
    var pause by remember { mutableStateOf(rule.pause) }
    var once by remember { mutableStateOf(rule.date != null) }
    var date by remember { mutableStateOf(rule.date?.format(DATE_FMT) ?: java.time.LocalDate.now().format(DATE_FMT)) }
    val day = runCatching { java.time.LocalDate.parse(date.trim(), DATE_FMT) }.getOrNull()
    val s = parseHm(start); val en = parseHm(end)
    val valid = s != null && en != null && (if (once) day != null else days != 0) &&
        listOf(up, down, slots, conns).all { it.isBlank() || it.trim().toIntOrNull()?.let { v -> v >= 0 } == true }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(appText(R.string.ux_emuleschedule_regle2)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(appText(R.string.ux_emuleschedule_nom)) }, singleLine = true)
                Row(Modifier.switchRow(once) { once = it }, verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.ux_emuleschedule_seule_fois_date), Modifier.weight(1f))
                    Switch(once, null, RowControl)
                }
                if (once) OutlinedTextField(date, { date = it }, label = { Text(appText(R.string.ux_emuleschedule_date_aaaa)) }, singleLine = true, isError = day == null)
                else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DAY_NAMES.forEachIndexed { i, d ->
                        FilterChip(days and (1 shl i) != 0, { days = days xor (1 shl i) }, label = { Text(d) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(start, { start = it }, Modifier.weight(1f), label = { Text(appText(R.string.ux_emuleschedule_de)) }, singleLine = true, isError = s == null)
                    OutlinedTextField(end, { end = it }, Modifier.weight(1f), label = { Text(appText(R.string.ux_emuleschedule_a)) }, singleLine = true, isError = en == null)
                }
                Text(appText(R.string.ux_emuleschedule_meme_heure_debut), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.switchRow(pause) { pause = it }, verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.ux_emuleschedule_mettre_emule_pause), Modifier.weight(1f))
                    Switch(pause, null, RowControl)
                }
                if (!pause) {
                    Text(appText(R.string.ux_emuleschedule_laisse_vide_change), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(up, { up = it }, Modifier.weight(1f), label = { Text(appText(R.string.ux_emuleschedule_envoi)) }, singleLine = true)
                        OutlinedTextField(down, { down = it }, Modifier.weight(1f), label = { Text(appText(R.string.ux_emuleschedule_reception)) }, singleLine = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(slots, { slots = it }, Modifier.weight(1f), label = { Text(appText(R.string.ux_emuleschedule_slots)) }, singleLine = true)
                        OutlinedTextField(conns, { conns = it }, Modifier.weight(1f), label = { Text(appText(R.string.ux_emuleschedule_connexions)) }, singleLine = true)
                    }
                }
                onDelete?.let { TextButton(onClick = it) { Text(appText(R.string.ux_emuleschedule_supprimer_regle)) } }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(
                    ScheduleRule(
                        name = name.trim(), enabled = rule.enabled, days = days, startMinute = s!!, endMinute = en!!,
                        upKiB = up.trim().toIntOrNull().takeIf { !pause }, downKiB = down.trim().toIntOrNull().takeIf { !pause },
                        slots = slots.trim().toIntOrNull().takeIf { !pause }, connections = conns.trim().toIntOrNull()?.coerceAtLeast(5).takeIf { !pause },
                        pause = pause, date = if (once) day else null,
                    ),
                )
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(appText(R.string.ux_emuleschedule_annuler)) } },
    )
}
