package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.python.contrat.PluginVersions
import fr.lillite.partage.qbt.PythonExtension
import fr.lillite.partage.qbt.QbtAddModel
import fr.lillite.partage.qbt.QbtPluginsModel
import fr.lillite.partage.search.qbt.QbtOrigin
import fr.lillite.partage.search.qbt.QbtPlugin
import fr.lillite.partage.update.Updater

/**
 * LD-39: the qBittorrent search plugins: the Python extension that runs them, the installed ones
 * (on or off, local network, update, details, removal) and the ways to add one (official and
 * community catalogues, a file of the phone, an address), each through the same consent dialog.
 */
@Composable
fun QbtPluginsScreen(model: QbtPluginsModel, add: QbtAddModel) {
    val plugins by model.plugins.collectAsState()
    val updates by model.updates.collectAsState()
    var address by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<QbtPlugin?>(null) }
    var removing by remember { mutableStateOf<QbtPlugin?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { add.fromFile(it) } }
    LazyColumn(Modifier.fillMaxSize().testTag("qbt-page"), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        item { Text(stringResource(R.string.qbt_intro), style = MaterialTheme.typography.bodyMedium) }
        item { ExtensionCard(model) }
        item {
            Text(stringResource(R.string.qbt_installees, plugins.size), Modifier.padding(top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
            if (plugins.isEmpty()) Text(stringResource(R.string.qbt_aucune), style = MaterialTheme.typography.bodySmall)
        }
        items(plugins, key = { it.file }) { p ->
            // a newer version than the one installed now (an update just installed is no longer offered)
            val newer = updates?.get(p.file)?.takeIf { PluginVersions.newer(it.version, p.version) }
            PluginRow(p, newer?.version, model, onDetails = { details = p }, onRemove = { removing = p }, onUpdate = { newer?.let(add::fromCatalog) })
        }
        item {
            if (plugins.any { it.origin == QbtOrigin.OFFICIAL || it.origin == QbtOrigin.UNOFFICIAL }) {
                TextButton(model::lookForUpdates, Modifier.testTag("qbt-maj")) { Text(stringResource(R.string.qbt_maj_chercher)) }
                updates?.let { u ->
                    Text(if (u.isEmpty()) stringResource(R.string.qbt_maj_aucune) else pluralStringResource(R.plurals.qbt_maj_dispo, u.size, u.size), style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Text(stringResource(R.string.qbt_ajouter), style = MaterialTheme.typography.titleMedium)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton({ add.openCatalog(QbtOrigin.OFFICIAL) }, Modifier.fillMaxWidth().testTag("qbt-officiel")) { Text(stringResource(R.string.qbt_catalogue_officiel)) }
                OutlinedButton({ add.openCatalog(QbtOrigin.UNOFFICIAL) }, Modifier.fillMaxWidth().testTag("qbt-communaute")) { Text(stringResource(R.string.qbt_catalogue_communaute)) }
                OutlinedButton({ pick.launch(arrayOf("text/x-python", "text/plain", "application/octet-stream", "*/*")) }, Modifier.fillMaxWidth().testTag("qbt-fichier")) {
                    Text(stringResource(R.string.qbt_depuis_fichier))
                }
                OutlinedButton({ address = true }, Modifier.fillMaxWidth().testTag("qbt-adresse")) { Text(stringResource(R.string.qbt_depuis_adresse)) }
            }
        }
    }
    QbtCatalogDialog(add, plugins)
    QbtPendingDialog(add)
    if (address) QbtAddressDialog(add) { address = false }
    details?.let { p -> QbtDetailsDialog(plugins.firstOrNull { it.file == p.file } ?: p, model) { details = null } }
    removing?.let { p ->
        QbtRemoveDialog(p, {
            model.remove(p)
            removing = null
        }) { removing = null }
    }
}

/** The Python extension: missing (install it, or why it cannot be), other key, or ready with its version. */
@Composable
private fun ExtensionCard(model: QbtPluginsModel) {
    val context = LocalContext.current
    val install by model.install.collectAsState()
    val python by model.python.collectAsState()
    val state by model.state.collectAsState()
    Card(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("qbt-extension")) {
        Column(Modifier.padding(12.dp)) {
            when (val s = state) {
                null -> Text(stringResource(R.string.qbt_python_demarre))

                is PythonExtension.State.Missing -> if (!s.supported) {
                    Text(stringResource(R.string.qbt_python_32_bits))
                } else {
                    Text(stringResource(R.string.qbt_python_absente))
                    Button(model::installExtension, Modifier.padding(top = 6.dp), enabled = install !is Updater.ExtensionState.Downloading && install !is Updater.ExtensionState.Searching) {
                        Text(stringResource(R.string.qbt_python_installer))
                    }
                }

                PythonExtension.State.OtherKey -> Text(stringResource(R.string.qbt_python_autre_cle))

                is PythonExtension.State.Ready -> {
                    when (val p = python) {
                        QbtPluginsModel.PythonCheck.Starting -> Text(stringResource(R.string.qbt_python_demarre))

                        is QbtPluginsModel.PythonCheck.Ok -> Text(stringResource(R.string.qbt_python_prete, s.version, p.version))

                        is QbtPluginsModel.PythonCheck.Failed -> {
                            Text(stringResource(R.string.qbt_python_echec, p.why), color = MaterialTheme.colorScheme.error)
                            TextButton(model::askPython, Modifier.testTag("qbt-python-reessayer")) { Text(stringResource(R.string.qbt_python_reessayer)) }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ runCatching { context.startActivity(model.aboutIntent()) } }) { Text(stringResource(R.string.qbt_python_a_propos)) }
                        TextButton(model::installExtension) { Text(stringResource(R.string.qbt_python_maj)) }
                    }
                }
            }
            InstallProgress(install)
            if (install is Updater.ExtensionState.Unchecked) {
                UncheckedWarning()
                TextButton(model::installUnchecked) { Text(stringResource(R.string.maj_installer_quand_meme)) }
            }
        }
    }
}

@Composable
private fun InstallProgress(install: Updater.ExtensionState) {
    val text = when (install) {
        Updater.ExtensionState.Idle -> null
        Updater.ExtensionState.Searching -> stringResource(R.string.qbt_installation_recherche)
        is Updater.ExtensionState.Downloading -> stringResource(R.string.qbt_installation_telechargement, percent(install.done, install.total))
        is Updater.ExtensionState.Unchecked -> null
        Updater.ExtensionState.Installing -> stringResource(R.string.qbt_installation_android)
        Updater.ExtensionState.Installed -> stringResource(R.string.qbt_installation_faite)
        is Updater.ExtensionState.Failed -> install.message
    }
    text?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall) }
}

/** One installed plugin: on or off in the search, its version and site, its last error, its actions. */
@Composable
private fun PluginRow(p: QbtPlugin, newer: String?, model: QbtPluginsModel, onDetails: () -> Unit, onRemove: () -> Unit, onUpdate: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("qbt-ligne-" + p.module)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleSmall)
                Text(listOfNotNull(p.version, p.site.ifBlank { null }, originText(p.origin)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            val active = stringResource(R.string.qbt_active)
            Switch(p.enabled, { model.setEnabled(p, it) }, Modifier.testTag("qbt-active-" + p.module).semantics { contentDescription = active })
        }
        p.lastError?.let { Text(stringResource(R.string.qbt_derniere_erreur, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row {
            TextButton(onDetails) { Text(stringResource(R.string.qbt_details)) }
            newer?.let { TextButton(onUpdate, Modifier.testTag("qbt-mettre-a-jour-" + p.module)) { Text(stringResource(R.string.qbt_mettre_a_jour, it)) } }
            TextButton(onRemove) { Text(stringResource(R.string.qbt_supprimer)) }
        }
    }
}

@Composable
internal fun originText(o: QbtOrigin): String = stringResource(
    when (o) {
        QbtOrigin.OFFICIAL -> R.string.qbt_origine_officielle
        QbtOrigin.UNOFFICIAL -> R.string.qbt_origine_communaute
        QbtOrigin.FILE -> R.string.qbt_origine_fichier
        QbtOrigin.LINK -> R.string.qbt_origine_lien
    },
)

private fun percent(done: Long, total: Long): Int = if (total > 0) (done * 100 / total).toInt() else 0
