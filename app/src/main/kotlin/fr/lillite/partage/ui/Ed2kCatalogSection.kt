package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.index.Ed2kCatalog

/**
 * RS-105: the eMule catalogue in the eMule settings: an eMule collection or a list of ed2k links
 * imported, then found from the eMule tab even offline; each list shown with its files, removed
 * after a confirmation. RS-143: the public eMule index exported as ed2k links, read back here.
 */
@Composable
internal fun Ed2kCatalogSection(vm: MainViewModel) {
    val running by vm.indexImport.collectAsState()
    val idle = running == null
    var lists by remember { mutableStateOf<List<Ed2kCatalog.Origin>?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    // read when the page opens and again once an import or a removal ends
    LaunchedEffect(idle) { if (idle) lists = vm.ed2kCatalogLists() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importEd2kList(uri) }
    Text(stringResource(R.string.catalogue_emule_titre), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.catalogue_emule_aide), style = MaterialTheme.typography.bodySmall)
    OutlinedButton({ pick.launch(arrayOf("*/*")) }, Modifier.testTag("catalogue-emule-importer"), enabled = idle) {
        Text(stringResource(R.string.catalogue_emule_importer))
    }
    // RS-143: the public part of the eMule index, for another user of the app (or eMule); only with the index on disk
    var onDisk by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { onDisk = vm.ed2kIndexOnDisk() }
    if (onDisk) {
        val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri -> if (uri != null) vm.exportEd2kIndex(uri) }
        Text(stringResource(R.string.index_emule_exporter_aide), style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ export.launch("index-emule-${java.time.LocalDate.now()}.txt.gz") }, Modifier.testTag("index-emule-exporter"), enabled = idle) {
            Text(stringResource(R.string.index_emule_exporter))
        }
    }
    running?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
    lists?.forEach { o ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(o.name, style = MaterialTheme.typography.bodyMedium)
                Text(pluralStringResource(R.plurals.catalogue_emule_fichiers, o.files, o.files), style = MaterialTheme.typography.bodySmall)
            }
            TextButton({ removing = o.name }, enabled = idle) { Text(stringResource(R.string.listes_retirer)) }
        }
    }
    removing?.let { name ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.listes_retirer_titre, name)) },
            text = { Text(stringResource(R.string.catalogue_emule_retirer_texte)) },
            confirmButton = {
                TextButton(enabled = idle, onClick = {
                    removing = null
                    vm.removeEd2kList(name)
                }) { Text(stringResource(R.string.listes_retirer)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.listes_annuler)) } },
        )
    }
}
