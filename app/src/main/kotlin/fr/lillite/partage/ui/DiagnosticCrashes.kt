@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// The part « Plantages » of « Journal, plantages et rapports » (cahier JD-22, JD-23).

/** Between two reports shared together, as before. */
private val CRASH_SEPARATOR = "\n".repeat(2) + "=".repeat(10) + "\n".repeat(2)

internal fun crashRows(vm: MainViewModel): List<CrashRow> = runCatching {
    vm.crashes.list().map { f -> CrashRow(f, f.name.removeSuffix(".txt"), runCatching { f.useLines { it.drop(1).firstOrNull().orEmpty() } }.getOrDefault("")) }
}.getOrDefault(emptyList())

/** « Plantages » (JD-22, JD-23): the reports, read off the main thread; each can be read, shared, saved or reported. */
internal fun LazyListScope.crashItems(vm: MainViewModel, rows: List<CrashRow>?, reload: () -> Unit, report: (CrashRow) -> Unit) {
    item(key = "crashes-top") {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        val export = remember { vm.diagnosticExport() }
        var confirm by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { withContext(Dispatchers.IO) { vm.crashes.markSeen() } }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                when {
                    rows == null -> "Lecture des rapports…"
                    rows.isEmpty() -> "Aucun plantage enregistré."
                    else -> "Touchez un rapport pour le lire, le partager, l'enregistrer ou le signaler."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!rows.isNullOrEmpty()) Row {
                TextButton({
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { rows.joinToString(CRASH_SEPARATOR) { export.crashText(it.file) } }
                        runCatching { fr.lillite.partage.Diagnostic.shareText(ctx, text, "rapports-plantage.txt", "Rapport de plantage Partage P2P") }
                    }
                }) { Text("Tout partager") }
                TextButton({ confirm = true }) { Text("Effacer", color = MaterialTheme.colorScheme.error) }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Effacer les rapports de plantage ?") },
            text = { Text("Les ${rows?.size ?: 0} rapports seront supprimés du téléphone.") },
            confirmButton = { TextButton({ confirm = false; scope.launch { withContext(Dispatchers.IO) { vm.crashes.clear() }; reload() } }) { Text("Effacer") } },
            dismissButton = { TextButton({ confirm = false }) { Text("Annuler") } },
        )
    }
    rows?.forEach { row ->
        item(key = "crash-" + row.file.name) { CrashRowItem(vm, row, report) }
    }
}

@Composable
private fun CrashRowItem(vm: MainViewModel, row: CrashRow, report: (CrashRow) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // JD-11: what is shown, shared or saved has its secrets and private trackers masked
    val export = remember { vm.diagnosticExport() }
    var text by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            message = runCatching {
                withContext(Dispatchers.IO) { val masked = export.crashText(row.file); export.openForWriting(uri).use { o -> o.write(masked.toByteArray()) } }
            }.fold({ Journal.action("rapport de plantage enregistré"); "Rapport enregistré." }, { "Enregistrement impossible : ${it.message}" })
        }
    }
    Column(Modifier.fillMaxWidth().clickable { scope.launch { text = withContext(Dispatchers.IO) { runCatching { export.crashText(row.file) }.getOrDefault("") } } }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(row.title, style = MaterialTheme.typography.titleSmall)
        if (row.summary.isNotBlank()) Text(row.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    }
    text?.let { t ->
        AlertDialog(
            onDismissRequest = { text = null },
            title = { Text(row.file.name) },
            text = { SelectionContainer { Text(t.take(20_000), Modifier.verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } },
            confirmButton = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ runCatching { fr.lillite.partage.Diagnostic.shareText(ctx, t, row.file.name, "Rapport de plantage Partage P2P") } }) { Text("Partager") }
                    TextButton({ text = null; runCatching { save.launch(row.file.name) } }) { Text("Enregistrer") }
                    TextButton({ text = null; report(row) }) { Text("Signaler ce plantage") }
                    TextButton({ text = null }) { Text("Fermer") }
                }
            },
        )
    }
}

