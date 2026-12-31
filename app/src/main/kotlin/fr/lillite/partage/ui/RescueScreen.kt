package fr.lillite.partage.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.StartMode
import fr.lillite.partage.i18n.appText

/** PN-21: the rescue page: what happened, a way back in, and what to save before. */
@Composable
fun RescueScreen(
    message: String?,
    busy: Boolean,
    crash: suspend () -> String?,
    saveLog: (Uri) -> Unit,
    saveBackup: (Uri, CharArray) -> Unit,
    restart: (StartMode) -> Unit,
    openVersions: () -> Unit = {},
) {
    var asking by remember { mutableStateOf(false) }
    var showCrash by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val report by produceState<String?>(null) { value = crash() }
    val log = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { it?.let(saveLog) }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { saveBackup(it, password.toCharArray()) }
        password = ""
        again = ""
    }
    val closeAsk = {
        asking = false
        password = ""
        again = ""
    }
    val choosePlace = {
        asking = false
        backup.launch("partage-p2p-secours.partage")
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appText(R.string.prot_secours_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text(appText(R.string.prot_secours_texte))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it, Modifier.testTag("secours-message").semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.primary) }

            Button({ restart(StartMode.CAREFUL) }, Modifier.fillMaxWidth().testTag("secours-pause"), enabled = !busy) { Text(appText(R.string.prot_secours_pause)) }
            Text(appText(R.string.prot_secours_pause_aide), style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ restart(StartMode.OFFLINE) }, Modifier.fillMaxWidth().testTag("secours-hors-ligne"), enabled = !busy) { Text(appText(R.string.prot_secours_hors_ligne)) }
            Text(appText(R.string.prot_secours_hors_ligne_aide), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(openVersions, Modifier.fillMaxWidth().testTag("secours-versions")) { Text(appText(R.string.ui_updatescreen_voir_toutes_versions)) }
            Text(appText(R.string.prot_secours_versions_aide), style = MaterialTheme.typography.bodySmall)

            Text(appText(R.string.prot_secours_garder), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            OutlinedButton({ asking = true }, Modifier.fillMaxWidth().testTag("secours-sauvegarde"), enabled = !busy) { Text(appText(R.string.prot_secours_sauvegarde)) }
            OutlinedButton({ log.launch("partage-p2p-journal.txt") }, Modifier.fillMaxWidth().testTag("secours-journal"), enabled = !busy) { Text(appText(R.string.prot_secours_journal)) }
            if (report != null) TextButton({ showCrash = !showCrash }, Modifier.testTag("secours-rapport")) { Text(appText(if (showCrash) R.string.prot_secours_rapport_cacher else R.string.prot_secours_rapport)) }
            if (showCrash) SelectionContainer { Text(report.orEmpty().take(MAX_SHOWN), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = closeAsk,
        title = { Text(appText(R.string.prot_secours_sauvegarde)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appText(R.string.prot_secours_mdp_aide))
                OutlinedTextField(password, { password = it }, singleLine = true, label = { Text(appText(R.string.prot_secours_mdp)) }, visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(again, { again = it }, singleLine = true, label = { Text(appText(R.string.auto_ecran_meme_encore_fois)) }, visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = { TextButton(choosePlace, enabled = password.length >= MIN_PASSWORD && password == again) { Text(appText(R.string.prot_secours_choisir_endroit)) } },
        dismissButton = { TextButton(closeAsk) { Text(appText(R.string.prot_annuler)) } },
    )
}

private const val MAX_SHOWN = 20_000
private const val MIN_PASSWORD = 8
