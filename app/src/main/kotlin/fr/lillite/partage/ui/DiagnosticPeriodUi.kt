@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticPeriod
import fr.lillite.partage.core.DiagnosticPeriod.Kind
import fr.lillite.partage.diag.DiagnosticExport
import fr.lillite.partage.diag.DiagnosticExport.Span
import fr.lillite.partage.i18n.appText
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private const val HOUR_MS = 3_600_000L
private const val MINUTE_MS = 60_000L
private const val MB = 1_000_000L

/** « Période » of the diagnostic file (JD-34): five choices, the last one opening its start and its end (JD-35). */
@Composable
internal fun PeriodRow(span: Span, enabled: Boolean, choose: (Span) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("diagnostic-periode")) {
        Text(appText(R.string.diag_periode_titre))
        Text(appText(R.string.diag_periode_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Kind.entries.forEach { k ->
                FilterChip(
                    span.kind == k,
                    {
                        if (k != Kind.PRECISE) choose(Span(k))
                        // the last hour, to the minute, until the user says otherwise; the end stays « now »
                        else if (span.kind != k) choose(Span(k, from = System.currentTimeMillis().let { it - it % MINUTE_MS } - HOUR_MS))
                    },
                    { Text(k.label) }, enabled = enabled,
                )
            }
        }
        if (span.kind == Kind.PRECISE) {
            Moment(appText(R.string.diag_periode_debut), span.from, end = false, enabled) { choose(span.copy(from = it)) }
            Moment(appText(R.string.diag_periode_fin), span.to, end = true, enabled) { choose(span.copy(to = it)) }
            if (!span.valid()) Text(appText(R.string.diag_periode_fin_avant_debut), color = MaterialTheme.colorScheme.error)
        }
    }
}

/** One end of a precise period: its day and its time, each picked and never typed (JD-35). [at] 0 = now. */
@Composable
private fun Moment(label: String, at: Long, end: Boolean, enabled: Boolean, set: (Long) -> Unit) {
    var pickDay by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val shown = if (at == 0L) System.currentTimeMillis() else at
    val clock = Calendar.getInstance().apply { timeInMillis = shown }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
        Text(label, Modifier.align(Alignment.CenterVertically))
        if (at == 0L) Text(appText(R.string.diag_periode_maintenant), Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ pickDay = true }, Modifier.testTag(if (end) "jour-fin" else "jour-debut"), enabled = enabled) { Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(shown))) }
        OutlinedButton({ pickTime = true }, Modifier.testTag(if (end) "heure-fin" else "heure-debut"), enabled = enabled) { Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(shown))) }
        if (end && at != 0L) TextButton({ set(0) }, enabled = enabled) { Text(appText(R.string.diag_periode_jusqua_maintenant)) }
    }
    if (pickDay) {
        val state = rememberDatePickerState(initialSelectedDateMillis = DiagnosticPeriod.pickerDay(shown))
        DatePickerDialog(
            { pickDay = false },
            confirmButton = {
                TextButton({
                    pickDay = false
                    state.selectedDateMillis?.let { set(DiagnosticPeriod.moment(it, clock.get(Calendar.HOUR_OF_DAY), clock.get(Calendar.MINUTE), end)) }
                }) { Text(appText(R.string.diag_periode_choisir)) }
            },
            dismissButton = { TextButton({ pickDay = false }) { Text(appText(R.string.diag_diagnostichub_annuler)) } },
        ) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(clock.get(Calendar.HOUR_OF_DAY), clock.get(Calendar.MINUTE), is24Hour = true)
        AlertDialog(
            { pickTime = false },
            title = { Text(label) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { TimePicker(state) } },
            confirmButton = {
                TextButton({
                    pickTime = false
                    set(DiagnosticPeriod.moment(DiagnosticPeriod.pickerDay(shown), state.hour, state.minute, end))
                }) { Text(appText(R.string.diag_periode_choisir)) }
            },
            dismissButton = { TextButton({ pickTime = false }) { Text(appText(R.string.diag_diagnostichub_annuler)) } },
        )
    }
}

/** The biggest a file may be before it is split in pieces (JD-42). */
@Composable
internal fun SplitRow(limit: Long, enabled: Boolean, choose: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("diagnostic-decoupage")) {
        Text(appText(R.string.diag_morceaux_titre))
        Text(appText(R.string.diag_morceaux_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DiagnosticFile.SPLIT_CHOICES.forEach { l ->
                FilterChip(
                    limit == l, { choose(l) },
                    { Text(if (l == 0L) appText(R.string.diag_morceaux_jamais) else appText(R.string.diag_morceaux_taille, (l / MB).toString())) }, enabled = enabled,
                )
            }
        }
    }
}

/** JD-40: the journal has nothing in the period; one touch takes the whole of it. */
@Composable
internal fun EmptyPeriod(widen: () -> Unit) {
    Text(appText(R.string.diag_periode_vide), color = MaterialTheme.colorScheme.error)
    TextButton(widen) { Text(appText(R.string.diag_periode_elargir)) }
}

/** The pieces of a big file, each with its size on the phone, opened or shared on its own (JD-46). */
@Composable
internal fun PiecesList(r: DiagnosticExport.Ready, share: (File) -> Unit) {
    val ctx = LocalContext.current
    val sizes = remember(r) { r.result.sizes }
    var refused by remember(r) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("diagnostic-morceaux")) {
        Text(appText(R.string.diag_morceaux_liste, r.files.size.toString()), style = MaterialTheme.typography.bodyMedium)
        r.files.forEachIndexed { i, f ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${f.name} (${size(sizes.getOrElse(i) { 0 })})", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                val open = appText(R.string.diag_diagnostichub_ouvrir)
                val send = appText(R.string.diag_diagnostichub_partager)
                TextButton({ refused = runCatching { DiagnosticExport.open(ctx, DiagnosticExport.uriOf(ctx, f), r.mime) }.isFailure }, Modifier.named("$open ${f.name}")) { Text(open) }
                TextButton({ share(f) }, Modifier.named("$send ${f.name}")) { Text(send) }
            }
        }
        if (r.result.oversized > 0) Text(appText(R.string.diag_morceaux_trop_gros), style = MaterialTheme.typography.bodySmall)
        if (refused) Text(appText(R.string.diag_diagnostichub_aucune_appli_ouvrir), color = MaterialTheme.colorScheme.error)
    }
}
